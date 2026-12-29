# ZimADB

![ZimTools — плитка и приложение](screenshot.png)

Плитка 1×1 для рабочего стола и маленькое приложение — включают и выключают
**беспроводную отладку** (`Settings.Global.ADB_WIFI_ENABLED`), то есть ровно тот
же тумблер, что живёт в Настройках → Отладка по Wi-Fi.

Плюс кнопка **«Перезапустить SystemUI»** — та же команда `am crash com.android.systemui`,
что и с ПК, но без ПК и без перезагрузки телефона. Первый раз система спросит
«Разрешить отладку?» — один тап «Разрешить», и дальше кнопка работает молча.

Плюс **очистка скриншотов** — `.png` из корня хранилища и папок `Screenshot`
(фото, загрузки, документы не трогаются). Вручную кнопкой или сама раз в 15 минут,
если включена галочка «Чистить сама».

## Перезапуск SystemUI без ПК

Приложение подключается к локальному `adbd` (127.0.0.1:5555) обычным adb-протоколом
и получает настоящий shell от uid 2000 — те же права, что у `adb shell` с ПК. Root не нужен.

- `AdbClient.java` — мини-adb-клиент: RSA-ключ (генерится в filesDir), CNXN/AUTH/OPEN/WRTE,
  подпись токена, отправка публичного ключа, выполнение shell-команды
- `SystemUi.java` — три пути по очереди: локальный adb → su → прямой `sh -c`;
  `am force-stop` для SystemUI не используется — стирает обои
- `MainActivity.java` — кнопка, диалог-объяснение, ошибка с готовой командой для ПК

Ограничение прошивки: окно «Разрешить отладку?» рисует сам `system_server`
(`AdbDebuggingManager`) — системное окно поверх всего, приложение его не перехватит
и не отключит без root (`ro.adb.secure`, `/data/misc/adb/adb_keys` — root-only).
На некоторых прошивках `adb_keys` содержит битые строки (`adbd: Invalid base64 key`),
тогда телефон переспрашивает ключ при каждом подключении.

## Как это работает

Android 11+ хранит состояние беспроводной отладки в системной настройке
`adb_wifi_enabled`. У Settings нет публичного API для этого тумблера, поэтому
приложение пишет настройку напрямую — а для этого нужно разрешение
`WRITE_SECURE_SETTINGS`. Его нельзя запросить из кода: только выдать один раз по adb.

```
adb shell pm grant com.zimsoft.zimadb android.permission.WRITE_SECURE_SETTINGS
```

Разрешение остаётся после перезагрузок и обновлений, слетает только при удалении
приложения. Без разрешения тап по плитке открывает экран с гайдом.

## Файлы

- `Adb.java` — чтение/запись настройки, проверка разрешения и Wi-Fi (вся логика в одном месте)
- `AdbWidget.java` — Receiver плитки: тап = toggle, три состояния (зелёный/красный/серый), перерисовка всех плиток (`push`)
- `SyncJob.java` — JobScheduler с триггером на `content://settings/global/adb_wifi_enabled`: плитка обновляется сразу, как настройку тронули где угодно (Настройки, плитка, adb). Без сервиса и уведомления
- `MainActivity.java` — статус, тумблер, гайд, копирование команды, кнопка перезапуска SystemUI
- `AdbClient.java` — мини-adb-клиент для локального adbd (см. выше)
- `SystemUi.java` — перезапуск SystemUI через локальный adb / su / sh
- `res/layout/widget_adb.xml` — сама плитка (только RemoteViews-совместимые View)
- `LiveService.java` — foreground-сервис слежения: Wi-Fi-бродкасты и ContentObserver на `adb_wifi_enabled` → перерисовка в тот же момент
- `WidgetTick.java` — страховочный будильник (90 с), поднимает сервис и плитку после смерти процесса; сюда же `BOOT_COMPLETED` и `MY_PACKAGE_REPLACED`
- `CleanJob.java` — JobScheduler автоочистки `.png` раз в 15 минут (persisted, без уведомления)
- `ZimShots.java` — поиск/подсчёт/удаление `.png` + чистка медиатеки

## Состояния плитки

| вид | смысл |
|---|---|
| зелёная | отладка по Wi-Fi включена |
| графит (светлее, `OFF`) | выключена |
| почти чёрная (`NO WIFI`) | Wi-Fi нет — отладка физически не может работать, тап только подсказывает |

## Синхронизация

- `adb_wifi_enabled` — LiveService (ContentObserver) + JobScheduler content trigger
- `wifi_on` — тот же ContentObserver: Wi-Fi выключили/включили → плитка сама перерисовывается в обе стороны
- тап по плитке — всегда перечитывает реальное состояние
- двойной клик лончера гасится окном 700 мс (`toggle ignored: повтор через N мс` в логе) — XOS присылает клик по виджету дважды с разницей ~150 мс
- страховка: будильник каждые 90 с (`WidgetTick`), плюс `onTaskRemoved` → будильник на +3 с: XOS при свайпе из недавних останавливает даже foreground-сервис (`am_foreground_service_stop STOP_SERVICE`), и сервис возвращается сам
- приложение держим в allowlist (`cmd deviceidle whitelist +com.zimsoft.zimadb`), иначе фон блокируется квотой (`WITHIN_QUOTA`)
- диагностика: `adb shell am broadcast -a com.zimsoft.zimadb.action.PUSH -n com.zimsoft.zimadb/.AdbWidget` → `adb logcat -d -s ZimADB`

## Известное поведение системы

`AdbDebuggingManager` сам пишет `adb_wifi_enabled=0`, когда теряет Wi-Fi-сеть
(в логе `Network disconnected. Disabling adbwifi.`), и не включает отладку, пока сети нет
(`Not connected to any wireless network. Not enabling adbwifi.`). Если в этот момент тапнуть
плитку — система откатит переключение. Это не баг приложения: плитка показывает реальное состояние.

## Сборка

```
C:\Gradle\gradle-9.9.4\bin\gradle.bat -p "C:\ERA 3.6\ZimADB" assembleRelease
C:\Users\NAVI\AppData\Local\Android\Sdk\platform-tools\adb.exe install -r app\build\outputs\apk\release\app-release.apk
```

minSdk 30 (Android 11) — ниже нет самого тумблера беспроводной отладки.

## Версии

- 1.10 — версия в подвале берётся из packageManager (было зашито 1.6)
- 1.9 — кнопка перезапуска SystemUI: adb-авторизация (подпись после «Разрешить»), отмена по повторному тапу
- 1.8 — фикс авторизации adbd и зависания кнопки
- 1.0 — плитка беспроводной отладки
