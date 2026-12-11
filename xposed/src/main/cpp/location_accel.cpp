#include "motion_gait.h"
#include "sensor_connection_abi.h"
#include <jni.h>
#include <android/log.h>
#include <android/sensor.h>
#include <shadowhook.h>
#include <dlfcn.h>
#include <unordered_map>
#include <sys/types.h>
#include <time.h>

#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <iterator>
#include <unordered_set>
#include <vector>

namespace {

constexpr const char* kTag = "LS-SystemAccel";
namespace abi = sensor_connection_abi;
using ConstructorFn = abi::Constructor;
using DestructorFn = abi::DestructorBase;
ConstructorFn originalConstructor = nullptr;
abi::ConstructorPid originalConstructorPid = nullptr;
abi::ConstructorBase originalConstructorBase = nullptr;
DestructorFn originalDestructor = nullptr;
abi::DestructorComplete originalDestructorComplete = nullptr;
abi::DestructorComplete originalDestructorDeleting = nullptr;
uint64_t generation = 0; // guarded by stateMutex
std::unordered_map<void*, int> connectionUids;
struct InstalledHook { void* address; void* stub; };
std::vector<InstalledHook> installedHooks;

using Loaded = void (*)(const char*, void*);
struct NativeAPIEntries;

// status_t SensorEventConnection::sendEvents(
//     sensors_event_t const* buffer, size_t numEvents, sensors_event_t* scratch,
//     wp<SensorEventConnection const> const* mapFlushEventsToConnections)
// sensors_event_t and ASensorEvent are ABI-identical in SensorService.
using SendEventsFn = abi::Send;

SendEventsFn originalSendEvents = nullptr;
abi::SendShort originalSendShort = nullptr;
abi::SendKind sendKind = abi::SendKind::WithFlush;
int32_t callOriginalSend(void* self, const ASensorEvent* events, size_t count,
                         ASensorEvent* scratch, const void* flushMap) {
    if (sendKind == abi::SendKind::WithoutFlush)
        return originalSendShort ? originalSendShort(self, events, count, scratch) : -1;
    return originalSendEvents ? originalSendEvents(self, events, count, scratch, flushMap) : -1;
}
void* hookedSendEvents = nullptr;

std::atomic<bool> installed{false};
std::atomic<bool> enabled{false};
std::atomic<double> speedMs{0.0};
std::atomic<int64_t> simulatedSteps{2350};

// [PKR110 适配] 可观测性：这条链路以前完全没有成功路径日志，导致"没效果"无法定位到
// "没装上 / 目标 App 没订阅 / 订阅了但类型不是我们在改的" 中的哪一个环节。
std::atomic<uint64_t> diagSeenAccel{0};
std::atomic<uint64_t> diagSeenLinear{0};
std::atomic<uint64_t> diagSeenGravity{0};
std::atomic<uint64_t> diagSeenGyro{0};
std::atomic<uint64_t> diagSeenHeading{0};
std::atomic<uint64_t> diagRewroteHeading{0};
std::atomic<uint64_t> diagRewroteAccel{0};
std::atomic<uint64_t> diagRewroteLinear{0};
std::atomic<uint64_t> diagRewroteGravity{0};
std::atomic<uint64_t> diagRewroteGyro{0};
// 陀螺仪没录过模板时会被原样放过，单独计数以便和 rewrote 区分开
std::atomic<uint64_t> diagGyroSkipped{0};
std::atomic<uint64_t> diagPassthroughUntargeted{0};
std::atomic<int64_t> diagLastLogNs{0};
constexpr int64_t kDiagIntervalNs = 10'000'000'000LL;

std::mutex stateMutex;
std::mutex lifecycleMutex;
motion_gait::Parameters gaitParameters;
std::unordered_set<int> targetUids;
std::unordered_set<int> observedUids;

int64_t nowNs();

int64_t nowNs() {
    timespec ts{};
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return static_cast<int64_t>(ts.tv_sec) * 1000000000LL + ts.tv_nsec;
}

int connectionUid(void* connection) {
    std::lock_guard<std::mutex> lock(stateMutex);
    const auto found = connectionUids.find(connection);
    return found == connectionUids.end() ? -1 : found->second;
}

abi::ConstructionTicket beginConstruction() {
    std::lock_guard<std::mutex> lock(stateMutex);
    return {generation, installed.load()};
}
void finishConstruction(void* self, uint32_t uid, abi::ConstructionTicket ticket) {
    std::lock_guard<std::mutex> lock(stateMutex);
    if (ticket.active && installed.load() && ticket.generation == generation)
        connectionUids[self] = static_cast<int>(uid);
}
void constructorHook(void* self, const void* service, uint32_t uid, void* packageName,
                     bool wakeUp, const void* opPackageName, const void* attributionTag) {
    const auto ticket = beginConstruction();
    originalConstructor(self, service, uid, packageName, wakeUp, opPackageName, attributionTag);
    finishConstruction(self, uid, ticket);
}
void constructorPidHook(void* self, const void* service, uint32_t uid, int32_t pid,
                        void* packageName, bool wakeUp, const void* opPackage, const void* attribution) {
    const auto ticket = beginConstruction();
    originalConstructorPid(self, service, uid, pid, packageName, wakeUp, opPackage, attribution);
    finishConstruction(self, uid, ticket);
}
void constructorBaseHook(void* self, const void* vtt, const void* service, uint32_t uid,
                         void* packageName, bool wakeUp, const void* opPackage, const void* attribution) {
    const auto ticket = beginConstruction();
    originalConstructorBase(self, vtt, service, uid, packageName, wakeUp, opPackage, attribution);
    finishConstruction(self, uid, ticket);
}
void forgetConnection(void* self) {
    std::lock_guard<std::mutex> lock(stateMutex);
    connectionUids.erase(self);
}
void destructorHook(void* self, const void* vtt) {
    forgetConnection(self);
    originalDestructor(self, vtt);
}
void destructorCompleteHook(void* self) {
    forgetConnection(self);
    originalDestructorComplete(self);
}
void destructorDeletingHook(void* self) {
    forgetConnection(self);
    originalDestructorDeleting(self);
}

void observeUid(int uid) {
    if (uid < 0 || uid % 100000 < 10000 || uid % 100000 > 19999) return;
    std::lock_guard<std::mutex> lock(stateMutex);
    observedUids.insert(uid);
}

bool isTargetUid(int uid) {
    std::lock_guard<std::mutex> lock(stateMutex);
    return targetUids.find(uid) != targetUids.end();
}

void applyUpstreamVibration(ASensorEvent& event, const motion_gait::Parameters& params, int64_t now) {
    const int64_t timestamp = event.timestamp > 0 ? event.timestamp : now;
    // Keep distinct timestamps for batched events. Anchor is refreshed every 50 ms by Kotlin.
    const double steps = params.steps + double(timestamp - params.anchorNs) / 1e9 * params.cadence / 60.0;
    thread_local std::mt19937_64 random(static_cast<uint64_t>(now));
    thread_local std::normal_distribution<double> gaussian(0.0, 1.0);
    const auto values = motion_gait::sample(params, steps, gaussian(random), gaussian(random), gaussian(random));
    std::copy(values.begin(), values.end(), event.data);
}

/** 线性加速度（去重力）：与 [applyUpstreamVibration] 共用同一份波形，减去重力得到。 */
void applyLinearVibration(ASensorEvent& event, const motion_gait::Parameters& params, int64_t now) {
    const int64_t timestamp = event.timestamp > 0 ? event.timestamp : now;
    const double steps = params.steps + double(timestamp - params.anchorNs) / 1e9 * params.cadence / 60.0;
    thread_local std::mt19937_64 random(static_cast<uint64_t>(now));
    thread_local std::normal_distribution<double> gaussian(0.0, 1.0);
    const auto values =
        motion_gait::sampleLinear(params, steps, gaussian(random), gaussian(random), gaussian(random));
    std::copy(values.begin(), values.end(), event.data);
}

/**
 * 重力传感器：慢变量，恒为 (0, 0, g) 叠加毫厘级噪声。
 *
 * 之所以也要改写：`accel = gravity + linear` 是系统层的恒等式，任何一处对不上都可能在
 * 交叉校验里露馅。这里只给极小噪声，保持"稳定"这一物理特征。
 */
void applyGravity(ASensorEvent& event) {
    thread_local std::mt19937_64 random(static_cast<uint64_t>(nowNs()));
    thread_local std::normal_distribution<double> gaussian(0.0, 1.0);
    event.data[0] = float(gaussian(random) * 0.02);
    event.data[1] = float(gaussian(random) * 0.02);
    event.data[2] = float(motion_gait::gravity + gaussian(random) * 0.02);
}

/**
 * 陀螺仪回放：与加速度计共用同一份相位（含同一份随机偏移与旋转）。
 * 用户没录到陀螺仪曲线时返回 false，调用方保持系统原值不动（不伪造总比伪造错的好）。
 */
bool applyGyro(ASensorEvent& event, const motion_gait::Parameters& params, int64_t now) {
    const int64_t timestamp = event.timestamp > 0 ? event.timestamp : now;
    const double steps = params.steps + double(timestamp - params.anchorNs) / 1e9 * params.cadence / 60.0;
    thread_local std::mt19937_64 random(static_cast<uint64_t>(now));
    thread_local std::normal_distribution<double> gaussian(0.0, 1.0);
    std::array<float, 3> values{};
    if (!motion_gait::sampleGyro(params, steps, values, gaussian(random), gaussian(random), gaussian(random))) {
        return false;
    }
    std::copy(values.begin(), values.end(), event.data);
    return true;
}

bool isRelevantMotionType(int32_t type) {
    return type == ASENSOR_TYPE_ACCELEROMETER || type == ASENSOR_TYPE_LINEAR_ACCELERATION ||
           type == ASENSOR_TYPE_GRAVITY || type == ASENSOR_TYPE_GYROSCOPE ||
           motion_gait::isHeadingSensorType(type);
}

/** 10 秒一条的成功路径诊断：没有它就无法判断"没效果"断在哪个环节 */
void maybeLogDiag() {
    const int64_t now = nowNs();
    const int64_t last = diagLastLogNs.load(std::memory_order_relaxed);
    if (last != 0 && now - last < kDiagIntervalNs) return;
    diagLastLogNs.store(now, std::memory_order_relaxed);
    size_t targets = 0;
    size_t observed = 0;
    int hasTemplate = 0;
    int hasGyroTemplate = 0;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        targets = targetUids.size();
        observed = observedUids.size();
        hasTemplate = gaitParameters.gait.size() == 192 ? 1 : 0;
        hasGyroTemplate = gaitParameters.gyro.size() == 192 ? 1 : 0;
    }
    __android_log_print(ANDROID_LOG_INFO, kTag,
        "diag enabled=%d speed=%.2f targets=%zu observed=%zu templates[accel=%d gyro=%d] "
        "seen[accel=%llu linear=%llu gravity=%llu gyro=%llu heading=%llu] "
        "rewrote[accel=%llu linear=%llu gravity=%llu gyro=%llu heading=%llu] gyroSkipped=%llu untargeted=%llu",
        enabled.load(std::memory_order_relaxed) ? 1 : 0,
        speedMs.load(std::memory_order_relaxed), targets, observed, hasTemplate, hasGyroTemplate,
        static_cast<unsigned long long>(diagSeenAccel.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagSeenLinear.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagSeenGravity.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagSeenGyro.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagSeenHeading.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagRewroteAccel.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagRewroteLinear.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagRewroteGravity.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagRewroteGyro.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagRewroteHeading.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagGyroSkipped.load(std::memory_order_relaxed)),
        static_cast<unsigned long long>(diagPassthroughUntargeted.load(std::memory_order_relaxed)));
}

int32_t sendEventsHook(
        void* self,
        const ASensorEvent* events,
        size_t count,
        ASensorEvent* scratch,
        const void* flushMap) {
    if (events == nullptr || count == 0) return callOriginalSend(self, events, count, scratch, flushMap);

    const int uid = connectionUid(self);
    observeUid(uid);
    // 每个批次都过一遍诊断（只是为了周期打点，不做任何改写）
    maybeLogDiag();

    bool seenAccel = false;
    bool seenLinear = false;
    bool seenGravity = false;
    bool seenGyro = false;
    bool seenHeading = false;
    for (size_t i = 0; i < count; ++i) {
        const int32_t type = events[i].type;
        if (type == ASENSOR_TYPE_ACCELEROMETER) seenAccel = true;
        else if (type == ASENSOR_TYPE_LINEAR_ACCELERATION) seenLinear = true;
        else if (type == ASENSOR_TYPE_GRAVITY) seenGravity = true;
        else if (type == ASENSOR_TYPE_GYROSCOPE) seenGyro = true;
        else if (motion_gait::isHeadingSensorType(type)) seenHeading = true;
    }
    if (seenAccel) diagSeenAccel.fetch_add(1, std::memory_order_relaxed);
    if (seenLinear) diagSeenLinear.fetch_add(1, std::memory_order_relaxed);
    if (seenGravity) diagSeenGravity.fetch_add(1, std::memory_order_relaxed);
    if (seenGyro) diagSeenGyro.fetch_add(1, std::memory_order_relaxed);
    if (seenHeading) diagSeenHeading.fetch_add(1, std::memory_order_relaxed);

    if (!seenAccel && !seenLinear && !seenGravity && !seenGyro && !seenHeading) {
        return callOriginalSend(self, events, count, scratch, flushMap);
    }

    if (!enabled.load(std::memory_order_relaxed) || uid <= 1000 || !isTargetUid(uid)) {
        diagPassthroughUntargeted.fetch_add(1, std::memory_order_relaxed);
        return callOriginalSend(self, events, count, scratch, flushMap);
    }

    const double speed = speedMs.load(std::memory_order_relaxed);
    if (!(speed > 0.1) || !std::isfinite(speed)) {
        return callOriginalSend(self, events, count, scratch, flushMap);
    }
    const int64_t now = nowNs();
    motion_gait::Parameters gait;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        gait = gaitParameters;
    }
    // A stalled config worker must not leave a permanently moving sensor stream.
    if (now - gait.anchorNs > 1500000000LL || !std::isfinite(gait.steps) ||
        !std::isfinite(gait.cadence) || gait.cadence <= 0) {
        return callOriginalSend(self, events, count, scratch, flushMap);
    }

    std::vector<ASensorEvent> copy(events, events + count);
    bool changed = false;
    for (ASensorEvent& event : copy) {
        if (!isRelevantMotionType(event.type)) continue;
        switch (event.type) {
            case ASENSOR_TYPE_ACCELEROMETER:
                applyUpstreamVibration(event, gait, now);
                diagRewroteAccel.fetch_add(1, std::memory_order_relaxed);
                changed = true;
                break;
            case ASENSOR_TYPE_LINEAR_ACCELERATION:
                applyLinearVibration(event, gait, now);
                diagRewroteLinear.fetch_add(1, std::memory_order_relaxed);
                changed = true;
                break;
            case ASENSOR_TYPE_GRAVITY:
                applyGravity(event);
                diagRewroteGravity.fetch_add(1, std::memory_order_relaxed);
                changed = true;
                break;
            case ASENSOR_TYPE_GYROSCOPE:
                // 没录到陀螺仪曲线时保持系统原值（不写回，也就不算 changed）
                if (applyGyro(event, gait, now)) {
                    diagRewroteGyro.fetch_add(1, std::memory_order_relaxed);
                    changed = true;
                } else {
                    diagGyroSkipped.fetch_add(1, std::memory_order_relaxed);
                }
                break;
            default:
                // 朝向类传感器（旋转矢量/方向）：把设备水平朝向改写成模拟航向。
                // 运动世界这类 App 的方向箭头读姿态不读 GPS bearing。
                if (motion_gait::isHeadingSensorType(event.type)) {
                    const double heading = motion_gait::interpolatedHeading(gait, now);
                    bool rewrote = false;
                    if (heading >= 0.0) {
                        if (event.type == 3 /* TYPE_ORIENTATION（已废弃，NDK 无常量） */) {
                            if (std::isfinite(event.data[0])) {
                                event.data[0] = static_cast<float>(std::fmod(heading, 360.0));
                                rewrote = true;
                            }
                        } else if (motion_gait::rotateQuaternionToHeading(event.data, heading)) {
                            rewrote = true;
                        }
                    }
                    if (rewrote) {
                        diagRewroteHeading.fetch_add(1, std::memory_order_relaxed);
                        changed = true;
                    }
                }
                break;
        }
    }
    if (changed) {
        // sendEvents() is already scoped to one SensorEventConnection, so the
        // private copy can only affect this target client. Other apps receive the
        // original sensor buffer through their own connection.
        return callOriginalSend(self, copy.data(), copy.size(), scratch, flushMap);
    }
    return callOriginalSend(self, events, count, scratch, flushMap);
}

int32_t sendEventsShortHook(void* self, const ASensorEvent* events, size_t count, ASensorEvent* scratch) {
    return sendEventsHook(self, events, count, scratch, nullptr);
}

bool removeInstalledHooks() {
    bool ok = true;
    for (auto it = installedHooks.rbegin(); it != installedHooks.rend();) {
        const bool removed = shadowhook_unhook(it->stub) == 0;
        if (removed) {
            it = decltype(it)(installedHooks.erase(std::next(it).base()));
        } else {
            ok = false;
            ++it;
        }
    }
    return ok;
}

bool addHook(void* address, void* replacement, void** original) {
    void* stub = shadowhook_hook_func_addr_2(address, replacement, original,
                                           SHADOWHOOK_HOOK_WITH_MULTI_MODE);
    if (stub == nullptr) return false;
    installedHooks.push_back({address, stub});
    return *original != nullptr;
}

bool installHooks() {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMutex);
    if (installed.load(std::memory_order_acquire)) return true;
#if !defined(__aarch64__)
    return false;
#endif
    // Do not layer another installation over hooks whose removal failed.
    if (!installedHooks.empty()) return false;
    // Both sensor libraries must use the same hook engine so either can detach safely.
    if (shadowhook_init(SHADOWHOOK_MODE_SHARED, false) != 0) return false;

    void* library = shadowhook_dlopen("libsensorservice.so");
    if (library == nullptr) return false;
    // [PKR110 适配] 与 system_steps.cpp 对齐：某些固件（实测 ColorOS 16.1 / PKR110）不在
    // libsensorservice.so 的动态符号表里导出 SensorEventConnection 的方法，而是拆到
    // libsensorserviceextimpl.so，或只留在 libsensor.so / RTLD_DEFAULT 的全局符号里。
    // 原来的单候选写法会让"步频能装、加速度装不上"这种不对称无声发生。
    void* extLibrary = shadowhook_dlopen("libsensorserviceextimpl.so");
    void* sensorLibrary = shadowhook_dlopen("libsensor.so");

    auto resolve = [](const char* role,
                      std::initializer_list<std::pair<void*, const char*>> candidates) -> void* {
        int tried = 0;
        for (const auto& candidate : candidates) {
            if (candidate.first == nullptr) continue;
            ++tried;
            void* address = shadowhook_dlsym(candidate.first, candidate.second);
            if (address == nullptr) address = dlsym(RTLD_DEFAULT, candidate.second);
            if (address != nullptr) {
                __android_log_print(ANDROID_LOG_INFO, kTag, "symbol %s -> %p (via %s)", role, address,
                                    candidate.second);
                return address;
            }
        }
        __android_log_print(ANDROID_LOG_WARN, kTag, "symbol %s MISSING (tried %d candidate(s))", role, tried);
        return nullptr;
    };

    auto resolveOne = [&](const char* role, const char* symbol) {
        return resolve(role, {{library, symbol}, {sensorLibrary, symbol}, {extLibrary, symbol}});
    };
    const auto send = abi::resolveSend(resolveOne);
    const auto constructor = abi::resolveConstructor(resolveOne);
    const auto destructor = abi::resolveDestructor(resolveOne);
    hookedSendEvents = send.address;
    shadowhook_dlclose(library);
    if (extLibrary != nullptr) shadowhook_dlclose(extLibrary);
    if (sensorLibrary != nullptr) shadowhook_dlclose(sensorLibrary);
    if (hookedSendEvents == nullptr || constructor.address == nullptr || !destructor) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
            "Native sensors disabled: required SensorEventConnection ABI symbols unavailable "
            "(sendEvents=%d ctor=%d dtor=%d)", hookedSendEvents != nullptr, constructor.address != nullptr,
            bool(destructor));
        return false;
    }
    // Existing connections without a captured UID pass through. New connections are tracked
    // without reading private object fields; destruction removes entries before address reuse.
    sendKind = send.kind;
    auto installDestructors = [&] {
        if (destructor.base)
            return addHook(destructor.base, reinterpret_cast<void*>(destructorHook), reinterpret_cast<void**>(&originalDestructor));
        if (!addHook(destructor.complete, reinterpret_cast<void*>(destructorCompleteHook), reinterpret_cast<void**>(&originalDestructorComplete))) return false;
        return destructor.deleting == destructor.complete ||
            addHook(destructor.deleting, reinterpret_cast<void*>(destructorDeletingHook), reinterpret_cast<void**>(&originalDestructorDeleting));
    };
    auto installConstructor = [&] {
        switch (constructor.kind) {
            case abi::ConstructorKind::C1Legacy:
                return addHook(constructor.address, reinterpret_cast<void*>(constructorHook), reinterpret_cast<void**>(&originalConstructor));
            case abi::ConstructorKind::C1Pid:
                return addHook(constructor.address, reinterpret_cast<void*>(constructorPidHook), reinterpret_cast<void**>(&originalConstructorPid));
            case abi::ConstructorKind::C2Legacy:
                return addHook(constructor.address, reinterpret_cast<void*>(constructorBaseHook), reinterpret_cast<void**>(&originalConstructorBase));
            default: return false;
        }
    };
    if (!installDestructors() || !installConstructor() ||
        !(send.kind == abi::SendKind::WithFlush
            ? addHook(send.address, reinterpret_cast<void*>(sendEventsHook), reinterpret_cast<void**>(&originalSendEvents))
            : addHook(send.address, reinterpret_cast<void*>(sendEventsShortHook), reinterpret_cast<void**>(&originalSendShort)))) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Native sensor hook installation failed");
        removeInstalledHooks();
        return false;
    }
    installed.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kTag, "Native sensor hooks installed using ABI symbols");
    return true;
}

void resetState() {
    enabled.store(false, std::memory_order_relaxed);
    speedMs.store(0.0, std::memory_order_relaxed);
    simulatedSteps.store(2350, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lock(stateMutex);
    ++generation;
    targetUids.clear();
    observedUids.clear();
    connectionUids.clear();
    // 卸载后不允许残留旧模板/旧相位偏移
    gaitParameters = motion_gait::Parameters{};
}

}  // namespace

extern "C" [[gnu::visibility("default")]] [[gnu::used]] Loaded
native_init(const NativeAPIEntries* api) {
    return nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_install(
        JNIEnv*, jclass) {
    return installHooks() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_configure(
        JNIEnv* env, jclass, jboolean active, jintArray uids, jdouble speed, jint cadence,
        jlong totalSteps, jdouble phaseSteps, jdouble phaseCadence,
        jlong anchorNs, jlong session, jint level, jfloatArray templateValues,
        jdouble phaseOffset, jdouble yawRad, jfloatArray gyroValues,
        jdouble headingFromDeg, jdouble headingToDeg, jlong headingFromNs, jlong headingToNs) {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMutex);
    if (!installed.load()) return;
    std::unordered_set<int> next;
    if (uids != nullptr) {
        const jsize count = env->GetArrayLength(uids);
        jint* values = env->GetIntArrayElements(uids, nullptr);
        if (values != nullptr) {
            for (jsize i = 0; i < count; ++i) {
                if (values[i] > 1000) next.insert(values[i]);
            }
            env->ReleaseIntArrayElements(uids, values, JNI_ABORT);
        }
    }
    motion_gait::Parameters gait;
    gait.steps = phaseSteps;
    gait.cadence = phaseCadence;
    gait.speed = speed;
    gait.anchorNs = anchorNs;
    gait.session = session;
    gait.level = level;
    gait.phaseOffset = std::isfinite(phaseOffset) ? phaseOffset : 0.0;
    gait.yawRad = std::isfinite(yawRad) ? yawRad : 0.0;
    if (templateValues != nullptr && env->GetArrayLength(templateValues) == 192) {
        gait.gait.resize(192);
        env->GetFloatArrayRegion(templateValues, 0, 192, gait.gait.data());
        if (!std::all_of(gait.gait.begin(), gait.gait.end(), [](float v) { return std::isfinite(v); })) gait.gait.clear();
    }
    if (gyroValues != nullptr && env->GetArrayLength(gyroValues) == 192) {
        gait.gyro.resize(192);
        env->GetFloatArrayRegion(gyroValues, 0, 192, gait.gyro.data());
        if (!std::all_of(gait.gyro.begin(), gait.gyro.end(), [](float v) { return std::isfinite(v); })) gait.gyro.clear();
    }
    // 航向快照：Java 每 50ms 推一拍（上一拍 → 当前拍），原生在两拍间沿短弧插值。
    // 任一端非法（未启用 / 首拍）都置无效 ⇒ 旋转矢量原样放过，不猜航向。
    gait.headingFromDeg = std::isfinite(headingFromDeg) ? static_cast<float>(headingFromDeg) : 0.f;
    gait.headingToDeg = std::isfinite(headingToDeg) ? static_cast<float>(headingToDeg) : 0.f;
    gait.headingFromNs = headingFromNs;
    gait.headingToNs = headingToNs;
    gait.headingValid = active == JNI_TRUE && headingFromNs > 0 && headingToNs > headingFromNs &&
        std::isfinite(headingFromDeg) && std::isfinite(headingToDeg);
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        targetUids.swap(next);
        gaitParameters = std::move(gait);
    }
    speedMs.store(static_cast<double>(speed), std::memory_order_relaxed);
    simulatedSteps.store(static_cast<int64_t>(totalSteps), std::memory_order_relaxed);
    enabled.store(active == JNI_TRUE, std::memory_order_release);
}

extern "C" JNIEXPORT jintArray JNICALL
Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_uids(
        JNIEnv* env, jclass) {
    std::vector<int> values;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        values.assign(observedUids.begin(), observedUids.end());
    }
    std::sort(values.begin(), values.end());
    jintArray result = env->NewIntArray(static_cast<jsize>(values.size()));
    if (result != nullptr && !values.empty()) {
        env->SetIntArrayRegion(result, 0, static_cast<jsize>(values.size()), values.data());
    }
    return result;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_uninstall(
        JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lifecycleLock(lifecycleMutex);
    if (!installed.exchange(false, std::memory_order_acq_rel) && installedHooks.empty()) {
        resetState();
        return JNI_TRUE;
    }

    enabled.store(false, std::memory_order_release);
    const bool ok = removeInstalledHooks();
    // Keep trampolines valid if a backend could not detach a hook.
    resetState();
    return ok ? JNI_TRUE : JNI_FALSE;
}
