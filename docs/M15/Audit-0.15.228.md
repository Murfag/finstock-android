# FinStock 0.15.228 · сверка с 0.15.227

[Предыдущая сверка](Audit-0.15.227.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/30cfa8990bdfb62e29ab336d61c52a080c09c748) · [Автоматические тесты](Verification-0.15.228.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53198342970) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/d12bfc30bfce095d8bb5e607ce9d8cf6e47ba131/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.01 · D02 | [Расход по размерам](../M14/README.md#расход-плёнки-по-размерам). В одной группе отдельно учитываются масса из записей с выпуском и подтверждённый расход без известного выхода | Группировка по месяцу, ширине и толщине. Разные марки одинаковых размеров могут оказаться в одной группе. Нужна сверка с исходными записями |
| M14.05 · D03 | [Ведомость пробы](Owner-checks.md#расход-при-неизвестном-выпуске). Прежняя книга отклоняется после исправления толщины. Повторное чтение и восстановление проверены на учебной базе | Требуются согласованный срез, контрольные итоги и проверка на рабочем устройстве |

## Проверка на учебных данных

В декабре 2,75 кг дали 12 изделий по 25 см и 8 изделий по 30 см. Сумма длин без припусков равна 5,4 м. В январе на 1 кг приходится 10 изделий по 25 см. Ещё по двум рулонам весом по 0,25 кг подтверждено потребление без количества изделий. Общий расход 1,5 кг, известный метраж изделий 2,5 м. Строка за пределами среза исключена.

Проверены две равные массы, дробная ширина, несколько толщин, другая дата, отсутствие размеров, пропуск неизвестного выхода и сохранение пустых ячеек. Изменение общей массы или подстановка нуля вместо неизвестного количества отклоняются. При исправлении толщины с 60 на 70 мкм без изменения выхода прежняя ведомость расходится с пробой в G2 листа «Выпуск по строкам». После записи и восстановления сохраняется разбивка. История выпуска не создаёт новых движений товара или денег.

На эмуляторах Android 14 и 16 выполнена повторная загрузка пробных ведомостей в памяти. В [учебном архиве](https://github.com/Murfag/finstock-android/actions/runs/53198342970/artifacts/18426926298) файл trial-rolls.xlsx создан приложением на Android 14. До и после пересохранения в LibreOffice Calc сверены все значения, числовые типы ширины, толщины, массы и выхода. Пройдены обновление тестовой установки и восстановление К01–К08 на Android 16. Подпись APK и контрольная сумма проверены средствами GitHub Actions. Настольный Excel и реальный телефон в этом прогоне не участвовали.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/343a56dd9148444263db8b84f1e7edc5948d038e/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/d12bfc30bfce095d8bb5e607ce9d8cf6e47ba131/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 481 тест, добавлено ещё четыре.

- [MigrationDbTest.changedFilmGaugeInvalidatesTrialEvenWithSameWeightsAndProductLengths](https://github.com/Murfag/finstock-android/blob/30cfa8990bdfb62e29ab336d61c52a080c09c748/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2411)
- [MigrationDbTest.trialWorkbookRejectsEditedCombinedMassAndInventedPieceCount](https://github.com/Murfag/finstock-android/blob/30cfa8990bdfb62e29ab336d61c52a080c09c748/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2451)
- [NotebookTest.sizeUsageDoesNotGuessMissingDimensionsOrReadPrivateNotesAsSizes](https://github.com/Murfag/finstock-android/blob/30cfa8990bdfb62e29ab336d61c52a080c09c748/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L26)
- [NotebookTest.sizeUsageKeepsUnknownOutputsAndDecimalWidthsSeparate](https://github.com/Murfag/finstock-android/blob/30cfa8990bdfb62e29ab336d61c52a080c09c748/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L6)
