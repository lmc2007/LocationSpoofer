#pragma once

#include <android/sensor.h>
#include <cstddef>
#include <cstdint>

// Private SensorService ABI, limited to the arm64 profiles admitted by the caller.
// String8 is non-trivial: the ABI passes the value indirectly, not as a char*.
// These definitions are shared; each backend still owns its own next/trampoline.
namespace sensor_connection_abi {
using Constructor = void (*)(void*, const void*, uint32_t, void*, bool, const void*, const void*);
using ConstructorPid = void (*)(void*, const void*, uint32_t, int32_t, void*, bool, const void*, const void*);
using ConstructorBase = void (*)(void*, const void* /* VTT */, const void*, uint32_t,
                                 void*, bool, const void*, const void*);
using DestructorBase = void (*)(void*, const void* /* opaque VTT, possibly optimized out */);
using DestructorComplete = void (*)(void*);
using Send = int32_t (*)(void*, const ASensorEvent*, size_t, ASensorEvent*, const void*);
using SendShort = int32_t (*)(void*, const ASensorEvent*, size_t, ASensorEvent*);
using Enable = int32_t (*)(void*, int, bool, int64_t, int64_t, int);
using EnableExtra = int32_t (*)(void*, int, bool, int64_t, int64_t, int, bool);

inline constexpr char kConstructor[] = "_ZN7android13SensorService21SensorEventConnectionC1ERKNS_2spIS0_EEjNS_7String8EbRKNS_8String16ES9_";
inline constexpr char kConstructorPid[] = "_ZN7android13SensorService21SensorEventConnectionC1ERKNS_2spIS0_EEjiNS_7String8EbRKNS_8String16ES9_";
inline constexpr char kConstructorBase[] = "_ZN7android13SensorService21SensorEventConnectionC2ERKNS_2spIS0_EEjNS_7String8EbRKNS_8String16ES9_";
inline constexpr char kDestructorBase[] = "_ZN7android13SensorService21SensorEventConnectionD2Ev";
inline constexpr char kDestructorComplete[] = "_ZN7android13SensorService21SensorEventConnectionD1Ev";
inline constexpr char kDestructorDeleting[] = "_ZN7android13SensorService21SensorEventConnectionD0Ev";
inline constexpr char kSend[] = "_ZN7android13SensorService21SensorEventConnection10sendEventsEPK15sensors_event_tmPS2_PKNS_2wpIKS1_EE";
inline constexpr char kSendShort[] = "_ZN7android13SensorService21SensorEventConnection10sendEventsEPK15sensors_event_tmPS2_";
inline constexpr char kEnable[] = "_ZN7android13SensorService21SensorEventConnection13enableDisableEiblli";
inline constexpr char kEnableExtra[] = "_ZN7android13SensorService21SensorEventConnection13enableDisableEibllib";

enum class ConstructorKind { Missing, C1Legacy, C1Pid, C2Legacy };
struct ConstructorSelection { void* address = nullptr; ConstructorKind kind = ConstructorKind::Missing; };
template<class Resolve> ConstructorSelection resolveConstructor(Resolve&& resolve) {
    void* pid = resolve("C1(uid,pid)", kConstructorPid);
    void* legacy = resolve("C1(uid)", kConstructor);
    // Two independently callable overloads need a separately verified coverage policy.
    if (pid && legacy) return {};
    if (pid) return {pid, ConstructorKind::C1Pid};
    if (legacy) return {legacy, ConstructorKind::C1Legacy};
    if (void* base = resolve("C2(uid,VTT)", kConstructorBase)) return {base, ConstructorKind::C2Legacy};
    // No PID-bearing C2 was found in the inspected ROM. Do not invent that fallback.
    return {};
}

struct DestructorSelection {
    void* base = nullptr;
    void* complete = nullptr;
    void* deleting = nullptr;
    explicit operator bool() const { return base || (complete && deleting); }
};
template<class Resolve> DestructorSelection resolveDestructor(Resolve&& resolve) {
    if (void* base = resolve("D2", kDestructorBase)) return {base, nullptr, nullptr};
    // D0 may bypass D1. A single arbitrary fallback cannot cover both lifetimes.
    return {nullptr, resolve("D1", kDestructorComplete), resolve("D0", kDestructorDeleting)};
}

enum class SendKind { WithFlush, WithoutFlush };
struct SendSelection { void* address; SendKind kind; };
template<class Resolve> SendSelection resolveSend(Resolve&& resolve) {
    if (void* p = resolve("sendEvents(flush)", kSend)) return {p, SendKind::WithFlush};
    return {resolve("sendEvents(short)", kSendShort), SendKind::WithoutFlush};
}
enum class EnableKind { Plain, ExtraBool };
struct EnableSelection { void* address; EnableKind kind; };
template<class Resolve> EnableSelection resolveEnable(Resolve&& resolve) {
    if (void* p = resolve("enableDisable", kEnable)) return {p, EnableKind::Plain};
    return {resolve("enableDisable(extra bool)", kEnableExtra), EnableKind::ExtraBool};
}
struct ConstructionTicket { uint64_t generation; bool active; };
} // namespace sensor_connection_abi
