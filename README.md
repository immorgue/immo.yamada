# Yamada

[Русский](README.ru.md)

LSPosed module for the ColorOS Control Centre.

[Download APK](https://github.com/immorgue/immo.yamada/releases/latest)

## Features

- Move and resize Control Centre tiles using the pencil menu.
- Export a bug report or a separate archive of system APKs from Yamada settings.

## Setup

1. Install Yamada on a rooted ColorOS device with LSPosed that supports libxposed API 102.
2. In LSPosed, enable Yamada for **System UI** (`com.android.systemui`).
3. Restart the affected processes or reboot. Open Yamada and enable **Resizable tiles**.

Compatibility depends on the firmware build.

## Build

Use JDK 17 and Android SDK Platform 37.

```sh
./gradlew :app:assembleDebug
```

On Windows, use `gradlew.bat`. The APK is written to `app/build/outputs/apk/debug/`.

## Bugs

Include your device model, firmware build, Yamada version, and steps to reproduce. Attach the bug report from Yamada settings if available. [GitHub Issues](https://github.com/immorgue/immo.yamada/issues)
