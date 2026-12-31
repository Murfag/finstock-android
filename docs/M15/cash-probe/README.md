# Ветки категорий в PDF и Excel

Локальный прогон FinStock 0.15.144-m15-monthly, API 36. Пакет io.finstock.pilot.monthly. Учебная база Room создаётся в памяти. [Дополнительный тест](src/CashPdfCheck.kt) входит только в тестовый APK при явном подключении check.gradle. Основной APK, подпись и схема базы от этого не меняются.

[Исходные операции](../../M12/README.md#проверка-на-трёх-уровнях) за 14 марта 2026 года. У расхода и дохода есть одноимённые категории «Авто». Из 10 000 ₽ на карте после расходов на 400 ₽, дохода на 100 ₽, перевода 83 ₽ и комиссии 2 ₽ остаётся 9 615 ₽. На другом счёте 1 USD с оценкой 83 ₽. Эти остатки относятся ко всем операциям, поэтому во всех четырёх отчётах одинаковы.

| Пара файлов | Выбор | Расходы в PDF и Excel | Движений |
|---|---|---:|---:|
| branch-all | Расходы → Авто и потомки | 400 ₽ | 3 |
| branch-business | Та же ветка, ИП и метка «север» | 340 ₽ | 2 |
| branch-after | Тот же фильтр после перемещения «Масла» в «Покупки» | 40 ₽ | 1 |
| branch-moved | Покупки, включая переименованную скрытую «Смазку» | 300 ₽ | 1 |

На Android 16 повторно прочитаны четыре PDF и книги Excel. Внешняя [сверка](compare.py) сопоставила отборы, заголовки, даты, статьи, суммы и идентификаторы документов каждой строки. Совпали все четыре пары. В отчёте для ИП на 340 ₽ также проверено изображение страницы. Видны фильтр, оба счёта, два расхода и две группы. В этом примере каждый отчёт занимает одну страницу.

## Как повторить на чистом эмуляторе

Используйте отдельный тестовый эмулятор Android 16 без аккаунтов и данных. Команды предполагают, что в ANDROID_SERIAL указан именно он. Проверка не требует сети на устройстве. В Windows вместо ./gradlew используйте .\gradlew.bat, если он есть, или установленный Gradle версии из wrapper.

```sh
./gradlew -PparallelTestInstall -I docs/M15/cash-probe/check.gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb install app/build/outputs/apk/debug/app-debug.apk
adb install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w io.finstock.pilot.monthly.test/io.finstock.pilot.CashPdfCheck
```

Ожидается result=PASS и четыре суммы из таблицы. Скопируйте файлы до выключения эмулятора в отдельный каталог. Пример для Bash с установленными pypdf и openpyxl.

```sh
set -eu
dest=$(mktemp -d)
for item in all business after moved; do
  for ext in pdf xlsx; do
    name="branch-$item.$ext"
    adb exec-out run-as io.finstock.pilot.monthly cat "cache/$name" > "$dest/$name"
  done
done
python3 docs/M15/cash-probe/compare.py "$dest"
```

Сверка текста PDF использует порядок элементов системной печати проверенной версии Android. Для обычного набора тестов заново соберите тестовый APK без параметра -I.
