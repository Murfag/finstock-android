package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import java.time.LocalDate

// Only effective inputs identify a reviewed weight. Equivalent decimal
// spellings match, but changing the order or number of rolls is significant.
data class MassReading(val source:String,val line:Int,val date:String,
    val width:String,val gauge:String,val weights:List<String>) {
    fun label()=dateLabel(date)+" · "+width+" см · "+gauge+" мкм · "+weights.joinToString(" + ")+" кг"
}

internal fun NoteRow.reading(source:String,cutoff:String):MassReading? {
    if(type!=REVIEW || day.isBlank() || day>cutoff) return null
    val size=materialSize(product) ?: return null
    val weights=archiveWeights(raw)
    if(weights.isEmpty()) return null
    return MassReading(source,line,day,size.width,size.gauge,weights.map {it.label()})
}

data class MigrationTrial(val trial:TransferPreview,val archive:List<SourceRow>,val totals:List<String>,val changes:List<String> = emptyList(),
                          val valuations:List<PmBasis> = emptyList(),val workbookBytes:Int=0,
                          val statements:List<PmStatement> = emptyList(),val cutoff:String="",
                          val massReadings:Map<Int,MassReading> = emptyMap(),val counts:Map<Int,NotebookCount> = emptyMap(),
                          val loans:List<LoanControl> = emptyList(),
                          val reconciliation:List<PmReviewGroup> = emptyList(),
                          val placeNames:List<String> = emptyList()) {
    val massChoices get()=massReadings.keys
    internal val matchingLines by lazy {matchingReceiptLines(counts)}
    val cells=trial.next.sheets.sumOf {it.columns.size*it.rows.size}
}
data class Cutover(val day:String,val year:Int?,val place:String,val zone:String,val currencies:Map<String,String>,
                   val ignored:Set<Int> = emptySet(),val edits:Map<Int,String> = emptyMap(),val loans:Set<Int> = emptySet(),
                   val manualRub:Map<Int,Long> = emptyMap(),val confirmedMass:Map<Int,MassReading> = emptyMap(),
                   val confirmedGaps:Map<Int,PmGapCheck> = emptyMap(),val linePlaces:Map<Int,String> = emptyMap(),
                   val rollPlaces:Map<Int,RollPlacement> = emptyMap(),
                   val placementProducts:Map<Int,PlacementProduct> = emptyMap()) {
    fun destination(line:Int)=linePlaces.getOrDefault(line,place).trim()
}
private suspend fun PilotDb.notes(text:String,key:String,options:Cutover,massReadings:MutableMap<Int,MassReading>):List<SourceRow> {
    if(journal().wallets().isEmpty()) throw ImportIssue("Сначала создайте кошелёк или перенесите FinancePM")
    val original=text.lines()
    if(options.edits.any {(line,value)->line !in 1..original.size || value.any {it=='\n' || it=='\r'}})
        throw ImportIssue("Исправление должно относиться к одной строке исходного файла")
    // Replacing a date by a comment must not attach its production to
    // yesterday. Retain the original boundary across edits and exclusions.
    val editedSources=options.edits.keys.associateWith {cleanNote(original[it-1])}
    val editedDates=editedSources.filterValues(::notebookDateBoundary).keys
    val parsed=notebook(original.mapIndexed {i,line->options.edits[i+1] ?: line}.joinToString("\n"),
        options.year,options.ignored,editedDates,editedSources)
    val stock=stockDao()
    val catalog=catalogDao()
    fun ignored(r:NoteRow)=r.line in options.ignored || r.bag?.continuation?.let {it in options.ignored}==true
    // Pure history and excluded lines must not create even an empty warehouse.
    if((options.linePlaces.keys+options.rollPlaces.keys).any {it !in 1..original.size})
        throw ImportIssue("Склад выбран для строки, которой нет в блокноте")
    val present=parsed.filter {it.type==PRESENT && !ignored(it)}
    val targets=present.associate {it.line to options.destinations(it)}
    val byName=java.util.TreeMap<String,Place>(String.CASE_INSENSITIVE_ORDER)
    if(present.isNotEmpty()) {
        catalog.seed()
        stock.places().forEach {byName[it.name]=it}
        for(row in present) for(title in targets.getValue(row.line).distinct()) {
            if(title.isEmpty()) throw ImportIssue("Укажите склад для начального наличия")
            if(title.any {it=='\n' || it=='\r'}) throw ImportIssue("Введите название склада в одну строку")
            val known=byName[title]
            if(known?.archived==true) throw ImportIssue("Строка "+row.line+" · для остатков выберите действующий склад")
            if(known==null) {
                val created=Place(uid(),title)
                stock.savePlace(created)
                byName[title]=created
            }
        }
    }
    val cards=mutableMapOf<String,String>()
    return parsed.map {r->
        val excluded=ignored(r)
        val later=r.day>options.day && r.type in listOf(ARCHIVE,REVIEW)
        val candidate=if(excluded) null else r.reading(key,options.day)
        if(candidate!=null) massReadings[r.line]=candidate
        val kind=when {
            excluded->GUIDE
            later->REVIEW
            candidate!=null && options.confirmedMass[r.line]==candidate->MASS_ARCHIVE
            else->r.type
        }
        val note=when {
            excluded->"Исключено при сверке"
            later->"Позже даты среза · "+r.issue
            kind==MASS_ARCHIVE->r.issue.substringBefore(" · уточните расход")+" · расход подтверждён, выпуск неизвестен · без движений"
            else->r.issue
        }
        val correction=if(r.line in options.edits) " · Исправлено на "+r.raw else ""
        val source=SourceRow(key,r.line,r.day,kind,original[r.line-1],note+correction)
        if(kind!=PRESENT) return@map source
        val sites=targets.getValue(r.line).map {byName.getValue(it)}
        val place=sites.first()
        val bag=r.bag
        if(bag!=null) {
            require(bag.material in listOf("ПНД","ПВД"))
            val name="Пакет "+bag.material+" "+number(r.width).label()+" × "+number(bag.length).label()+" см "+number(r.gauge).label()+" мкм"
            val id=cards.getOrPut("bag:"+name+" · "+number(r.price).label()) {
                val v=Variant(uid(),"bag",1,name,r.price,"шт")
                catalog.createVariant(v,mapOf("material" to bag.material,"width" to r.width,"length" to bag.length,"gauge" to r.gauge),true)
                v.id
            }
            stock.receive("note-$key-"+r.line,id,place.id,options.day,"Блокнот · "+r.line,START_STOCK,listOf(Intake(bag.pieces)))
            return@map source.copy(day=options.day,note=place.name+" · "+r.issue+" · себестоимость неизвестна"+correction)
        }
        val name=r.product+" "+number(r.width).label()+" см "+number(r.gauge).label()+" мкм"
        val id=cards.getOrPut(name+" · "+number(r.price).label()) {
            val variant=Variant(uid(),"film",1,name,r.price,"кг")
            val values=mutableMapOf("material" to if(name.contains("ПНД",true)) "ПНД" else "ПВД","width" to r.width,"gauge" to r.gauge)
            val label=filmLabel(r.product)
            require(label.issue.isEmpty())
            values.putAll(label.fields)
            catalog.createVariant(variant,values,true)
            variant.id
        }
        val lines=r.rolls.map {roll->
            Intake(roll.kg,measurement=roll.metres.takeIf {it.isNotBlank()}?.let {LengthResult(number(roll.kg),number(it),null,"Блокнот")})
        }
        val base="note-$key-"+r.line
        val batch="Блокнот · "+r.line
        val locations=sites.distinctBy {it.id}
        if(locations.size==1) stock.receive(base,id,place.id,options.day,batch,START_STOCK,lines)
        else for((i,roll) in lines.withIndex()) {
            val site=sites[i].id
            stock.receive(rollAction(base,i,site),id,site,options.day,batch,START_STOCK,listOf(roll))
        }
        val labelPlaces=if(locations.size==1) place.name else "Складов · "+locations.size
        source.copy(day=options.day,note=labelPlaces+" · "+lines.size+" рул. · "+r.total()+" кг · закупка неизвестна"+correction)
    }
}

suspend fun PilotDb.controlTotals(identify:Boolean=false):List<String> = withTransaction {
    val stats=analytics()
    val book=stats.book
    val sales=stats.sales
    val stock=sales.stock
    val active=stock.active()
    val byPlace=active.groupBy {it.item.place}
    val variants=stock.catalog.variants.associateBy {it.id}
    val sources=sourceDao().rows()
    val unparsed=sources.count {it.type==REVIEW || it.type==LOAN_REVIEW}
    buildList {
        add("На сверку · "+unparsed)
        for((label,items) in listOf("Авансы покупателей" to stats.buyerAdvances,
            "Авансы поставщикам" to stats.supplierAdvances,"За отправку клиентам" to stats.carrierDues)) {
            if(items.isNotEmpty()) add(label+" · "+rubles(items.sumKnown()))
        }
        for(w in book.wallets) {
            val balance=book.balances.getValue(w.id)
            val identity=if(identify) " · "+w.id+(if(w.archived) " · в архиве" else "") else ""
            when {
                w.isTradeOpening->{
                    val key=w.checkPrincipal()
                    val direction=if(key.customer) "Мне должны" else "Я должен"
                    val status=if(w.opening==0L) "отменено" else if(balance==0L) "погашено" else direction
                    add("До переноса · "+direction+" · "+sales.trade.name(key.party)+" · "+key.reference+
                        " · "+dateLabel(w.since)+" · "+display(Math.abs(w.opening))+" RUB · "+
                        (if(balance==0L) status else "остаток "+display(Math.abs(balance))+" RUB")+identity)
                }
                w.isLoanSettlement->{
                    val side=if(balance>0L) "Мне должны" else if(balance<0L) "Я должен" else "Погашено"
                    add("Заём FinancePM · "+side+" · "+w.name+" · "+display(Math.abs(balance))+" RUB"+identity)
                }
                else->add(w.name+" · "+display(balance)+" "+w.currency+identity)
            }
        }
        for(p in stock.places) {
            val rows=byPlace[p.id].orEmpty()
            for((unit,lines) in rows.groupBy {stock.catalog.typeOf(variants.getValue(it.item.variant)).unit}) {
                add(p.name+" · "+lines.size+" экз. · "+lines.sumOf {it.quantity}.label()+" "+unit+" · без стоимости "+lines.count {it.remainingCost==null})
            }
        }
        val invoices=sales.trade.data.latest.associateBy {it.id}
        val suppliers=stats.supplierDues.groupBy {line->
            val invoice=invoices.getValue(line.document)
            if(line.purchaseRole=="Товар") invoice.supplier else invoice.carrier ?: invoice.supplier
        }
        val customers=sales.data.deals.groupBy {it.customer}
        for(p in sales.trade.data.directory) {
            val due=customers[p.id].orEmpty().sumOf {stats.results.getValue(it.id).due.toBigInteger()}
            val owed=suppliers[p.id].orEmpty().sumOf {requireNotNull(it.value).toBigInteger()}
            if(owed.signum()!=0) add("Долг поставщику "+p.name+" · "+owed.pmMoney()+" RUB")
            if(due.signum()!=0) add("Долг клиента "+p.name+" · "+due.pmMoney()+" RUB")
        }
        for(bill in stats.tax.latest) {
            val due=stats.tax.due(bill)
            val review=!bill.confirmed || stats.tax.stale(bill)
            if(due!=0L || review) add("Обязательство · "+(if(bill.business) "ИП" else "Личное")+" · "+bill.name+
                " · "+bill.id+" · срок "+dateLabel(bill.due)+" · "+taxBalanceLabel(due)+
                (if(review) " · требует сверки" else ""))
        }
        if(identify) addAll(stats.documentBalances())
        addAll(sales.cutoverDetails(active,sources,identify))
    }
}

suspend fun PilotDb.migrate(context:Context,raw:String,finance:Boolean,options:Cutover):MigrationTrial {
    require(LocalDate.parse(options.day).toString()==options.day)
    val text=raw.removePrefix("\uFEFF").replace("\r\n","\n").trimEnd()
    val prefix=if(finance) "pm-" else "note-"
    val key=prefix+digestSource(text)
    val current=exportAll()
    val sandbox=Room.inMemoryDatabaseBuilder(context.applicationContext,PilotDb::class.java).build()
    try {
        sandbox.replace(sandbox.inspect(current))
        val old=sandbox.sourceDao().rows()
        val seen=old.filter {it.source==key}
        val before=sandbox.controlTotals()
        val valuations=mutableListOf<PmBasis>()
        val statements=mutableListOf<PmStatement>()
        val reconciliation=mutableListOf<PmReviewGroup>()
        val massReadings=mutableMapOf<Int,MassReading>()
        if(options.manualRub.isNotEmpty() && (!finance || seen.isNotEmpty()))
            throw ImportIssue("Рублёвую стоимость можно дополнить при первом переносе FinancePM")
        val archive=if(seen.isNotEmpty()) {
            verifyReplaySource(text,finance,seen)
            seen
        } else sandbox.withTransaction {
            if(old.any {it.source.startsWith(prefix)}) throw ImportIssue("Срез уже перенесён. Для другой версии восстановите копию до переноса")
            val rows=if(finance) sandbox.financePM(text,key,options,valuations,statements,reconciliation) else sandbox.notes(text,key,options,massReadings)
            require(rows.isNotEmpty())
            sandbox.sourceDao().store(rows)
            rows
        }
        val next=sandbox.exportAll()
        // Check the actual portable format before offering to accept this snapshot.
        val workbookBytes=try {
            val bytes=Exchange.write(next)
            if(Exchange.read(bytes)!=next)
                throw ImportIssue("После чтения полной книги данные отличаются. Перенос не применён.")
            bytes.size
        } catch(e:ImportIssue) {
            throw e
        } catch(e:IllegalArgumentException) {
            throw ImportIssue("Не удалось записать и прочитать полную книгу. Проверьте длину полей и объём данных. Перенос не применён.")
        }
        val preview=sandbox.inspect(next,current)
        if(exportAll().sheets!=current.sheets) throw ImportIssue("Данные изменились во время сверки")
        val after=sandbox.controlTotals()
        val counts=if(finance || seen.isNotEmpty()) emptyMap() else sandbox.proposedCounts(key,archive)
        val loans=if(finance && seen.isEmpty() && (options.loans.isNotEmpty() || options.confirmedGaps.isNotEmpty())) {
            val ledger=sandbox.journal().ledger()
            ledger.wallets.filter {it.isLoanSettlement && !it.isTradeOpening}.map {LoanControl(it.id,it.name,ledger.balances.getValue(it.id))}
        } else emptyList()
        return MigrationTrial(preview,archive,listOf("До переноса")+before+"После переноса"+after,controlDelta(before,after),valuations,workbookBytes,statements,if(seen.isEmpty()) options.day else "",massReadings.toMap(),counts,loans,reconciliation,
            if(counts.isEmpty()) emptyList() else sandbox.stockDao().places().filterNot {it.archived}.map {it.name}.sorted())
    } finally {sandbox.close()}
}
