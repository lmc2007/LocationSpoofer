# ColorOS 17 全局方案适配记录

状态（2026-12-11）：ColorOS17核心适配已实现，最终构建已通过原生传感器、卫星/NMEA、定位、LTE和BLE联合真机检查。下文历史构建记录保留各自验证范围，最新交付状态见文末。

## 基线

| 项目 | 本次确认值 |
| --- | --- |
| 手机 | OnePlus Ace 5 Pro / PKR110 / OP60EBL1 |
| 固件 | PKR110_17.0.0.101(CN01) |
| ROM 属性 | ro.build.version.oplusrom=V17.0.0 |
| Android | 17 / API 37 / arm64-v8a |
| 框架 | LSPosed 2.2.2 (7954), API 102; Zygisk Next 1.5.2 (864) |
| 原分支 | work/pkr110-native |
| 基线提交 | 4d22d446bca33dc5e48a4e2c300be2cca10748bd |
| 实施分支 | work/coloros17-adaptation |

已有 `.dev` 应用签名为 Seagull Local，用户没有原密钥。本次采用独立 `.coloros17` debug 包，保留原应用及数据；不能通过卸载原应用绕过签名检查。系统作用域中只能启用一份本模块。

## 构建

源代码/JVM target 为 17；仓库的 Gradle daemon JVM 配置要求 Java 21，两者均须准备。使用仓库 Gradle 9.6.1、AGP 9.3.1，未升级构建依赖。

- SDK Platform 37；AGP 默认选择 Build Tools 36.0.0（37.0.0 亦已安装）。
- NDK 27.2.12479018、CMake 3.22.1、ShadowHook 2.0.1。
- 依赖下载经本机 127.0.0.1:7897 代理；SDK 路径放入不入库的 `local.properties`。
- 独立测试包参数：`-PlocalApplicationIdSuffix=.coloros17`、`-PlocalAppLabel=LocationSpoofer-ColorOS17`。
- 验证命令：`:core-geo:test :xposed:testGlobalDebugUnitTest :core-data:testGlobalDebugUnitTest :app-ui:testGlobalDebugUnitTest :app:assembleGlobalDebug :app:assembleScopedDebug :app:assembleGlobalDebugAndroidTest`。

首次基线失败来自 SDK 缺件/许可；环境补齐后的基线 JVM 结果为 core-geo 48、xposed 49、core-data 68 全通过，app-ui 一项历史期望值落后于既有 HyperOS 文档，修正后通过。集成后四组 JVM 测试共 211 项通过（49/91/68/3）；global、scoped 与 matching instrumentation APK 均构建成功。

## 固件接口与实现

### 定位

`tools/inspect_coloros17.py` 对拉取的 `services.jar` 和 `framework-location.jar` 生成带输入 SHA256 的 DEX 声明清单。已核对 29 项所需声明：LocationProviderManager 注册/上报/缓存/激活方法，Registration 身份与 acceptLocationChange，LocationResult 副本接口，CallerIdentity、LocationManagerInternal、可用性查询和缓存失效。

ProviderManager 继承 ListenerMultiplexer；普通 listener 和 PendingIntent 均继承 LocationRegistration。反编译核对的 multiplexer 在锁和重入保护内筛选 active registration 后投递；单次定位仍执行超时、AppOps 和粗略位置转换。

ColorOS17 复用既有定位组件，以诊断标签区分版本；只替换每个请求的副本，不改变共享 provider 缓存。真机缓存/单次/连续/PI、粗略权限、取消/超时、海拔/MSL、目标隔离及配置热更新尚待适配包验证。

### BLE

新固件使用 ScanController、ScanBinder、ScannerMap、ScannerApp、ScanClient、ScanUtil、ScanManager。适配重点：静态 ScanUtil 权限检查、完整 AttributionSource 数据投递权限、直接 PendingIntent 参数、ScannerApp 返回值与身份来源，以及 ScanManager 中的实际 flush 窗口。

新增版本组件应独占全局 BLE 派发，按实际授权注册与系统队列判断是否投递，保留过滤、批量、flush、发现/丢失、停止和目标隔离。JVM 夹具只能证明契约与状态逻辑；手机上的权限、队列、线程和硬件路径需另验。

### Native

新 C1 构造增加 UID 后的 `int32_t pid`，已由固件调用点的 getCallingPid 确认。共享 ABI 定义保留旧 C1、新 C1、带隐藏 VTT 的旧 C2，并分别处理长/短 sendEvents 和额外 bool 的 enableDisable。

析构优先 D2；缺少 D2 时必须同时覆盖 D1 与 D0。构造入口记录安装代际，避免卸载重装过程中旧构造重新登记；弱引用创建失败时立即保留真实硬件投递。RefBase 基址由已有 vtable 布局读取，不硬编码本机观察到的 0x180 偏移。

独立手机进程中，最终 O0/O1（均含 BTI/PAC）各 5/5 测试通过，无编译警告；真实 ShadowHook 链覆盖 48 种组合。测试使用生产代理和 ABI 等效目标，未 Hook OEM SensorEventConnection，也不证明真实 RefBase 生命周期或 system_server 端到端功能。

原生加载仅允许 ColorOS16/API36 或 ColorOS17/API37 且 arm64；还必须通过运行时符号解析。保持默认关闭和 NativeLibGuard 热重载保护。

## 真机验证与恢复

独立 target/control 探针不加入 LSPosed 作用域。`tools/build_probe.py` 构建客户端采集 APK，报告 `CAPTURED` 表示采集结束，必须另作断言才可登记通过。前台探针活动避免 ColorOS 将后台测试进程冻结；前台结果不替代锁屏后台验证。

调试 instrumentation 的 `check=test-config` 仅允许独立 `.coloros17` 包，并限制到探针目标。通过真实框架远程配置 API 发布，先备份原配置，支持 `status/publish/stop/restore`。测试入口不包含在正式 APK 中。

现有应用 APK、私有配置与框架状态已有本地备份。恢复时先停止测试配置，再撤销新模块的系统作用域、恢复原 `.dev` 模块选择并干净重启；保留原应用数据。具体安装包 SHA256、最终提交及完成的验收矩阵将随交付补齐。

用户已完成模块选择和首次干净重启；三进程报告确认 coloros17，框架配置热更新已通过。用户继续负责手机界面与重启。

## 2026-12-07 验证进展（仍未完成）

截至12月7日的三个开发 APK 的 SHA256：

| 构建 | SHA256 | 验证界限 |
|---|---|---|
| 首版 | `0f66cd1f7889c466b933c7ca75fed81ae98c6c3fdc4de625b637bcce0197c269` | 干净重启加载；定位、BLE和步频的初始证据 |
| Wi-Fi/LTE/BLE 修复版 | `74594daa7ef70c9fc2ba7798fed3f41459d762c0969a510f2d9541600269dee8` | 已安装并热重载；Wi-Fi/LTE与普通BLE复验 |
| BLE诊断登记修复版 | `ef4d08fbf041e34d0abb5003d9a7c829798e9c45641f4d2ae7d5f3c67c843884` | 已安装；热重载检查返回 Process crashed，未完成定位与重启复验 |

均为未提交工作树构建。修复版四组 JVM XML 合计218项（49/98/68/3），无失败、错误或跳过；诊断版 xposed 测试及global/scoped/instrumentation构建通过。

- 首版定位缓存、单次、连续及PendingIntent收到配置坐标与123.5米海拔，未残留无关MSL海拔，注销后无新增回调。对照缓存未被替换，室内对照连续回调未取得，不能声明完整隔离矩阵通过。
- 修复版 Wi-Fi 返回一个配置BSSID，已连接信息一致；对照返回真实扫描信息。LTE缓存、异步、监听均返回460/01及配置基站字段，对照不含该虚拟基站。普通BLE收到8次配置结果，停止后无新增回调。
- 首版120/165/190 SPM各60秒采集曾通过旧版配对、相邻检测器计数递增、时间戳、总体与中位步频断言。后续复核发现旧校验遗漏首个检测器相对已观测计数基线的增量：五份短/长采集均先收到计数0，随后首个检测器配对计数仍为0。补充回归用例RED→GREEN后，五份记录均在该项失败，长测不能登记完整通过。120/165的20秒采集另有首间隔异常；system_server在这些采集结束时保持PID3688。
- 大传感器报告曾使探针Instrumentation.finish触发TransactionTooLargeException；改为私有文件传输，并用captureId校验报告归属后，60秒采集成功。此故障不等同于系统服务崩溃。
- 第一次修复版热重载检查失败于蓝牙报告无已找到组件。新适配器已登记方法，但漏调classFound导致报告隐藏方法；已补登记。后一次检查仅留下Process crashed，尚无足够证据判断哪个进程崩溃及原因。
- 16秒、无过滤器、请求delayMs=5000的BLE采集没有批量结果。固件BatchScanThrottler默认将无过滤器请求下限提高至20秒，并有退避；还需读取实际属性及日志。因此该采样既不能证明周期批量可用，也不能据此判定派发失败。后续分别验证带地址过滤器的5秒请求和更长的无过滤器请求，保留系统节流。

证据目录：本工作树`.superpowers/sdd/2026-12-06-coloros17-global/`。主要文件为`fixed-environment-checks.json`、`fixed-{wifi,cell,ble}.json`、`fixed-control-{wifi,cell}.json`、`native-{120,165,190}-long-file.json`、`step-baseline-recheck.json`、`diagnostic-hot-reload.log`。原始报告含对照设备环境信息，不纳入Git。

12月7日停止时配置为active=false、native_sensor_enabled=false（diagnostic-stop.log）。12月8日已重新连接并读取状态，后续证据见下节。

仍需完成：崩溃定位、最终构建干净重启，定位权限/取消/超时与force-location范围、BLE周期批量/发现丢失/屏幕切换/目标移除、Wi-Fi开关恢复、多用户电话实例、传感器启动异常与各运动通道、暂停/恢复/停止、锁屏30分钟、原生热重载保护和最终交付。独立评审已完成，其三项发现已本地修复；后续实机故障仍须解决。ColorOS16无真机，只声明自动化回归。


## 2026-12-08 复验进展

本轮开发APK SHA256为 `fb711e234be5d7bcd6b64e37c2f0c94c11ee1e93170ebf949ff04e9e68613b7c`，由未提交工作树构建。新增debug专用诊断活动及有时限的部分唤醒锁，供长时间热重载测试使用。蓝牙OEM未接管扫描诊断现仅对当前选中的模拟调用者记录，避免把关闭模拟时的其他扫描记成模块异常。

| 检查 | 实测结果 | 证据文件 |
| --- | --- | --- |
| 原生热重载保护 | 计步和加速度两后端均记录跳过加载，system_server PID3711保持稳定，测试后active=false且native_sensor_enabled=false | `resume-native-guard-checks.json`、`resume-guard-stop.log` |
| 三进程热重载 | 两轮均通过，Hook数量和配置更新校验通过，system_server=3711、电话=5242、蓝牙=5648，PID保持一致 | `resume-hot-reload.log` |
| BLE带地址过滤器批量 | 35秒6次回调，相邻间隔约5.51秒，地址/RSSI及停止后零回调通过 | `resume-ble-periodic-checks.json` |
| BLE无过滤器批量 | 85秒3次回调，相邻间隔约22秒，符合本次固件节流，停止后零回调通过 | `resume-ble-periodic-checks.json` |
| BLE发现/丢失 | 同一会话移除并恢复广告后，回调类型依次为2、4、2，无重复发现事件 | `resume-ble-found-lost-checks.json` |
| BLE目标移除/恢复 | 扫描保持注册，移除目标后不再返回虚拟广告，重新加入后恢复 | `resume-ble-target-checks.json` |
| BLE PendingIntent批量 | 19秒3次配置结果，扫描启动成功，停止后零回调 | `resume-ble-pending-periodic-checks.json` |
| BLE权限 | 缺少精确位置权限时无虚拟结果，缺少扫描权限时抛出SecurityException | `resume-ble-permission-checks.json` |
| 定位取消/超时 | 预取消请求被拒绝，注册后取消没有后续回调，1毫秒超时返回一次null | `resume-location-permission-checks.json` |
| 粗略定位 | 缓存、单次和连续结果均未返回精确配置坐标，精度至少1000米 | `resume-location-coarse.json` |
| 定位权限 | 普通配置及force_location_enabled配置下，无权限调用的缓存、单次、连续请求均被拒绝 | `resume-location-permission-checks.json` |

旧热重载采集的Process crashed已对应到测试进程pid16424的系统退出记录，reason13、subreason1024、Cached(nirvana)[(instrumentation)]。前台载体修复后的两轮回归通过。此次记录未提供system_server原生崩溃证据。

传感器补充对照各采集12秒。在模拟关闭且原生未加载的条件下，目标和对照都先收到缓存计数7087，再收到同一时间戳的计数7087与检测器1。因此OEM路径自身存在启动事件，旧记录不能单独证明模块生成了该事件。严格校验器继续保留首检测器相对已观测基线的递增检查，尚需干净重启后分离硬件启动与模拟接管时序。

本轮218项JVM测试、9项Python辅助测试通过，global与scoped均构建成功。两项原生后端的NativeLibGuard真机检查通过。后续原生功能验证需要用户完成干净重启。仍需补齐原生启动期、全部运动通道、暂停/恢复/停止、锁屏30分钟、屏幕切换批量、Wi-Fi开关恢复、多用户电话实例、force-location关闭系统定位时的范围和最终配置重发验收。


### 原生启动时序的独立复现

`native-registration-window.cpp`直接包含当前生产版`system_steps.cpp`，使用经过模拟授权的注册与同步初始事件，交由NDK编译后在手机独立进程运行。目标UID延后确认时，输入计数7087及OEM初始检测器后，首检测器配对计数仍为7087。将UID在注册前选中后，同一输入的首检测器配对计数为7088，额外的OEM检测器被过滤。结果保存在`native-registration-window.json`。

该对照将目标识别时序确定为能够产生异常的机制。真实系统中首次注册与目标策略更新的顺序仍需干净重启后确认。生产实现和严格校验器在此次复现中保持原样。


## 2026-12-11 原生启动期修复

用户完成干净重启后，system_server PID3713、首次加载报告无异常。旧开发构建在165SPM、20秒采集中再次出现计数0与初始检测器1配对，约500毫秒后接管。严格检查在首事件递增及整体步频161.75SPM两项失败。

修复包含两部分。

- 两个原生后端共用`SystemSensorTargets`，从各现有用户的已安装包预先获取UID。在Kotlin工作线程应用原有目标及豁免策略，避免首次传感器连接后才发现UID。包清单每500毫秒共享刷新，目标策略改变时立即失效，查询失败时关闭对应原生派发。
- `system_steps.cpp`在服务注册进行中也过滤已选目标的真实步事件。原服务继续授权，原始`sendEvents`继续检查订阅、权限与元数据位置。弱引用失败和未选目标继续使用原事件。

7项目标策略JVM回归通过，其中初始两项先观察到失败。原生同步初始检测器回归先以断言失败退出134，修复后O1/BTI-PAC全5组及O0计步组通过。真机instrumentation确认`UserManager.getUserHandles(boolean)`与`createContextAsUser`包枚举接口可调用，主用户661个包中包含两个探针UID。多用户功能验收仍需实际的第二用户实例。

旧构建在本轮另有稳态数据。暂停和停止后没有计步回调，恢复后中位步频165.016SPM且计数逐步递增。加速度与线性加速度在恢复时出现模拟波形，停止后回到硬件波动范围。重力模长与旋转四元数归一化检查通过。用已知v2测试曲线采集到141个稳态陀螺仪样本，三轴幅度与模板派发相符。这些检查的范围和构建归属记录在`dec11-native-lifecycle-checks.json`及`dec11-gyro-checks.json`，新修复版本仍需复验。

最新构建225项JVM测试、9项Python辅助测试通过，global、scoped与instrumentation APK均构建成功。独立`.coloros17`全局APK已安装，SHA256为`37ab6cd0275f232d1109ed913e533c0c65a414405f1ef2059094a3f6d30e0250`，手机文件哈希一致。更新后自动热重载，system_server PID3713保持一致。原生功能复验需要下一次干净重启，测试模拟已停止且原生开关关闭。

全部改动仍在未提交工作树。最终交付、修复版端到端计步与运动通道、锁屏30分钟及其余完整矩阵继续待验。


### 修复版干净启动后的验收

新启动标识`9f220fdb-2354-484b-88cf-7384d28cbc02`下，system_server PID3709首次加载且无错误。手机APK哈希与`37ab6cd...`修复构建一致。165SPM的20秒采集、120和190SPM各60秒采集通过严格检查，包含首检测器相对缓存计数递增、逐步配对、时间戳单调、步频及注销后零回调。对应检测器数分别55、120、190，PID保持3709。证据为`dec11-fixed-native-checks.json`。

69秒既有订阅生命周期采集中，按应用生产配置模拟暂停、恢复、移除目标、重新加入与停止。暂停配置保持active=true并切到JOYSTICK零速度。暂停、移除目标及停止后的稳定观察区间没有计步回调，加速度、线性加速度和模板陀螺仪恢复硬件波动范围。恢复与重新加入后步频约165SPM，计数按检测器递增，重力模长和旋转四元数归一化通过。采集末注销后没有回调。证据为`dec11-fixed-lifecycle-checks.json`。

本构建的定位缓存/单次/连续/海拔/停止、Wi-Fi连接与扫描去重/对照隔离、LTE缓存/异步/监听PLMN字段/对照隔离通过，见`dec11-final-environment-checks.json`。该组脚本曾因Windows默认GBK读取UTF-8对照报告失败，修正读取编码后使用原报告完成LTE断言。

测试探针新增有时限的health/location前台服务与联合采集模式，10秒检查同时收到定位、传感器、BLE和电话事件，四组注销后回调均为零。该探针的前台服务和部分唤醒锁条件会记录在长测报告中。30分钟连续锁屏采集已准备，等待用户锁屏后计时，完整长测结果仍待取得。


## 2026-12-11 卫星模拟补齐与当前交付状态

用户明确要求结束锁屏测试，以恢复原分支已有功能为目标，优先原生传感器和卫星模拟。锁屏时长从本次验收条件移除。

新增ColorOS17专用GNSS/NMEA派发适配，通过固件的`GnssStatusProvider`、`GnssNmeaProvider`及其监听多路复用器处理已有授权注册。系统继续选择活跃监听、校验AppOps并执行Binder监听回调。启动与首次定位事件每次模拟接管发送一次，卫星状态按1Hz更新。原有GnssStatus引擎继续生成卫星矩阵，NMEA与定位附加卫星信息采用同一份快照。

已取得的卫星实测结果如下。

- 配置4、20、32颗卫星时，卫星数量、星座/SVID、C/N0、仰角、方位角和载波频率通过检查。
- NMEA的坐标、海拔、速度、航向、参与定位卫星数及可见卫星分页由当前快照生成。GSV分页与数量、GSA字段和各语句校验和通过检查。
- 单次注册后切换20与32颗、移除目标、重新加入和停止均已采集。目标移除与停止后返回51颗硬件卫星，其身份集合与独立对照一致。注销后没有新增回调。
- 缺少精确位置权限时，GNSS与NMEA注册均由系统拒绝，未收到卫星或NMEA数据。
- 正向与逆向地理编码均返回配置坐标。

这些分项证据主要来自`134240...`卫星构建。增加构造预检查与关闭同步后的`c6b1c6...`构建6秒卫星复验也通过。随后发现定位附加信息仍将参与定位卫星数限制为12，已改为ColorOS17读取同一卫星快照，修正后的真机复验待恢复连接。

独立评审的三项问题均已处理，回调反射异常保持原始异常类型，硬件导航持续时避免发送模拟停止事件，NMEA分钟舍入正确向度数进位。对应异常与坐标边界回归先失败后通过，评审复核未提出剩余具体问题。

最新全局APK位于`app/build/outputs/apk/global/debug/app-global-arm64-v8a-debug.apk`，SHA256为`7332780a9c162c46d9a48af0e11e616b0ddea861eb6d7e90ad25fba0442ccb8a`。230项JVM测试、global/scoped/instrumentation构建通过。安装全局包返回Success后，连接在后续测试包安装时中断，曾短暂无法取得ActivityManager，随后ADB与Windows现有Android设备接口均消失。目前缺少证据判断是重启、USB连接还是系统故障，不能登记最终真机复验通过。最后一次成功发布的远程配置为active=false且原生关闭。

恢复连接后需要先读取启动实例、模块状态和异常记录，再核验最终卫星附加信息与硬件导航状态切换，并对最终包复验原生传感器和卫星联合运行。先前`37ab6c...`构建的原生120/165/190SPM及运动生命周期通过结果继续保留其构建归属。源码未提交或推送。


## 最终构建复验与使用

最终交付APK位于 `app/build/outputs/apk/global/debug/app-global-arm64-v8a-coloros17-verified.apk`，完整SHA256为`7332780a9c162c46d9a48af0e11e616b0ddea861eb6d7e90ad25fba0442ccb8a`，手机安装文件哈希已核对。全局与scoped APK、androidTest APK均由同一未提交工作树构建，清单位于本地证据目录`reviewed-build-manifest.json`。

恢复连接后，内核启动标识保持不变，system_server已变为PID27040，电话PID27993，蓝牙PID27971。三进程报告均为首次加载且无部署错误。DropBox记录21:12:25发生系统运行时重启，未保留对应system_server异常栈或tombstone，原因仍无法归属。后续联合复验期间PID27040持续稳定。

| 功能 | 最终构建证据 | 结果 |
| --- | --- | --- |
| 原生计步 | 120、165、190SPM各20秒，首检测器计数递增、时间戳配对、步频和注销后无回调 | `final-native-rate-checks.json`通过 |
| 原生运动与卫星联合 | 25秒同时运行计步、加速度、线性加速度、重力、陀螺仪模板、旋转矢量、GNSS/NMEA、定位、LTE及BLE | `final-joint-checks.json`通过 |
| 四种航向通道 | 方向、旋转矢量、游戏旋转矢量、地磁旋转矢量均可订阅，按实际生产RouteEngine航向逐帧核对，最大差异约0.14度 | `final-heading-reference-checks.json`通过 |
| 卫星与定位附加信息 | 25帧20颗卫星、25组NMEA、50次定位，Location附加参与定位卫星数与GNSS/NMEA一致 | `final-joint-checks.json`通过 |
| 连续订阅生命周期 | 69秒同一订阅覆盖运动、暂停、恢复、移除目标、重新加入及停止。运动阶段约165SPM，暂停/移除/停止零模拟步事件，五类注销后回调均为零 | `final-sensor-lifecycle-checks.json`通过 |
| 卫星数量与目标变更 | 同一监听20→32颗，移除目标恢复硬件51颗，重新加入恢复20颗，停止后结束模拟派发 | `final-gnss-lifecycle-checks.json`通过 |
| 地理编码 | 正向及逆向均返回配置坐标 | `geocode-initial.json`已实测 |
| 自动化 | 49项core-geo、110项xposed、68项core-data、3项app-ui，9项Python辅助测试 | 230项JVM及9项Python通过 |

原生陀螺仪继续使用原有录制模板。没有陀螺仪曲线时按原功能保留硬件数据。航向继续使用原运动引擎的连续航向波动，因此即使设置90度，也需要按同一时刻的引擎结果核对。最初按固定90度及稀疏GPS帧比对的探针断言不符合这个行为，已以生产RouteEngine参考计算核验，产品逻辑保持原有语义。

当前使用独立`.coloros17`测试包，因为用户没有原Seagull Local签名密钥。原正式包与`.dev`数据继续保留。系统作用域选择新包的system、电话和蓝牙三个目标，在应用内选定模拟目标后使用原定点、路线或摇杆入口。原生开关继续由用户主动开启。安装更新触发热重载后，原生保护要求干净重启才能重新加载传感器库。

恢复旧版本时，先在新包停止模拟，再由用户在LSPosed撤销新包系统作用域并恢复旧模块选择，然后重启手机。保留原应用数据。此次没有推送或发布仓库。

用户取消的锁屏时长检查已移出本次范围。第二用户电话实例、Wi-Fi硬件开关及关闭系统定位时的force-location范围未在本轮手机操作中实测，保留为覆盖限制。各地图SDK、运动App的真实账号业务流程也需按实际应用确认。

最终收尾复查中，三进程远程配置通道通过，环境数据刷新回归30项通过，9项Python检查通过，global/scoped/androidTest重新构建成功。测试前保存的配置已恢复，当前active=false、native_sensor_enabled=false，system_server仍为PID27040。

交付APK从手机当前安装文件回读，完整哈希与上述真机结果一致。重新构建会打包更新后的适配进度文档，逐项ZIP比较确认当次仅 `assets/ADAPTATION_PROGRESS.md` 不同，DEX与原生库内容一致。`delivery-manifest.json`记录交付APK、重新构建产物和验证日志，`reviewed-build-manifest.json`保留先前构建记录。

## 原生传感器设置入口修复（2026-12-11）

用户通过应用录制步态并启动路线后发现加速度没有变化。检查发现步态v2已保存且启用，但原生开关未写入偏好，发布配置中的 `native_sensor_enabled=false`。设置页仍仅在ColorOS16显示原生开关，之前的探针直接发布启用配置，遗漏了用户正常入口。

设置页与原生后端现共用 `RomRules.isSupportedColorOs`，支持ColorOS16/API36和ColorOS17/API37。默认关闭语义继续由现有设置控制。版本矩阵回归先复现ColorOS17断言失败，修复后231项JVM测试通过，global/scoped/androidTest构建成功。

修复APK已更新到手机，SHA256为 `22a38e9e4123038d7668b70c2cc5ee482d671daf0c29dd67be149603c6378abc`，与安装文件哈希一致。安装后连接短暂断开，恢复时已进入新内核启动实例，system_server PID3754首次加载且无部署错误，安装前后步态数据哈希一致。此次检查没有采集足够的启动原因证据。

用户已从界面启用原生模拟并启动120点路线，实际发布配置为原生开启、全局目标、路线模式。先使用同一录制模板完成15秒独立回放，再直接订阅用户正在运行的路线15秒，实际路线采样使用用户发布的配置。实际路线采样得到319个加速度样本、240个陀螺仪样本，加速度最大轴跨度56.53m/s²，陀螺仪7.63rad/s，41个步事件与累计计步时间戳配对，注销后零回调。原生日志确认 `templates[accel=1 gyro=1]`，PID3754持续稳定，报告无部署错误。测试工具自己的订阅已注销，用户路线保持运行。证据位于本地 `user-gait-issue/ui-gate-fix-checks.json`。

本轮修复版APK保存于 `app/build/outputs/apk/global/debug/app-global-arm64-v8a-coloros17-settings-fixed.apk`。
