# 咸鱼Shell Android

这是当前可单独构建的 Shizuku ADB Shell 应用模块，包名 `com.xianyu.shell`。

## 功能

- Shizuku Binder 在线状态检测。
- Shizuku API 版本、服务 UID 和本应用授权状态展示。
- 申请 Shizuku 权限并绑定 UserService。
- UserService 在独立 Shell 身份进程中执行单条命令，显示合并后的标准输出/错误输出和退出码。
- 每条命令最长 30 秒（服务端硬上限 120 秒），输出最多 64 KiB。
- 强制校验执行进程 UID 必须为 2000；UID 0 或其他身份均拒绝执行。

## 构建

在仓库根目录的 Actions 页面运行 **XianyuShell Android APK**，或者在本目录的父 Gradle 工程执行：

```bash
./gradlew :shell-app:assembleDebug
```

APK：`shell-app/build/outputs/apk/debug/shell-app-debug.apk`。

## 使用

1. 安装并启动 Shizuku。
2. Android 11+ 可按 Shizuku 指引使用无线调试启动；Android 10 及以下通常需要电脑 ADB。
3. 打开咸鱼Shell，检查 Binder，申请授权并连接 Shell 服务。
4. 在命令框输入命令后执行。

## 边界与限制

- 这是 Shizuku ADB Shell，不是 Root；不提供内核模块、KernelSU SU profile、内核刷写或访问其他应用私有数据的能力。
- 当前命令面板按单条命令执行，不是交互式 TTY；不支持持久 shell 会话、作业控制或完整终端模拟器。
- Android 8.0+（API 26+）。
- Shizuku 官方 API 要求服务端 API v11+；低版本显示不支持。
- Shizuku 每次重启后可能需要重新启动服务。Android 11 以下通常需要外部 ADB 主机。
