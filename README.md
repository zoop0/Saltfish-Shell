# Saltfish Shell

**Saltfish Shell** is an Android-first shell permission and wireless ADB project.

> Development status: migration and standalone ADB implementation are in progress. This repository is not yet a release build, and no APK is currently published.

## Project direction

The Android application is the active development target. The PC project is intentionally frozen and is not part of the current migration.

The new implementation is intended to:

- Implement Android Wireless debugging pairing and ADB transport inside Saltfish Shell itself.
- Avoid a runtime dependency on the Shizuku Manager, Shizuku Provider, or Shizuku Binder permission flow.
- Verify the actual ADB shell connection and shell identity before showing activation as successful.
- Keep the activation-method selection page and the user's specified vertical, step-by-step activation progress page.
- Preserve the Theme Store and the existing app navigation and visual design requirements.
- Support exactly three app locales: American English (`en`), Simplified Chinese (`zh-CN`), and Traditional Chinese (`zh-TW`).

## Activation flow requirements

The Android activation UI will guide the user through wireless debugging checks, pairing-service discovery, pairing, ADB TLS connection, shell verification, and a second verification pass.

Android requires user participation for system wireless-debugging pairing. Saltfish Shell will not pretend to read system pairing codes, bypass system confirmation, or report activation success without a verified shell session.

## Branding and icon rules

- Product name: **Saltfish Shell**.
- The standard launcher icon is the red-haired cat-ear character on a white background supplied by the project owner.
- The colorful “Saltfish Shell” artwork is a theme-provided replacement icon only; it must not replace the standard default icon.
- A selected theme may provide an app icon and localized app label. Removing or switching a theme must restore the correct default or currently selected theme state.
- Themes may change appearance, but must not change navigation layout, functionality, or interaction behavior.

## Repository scope

- Android: active development target.
- PC: frozen; do not modify or migrate it during the Android implementation phase.
- The original repository is retained separately and is not overwritten by this project.

## Build and release status

No verified APK release is available yet. Releases will be published only after the Android project has been migrated, the standalone activation flow has been implemented, and CI build and lint checks pass.

## License

See [LICENSE](LICENSE) and the applicable upstream notices for source components retained or adapted in this repository.
