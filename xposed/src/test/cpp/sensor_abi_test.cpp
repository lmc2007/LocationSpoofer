// Compile separately for each production backend. No system service is loaded.
#include <shadowhook.h>
static bool failUnhook = false;
static int testUnhook(void* stub) { return failUnhook ? -1 : shadowhook_unhook(stub); }
#define shadowhook_unhook testUnhook
#ifdef TEST_STEPS_BACKEND
#include "../../main/cpp/system_steps.cpp"
#else
#include "../../main/cpp/location_accel.cpp"
#endif
#undef shadowhook_unhook
#include <cassert>
#include <cstdio>
#include <condition_variable>
#include <future>
#include <chrono>
#include <string>

namespace {
struct RefFixture { virtual ~RefFixture() = default; uint64_t refs = 0; };
struct BinderFixture { virtual ~BinderFixture() = default; uint64_t binder = 0; };
struct ObjectFixture : BinderFixture, virtual RefFixture { uint64_t payload[3]{}; };
using PidCall = void (*)(void*, const void*, uint32_t, int32_t, void*, bool, const void*, const void*);
struct Arguments {
    void* self; const void* service; uint32_t uid; int32_t pid;
    void* package; bool wake; const void* op; const void* attr;
} received{};
int calls = 0;
#ifdef TEST_STEPS_BACKEND
int deliveredSensor = -999;
#else
float deliveredValue = 0;
#endif
int serviceValue, packageValue, opValue, attrValue;
int vttValue;
const void* receivedVtt = nullptr;
using BaseCall = void (*)(void*, const void*, const void*, uint32_t, void*, bool, const void*, const void*);
std::mutex constructorMutex;
std::condition_variable constructorCondition;
bool blocked = false, entered = false;

void capturePid(void* self, const void* service, uint32_t uid, int32_t pid,
                void* package, bool wake, const void* op, const void* attr) {
    received = {self, service, uid, pid, package, wake, op, attr}; ++calls;
    std::unique_lock<std::mutex> lock(constructorMutex);
    entered = true; constructorCondition.notify_all();
    constructorCondition.wait(lock, [] { return !blocked; });
}
void captureLegacy(void* self, const void* service, uint32_t uid, void* package,
                   bool wake, const void* op, const void* attr) {
    capturePid(self, service, uid, -1, package, wake, op, attr);
}
void captureBase(void* self,const void* vtt,const void* service,uint32_t uid,
                 void* package,bool wake,const void* op,const void* attr) {
    receivedVtt=vtt; capturePid(self,service,uid,-1,package,wake,op,attr);
}
void uninstallBackend() {
#ifdef TEST_STEPS_BACKEND
    assert(Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_uninstall(nullptr,nullptr));
#else
    assert(Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_uninstall(nullptr,nullptr));
#endif
}
void checkArguments(void* self, uint32_t uid, int32_t pid, bool wake) {
    assert(received.self == self && received.service == &serviceValue);
    assert(received.uid == uid && received.pid == pid);
    assert(received.package == &packageValue && received.wake == wake);
    assert(received.op == &opValue && received.attr == &attrValue);
}
void pidCase() {
    ObjectFixture first, second;
    installed = true; calls = 0;
    originalConstructorPid = capturePid;
    PidCall volatile proxy = constructorPidHook;
    proxy(&first, &serviceValue, 99910042, 2345, &packageValue, true, &opValue, &attrValue);
    checkArguments(&first, 99910042, 2345, true);
    proxy(&second, &serviceValue, 99910042, 6789, &packageValue, false, &opValue, &attrValue);
    checkArguments(&second, 99910042, 6789, false);
    assert(calls == 2 && connectionUids.at(&first) == 99910042 && connectionUids.at(&second) == 99910042);
    ObjectFixture other;
    proxy(&other,&serviceValue,10043,9876,&packageValue,false,&opValue,&attrValue);
    originalDestructor=[](void*,const void*) {};
    enabled=true;
    ASensorEvent event{},scratch{};
#ifdef TEST_STEPS_BACKEND
    createWeak=[](void* base,const void*) { return base; };
    decWeak=[](void*,const void*) {};
    originalEnable=[](void*,int,bool,int64_t,int64_t,int) { return 0; };
    originalSend=[](void*,const ASensorEvent* e,size_t,ASensorEvent*,const void*) { deliveredSensor=e[0].sensor;return 17; };
    sensorTypes={{1,ASENSOR_TYPE_STEP_COUNTER}};targets={99910042};deadlineNs=nowNs()+1000000000LL;
    for(void* object : {static_cast<void*>(&first),static_cast<void*>(&second),static_cast<void*>(&other)})
        assert(enableHook(object,1,true,0,0,0)==0);
    event.sensor=1;event.type=ASENSOR_TYPE_STEP_COUNTER;
    auto sendProxy=sendHook;
#else
    originalSendEvents=[](void*,const ASensorEvent* e,size_t,ASensorEvent*,const void*) { deliveredValue=e[0].data[0];return 17; };
    targetUids={99910042};speedMs=2.0;gaitParameters.anchorNs=nowNs();
    gaitParameters.steps=1;gaitParameters.cadence=120;gaitParameters.speed=2;
    event.type=ASENSOR_TYPE_ACCELEROMETER;event.data[0]=123;event.timestamp=nowNs();
    auto sendProxy=sendEventsHook;
#endif
    for(void* object : {static_cast<void*>(&first),static_cast<void*>(&second),static_cast<void*>(&other)}) {
        assert(sendProxy(object,&event,1,&scratch,nullptr)==17);
#ifdef TEST_STEPS_BACKEND
        assert(deliveredSensor==(object==&other ? 1 : -1));
#else
        assert((deliveredValue!=123)==(object!=&other));
#endif
    }
    destructorHook(&first,&vttValue);
    assert(connectionUids.count(&first)==0);
    proxy(&first,&serviceValue,10043,7654,&packageValue,false,&opValue,&attrValue);
    assert(sendProxy(&first,&event,1,&scratch,nullptr)==17);
#ifdef TEST_STEPS_BACKEND
    assert(deliveredSensor==1 && event.sensor==1);
#else
    assert(deliveredValue==123 && event.data[0]==123);
#endif
    uninstallBackend();
    puts("PASS: new C1 non-null arguments, UID != PID, same UID/different PID, target-only delivery, address reuse");
}
void epochCase() {
    for (int variant=0; variant<3; ++variant) {
        ObjectFixture object;
        installed = true; originalConstructor = captureLegacy;
        originalConstructorPid = capturePid; originalConstructorBase = captureBase;
        { std::lock_guard<std::mutex> lock(constructorMutex); blocked = true; entered = false; }
        auto inFlight = std::async(std::launch::async, [&] {
            if (variant==1) constructorPidHook(&object,&serviceValue,10042,5321,&packageValue,true,&opValue,&attrValue);
            else if (variant==2) constructorBaseHook(&object,&vttValue,&serviceValue,10042,&packageValue,true,&opValue,&attrValue);
            else
                constructorHook(&object,&serviceValue,10042,&packageValue,true,&opValue,&attrValue);
        });
        {
            std::unique_lock<std::mutex> lock(constructorMutex);
            assert(constructorCondition.wait_for(lock,std::chrono::seconds(5),[] { return entered; }));
        }
        uninstallBackend();
        installed = true; // new installation; old callback must not publish into it
        { std::lock_guard<std::mutex> lock(constructorMutex); blocked = false; constructorCondition.notify_all(); }
        inFlight.get();
        assert(connectionUids.count(&object) == 0);
        constructorHook(&object,&serviceValue,10043,&packageValue,false,&opValue,&attrValue);
        checkArguments(&object,10043,-1,false);
        assert(connectionUids.at(&object) == 10043);
        uninstallBackend();
    }
    puts("PASS: constructor uninstall/reinstall generation, new owner at reused address");
}
int destroyedBase=0, destroyedComplete=0, destroyedDeleting=0;
void destructorCase() {
    ObjectFixture object; installed=true; originalConstructor=captureLegacy;
    originalDestructor=[](void*,const void* vtt) { assert(vtt==&vttValue); ++destroyedBase; };
    originalDestructorComplete=[](void*) { ++destroyedComplete; };
    originalDestructorDeleting=[](void*) { ++destroyedDeleting; };
    for (int kind=0;kind<3;++kind) {
        constructorHook(&object,&serviceValue,10042,&packageValue,false,&opValue,&attrValue);
        if (kind==0) destructorHook(&object,&vttValue);
        if (kind==1) destructorCompleteHook(&object);
        if (kind==2) destructorDeletingHook(&object);
        assert(connectionUids.count(&object)==0);
    }
    assert(destroyedBase==1 && destroyedComplete==1 && destroyedDeleting==1);
    uninstallBackend();
    puts("PASS: D2 opaque VTT, D1/D0 one-argument cleanup and address reuse");
}
void selectionCase() {
    using namespace sensor_connection_abi;
    std::unordered_map<std::string,void*> symbols;
    auto resolver=[&](const char*,const char* name)->void* {
        auto it=symbols.find(name); return it==symbols.end() ? nullptr : it->second;
    };
    void* a=&serviceValue; void* b=&packageValue;
    assert(!resolveConstructor(resolver).address);
    symbols[kConstructorPid]=a;
    assert(resolveConstructor(resolver).kind==ConstructorKind::C1Pid);
    symbols[kConstructor]=b;
    assert(!resolveConstructor(resolver).address); // ambiguous coverage, do not partly hook
    symbols.erase(kConstructorPid);
    assert(resolveConstructor(resolver).kind==ConstructorKind::C1Legacy);
    symbols.clear(); symbols[kConstructorBase]=a;
    assert(resolveConstructor(resolver).kind==ConstructorKind::C2Legacy);
    symbols.clear(); symbols[kDestructorComplete]=a;
    assert(!resolveDestructor(resolver));
    symbols[kDestructorDeleting]=b;
    auto d=resolveDestructor(resolver); assert(d && d.complete==a && d.deleting==b);
    symbols[kDestructorBase]=a; d=resolveDestructor(resolver);
    assert(d.base==a && !d.complete && !d.deleting);
    symbols.clear(); symbols[kSendShort]=a;
    assert(resolveSend(resolver).kind==SendKind::WithoutFlush);
    symbols[kSend]=b; assert(resolveSend(resolver).kind==SendKind::WithFlush);
    symbols.clear(); symbols[kEnableExtra]=a;
    assert(resolveEnable(resolver).kind==EnableKind::ExtraBool);
    symbols[kEnable]=b; assert(resolveEnable(resolver).kind==EnableKind::Plain);
    puts("PASS: typed resolution, ambiguity/missing rejection, complete destructor coverage");
}
const void* sentFlush=nullptr;
void* sentSelf=nullptr;
const ASensorEvent* sentEvents=nullptr;
ASensorEvent* sentScratch=nullptr;
size_t sentCount=0;
int captureLong(void* self,const ASensorEvent* events,size_t count,ASensorEvent* scratch,const void* flush) {
    sentSelf=self;sentEvents=events;sentCount=count;sentScratch=scratch;sentFlush=flush;return 47;
}
int captureShort(void* self,const ASensorEvent* events,size_t count,ASensorEvent* scratch) {
    return captureLong(self,events,count,scratch,nullptr);
}
void sendCase() {
    ObjectFixture object; ASensorEvent events[2]{}, scratch[2]{};
    installed=true; enabled=false;
#ifdef TEST_STEPS_BACKEND
    originalSend=captureLong;
    auto longProxy=sendHook;auto shortProxy=sendShortHook;
#else
    originalSendEvents=captureLong;
    auto longProxy=sendEventsHook;auto shortProxy=sendEventsShortHook;
#endif
    originalSendShort=captureShort;
    sendKind=abi::SendKind::WithFlush;
    assert(longProxy(&object,events,2,scratch,&attrValue)==47 && sentFlush==&attrValue);
    sendKind=abi::SendKind::WithoutFlush;
    assert(shortProxy(&object,events,2,scratch)==47 && sentFlush==nullptr);
    assert(sentSelf==&object && sentEvents==events && sentCount==2 && sentScratch==scratch);
    assert(shortProxy(&object,nullptr,0,nullptr)==47 && sentCount==0 && sentScratch==nullptr);
    sendKind=abi::SendKind::WithFlush;
    uninstallBackend();
    puts("PASS: long/short send, flush identity, scratch and return status preservation");
}
void unhookFailureCase() {
    assert(shadowhook_init(SHADOWHOOK_MODE_SHARED,false)==0);
    ObjectFixture object;installed=true;
    void* target=reinterpret_cast<void*>(capturePid);
    void* stub=shadowhook_hook_func_addr_2(target,reinterpret_cast<void*>(constructorPidHook),
        reinterpret_cast<void**>(&originalConstructorPid),SHADOWHOOK_HOOK_WITH_MULTI_MODE);
    assert(stub && originalConstructorPid);
#ifdef TEST_STEPS_BACKEND
    hookStubs.push_back(stub);
#else
    installedHooks.push_back({target,stub});
#endif
    failUnhook=true;
#ifdef TEST_STEPS_BACKEND
    assert(!Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_uninstall(nullptr,nullptr));
    assert(!Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemStepNative_install(nullptr,nullptr,nullptr,nullptr));
    assert(hookStubs.size()==1);
#else
    assert(!Java_com_vincenthzr_locationspoofer_xposed_hooks_SystemAccelNative_uninstall(nullptr,nullptr));
    assert(!installHooks() && installedHooks.size()==1);
#endif
    PidCall volatile call=capturePid;
    call(&object,&serviceValue,10042,2345,&packageValue,true,&opValue,&attrValue);
    checkArguments(&object,10042,2345,true);
    assert(connectionUids.empty() && !installed); // residual proxy safely forwards only
    failUnhook=false;uninstallBackend();
    puts("PASS: injected detach failure retains live trampoline, rejects reinstall, forwards disabled, retry detaches");
}
void baseCase() {
    ObjectFixture object; installed=true;
    originalConstructorBase=captureBase;
    BaseCall volatile proxy=constructorBaseHook;
    proxy(&object,&vttValue,&serviceValue,10042,&packageValue,true,&opValue,&attrValue);
    checkArguments(&object,10042,-1,true);
    assert(receivedVtt==&vttValue && connectionUids.at(&object)==10042);
    uninstallBackend();
    puts("PASS: legacy C2 hidden VTT, full service pointer and UID preserved");
}
#ifdef TEST_STEPS_BACKEND
int deliveredHandle = -999;
int captureSend(void*,const ASensorEvent* events,size_t count,ASensorEvent*,const void*) {
    assert(count == 1); deliveredHandle = events[0].sensor; return 0;
}
void weakCase() {
    ObjectFixture object;
    installed = true; originalConstructor = captureLegacy;
    createWeak = [](void*,const void*) -> void* { return nullptr; };
    originalEnable = [](void*,int,bool,int64_t,int64_t,int) { return 0; };
    originalSend = captureSend;
    sensorTypes = {{1,ASENSOR_TYPE_STEP_COUNTER}};
    constructorHook(&object,&serviceValue,10042,&packageValue,false,&opValue,&attrValue);
    assert(enableHook(&object,1,true,0,0,0) == 0);
    enabled = true; targets = {10042}; deadlineNs = nowNs()+1000000000LL;
    ASensorEvent event{}, scratch{}; event.sensor=1; event.type=ASENSOR_TYPE_STEP_COUNTER;
    sendHook(&object,&event,1,&scratch,nullptr);
    assert(deliveredHandle == 1); // first batch, before any tick cleans up failed weak refs
    assert(connections.empty());
    uninstallBackend();
    puts("PASS: weak creation failure immediately preserves hardware events");
}
struct RefControl {
    void* base=nullptr; void* object=nullptr;
    int weak=0, strong=0, promotions=0, releases=0;
    bool alive=true;
    std::unordered_set<const void*> weakIds, strongIds;
} control;
void referencesCase() {
    ObjectFixture object;
    control={}; control.object=&object;control.base=static_cast<RefFixture*>(&object);
    assert(control.base!=control.object && refBase(&object)==control.base);
    installed=true; originalConstructor=captureLegacy;
    createWeak=[](void* base,const void* id)->void* {
        assert(base==control.base && control.weakIds.insert(id).second);
        ++control.weak; return &control;
    };
    decWeak=[](void* weak,const void* id) {
        assert(weak==&control && control.weakIds.erase(id)==1); --control.weak;
    };
    promote=[](void* weak,const void* id) {
        assert(weak==&control && control.weakIds.count(id));
        if (!control.alive) return false;
        assert(control.strongIds.insert(id).second);++control.strong;++control.promotions;return true;
    };
    decStrong=[](void* base,const void* id) {
        assert(base==control.base && control.strongIds.erase(id)==1);
        --control.strong;++control.releases;
    };
    originalDestructor=[](void*,const void*) {};
    originalEnable=[](void*,int,bool,int64_t,int64_t,int) { return 0; };
    originalSend=captureSend;
    sensorTypes={{1,ASENSOR_TYPE_STEP_COUNTER}};
    constructorHook(&object,&serviceValue,10042,&packageValue,false,&opValue,&attrValue);
    assert(enableHook(&object,1,true,0,0,0)==0 && control.weak==1);
    dispatchTick(true,{10042},0,{});
    assert(control.promotions==1 && control.releases==1 && control.strong==0 && control.weak==1);
    deliveredHandle=-999;
    control.alive=false;
    dispatchTick(true,{10042},0,{});
    assert(deliveredHandle==-999 && connections.empty());
    assert(control.weak==0 && control.strong==0 && control.promotions==control.releases);
    control.alive=true;
    assert(enableHook(&object,1,true,0,0,0)==0 && control.weak==1);
    destructorHook(&object,&vttValue);
    assert(control.weak==0 && control.weakIds.empty() && control.strongIds.empty());
    uninstallBackend();
    puts("PASS: nonzero virtual-base layout, distinct weak/base pointers, paired ids, balanced release, dead promotion");
}
void enableCase() {
    ObjectFixture object; installed=true;
    // An untracked connection still has to transport every argument to the service.
    originalEnableExtra=[](void* self,int handle,bool on,int64_t period,int64_t latency,int flags,bool extra) {
        assert(self && handle==123 && on && period==0x123456789LL && latency==0x23456789aLL && flags==77);
        return extra ? 51 : 52;
    };
    enableKind=abi::EnableKind::ExtraBool;
    assert(enableExtraHook(&object,123,true,0x123456789LL,0x23456789aLL,77,true)==51);
    assert(enableExtraHook(&object,123,true,0x123456789LL,0x23456789aLL,77,false)==52);
    enableKind=abi::EnableKind::Plain;
    uninstallBackend();
    puts("PASS: extra enable bool true/false, 64-bit period/latency, status preservation");
}
#endif
}
int main(int argc,char** argv) {
    std::string mode = argc>1 ? argv[1] : "all";
    bool valid = mode=="all" || mode=="pid" || mode=="epoch" || mode=="base" ||
        mode=="destructor" || mode=="selection" || mode=="send" || mode=="unhook";
#ifdef TEST_STEPS_BACKEND
    valid = valid || mode=="weak" || mode=="references" || mode=="enable";
#endif
    if (!valid) { fprintf(stderr,"Unknown test case: %s\n",mode.c_str()); return 2; }
    if (mode=="all" || mode=="pid") pidCase();
    if (mode=="all" || mode=="epoch") epochCase();
    if (mode=="all" || mode=="base") baseCase();
    if (mode=="all" || mode=="destructor") destructorCase();
    if (mode=="all" || mode=="selection") selectionCase();
    if (mode=="all" || mode=="send") sendCase();
    if (mode=="all" || mode=="unhook") unhookFailureCase();
#ifdef TEST_STEPS_BACKEND
    if (mode=="all" || mode=="weak") weakCase();
    if (mode=="all" || mode=="references") referencesCase();
    if (mode=="all" || mode=="enable") enableCase();
#endif
}
