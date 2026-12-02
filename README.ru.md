# Yamada

[English](README.md)

Модуль LSPosed для шторки управления ColorOS.

[Скачать APK](https://github.com/immorgue/immo.yamada/releases/latest)

## Возможности

- Перемещение и изменение размеров плиток через режим редактирования шторки.
- Экспорт багрепорта и отдельного архива системных APK из настроек Yamada.

## Установка

1. Установите Yamada на устройство с ColorOS, root-доступом и поддержкой libxposed API 102 в LSPosed.
2. В LSPosed включите Yamada для **Системного интерфейса** (`com.android.systemui`).
3. Перезапустите эти процессы или перезагрузите устройство. Откройте Yamada и включите изменение размеров плиток.

Совместимость зависит от сборки прошивки.

## Сборка

Понадобятся JDK 17 и Android SDK Platform 37.

```sh
./gradlew :app:assembleDebug
```

В Windows используйте `gradlew.bat`. APK появится в `app/build/outputs/apk/debug/`.

## Ошибки

Укажите модель устройства, сборку прошивки, версию Yamada и шаги воспроизведения. Если возможно, приложите багрепорт из настроек Yamada. [GitHub Issues](https://github.com/immorgue/immo.yamada/issues)
