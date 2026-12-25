# Saltfish Shell（SFShll）
Saltfish Shell 是一款安卓端 Shell 权限管理器，内置主题商店，并提供引导式无线调试激活流程。

> **开发状态：** 安卓项目迁移仍在进行。应用模块已移除 Shizuku API 与服务提供者相关集成；自研 ADB 无线配对、TLS 传输、密钥认证与 Shell 会话身份校验（UID 2000）已实现，`:app:testDebugUnitTest :app:assembleDebug` 可产出 debug APK。尚未经过真机回归验证，暂无发布版。

## 项目结构
- `app/` — 安卓主程序、界面、主题商店、资源文件以及原生代码
- `app/src/main/java/com/sukisu/nova/adb/` — 自研 ADB 配对、TLS 传输、Shell 会话与权限管理
- `ai-api/` — 从安卓源码树保留的可选助手 API 模块
- `docs/` — 实现要求文档、正式版 / 测试版更新清单、GitHub Pages 管理页
- `gradle/` — Gradle 包装器以及构建配置

## 项目简介
Saltfish Shell 是 Shizuku 的独立衍生分支。
它不是简单替换图标或文案，而是在完整继承 Shizuku 原生服务框架、通信机制与权限模型的基础上，对管理器界面、授权流程、外观美化和信息展示进行了重新设计。

- 接入方式：Shell 能力由自研 ADB 传输提供，**当前不对外提供 Shizuku 服务与 Binder 接口**，因此适配 Shizuku 的第三方应用暂不能接入本应用。
- 界面重做：借鉴面具类管理器的分区思路，功能拆分为底部导航板块（主页、Shell 权限、状态、设置），并同时适配 Material 3 Expressive 与 Miuix 两套界面。
- 授权管理：在「Shell 权限」页通过已验证的 ADB Shell（UID 2000）真实授予 / 撤销应用运行时权限，以 `dumpsys package` 回读结果为准。
- 主题商店：接入杂鱼面具公开美化商店，支持自制、上传、下载分享主题，自由自定义界面样式。选中主题后可以替换应用图标与名称；默认启动图标为项目提供的红发猫耳角色图像。
- 本项目**不提供 Root 权限授权链路**；仓库中仍保留上游的面具类页面与 libsu 依赖，它们只在设备本身已有 Root 时才可能工作，默认路径只用 ADB Shell（UID 2000）。
- 项目主力目标平台为安卓；PC 端项目已冻结，不再纳入本项目。
- 应用自主实现 ADB 配对与传输逻辑，不得依赖 Shizuku 管理器、Shizuku 服务提供者、Shizuku Binder、Shizuku 运行时服务。
- 无线调试配对、ADB TLS 连接是两个独立步骤，使用各自独立的服务发现记录。
- 系统配对流程交由用户确认。本应用不得读取、伪造、绕过安卓系统的配对确认环节。
- 只有成功建立 ADB Shell 会话并且完成身份校验（通常校验 UID 2000），才判定 Shell 权限就绪。
- 支持语言：简体中文、繁体中文、英文。

## 原版与本分支对比
| 项目 | 原版 Shizuku | Saltfish Shell |
| ---- | ------------ | -------------- |
| 底层服务 | 原生 Shizuku 服务 | 自研 ADB TLS 传输，不提供服务提供者 |
| 页面结构 | 单页面布局 | 分区导航布局，分为主页、Shell 权限、状态、设置 |
| 授权管理 | 弹窗被动授权 | 通过 ADB Shell 真实授予 / 撤销应用运行时权限 |
| 应用识别 | 被动等待应用请求 | 自动扫描已安装应用 |
| 应用过滤 | 无自动过滤 | 自动剔除当前环境不可使用的应用 |
| 界面美化 | 固定样式 | 内置主题商店，支持自定义、分享主题 |

## 功能板块（以代码实际实现为准）
- 主页：Shell 激活状态（大卡片支持主题商店中未激活 / 已激活两套背景）、已授权软件数、累计运行时长（断开暂停、重连继续、跨重启保留）、设备与版本信息
- Shell 权限：搜索与排序、已授权 / 全部应用列表，可查看并真实开关每个应用的危险权限
- 状态：全屏透明只显示文字的监控终端，跟随主题背景与模糊，展示 Shell 屏蔽、连接与权限请求日志
- 设置：主题商店、外观与配色、终端、性能工具（刷新率 / 动画 / 内存 / 显示缩放）、测试版更新通道、关于（点击版本号手动检查更新）
- 终端：命令历史、危险命令二次确认、stderr 着色、退出码显示、可中断执行、输出缓冲区上限保护

## 编译构建
使用 Android Studio 和内置的 Gradle 包装器：
```bash
./gradlew :app:assembleDebug
```

运行单元测试：
```bash
./gradlew :app:testDebugUnitTest
```

## 更新通道与发布自动化
- `docs/app-update.json` — 正式版更新清单
- `docs/app-update-beta.json` — 隔离的测试版更新清单
- `docs/admin/index.html` — 管理后台，可分别查看正式版 / 测试版发布状态并触发发布
- `.github/workflows/` — 测试与构建、正式版 / 测试版发布晋升、清单校验与更新通道切换

## 许可证
本项目以 **GNU General Public License v3.0** 发布，完整条款见 [LICENSE](LICENSE)，第三方组件归属见 [NOTICE](NOTICE)。
由于上游 SukiSU Nova / KernelSU 采用 GPL-3.0，对外分发 APK 时必须同时提供对应的完整源代码，并保留 LICENSE、NOTICE 与版权声明。
参考自 Shizuku 的派生文件（如 `adb/AdbKey.kt`）同时遵循 Apache-2.0 的相关要求。

## 致谢
- [Shizuku](https://github.com/RikkaApps/Shizuku)
- [aShell You](https://github.com/DP-Hridayan/aShellYou)
- [SukiSU Nova](https://github.com/SukiSU-Nova/SukiSU-Nova) / SukiSU Ultra / KernelSU

团队：小涵（Side 小涵）、NH 工作室、楠风科技
