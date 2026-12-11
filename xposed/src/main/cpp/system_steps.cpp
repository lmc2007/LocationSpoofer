#include "sensor_connection_abi.h"
#include <jni.h>
#include <android/log.h>
#include <android/sensor.h>
#include <shadowhook.h>
#include <dlfcn.h>
#include <link.h>
#include <time.h>
#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <memory>
#include <mutex>
#include <initializer_list>
#include <utility>
#include <unordered_map>
#include <unordered_set>
#include <vector>

static_assert(sizeof(ASensorEvent) == 104, "SensorService event ABI mismatch");
static_assert(offsetof(ASensorEvent, u64.step_counter) == 24, "Step counter payload ABI mismatch");

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LS-SystemSteps", __VA_ARGS__)
#define EXPORT extern "C" __attribute__((visibility("default"), used))
static std::atomic<bool> installed{false};
static std::vector<void*> hookStubs;
static std::unordered_map<void*, int> connectionUids;
namespace abi = sensor_connection_abi;
using Constructor = abi::Constructor;
static Constructor originalConstructor;
static abi::ConstructorPid originalConstructorPid;
static abi::ConstructorBase originalConstructorBase;
static abi::DestructorComplete originalDestructorComplete;
static abi::DestructorComplete originalDestructorDeleting;
static void (*originalDestructor)(void*, const void*);
using Send = abi::Send;
using Enable = abi::Enable;
static Send originalSend;
static Enable originalEnable;
static abi::SendShort originalSendShort;
static abi::SendKind sendKind = abi::SendKind::WithFlush;
static abi::EnableExtra originalEnableExtra;
static abi::EnableKind enableKind = abi::EnableKind::Plain;
static int callOriginalSend(void* object, const ASensorEvent* input, size_t count,
                            ASensorEvent* scratch, const void* flushMap) {
    if (sendKind == abi::SendKind::WithoutFlush) return originalSendShort(object,input,count,scratch);
    return originalSend(object,input,count,scratch,flushMap);
}
static void* (*createWeak)(void*, const void*);
static void (*decWeak)(void*, const void*);
static bool (*promote)(void*, const void*);
static void (*decStrong)(void*, const void*);

static int64_t nowNs() {
    timespec t{}; clock_gettime(CLOCK_BOOTTIME, &t);
    return int64_t(t.tv_sec) * 1000000000LL + t.tv_nsec;
}
static void* refBase(void* connection) {
    // arm64 Itanium ABI: first virtual base (RefBase) offset in the dynamic vtable.
    // This is not a firmware object-field offset. Unsupported layouts fail closed.
    auto table = *reinterpret_cast<ptrdiff_t**>(connection);
    auto offset = table[-3];
    if (offset < 0 || offset > 4096 || offset % alignof(void*) != 0) return nullptr;
    return static_cast<char*>(connection) + offset;
}
struct Connection {
    void* object;
    void* base;
    void* weak;
    int uid;
    std::unordered_set<int> handles;
    int64_t registeredNs;
    uint64_t realCounter = 0;
    bool counterKnown = false;
    uint64_t counter = 0;
    bool announceCounter = true;
    bool wasActive = false;
    int pendingRegistrations = 0;
    // [PKR110 适配] 生理速率闸：任何相位跳变（换会话、配置重发、时钟回拨）都不允许被
    // 宿主当成真实步——真人在快跑上限也只有 ~3.3 步/秒，这里留到 4 步/秒。
    int64_t rateWindowNs = 0;
    int stepsInWindow = 0;

    Connection(void* p, int u) : object(p), base(refBase(p)), uid(u), registeredNs(nowNs()) {
        weak = base ? createWeak(base, this) : nullptr;
    }
    ~Connection() { if (weak) decWeak(weak, this); }
};
static std::mutex stateMutex;
// Prevents a stop/target change from completing while an old tick is still delivering.
static std::mutex tickMutex;
// Changes on every uninstall; a registration already in the system may finish later.
static uint64_t generation = 0;
static std::unordered_map<void*, std::shared_ptr<Connection>> connections;
static std::unordered_map<int,int> sensorTypes;
static std::unordered_set<int> targets;
static bool enabled = false;
static int64_t deadlineNs = 0;
static uint64_t emitted = 0;
static uint64_t suppressed = 0;
static uint64_t rateLimited = 0;
// 生理速率上限（步/秒）：真人快跑约 3.3，这里给到 4 作为"绝不允许超过"的硬闸
static constexpr int kMaxStepsPerSecond = 4;
// 单次 tick 最多接受多少步（tick 由 Kotlin 侧 20ms 一次驱动）
static constexpr int kMaxStepsPerTick = 8;
static bool activeLocked(int uid) {
    return installed.load() && enabled && nowNs() < deadlineNs && targets.count(uid);
}

static abi::ConstructionTicket beginConstruction() {
    std::lock_guard<std::mutex> lock(stateMutex);
    return {generation, installed.load()};
}
static void finishConstruction(void* self, uint32_t uid, abi::ConstructionTicket ticket) {
    std::lock_guard<std::mutex> lock(stateMutex);
    if (ticket.active && installed.load() && ticket.generation == generation)
        connectionUids[self] = int(uid);
}
static void constructorHook(void* self, const void* service, uint32_t uid, void* packageName,
                            bool wakeUp, const void* opPackage, const void* attribution) {
    const auto ticket = beginConstruction();
    originalConstructor(self, service, uid, packageName, wakeUp, opPackage, attribution);
    finishConstruction(self, uid, ticket);
}
static void constructorPidHook(void* self, const void* service, uint32_t uid, int32_t pid,
                               void* packageName, bool wakeUp, const void* opPackage, const void* attribution) {
    const auto ticket = beginConstruction();
    originalConstructorPid(self, service, uid, pid, packageName, wakeUp, opPackage, attribution);
    finishConstruction(self, uid, ticket);
}
static void constructorBaseHook(void* self, const void* vtt, const void* service, uint32_t uid,
                                void* packageName, bool wakeUp, const void* opPackage, const void* attribution) {
    const auto ticket = beginConstruction();
    originalConstructorBase(self, vtt, service, uid, packageName, wakeUp, opPackage, attribution);
    finishConstruction(self, uid, ticket);
}
static void forgetConnection(void* self) {
    std::shared_ptr<Connection> removed;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        connectionUids.erase(self);
        auto it = connections.find(self);
        if (it != connections.end()) { removed = std::move(it->second); connections.erase(it); }
    }
    removed.reset();
}
static void destructorHook(void* self, const void* vtt) {
    forgetConnection(self);
    originalDestructor(self, vtt);
}
static void destructorCompleteHook(void* self) {
    forgetConnection(self);
    originalDestructorComplete(self);
}
static void destructorDeletingHook(void* self) {
    forgetConnection(self);
    originalDestructorDeleting(self);
}

static int enableCommon(void* object, int handle, bool on, int64_t period, int64_t latency, int flags, bool extra) {
    std::shared_ptr<Connection> registering;
    std::shared_ptr<Connection> removed;
    uint64_t registrationGeneration;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        registrationGeneration = generation;
        auto known = connectionUids.find(object);
        int uid = known == connectionUids.end() ? -1 : known->second;
        if (installed.load() && on && sensorTypes.count(handle) && uid % 100000 >= 10000 && uid % 100000 < 90000) {
            auto it = connections.find(object);
            if (it != connections.end()) registering = it->second;
            else {
                auto candidate = std::make_shared<Connection>(object, uid);
                // Failure must pass through the very first real batch, before any tick.
                if (candidate->weak) {
                    registering = std::move(candidate);
                    connections.emplace(object, registering);
                }
            }
            if (registering) ++registering->pendingRegistrations;
        }
    }
    // Always let the real service authorize and complete registration first.
    // The provisional entry records the real counter and suppresses targeted step data.
    // Original sendEvents still applies subscription and permission checks.
    int result = enableKind == abi::EnableKind::ExtraBool
        ? originalEnableExtra(object, handle, on, period, latency, flags, extra)
        : originalEnable(object, handle, on, period, latency, flags);
    std::lock_guard<std::mutex> lock(stateMutex);
    if (!installed.load() || registrationGeneration != generation) return result;
    if (registering) {
        --registering->pendingRegistrations;
        auto current = connections.find(object);
        if (result != 0 && registering->handles.empty() && registering->pendingRegistrations == 0 &&
            current != connections.end() && current->second == registering) connections.erase(current);
    }
    if (result != 0) return result;
    if (!sensorTypes.count(handle)) return result;
    auto known = connectionUids.find(object);
    int uid = known == connectionUids.end() ? -1 : known->second;
    if (uid % 100000 < 10000 || uid % 100000 >= 90000) return result;
    if (on) {
        auto current = connections.find(object);
        // Do not resurrect a failed/dead weak reference or a previous object at this address.
        if (!registering || current == connections.end() || current->second != registering ||
            registering->uid != uid || !registering->weak) return result;
        auto& entry = current->second;
        if (entry->handles.insert(handle).second && sensorTypes.at(handle) == ASENSOR_TYPE_STEP_COUNTER)
            entry->announceCounter = true;
        entry->registeredNs = nowNs();
        LOGI("registered uid=%d handle=%d", uid, handle);
    } else {
        auto it = connections.find(object);
        if (it != connections.end()) {
            it->second->handles.erase(handle);
            if (it->second->handles.empty() && it->second->pendingRegistrations == 0) {
                removed = std::move(it->second);
                connections.erase(it);
            }
        }
    }
    return result;
}

static int enableHook(void* object, int handle, bool on, int64_t period, int64_t latency, int flags) {
    return enableCommon(object,handle,on,period,latency,flags,false);
}
static int enableExtraHook(void* object, int handle, bool on, int64_t period, int64_t latency, int flags, bool extra) {
    return enableCommon(object,handle,on,period,latency,flags,extra);
}

static int sendHook(void* object, const ASensorEvent* input, size_t count,
                    ASensorEvent* scratch, const void* flushMap) {
    if (!input || count == 0 || count > 4096) return callOriginalSend(object, input, count, scratch, flushMap);
    bool replace = false;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        auto it = connections.find(object);
        if (it != connections.end()) {
            auto& state = *it->second;
            replace = state.weak && activeLocked(state.uid) &&
                (!state.handles.empty() || state.pendingRegistrations > 0);
            for (size_t i=0; i<count; ++i) {
                if (input[i].type == ASENSOR_TYPE_STEP_COUNTER && (!replace || !state.counterKnown)) {
                    state.realCounter = input[i].u64.step_counter;
                    state.counterKnown = true;
                }
            }
        }
    }
    // Never change metadata, flush mapping indexes, other sensors or untargeted clients.
    // This path normally has scratch (service filtering). If it doesn't, pass through.
    if (!replace || !scratch || !input || count == 0 || count > 4096)
        return callOriginalSend(object, input, count, scratch, flushMap);
    std::vector<ASensorEvent> filtered(input, input + count);
    uint64_t removed = 0;
    for (auto& event : filtered) {
        if (event.type == ASENSOR_TYPE_STEP_COUNTER || event.type == ASENSOR_TYPE_STEP_DETECTOR) {
            // The original subscription filter discards unknown handles. Keep array indexes intact.
            event.sensor = -1; ++removed;
        }
    }
    if (removed) { std::lock_guard<std::mutex> lock(stateMutex); suppressed += removed; }
    return callOriginalSend(object, filtered.data(), count, scratch, flushMap);
}


static int sendShortHook(void* object,const ASensorEvent* input,size_t count,ASensorEvent* scratch) {
    return sendHook(object,input,count,scratch,nullptr);
}

EXPORT jboolean Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_install(
        JNIEnv* env, jclass, jintArray handles, jintArray types) {
#if !defined(__aarch64__)
    (void)env; (void)handles; (void)types;
    return false;
#else
    std::lock_guard<std::mutex> tickLock(tickMutex);
    if (installed) return true;
    if (!hookStubs.empty()) return false;
    if (!handles || !types) return false;
    if (shadowhook_init(SHADOWHOOK_MODE_SHARED, false) != 0) {
        LOGI("disabled: shadowhook_init failed");
        return false;
    }
    void* library = shadowhook_dlopen("libsensorservice.so");
    void* utils = shadowhook_dlopen("libutils.so");
    // [PKR110 适配] 额外候选库：OPPO 把 SensorService 扩展拆到 libsensorserviceextimpl.so，
    // 客户端 AIDL 在 libsensor.so。某些固件把内部类符号放在这些库里。
    void* ext = shadowhook_dlopen("libsensorserviceextimpl.so");
    void* sensor = shadowhook_dlopen("libsensor.so");
    LOGI("libs: sensorservice=%p utils=%p extimpl=%p sensor=%p", library, utils, ext, sensor);
    if (!library || !utils) {
        if (library) shadowhook_dlclose(library);
        if (utils) shadowhook_dlclose(utils);
        if (ext) shadowhook_dlclose(ext);
        if (sensor) shadowhook_dlclose(sensor);
        LOGI("disabled: required libraries unavailable");
        return false;
    }

    // [PKR110 适配] 逐符号解析 + 多候选：固件间经常只差一个重载/一个限定名，
    // 逐个尝试并在失败时打印角色名，便于直接定位缺失接口（ColorOS 16.1 上
    // SensorEventConnection 的符号并不在动态符号表里，这里的结果就是判据）。
    auto resolve = [](const char* role,
                      std::initializer_list<std::pair<void*, const char*>> cands) -> void* {
        int tried = 0;
        for (const auto& c : cands) {
            if (!c.first) continue;
            ++tried;
            void* p = shadowhook_dlsym(c.first, c.second);
            if (!p) p = dlsym(RTLD_DEFAULT, c.second);
            if (p) {
                LOGI("symbol %s -> %p (via %s)", role, p, c.second);
                return p;
            }
        }
        LOGI("symbol %s MISSING (tried %d candidate(s))", role, tried);
        return nullptr;
    };

    auto resolveOne = [&](const char* role, const char* symbol) {
        return resolve(role, {{library, symbol}, {sensor, symbol}, {ext, symbol}});
    };
    const auto send = abi::resolveSend(resolveOne);
    const auto enable = abi::resolveEnable(resolveOne);
    const auto ctor = abi::resolveConstructor(resolveOne);
    const auto dtor = abi::resolveDestructor(resolveOne);
    createWeak = reinterpret_cast<decltype(createWeak)>(resolve("RefBase::createWeak",
        {{utils, "_ZNK7android7RefBase10createWeakEPKv"}, {library, "_ZNK7android7RefBase10createWeakEPKv"}}));
    decWeak = reinterpret_cast<decltype(decWeak)>(resolve("RefBase::decWeak",
        {{utils, "_ZN7android7RefBase12weakref_type7decWeakEPKv"}, {library, "_ZN7android7RefBase12weakref_type7decWeakEPKv"}}));
    promote = reinterpret_cast<decltype(promote)>(resolve("RefBase::attemptIncStrong",
        {{utils, "_ZN7android7RefBase12weakref_type16attemptIncStrongEPKv"}, {library, "_ZN7android7RefBase12weakref_type16attemptIncStrongEPKv"}}));
    decStrong = reinterpret_cast<decltype(decStrong)>(resolve("RefBase::decStrong",
        {{utils, "_ZNK7android7RefBase9decStrongEPKv"}, {library, "_ZNK7android7RefBase9decStrongEPKv"}}));
    shadowhook_dlclose(library); shadowhook_dlclose(utils);
    if (ext) shadowhook_dlclose(ext);
    if (sensor) shadowhook_dlclose(sensor);
    if (!send.address || !enable.address || !ctor.address || !dtor || !createWeak || !decWeak || !promote || !decStrong) {
        LOGI("disabled: required SensorService/RefBase ABI symbols unavailable "
             "(send=%d enable=%d ctor=%d dtor=%d weak=%d decWeak=%d promote=%d decStrong=%d)",
             send.address != nullptr, enable.address != nullptr, ctor.address != nullptr, bool(dtor),
             createWeak != nullptr, decWeak != nullptr, promote != nullptr, decStrong != nullptr);
        return false;
    }
    auto n = env->GetArrayLength(handles);
    if (n != env->GetArrayLength(types) || n == 0 || n > 16) {
        LOGI("invalid sensor arrays: handles=%d types=%d", n, env->GetArrayLength(types));
        return false;
    }
    std::vector<jint> h(n), t(n);
    env->GetIntArrayRegion(handles, 0, n, h.data());
    env->GetIntArrayRegion(types, 0, n, t.data());
    std::unordered_map<int, int> nextTypes;
    for (int i=0;i<n;++i) {
        if (h[i] < 0 || (t[i] != ASENSOR_TYPE_STEP_COUNTER && t[i] != ASENSOR_TYPE_STEP_DETECTOR)) return false;
        if (!nextTypes.emplace(h[i], t[i]).second) return false;
    }
    { std::lock_guard<std::mutex> lock(stateMutex); sensorTypes.swap(nextTypes); }
    auto hook = [](void* address, void* proxy, void** original) {
        void* stub = shadowhook_hook_func_addr_2(address, proxy, original, SHADOWHOOK_HOOK_WITH_MULTI_MODE);
        if (stub) hookStubs.push_back(stub);
        return stub && *original;
    };
    sendKind = send.kind;
    enableKind = enable.kind;
    auto installDestructors = [&] {
        if (dtor.base) return hook(dtor.base, reinterpret_cast<void*>(destructorHook), reinterpret_cast<void**>(&originalDestructor));
        if (!hook(dtor.complete, reinterpret_cast<void*>(destructorCompleteHook), reinterpret_cast<void**>(&originalDestructorComplete))) return false;
        return dtor.deleting == dtor.complete ||
            hook(dtor.deleting, reinterpret_cast<void*>(destructorDeletingHook), reinterpret_cast<void**>(&originalDestructorDeleting));
    };
    auto installConstructor = [&] {
        switch (ctor.kind) {
            case abi::ConstructorKind::C1Legacy:
                return hook(ctor.address, reinterpret_cast<void*>(constructorHook), reinterpret_cast<void**>(&originalConstructor));
            case abi::ConstructorKind::C1Pid:
                return hook(ctor.address, reinterpret_cast<void*>(constructorPidHook), reinterpret_cast<void**>(&originalConstructorPid));
            case abi::ConstructorKind::C2Legacy:
                return hook(ctor.address, reinterpret_cast<void*>(constructorBaseHook), reinterpret_cast<void**>(&originalConstructorBase));
            default: return false;
        }
    };
    if (!installDestructors() || !installConstructor() ||
        !(send.kind == abi::SendKind::WithFlush
            ? hook(send.address, reinterpret_cast<void*>(sendHook), reinterpret_cast<void**>(&originalSend))
            : hook(send.address, reinterpret_cast<void*>(sendShortHook), reinterpret_cast<void**>(&originalSendShort))) ||
        !(enable.kind == abi::EnableKind::Plain
            ? hook(enable.address, reinterpret_cast<void*>(enableHook), reinterpret_cast<void**>(&originalEnable))
            : hook(enable.address, reinterpret_cast<void*>(enableExtraHook), reinterpret_cast<void**>(&originalEnableExtra)))) {
        for (auto it=hookStubs.begin(); it!=hookStubs.end();) {
            if (shadowhook_unhook(*it)==0) it=hookStubs.erase(it); else ++it;
        }
        LOGI("step hook installation failed; disabled");
        return false;
    }
    installed = true;
    LOGI("installed using SensorService ABI symbols; sensors=%d", n);
    return true;
#endif
}

EXPORT jintArray Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_uids(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lock(stateMutex);
    std::unordered_set<int> unique;
    for (const auto& item : connections) unique.insert(item.second->uid);
    std::vector<jint> result(unique.begin(), unique.end());
    auto array = env->NewIntArray(result.size());
    env->SetIntArrayRegion(array, 0, result.size(), result.data());
    return array;
}

static void dispatchTick(bool on, const std::vector<jint>& uids, jlong total, const std::vector<jlong>& times) {
    std::lock_guard<std::mutex> tickLock(tickMutex);
    if (!installed.load()) return;
    const int64_t now = nowNs();
    if (static_cast<int>(times.size()) > kMaxStepsPerTick || total < 0) return;
    std::vector<std::shared_ptr<Connection>> snapshot;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        enabled = on; targets = {uids.begin(), uids.end()}; deadlineNs = now + 1500000000LL;
        for (auto& item : connections) snapshot.push_back(item.second);
    }
    for (auto& state : snapshot) {
        // A weak reference never keeps a dead application's connection alive.
        if (!state->weak || !promote(state->weak, state.get())) {
            std::lock_guard<std::mutex> lock(stateMutex);
            auto it = connections.find(state->object);
            if (it != connections.end() && it->second == state) connections.erase(it);
            continue;
        }
        std::vector<ASensorEvent> events;
        {
            std::lock_guard<std::mutex> lock(stateMutex);
            bool active = activeLocked(state->uid) && !state->handles.empty();
            if (active && !state->wasActive) {
                state->counter = std::max(state->counter, state->realCounter);
                state->announceCounter = true;
                state->registeredNs = now;
                // 速率窗口按会话重置：新会话不该继承上一会话的配额
                state->rateWindowNs = now;
                state->stepsInWindow = 0;
            }
            state->wasActive = active;
            auto append = [&](int type, int64_t stamp) {
                for (int handle : state->handles) if (sensorTypes.at(handle) == type) {
                    ASensorEvent event{}; event.version=sizeof(event); event.sensor=handle;
                    event.type=type; event.timestamp=stamp;
                    if (type == ASENSOR_TYPE_STEP_COUNTER) event.u64.step_counter=state->counter;
                    else event.data[0]=1.0f;
                    events.push_back(event);
                }
            };
            if (active) {
                bool crossed = false;
                // Count only emitted crossings, not elapsed paused time or a reset absolute phase.
                for (auto time : times) {
                    if (!(time > state->registeredNs && time <= now && now - time <= 2000000000LL)) continue;
                    // [PKR110 适配] 生理速率闸：滑动 1 秒窗口内最多 kMaxStepsPerSecond 步。
                    // 越界事件直接丢弃（并推进 registeredNs，避免被反复重试），
                    // 这样即使相位发生跳变，宿主最多也只会看到 4 步/秒。
                    if (now - state->rateWindowNs >= 1000000000LL) {
                        state->rateWindowNs = now;
                        state->stepsInWindow = 0;
                    }
                    if (state->stepsInWindow >= kMaxStepsPerSecond) {
                        ++rateLimited;
                        state->registeredNs = time;
                        continue;
                    }
                    ++state->stepsInWindow;
                    crossed = true;
                    ++state->counter;
                    append(ASENSOR_TYPE_STEP_COUNTER, time);
                    append(ASENSOR_TYPE_STEP_DETECTOR, time);
                    state->registeredNs = time; // Reject duplicate or out-of-order crossings.
                }
                if (state->announceCounter && !crossed) append(ASENSOR_TYPE_STEP_COUNTER, now);
                state->announceCounter = false;
            }
        }
        if (!events.empty()) {
            std::vector<ASensorEvent> scratch(events.size());
            // Non-null scratch preserves the original subscription, AppOps, first-flush,
            // sensor privacy, UID activity and back-pressure checks in sendEvents.
            int result = callOriginalSend(state->object, events.data(), events.size(), scratch.data(), nullptr);
            if (result == 0) { std::lock_guard<std::mutex> lock(stateMutex); emitted += events.size(); }
        }
        // No stateMutex held: final release may invoke service cleanup/destruction.
        decStrong(state->base, state.get());
    }
}

EXPORT void Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_tick(
        JNIEnv* env, jclass, jboolean on, jintArray allowed, jlong total, jlongArray timestamps) {
    if (!allowed || !timestamps || env->GetArrayLength(timestamps) > 8) return;
    std::vector<jint> uids(env->GetArrayLength(allowed));
    env->GetIntArrayRegion(allowed,0,uids.size(),uids.data());
    std::vector<jlong> times(env->GetArrayLength(timestamps));
    env->GetLongArrayRegion(timestamps,0,times.size(),times.data());
    dispatchTick(on, uids, total, times);
}

EXPORT jlongArray Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_stats(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> lock(stateMutex);
    // [0]=installed [1]=connections [2]=emitted [3]=suppressed [4]=rateLimited（被速率闸丢弃的越界事件）
    jlong values[] = {jlong(installed.load()),jlong(connections.size()),jlong(emitted),jlong(suppressed),jlong(rateLimited)};
    auto result=env->NewLongArray(5); env->SetLongArrayRegion(result,0,5,values); return result;
}

EXPORT jboolean Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_uninstall(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> tickLock(tickMutex);
    installed.store(false);
    std::unordered_map<void*, std::shared_ptr<Connection>> removed;
    {
        std::lock_guard<std::mutex> lock(stateMutex);
        ++generation;
        enabled=false; targets.clear(); deadlineNs=0;
        removed.swap(connections); connectionUids.clear();
    }
    for (auto it=hookStubs.begin(); it!=hookStubs.end();) {
        if (shadowhook_unhook(*it)==0) it=hookStubs.erase(it); else ++it;
    }
    removed.clear();
    return hookStubs.empty();
}
