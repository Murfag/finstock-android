package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

// An item can need more than one check. Groups are views of the archived
// rows, not extra accounting entries. Keep distinct rows even for equal amounts.
internal enum class PmCheck(val title:String,val help:String) {
    STATUS("Статус не подтверждён","Проверьте активность в FinancePM. Для спорного перевода сверьте сразу обе операции и их связь."),
    CATEGORY("Категория не определена","Сверьте направление и номер категории. Проверьте исходную категорию и её родителя до повторной выгрузки."),
    MONEY("Сумма или точность","Сравните валюту, знак и дробные знаки с исходным файлом. Сумма без точного значения не округляется."),
    LATER("Позже среза","Проверьте дату и часовой пояс. Для другого среза повторите пробу с исходным файлом до подтверждения."),
    LOAN("Займы на сверку","Сопоставьте выдачу, возвраты и остаток. Подтверждайте только полную цепочку. Не записывайте возврат займа как доход."),
    BASIS("Нет оценки в рублях","В пробном переносе укажите подтверждённую стоимость поступления в рублях или оставьте её неизвестной."),
    LABEL("Изменённые названия","Проверьте подписи кошельков и категорий по исходным ID. Пустые, длинные и повторяющиеся названия могли измениться."),
    TEXT("Текст только в архиве","Сравните исходную подпись и описание с карточкой. Полный текст можно найти в исходной строке. Дополните примечание без повторного ввода суммы."),
    EXTRA("Дополнительные поля","Проверьте назначение полей по исходной записи. Если нужны метки или настройки, перенесите их отдельно. Сумму второй раз не вводите."),
    PLAN("Планы без проводки","Сверьте кошелёк, дату, сумму и повтор в FinancePM. Перед ручным вводом проверьте, нет ли уже выполненной операции в журнале."),
    LIMIT("Лимиты и параметры","Сверьте срок, валюту, категорию и сумму каждого лимита. Создайте необходимые лимиты вручную. У одного лимита может быть несколько строк параметров."),
    TEMPLATE("Шаблоны FinancePM","Сверьте вид операции, счёт и категорию. Сохраните нужные настройки отдельно. Создавать реальную операцию при проверке шаблона не нужно."),
    PHOTO("Ссылки на фотографии","Проверьте связь с операцией. Сохраните исходные фотографии отдельно. Наличие записи в архиве не подтверждает, что сам файл фотографии перенесён."),
    ARCHIVE("Прочие строки без проводки","Сверьте исходный раздел и пояснение. Планы и настройки при необходимости создайте вручную. До ввода суммы убедитесь, что соответствующего движения ещё нет."),
    UNKNOWN("Неразобранные записи","Сравните исходный файл и сохранённую копию. Эта строка не проверена.")
}

internal class PmCheckGroup(val check:PmCheck,val items:Map<SourceRow,String>)

private val pmFields=mapOf(
    "accounts" to setOf("id","name","currencyId","balance","active"),
    "categories" to setOf("id","type","parentId","name","available"),
    "currencies" to setOf("id","shortName","point","name"),
    "transactions" to setOf("id","available","source","type","sum","date","categoryId","accountId","name","description"),
    "transfers" to setOf("id","transactionIdFrom","transactionIdTo","available"),
    "arrears" to setOf("id","name","accountId","available"),
    "arrear_transaction_relations" to setOf("id","transactionId","arrearId")
)

// Count source rows, not inferred objects. For example, a budget can have
// multiple limit_parameters and a photo record is not the image itself.
private val archivedSections=mapOf(
    "plan_operations" to PmCheck.PLAN,
    "limits" to PmCheck.LIMIT,
    "limit_parameters" to PmCheck.LIMIT,
    "patterns" to PmCheck.TEMPLATE,
    "transaction_photos" to PmCheck.PHOTO
)

internal fun archivedSettings(rows:List<SourceRow>):Map<PmCheck,Int> =
    rows.asSequence().filter {it.source.startsWith("pm-") && it.type==REVIEW}
        .mapNotNull {archivedSections[it.note.substringBefore(" · ")]}
        .groupingBy {it}.eachCount()

private fun archiveCaption(section:String,fields:JSONObject):String {
    val label=when(section) {
        "plan_operations"->"План"
        "limits"->"Лимит"
        "limit_parameters"->"Параметры лимита"
        "patterns"->"Шаблон"
        "transaction_photos"->"Запись о фотографии"
        else->section
    }
    val id=fields.optString("id").trim().take(64)
    val name=fields.optString("name").trim().take(96)
    return listOfNotNull(label,id.takeIf {it.isNotEmpty()}?.let {"ID "+it},
        name.takeIf {it.isNotEmpty()}).joinToString(" · ")
}

internal fun financeChecks(rows:List<SourceRow>):List<PmCheckGroup> {
    val groups=mutableMapOf<PmCheck,MutableMap<SourceRow,String>>()
    for(r in rows) {
        if(!r.source.startsWith("pm-")) continue
        val section=r.note.substringBefore(" · ")
        val reason=r.note.substringAfter(" · ","").substringBefore(" · ")
        fun flag(check:PmCheck,detail:String) {groups.getOrPut(check) {linkedMapOf()}[r]=detail}
        val fields=runCatching {JSONObject(r.raw)}.getOrNull()
        if(fields==null) {
            flag(PmCheck.UNKNOWN,"Исходную строку не удалось разобрать")
            continue
        }
        when {
            r.type==LOAN_REVIEW -> flag(PmCheck.LOAN,"Проверьте цепочку займа")
            r.type==REVIEW -> {
                val group=archivedSections[section] ?: when {
                    section=="arrears" || section=="arrear_transaction_relations" || reason.startsWith("Долговое движение") -> PmCheck.LOAN
                    reason.startsWith("Не указано состояние") -> PmCheck.STATUS
                    reason=="Не разрешена категория" -> PmCheck.CATEGORY
                    reason=="Сумма или точность" -> PmCheck.MONEY
                    reason=="Позже даты среза" -> PmCheck.LATER
                    else -> PmCheck.ARCHIVE
                }
                flag(group,if(section in archivedSections) archiveCaption(section,fields) else section+" · "+reason)
            }
        }
        if(r.note.endsWith(" · Рублёвая стоимость неизвестна") ||
            r.note.contains(" · Рублёвая стоимость неизвестна · Длинный текст"))
            flag(PmCheck.BASIS,"Рублёвая стоимость неизвестна")
        val name=fields.optString("name")
        if(section=="accounts" || section=="categories") {
            val caption=r.note.substringAfter(" · ","")
            val actual=if(section=="accounts") caption.substringBeforeLast(" · начальный остаток ") else caption
            if(name.trim()!=actual) flag(PmCheck.LABEL,"В карточке · "+actual)
            if(section=="accounts" && fields.optString("active") !in listOf("0","1"))
                flag(PmCheck.STATUS,"Статус кошелька требует сверки")
        }
        if(section=="transactions" && r.type in listOf("Операция","Перевод",LOAN_IMPORTED)) {
            val description=fields.optString("description")
            val text=when {
                r.type=="Перевод" && fields.optString("type")=="1" && (name.isNotBlank() || description.isNotBlank()) ->
                    "Подпись зачисления хранится отдельно от карточки перевода"
                r.type==LOAN_IMPORTED && listOf(name,description).filter {it.isNotBlank()}.joinToString(" · ").length>256 ->
                    "Сокращено примечание по займу"
                name.length>256 || description.length>256 -> "В карточке текст сокращён"
                else -> ""
            }
            if(text.isNotEmpty()) flag(PmCheck.TEXT,text)
        }
        val known=pmFields[section] ?: continue
        val extra=fields.keys().asSequence().filter {it !in known && fields.optString(it).isNotBlank()}.sorted().toList()
        if(extra.isNotEmpty()) flag(PmCheck.EXTRA,"Поля исходной записи · "+extra.joinToString(", "))
    }
    return PmCheck.values().mapNotNull {kind->groups[kind]?.let {PmCheckGroup(kind,it)}}
}

@Composable
internal fun FinanceChecks(rows:List<SourceRow>,selected:PmCheckGroup?,choose:(PmCheckGroup?)->Unit) {
    var open by remember(rows) {mutableStateOf(false)}
    val pending=remember(rows) {archivedSettings(rows)}
    if(pending.isNotEmpty()) {
        Text("Только в архиве FinancePM · строк "+pending.values.sum(),style=MaterialTheme.typography.titleMedium)
        Text(pending.entries.joinToString(" · ") {it.key.title+" "+it.value})
        Text("Эти записи сохранены как исходные строки. Активные настройки и денежные операции по ним не создаются.")
        if(PmCheck.PHOTO in pending) Text("Сохраните оригиналы фотографий отдельно.")
    }
    OutlinedButton({
        if(open) choose(null)
        open=!open
    }) {Text(if(open) "Свернуть проверку полей" else "Что проверить после переноса")}
    if(!open) return
    val result by rememberLoad<List<PmCheckGroup>>(rows) {
        withContext(Dispatchers.Default) {financeChecks(rows)}
    }
    val groups=result
    when {
        groups==null -> LinearProgressIndicator()
        groups.isEmpty() -> Text("По проверенным полям замечаний нет. Сверьте исходные остатки отдельно.")
        else -> {
            Text("Одна строка может входить в несколько групп. Выберите группу для просмотра исходных записей ниже.")
            for(group in groups) TextButton({choose(group)}) {
                Text(group.check.title+" · "+group.items.size)
            }
            if(selected!=null) {
                Text(selected.check.help)
                TextButton({choose(null)}) {Text("Снять отбор по замечанию")}
            }
        }
    }
}
