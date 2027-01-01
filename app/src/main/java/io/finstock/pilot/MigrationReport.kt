package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

// A point-in-time report. Never export the raw source or the restorable sheets.
internal fun MigrationForm.trialReport():Snapshot {
    val stage=result
    if(stage==null || stage.trial.same || retry || pendingRub || stage.cutoff.isBlank())
        throw ImportIssue("Завершите пробу и повторите выгрузку")
    if(changedPlacements.isNotEmpty()) throw ImportIssue("Подтвердите склады изменённых позиций перед выгрузкой.")
    val split=stage.totals.indexOf("После переноса")
    require(split>=1 && stage.totals.first()=="До переноса")
    val checks=coverage()
    val lengths=lengthCoverage()
    val mixed=stage.counts.values.any {it.rollWarehouses.isNotEmpty()}
    val locations=stage.counts.values.flatMap {it.rollWarehouses.ifEmpty {listOf(it.warehouse)}}.filter {it.isNotBlank()}.distinct()
    val location=when(locations.size) {
        0 -> place.trim()
        1 -> locations.single()
        else -> "Складов · "+locations.size+if(mixed) ". См. листы «Наличие» и «Рулоны»" else ". См. позиции на листе «Наличие»"
    }
    val summary=listOf(
        listOf("Назначение","Проба без записи в профиль. Не подходит для восстановления."),
        listOf("Источник",if(pm) "FinancePM" else "Блокнот"),
        listOf("Дата среза",stage.cutoff),
        if(pm) listOf("Часовой пояс",zone.trim()) else listOf("Склад",location),
        listOf("Строк в архиве пробы",stage.archive.size.toString()),
        listOf("Позиций для контроля",checks.total.toString()),
        listOf("Совпало",checks.matched.toString()),
        listOf("Без сверки",checks.missing.toString()),
        listOf("Расхождения и устаревшие значения",checks.errors.toString()),
        listOf("Обязательный ввод",if(strict) "Да" else "Нет")
    ) + if(lengths.total==0) emptyList() else listOf(
        listOf("Рулонов с известным метражом",lengths.total.toString()),
        listOf("Сверено по метражу",lengths.verified.toString()),
        listOf("Обязательная сверка метража",if(requireMetres) "Да" else "Нет")
    )
    val tables=mutableListOf(TableData("Итоги",listOf("Показатель","Значение"),summary))
    fun lines(name:String,items:List<String>) {
        tables+=TableData(name,listOf("Запись"),items.map {listOf(it)})
    }
    // A fresh sandbox allocates fresh item IDs. Only in the portable report,
    // address proposed items by source line and ordinal. Never mask existing
    // inventory IDs or alter the exact snapshot used by the restore check.
    val proposedIds=buildMap {
        for((line,count) in stage.counts) count.receiptIds.forEachIndexed {index,id->
            put(id,"строка № $line · экземпляр "+(index+1))
        }
    }
    fun portable(text:String):String {
        if(proposedIds.isEmpty() || !(text.startsWith("Экземпляр · ") || text.startsWith("Стало · Экземпляр · "))) return text
        val id=text.substringAfterLast(" · ")
        val label=proposedIds[id] ?: return text
        return text.dropLast(id.length)+label
    }
    lines("До переноса",stage.totals.subList(1,split))
    lines("После переноса",stage.totals.drop(split+1).map(::portable))
    lines("Изменения",stage.changes.map(::portable))
    fun status(value:String?,old:Boolean,ok:Boolean)=when {
        value==null->"Без сверки"
        old->"Проверить заново"
        ok->"Совпало"
        else->"Расхождение"
    }
    if(pm) {
        val old=staleAccounts()
        tables+=TableData("Счета",listOf("ID","Счёт","Валюта","Остаток в пробе","Введено","Отклонение","Проверка"),
            stage.statements.map {row->
                val value=balances[row.id]
                val difference=if(row.id in old) null else value?.let(row::difference)
                listOf(row.id,row.name,row.currency,row.closing.toBigInteger().pmMoney(),value ?: "—",
                    difference?.pmMoney() ?: "—",
                    status(value,row.id in old,value?.let(row::matches)==true))
            })
        val prior=staleLoans()
        tables+=TableData("Займы",listOf("ID","Направление","Остаток в пробе, ₽","Введено, ₽","Проверка"),
            stage.loans.map {loan->
                val value=loanAmounts[loan.id]
                val direction=when {
                    loan.signed>0->"Вам должны"
                    loan.signed<0->"Вы должны"
                    else->"Закрыт"
                }
                listOf(loan.id,direction,loan.signed.toBigInteger().abs().pmMoney(),value ?: "—",
                    status(value,loan.id in prior,value?.let(loan::matches)==true))
            })
        val removed=(old-stage.statements.map {it.id}).map {"Счёт · "+it}+
            (prior-stage.loans.map {it.id}).map {"Заём · "+it}
        if(removed.isNotEmpty()) lines("Вне текущей пробы",removed)
    } else {
        val issues=countProblems()
        tables+=TableData("Наличие",listOf("Строка","Позиция","В пробе","Введено","Цена продажи, ₽","Единица цены","Проверка"),
            stage.counts.toSortedMap().map {(line,item)->
                val entry=counts[line]
                val detail=issues[line]?.difference(item,stage.cutoff)
                val state=when {
                    entry==null->"Без сверки"
                    line in issues->detail ?: "Проверить заново"
                    item.hasLengths && '(' !in entry.value->"Совпало только по весу"
                    else->"Совпало"
                }
                listOf(line.toString(),item.title,item.summary(),entry?.value ?: "—",item.salePrice,item.priceUnit,state)
            })
        if(stage.matchingLines.isNotEmpty()) {
            val matches=stage.matchingLines.toSortedMap().map {(line,group)->
                val item=stage.counts.getValue(line)
                listOf(group.first().toString(),line.toString(),item.title,item.summary(),item.salePrice,item.priceUnit)
            }
            tables+=TableData("Совпадения в блокноте",listOf("Первая строка группы","Строка",
                "Позиция","Добавится по строке","Цена продажи, ₽","Единица цены"),matches)
        }
        val overlaps=stage.counts.toSortedMap().mapNotNull {(line,item)->
            if(item.priorStock.isBlank()) null else listOf(line.toString(),item.title,item.priorStock,item.summary())
        }
        if(overlaps.isNotEmpty()) tables+=TableData("На складе до пробы",
            listOf("Строка","Позиция в блокноте","Тот же материал и размер до переноса (не суммировать)","Добавится"),overlaps)
        val removed=(issues.keys-stage.counts.keys).sorted().map {"Строка · "+it}
        if(removed.isNotEmpty()) lines("Вне текущей пробы",removed)
        val rolls=stage.counts.toSortedMap().flatMap {(line,item)->
            if(!item.rolls) emptyList() else item.amounts.mapIndexed {i,kg->
                listOf(line.toString(),(i+1).toString(),kg,item.metres.getOrNull(i).orEmpty().ifBlank {"—"})+
                    if(mixed) listOf(item.site(i)) else emptyList()
            }
        }
        if(rolls.isNotEmpty()) tables+=TableData("Рулоны",listOf("Строка","Экземпляр","Вес, кг","Длина, м")+
            (if(mixed) listOf("Склад") else emptyList()),rolls)
        tables.addAll(notebookOutputSheets(stage.archive))
    }
    return Snapshot(tables)
}

@Composable
internal fun TrialExport(enabled:Boolean,launch:()->Unit) {
    var consent by remember {mutableStateOf(false)}
    ToggleLabel("Ведомость пробы содержит остатки, цены продажи, названия, долги или историю выпуска. Файл будет без пароля",consent) {consent=it}
    OutlinedButton({consent=false;launch()},enabled=enabled && consent) {Text("Ведомость пробы в Excel")}
}

// A report is an observation, never a candidate for db.replace. Only compare
// the visible report values. Neither a raw source nor a backup is required.
internal suspend fun PilotDb.compareTrialReport(form:MigrationForm,selected:MigrationTrial,bytes:ByteArray):String {
    fun validate() {
        if(form.result!==selected || selected.trial.same || form.retry || form.pendingRub)
            throw ImportIssue("Проба изменилась. Пересчитайте ведомость и повторите сверку.")
    }
    validate()
    val expected=form.trialReport()
    Exchange.checkReport(bytes,expected)
    if(exportAll().sheets!=selected.trial.original.sheets)
        throw ImportIssue("Журнал изменился. Повторите пробу перед сверкой файла.")
    validate()
    val checks=form.coverage()
    val lengths=form.lengthCoverage()
    val lengthStatus=if(lengths.total==0) "" else ".\nСверено по метражу · "+lengths.verified+" из "+lengths.total
    return "Ведомость совпадает с пробой на "+dateLabel(selected.cutoff)+" · листов данных "+expected.sheets.size+
        ".\nКонтроль остатков · совпало "+checks.matched+" из "+checks.total+
        " · без ввода "+checks.missing+" · расхождений "+checks.errors+lengthStatus+
        ".\nСравнены только поля ведомости. Сверьте исходные остатки и пропуски отдельно. Журнал не изменён."
}
