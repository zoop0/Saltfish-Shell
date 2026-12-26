# Saltfish Shell 版本管理后台

这是一个静态 GitHub Pages 管理页。版本历史、APK 文件、公告和正式更新清单都保存在本仓库的 GitHub Releases 与 `docs/app-update.json` 中；不使用 VPS、外部数据库或常驻服务器。

## 首次启用

1. 在仓库 **Settings → Pages → Build and deployment** 中将 Source 设为 **GitHub Actions**。
2. 在 **Settings → Secrets and variables → Actions → Secrets** 配置正式签名密钥：
   - `ANDROID_KEYSTORE_BASE64`：Release keystore 的 Base64 内容。
   - `ANDROID_KEYSTORE_PASSWORD`：keystore 密码。
   - `ANDROID_KEY_ALIAS`：签名 alias。
   - `ANDROID_KEY_PASSWORD`：alias 密码。
   - `ANDROID_SIGNING_CERT_SHA256`：正式签名证书 SHA-256 指纹（64 位十六进制，可带或不带冒号）。
3. 创建 Fine-grained Personal Access Token，只授权 `zoop0/Saltfish-Shell`：
   - Contents：Read and write
   - Actions：Read and write
   - Metadata：Read
4. 等待 `Deploy version management admin` 工作流部署，管理页地址为：
   `https://zoop0.github.io/Saltfish-Shell/`

Token 只在当前浏览器页面内存中使用，不写入 localStorage、Cookie 或仓库。刷新页面后需要重新粘贴。不要在公共设备上使用管理员 Token。

如果项目还没有正式签名密钥，需要先在自己的安全设备上生成一次，并妥善离线备份。**不要每次发布都重新生成密钥**，否则旧版本无法验证新版本签名。

```bash
keytool -genkeypair -v -keystore saltfish-release.jks -alias saltfish \
  -keyalg RSA -keysize 4096 -validity 10000
keytool -list -v -keystore saltfish-release.jks -alias saltfish
base64 -w0 saltfish-release.jks
```

将最后一条命令输出作为 `ANDROID_KEYSTORE_BASE64`，证书详情中的 SHA-256 指纹作为 `ANDROID_SIGNING_CERT_SHA256`。Windows 可用 PowerShell：
`[Convert]::ToBase64String([IO.File]::ReadAllBytes("saltfish-release.jks"))`。
请将 keystore 和密码另行离线备份；丢失正式密钥后，旧安装包将无法通过同一签名身份更新。

## 发布流程

1. 在管理页连接 Fine-grained Token，选择 APK 并填写更新公告。
2. 页面创建 **draft + prerelease** 候选 Release，上传 APK，并触发 `Validate app release candidate`。
3. 验证工作流从指定源码 Commit 重新构建 Release APK，检查包名、versionName、versionCode、签名证书、SHA-256，并逐项比较上传 APK 与源码构建 APK 的非签名文件内容。
4. 只有验证工作流成功后，管理页才会显示“推送正式版”操作，并提供“强制更新（用户不能跳过）”复选框。
5. 不勾选时，客户端显示“立即更新”和“暂时跳过”；勾选时，客户端显示强制更新提示、移除跳过/关闭入口，并阻止正常使用，直到安装新版本。
6. 管理员再次确认后，`Promote validated app release` 才会发布 Release 并更新 `docs/app-update.json`，同时写入 `forceUpdate: true/false`。普通客户端只读取这个正式清单；候选版和 Debug APK 不会进入正式更新通道。

## 安全边界

- 未配置正式 keystore 或证书指纹时，验证会失败关闭，不会发布。
- APK 的权限、动态加载和可疑字符串扫描属于风险提示；即使源码构建内容一致，也不能宣称能百分之百发现所有恶意行为。
- 发布后 Android 客户端仍受系统安装权限和用户确认限制，不承诺后台无条件自动安装。
- GitHub Pages、Actions、Release 存储和下载受 GitHub 免费额度、仓库策略及流量限制，不是无限容量。
- 暂停更新会把正式清单的 `status` 设为 `disabled`；恢复会重新启用当前已发布版本。
- Android 不允许通过降低 versionCode 安装旧版本。需要回滚代码时，应从旧源码重新构建一个更高 versionCode 的新版本，再走完整验证和人工发布流程。

## 正式更新清单

`docs/app-update.json` 默认是 `status: "disabled"` 且 `forceUpdate: false`。只有人工发布工作流会把它改为 `published`。客户端检查包名、下载地址和 SHA-256，并在安装前检查 APK 签名。旧清单缺少 `forceUpdate` 时按普通可跳过更新处理；格式错误的值会被拒绝。强制更新需要成功读取到正式清单才会生效；离线或 GitHub 不可达时，客户端无法得知新发布的强制版本。


## 普通公告与更新公告（相互独立）

### 普通公告

管理页的“普通公告”栏目用于发布通知、维护提醒等非版本信息。可在后台预览（仅当前管理员页面可见，不会发送给用户），确认后再正式发布，也可单独停止。发布只更新 `docs/app-announcement.json`，不会上传 APK、修改版本号、改变更新清单或触发版本更新。Android 客户端按公告内容指纹去重（公告被编辑或重新发布后会再次显示）；用户可以跳过或关闭，不会阻断应用使用。

### 更新公告

管理页“上传最新 APK”区域中的“更新公告”只属于该次 APK 版本。它会随候选 Release 保存，只有官方产物验证通过并正式发布后，客户端才会在对应版本更新提示中展示。普通更新允许跳过；强制更新不允许跳过。发布普通公告不会触发更新，发布 APK 更新也不会改写普通公告。

两类公告都不是应用关闭时送达的系统推送通知。App 每次冷启动（包括从后台划掉后重新点开）会自动拉取普通公告与更新清单；已完成的首次引导不会重播，也不会把应用重置成刚安装状态。管理员 Token 仅在浏览器内存中使用；普通公告发布需要 Contents 写入权限，启动版本验证/发布工作流还需要 Actions 写入权限。

## 主后台直接上传 APK（一键自动发布）

主管理页“上传 APK”栏目用于管理员上传自己构建的新版本 APK；**上传后自动发布上线，不需要再做验证，也不需要再点“提交到后台”**：

1. 填写仅授权 `zoop0/Saltfish-Shell` 的 Fine-grained PAT（Contents：Read and write），Token 只保存在当前页面内存，刷新即清除。
2. 选择发布渠道（正式版 / 测试版）和 `.apk` 文件；页面会直接解析 APK 内 `AndroidManifest.xml` 的真实 versionName / versionCode（并校验包名为 `com.sukisu.nova`），不再只靠文件名猜测，也不会把错误的 versionCode 写进清单。更新说明可留空。
3. 点击“上传并自动发布”，页面自动执行：读取 APK 真实版本 → 计算 SHA-256 → 上传 APK 到 `docs/admin/apk/` → 等待 GitHub Pages 部署生效 → 直接写入 `docs/app-update.json` 或 `docs/app-update-beta.json`（`status: "published"`、`forceUpdate: false`、真实 `sizeBytes`）并上线。
4. 完成后页面会提示已自动发布的版本和下载地址 `https://zoop0.github.io/Saltfish-Shell/apk/文件名`，无需其他操作；App 启动时会自动拉取后台公告与更新清单（优先用 GitHub Contents API 绕过 raw CDN 缓存，失败时回退 raw）并弹出新版本更新弹窗，弹窗内显示真实下载进度条，校验完成后自动跳转系统安装界面。

该通道为管理员直接发布通道，不执行源码重建或签名一致性验证；强制更新等高级字段仍可在「正式版更新 / 测试版」栏目手动提交，完整验证发布流程仍保留在 `advanced.html`。仓库单个 APK 建议不超过 95 MB（GitHub Contents API 上限约 100 MB）；重新上传同名文件会提示是否覆盖。

## Shell 权限 / 终端代码商店（预留）

主后台“代码商店（预留）”栏目用于保存后续代码商店的配置与待审核代码，写入 `docs/community/admin-config.json` 的 `codeStore` 字段：

- `status`：`reserved`（预留未开放）/ `review`（内测审核中）/ `open`（已开放）/ `closed`（暂停提交）
- `reviewMode`：`manual` / `manual_with_scan`
- `entries`：代码条目数组，字段为 `id`、`name`、`category`（`shell-permission` 或 `terminal`）、`description`、`code`、`author`、`version`、`status`（`pending` / `approved` / `rejected`）、`reviewNote`

当前仅预留后台配置入口，不影响现有 App；后续 App 端代码商店上线后直接读取该字段。审核通过前不会在 App 端展示。
