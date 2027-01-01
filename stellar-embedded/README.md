# stellar-embedded

本模块源码复制自 Stellar（https://github.com/roro2239/Stellar，MPL-2.0）的
`server/`、API `aidl/`、`shared/`、`provider/`（`BinderContainer`）与 `shizuku/api`
中的 `rikka.rish` 辅助类，用于把 Stellar 特权服务端内嵌到 Saltfish Shell APK 中。

修改点：
- `ServerConstants.MANAGER_APPLICATION_ID` 改为 `com.sukisu.nova`；
- `Logger` 的配置 Provider authority 改为 `com.sukisu.nova.stellar`；
- `StellarApiConstants.SERVER_VERSION` 固定为 103（不再依赖 Stellar shared BuildConfig）；
- 由 Saltfish 的 `StellarCompatProvider` 负责 `loadConfig`，数据来自授权应用页的
  询问/允许/拒绝决定。

许可证全文见仓库 `THIRD_PARTY_LICENSES/Stellar-MPL-2.0.txt`。
