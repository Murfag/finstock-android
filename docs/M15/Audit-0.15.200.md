# FinStock 0.15.200 · сверка с 0.15.199

[Предыдущая сверка](Audit-0.15.199.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/f0b2c7d6b86bed193f6d1f70ddae0da4f35debab) · [Автоматические тесты](Verification-0.15.200.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53112444206) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/3218228912a9ffa420a7dd368feeb4233b840393/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M13.04 · D04 | [Проверка файла для возврата](../M13/README.md#копия-для-возврата-перед-заменой). Проверены потеря доступа, повторная выгрузка тех же данных с тем же ключом, изменение расписания и журнала, восстановление на чистой установке | Требуется испытание на выбранном устройстве с каталогом владельца |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/e87a8fe43ae69af553fc6110cc26727ea6834360/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/3218228912a9ffa420a7dd368feeb4233b840393/docs/M00/FinStock-M00-progress.xlsx) показало изменения в одной строке задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлена та же задача в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Был 401 тест, добавлено ещё два.

- [TransferDbTest.replacementRequiresTheSameReadableSafetyCopyAndRechecksTheSchedule](https://github.com/Murfag/finstock-android/blob/f0b2c7d6b86bed193f6d1f70ddae0da4f35debab/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L632)
- [TransferDbTest.verifiedSafetyCopyDoesNotAllowReplacingALaterJournalRevision](https://github.com/Murfag/finstock-android/blob/f0b2c7d6b86bed193f6d1f70ddae0da4f35debab/app/src/uiProbe/java/io/finstock/pilot/TransferDbTest.kt#L676)
