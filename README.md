# Kodme Android (PWA + GeckoView)

Android-обёртка мессенджера «Код.me»: открывает `https://app.kodme.ru` в WebView
на движке **GeckoView** (Firefox) — офлайн-кэш, нативные мосты (камера, загрузка,
push-уведомления), расширение GeckoView.

Источник истины — монорепозиторий платформы; публикация выполняется скриптом оттуда.

## Сборка

```bash
./build.sh --release --podman    # эталонная сборка в контейнере (JDK 21, Android SDK, Gradle)
```

APK появится в `output/kodme-pwa.apk`. Требуется Podman (или Docker) и доступ
в сеть: образ сборки тянет Android SDK, GeckoView и push-SDK из внешних
репозиториев.

## Подпись APK

При отсутствии `app/release.keystore` скрипт сборки автоматически генерирует
новый ключ подписи (alias `kodme-alias`). Для своего ключа положите свой
keystore по этому пути.

## Push-уведомления (опционально)

Конфиги push по умолчанию не включены. Для push-уведомлений создайте свои
проекты и положите конфиги в `app/`:

- `app/google-services.json` — Firebase Cloud Messaging (Google);
- `app/agconnect-services.json` — Huawei Mobile Services (AppGallery Connect).

Без них проект собирается, push-уведомления отключены (плагины push
применяются только при наличии конфигов).

## Настройки

- `pwa-config.json` — URL приложения, `versionCode`/`versionName`, темы,
  разрешения (считывается сборкой);
- `config.json` — описание секций app/pwa/android (справочно).

### Смена URL приложения

`https://app.kodme.ru` — значение по умолчанию (публичный адрес сервиса, не
секрет). Для своего сайта поменяйте `"url"` в `pwa-config.json` — это
единственная точка правки: сборка подставит URL в WebView, intent-filter
(ссылки на домен открываются в приложении), политику навигации и манифест
расширения GeckoView (генерируется из шаблона
`app/src/main/extension-manifest.json`). Дополнительные домены для расширения
при необходимости поправьте в этом шаблоне.

## GitHub Actions

Workflow `.github/workflows/release.yml` собирает APK и публикует GitHub Release
`vX.Y.Z` (версия из `pwa-config.json`) с APK-ассетом — скачивать можно со
страницы релизов.

## Лицензия

MIT — см. LICENSE.
