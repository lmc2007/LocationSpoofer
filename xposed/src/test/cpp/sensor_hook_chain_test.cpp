#include "sensor_chain_api.h"
#include <shadowhook.h>
#include <android/sensor.h>
#include <cassert>
#include <cstdint>
#include <cstdio>

namespace {
int packageSentinel=83, serviceSentinel, opSentinel, attrSentinel, vttSentinel;
int constructed=0, baseDestroyed=0, completeDestroyed=0, deletingDestroyed=0, sent=0;
int copies=0, destroyedStrings=0;
struct Package {
    const int* value;
    explicit Package(const int* p):value(p) {}
    Package(const Package& p):value(p.value) { ++copies; }
    ~Package() { ++destroyedStrings; }
};
void check(void* object,const void* service,uint32_t uid,int32_t pid,
           const Package& package,bool wake,const void* op,const void* attr) {
    assert(object && service==&serviceSentinel && uid==99910042);
    assert(pid==2345 && package.value==&packageSentinel && *package.value==83);
    assert(wake && op==&opSentinel && attr==&attrSentinel);++constructed;
}
}
// Real non-trivial C++ value arguments, not pointer-shaped fake callers.
extern "C" __attribute__((noinline)) void c1Legacy(void* object,const void* service,uint32_t uid,
        Package package,bool wake,const void* op,const void* attr) {
    check(object,service,uid,2345,package,wake,op,attr);
}
extern "C" __attribute__((noinline)) void c1Pid(void* object,const void* service,uint32_t uid,int32_t pid,
        Package package,bool wake,const void* op,const void* attr) {
    check(object,service,uid,pid,package,wake,op,attr);
}
extern "C" __attribute__((noinline)) void c2Legacy(void* object,const void* vtt,const void* service,uint32_t uid,
        Package package,bool wake,const void* op,const void* attr) {
    assert(vtt==&vttSentinel);check(object,service,uid,2345,package,wake,op,attr);
}
extern "C" __attribute__((noinline)) void d2Target(void* object,const void* vtt) {
    assert(object && vtt==&vttSentinel);++baseDestroyed;
}
extern "C" __attribute__((noinline)) void d1Target(void* object) {
    ++completeDestroyed; d2Target(object,&vttSentinel);
}
extern "C" __attribute__((noinline)) void d0Target(void* object) {
    ++deletingDestroyed; d2Target(object,&vttSentinel); // bypass D1, like the inspected ROM
}
extern "C" __attribute__((noinline)) int sendLongTarget(void* object,const ASensorEvent* events,size_t count,
        ASensorEvent* scratch,const void* flush) {
    assert(object && events && count==2 && scratch && flush==&attrSentinel);++sent;return 47;
}
extern "C" __attribute__((noinline)) int sendShortTarget(void* object,const ASensorEvent* events,size_t count,
        ASensorEvent* scratch) {
    assert(object && events && count==2 && scratch);++sent;return 47;
}
void attach(BackendTestApi* api,void* target,void* proxy,void** next) {
    void* stub=shadowhook_hook_func_addr_2(target,proxy,next,SHADOWHOOK_HOOK_WITH_MULTI_MODE);
    if (!stub) fprintf(stderr,"hook failed: %d %s\n",shadowhook_get_errno(),shadowhook_to_errmsg(shadowhook_get_errno()));
    assert(stub && *next); api->track(target,stub);
}
int main() {
    assert(shadowhook_init(SHADOWHOOK_MODE_SHARED,false)==0);
    BackendTestApi* backends[]={accelTestApi(),stepsTestApi()};
    void* ctorTargets[]={reinterpret_cast<void*>(c1Legacy),reinterpret_cast<void*>(c1Pid),reinterpret_cast<void*>(c2Legacy)};
    void* sendTargets[]={reinterpret_cast<void*>(sendLongTarget),reinterpret_cast<void*>(sendShortTarget)};
    decltype(&c1Legacy) volatile oldCall=c1Legacy;
    decltype(&c1Pid) volatile pidCall=c1Pid;
    decltype(&c2Legacy) volatile baseCall=c2Legacy;
    decltype(&d1Target) volatile completeCall=d1Target;
    decltype(&d0Target) volatile deletingCall=d0Target;
    decltype(&sendLongTarget) volatile longCall=sendLongTarget;
    decltype(&sendShortTarget) volatile shortCall=sendShortTarget;
    int combinations=0;
    for(int ctor=0;ctor<3;++ctor) for(int shortSend=0;shortSend<2;++shortSend)
    for(int fallback=0;fallback<2;++fallback) for(int installOrder=0;installOrder<2;++installOrder)
    for(int removeOrder=0;removeOrder<2;++removeOrder) {
        for(int i=0;i<2;++i) {
            auto* api=backends[i^installOrder];api->start(shortSend);
            attach(api,ctorTargets[ctor],api->ctor[ctor],api->nextCtor[ctor]);
            if (!fallback) attach(api,reinterpret_cast<void*>(d2Target),api->dtor[0],api->nextDtor[0]);
            else {
                attach(api,reinterpret_cast<void*>(d1Target),api->dtor[1],api->nextDtor[1]);
                attach(api,reinterpret_cast<void*>(d0Target),api->dtor[2],api->nextDtor[2]);
            }
            attach(api,sendTargets[shortSend],api->send[shortSend],api->nextSend[shortSend]);
        }
        bool attached[]={true,true};
        for(int phase=0;phase<3;++phase) {
            for(int deletion=0;deletion<2;++deletion) {
                int object=0; Package package(&packageSentinel);
                int before=constructed, oldCopies=copies, oldStrings=destroyedStrings;
                if(ctor==0) oldCall(&object,&serviceSentinel,99910042,package,true,&opSentinel,&attrSentinel);
                if(ctor==1) pidCall(&object,&serviceSentinel,99910042,2345,package,true,&opSentinel,&attrSentinel);
                if(ctor==2) baseCall(&object,&vttSentinel,&serviceSentinel,99910042,package,true,&opSentinel,&attrSentinel);
                assert(constructed==before+1 && copies==oldCopies+1 && destroyedStrings==oldStrings+1);
                for(int i=0;i<2;++i) assert(backends[i]->uid(&object)==(attached[i] ? 99910042 : -1));
                ASensorEvent events[2]{},scratch[2]{};int sentBefore=sent;
                int status=shortSend ? shortCall(&object,events,2,scratch) : longCall(&object,events,2,scratch,&attrSentinel);
                assert(status==47 && sent==sentBefore+1);
                int baseBefore=baseDestroyed, completeBefore=completeDestroyed, deletingBefore=deletingDestroyed;
                if(deletion) deletingCall(&object);else completeCall(&object);
                assert(baseDestroyed==baseBefore+1);
                assert(completeDestroyed==completeBefore+(!deletion) && deletingDestroyed==deletingBefore+deletion);
                for(auto* api:backends) assert(api->uid(&object)==-1);
            }
            if(phase<2) { int which=phase^removeOrder;assert(backends[which]->stop());attached[which]=false; }
        }
        ++combinations;
    }
    assert(combinations==48);
    printf("PASS: %d real backend hook combinations: C1 old/PID + C2 VTT, non-trivial value, D2/D1/D0, long/short send, both install/remove orders, survivor and reinstall\n",combinations);
}
