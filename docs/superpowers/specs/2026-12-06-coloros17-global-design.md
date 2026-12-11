# ColorOS 17 全局模拟适配：检查记录与设计草案

日期：2026-12-06。用户要求先检查，再列开发计划。本轮完成源码与真机只读检查，未修改产品代码、安装 APK、启动模拟或重启手机。以下设计是建议，不表示已经实现或获得实机功能验证。

## 基线与目标

- 仓库远端实际分支是 `work/pkr110-native`，不是 `work/pkr100-native`。
- 检查基线：`4d22d446bca33dc5e48a4e2c300be2cca10748bd`，2026-10-30。`GlobalSolution` 的 `885f1a9` 已是该分支祖先。
- 当前工作区已切换到跟踪远端的 `work/pkr110-native`。
- 目标：保留现有全局方案及原生运动模拟功能，适配用户升级后的 ColorOS 17，维持 ColorOS 16 的既有行为。
- 全局模式仍在系统服务层处理，不以给每个目标应用添加 Xposed 作用域替代系统适配。

## 真机检查结果

| 项目 | 2026-12-06 读取结果 |
|---|---|
| 设备 | 一加 Ace 5 Pro / PKR110 / OP60EBL1 |
| 系统构建 | `PKR110_17.0.0.101(CN01)` |
| ROM 属性 | `ro.build.version.oplusrom=V17.0.0` |
| Android / SDK | 17 / 37 |
| ABI | arm64-v8a |
| 安全补丁 | 2026-09-01 |
| Root | `su -c id` 成功，KernelSU 域；Zygisk 模块报告 KernelSU 35833 |
| LSPosed | 2.2.2 (7954)，已观察到模块加载日志 |
| Zygisk Next | 1.5.2 (864) |
| 正式包 | `com.vincenthzr.locationspoofer`，3.0.15-beta.1 / 30019 |
| 开发包 | `com.vincenthzr.locationspoofer.dev`，3.0.0 / 30000 |
| 已观察到的系统 Hook 来源 | `.dev` 包；不能仅按版本号认定其与当前 Git 提交相同 |
| 运行状态 | 三份报告均为 `vendor=coloros, manual=true`，配置来源为 libxposed 远程配置，`active=false` |

状态报告中的 system_server、电话和蓝牙 PID 均在当前进程列表中。电话进程存在两个 PID，后续测试需要区分 Android 用户/实例，不能用一次 `pidof` 的输出假定只有一个电话服务。

报告显示定位、Wi-Fi、Connectivity、电话和蓝牙的部分现行入口已挂载，错误数组为空。这只证明报告对应进程中的挂载和启动配置读取，不证明启动模拟后返回正确结果，也不证明后续配置更新传播正常。旧接口 `×0` 不能脱离替代入口直接判成故障。

## 已定位的代码与接口差异

### 1. 版本选择挡住 ColorOS 17 专用路径

`core-geo/.../vendor/RomRules.kt:isColorOs16` 同时要求 ROM 16 与 API 36。`VendorRegistry` 没有 ColorOS 17 版本适配器；自动识别或手动选择 ColorOS 厂商都会回到 `ColorOsVendor` 通用基线。真机三份报告与日志确认了这一点。

### 2. 原生后端同时有版本门槛和构造函数 ABI 差异

`SystemAccelHooker` 的安装和加载、`SystemStepHooker` 的安装均限定 API 36 / arm64。传感器挂载入口又只由 `ColorOs16Vendor` 安装，因此不是单改一处版本号就能恢复。

从真机拉取 `libsensorservice.so`，解析动态符号表与解压 `.gnu_debugdata` 后确认：

- 现有 `sendEvents(..., wp<...> const*)`、`enableDisable(int,bool,long,long,int)`、析构函数候选仍存在。
- `libutils.so` 的 `createWeak / decWeak / attemptIncStrong / decStrong` 候选存在。
- 原来的构造函数候选未找到；新定义为：

```text
_ZN7android13SensorService21SensorEventConnectionC1ERKNS_2spIS0_EEjiNS_7String8EbRKNS_8String16ES9_
```

相较旧的 `...EjNS_7String8E...`，新签名是 `...EjiNS_7String8E...`，即原 UID 参数之后增加一个 `int`。参数语义需要结合调用点确认，不能仅凭符号名断言它就是 PID。两个 C++ 后端目前都使用旧构造代理类型，不能把新符号直接接到旧函数指针上。

最初仅检查普通符号表未发现上述内部接口；补查压缩符号表后已修正结论。符号存在仍不等于 ShadowHook 在系统进程内能解析和安装成功，也不证明 RefBase 虚表布局与生命周期语义完全兼容。

### 3. BLE 必须做真实接口适配

真机蓝牙 Hook 报告命中 `le_scan.ScanBinder.registerAndStartScan`。提取 Bluetooth.apk 的 DEX 定义确认存在 `ScanController / ScanBinder / ScannerMap / ScannerApp`，没有找到旧 `TransitionalScanHelper` 类描述符。

已确认的新定义与旧 `ColorOs16BleDelivery` 不一致：

- `ScanController.sendResultsByPendingIntent(PendingIntent,List,int)`：旧代码查找嵌套 `PendingIntentInfo` 参数。
- `ScannerMap.add(UserHandle,AttributionSource,WorkSource,IScannerCallback,ScanSettings,List,PendingIntent,boolean)` 返回 `ScannerApp`：旧代码要求最后一个参数为 helper 类型。
- `ScanManager.handleFlushBatchResults(ScanClient)` 位于 manager 自身：旧代码查找 `ScanManager$ClientHandler` 上的方法。
- 本次读取的 `ScanController` 定义中未找到旧 `hasScanResultPermission`；新的权限路径还需查继承与调用链。

不能因为通用 ScanBinder 入口挂载成功，就标记 PendingIntent、过滤器、批量派发或权限处理已经适配。

### 4. 定位存在复用基础，但尚未完成逐项核验

services.jar 的 DEX 定义确认以下核心签名仍匹配旧实现的主要查找：`Registration.getIdentity`、三类注册对象的 `acceptLocationChange(LocationResult)`、`getLastLocation(LastLocationRequest,CallerIdentity,int)`、`getLastLocationUnsafe(int,int,boolean,long)`、`onRegistrationAdded`、`onReportLocation`、`isActive(boolean,CallerIdentity)`、`onProviderEnabledChanged(String,int,boolean)`。

仍需核对继承方法、字段、LocationResult 操作、权限检查、取消/超时、海拔数据及实际回调；当前只是静态接口证据。

## 方案选择建议

1. **建议：新增 `ColorOs17Vendor`，按能力复用既有组件。** 单独处理 BLE 和原生构造 ABI；定位仅在完整接口核验后复用。改动边界明确，便于分别回归 16 与 17。
2. 将 ColorOS 16 全部条件直接放宽到 17：修改量小，但已经发现 BLE 与构造 ABI 实质变化，不适合作为本次方案。
3. 改走 scoped 应用内方案：可作为单独诊断对照，但不满足本次全局方案目标。

## 实现约束与验收目标

- ROM 17 + API 37 为本次确认组合；不自动泛化到 OxygenOS、其他 API 或未来系统版本。
- 新旧传感器构造 ABI 分别使用准确的函数指针和代理，按实际解析结果选择；UID 与新增参数必须分别正确转发。
- 保留原生功能默认关闭、缺少必要接口时禁用、热重载保护、目标 UID 隔离、停止后恢复真实数据。
- 定位保留系统权限、粗略位置、取消、超时与注册生命周期；按请求处理，避免修改共享位置缓存。
- BLE 保留系统权限与授权注册、过滤、批量时序、flush、注销及 PendingIntent 行为，专用派发与通用派发不能重复运行。
- 继续使用 libxposed 远程配置；不恢复公共配置副本或放宽 SELinux 来替代正确通道。
- 先完成定位/环境，再独立启用原生传感器；两阶段最终都属于本次适配范围。
- 测试报告必须区分：编译通过、接口存在、Hook 安装、探针收到事件、真实应用验证。

## 本地证据与工具状态

拉取的库、services.jar、Bluetooth.apk、筛选后的模块日志、三份状态报告、`native-symbols.json` 和 `java-signatures.json` 保存在 `.git/coloros17-inspection/`，不进入版本控制。

源码默认配置：Java/Kotlin 17、Gradle 9.6.1、AGP 9.3.1、compile/target SDK 37、NDK 27.2.12479018、CMake 3.22.1、ShadowHook 2.0.1、libxposed API/service 102.0.0。

本机已有可用 ADB 和 Python；PATH 与已检查的常见目录未发现 JDK、jadx、NDK/CMake，默认 Android SDK 目录仅有 platform-tools。不能据此断言全盘没有安装；实施前可使用用户已有工具路径，否则补齐上述构建组件。新克隆所需依赖可否解析尚未验证。现有 Gradle 缓存只有 8.11.1 和 8.14.3，不能冒充当前分支构建成功。

现有两个 `tools/test_*.py` 的 instrumentation 组件硬编码正式包的 `.test`，与此分支 debug 的 `.dev` 后缀可能不匹配；实施前需按实际安装的测试组件核实并参数化，不能原样执行后误判功能失败。

不需要为本次适配先重装 Root/LSPosed，也暂不需要 Frida。只有静态接口与日志不足以解释问题时再增加动态追踪工具。
