# Android implementation requirements

This document is the acceptance checklist for the standalone Saltfish Shell Android application.

## Non-negotiable project boundaries

- Work in this repository, not the original repository.
- Android is the only active target.
- Do not modify or migrate the PC project in this phase.
- Keep the original repository intact.
- Do not claim a feature is complete until its implementation and runtime behavior have been verified.

## Activation entry and selection page

Keep the activation-method selection page in the design previously specified by the project owner. The page must present the wireless debugging option as the activation route. Preserve the compact top bar, back navigation, title, and the expandable wireless-debugging row and its visual hierarchy. Do not replace the page with a generic Android settings screen or a Shizuku hand-off.

## Wireless ADB activation page

Use a vertical, live progress flow. The UI must reflect actual work and actual outcomes:

1. Start the wireless ADB activation flow.
2. Discover/check the ADB pairing endpoint.
3. Stop with a clear error if the endpoint is unavailable.
4. Check existing pairing credentials.
5. Reuse valid credentials when possible.
6. If pairing is needed, discover the pairing service and request the pairing code from the user when Android requires it.
7. Complete TLS pairing and persist the app's own credentials.
8. Check notification permission and explain/request it when required by the app's foreground-service design.
9. Discover the distinct ADB TLS connection endpoint.
10. Connect and authenticate using the app's own ADB key.
11. Start a real shell session and execute an identity check.
12. Only report success after the shell connection and identity check succeed.
13. Run a second verification pass before returning to the home page.

The pairing endpoint and connect endpoint are distinct mDNS services and must not be treated as the same port.

## Platform and security constraints

- Android wireless-debugging pairing requires the user to enable the system feature and provide/confirm the pairing code through the system-provided flow. Do not bypass OS confirmation or fabricate pairing success.
- Never read or guess the system pairing code.
- Do not mark activation successful because a UI button was pressed or a connection was merely attempted.
- ADB shell normally runs as the Android shell user (commonly UID 2000), not root. Display the identity actually returned by the device.
- If pairing or connection fails, stop the flow and show the actual failure; do not continue with fake progress.
- No Shizuku Manager, Shizuku Provider, Shizuku Binder, or Shizuku permission request may be required at runtime.

## Home and navigation acceptance criteria

- Four bottom destinations: Home, Shell permissions, Status/terminal monitor, Settings.
- The home screen shows manager version, device model, and Android version only in its device-information area.
- The service start/stop control must operate on the real shell service.
- Shell-permission access remains disabled until a real privileged shell session is established.
- The terminal may open before activation, but must clearly state that activation is required and must not execute commands without a verified shell.
- After activation, terminal commands must execute through the real shell session and show output, errors, and exit status.
- Status/log views must display real observable events only. Do not claim visibility into other apps' private permission dialogs or inaccessible system state.

## Themes, localization, and icon

- Preserve the Theme Store and real catalog loading, caching, and error states.
- Themes may change visual assets, colors, and localized app labels, but may not change layout, functionality, or interactions.
- Support exactly `en`, `zh-CN`, and `zh-TW`.
- The red-haired cat-ear character on white background supplied by the owner is the standard default launcher icon.
- The colorful Saltfish Shell wordmark image is only an optional theme replacement icon.
- Removing/changing a theme restores the correct default or selected theme icon and localized label.
- Keep Material and Miuix presentation behavior functionally consistent.

## Release gate

A release candidate is not complete until:

- The Android source is present in this repository and builds from a clean checkout.
- Shizuku runtime dependencies, provider declarations, and activation hand-offs are removed.
- Wireless pairing, TLS transport, ADB authentication, and real shell execution are implemented and tested.
- The requested activation and selection pages are present.
- Theme Store, localization, and icon behavior are verified.
- Unit tests, Android lint, and CI build pass.
- The produced APK corresponds to the exact commit being released.
