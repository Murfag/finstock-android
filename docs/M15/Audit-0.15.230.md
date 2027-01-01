# FinStock 0.15.230 · сверка с 0.15.229

[Предыдущая сверка](Audit-0.15.229.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/e9409c16692bcfcf73330a2548cf0b200e0d4a68) · [Автоматические тесты](Verification-0.15.230.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53206401254) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/7b3c1aa790ea75088395bba40789908102cc53e8/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.03 · D02 | [Исправление позиции](../M14/README.md#проверка-склада-после-правки-товара). При смене материала или толщины нужно сверить прежние назначения складов для каждой изменённой позиции. | Веса и метраж не позволяют различать физически одинаковые рулоны без маркировки. |
| M14.05 · D02 | [Проба на трёх складах](Owner-checks.md#склад-и-исправление-материала). После перестановки рулонов сбрасываются только выбранные назначения. Проверены ведомость, повтор загрузки и восстановление. | Остатки и дату среза нужно проверить у владельца. |

## Проверка на учебных данных

- Исправление общего заголовка с ПНД на ПВД меняет материал при прежнем весе. Старой пробой нельзя подтвердить новую позицию. До решения по складу блокируются ведомость и репетиция переноса. После подтверждения проверены сравнение с Excel, повторный импорт и пустой денежный журнал.
- У пакетов изменение цены сохранило склад и результат пересчёта. Изменение толщины потребовало подтвердить склад и отдельно сверить количество.
- После перестановки двух рулонов пересчёт остановился. Сброс второй строки вернул оба рулона на основной склад. Третья строка сохранила своё размещение.
- Возврат исходного заголовка не возобновил старое согласие. Исключённая и затем возвращённая строка получила основной склад.

На эмуляторах Android 14 и 16 проверены повторное чтение ведомостей, смена материала с сохранением веса и метража и явное подтверждение склада. Сценарии К01–К08 восстановлены на Android 16 из копии Android 14. В [первой попытке](https://github.com/Murfag/finstock-android/actions/runs/53206401254/job/164764997914) истекло время этапа установки и проверки LibreOffice. В [повторном прогоне](https://github.com/Murfag/finstock-android/actions/runs/53206401254/job/164779448784) на той же ревизии сравнение до и после Calc прошло, включая все ячейки двух пробных ведомостей. Используйте [APK второй попытки](https://github.com/Murfag/finstock-android/actions/runs/53206401254/artifacts/18429708256) и [учебные примеры](https://github.com/Murfag/finstock-android/actions/runs/53206401254/artifacts/18430672549). Срок хранения архивов составляет семь дней.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/3d1724ba8400f12c52c97d15edee2ceb86896233/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/7b3c1aa790ea75088395bba40789908102cc53e8/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 489 тестов, добавлено ещё четыре.

- [MigrationDbTest.bagPriceKeepsWarehouseButGaugeRequiresSeparateStockCheck](https://github.com/Murfag/finstock-android/blob/e9409c16692bcfcf73330a2548cf0b200e0d4a68/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L409)
- [MigrationDbTest.mixedRollDestinationsRequireReviewAfterMaterialHeaderChanges](https://github.com/Murfag/finstock-android/blob/e9409c16692bcfcf73330a2548cf0b200e0d4a68/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L371)
- [MigrationDbTest.obsoleteRollSequenceCanBeResetWithoutDiscardingOtherDestinations](https://github.com/Murfag/finstock-android/blob/e9409c16692bcfcf73330a2548cf0b200e0d4a68/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L441)
- [MigrationDbTest.reversedEditDoesNotReviveApprovalAndExcludedLineLosesItsRoute](https://github.com/Murfag/finstock-android/blob/e9409c16692bcfcf73330a2548cf0b200e0d4a68/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L466)
