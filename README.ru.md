# Yamada

[English](README.md)

Модуль LSPosed для шторки управления и экрана блокировки ColorOS.

[Скачать APK](https://github.com/immorgue/immo.yamada/releases/latest)

## Возможности

- Перемещение и изменение размеров плиток через режим редактирования шторки.
- Виджеты экрана блокировки с фото, коллажами, текстом, календарём и ярлыками приложений.
- Экспорт багрепорта и отдельного архива системных APK из настроек Yamada.

## Установка

1. Установите Yamada на устройство с ColorOS, root-доступом и поддержкой libxposed API 102 в LSPosed.
2. В LSPosed включите Yamada для **Системного интерфейса** (`com.android.systemui`) и **Обоев и стиля** (`com.oplus.wallpapers`).
3. Перезапустите эти процессы или перезагрузите устройство. Откройте Yamada и включите изменение размеров плиток или настройте виджеты экрана блокировки.

Совместимость зависит от сборки прошивки.

## Сборка

Понадобятся JDK 17 и Android SDK Platform 37.

```sh
./gradlew :app:assembleDebug
```

В Windows используйте `gradlew.bat`. APK появится в `app/build/outputs/apk/debug/`.

## Перевод

Скопируйте [английский файл строк](app/src/main/res/values/strings.xml) в `app/src/main/res/values-<язык>/strings.xml`. Сохраните имена ресурсов, параметры вроде `%1$d` и экранирование Android XML. Пропустите строки с `translatable="false"` и добавьте формы множественного числа для своего языка. Добавьте код BCP 47 в [locales_config.xml](app/src/main/res/xml/locales_config.xml) и откройте PR. Для регионального варианта используйте формат Android, например `values-b+pt+BR`. Этот список используется и в приложении, и в системных настройках языка.

## Ошибки

Укажите модель устройства, сборку прошивки, версию Yamada и шаги воспроизведения. Если возможно, приложите багрепорт из настроек Yamada. [GitHub Issues](https://github.com/immorgue/immo.yamada/issues)
