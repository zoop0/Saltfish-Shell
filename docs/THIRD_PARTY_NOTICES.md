# 第三方开源声明

## Stellar

- 项目：Stellar — https://github.com/roro2239/Stellar
- 许可证：Mozilla Public License Version 2.0（MPL-2.0）
- 使用范围：Saltfish Shell 的无线调试实现以 Stellar 为蓝本移植，包括无线调试端口发现（mDNS `_adb-tls-pairing._tcp` / `_adb-tls-connect._tcp`）、配对码配对（TLS + `exportKeyingMaterial`）、ADB 连接校验、Root/ADB 状态判定及保活策略。涉及的源码位于：
  - `stellar-adb/src/main/java/com/sukisu/nova/stellaradb/`
  - `adb-plugin/src/main/java/com/sukisu/nova/adbplugin/AdbPairingService.kt`
  - `adb-plugin/src/main/java/com/sukisu/nova/adbplugin/AdbKeepAliveService.kt`
- 修改说明：按 Saltfish Shell 的包名、插件进程与界面进行了适配；TLS 改为使用随应用打包的 Conscrypt Provider 以修复配对 socket 与 `exportKeyingMaterial` 不匹配的问题；配对端口同时支持自动 mDNS 发现和系统配对弹窗里的端口/配对码手动输入；新增前台保活服务自动重连。
- 许可证全文见仓库根目录 `THIRD_PARTY_LICENSES/Stellar-MPL-2.0.txt`（随仓库一并分发）。MPL-2.0 允许修改与再分发，但要求保留许可证与来源声明；本项目的 Saltfish 新增代码仍按项目自身许可证分发。

### 内嵌的 Stellar 特权服务端（授权应用 / Shizuku 兼容）

- 使用范围：`stellar-embedded/` 模块直接取自 Stellar 服务端源码（`server/`）、Stellar API 的 AIDL/共享常量/Provider 容器与 `rikka.rish` 辅助类，并按 Saltfish 包名 `com.sukisu.nova` 调整了管理器包名与配置 Provider 地址；同时从 Stellar v1.1(101000) 发布 APK 中提取了原版 `libstellar.so`、`libchid.so`、`librish.so`（位于 `app/src/main/jniLibs/`）用于启动内嵌服务端与 rish 兼容。
- 修改说明：Saltfish 的「授权应用」页把 询问 / 允许 / 拒绝 结果写入 `com.sukisu.nova.stellar` 配置 Provider，内嵌服务端启动后按原版 Stellar/Shizuku 协议向声明兼容的应用推送 Binder；自动检测改为与 Stellar `ApplicationQueryHelper` 一致的清单元数据/Provider 判定，避免运行时不必要权限授权。
- 许可证：MPL-2.0，全文见 `THIRD_PARTY_LICENSES/Stellar-MPL-2.0.txt`。
