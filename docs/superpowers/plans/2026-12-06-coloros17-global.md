# ColorOS 17 Global Adaptation Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 在 PKR110 / ColorOS 17.0.0.101 / Android 17 上恢复全局定位、环境与原生运动模拟，并保留 ColorOS 16 行为。

**Architecture:** 新增 ColorOS 17 版本适配器；复用已核实兼容的定位/环境基础设施，独立适配新的 BLE 派发接口和 SensorEventConnection 构造 ABI。先验证基础全局能力，再启用原生后端。

**Tech Stack:** Kotlin/JVM 17、Android SDK 37、libxposed 102.0.0、C++17、NDK 27.2.12479018、CMake 3.22.1、ShadowHook 2.0.1；使用仓库 Gradle wrapper。

**Spec:** [检查记录与设计草案](../specs/2026-12-06-coloros17-global-design.md)

**Status:** 2026-12-11已完成适配实现与当前PKR110用户实例上的端到端验收。原生传感器、卫星/NMEA及环境联合检查通过。详细构建归属、验收表与覆盖限制见 `docs/adaptation/coloros17.md`，交付清单见本地证据目录 `delivery-manifest.json`。

## Global Constraints

- 本次确认组合为 ColorOS 17 + API 37 + arm64-v8a；ColorOS 16 + API 36 路径保留。
- 使用现有全局 flavor；已确认原 `.dev` 签名不可用，按用户选择构建独立 `.coloros17` 测试包，保留原应用与数据。
- 保留 libxposed 远程配置、权限语义、目标隔离、原生默认关闭、缺失接口时禁用及 NativeLibGuard。
- 源代码 Java 17，Gradle daemon Java 21；NDK 27.2.12479018、CMake 3.22.1、ShadowHook 2.0.1。已验证现有 Gradle/AGP 解析，不升级依赖。
- 后续用户已授权本轮执行计划；保留原验收范围，不以版本门槛修改代替功能验证。

## Review Focus

1. OTA 后 ROM 与 API 的组合不受支持时，不能误选私有接口适配器；由任务 2 测试。
2. Hook 已安装但配置更新未传播、定位取消/权限语义受损；由任务 3 与 6 测试。
3. BLE 普通回调正常而 PendingIntent、过滤、批量或目标移除失败；由任务 4 测试。
4. 原生新构造参数错位、UID 错认、连接销毁/停用竞态；由任务 5 测试。
5. 更新 APK 后重复加载原生库、多个用户/电话实例或停止后未恢复；由任务 5 与 6 测试。

## Task 1: 固定可复现基线、补齐接口证据与构建工具

**Files:** 新增 `docs/adaptation/coloros17.md`；必要时新增 `tools/inspect_coloros17.py`；使用已有 `app/build.gradle.kts`、`xposed/build.gradle.kts`、`gradle/libs.versions.toml`。

**产出:** 固件/模块/构建基线与 Java/native 接口对照表；确认后的可执行构建命令。

- [x] 记录当前 `.dev` APK 路径、哈希、签名、LSPosed 作用域、配置状态和当前开机实例；保存恢复所需的用户配置。正式包已安装不等于同时参与系统 Hook，不预先卸载任何包。
- [x] 补齐 JDK 17、SDK Platform 37、对应 Build Tools、NDK 27.2.12479018、CMake 3.22.1、命令行 SDK 工具。使用本机 7897 代理获取缺失依赖，先验证 Gradle 9.6.1 / AGP 9.3.1 能解析，不盲目升级版本。
- [x] 用 jadx 或等效 DEX 工具读取已拉取的 services.jar、Bluetooth.apk，并补拉 framework-location.jar；核对旧定位组件使用的全部字段/方法和继承关系。
- [x] 明确新 BLE 的权限检查位置、ScannerMap/ScannerApp 字段、扫描队列、PendingIntent 生命周期、flush 调用链，生成旧→新接口映射。
- [x] 用 NDK LLVM 工具核对 `.gnu_debugdata` 中的新构造签名及调用点，确认新增 int 参数的语义、RefBase 布局和 sendEvents/enableDisable ABI；保留符号缺失时禁用逻辑。
- [x] 在未修改产品代码的基线上运行 `./gradlew.bat :core-geo:test :xposed:testGlobalDebugUnitTest :core-data:testGlobalDebugUnitTest :app-ui:testGlobalDebugUnitTest :app:assembleGlobalDebug`；分别记录环境/依赖失败与源码失败。
- [x] 核对设备测试 runner：现有 `tools/test_framework_config.py` 和 `tools/test_environment_refresh.py` 硬编码正式包的 `.test`，而分支的 debug applicationId 带 `.dev`。构建 `:app:assembleGlobalDebugAndroidTest`，安装匹配测试包后以 `adb shell pm list instrumentation` 核实组件；让两脚本接受实际测试包参数再执行，避免把 runner 未找到当作配置通道失败。

**通过条件:** 可以复现构建；接口对照足够确定任务 3～5 的准确签名。未通过的组件继续标为待适配。

## Task 2: ColorOS 17 版本识别与能力状态

**Files:**
- 修改 `core-geo/src/main/kotlin/com/vincenthzr/locationspoofer/vendor/RomRules.kt`。
- 修改 `xposed/src/main/java/com/vincenthzr/locationspoofer/xposed/hooks/vendor/VendorRegistry.kt`。
- 新增 `xposed/src/main/java/com/vincenthzr/locationspoofer/xposed/hooks/vendor/profiles/versions/ColorOs17Vendor.kt`。
- 新增 `xposed/src/test/java/com/vincenthzr/locationspoofer/xposed/hooks/vendor/ColorOs17VendorTest.kt`；修改同目录 `ColorOs16VendorTest.kt` 和 `core-geo/.../vendor/RomRulesTest.kt`。

**接口:** `RomRules.isColorOs17(profile: VendorProfile): Boolean`；`ColorOs17Vendor.id = "coloros17"`，继承 `SystemVersionVendor(ColorOsVendor)`。

- [x] 先写测试：V17/API37 命中 coloros17；V16/API36 仍命中 coloros16；未知 ROM/API 组合不会进入专用路径；手动 coloros 仍自动选版本，显式 aosp 保持 aosp。
- [x] 实现识别与注册；专用定位/BLE 开关只在其实现就绪后启用，避免禁掉通用派发却没有替代实现。
- [x] 组件初始化失败时报告具体缺失接口，并避免残留半安装的 Hook 或定时器。
- [x] 运行 `:core-geo:test :xposed:testGlobalDebugUnitTest` 并完成独立评审。代码保留未提交状态，提交与推送按用户后续要求执行。

## Task 3: 定位派发、海拔与配置更新

**Files:** `ColorOs17Vendor.kt`；既有 `ColorOs16LocationDelivery.kt`、`ColorOs16LocationAvailability.kt`；如任务 1 证明存在版本差异，新增同目录 `ColorOs17LocationDelivery.kt`；必要时修改 `SystemLocationServiceHooker.kt`。回归入口复用 `app/src/androidTest/.../SystemFilesInstrumentation.kt`。

**产出:** ColorOS 17 下实际生效的全局定位，保持系统注册/权限生命周期。

- [x] 先建立失效用例：缓存定位、单次定位、连续定位、PendingIntent、取消和超时、粗略权限、海拔/MSL 与精度、目标/对照隔离。
- [x] 根据任务 1 的完整接口表选择直接复用或提取共享派发组件；仅将真正不同的签名与逻辑留在版本适配层，不复制整套定位代码。
- [x] 核对 force_location_enabled 默认关闭、请求副本处理、粗略/无权限和开启后的权限范围。
- [ ] 系统定位开关关闭时的 force-location 行为尚未通过手机UI实测，列为覆盖限制。
- [x] 验证一次配置更改可被 system_server、电话与蓝牙收到，不能用开机读取成功替代热更新验证。
- [x] 运行相关 JVM 测试；在匹配的测试包安装后运行框架配置回归，另用探针验证上述定位结果与非目标恢复。

## Task 4: 适配新 BLE 派发体系，复核 Wi-Fi 与电话

**Files:** 新增 `xposed/src/main/java/com/vincenthzr/locationspoofer/xposed/hooks/vendor/profiles/versions/ColorOs17BleDelivery.kt`；修改 `ColorOs17Vendor.kt`；复用 `BleDeliveryState.kt` 及其测试。共享 `SystemBluetoothServiceHooker.kt`、`SystemWifiServiceHooker.kt`、`SystemTelephonyServiceHooker.kt` 仅在实测证明需要时修改。

**接口:** `ColorOs17BleDelivery(module: LocationHooker, loader: ClassLoader)`，提供 `install()` 和 `close()`，句柄由 `vendorExtraHooks` 管理。

- [x] 先写新签名测试夹具：PendingIntent 直接参数、ScannerMap.add 新参数表、ScannerApp、manager 上的 flush，以及新权限路径。缺少必需接口时不得部分运行。
- [x] 接入系统实际授权的扫描注册、队列和权限检查；适配新字段与调用方身份提取，停止时撤销全部回调/定时任务。
- [x] 普通回调/PendingIntent、匹配和不匹配过滤、5 秒批量、主动 flush、发现/丢失、停止扫描和移除目标分别验证；确认没有通用+专用双重派发。
- [x] Wi-Fi 扫描/已连接信息、去重和非目标恢复通过。电话缓存/异步请求/监听及当前用户实例的目标隔离通过。
- [ ] Wi-Fi 硬件开关恢复与第二用户电话实例尚未实测，当前手机仅有一个用户实例。
- [x] 运行 `:xposed:testGlobalDebugUnitTest` 与针对性真机探针；按组件记录通过范围。

## Task 5: 原生传感器 ABI 与 API 37 支持

**Files:** `xposed/src/main/cpp/location_accel.cpp`、`system_steps.cpp`；可新增共享 `sensor_connection_abi.h`；修改 `SystemAccelHooker.kt`、`SystemStepHooker.kt`；扩展 `xposed/src/test/cpp/sensor_connection_test.cpp`、`system_steps_test.cpp`、`sensor_hook_chain_test.cpp`；保留 `NativeLibGuardTest.kt`。

**接口决定:** 保留旧构造代理；新增参数类型序列为 `(self, service, uint32_t uid, int extra, String8间接参数, bool wakeUp, String16引用, String16引用)` 的独立代理。参数命名在任务 1 确认语义后确定；禁止将新签名绑定到旧代理。

- [x] 先扩展 native 测试：旧/新构造分别正确转发所有参数，UID 不与新增 int 混淆，目标与非目标连接分离，析构后不再派发。
- [x] 实现双 ABI 解析和正确原函数调用，避免两个后端各自维护不一致的签名选择。
- [x] 新 ABI 通过独立进程回归后，再允许已确认 ColorOS17/API37/arm64 组合加载原生能力；三个现有 API 门槛均需核对。
- [x] 在手机独立测试目录运行原生逻辑与真实 ShadowHook 链回归，覆盖停止同步、销毁竞态、撤销失败、重装、热重载拒绝与弱引用提升。
- [x] 经新系统服务实例首次加载后，用测试探针验证 120/165/190 SPM、Counter/Detector 时间戳配对、累计值、暂停恢复、加速度和已支持的其他运动通道；验证关闭后恢复硬件行为。
- [x] 记录实际加载符号、事件计数与 system_server PID 稳定性；符号可解析与返回安装成功均不能代替事件端到端验证。

## Task 6: 联合回归与交付

**Files:** `docs/adaptation/coloros17.md`、`ADAPTATION_PROGRESS.md`；必要时调整诊断界面描述，不把历史 ColorOS16 文档当作新系统验证。

- [x] 运行受影响的 JVM 测试及 `:app:assembleGlobalDebug :app:assembleScopedDebug`；确认两个 flavor 均能构建，新增系统路径不改变 scoped 行为。
- [x] 安装前比对 `.dev` 签名；保留用户数据。若原签名不可用，先解决签名/迁移方案，不通过卸载来强行覆盖。
- [x] 覆盖静止、路线、暂停、恢复、停止、目标移除、无权限对照、新系统服务实例加载和配置重发。最终构建连续订阅生命周期及五类注销检查通过。第二用户实例覆盖限制见任务4。
- [x] 原生热重载测试应验证保护生效；正常功能复验使用干净重启，保留已有系统稳定性措施。
- [x] 记录每项固件版本、Git 提交、APK 哈希、框架版本、实测结果及未验证项。ColorOS16 无真机时仅登记自动化回归，不能声称真机复测通过。
- [x] 交付 APK、变更说明、验收表和恢复办法；发布/推送按后续用户要求执行。

## 工具装配清单

- 已具备：ADB、USB 授权、Root、LSPosed、Python，真机系统文件已拉取。
- 构建需要：JDK 17、Android SDK Platform 37 / Build Tools / command-line tools、NDK 27.2.12479018、CMake 3.22.1。已有其他安装位置可直接复用，不必重装 Android Studio。
- 静态分析建议：jadx；原生符号/反汇编使用 NDK 自带 LLVM。更深的反汇编工具只在确认新增参数语义或布局确有困难时添加。
- 当前无需额外手机框架或 Frida。不要因适配调查升级一整套依赖。

本计划的最大不确定性是 BLE 新权限/队列语义和原生 ABI 的实际运行行为；因此不给未经验证的工期保证，也不把修改版本条件视为适配完成。


## 用户范围更新（2026-12-11）

用户明确要求结束锁屏测试，恢复原分支已有的全部功能，尤其是原生传感器和卫星模拟。连续锁屏30分钟从本次验收要求中移除。后续实现与检查围绕现有功能进行，锁屏时长不作为交付条件。

优先验收原生计步、加速度与其余既有运动通道，以及GnssStatus卫星矩阵、卫星数量设置、NMEA坐标/高度/速度/航向/卫星信息、注册生命周期和目标隔离。已有定位、Wi-Fi、电话、BLE及路线/摇杆功能继续保留并做相应回归。

## 最终核验（2026-12-11）

原生120/165/190SPM各20秒、四种航向通道、25秒传感器与卫星环境联合检查、卫星20→32与目标切换、69秒原生/卫星/BLE连续订阅生命周期均通过。最终测试后已恢复测试前的停止状态配置，system_server PID27040保持稳定。230项JVM、9项Python及30项环境刷新检查通过，global/scoped/androidTest均构建成功。

本次交付手机已验证的APK，SHA256为 `7332780a9c162c46d9a48af0e11e616b0ddea861eb6d7e90ad25fba0442ccb8a`。再次构建仅改变 `assets/ADAPTATION_PROGRESS.md`，已通过逐项ZIP内容比较确认代码与原生库相同。交付路径为 `app/build/outputs/apk/global/debug/app-global-arm64-v8a-coloros17-verified.apk`。

上列未勾选项为尚未实测的硬件开关与第二用户场景。ColorOS16仅有自动化回归，第三方应用真实账号流程未执行。更新安装期间曾发生一次系统运行时重启，现存日志无法归属原因，后续最终包各项复验期间系统服务稳定。锁屏长测已按用户要求取消。
