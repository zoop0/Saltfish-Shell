# Saltfish Shell

**Saltfish Shell** is an independent Android shell-management application. Its Android implementation is being rebuilt around its own wireless ADB pairing client, authenticated ADB transport, and shell session. It is not a Shizuku fork or a Shizuku-compatible manager.

## Project scope

- Android is the active development target.
- The PC application is intentionally frozen and is not modified in this phase.
- Android and PC will ultimately live in separate repositories.
- The Android application must not depend on Shizuku Manager, Shizuku Provider, Shizuku Binder authorization, or Shizuku API artifacts.

## Activation and shell

The activation UI has one user-facing method: **Wireless debugging**. The flow must discover the Android wireless-debugging pairing and connection services, accept the pairing code shown by Android, complete the platform-supported pairing handshake, authenticate an ADB transport, and open a real shell session.

The app must never fake pairing, authorization, Binder readiness, or shell identity. Android system confirmation and pairing-code entry remain user-controlled. A successful activation is recorded only after a real shell command (including `id`) verifies the resulting identity. ADB shell normally runs as UID 2000; this is not root (UID 0).

## Android product requirements

- Keep the activation-method selection page and the dedicated, vertically ordered, live wireless-activation progress page.
- Keep the requested home layout, bottom navigation (Home, Shell permissions, Status/terminal monitor, Settings), theme store, and both Material and Miuix presentation modes.
- Before real shell activation, Shell permissions stays disabled and the terminal is read-only with an activation prompt.
- After activation, terminal commands run through the authenticated ADB shell and show actual stdout, stderr, and exit status.
- Theme-store content must be fetched from configured sources; placeholder/fake catalog entries are not acceptable.
- Themes may override the app icon and localized app name without changing layout or behavior.
- The default launcher icon is the user's supplied red-haired cat-ear character on a white background. The colorful “Saltfish Shell” logo is a theme-provided replacement only, never the default icon.
- Supported UI languages: English (US), Simplified Chinese, and Traditional Chinese.

## Wireless activation flow

1. Start the wireless ADB activation workflow.
2. Discover and validate the pairing endpoint.
3. Check existing pairing credentials.
4. If pairing is required, ask the user to enter the pairing code displayed by Android's native wireless-debugging screen.
5. Complete the authenticated pairing handshake and persist credentials securely.
6. Discover the separate ADB TLS connection endpoint and authenticate the transport.
7. Start the shell session and run an identity check.
8. Re-run the validation sequence before reporting activation success.

Pairing and connection endpoints are distinct services and must be discovered independently. The app must not attempt to bypass Android's pairing confirmation or read the system pairing code.

## Repository rules

- This repository is the standalone Saltfish Shell project.
- Do not modify the frozen PC project during the Android phase.
- Do not add Shizuku API, Provider, Manager, Binder, or UserService dependencies.
- Do not claim a feature is complete until it is implemented and verified on a real build/device.
- Keep upstream notices and licenses for any code whose license permits reuse; independently implement components where reuse is not permitted or appropriate.

## Build status

The repository is a migration baseline. Independent ADB pairing, shell transport, activation UI replacement, dependency cleanup, and APK verification are still work items. A successful repository import is not a successful application build.
