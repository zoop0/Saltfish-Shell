# 咸鱼Shell（XianyuShell）

本目录是咸鱼Shell的集成工作区。原有 Saltfish/Shizuku 项目文件保留在仓库原位置，不覆盖上游 Shizuku 管理器。

## 目标结构

- `android-manager/`：从 SukiSU-Nova/SukiSU-Nova 的 `manager/` 导入的 Android 管理器工程，后续在此改造成 Shizuku ADB Shell 管理器。
- `desktop/`：Windows / macOS / Linux 桌面助手（计划采用 Python + PySide6，ADB 作为设备传输层）。
- `protocol/`：Android 与桌面端共享的版本化 JSON API 契约。
- `docs/`：架构、构建、权限边界和兼容性说明。

## 权限边界

咸鱼Shell使用 Shizuku 提供的 ADB Shell 身份（预期 UID 2000），不伪装 Root。Shell 不能代替 KernelSU/Magisk 的内核级 SU、模块挂载、内核刷写或其他 Root 专属能力。任何运行前都必须检查 Binder 状态、授权状态和实际 UID。

## 上游来源

Android 管理器基线：SukiSU-Nova/SukiSU-Nova，导入时固定到提交
`1439545f12bffe0263690ba862139b70ee5f20cf`。
导入时必须保留上游 LICENSE、版权声明和 NOTICE 文件。具体许可证义务以导入源码携带的文件为准。

Shizuku API 与服务参考：RikkaApps/Shizuku-API、RikkaApps/Shizuku。

## 当前状态

仓库集成分支已建立。Android 上游管理器导入由 GitHub Actions 工作流执行；导入后才开始针对实际源码改造与构建验证。当前目录文档不代表 Root 后端已经替换，也不代表 APK 已编译通过。
