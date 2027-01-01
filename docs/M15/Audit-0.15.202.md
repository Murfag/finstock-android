# FinStock 0.15.202 · сверка с 0.15.201

[Предыдущая сверка](Audit-0.15.201.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/af520c5de7eb313a552fcc5d41db76b98d90139b) · [Автоматические тесты](Verification-0.15.202.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53116163054) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/07b636d43dbeda478c8f8511a83298dc45a39dea/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M12.05 · R03 | [Сводка замеров](../M12/README.md#сводка-замеров). Проверены различия между первым результатом и повторами, пропуск отменённых действий, диапазоны размера журнала, просмотр и копирование текста | Сравнить отклик на Infinix при переносе согласованной истории |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/b3852048e102f383c06daaaea7758104fbeb8008/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/07b636d43dbeda478c8f8511a83298dc45a39dea/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 406 тестов, добавлено ещё два.

- [AsyncStateTest.reportSummarySeparatesFirstPassAndOnlyCountsCompletedRepeats](https://github.com/Murfag/finstock-android/blob/af520c5de7eb313a552fcc5d41db76b98d90139b/app/src/uiProbe/java/io/finstock/pilot/AsyncStateTest.kt#L323)
- [AsyncStateTest.timingVolumeReportsOnlyTheChosenRange](https://github.com/Murfag/finstock-android/blob/af520c5de7eb313a552fcc5d41db76b98d90139b/app/src/uiProbe/java/io/finstock/pilot/AsyncStateTest.kt#L357)
