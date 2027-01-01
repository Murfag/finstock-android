# FinStock 0.15.224 · сверка с 0.15.223

[Предыдущая сверка](Audit-0.15.223.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/161ea99c084292d7f2fa6e20061ecd162c55b196) · [Автоматические тесты](Verification-0.15.224.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53177725110) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/042a984a4028e172d05d65aef9e6eed2f901ed40/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M05.05 · S05 | [Журнал перемещений](../M05/README.md#журнал-перемещений). Проверен переход от маршрута к поступлению, по которому рассчитана стоимость FIFO | Источник стоимости может отличаться от номера перемещённого рулона |
| M08.02 · P03 | [Производство после перевода](Owner-checks.md#от-рулона-до-перемещения-выпуска). Проверены стоимость сырья и выпуска по трём методам, возврат остатка до подтверждения полной потери и чтение полной книги | Нужна сверка с фактическими остатками и производственным журналом |
| M12.03 · R03 | Маршрут при отборе по отправителю и получателю, несколько одинаковых экземпляров, частичный расход, возврат, неизвестная оценка и сравнение Excel с расчётом | Для независимой проверки нужны контрольные итоги владельца |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/da26a59c1f7d412c101612a89ca2b47198db6f54/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/042a984a4028e172d05d65aef9e6eed2f901ed40/docs/M00/FinStock-M00-progress.xlsx) показало изменения в трёх строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же три задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 465 тестов, добавлено ещё пять.

- [JournalScreenTest.warehouseRouteOpensTheDispatchValuationInTheReport](https://github.com/Murfag/finstock-android/blob/161ea99c084292d7f2fa6e20061ecd162c55b196/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2233)
- [ReportDbTest.repeatedRoutesKeepSeparateUnitsAndPreserveMissingCostInExcel](https://github.com/Murfag/finstock-android/blob/161ea99c084292d7f2fa6e20061ecd162c55b196/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1040)
- [ReportDbTest.routeBookMatchesEitherEndpointOnceAndExcludesUnrelatedSites](https://github.com/Murfag/finstock-android/blob/161ea99c084292d7f2fa6e20061ecd162c55b196/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L1004)
- [WorkshopDbTest.delayedLossUsesIssueSiteEvenAfterRemainderWentBack](https://github.com/Murfag/finstock-android/blob/161ea99c084292d7f2fa6e20061ecd162c55b196/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L442)
- [WorkshopDbTest.productionPricesTransferredFilmAndKeepsOriginalOutputSiteInReports](https://github.com/Murfag/finstock-android/blob/161ea99c084292d7f2fa6e20061ecd162c55b196/app/src/uiProbe/java/io/finstock/pilot/WorkshopDbTest.kt#L489)
