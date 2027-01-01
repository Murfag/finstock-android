# FinStock 0.15.193 · сверка с 0.15.189

[Предыдущая сверка](Audit-0.15.189.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/31390ee59d98df8282fc727800876614aea9527e) · [Автоматические тесты](Verification-0.15.193.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53097868270) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/b3b55059f0d08067721a287d8b6a60e3805b8993/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.02 · F10 | [Три периода в одном месяце](Owner-checks.md#три-периода-в-одном-месяце). Проверены смена ставки, капитализация, подтверждённые проценты, срез, изменение срока и сверка полной книги. Повторяющиеся и неупорядоченные даты отклоняются | Владелец вводит даты по своему договору. Требуется независимая выписка |
| M14.01, M14.05 · D02, D03 | [Цена в ведомости](Owner-checks.md#проверка-цены-в-пробе). Одинаковые рулоны с разными ценами видны отдельно. Повторная проба того же файла воспроизводит прежнюю ведомость. Изменение цены на копейку обнаруживается в E2, единицы пакета в F2 | Цена продажи не задаёт стоимость закупки. Требуется сверка с исходниками владельца |
| M14.04 · D02 | [Ранее введённые остатки](Owner-checks.md#сверка-с-ручными-остатками). Сравнение по материалу и размеру на одном складе. Две записи сверяются с одними и теми же 12 кг без учёта других складов, будущих поступлений и самой пробы | Похожий размер не доказывает повтор. Для своих шаблонов нужна ручная проверка |
| M11.02 · N04 | [Сверка годового примера](../M11/README.md#контрольные-суммы-по-шагам). Проверены обе суммы, база и округление до рубля без промежуточного округления до копеек | В реестре нет согласованных правил. Автоматические начисления отключены |

[Запуск 0.15.190](https://github.com/Murfag/finstock-android/actions/runs/53095784230) выявил ошибку. При новой пробе случайные номера поступлений менялись, поэтому сверка останавливалась на служебном номере раньше цены. В 0.15.191 в Excel добавлено [устойчивое обозначение новых позиций](../M14/README.md#повторная-проба-и-номера-рулонов). Номера в базе и проверка резервной копии сохранены.

В [0.15.191](https://github.com/Murfag/finstock-android/actions/runs/53096846490) успешно прошли [386 тестов](Verification-0.15.191.md), однако на эмуляторе Android 14 сценарий возврата к сверке не нашёл кнопку «Сверить наличие по строкам». В [0.15.192](https://github.com/Murfag/finstock-android/actions/runs/53097304569) выполнено 388 тестов. Отдельная проверка перехода со старой версии не подтвердила ввод суммы 125,50 до обновления. В другом задании системный выбор файла не вернул управление приложению. Оба запуска исключены из числа полностью успешных.

В 0.15.193 действие сверки перемещено выше на экране. [Сценарий проверки](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/tools/transfer-device.py) прокручивает экран к кнопке, сверяет цену за килограмм и за штуку, повторно открывает список и проверяет число расхождений.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/4ef30a807ed66cd86f7f942b4cbf73d28ee8abb0/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/b3b55059f0d08067721a287d8b6a60e3805b8993/docs/M00/FinStock-M00-progress.xlsx) показало изменения в пяти строках задач и четырёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же пять задач в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 382 теста предыдущей версии сохранились. Добавлены восемь.

- [LedgerTest.invalidPayoutCalendarsCannotChangeDepositOrAccrueTwice](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1143)
- [LedgerTest.irregularPayoutsPreserveDatesDuringRateChangeSettlementAndExcel](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1109)
- [MigrationDbTest.bagsShowTheirUnitPriceAndRejectEditedUnitsInTheTrialWorkbook](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2014)
- [MigrationDbTest.changingOnlySalePriceInvalidatesTheOldReportWithoutInventingCost](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1970)
- [MigrationDbTest.priorBagsRequireMatchingLengthMaterialAndWarehouse](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2149)
- [MigrationDbTest.priorStockIsComparedOnceAtCutoffWithoutCombiningNewReceipts](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L2114)
- [TaxRulesTest.annualBreakdownKeepsFractionsUntilWholeRubleRounding](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L113)
- [TaxRulesTest.controlsRejectWrongBaseAndHiddenBranchEvenWithIdenticalTotal](https://github.com/Murfag/finstock-android/blob/31390ee59d98df8282fc727800876614aea9527e/app/src/test/java/io/finstock/pilot/TaxRulesTest.kt#L100)
