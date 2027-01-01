# FinStock 0.15.231 · сверка с 0.15.230

[Предыдущая сверка](Audit-0.15.230.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/b6349b7b06f557f23fba683a3ba82a92c70ae132) · [Автоматические тесты](Verification-0.15.231.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53214779021) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/21a43612c58a461f14dc83417940c9823d4acded/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M11.03 · N04 | [Частичный выбор](../M11/README.md#остаток-по-частично-выбранной-операции). Суммы внутри одного начисления сверяются независимо от пропусков и долей в других начислениях. | Основания включения или исключения определяет пользователь по документам. |
| M11.04 · N04 | [Изменение операций](../M11/README.md#изменение-журнала-во-время-сверки). Запись отклоняется, если с момента сверки изменился состав или версии невыбранных операций периода. | До ввода рабочих формул нужна независимая проверка с бухгалтером. |

## Проверка на учебных данных

- В [примере с четырьмя операциями](Owner-checks.md#частичный-выбор-и-остатки) после восстановления через Excel осталось 400 ₽ расходов и 12,25 ₽ доходов по частичным решениям. По двум обязательствам вместе у тары осталось 100 ₽. Отдельно видна невыбранная доставка 25 ₽.
- Исправленные, отменённые и выходящие за период записи не дают ложного остатка. Проверены нулевое исключение и недопустимые суммы.
- Появление нового поступления до записи первого подтверждённого начисления требует повторной проверки. Операции другого назначения и дня за пределами периода не блокируют запись.
- В учебном закрытом периоде исправлено только название невыбранной операции. Итоги не изменились. Запись по устаревшей сверке отклонена без изменений таблиц. После новой сверки сохранены история, один платёж и переплата 40 ₽. Тестовые формулы доступны только в тестах.

Четыре новых проверки выполнены в Room под Robolectric API 34. В [отдельном прогоне эмуляторов](https://github.com/Murfag/finstock-android/actions/runs/53214779021/job/164791613574) прошли К01–К08, восстановление с Android 14 на Android 16 и сверка учебных таблиц в Calc. Выбор частичных сумм на физическом телефоне требует проверки вручную.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/7b3c1aa790ea75088395bba40789908102cc53e8/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/21a43612c58a461f14dc83417940c9823d4acded/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 493 теста, добавлено ещё четыре.

- [TaxDbTest.closedPeriodRechecksOmittedRevisionsEvenWhenTotalsMatch](https://github.com/Murfag/finstock-android/blob/b6349b7b06f557f23fba683a3ba82a92c70ae132/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L158)
- [TaxDbTest.firstConfirmedBillRejectsLateIncomeButIgnoresOtherPeriodsAndPurposes](https://github.com/Murfag/finstock-android/blob/b6349b7b06f557f23fba683a3ba82a92c70ae132/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L135)
- [TaxDbTest.partialDecisionsSeparateIncomeExpensesExclusionsAndOtherBillsAfterRestore](https://github.com/Murfag/finstock-android/blob/b6349b7b06f557f23fba683a3ba82a92c70ae132/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L72)
- [TaxDbTest.partialReviewSkipsObsoleteInvalidAndVoidedDecisionsUntilRechecked](https://github.com/Murfag/finstock-android/blob/b6349b7b06f557f23fba683a3ba82a92c70ae132/app/src/uiProbe/java/io/finstock/pilot/TaxDbTest.kt#L109)
