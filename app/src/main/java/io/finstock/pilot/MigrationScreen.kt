package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.selection.SelectionContainer

class MigrationForm {
    var day by mutableStateOf(todayLabel())
    var year by mutableStateOf("")
    var zone by mutableStateOf("Europe/Moscow")
    var place by mutableStateOf("Склад")
    internal var linePlaces by mutableStateOf(emptyMap<Int,String>())
        private set
    internal var rollPlaces by mutableStateOf(emptyMap<Int,RollPlacement>())
        private set
    private var placedProducts by mutableStateOf(emptyMap<Int,PlacementProduct>())
    internal var changedPlacements by mutableStateOf(emptyMap<Int,PlacementProduct>())
        private set

    private fun rememberPlace(line:Int,item:NotebookCount) {
        placedProducts=if(line in linePlaces || line in rollPlaces)
            placedProducts+(line to item.placementProduct()) else placedProducts-line
        changedPlacements=changedPlacements-line
    }

    internal fun keepPlacement(seen:MigrationTrial,line:Int) {
        check(!pm && !retry && result===seen && !seen.trial.same && line in changedPlacements)
        val item=seen.counts.getValue(line)
        check(line in linePlaces || line in rollPlaces)
        check(rollPlaces[line]?.let {it.sequence==item.sequence()}!=false)
        // The preview already shows these exact warehouses. A new physical
        // count, if required, is independent from this placement decision.
        rememberPlace(line,item)
        approved=false
    }

    internal fun resetPlacement(line:Int) {
        check(!pm && (line in linePlaces || line in rollPlaces))
        rollPlaces=rollPlaces-line
        linePlaces=linePlaces-line
        placedProducts=placedProducts-line
        changedPlacements=changedPlacements-line
        beginTrial()
    }

    internal fun setRollPlace(line:Int,index:Int,value:String?) {
        val stage=requireNotNull(result)
        val item=stage.counts.getValue(line)
        check(line !in changedPlacements)
        check(!pm && !stage.trial.same && item.rolls && item.amounts.size>1 && index in item.amounts.indices)
        val title=value?.trim()
        require(title==null || title.isNotEmpty() && title.none {it=='\n' || it=='\r'})
        val sites=rollPlaces[line]?.sites.orEmpty()
        val updated=if(title==null) sites-index else sites+(index to title)
        rollPlaces=if(updated.isEmpty()) rollPlaces-line else rollPlaces+(line to RollPlacement(item.sequence(),updated))
        rememberPlace(line,item)
        beginTrial()
    }
    internal fun setLinePlace(line:Int,value:String?) {
        val stage=requireNotNull(result)
        check(!pm && !stage.trial.same && line in stage.counts && line !in changedPlacements)
        val title=value?.trim()
        require(title==null || (title.isNotEmpty() && title.none {it=='\n' || it=='\r'}))
        rollPlaces=rollPlaces-line
        linePlaces=if(title==null) linePlaces-line else linePlaces+(line to title)
        rememberPlace(line,stage.counts.getValue(line))
        beginTrial()
    }
    var codes by mutableStateOf("")
    var raw by mutableStateOf("")
    var pm by mutableStateOf(false)
    private var preview by mutableStateOf<MigrationTrial?>(null)
    var result:MigrationTrial?
        get()=preview
        set(value) {
            approved=false
            if(value!=null) linePlaces=linePlaces.filterKeys {it in value.counts}
            if(value!=null) rollPlaces=rollPlaces.filterKeys {it in value.counts}
            if(value!=null) {
                placedProducts=placedProducts.filterKeys {it in linePlaces || it in rollPlaces}
                changedPlacements=placedProducts.filter { (line,product)->
                    line in changedPlacements || value.counts.getValue(line).placementProduct()!=product
                }
                val invalid=confirmedMass.filter { (line,check)->value.massReadings[line]!=check }
                // Never revive a discarded approval if a later edit changes
                // the heading back to the old values.
                staleMass=if(value.trial.same || pm) emptyMap() else staleMass+invalid
                confirmedMass=if(value.trial.same || pm) emptyMap() else confirmedMass-invalid.keys
            }
            preview=value
        }
    var archive by mutableStateOf(emptyList<SourceRow>())
    var edits by mutableStateOf(emptyMap<Int,String>())
    var ignored by mutableStateOf(emptySet<Int>())
    var loans by mutableStateOf(emptySet<Int>())
    var confirmedGaps by mutableStateOf(emptyMap<Int,PmGapCheck>())
        private set
    fun confirmGap(check:PmGapCheck,amount:String,omit:Boolean) {
        require(omit && check.matches(amount))
        require(result?.reconciliation?.any {it.check==check && !it.included}==true)
        approved=false
        confirmedGaps=confirmedGaps+(check.debt to check)
    }
    fun clearGap(line:Int) {
        approved=false
        confirmedGaps=confirmedGaps-line
    }
    var loanAmounts by mutableStateOf(emptyMap<String,String>())
        private set
    private var checkedLoans by mutableStateOf(emptyMap<String,Pair<String,LoanControl>>())
    internal fun staleLoans():Set<String> {
        val current=result?.loans.orEmpty().associateBy {it.id}
        return loanAmounts.keys.filterTo(mutableSetOf()) {id->
            val row=current[id] ?: return@filterTo true
            checkedLoans[id]!=(result?.cutoff.orEmpty() to row)
        }
    }
    fun checkLoan(id:String,value:String) {
        val row=result?.loans?.find {it.id==id}
        checkedLoans=if(value.isBlank() || row==null) checkedLoans-id
            else checkedLoans+(id to (result?.cutoff.orEmpty() to row))
        loanAmounts=if(value.isBlank()) loanAmounts-id else loanAmounts+(id to value)
        approved=false
    }
    internal var confirmedMass by mutableStateOf(emptyMap<Int,MassReading>())
        private set
    internal var staleMass by mutableStateOf(emptyMap<Int,MassReading>())
        private set
    internal fun clearMass(line:Int) {
        approved=false
        confirmedMass=confirmedMass-line
        staleMass=staleMass-line
    }
    internal fun confirmMass(seen:MigrationTrial,line:Int) {
        check(!pm && !retry && seen===result && !seen.trial.same)
        val reading=seen.massReadings.getValue(line)
        require(line !in ignored)
        approved=false
        staleMass=staleMass-line
        confirmedMass=confirmedMass+(line to reading)
        beginTrial()
    }
    var editingOptions by mutableStateOf(false)
        private set
    internal fun assignArchiveYear(group:NotebookDates,chosen:Int) {
        val current=requireNotNull(result)
        check(!pm && !retry && !current.trial.same && current.cutoff==parseDate(day))
        val key="note-"+digestSource(raw.removePrefix("\uFEFF").replace("\r\n","\n").trimEnd())
        check(current.archive.all {it.source==key})
        check(group in notebookDates(current.archive,edits,ignored))
        val changes=group.corrected(chosen,current.cutoff)
        beginTrial()
        edits=edits+changes
        // The next trial compares the effective date for each confirmed row.
    }
    fun beginTrial() {
        editingOptions=false
        retry=true
        approved=false
    }
    fun reopenOptions() {
        check(result!=null && raw.isNotEmpty())
        clearControls()
        result=null
        retry=true
        editingOptions=true
    }
    var retry by mutableStateOf(false)
    var approved by mutableStateOf(false)
    var balances by mutableStateOf(emptyMap<String,String>())
        private set
    private var accounts by mutableStateOf(emptyMap<String,Triple<String,String,String>>())
    private fun PmStatement.identity()=Triple(original,currency,result?.cutoff.orEmpty())
    internal fun staleAccounts(statements:List<PmStatement> = result?.statements.orEmpty()):Set<String> {
        val rows=statements.associateBy {it.id}
        return balances.keys.filterTo(mutableSetOf()) {id->
            rows[id]==null || accounts[id]!=rows[id]?.identity()
        }
    }
    fun compareBalance(id:String,value:String,row:PmStatement?=result?.statements?.find {it.id==id}) {
        require(row==null || row.id==id)
        accounts=if(value.isBlank() || row==null) accounts-id else accounts+(id to row.identity())
        balances=if(value.isBlank()) balances-id else balances+(id to value)
        approved=false
    }
    internal var counts by mutableStateOf(emptyMap<Int,PhysicalCount>())
        private set
    internal fun countLine(line:Int,proposed:NotebookCount,text:String) {
        if(text.isBlank()) clearCount(line) else {
            counts=counts+(line to PhysicalCount(proposed.title,proposed.rolls,text,result?.cutoff.orEmpty(),proposed.rollWarehouses))
            approved=false
        }
    }
    internal fun clearCount(line:Int) {
        counts=counts-line
        approved=false
    }
    internal fun countProblems()=counts.filter {(line,value)->value.difference(result?.counts?.get(line),result?.cutoff.orEmpty())!=null}
    var requireMetres by mutableStateOf(false)
        private set
    fun requireLengths(value:Boolean) {
        requireMetres=value
        approved=false
    }
    internal data class LengthCoverage(val total:Int,val verified:Int,val outstanding:Set<Int>)
    internal fun lengthCoverage():LengthCoverage {
        val stage=result ?: return LengthCoverage(0,0,emptySet())
        val pending=linkedSetOf<Int>()
        var total=0
        var verified=0
        for((line,item) in stage.counts) {
            val known=item.metres.count {it.isNotBlank()}
            if(known==0) continue
            total+=known
            val entry=counts[line]
            // Only credit complete lines. A matching weight alone says nothing
            // about the length, especially for several rolls of the same weight.
            if(entry==null || '(' !in entry.value || entry.difference(item,stage.cutoff)!=null)
                pending+=line
            else verified+=known
        }
        return LengthCoverage(total,verified,pending)
    }
    var strict by mutableStateOf(false)
        private set
    fun requireAll(value:Boolean) {
        strict=value
        approved=false
    }
    internal data class Coverage(val total:Int,val matched:Int,val missing:Int,val errors:Int)
    internal fun coverage():Coverage {
        val rows=result?.statements.orEmpty()
        val debts=result?.loans.orEmpty()
        val stock=result?.counts.orEmpty()
        val stale=staleAccounts()
        val oldLoans=staleLoans()
        val total=rows.size+debts.size+stock.size
        val missing=rows.count {it.id !in balances}+debts.count {it.id !in loanAmounts}+
            stock.keys.count {it !in counts}
        val matched=rows.count {it.id !in stale && balances[it.id]?.let(it::matches)==true}+
            debts.count {it.id !in oldLoans && loanAmounts[it.id]?.let(it::matches)==true}+counts.size-countProblems().size
        return Coverage(total,matched,missing,balances.size+loanAmounts.size+counts.size-matched)
    }
    fun hasDifferences()=coverage().errors>0
    fun canApprove()=changedPlacements.isEmpty() && staleMass.isEmpty() && result?.trial?.same==false && !retry && !pendingRub &&
        coverage().let {it.errors==0 && (!strict || it.missing==0)} &&
        (!requireMetres || lengthCoverage().outstanding.isEmpty())
    fun readyToApply()=approved && canApprove()
    var manual by mutableStateOf(emptyMap<Int,String>())
        private set
    var pendingRub by mutableStateOf(false)
    fun updateRub(line:Int,text:String) {
        manual=if(text.isBlank()) manual-line else manual+(line to text)
        pendingRub=true
        approved=false
    }
    fun rublesByLine():Map<Int,Long> = manual.mapValues { (line,value)->
        importValue(value) ?: throw ImportIssue("Проверьте сумму в рублях · строка "+line)
    }
    private fun clearControls() {
        accounts=emptyMap()
        checkedLoans=emptyMap()
        loanAmounts=emptyMap()
        counts=emptyMap()
        manual=emptyMap();balances=emptyMap();pendingRub=false
        loans=emptySet();confirmedGaps=emptyMap();approved=false
    }
    fun reset() {
        clearControls()
        strict=false
        requireMetres=false
        retry=false
        editingOptions=false
        linePlaces=emptyMap()
        rollPlaces=emptyMap()
        placedProducts=emptyMap()
        changedPlacements=emptyMap()
        confirmedMass=emptyMap()
        staleMass=emptyMap()
        raw="";result=null;edits=emptyMap();ignored=emptySet();archive=emptyList()
    }
    fun options():Cutover {
        val entries=(if(pm) codes else "").split(",").filterNot {it.isBlank()}.map {
            val parts=it.split("=")
            if(parts.size!=2 || parts.any {it.isBlank()}) throw ImportIssue("Для каждой валюты укажите ID и код, например 10=RUB")
            parts.first().trim() to parts.last().trim()
        }
        val map=entries.toMap()
        if(map.size!=entries.size) throw ImportIssue("ID валюты повторяется. Оставьте один код на ID")
        val archiveYear=if(pm || year.isBlank()) null else {
            year.trim().toIntOrNull()?.takeIf {it in 1900..2200}
                ?: throw ImportIssue("Проверьте год записей. Укажите четыре цифры или оставьте поле пустым.")
        }
        return Cutover(parseDate(day),archiveYear,place,zone.trim(),map,ignored,edits,loans,rublesByLine(),confirmedMass,confirmedGaps,
            if(pm) emptyMap() else linePlaces,if(pm) emptyMap() else rollPlaces,if(pm) emptyMap() else placedProducts)
    }
}
@Composable
internal fun ReopenMigrationOptions(form:MigrationForm,onReopen:()->Unit) {
    var asking by remember(form.result) {mutableStateOf(false)}
    if(!asking) {
        OutlinedButton({asking=true}) {Text("Изменить параметры пробы")}
        return
    }
    Text(if(form.pm)
        "Файл останется открытым. Проверьте заново остатки, выбор займов и введённые вручную суммы в рублях. Эти значения будут сброшены."
    else
        "Файл, правки и исключения сохранятся. При изменении даты, размера или весов расход нужно подтвердить заново. Наличие тоже потребуется сверить.")
    Text("Рабочий журнал не изменится.")
    TextButton({asking=false}) {Text("Оставить ведомость")}
    Button({asking=false;form.reopenOptions();onReopen()}) {Text("Сбросить сверку и изменить параметры")}
}

@Composable
fun ImportOptions(form:MigrationForm,choose:(Boolean)->Unit,archive:()->Unit) {
    Text("Перенос истории",style=MaterialTheme.typography.titleLarge)
    Text("Сначала FinancePM в пустой профиль. Затем блокнот. При переносе сверьте каждый счёт и остатки до подтверждения.")
    Field(form.day,"Дата среза ДД.ММ.ГГГГ") {form.day=it}
    Field(form.zone,"Часовой пояс FinancePM") {form.zone=it}
    Field(form.codes,"Коды валют по ID, например 10=RUB,20=USD") {form.codes=it}
    Text("Выберите экспорт .data за нужную дату. XLS нужен для сравнения. В той же папке может лежать файл без расширения и без счетов.")
    OutlinedButton({choose(true)}) {Text("Проверить financePM.data")}
    Field(form.year,"Год записей без года, если известен") {form.year=it}
    Field(form.place,"Склад начальных остатков") {form.place=it}
    Text("Для отдельной строки склад можно изменить после пробного чтения.")
    OutlinedButton({choose(false)}) {Text("Проверить блокнот TXT (UTF-8)")}
    OutlinedButton(archive) {Text("Архив и спорные строки")}
}
internal fun SourceRow.archiveSection()=if(type==GUIDE && note.substringBefore(" · ")==SHOP_SETTINGS) SHOP_SETTINGS else type

internal fun filterSources(rows:List<SourceRow>,section:String,query:String):List<SourceRow> {
    val term=query.trim()
    return rows.filter {
        (section=="Все" || it.archiveSection()==section) &&
            (term.isEmpty() || it.raw.contains(term,true) || it.note.contains(term,true) || it.day.contains(term))
    }
}

@Composable
fun ReviewSources(form:MigrationForm,recheck:()->Unit,close:()->Unit,db:PilotDb?=null) {
    val migration=form.result
    val rows=migration?.archive ?: form.archive
    val groups=remember(rows) {rows.groupingBy {it.archiveSection()}.eachCount()}
    var filter by remember(rows) {mutableStateOf(if(LOAN_REVIEW in groups) LOAN_REVIEW else if(REVIEW in groups) REVIEW else "Все")}
    var page by remember(rows) {mutableIntStateOf(0)}
    var query by remember(rows) {mutableStateOf("")}
    var fieldCheck by remember(rows) {mutableStateOf<PmCheckGroup?>(null)}
    val inputFocus=LocalFocusManager.current
    val hasFinance=remember(rows) {rows.any {it.source.startsWith("pm-")}}
    val filtered=remember(rows,filter,query,fieldCheck) {
        val source=fieldCheck?.items?.keys?.toList() ?: rows
        filterSources(source,filter,query)
    }
    val summaries=remember(rows) {historyTotals(rows)}
    val partial=remember(rows) {archivedMassTotals(rows)}
    var showSummary by remember(rows) {mutableStateOf(false)}
    val edit=migration!=null && !form.pm && !migration.trial.same
    Text("Контрольная ведомость",style=MaterialTheme.typography.titleLarge)
    if(migration!=null) {
        Text("Полная книга записана в памяти и прочитана без расхождений · "+migration.workbookBytes+" байт")
        Text("Ячеек данных · "+migration.cells+" из "+MAX_CELLS+" · доступно "+(MAX_CELLS-migration.cells))
        if(migration.cells>=MAX_CELLS*9/10)
            Text("Для новых операций осталось мало места в книге. Перед переносом сохраните исходные файлы.",color=MaterialTheme.colorScheme.error)
        if(migration.trial.same) {
            Text("Сверено с исходным файлом · "+migration.archive.size+" строк архива")
            Text("Повтор не изменил журнал. Исправления, исключения и последующие операции сохранены.")
        }
        if(migration.cutoff.isNotEmpty()) Text("Дата среза · "+dateLabel(migration.cutoff))
        if(edit && !form.retry) NotebookYearReview(form,migration,recheck)
        for(id in form.staleAccounts()) {
            Text("Счёт, валюта или дата изменились. Проверьте остаток заново.",color=MaterialTheme.colorScheme.error)
            TextButton({form.compareBalance(id,"")}) {Text("Убрать прежнюю сверку счёта "+id)}
        }
        if(migration.statements.isNotEmpty()) WalletCheck(form,migration.statements)
        val oldLoans=form.staleLoans().intersect(migration.loans.map {it.id}.toSet())
        if(oldLoans.isNotEmpty()) {
            Text("Изменились дата среза или данные займов. Прежние суммы не засчитаны. Уберите их и проверьте остатки заново.",color=MaterialTheme.colorScheme.error)
            TextButton({oldLoans.forEach {form.checkLoan(it,"")}}) {Text("Убрать прежние сверки займов · "+oldLoans.size)}
        } else if(migration.loans.isNotEmpty() || form.loanAmounts.isNotEmpty()) LoanChecks(form,migration.loans)
        val split=migration.totals.indexOf("После переноса")
        var mode by remember(migration) {mutableStateOf("Изменения")}
        Choice("Сравнение",mode,listOf("Изменения","До переноса","После переноса"),{it}) {mode=it}
        val lines=remember(migration,mode) {
            when(mode) {
                "До переноса" -> migration.totals.subList(1,split)
                "После переноса" -> migration.totals.drop(split+1)
                else -> migration.changes
            }
        }
        key(mode) { ControlLines(lines) }
    }
    Text(groups.entries.joinToString(" · ") {it.key+" "+it.value})
    if(form.pm && migration!=null && migration.reconciliation.isNotEmpty())
        PmReconciliationPanel(form,migration,recheck) {group->
            inputFocus.clearFocus()
            val lines=group.lines.toSet()+group.missing+group.problems.keys+listOfNotNull(group.debt)
            fieldCheck=PmCheckGroup(PmCheck.RECONCILE,rows.filter {it.line in lines}
                .associateWith {group.problems[it.line] ?: group.title})
            filter="Все"
            query=""
            page=0
        }
    if(hasFinance) FinanceChecks(rows,fieldCheck) {issue->
        inputFocus.clearFocus()
        fieldCheck=issue
        filter="Все"
        query=""
        page=0
    }
    if(migration!=null && !migration.trial.same) {
        Text("Строки на сверку останутся в архиве. Их суммы и количества не включены в остатки.")
        if(migration.valuations.isNotEmpty()) ReviewCurrencies(form,migration.valuations,recheck)
        if(edit && (migration.counts.isNotEmpty() || form.counts.isNotEmpty())) {
            val repeated=migration.matchingLines
            if(repeated.isNotEmpty()) {
                Text("Одинаковый состав в блокноте · строк "+repeated.size,style=MaterialTheme.typography.titleMedium)
                Text("Совпадают позиция, количества и указанный метраж. Все поступления сохранятся. Если строку скопировали случайно, исключите её и пересчитайте пробу.")
                Text("Строки № "+repeated.keys.sorted().take(10).joinToString(", ")+if(repeated.size>10) "…" else "")
            }
            val overlaps=remember(migration) {migration.counts.filterValues {it.priorStock.isNotEmpty()}.keys.sorted()}
            if(overlaps.isNotEmpty()) {
                Text("Проверьте возможные повторы · строк "+overlaps.size,style=MaterialTheme.typography.titleMedium)
                Text("На этом складе уже есть товар того же материала и размера. Проверьте строки в сверке наличия. Повторы можно исключить вручную. При переносе количества сложатся.")
                Text("Строки № "+overlaps.take(10).joinToString(", ")+if(overlaps.size>10) "…" else "")
            }
            val problems=form.countProblems()
            Text("Контроль наличия · введено "+form.counts.size+" · расхождений "+problems.size)
            Text("Для сверки выберите «Остатки» и нужную строку. Контрольные значения необязательны и не меняют склад.")
            for((line,entry) in problems.entries.sortedBy {it.key}.take(5)) {
                val proposed=migration.counts[line]
                Text("№ "+line+" · "+entry.title+" · "+entry.difference(proposed,migration.cutoff),color=MaterialTheme.colorScheme.error)
                if(proposed==null || entry.cutoff!=migration.cutoff || proposed.title!=entry.title || proposed.rolls!=entry.rolls || proposed.rollWarehouses!=entry.sites)
                    TextButton({form.clearCount(line)}) {Text("Убрать прежнюю сверку № "+line)}
                else TextButton({
                    fieldCheck=null
                    filter=PRESENT
                    query=""
                    page=rows.filter {it.type==PRESENT}.indexOfFirst {it.line==line}.coerceAtLeast(0)/10
                }) {Text("Показать страницу со строкой № "+line)}
            }
        }
        val checks=form.coverage()
        if(checks.total>0) {
            Text("Счета, займы и склад · совпало "+checks.matched+" из "+checks.total+
                " · без ввода "+checks.missing+" · расхождений "+checks.errors)
            ToggleLabel("Требовать ввод по всем счетам, займам и строкам наличия",form.strict,form::requireAll)
            if(form.strict && checks.missing>0) Text("До подтверждения заполните оставшиеся строки или отключите требование полного ввода.")
        }
        val lengths=form.lengthCoverage()
        if(lengths.total>0) {
            Text("Рулоны с известной длиной · сверено по метражу "+lengths.verified+" из "+lengths.total)
            ToggleLabel("Требовать сверку известного метража",form.requireMetres,form::requireLengths)
            if(form.requireMetres && lengths.outstanding.isNotEmpty())
                Text("Осталось строк · "+lengths.outstanding.size+". В сверке наличия укажите метры в скобках после веса только там, где длина известна.")
        }
        if(edit && !form.retry && form.changedPlacements.isNotEmpty())
            PlacementReview(form,migration,recheck)
        if(edit && !form.retry && form.staleMass.isNotEmpty()) key(migration,form.staleMass) {
            Text("Повторная сверка расхода · "+form.staleMass.size,color=MaterialTheme.colorScheme.error)
            Text("Сведения изменились. Прежние подтверждения сняты. Сравните каждую запись перед переносом.")
            ReportPage(form.staleMass.values.sortedBy {it.line}) {old->
                val line=old.line
                val current=migration.massReadings[line]
                Text("Строка № "+line+" · было "+old.label())
                if(current!=null) {
                    Text("Сейчас · "+current.label())
                    OutlinedButton({form.confirmMass(migration,line);recheck()}) {
                        Text("Подтвердить новый расход · № "+line)
                    }
                } else {
                    Text("Строка больше не подходит для подтверждения только веса. Проверьте её в архиве.")
                }
                TextButton({form.clearMass(line)}) {
                    Text(if(current==null) "Снять прежнее подтверждение · № "+line
                        else "Оставить без подтверждения · № "+line)
                }
            }
        }
        if(form.canApprove())
            ToggleLabel("Сверены все счета, остатки и пропуски",form.approved) {form.approved=it}
    }
    if(summaries.isNotEmpty() || partial.isNotEmpty()) {
        OutlinedButton({showSummary=!showSummary}) {Text(if(showSummary) "Свернуть итоги" else "История выпуска по месяцам")}
        if(showSummary) {
            Text("По разобранным записям. Спорные строки и остатки исключены. На склад и прибыль не влияет.")
            FilmUsageReview(rows)
            if(summaries.isNotEmpty()) {
                Text("С известным выпуском")
                summaries.forEach {Text(it)}
                ProductionSizes(rows)
            }
            if(partial.isNotEmpty()) {
                Text("Подтверждённый расход без количества изделий. В итоги выпуска не включён.")
                partial.forEach {Text(it)}
            }
        }
    }
    val focus=fieldCheck
    if(focus?.check==PmCheck.RECONCILE)
        TextButton({fieldCheck=null;query="";page=0}) {Text("Снять отбор группы")}
    if(focus==null) Choice("Показать",filter,listOf("Все")+groups.keys,{it}) {filter=it;page=0}
    else Text("Отбор · "+focus.check.title,style=MaterialTheme.typography.titleMedium)
    Field(query,"Поиск по тексту, примечанию или дате ГГГГ-ММ-ДД") {query=it;page=0}
    Text(if(filtered.isEmpty()) "Совпадений нет" else "Строк "+filtered.size+" · страница "+(page+1)+" из "+((filtered.size+9)/10))
    if(page>0) TextButton({page--}) {Text("Предыдущие")}
    for(row in filtered.drop(page*10).take(10)) key(row.source,row.line) {
        HorizontalDivider()
        Text("№ "+row.line+" · "+row.type+" "+row.day)
        focus?.items?.get(row)?.let {Text(it,style=MaterialTheme.typography.titleSmall)}
        SelectionContainer {Text(row.raw)}
        Text(row.note)
        if(migration==null && db!=null && row.type==PRESENT && row.source.startsWith("note-"))
            NotebookArchiveItems(db,row)
        if(form.pm && migration!=null && !migration.trial.same && (row.type==LOAN_REVIEW || row.line in form.loans)) {
            Text("При выборе появится отдельный расчётный кошелёк. Выдача и возврат пройдут переводами без доходов и расходов. Сверьте исходную сумму и остаток. Закрытый кошелёк попадёт в архив.")
            OutlinedButton({
                form.loans=if(row.line in form.loans) form.loans-row.line else form.loans+row.line
                recheck()
            },enabled=!form.pendingRub) {Text(if(row.line in form.loans) "Убрать заём из расчёта" else "Включить заём в расчёт")}
        }
        if(edit) {
            migration.counts[row.line]?.let {item->
                NotebookDestination(form,migration,row.line,item,recheck)
                NotebookCountField(form,row.line,item)
            }
            if(row.line in migration.massChoices) {
                val confirmed=row.line in form.confirmedMass
                Text("Подтверждайте только фактически израсходованную массу. Каждое значение относится к отдельному рулону. Количество изделий остаётся неизвестным.")
                OutlinedButton({
                    if(confirmed) form.clearMass(row.line) else form.confirmMass(migration,row.line)
                    recheck()
                },enabled=!form.retry) {Text(if(confirmed) "Вернуть расход на сверку" else "Подтвердить только расход")}
            }
            val value=form.edits[row.line] ?: row.raw
            val weights=remember(row,value) {rollWeightChoices(row,value)}
            val review=remember(row,value) {rollReview(row,value)}
            val variants=review?.choices ?: weights.ifEmpty {remainderChoices(row,value)}
            if(variants.isNotEmpty()) {
                Text(review?.prompt ?: if(weights.isNotEmpty()) "Как прочитать вес с пробелом? Выбор пересчитает предварительные остатки. Если оба варианта неверны, исправьте строку вручную."
                    else "Что означает первый вес? В архив попадёт только расход. Остаток не добавится на склад.")
                if(review!=null && review.readings.isNotEmpty()) {
                    val differences=review.readings.count {(it.difference?.signum() ?: 0)!=0}
                    Text("Расхождений по известным длинам · "+differences)
                    Text("Сравнение по метрам на килограмм. Коэффициент может быть округлён. Проверьте значения до выбора.")
                    key(row.line,value) {
                        ReportPage(review.readings) {reading->Text(reading.caption())}
                    }
                }
                for(option in variants) OutlinedButton({
                    form.clearMass(row.line)
                    form.edits=form.edits+(row.line to option.corrected)
                    form.ignored=form.ignored-row.line
                    recheck()
                }) {Text(option.caption)}
            }
            if(row.line in form.edits) TextButton({
                form.approved=false
                form.clearMass(row.line)
                form.edits=form.edits-row.line
                recheck()
            }) {Text("Вернуть исходный текст")}
        }
        if(edit && row.note.startsWith(BAG_REVIEW)) {
            for(material in listOf("ПВД","ПНД")) OutlinedButton({
                val body=cleanNote(form.edits[row.line] ?: row.raw).replaceFirst(Regex("""(?iu)^пакет(?:ы)?\s+"""),"")
                form.edits=form.edits+(row.line to (material+" "+body))
                form.ignored=form.ignored-row.line
                recheck()
            }) {Text("Материал · "+material)}
        }
        if(edit) {
            var expanded by remember {mutableStateOf(false)}
            TextButton({expanded=!expanded}) {Text("Исправить или исключить")}
            if(expanded) {
                var value by remember(row) {mutableStateOf(form.edits[row.line] ?: row.raw)}
                OutlinedTextField(value,{if(it.length<=4096 && it.none {ch->ch=='\n' || ch=='\r'}) value=it},singleLine=true,label={Text("Новая строка")})
                Button({form.clearMass(row.line);form.edits=form.edits+(row.line to value);form.ignored=form.ignored-row.line;recheck()},enabled=value.isNotBlank()) {Text("Пересчитать")}
                TextButton({form.clearMass(row.line);form.ignored=if(row.line in form.ignored) form.ignored-row.line else form.ignored+row.line;recheck()}) {
                    Text(if(row.line in form.ignored) "Вернуть строку" else if(row.type==PRESENT) "Исключить из наличия" else "Исключить строку")
                }
            }
        }
    }
    if(filtered.size>(page+1)*10) TextButton({page++}) {Text("Следующие")}
    if(migration==null) TextButton(close) {Text("Закрыть архив")}
}

@Composable
internal fun ControlLines(lines:List<String>) {
    if(lines.isEmpty()) {
        Text("Изменений в ведомости нет")
        return
    }
    var query by remember(lines) {mutableStateOf("")}
    var page by remember(lines) {mutableIntStateOf(0)}
    if(lines.size>10) Field(query,"Поиск в ведомости") {query=it;page=0}
    val matching=remember(lines,query) {
        if(query.isBlank()) lines else lines.filter {it.contains(query.trim(),ignoreCase=true)}
    }
    Text("Строк · "+matching.size+" из "+lines.size)
    if(page>0) TextButton({page--}) {Text("Назад по ведомости")}
    val start=page*10
    for(i in start until minOf(start+10,matching.size)) {
        SelectionContainer { Text(matching[i]) }
        HorizontalDivider()
    }
    if(start+10<matching.size) TextButton({page++}) {Text("Дальше по ведомости")}
}

internal fun importValue(text:String):Long?=runCatching {
    number(text,2).movePointRight(2).longValueExact().takeIf {it>0}
}.getOrNull()

@Composable
private fun ReviewCurrencies(form:MigrationForm,records:List<PmBasis>,recheck:()->Unit) {
    var open by remember(records) {mutableStateOf(false)}
    val missing=remember(records) {records.count {it.rub==null}}
    val invalid=remember(form.manual) {form.manual.values.any {importValue(it)==null}}
    OutlinedButton({open=!open}) {
        Text("Стоимость валюты · без оценки "+missing+" из "+records.size)
    }
    if(open) {
        Text("Введите полную стоимость в рублях по своим документам. Оставьте поле пустым, если стоимость неизвестна. Переводы сохраняют стоимость автоматически, когда она известна.")
        var query by remember(records) {mutableStateOf("")}
        var page by remember(records) {mutableIntStateOf(0)}
        if(records.size>5) Field(query,"Поиск по кошельку, дате, валюте или номеру") {query=it;page=0}
        val lines=remember(records,query) {
            val term=query.trim()
            records.filter {term.isEmpty() || it.name.contains(term,true) ||
                it.currency.contains(term,true) || it.line.toString()==term}
        }
        Text("Строк · "+lines.size)
        if(page>0) TextButton({page--}) {Text("Предыдущие оценки")}
        val start=page*5
        for(i in start until minOf(start+5,lines.size)) key(lines[i].line) {
            val row=lines[i]
            val raw=form.manual[row.line].orEmpty()
            Text("№ "+row.line+" · "+row.name)
            Text((if(row.opening) "Начальный остаток" else "Поступление")+" · "+display(row.amount)+" "+row.currency)
            Field(raw,"Стоимость всей суммы, ₽") {if(it.length<=18) form.updateRub(row.line,it)}
            if(raw.isNotBlank() && importValue(raw)==null)
                Text("Нужна положительная сумма с точностью до копейки",color=MaterialTheme.colorScheme.error)
        }
        if(start+5<lines.size) TextButton({page++}) {Text("Следующие оценки")}
    }
    if(form.pendingRub) {
        Text(if(invalid) "Исправьте суммы в разделе стоимости валюты" else "Оценки изменены. Пересчитайте ведомость перед подтверждением.")
        Button(recheck,enabled=!invalid) {Text("Пересчитать с оценками")}
    }
}

@Composable
private fun NotebookYearReview(form:MigrationForm,trial:MigrationTrial,recheck:()->Unit) {
    val groups=remember(trial,form.edits,form.ignored) {
        notebookDates(trial.archive,form.edits,form.ignored)
    }
    if(groups.isEmpty()) return
    var open by remember(trial) {mutableStateOf(false)}
    if(groups.size>1) Text("Короткие даты разделены на группы. Сверьте годы, особенно после декабря.")
    TextButton({open=!open}) {Text(if(open) "Скрыть годы" else "Проверить годы · групп "+groups.size)}
    if(!open) return
    Text("Общий год · "+form.year.ifBlank {"не указан"}+". Выберите год только по исходным документам. Год не меняется автоматически.")
    Text("Показаны строки заголовков. Для своего года у одной даты исправьте её отдельно в списке. После изменения повторно проверьте спорный расход.")
    ReportPage(groups) {group->
        key(group) {
            var value by remember {mutableStateOf("")}
            var confirmed by remember(value) {mutableStateOf(false)}
            var failed by remember(value) {mutableStateOf(false)}
            val year=value.toIntOrNull()
            val edits=remember(year,trial.cutoff) {
                runCatching {group.corrected(requireNotNull(year),trial.cutoff)}.getOrNull()
            }
            HorizontalDivider()
            Text("Заголовки "+group.first.line+"–"+group.last.line+" · "+group.first.caption+" — "+group.last.caption+" · дат "+group.headings.size)
            Field(value,"Год для группы со строки "+group.first.line) {value=it}
            if(value.isNotEmpty() && edits==null) Text("Проверьте год, 29 февраля и дату среза. Группа целиком должна помещаться в период.")
            if(edits!=null && year!=null) {
                Text("После пересчёта · "+edits.getValue(group.first.line)+" — "+edits.getValue(group.last.line))
                ToggleLabel("Проверил даты группы со строки "+group.first.line,confirmed) {confirmed=it}
                Button({
                    if(runCatching {form.assignArchiveYear(group,year)}.isSuccess) recheck() else failed=true
                },enabled=confirmed) {Text("Пересчитать со строки "+group.first.line)}
            }
            if(failed) Text("Параметры изменились. Повторите пробу.")
        }
    }
}
