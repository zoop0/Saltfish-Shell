# 咸鱼Shell Android

独立 Android 工程，包名 `com.xianyu.shell`。此工程以 Shizuku API + UserService 提供 ADB Shell 命令执行，不依赖 KernelSU JNI 或 libsu Root 后端。

## 当前功能

- Shizuku Binder 状态、服务 API 版本、UID 和本应用授权状态。
- 请求 Shizuku 授权并绑定 UserService。
- UserService 再次验证自身 UID 必须为 2000。
- 单条命令执行、标准输出/错误输出合并、退出码、超时与输出长度限制。

## GitHub Actions 构建

仓库 Actions → **XianyuShell Android APK**。成功后下载 artifact：`XianyuShell-Android-debug`。

本地构建（需安装 JDK 17、Android SDK 35、Gradle 8.9）：

```bash
gradle :app:assembleDebug
```

APK：`app/build/outputs/apk/debug/app-debug.apk`。

## 使用

1. 安装 Shizuku 并启动服务。
2. Android 11+ 可按 Shizuku 指引通过系统无线调试启动；Android 10 及以下一般需要电脑 ADB。
3. 打开咸鱼Shell，检查 Binder，申请授权并连接 UserService。
4. 输入命令后执行。

## 权限边界

本应用只接受 UID 2000（ADB Shell），拒绝 UID 0 和其他 UID，不将 Root 伪装成 Shell。ADB Shell 不具备内核模块挂载、KernelSU SU profile、内核刷写或任意访问其他应用私有数据的能力。

当前是单命令控制台，不是交互式 TTY；不提供持久会话、终端全屏程序、作业控制或完整终端模拟器。Android 8.0+，Shizuku API v11+。
