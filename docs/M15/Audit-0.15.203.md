# FinStock 0.15.203 · сверка с 0.15.201

[Предыдущая сверка](Audit-0.15.201.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/800a7a425921bb5c1584636856345c8d099e8506) · [Автоматические тесты](Verification-0.15.203.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53116948995) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/7457bd66ff2c8c30cbee4d5d398de004254e99a9/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M12.02 · R02 | [Сверка прибыли с ведомостью](../M12/README.md#сравнение-с-ведомостью). Проверены отрицательные расходы, расхождение в одну копейку в обе стороны, пустое поле, нулевая и неизвестная стоимость, отбор по одному покупателю и очистка при смене периода | Нужны независимый закрытый период и решение о месяце признания потери |
| M12.05 · R03 | [Сводка замеров](../M12/README.md#сводка-замеров). Проверены различия между первым результатом и повторами, пропуск отменённых действий, диапазоны размера журнала, просмотр и копирование текста | Сравнить отклик на Infinix при переносе согласованной истории |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/b3852048e102f383c06daaaea7758104fbeb8008/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/7457bd66ff2c8c30cbee4d5d398de004254e99a9/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 406 тестов, добавлено ещё пять.

- [AsyncStateTest.reportSummarySeparatesFirstPassAndOnlyCountsCompletedRepeats](https://github.com/Murfag/finstock-android/blob/800a7a425921bb5c1584636856345c8d099e8506/app/src/uiProbe/java/io/finstock/pilot/AsyncStateTest.kt#L323)
- [AsyncStateTest.timingVolumeReportsOnlyTheChosenRange](https://github.com/Murfag/finstock-android/blob/800a7a425921bb5c1584636856345c8d099e8506/app/src/uiProbe/java/io/finstock/pilot/AsyncStateTest.kt#L357)
- [JournalScreenTest.referenceAmountsRemainLocalAndResetOnAppliedPeriodChange](https://github.com/Murfag/finstock-android/blob/800a7a425921bb5c1584636856345c8d099e8506/app/src/uiProbe/java/io/finstock/pilot/JournalScreenTest.kt#L2704)
- [ReportDbTest.profitControlsCompareSignedComponentsAndOnlyVisibleTotalsWithoutWriting](https://github.com/Murfag/finstock-android/blob/800a7a425921bb5c1584636856345c8d099e8506/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L30)
- [ReportDbTest.profitControlsKeepUnknownSeparateFromZeroAndRejectBrokenGrouping](https://github.com/Murfag/finstock-android/blob/800a7a425921bb5c1584636856345c8d099e8506/app/src/uiProbe/java/io/finstock/pilot/ReportDbTest.kt#L16)
