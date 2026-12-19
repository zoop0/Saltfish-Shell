# Android implementation and release requirements

## Product boundary

- This repository contains the Android project only.
- The PC project is frozen and must not be copied, edited, or built as part of Android work.
- Product name: Saltfish Shell.
- Supported locales: English (`en`), Simplified Chinese (`zh-CN`), Traditional Chinese (`zh-TW`).

## Architecture requirements

- Remove all runtime dependencies on Shizuku Manager, Shizuku Provider, Shizuku Binder, and Shizuku user services.
- Implement wireless ADB pairing and ADB TLS transport inside Saltfish Shell.
- Discover pairing and connect endpoints separately (`_adb-tls-pairing._tcp` and `_adb-tls-connect._tcp`).
- Use Android-supported cryptography/keystore APIs and the ADB authentication flow. Preserve notices for any adapted upstream code.
- Never bypass Android's pairing confirmation, extract the system pairing code, or claim a pairing succeeded without protocol confirmation.
- Treat shell access as active only after a real shell command is executed and its identity is checked. Normal ADB shell is generally UID 2000, not root.
- Keep activation state derived from the live connection; do not trust a saved boolean as proof of authorization.

## Activation UX

- The activation chooser is intentionally simple and exposes Wireless debugging as the activation method.
- Show the sequence: enable Developer options, enable Wireless debugging, complete system pairing, establish ADB TLS connection, authenticate the ADB key, launch shell, verify identity.
- If Android requires a pairing code, direct the user to the system pairing page and let the user complete the system-owned confirmation.
- The UI must distinguish paired, connected, authenticated, shell-ready, and verified states.

## Main app UX

- Main navigation: Home, Shell permissions, Status/monitoring, Settings.
- Shell permission controls remain unavailable until the shell identity is verified.
- The terminal may open before activation, but must remain read-only/inactive and clearly explain that activation is required.
- After activation, terminal execution must report stdout, stderr, exit status, and command history. Clear-screen and history operations must not fake command execution.
- Status screens may show only observable device/app state. Do not invent monitoring of other apps' private permission dialogs.

## Theme store and branding

- Keep the existing theme store and its real catalog/network/cache behavior; do not replace it with a static mock screen.
- Themes may override visual appearance and may provide localized app names and launcher icons. A theme must not replace the app's localized display name with a forced English name.
- Default launcher icon: the red-haired cat-eared character on a white background supplied by the project owner.
- The colorful Saltfish Shell wordmark/icon is a theme-provided replacement only; selecting/canceling a theme must update or restore the icon correctly.
- Themes change appearance only; they do not grant shell privileges.

## Release gates

A release APK is acceptable only after all of the following are verified:

1. The standalone Android source tree is complete and builds from a clean checkout.
2. No Shizuku API/provider/Binder/user-service references remain in the app.
3. A real Android device completes pairing, TLS connection, ADB key authentication, shell startup, and UID verification.
4. Shell commands, stderr, exit codes, and terminal history work on-device.
5. Theme store catalog loading, consent, caching, fallback, theme apply/remove, and localized app name/icon behavior are tested.
6. English, Simplified Chinese, and Traditional Chinese are checked.
7. CI succeeds and the APK is linked to the exact tested commit.

Until then, builds are development artifacts and must not be described as a completed release.
