# XianyuShell Desktop

桌面助手目标平台：Windows、macOS、Linux。

## 技术方向

- Python 3.12+
- PySide6 UI
- Android Platform Tools（adb）
- 通过 `../protocol/` 中的 JSON 契约与 Android 端保持语义一致

## 首期功能范围

设备发现与连接、设备信息、APK 安装、文件传输、受控命令终端、实时 stdout/stderr、任务取消、日志中心、无线调试配对引导。

桌面端直接使用 ADB，不调用 Android Shizuku Binder。USB 与无线 ADB 连接均必须由用户主动建立和授权。

## 当前状态

目前为架构占位文档，桌面程序尚未实现或打包。
