#pragma once
#include "sensor_chain_api.h"
#ifdef TEST_STEPS_BACKEND
#include "../../main/cpp/system_steps.cpp"
#else
#include "../../main/cpp/location_accel.cpp"
#endif
namespace {
void startBackend(bool shortSend) {
    sendKind=shortSend ? abi::SendKind::WithoutFlush : abi::SendKind::WithFlush;
    installed=true; enabled=false;
}
void trackStub(void* address,void* stub) {
#ifdef TEST_STEPS_BACKEND
    hookStubs.push_back(stub);
#else
    installedHooks.push_back({address,stub});
#endif
}
bool stopBackend() {
#ifdef TEST_STEPS_BACKEND
    return Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_uninstall(nullptr,nullptr);
#else
    return Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_uninstall(nullptr,nullptr);
#endif
}
int lookupUid(void* p) {
    std::lock_guard<std::mutex> lock(stateMutex);
    auto it=connectionUids.find(p);return it==connectionUids.end() ? -1 : it->second;
}
BackendTestApi api{
    {reinterpret_cast<void*>(constructorHook),reinterpret_cast<void*>(constructorPidHook),reinterpret_cast<void*>(constructorBaseHook)},
    {reinterpret_cast<void**>(&originalConstructor),reinterpret_cast<void**>(&originalConstructorPid),reinterpret_cast<void**>(&originalConstructorBase)},
    {reinterpret_cast<void*>(destructorHook),reinterpret_cast<void*>(destructorCompleteHook),reinterpret_cast<void*>(destructorDeletingHook)},
    {reinterpret_cast<void**>(&originalDestructor),reinterpret_cast<void**>(&originalDestructorComplete),reinterpret_cast<void**>(&originalDestructorDeleting)},
#ifdef TEST_STEPS_BACKEND
    {reinterpret_cast<void*>(sendHook),reinterpret_cast<void*>(sendShortHook)},
    {reinterpret_cast<void**>(&originalSend),reinterpret_cast<void**>(&originalSendShort)},
#else
    {reinterpret_cast<void*>(sendEventsHook),reinterpret_cast<void*>(sendEventsShortHook)},
    {reinterpret_cast<void**>(&originalSendEvents),reinterpret_cast<void**>(&originalSendShort)},
#endif
    startBackend,trackStub,stopBackend,lookupUid
};
}
#ifdef TEST_STEPS_BACKEND
BackendTestApi* stepsTestApi() { return &api; }
#else
BackendTestApi* accelTestApi() { return &api; }
#endif
