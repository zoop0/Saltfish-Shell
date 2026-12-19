# Saltfish Shell

Saltfish Shell is an Android-first shell access manager with a theme store and a guided wireless-debugging activation flow.

> **Development status:** Android project migration is in progress. The Shizuku API/provider integration has been removed from the app module and the activation entry has been replaced. The standalone ADB pairing, TLS transport, key authentication, and verified shell session are not complete yet. No release APK is available.

## Project layout

- `app/` — Android application, UI, theme store, resources, and native sources.
- `ai-api/` — optional assistant API module retained from the Android source tree.
- `gradle/` — Gradle wrapper and build configuration.

## Product direction

- Android is the active target. The PC project remains frozen and is not included here.
- The app must implement its own ADB pairing and transport; it must not depend on Shizuku Manager, Shizuku Provider, Shizuku Binder, or Shizuku's runtime service.
- Wireless debugging pairing and ADB TLS connection are separate steps and use separate service discovery records.
- The system pairing code is user-mediated. The app must not read, forge, or bypass Android's pairing confirmation.
- Shell access is not considered active until an actual ADB shell session is established and its identity is verified (normally UID 2000).
- The theme store remains part of the app. Themes may replace the app icon/name while selected; the default launcher icon remains the red-haired cat-eared character image supplied by the project owner.
- Supported app languages: English, Simplified Chinese, and Traditional Chinese.

## Build

Use Android Studio with the Gradle wrapper:

```bash
./gradlew :app:assembleDebug
```

A successful source migration or CI build does not by itself mean wireless activation is complete. Release builds must be gated on real-device pairing, transport, authentication, shell identity, theme-store, and localization tests.

## License

See [LICENSE](LICENSE) and the notices in the imported source files. Third-party code and notices must be preserved when adapting upstream components.
