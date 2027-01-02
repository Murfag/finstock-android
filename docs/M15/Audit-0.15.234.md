# FinStock 0.15.234 · сверка с 0.15.233

[Предыдущая сверка](Audit-0.15.233.md) · [Исходная ревизия](https://github.com/Murfag/finstock-android/commit/949ecc7803bc2dc40a63138769973590fdcd9cb1) · [Автоматические тесты](Verification-0.15.234.md) · [Запуск](https://github.com/Murfag/finstock-android/actions/runs/53228386714) · [Реестр задач](https://github.com/Murfag/finstock-android/blob/fd9d0a014a977266641bd540005d19ced724b89c/docs/M15/TaskChecks.tsv)

## Сценарии

| Задачи и требования | Проверка | Ограничение |
|---|---|---|
| M13.04 · D04 | [Сверка исходного вложения](../M13/README.md#история-недельных-копий) по контрольной сумме недели даже при отсутствии локального файла. | Нужен исходный ключ. Без записей старого устройства можно сверить сумму, сохранённую отдельно. |
| M13.05 · D04 | [Состояние файлов](Owner-checks.md#поиск-недельной-копии) и приём письма сервером отображаются независимо. | Реальное получение вложения и отзыв разрешения Gmail проверяются владельцем. |

## Проверка на учебных данных

Испытания охватывают пропавшие недели, прежние копии без контрольных сумм, некорректные имена, пустой файл, повреждённую отметку в настройках и замену последнего байта в файле длиной 33 001 байт. Исходная сумма сохраняется при подмене. Проверка не переписывает файлы.

На Android 14 завершены К01–К08 с сохранением полной копии и Excel без сети. На Android 16 выполнены восстановление, сверка таблиц и повторное чтение с диска. В [проверке очереди](https://github.com/Murfag/finstock-android/blob/949ecc7803bc2dc40a63138769973590fdcd9cb1/app/src/androidTest/java/io/finstock/pilot/TransferInstrumentation.kt#L598) после удаления принятого файла сохранились номер недели, исходная сумма и результат приёма. Вложение открыто во временной базе без повторного создания файла, отправки или изменения журнала и очереди. После подмены первого байта проверка выявила изменение. После возврата исходного файла сумма совпала. Вместо обращения к Gmail использовался тестовый ответ.

## Повтор первого запуска

В [первой попытке](https://github.com/Murfag/finstock-android/actions/runs/53228386714/job/164835357606) интерфейс учебной версии 0.13.1 с базой Room 12 не сообщил о готовности кнопки сохранения PIN в течение 70 секунд. Нажатия не было. На этом шаге текущая версия ещё не установлена. Точная причина тайм-аута не установлена. Повтор задания использует чистый эмулятор и тот же коммит. Отдельное [обновление релизной сборки](https://github.com/Murfag/finstock-android/actions/runs/53228386714/job/164835357986) с временной подписью прошло с первой попытки.

[Повторная проверка](https://github.com/Murfag/finstock-android/actions/runs/53228386714/job/164841620582) прошла. Для проверки используйте [архив APK именно из этого задания](https://github.com/Murfag/finstock-android/actions/runs/53228386714/artifacts/18438051911). Первая попытка тоже создала архив с таким же именем и другой временной подписью. SHA-256 проверенного APK — `96e1716a5c1dab0f2498842a02ccad1e6f6362fe53e65c5a15ef68506ea4871c`.

## Контрольная книга и тесты

Сравнение [исходной книги](https://github.com/Murfag/finstock-android/blob/8d8c2604a73c54bd35961de66d77b5d147bfe562/docs/M00/FinStock-M00-progress.xlsx) с [текущей](https://github.com/Murfag/finstock-android/blob/fd9d0a014a977266641bd540005d19ced724b89c/docs/M00/FinStock-M00-progress.xlsx) показало изменения в двух строках задач и одной строке требований в столбцах F и G. Остальные 27 файлов внутри книги совпали полностью. Обновлены те же две задачи в реестре проверок, перечень 58 контрольных примеров сохранён.

Технически готовы **79 из 98 задач**. Среди [19 открытых](Readiness.md) у девяти готов код, шесть проверяются на месте, четыре требуют доработки после сверки банковских условий и налоговых правил.

Сопоставлены пары «класс и метод» из двух успешных протоколов. Сохранены все проверки предыдущей версии. Было 505 тестов, добавлено ещё четыре.

- [MailTest.acceptedWeekSurvivesFileLossWithoutExposingMailMetadata](https://github.com/Murfag/finstock-android/blob/949ecc7803bc2dc40a63138769973590fdcd9cb1/app/src/test/java/io/finstock/pilot/MailTest.kt#L74)
- [MailTest.damagedReferencesCannotBecomeVerifiedOrLeakSettings](https://github.com/Murfag/finstock-android/blob/949ecc7803bc2dc40a63138769973590fdcd9cb1/app/src/test/java/io/finstock/pilot/MailTest.kt#L119)
- [MailTest.historyUsesOnlyScheduledWeeksAndPreservesLegacyCopies](https://github.com/Murfag/finstock-android/blob/949ecc7803bc2dc40a63138769973590fdcd9cb1/app/src/test/java/io/finstock/pilot/MailTest.kt#L87)
- [MailTest.weeklyAuditSpotsSameSizeReplacementAndNeverRewritesFiles](https://github.com/Murfag/finstock-android/blob/949ecc7803bc2dc40a63138769973590fdcd9cb1/app/src/test/java/io/finstock/pilot/MailTest.kt#L101)
