# 适配进度

本文件记录各系统 / 机型在两个模拟方案下的**实机验证**情况，是"现在到底适配到哪了"的唯一出处。
只登记在真机上实际测过的结果，没测过的一律写"未验证"，不要凭推测填写。

- 两个方案的区别见 Release 说明：`scoped` = 非全局（Hook 作用域内的目标 App），`global` = 全局（Hook 系统进程）。
- 全局方案按系统走不同的适配器，架构说明见 [vendor/README.md](xposed/src/main/java/com/vincenthzr/locationspoofer/xposed/hooks/vendor/README.md)，
  如何定位系统接口见 [ADAPTATION_GUIDE.md](xposed/ADAPTATION_GUIDE.md)。

- 全局方案实测时，App"系统适配 → Hook 运行状态"页会列出每个组件是否找到类、方法是否挂上，可作为登记依据。
- "按系统"表格第一列的系统名会被 App 用来查找"本机状态"（关键字见 `core-geo` 的 `RomFamily.progressKeywords`），改名时注意保留。

**状态说明**：✅ 实测通过 · ⚠️ 部分可用（见备注） · ❌ 实测不可用 · ❔ 未验证

---

## 全局方案（global）

### 按系统

| 系统 | 适配器 | 状态 | 已验证的系统版本 | 备注 |
|---|---|---|---|---|
| 小米 HyperOS / MIUI | `HyperOsVendor` | ✅ | HyperOS 4、HyperOS 3 | HyperOS 4 为完整实测；HyperOS 3（REDMI K90 Ultra / OS3.0.308.0.WHPCNXM）实测 global 定位注入可用，其余组件未逐一复验，见 [#74](https://github.com/HuangZhuoRui/LocationSpoofer/issues/74) |
| OPPO ColorOS / 一加 OxygenOS | `ColorOs17Vendor`（API 37）/ `ColorOs16Vendor`（API 36）/ `ColorOsVendor` | ⚠️ | ColorOS 16 / Android 16、ColorOS 17 / Android 17 | 两代均为部分实测；ColorOS17 PKR110 独立探针定位、Wi-Fi、LTE、普通 BLE 和原生步频长测已有结果，12月11日原生计步和运动生命周期、卫星/NMEA分项已通过。最终修订包传感器、卫星/NMEA、定位、LTE和BLE联合真机检查通过。OxygenOS 未验证。见 [16 范围](docs/adaptation/coloros16.md)、[17 验收记录](docs/adaptation/coloros17.md) |
| 三星 One UI | `OneUiVendor` | ❔ | — | 同上 |
| vivo OriginOS、荣耀 MagicOS、魅族 Flyme 等 | 无（落到 `AospVendor`） | ❔ | — | 尚无专用适配器 |
| 原生 AOSP / 类原生 | `AospVendor` | ❔ | — | 基线适配器，尚无实机验证记录 |

### 按组件（HyperOS 4）

| 组件 | 所在进程 | 状态 | 备注 |
|---|---|---|---|
| 定位（GPS / 网络 / 被动 provider） | system_server | ✅ | |
| Wi-Fi 扫描结果与已连接信息 | system_server | ✅ | |
| 网络状态脱敏（NetworkCapabilities） | system_server | ✅ | |
| AppOps 模拟定位检测规避 | system_server | ✅ | |
| 基站信息 | com.android.phone | ✅ | |
| 蓝牙扫描 | com.android.bluetooth | ❔ | Android 17 的扫描入口已迁到 `le_scan.ScanBinder.registerAndStartScan`，已适配并确认挂载成功（Hook 运行状态页）；虚拟信标的实际派发尚未实测 |

### 按组件（ColorOS 16，PJX110）

以下实机结果来自拆分前已安装的完整版本。移除原生传感器及修订配置兜底后的评审 APK 已构建，尚未做重启端到端复验。

| 组件 | 状态 | 验证范围 |
|---|---|---|
| Hook 状态报告 | ✅ | system_server、电话、蓝牙三份报告可读取，挂载无报错 |
| 配置同步 | ✅ | 拆分前版本五份配置一致；新增失败路径另有 6 项隔离测试 |
| 定位 | ⚠️ | 早期缓存查询通过；持续定位、运动世界校园崩溃复测未完成 |
| Wi-Fi | ⚠️ | 早期扫描与连接信息通过，最终版未复测 |
| 基站 | ✅ | 缓存查询、异步请求、监听；目标与对照应用隔离 |
| 蓝牙 | ✅ | 普通/PendingIntent、地址过滤、批量、主动刷新、发现/丢失、目标切换 |
| 原生传感器 | ❔ | 本评审分支不包含；独立分支评审与验证 |

### 按组件（ColorOS 17，PKR110）

以下为未提交开发构建的独立客户端探针结果，探针不在 Xposed 作用域内；不同构建的证据不可混用。完整 APK 哈希和剩余范围见 [验收记录](docs/adaptation/coloros17.md)。

| 组件 | 状态 | 验证范围 |
|---|---|---|
| 定位 | ⚠️ | 缓存/单次/连续/PendingIntent、海拔及停止回调已有实测。12月8日粗略权限、取消、超时与无权限拒绝通过。最终构建已在新system_server实例中完成联合定位复验 |
| Wi-Fi | ⚠️ | 修复版连接信息、扫描去重、非目标隔离通过；关闭与恢复未验证 |
| LTE | ⚠️ | 修复版缓存/异步/监听 MCC460、MNC01、基站字段及非目标隔离通过；多用户未验证 |
| BLE | ⚠️ | 普通回调、PendingIntent、地址过滤、flush及停止已有结果。12月8日周期批量、发现丢失、目标移除恢复与权限检查通过。最终构建与原生传感器、卫星联合及目标切换复验通过 |
| 卫星/NMEA | ⚠️ | 4/20/32颗矩阵、报文坐标/校验和/分页、目标移除恢复及权限检查通过。定位附加卫星数一致性及修订后联合复验通过 |
| 原生传感器 | ⚠️ | 修复版干净启动后120/165/190SPM严格计步检查通过，暂停/恢复/停止、目标移除/恢复、加速度/线性/重力/旋转矢量及模板陀螺仪分项通过。最终包联合复验、69秒连续订阅生命周期通过，四种航向通道与生产引擎一致 |
| 热重载与稳定性 | ⚠️ | 两轮三进程热重载及原生保护通过。连接中断期间发生系统运行时重启，原因未归属。恢复后最终包联合复验PID27040稳定。用户已取消锁屏长测 |

### 实测设备

| 设备 | 系统版本 | 验证日期 | 备注 |
|---|---|---|---|
| 小米 17 Pro Max | HyperOS 4 | 2026-09 | 全局方案开发与验证机 |
| REDMI K90 Ultra (M332BF / warsaw) | HyperOS 3 / OS3.0.308.0.WHPCNXM / Android 16 | 2026-09 | KernelSU (ksud 4.2.0) + LSPosed v2.2.0（7854），global v3.0.0-beta-2 (arm64-v8a)；实测定位注入可用（`getLastLocation` provider=fused/network），其余组件未逐一复验，见 [#74](https://github.com/HuangZhuoRui/LocationSpoofer/issues/74) |
| PJX110 | ColorOS 16 / PJX110_16.0.1.301 / Android 16 | 2026-09 | LSPosed IT 2.1.1（7846），仅限上述部分验证 |
| PKR110（一加 Ace 5 Pro） | ColorOS 17 / PKR110_17.0.0.101(CN01) / Android 17 | 2026-12 | KernelSU + LSPosed 2.2.2（7954）/ API102；独立 .coloros17 测试包，仅限上述部分验证 |

---

## 非全局方案（scoped）

| 设备 | 系统版本 | Root / LSPosed | 验证内容 | 状态 |
|---|---|---|---|---|
| 小米 Mi 10 Pro | Android 15 | SukiSU + LSPosed (API 101+) | 高德定位 SDK 回调（`com.bxkj.student` 跑步流程），见 PR #69 | ✅ |

> 非全局方案是项目的原有方案，历史上验证过的机型尚未整理进来，欢迎补充。

---

## 目标应用兼容性

| 应用 | 全局方案 | 非全局方案 | 备注 |
|---|---|---|---|
| 高德地图 | ✅ | ❔ | |
| 百度地图 | ✅ | ❔ | |
| 微信 | ✅ | ❔ | |
| TIM | ✅ | ❔ | |
| 淘宝 / 闲鱼 | ⚠️ | ❔ | 位置已正确模拟，但淘宝发送位置时仍提示"定位失败"，怀疑是服务端 IP 归属地校验，待确认 |

---

## 如何更新本文件

完成一次实机验证后，在对应表格里新增或修改一行，至少写清楚：

1. **设备与系统版本**：系统版本写真实的版本号，可以用下面的命令取得（小米为例）：
   ```bash
   adb shell getprop ro.mi.os.version.name
   ```
   ```bash
   adb shell getprop ro.build.version.release
   ```
2. **Root 方案与 LSPosed 版本**：确认框架支持 libxposed 远程配置；记录实际版本以便复现连接和通知问题。
3. **验证了哪些组件 / 应用**：没测的保持 ❔，不要因为"应该没问题"就标 ✅。
4. **验证日期**：精确到月即可。
5. **问题与现象**：标 ⚠️ 或 ❌ 时写明现象，最好附上关键日志或 issue 链接。

新增了厂商或系统版本适配器（`vendor/profiles/` 下）时，同时在"全局方案 → 按系统"里补一行。
