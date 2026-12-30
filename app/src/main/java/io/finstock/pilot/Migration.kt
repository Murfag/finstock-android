package io.finstock.pilot

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import java.time.LocalDate

data class MigrationTrial(val trial:TransferPreview,val archive:List<SourceRow>,val totals:List<String>,val changes:List<String> = emptyList(),
                          val valuations:List<PmBasis> = emptyList(),val workbookBytes:Int=0,
                          val statements:List<PmStatement> = emptyList(),val cutoff:String="") {
    val cells=trial.next.sheets.sumOf {it.columns.size*it.rows.size}
}
data class Cutover(val day:String,val year:Int?,val place:String,val zone:String,val currencies:Map<String,String>,
                   val ignored:Set<Int> = emptySet(),val edits:Map<Int,String> = emptyMap(),val loans:Set<Int> = emptySet(),
                   val manualRub:Map<Int,Long> = emptyMap())
private suspend fun PilotDb.notes(text:String,key:String,options:Cutover):List<SourceRow> {
    if(journal().wallets().isEmpty()) throw ImportIssue("Сначала создайте кошелёк или перенесите FinancePM")
    val original=text.lines()
    val parsed=notebook(original.mapIndexed {i,line->options.edits[i+1] ?: line}.joinToString("\n"),options.year)
    val stock=stockDao()
    val catalog=catalogDao()
    catalog.seed()
    val title=options.place.trim()
    require(title.isNotEmpty())
    val place=stock.places().firstOrNull {it.name.equals(title,true)} ?: Place(uid(),title).also {stock.savePlace(it)}
    require(!place.archived)
    val cards=mutableMapOf<String,String>()
    return parsed.map {r->
        val ignored=r.line in options.ignored || r.bag?.continuation?.let {it in options.ignored}==true
        val note=if(ignored) "Исключено при сверке" else r.issue
        val correction=if(r.line in options.edits) " · Исправлено на "+r.raw else ""
        val source=SourceRow(key,r.line,r.day,if(ignored) GUIDE else r.type,original[r.line-1],note+correction)
        if(ignored || r.type!=PRESENT) return@map source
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
            if(name.contains("первич",true)) values["grade"]="Первичное"
            if(name.contains("вторич",true)) values["grade"]="Вторичное"
            if(name.contains("прозрач",true) && !name.contains("непрозрач",true)) values["clarity"]="Прозрачная"
            if(name.contains("бел",true)) values["colour"]="Белая"
            if(name.contains("зел",true)) values["colour"]="Зелёная"
            listOf("Полурукав","Рукав","Полотно").firstOrNull {name.contains(it,true)}?.let {values["shape"]=it}
            catalog.createVariant(variant,values,true)
            variant.id
        }
        val lines=r.rolls.map {roll->
            Intake(roll.kg,measurement=roll.metres.takeIf {it.isNotBlank()}?.let {LengthResult(number(roll.kg),number(it),null,"Блокнот")})
        }
        stock.receive("note-$key-"+r.line,id,place.id,options.day,"Блокнот · "+r.line,START_STOCK,lines)
        source.copy(day=options.day,note=place.name+" · "+lines.size+" рул. · "+r.total()+" кг · закупка неизвестна"+correction)
    }
}

suspend fun PilotDb.controlTotals():List<String> = withTransaction {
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
        for(w in book.wallets) add(w.name+" · "+display(book.balances.getValue(w.id))+" "+w.currency)
        for(p in stock.places) {
            val rows=byPlace[p.id].orEmpty()
            for((unit,lines) in rows.groupBy {stock.catalog.typeOf(variants.getValue(it.item.variant)).unit}) {
                add(p.name+" · "+lines.size+" экз. · "+lines.sumOf {it.quantity}.label()+" "+unit+" · без стоимости "+lines.count {it.remainingCost==null})
            }
        }
        for(p in sales.trade.data.directory) {
            val due=sales.data.deals.filter {it.customer==p.id}.sumOf {sales.result(it).due}
            val owed=sales.trade.data.latest.sumOf {bill->
                val invoice=sales.trade.data.invoice(bill)
                val goods=if(bill.supplier==p.id) invoice.amount("Товар")-sales.trade.data.paid(bill.id,"Товар",book) else 0L
                val shipping=if((bill.carrier ?: bill.supplier)==p.id) invoice.amount("Доставка")-sales.trade.data.paid(bill.id,"Доставка",book) else 0L
                goods+shipping
            }
            if(owed!=0L) add("Долг поставщику "+p.name+" · "+display(owed)+" RUB")
            if(due!=0L) add("Долг клиента "+p.name+" · "+display(due)+" RUB")
        }
        addAll(sales.cutoverDetails(active,sources))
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
        if(options.manualRub.isNotEmpty() && (!finance || seen.isNotEmpty()))
            throw ImportIssue("Рублёвую стоимость можно дополнить при первом переносе FinancePM")
        val archive=if(seen.isNotEmpty()) seen else sandbox.withTransaction {
            if(old.any {it.source.startsWith(prefix)}) throw ImportIssue("Срез уже перенесён. Для другой версии восстановите копию до переноса")
            val rows=if(finance) sandbox.financePM(text,key,options,valuations,statements) else sandbox.notes(text,key,options)
            require(rows.isNotEmpty())
            sandbox.sourceDao().store(rows)
            rows
        }
        val next=sandbox.exportAll()
        // Check the actual portable format before offering to accept this snapshot.
        val workbookBytes=try {
            Exchange.write(next).size
        } catch(e:ImportIssue) {
            throw e
        } catch(e:IllegalArgumentException) {
            throw ImportIssue("Не удалось собрать полную книгу. Проверьте длину полей и объём данных. Перенос не применён.")
        }
        val preview=sandbox.inspect(next,current)
        if(exportAll().sheets!=current.sheets) throw ImportIssue("Данные изменились во время сверки")
        val after=sandbox.controlTotals()
        return MigrationTrial(preview,archive,listOf("До переноса")+before+"После переноса"+after,controlDelta(before,after),valuations,workbookBytes,statements,if(seen.isEmpty()) options.day else "")
    } finally {sandbox.close()}
}
