from __future__ import annotations

import os
import shutil
import subprocess
import sys
from pathlib import Path

from PySide6.QtCore import QProcess, Qt
from PySide6.QtWidgets import (
    QApplication, QComboBox, QFileDialog, QHBoxLayout, QLabel, QLineEdit,
    QMainWindow, QMessageBox, QPushButton, QTextEdit, QVBoxLayout, QWidget,
)


def adb_path() -> str | None:
    found = shutil.which("adb")
    if found:
        return found
    candidates = []
    if os.environ.get("ANDROID_HOME"):
        candidates.append(Path(os.environ["ANDROID_HOME"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))
    if os.environ.get("ANDROID_SDK_ROOT"):
        candidates.append(Path(os.environ["ANDROID_SDK_ROOT"]) / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))
    candidates.append(Path(__file__).resolve().parent / "platform-tools" / ("adb.exe" if os.name == "nt" else "adb"))
    return str(next((p for p in candidates if p.is_file()), "")) or None


class XianyuDesktop(QMainWindow):
    def __init__(self) -> None:
        super().__init__()
        self.setWindowTitle("咸鱼Shell PC 助手")
        self.resize(980, 700)
        self.adb = adb_path()
        self.process: QProcess | None = None

        root = QWidget()
        layout = QVBoxLayout(root)
        title = QLabel("咸鱼Shell · PC 助手")
        title.setStyleSheet("font-size: 24px; font-weight: 700;")
        layout.addWidget(title)
        self.status = QLabel("ADB 未找到" if not self.adb else f"ADB: {self.adb}")
        layout.addWidget(self.status)

        row = QHBoxLayout()
        self.devices = QComboBox()
        self.devices.setMinimumWidth(260)
        row.addWidget(self.devices, 2)
        self.refresh_button = QPushButton("刷新设备")
        self.refresh_button.clicked.connect(self.refresh_devices)
        row.addWidget(self.refresh_button)
        self.pair_address = QLineEdit()
        self.pair_address.setPlaceholderText("配对地址，例如 192.168.1.20:37123")
        row.addWidget(self.pair_address, 2)
        self.address = QLineEdit()
        self.address.setPlaceholderText("连接地址，例如 192.168.1.20:5555")
        row.addWidget(self.address, 2)
        connect = QPushButton("连接")
        connect.clicked.connect(self.connect_wireless)
        row.addWidget(connect)
        pair = QPushButton("配对码")
        pair.clicked.connect(self.pair_wireless)
        row.addWidget(pair)
        layout.addLayout(row)

        actions = QHBoxLayout()
        for text, callback in [
            ("设备信息", self.device_info), ("安装 APK", self.install_apk),
            ("推送文件", self.push_file), ("拉取文件", self.pull_file),
            ("Android 11+ 一键激活", self.activate_android11),
            ("Android 10 及以下激活", self.activate_legacy),
            ("启动 Logcat", self.start_logcat), ("停止任务", self.stop_process),
        ]:
            button = QPushButton(text)
            button.clicked.connect(callback)
            actions.addWidget(button)
        layout.addLayout(actions)

        command_row = QHBoxLayout()
        self.command = QLineEdit()
        self.command.setPlaceholderText("执行 ADB Shell 命令，例如：id")
        command_row.addWidget(self.command, 1)
        run = QPushButton("执行")
        run.clicked.connect(self.run_shell)
        command_row.addWidget(run)
        layout.addLayout(command_row)

        self.output = QTextEdit()
        self.output.setReadOnly(True)
        self.output.setStyleSheet("font-family: Consolas, monospace;")
        layout.addWidget(self.output, 1)
        self.setCentralWidget(root)

        if self.adb:
            self.refresh_devices()

    def append(self, text: str) -> None:
        self.output.append(text.rstrip())

    def selected_device(self) -> str | None:
        value = self.devices.currentData()
        return str(value) if value else None

    def run_command(self, args: list[str], label: str) -> None:
        if not self.adb:
            QMessageBox.warning(self, "ADB 不可用", "请安装 Android Platform Tools，并将 adb 加入 PATH。")
            return
        if self.process and self.process.state() != QProcess.ProcessState.NotRunning:
            QMessageBox.information(self, "任务运行中", "请先停止当前任务。")
            return
        self.process = QProcess(self)
        self.process.setProgram(self.adb)
        self.process.setArguments(args)
        self.process.setProcessChannelMode(QProcess.ProcessChannelMode.MergedChannels)
        self.process.readyReadStandardOutput.connect(
            lambda: self.append(bytes(self.process.readAllStandardOutput()).decode("utf-8", "replace"))
        )
        self.process.finished.connect(lambda code, _status: self.append(f"\n[{label}] exit={code}"))
        self.append(f"$ adb {' '.join(args)}")
        self.process.start()

    def refresh_devices(self) -> None:
        if not self.adb:
            return
        try:
            result = subprocess.run([self.adb, "devices", "-l"], capture_output=True, text=True, timeout=12)
            self.devices.clear()
            for line in result.stdout.splitlines()[1:]:
                parts = line.split()
                if len(parts) >= 2 and parts[1] == "device":
                    self.devices.addItem(line, parts[0])
            self.status.setText(f"检测到 {self.devices.count()} 台已授权设备")
            self.append(result.stdout)
        except Exception as exc:
            self.append(f"设备扫描失败：{exc}")

    def connect_wireless(self) -> None:
        address = self.address.text().strip()
        if address:
            self.run_command(["connect", address], "ADB connect")

    def pair_wireless(self) -> None:
        from PySide6.QtWidgets import QInputDialog
        address = self.pair_address.text().strip()
        if not address:
            QMessageBox.information(self, "无线配对", "先输入手机“使用配对码配对设备”页面显示的配对地址和端口。")
            return
        code, ok = QInputDialog.getText(self, "无线调试配对", "输入手机显示的配对码：")
        if ok and code.strip():
            self.run_command(["pair", address, code.strip()], "ADB pair")
            self.append("配对成功后，请在“连接地址”中填写无线调试主页面显示的 IP 地址和连接端口，再点击“连接”。")

    def android_sdk(self, serial: str) -> int | None:
        try:
            result = subprocess.run(
                [self.adb, "-s", serial, "shell", "getprop", "ro.build.version.sdk"],
                capture_output=True, text=True, timeout=10,
            )
            return int(result.stdout.strip()) if result.returncode == 0 else None
        except (OSError, subprocess.SubprocessError, ValueError):
            return None

    def start_shizuku_for_device(self, serial: str, minimum_sdk: int | None) -> None:
        sdk = self.android_sdk(serial)
        if sdk is None:
            QMessageBox.warning(self, "无法识别 Android 版本", "请确认设备已授权连接，然后刷新设备列表。")
            return
        if minimum_sdk == 30 and sdk < 30:
            QMessageBox.warning(self, "Android 版本不匹配", "此入口仅适用于 Android 11 及以上设备。")
            return
        if minimum_sdk is None and sdk >= 30:
            QMessageBox.warning(self, "Android 版本不匹配", "此入口用于 Android 10 及以下设备，请使用 Android 11+ 激活入口。")
            return
        if sdk < 30:
            QMessageBox.information(
                self, "旧版 Android 激活",
                "已识别为 Android 10 及以下。请使用 USB 数据线连接，并在手机上允许 USB 调试授权。",
            )
        else:
            QMessageBox.information(
                self, "Android 11+ 激活",
                "已识别为 Android 11 及以上。设备可通过 USB ADB 或已配对的无线 ADB 连接。",
            )
        self.run_command(
            ["-s", serial, "shell", "sh", "/sdcard/Android/data/moe.shizuku.privileged.api/start.sh"],
            f"Shizuku start (Android SDK {sdk})",
        )
        self.append("激活命令已提交。手机端会自动检测 Shizuku Binder，并弹出本应用授权请求；授权后自动连接 Shell，无需重新配对。")

    def activate_android11(self) -> None:
        serial = self.selected_device()
        if not serial:
            QMessageBox.information(self, "未选择设备", "请先连接并选择一台 Android 11 及以上设备。")
            return
        self.start_shizuku_for_device(serial, 30)

    def activate_legacy(self) -> None:
        serial = self.selected_device()
        if not serial:
            QMessageBox.information(self, "未选择设备", "请先通过 USB 连接并选择一台 Android 10 及以下设备。")
            return
        self.start_shizuku_for_device(serial, None)

    def device_info(self) -> None:
        serial = self.selected_device()
        if serial:
            self.run_command(["-s", serial, "shell", "getprop"], "device properties")

    def run_shell(self) -> None:
        serial = self.selected_device()
        command = self.command.text().strip()
        if serial and command:
            self.run_command(["-s", serial, "shell", "sh", "-c", command], "shell")

    def install_apk(self) -> None:
        serial = self.selected_device()
        if not serial:
            return
        path, _ = QFileDialog.getOpenFileName(self, "选择 APK", "", "Android APK (*.apk)")
        if path:
            self.run_command(["-s", serial, "install", "-r", path], "install")

    def push_file(self) -> None:
        serial = self.selected_device()
        if not serial:
            return
        path, _ = QFileDialog.getOpenFileName(self, "选择要推送的文件")
        if not path:
            return
        remote, ok = self.ask_path("目标设备路径", "/sdcard/Download/")
        if ok:
            self.run_command(["-s", serial, "push", path, remote], "push")

    def pull_file(self) -> None:
        serial = self.selected_device()
        if not serial:
            return
        remote, ok = self.ask_path("设备文件路径", "/sdcard/Download/")
        if not ok:
            return
        path, _ = QFileDialog.getSaveFileName(self, "保存到电脑")
        if path:
            self.run_command(["-s", serial, "pull", remote, path], "pull")

    def ask_path(self, title: str, default: str) -> tuple[str, bool]:
        from PySide6.QtWidgets import QInputDialog
        return QInputDialog.getText(self, title, title, text=default)

    def start_logcat(self) -> None:
        serial = self.selected_device()
        if serial:
            self.run_command(["-s", serial, "logcat", "-v", "time"], "logcat")

    def stop_process(self) -> None:
        if self.process and self.process.state() != QProcess.ProcessState.NotRunning:
            self.process.terminate()
            if not self.process.waitForFinished(1500):
                self.process.kill()
            self.append("[已停止当前任务]")


if __name__ == "__main__":
    app = QApplication(sys.argv)
    window = XianyuDesktop()
    window.show()
    sys.exit(app.exec())
