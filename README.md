# EPGWeb для Android

Нативное Android-приложение (Java, без внешних зависимостей, minSdk 26 / Android 8.0+)
для сервиса [epg-web](https://github.com/v-bulynkin/epg-web). Те же возможности, что и в веб-интерфейсе: поиск каналов,
категории, избранное, программа дня.

<img width=250px style="float: left;" src="pics/icon.png" alt="Иконка приложения в Android">
<img width=250px style="float: center;" src="pics/search.png" alt="Поиск">
<img width=250px style="float: right;" src="pics/favorites.png" alt="Избранное">

<img width=250px style="float: left;" src="pics/program.png" alt="Выбранная программа">
<img width=250px style="float: center;" src="pics/description.png" alt="Описание передачи">
<img width=250px style="float: right;" src="pics/settings.png" alt="Настройки адреса сервера и учётной записи">

## Возможности

- **Поиск каналов** — регистронезависимый, на стороне сервера.
- **Категории** — в алфавитном порядке, русскоязычные первыми; сброс одним
  нажатием на чип «✕» рядом с поиском.
- **Избранное** — звёздочки справа в списке каналов; фильтр «только избранные».
  Требует входа (логин/пароль от epg-web). При включении фильтра приложение
  гарантирует активную сессию (тихий вход по сохранённым учётным данным),
  иначе сервер при `fav=1` без cookie молча отдаёт пустой список.
- **Программа канала** — лента дат; сегодняшний день помечен зелёной точкой,
  текущая программа поднимается наверх и подсвечивается (только для сегодня).
  Тап по программе — полное описание.
- **Настройки сервера** — схема (http/https) выбирается выпадающим списком,
  адрес вида `host:8123` или `host/epg` (подпутевые развёртывания с BASE_PATH
  работают автоматически). При 401 приложение автоматически повторяет вход
  по сохранённым учётным данным.

## Установка

1. Скопируйте [файл .apk](https://github.com/v-bulynkin/epg-client-android/releases/latest) на телефон.
2. Откройте файл и разрешите установку из этого источника, если система спросит.
3. При первом запуске — диалог «Настройки сервера»: укажите URL сервиса.
   Логин/пароль можно оставить пустыми — вход понадобится только для избранного или если сервер приватный.

## Сборка из исходников

```bash
export JAVA_HOME=<путь к JDK 17>
gradle -p epg-android assembleDebug assembleRelease
```

- Debug APK: `app/build/outputs/apk/debug/app-debug.apk`
- Release APK (подписан): `app/build/outputs/apk/release/app-release.apk`

### Зависимости

Никаких — только Android SDK (framework API) и AGP. Никаких AndroidX,
Kotlin и сторонних библиотек намеренно нет.

## Структура

```
epg-client-android/
├── app/src/main/java/bva/epg/
│   ├── Store.java            # SharedPreferences: сервер, логин, пароль, сессия
│   ├── Api.java              # HTTP-клиент (HttpURLConnection), разбор cookie
│   ├── MainActivity.java     # каналы: поиск, категории, избранное
│   └── ProgrammeActivity.java# программа канала: даты, текущая сверху
└── keystore/release.keystore
```

## Замечания

- Приложение работает по HTTP без ограничений (cleartext разрешён в манифесте) —
  для домашнего/личного сервиса это нормально; при желании можно ограничить
  конкретным хостом через network security config.
- Сессия хранится в SharedPreferences вместе с паролем (нужно для автоповтора
  входа). Это осознанный компромисс для сервиса на 2–3 пользователей.