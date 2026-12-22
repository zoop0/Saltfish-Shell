# Saltfish Shell（SFShll）

Saltfish Shell 是一款安卓端 Shell 权限管理器，内置主题商店，并提供引导式无线调试激活流程。

> **开发状态：** 项目处于「Root 管理器 → 纯 Shell 权限管理器」的裁剪过程中，暂无发布版 APK。
> 应用以 SukiSU Nova 管理器为界面底座，ADB 配对 / TLS 传输 / 密钥认证 / Shell 会话身份校验已由本项目自行实现（`app/src/main/java/com/sukisu/nova/adb/`）。
> 代码树中仍保留部分 Root 相关模块（libsu、KPM 工具、magica、内核与模块页面），它们**不参与 Shell 权限链路，也不作为可用功能对外提供**，将在后续裁剪中移除。

## 项目结构

- `app/` — 安卓主程序、界面、主题商店、资源文件以及原生代码
- `app/src/main/java/com/sukisu/nova/adb/` — 自研 ADB 配对、TLS 传输、Shell 会话实现
- `ai-api/` — 从安卓源码树保留的可选助手 API 模块
- `docs/` — 实现要求文档、更新通道清单、GitHub Pages 管理页
- `gradle/` — Gradle 包装器以及构建配置

## 项目定位

Saltfish Shell 定位是**只做 Shell 权限，不做 Root**。

- **不含 Root 能力**：全程不调用 `su`，不做 Root 提权，不弹出任何 Root 管理器授权窗口。
- **权限来源唯一**：Android 11 及以上通过系统无线调试（ADB）获得 UID 2000 的 Shell 身份；Android 11 以下走终端调试激活路径。
- **判定标准严格**：只有成功建立 ADB Shell 会话并通过身份校验（执行 `id` 返回 UID 2000），才判定 Shell 权限就绪。配对成功不等于已激活。

## 与技术来源的关系

- **界面与管理器框架**：源于 SukiSU Nova（KernelSU 系，GPL-3.0）。包名、应用类、主题资源与页面骨架仍沿用上游命名，后续版本会逐步替换为 `com.saltfish.shell` 等自有标识。
- **ADB 实现参考**：密钥编解码与 TLS 连接思路参考 Shizuku（Apache-2.0），本项目为改造实现，**不依赖 Shizuku 管理器、Shizuku 服务提供者、Shizuku Binder 或 Shizuku 运行时服务**。
- **交互形态参考**：无线调试配对与终端交互参考 aShell You、Shizuku 的公开设计。

完整的第三方组件与版权归属见 [NOTICE](NOTICE)。

## 权限模型

- 配对（Pair）与连接（Connect）是两个独立步骤：配对只交换身份密钥，配对码仅在首次配对新设备时使用。
- 重连复用已保存的 ADB 密钥，不要求用户重复输入配对码；端口变化时自动重新探测。
- 系统配对确认环节完全交由用户操作，本应用不读取、不伪造、不绕过系统弹窗。
- 授权以应用为单位管理，可随时撤销；授权记录本地持久化。

## 功能板块

- **主页**：Shell 状态卡片、已授权软件数、运行时间、管理器版本 / 手机型号 / 安卓版本、贡献与捐献入口
- **Shell 权限**：授权管理中心，分组展示已授权 / 未授权 / 拒绝 / 不可用应用
- **状态**：连接记录、运行日志
- **设置**：主题切换、基础偏好

## 编译构建

### 环境要求

| 项目 | 版本 |
| ---- | ---- |
| JDK | 21 |
| Android SDK Platform | 37.2 |
| Build Tools | 36.0.0 |
| NDK | 29.0.14206865 |
| CMake | 3.31.0 |
| Gradle | 使用仓库内置 wrapper |

### 构建命令

```bash
./gradlew :app:assembleDebug
```

签名发布构建需要 `KEYSTORE_FILE` / `KEYSTORE_PASSWORD` / `KEY_ALIAS` / `KEY_PASSWORD`，参考 `sign.example.properties`。

> 注意：构建期 `downloadKpmTools` 任务会尝试从网络下载 KPM 工具（`kptools-android`、`kpimg`）并打入 APK。
> 该部分属于待移除的 Root 残留模块，可通过 `KPM_TOOLS_BASE_URL` 指向自有镜像；正式发布前应整体删除该步骤。

### 持续集成

- `.github/workflows/android.yml`：push 到 `master` 或提 PR 时运行单元测试并产出 debug APK
- `.github/workflows/validate-app-release.yml`、`promote-app-release.yml`：release 签名校验与发布晋升
- `.github/workflows/publish-update-metadata.yml`：生成应用更新元数据（`docs/app-update.json`）

## 许可证

本项目以 **GNU General Public License v3.0** 发布，完整条款见 [LICENSE](LICENSE)，第三方组件归属见 [NOTICE](NOTICE)。

由于上游 SukiSU Nova / KernelSU 采用 GPL-3.0：

1. 对外分发 APK 时，必须同时提供与之对应的完整源代码；
2. 不得移除 LICENSE、NOTICE 与源文件中的版权声明；
3. 修改过的文件应保留「已修改」说明。

其中参考自 Shizuku 的派生文件（如 `adb/AdbKey.kt`）同时遵循 Apache-2.0 的相关要求。

## 致谢

上游与参考项目（本项目参考、学习其思路与实现）：

- [Shizuku](https://github.com/RikkaApps/Shizuku)（RikkaW / Xingchen）
- [aShell You](https://github.com/DP-Hridayan/aShellYou)（DP-Hridayan）
- [SukiSU Nova](https://github.com/SukiSU-Nova/SukiSU-Nova) / SukiSU Ultra / KernelSU

团队：小涵（Side 小涵）、NH 工作室、楠风科技
