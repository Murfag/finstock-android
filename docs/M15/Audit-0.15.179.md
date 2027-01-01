# FinStock 0.15.179 · сверка с 0.15.177

[Предыдущая сверка](Audit-0.15.177.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/a11795204a2a9a77840e3815661f2be3d2ce931c) · [Автоматические тесты](Verification-0.15.179.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53076470804) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/9a693b4dc5eaf2884b70ae56a62cc11c46d7cfa1/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.05 · D01, D03 | [Сверка сохранённого файла](../M14/README.md#сверка-excel-с-открытой-пробой). При контрольном остатке 9 000,01 ₽ файл совпадает с пробой, но в самой пробе остаётся расхождение. Если в копии ввести 9 000,02 ₽, приложение укажет «Счета · E2». При перестановке длин двух рулонов разного веса указано «Рулоны · D2» | Сравниваются значения ведомости. Для подтверждения исходных остатков нужны отдельные документы. Изменённый после пробы журнал требует новой пробы |
| M14.03 · D02 | [Четыре рулона](Owner-checks.md#рулоны-с-известной-длиной), две известные длины. Полный ввод весов не засчитывает метраж. Перестановка рулонов с сохранёнными парами веса и длины допустима. Изменение даты требует повторной сверки. Изменение условия отражается в листе «Итоги» | [Учебный TXT](../M14/fixtures/roll-lengths.txt) повторяет входные данные теста. Проверить ввод на телефоне и сохранение в редакторе владельца предстоит отдельно |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/c0e13b7aab462487b843333043edc6d219608e81/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/9a693b4dc5eaf2884b70ae56a62cc11c46d7cfa1/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и трёх строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Все 362 тестов предыдущей версии сохранились. Добавлены четыре.

- [MigrationDbTest.knownLengthsCanBeRequiredIndependentlyOfAllWeights](https://github.com/Murfag/finstock-android/blob/a11795204a2a9a77840e3815661f2be3d2ce931c/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1914)
- [MigrationDbTest.trialComparisonDistinguishesAnUnmatchedBalanceFromAnEditedWorkbook](https://github.com/Murfag/finstock-android/blob/a11795204a2a9a77840e3815661f2be3d2ce931c/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1858)
- [MigrationDbTest.trialComparisonRejectsSwappedRollLengthsAndChangedSourceProfile](https://github.com/Murfag/finstock-android/blob/a11795204a2a9a77840e3815661f2be3d2ce931c/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1887)
- [MigrationDbTest.workbookRecordsIndependentLengthChecksAndDetectsRuleChanges](https://github.com/Murfag/finstock-android/blob/a11795204a2a9a77840e3815661f2be3d2ce931c/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L1943)
