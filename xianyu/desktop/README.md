# XianyuShell Desktop

Windows / macOS / Linux 桌面助手，使用 Python + PySide6 + Android Platform Tools。

## 功能

- ADB 设备扫描和设备选择
- 无线 ADB 配对码（adb pair）与连接（adb connect）
- 设备属性查询
- ADB Shell 单条命令
- APK 安装
- 文件推送与拉取
- 实时 Logcat 输出和任务停止

## 运行

```bash
python -m pip install -r requirements.txt
python main.py
```

请先安装 Google Android Platform Tools，并确保 `adb` 位于 PATH，或设置 `ANDROID_HOME` / `ANDROID_SDK_ROOT`。

桌面端通过 ADB 与设备通信，不直接调用 Shizuku Binder。ADB 命令仍受设备端 USB / 无线调试授权控制。无线连接前必须先在设备端完成系统配对与调试授权。

当前桌面端为首期功能版；无线配对仍需用户先在手机系统设置中开启无线调试并在同一网络下操作。Android 10 及以下通常没有此功能，请改用 USB ADB。尚未包含设备端 Shizuku UserService RPC 通道、安装包自动签名和完整安装向导。
