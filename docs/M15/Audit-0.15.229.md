# FinStock 0.15.229 · сверка с 0.15.228

[Предыдущая сверка](Audit-0.15.228.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/0e3c7b470091312dde1eaacd9453491420fa646d) · [Автоматические тесты](Verification-0.15.229.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53202617897) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/3d1724ba8400f12c52c97d15edee2ceb86896233/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.03 · D02 | [Разбор заголовков](../M14/README.md#повторная-сверка-расхода). Исключённая дата, группа или размер не передаются следующим строкам | Параметры самостоятельных записей читаются отдельно. Отметка [X] в исходном тексте сама по себе ничего не исключает |
| M14.04 · D02 | [Исправление заголовка и года](Owner-checks.md#исправление-заголовка-после-подтверждения). Изменение одной группы не сбрасывает сверку другой. Возврат прежней даты не восстанавливает старого согласия | Для рабочего переноса нужны согласованный срез и подтверждённые пользователем значения |

## Проверка на учебных данных

При исправлении толщины с 60 на 65 мкм подтверждения сохранились для строк с собственными размерами. Ранее принятые 1 и 2 кг снова включаются в расход только после проверки. После изменения года коротких дат и отказа от подтверждения 4 кг в двух разных годах остаётся по 3 кг. Проба, повтор, возврат и чтение архива не добавляют операций в журнал и на склад.

Идентификатор файла и номер строки проверяются вместе с датой, размерами и последовательностью масс. Отдельно проверены одинаковая сумма при перестановке и объединении весов, эквивалентные десятичные записи, исключение заголовка, перенос даты среза в обе стороны и попытка подтвердить устаревший просмотр.

В общей процедуре подготовки trial-rolls.xlsx изменена толщина с 45 на 50 мкм над ранее принятыми весами. Они должны вернуться на сверку. В учебную ведомость выгружается исходный вариант с подтверждёнными двумя рулонами по 0,25 кг.

На эмуляторах Android 14 и 16 пробные книги записаны и прочитаны в памяти. В [архиве учебных отчётов](https://github.com/Murfag/finstock-android/actions/runs/53202617897/artifacts/18428250732) проверены все ячейки пробных ведомостей до и после пересохранения в LibreOffice Calc. К01–К08 восстановлены на Android 16. На Android 14 проверено обновление с временным сертификатом. Проверку подписи и расчёт SHA-256 выполнил GitHub Actions. Новый диалог на физическом телефоне и рабочий срез не проверены.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/d12bfc30bfce095d8bb5e607ce9d8cf6e47ba131/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/3d1724ba8400f12c52c97d15edee2ceb86896233/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 485 тестов, добавлено ещё четыре.

- [MigrationDbTest.amendedHeaderRequiresNewMassReviewOnlyForAffectedLines](https://github.com/Murfag/finstock-android/blob/0e3c7b470091312dde1eaacd9453491420fa646d/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1312)
- [MigrationDbTest.previouslyConfirmedWeightsDoNotReappearAfterCutoffOrExclusion](https://github.com/Murfag/finstock-android/blob/0e3c7b470091312dde1eaacd9453491420fa646d/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1368)
- [NotebookTest.ignoredHeadingsCannotPassTheirValuesToLaterRows](https://github.com/Murfag/finstock-android/blob/0e3c7b470091312dde1eaacd9453491420fa646d/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L53)
- [NotebookTest.readingBindsDaySourceLineDimensionsAndIndividualRolls](https://github.com/Murfag/finstock-android/blob/0e3c7b470091312dde1eaacd9453491420fa646d/app/src/test/java/io/finstock/pilot/NotebookTest.kt#L40)
