# Android Product Specification

This document is the acceptance baseline for the Android application. It records the user's requested behavior; it does not imply that the implementation is already complete.

## 1. Identity and repository boundaries

- Product name: Saltfish Shell.
- Android version baseline: 1.0.
- Active repository: `zoop0/Saltfish-Shell`.
- Android source lives under `xianyu/android-manager` during the migration baseline.
- PC source is frozen and must not be changed in this phase. It will be separated into its own repository later.
- No Shizuku Manager, Provider, API, Binder permission, or UserService is allowed in the final Android runtime.

## 2. Launcher icon and theme override rules

- Standard default icon on all platforms: the user's supplied red-haired cat-ear character on a white background (the second image supplied on 2026-12-19).
- The colorful “Saltfish Shell” wordmark image is only an optional theme-store replacement icon.
- A theme icon applies only while that theme is selected. Switching or removing a theme restores the icon selected by the current theme state; with no icon override, restore the standard icon.
- Theme-provided app labels must be localized to the active locale (English, Simplified Chinese, or Traditional Chinese). Do not force English or a fixed app name over a theme label.
- Theme changes may affect appearance and localized label/icon only, not layout, features, or interactions.

## 3. Supported languages

Exactly three UI locales:
- English (US): `en`
- Simplified Chinese: `zh-CN`
- Traditional Chinese: `zh-TW`

Lint and missing-translation checks remain enabled. Do not suppress missing translations as a shortcut.

## 4. Home screen

- Top app bar: home icon, Saltfish Shell title, pink Beta label, and the existing search/profile/theme-store entry points. Do not add a duplicate home icon after the Beta label.
- Main status card: running state and a power/stop control. The control must start or stop the actual shell service, not merely change a visual flag.
- With no active skin, use a plain solid panel (white in light mode, black in dark mode) with a centered success check when appropriate. Do not show a large decorative illustration.
- With a selected skin, render its skin content within the same layout.
- Show only manager version, device model, and Android version as device information. Remove statistics, authorization counts, and runtime-duration cards.
- Bottom navigation has exactly four destinations: Home, Shell permissions, Status (terminal monitor), and Settings.

## 5. Shell permission and terminal gating

- Before verified activation, Shell permissions is disabled and cannot be entered.
- The terminal may open before activation but must show “Privilege not acquired; activate first” (localized) and must not execute commands.
- After activation, commands must execute through the app's own authenticated ADB shell session. Display real streaming output, stderr, exit code, command history, and clear-screen behavior.
- Verify actual identity using a command such as `id`. ADB shell UID 2000 is not root UID 0. Never label UID 2000 as root.
- Do not report success from a UI flag, cached boolean, pairing-only state, or a Binder ping.

## 6. Activation method selection page

Keep a dedicated activation-method selection page with a back arrow returning to Home and the title “Choose your activation method”. The only user-facing activation choice is **Wireless debugging** with a dropdown/expand affordance and explanatory content. Do not show obsolete Shizuku, Root, PC, or terminal activation choices as active methods.

## 7. Wireless debugging activation page

Use a dedicated vertically ordered, live progress page. Each row must reflect a real operation and actual result; no fabricated progress. Keep the bottom inline prompt/banner for steps that require user action.

Required sequence:
1. Start wireless ADB activation.
2. Discover and validate the pairing endpoint/port.
3. If the pairing endpoint is unavailable, stop and report the actual port/service error.
4. Check whether this app already has valid pairing credentials.
5. If not paired, guide the user to Android's native “Pair device with pairing code” screen and accept the code entered by the user.
6. Complete the platform-supported TLS/SPAKE2 pairing handshake.
7. Discover the separate ADB TLS connection endpoint; do not reuse the pairing port as the connection port.
8. Authenticate the ADB transport with the app's own ADB key.
9. If the system requires user interaction, pause and show a bottom prompt; resume automatically when the user returns.
10. Open a real shell channel and run an identity check.
11. Re-run the complete validation sequence before displaying activation success and returning Home.

The app cannot silently bypass Android's system pairing confirmation, read the system pairing code, or fabricate system approval. Persist pairing keys securely and detect revoked/invalid credentials. If wireless debugging is disabled or credentials are invalid, guide the user through pairing again.

## 8. Status monitor

Show real events available to this app: connection state, shell process state, package name, activation/identity checks, command output/errors, and observable permission/AppOps changes. Do not claim to observe every permission dialog or every other app's private events where Android does not expose them.

## 9. Theme store

Retain the existing theme store UI and source configuration. Load real catalog data from configured repositories, support cache/ETag behavior and actionable network errors, and never substitute fake theme entries. Keep user-added sources distinct from built-in fallback sources.

## 10. Implementation acceptance gates

A release candidate is not complete until all are true:
- No runtime dependency or source call to Shizuku Manager, Provider, API, Binder, or UserService remains.
- Wireless pairing, ADB authentication, shell channel, command execution, and UID verification work on a real Android device.
- The activation selection page and progress page match the requirements above.
- Theme store, theme icon/name overrides, and all three locales work.
- Home layout, navigation, terminal gating, status monitor, and start/stop controls work.
- Android lint, missing-translation checks, unit tests, and release APK build pass.
- The produced APK artifact is from the new repository's verified commit.

Until these gates pass, describe the state as in development and do not label an APK as final.
