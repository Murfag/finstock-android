# FinStock 0.15.219 · сверка с 0.15.218

[Предыдущая сверка](Audit-0.15.218.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/3b53ecf8092b6ef7f7417215533d80716dbed6f1) · [Автоматические тесты](Verification-0.15.219.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53154002115) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/794063815be40ec03a4706490cab1f8b6740585c/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M14.02 · D01 | [Займы по шагам](Owner-checks.md#сверка-остатка-займа-по-шагам). Проверены сортировка при равном времени, входящий и выданный заём, пропуск связи, сохранение независимого дохода и отказ от проводок с неопределённым направлением | Сверка суммы на дату среза остаётся за владельцем |
| M15.03 · A02 | [Возврат из системного окна](Owner-checks.md#возврат-из-системного-выбора-файла). Проверены недоступные узлы, неполные данные окна, посторонние пакеты и сообщение об остановке без имени файла. Две дополнительные проверки на Python не включены в число тестов приложения | Проверка на реальном телефоне и суточный сеанс остаются открытыми |

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/82f931cf6cba8e4ceaad8dae1f591d8ecc193358/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/794063815be40ec03a4706490cab1f8b6740585c/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и двух строках требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 444 теста, добавлено ещё четыре.

- [MigrationDbTest.borrowedMoneyAndMissingReferenceKeepOnlyKnownSteps](https://github.com/Murfag/finstock-android/blob/3b53ecf8092b6ef7f7417215533d80716dbed6f1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L55)
- [MigrationDbTest.loanStepsReproduceCashAndDebtWithoutPostingPreview](https://github.com/Murfag/finstock-android/blob/3b53ecf8092b6ef7f7417215533d80716dbed6f1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L31)
- [MigrationDbTest.unknownUnlinkedDirectionIsArchivedWithoutGroupingAsIncome](https://github.com/Murfag/finstock-android/blob/3b53ecf8092b6ef7f7417215533d80716dbed6f1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L95)
- [MigrationDbTest.unsupportedLoanDirectionDoesNotInventAmountsOrLoseValidReceipts](https://github.com/Murfag/finstock-android/blob/3b53ecf8092b6ef7f7417215533d80716dbed6f1/app/src/uiProbe/java/io/finstock/pilot/MigrationDbTest.kt#L76)
