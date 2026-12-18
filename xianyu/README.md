# 咸鱼Shell（XianyuShell）

本目录是咸鱼Shell集成工作区，原有 Saltfish/Shizuku 文件保留在仓库原位置。

## 工程结构

- `shell-app/`：当前独立 Android Shizuku ADB Shell 应用，可由 Actions 构建 APK。
- `android-manager/`：从 SukiSU-Nova/SukiSU-Nova 导入的原管理器源码基线，作为后续 UI 与功能迁移参考；它仍包含原 Root/KernelSU 调用链，不能把它误认为已完成 Shell 化。
- `desktop/`：Windows / macOS / Linux ADB 桌面助手（Python + PySide6）。
- `protocol/`：Android 与桌面端共用的版本化 JSON API 契约。
- `docs/`：架构、权限边界和迁移说明。

## 当前可构建应用

Android APK 工程位于 `xianyu/shell-app/`。推送该目录的更改到 `xianyu-shell` 分支会自动运行 **XianyuShell Android APK**，成功后在对应 Actions 运行记录的 Artifacts 区下载 `XianyuShell-Android-debug`。

PC 程序位于 `xianyu/desktop/`。在 Actions 运行 **XianyuShell Desktop**，可分别生成 Windows、macOS、Linux 打包产物。

## 权限边界

Android 应用使用 Shizuku UserService，并在应用和服务进程两侧校验 UID 2000（ADB Shell）。它不伪装 Root，不执行 KernelSU 内核模块、SU profile、内核刷写或其他需要 UID 0 的操作。

Shizuku 非 Root 模式下每次重启通常需要重新启动服务。Android 11+ 可按 Shizuku 官方指引使用无线调试；Android 10 及以下通常需要外部 ADB 主机。没有 Root、无线调试或外部 ADB 主机时，普通应用不能自行启动 Shizuku Shell。

## 上游来源

SukiSU Nova 管理器基线：SukiSU-Nova/SukiSU-Nova，固定提交 `1439545f12bffe0263690ba862139b70ee5f20cf`，导入位置 `android-manager/`。保留上游许可证和版权声明。

Shizuku API：RikkaApps/Shizuku-API，使用 `dev.rikka.shizuku:api/provider:13.1.5`。

## 尚未完成的迁移工作

- SukiSU Nova 原管理器界面尚未整体改造成 Shell 管理界面；原工程仍保留 Root 依赖和内核管理功能。
- 当前独立 Android 应用是可单独构建的首期 Shell 控制台，不是原 SukiSU Nova 管理器的完整替代品。
- PC 端当前支持 ADB 设备、Shell 命令、APK 安装、文件传输和 Logcat；尚未接入统一 RPC 的自动配对向导。
- 自动构建成功不等于真机兼容性验证；还需在 Android 设备上测试 Shizuku 连接、授权、命令执行和断线重连。
