# Android migration plan

1. Import upstream SukiSU Nova manager source into `xianyu/android-manager/`, pinning the exact upstream commit and preserving its license notices.
2. Trace all Root call sites before deletion: libsu, RootService, KsuCli, KsuService, Natives JNI, temporary-root, KPM/SUSFS/module operations and all ViewModel/UI dependencies.
3. Replace the permission repository with a Shizuku Binder/UserService implementation. Check binder alive, app permission, runtime UID and service death/reconnect.
4. Remove Root fallback paths from the manager runtime. Do not simply rename Root APIs to Shell.
5. Convert the superuser screen into truthful Shizuku/Shell status and permission diagnostics. Shizuku permission belongs to this manager app; do not present it as per-third-party-app Root authorization.
6. Replace unsupported kernel-module UI with a terminal/log center. Preserve unrelated theme/settings/UI code where its dependency graph permits.
7. Add API compatibility checks and explicit unsupported-state messages.
8. Build debug/release variants in CI; run lint/tests where available. Report source completion, successful build, and install/runtime validation as separate milestones.

Shizuku ADB Shell is not Root. Kernel modules, kernel flashing, mount operations requiring UID 0 and KernelSU-specific SU profiles cannot be recreated by an ADB Shell backend.
