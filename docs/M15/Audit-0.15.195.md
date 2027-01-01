# FinStock 0.15.195 · сверка с 0.15.193

[Предыдущая сверка](Audit-0.15.193.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/c03aa1f1691a22d13d0f28a7ba77fc289de7cd76) · [Автоматические тесты](Verification-0.15.195.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53101613154) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/edc7096670367e6c81267ae33ff3f85a1c9504fd/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M03.01 · F10 | [Оплаченный период](Owner-checks.md#защита-оплаченного-периода) нельзя разбить на два или расширить. Сверяется версия на момент зачисления, включая поступление денег позже срока. При отмене или изменении будущего графика проверен повторный расчёт | Для сверки с договором и решением банка нужна выписка |
| M13.03 · S06, D03 | В [отчёте по складу](../M13/README.md#экземпляры-и-партии) сверяются одинаковые рулоны, дата выбытия, количество, метраж и цена карточки. Подмена кода в E2 или цены в H2 обнаруживается при чтении. В действующем тесте по всем методам оценки добавлена сверка экземпляров | Требуются проверка в настольном Excel и согласование печатной формы |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/b3b55059f0d08067721a287d8b6a60e3805b8993/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/edc7096670367e6c81267ae33ff3f85a1c9504fd/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 390 тестов предыдущей версии сохранились. Добавлены три.

- [LedgerTest.calendarChangeMayPreservePaidMonthAndSplitOnlyFutureDays](https://github.com/Murfag/finstock-android/blob/c03aa1f1691a22d13d0f28a7ba77fc289de7cd76/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1196)
- [LedgerTest.paidPeriodCannotBeSplitOrExtendedWhileItsCreditIsActive](https://github.com/Murfag/finstock-android/blob/c03aa1f1691a22d13d0f28a7ba77fc289de7cd76/app/src/uiProbe/java/io/finstock/pilot/LedgerTest.kt#L1166)
- [ReportDbTest.stockFileKeepsIdenticalRollsDistinctAndDetectsChangedIdAndPrice](https://github.com/Murfag/finstock-android/blob/c03aa1f1691a22d13d0f28a7ba77fc289de7cd76/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1388)
