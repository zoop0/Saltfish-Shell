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
