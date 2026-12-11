#pragma once
// Test-only bridge; each real backend is a separate translation unit.
struct BackendTestApi {
    void* ctor[3]; void** nextCtor[3]; // legacy C1, PID C1, legacy C2
    void* dtor[3]; void** nextDtor[3]; // D2, D1, D0
    void* send[2]; void** nextSend[2]; // long, short
    void (*start)(bool shortSend);
    void (*track)(void* address,void* stub);
    bool (*stop)();
    int (*uid)(void*);
};
BackendTestApi* accelTestApi();
BackendTestApi* stepsTestApi();
