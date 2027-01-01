package io.finstock.pilot

import androidx.compose.material3.*
import androidx.compose.runtime.*

// Compare the proposed receipts, not text fragments or the entire warehouse.
// A line for bags is a single quantity. A roll line is a multiset of weights.
private val measuredRoll=Regex("""([0-9]+(?:[.,][0-9]+)?)\s*\(\s*([0-9]+(?:[.,][0-9]+)?)\s*\)""")
private data class CountedRoll(val kg:String,val metres:String="",val site:String="") {
    fun description(detailed:Boolean)=kg+" кг"+when {
        !detailed->""
        metres.isEmpty()->" (без метража)"
        else->" ("+metres+" м)"
    }
}

data class NotebookCount(val title:String,val rolls:Boolean,val amounts:List<String>,
                         val metres:List<String> = emptyList(),val salePrice:String="",val priceUnit:String="",
                         val priorStock:String="",internal val receiptIds:List<String> = emptyList(),
                         val warehouse:String="",val rollWarehouses:List<String> = emptyList(),
                         val productName:String="") {
    init { require(rollWarehouses.isEmpty() || rolls && rollWarehouses.size==amounts.size) }
    fun site(i:Int)=rollWarehouses.getOrNull(i) ?: warehouse
    fun rollText(i:Int)="№ "+(i+1)+" · "+CountedRoll(amounts[i],metres.getOrNull(i).orEmpty()).description(hasLengths)+" · "+site(i)
    init { require(metres.isEmpty() || rolls && metres.size==amounts.size) }
    val priceLabel get()=if(salePrice.isEmpty()) "Цена продажи не указана"
        else "Цена продажи · "+salePrice.replace('.',',')+" ₽/"+priceUnit
    val hasLengths get()=metres.any {it.isNotBlank()}

    fun summary():String=if(rolls)
        amounts.size.toString()+" рул. · "+amounts.sumOf {number(it)}.label()+" кг"
    else amounts.single()+" шт"

    fun difference(value:String):String? {
        if(!rolls) {
            val count=value.trim()
            if(!count.matches(Regex("[0-9]{1,14}"))) return "Введите целое число пакетов"
            val delta=number(count)-number(amounts.single())
            return if(delta.signum()==0) null else "Факт минус перенос · "+delta.label()+" шт"
        }
        val actual=try {
            val parts=value.trim().removeSuffix(";").split(';')
            if(parts.size==1 && parts.single()=="0") emptyList()
            else parts.map {part->
                val text=part.trim()
                val entry=measuredRoll.matchEntire(text)
                val weight=entry?.groupValues?.get(1) ?: text
                val kg=number(weight,4).also {require(it.signum()>0)}.label()
                val length=if(entry==null) "" else number(entry.groupValues[2]).also {require(it.signum()>0)}.label()
                CountedRoll(kg,length)
            }
        } catch(e:IllegalArgumentException) {
            return "Проверьте веса в кг. Метры укажите в скобках. Например 4(190); 3,2."
        }
        // Keep a length attached to its own weight. Comparing separate lists
        // or totals would miss a pair of swapped labels on different reels.
        val detailed=actual.any {it.metres.isNotEmpty()}
        // Mixed lines need a positional check. Otherwise swapped weights
        // across two warehouses could pass on the total alone.
        if(rollWarehouses.isNotEmpty()) {
            if(actual.size!=amounts.size) return "По факту "+actual.size+" рул. · в строке "+amounts.size
            for((i,roll) in actual.withIndex())
                if(roll.kg!=amounts[i] || detailed && roll.metres!=metres.getOrNull(i).orEmpty())
                    return "Проверьте рулон "+rollText(i)
            return null
        }
        val balances=linkedMapOf<CountedRoll,Int>()
        for(roll in actual) balances[roll]=(balances[roll] ?: 0)+1
        for((i,kg) in amounts.withIndex()) {
            val roll=CountedRoll(kg,if(detailed) metres.getOrNull(i).orEmpty() else "")
            balances[roll]=(balances[roll] ?: 0)-1
        }
        fun side(sign:Int)=balances.entries.filter {it.value*sign>0}
            .joinToString(", ") {(roll,n)->roll.description(detailed)+" × "+n*sign}
        return listOf("Только по факту" to side(1),"Только в переносе" to side(-1))
            .filter {it.second.isNotEmpty()}.joinToString("\n"){it.first+" · "+it.second}.ifEmpty {null}
    }
}

private data class ReceiptContents(val title:String,val rolls:Boolean,val sizes:List<CountedRoll>)

// Compare the entire line, including repetitions and exact weight/length
// pairs. A price correction should not hide an otherwise identical batch.
// All members share a single list of line numbers even for a large file.
internal fun matchingReceiptLines(counts:Map<Int,NotebookCount>):Map<Int,List<Int>> {
    val groups=mutableMapOf<ReceiptContents,MutableList<Int>>()
    for((line,item) in counts.toSortedMap()) {
        val contents=item.amounts.mapIndexed {i,value->
            val metres=item.metres.getOrNull(i).orEmpty()
            CountedRoll(number(value,4).label(),if(metres.isBlank()) "" else number(metres).label(),item.site(i))
        }.sortedWith(compareBy<CountedRoll> {it.kg}.thenBy {it.metres}.thenBy {it.site})
        groups.getOrPut(ReceiptContents(item.title,item.rolls,contents)) {mutableListOf()}.add(line)
    }
    return buildMap {
        for(group in groups.values) if(group.size>1) for(line in group) put(line,group)
    }
}

// Compare existing balances only for built-in templates with known units.
private data class StockSize(val place:String,val type:String,val material:String,
                             val width:String,val gauge:String,val length:String)

private fun Catalog.stockSize(place:String,v:Variant):StockSize? {
    if(v.version!=1 || v.type !in listOf("film","bag")) return null
    val fields=values[v.id] ?: return null
    val material=fields["material"]?.trim()?.takeIf {it.isNotEmpty()} ?: return null
    fun dimension(key:String)=fields[key]?.let {number(it).label()}
    return try {
        val width=dimension("width") ?: return null
        val gauge=dimension("gauge") ?: return null
        val length=if(v.type=="bag") dimension("length") ?: return null else ""
        StockSize(place,v.type,material,width,gauge,length)
    } catch(e:IllegalArgumentException) {null}
}

internal suspend fun PilotDb.proposedCounts(key:String,rows:List<SourceRow>):Map<Int,NotebookCount> {
    val included=rows.filter {it.type==PRESENT}
    if(included.isEmpty()) return emptyMap()
    val cutoff=included.first().day
    require(included.all {it.day==cutoff})
    val catalog=catalogDao().catalog()
    val stock=stockDao().snapshot(catalog)
    val places=stock.places.associateBy {it.id}
    val items=stock.items.associateBy {it.id}
    val cards=catalog.variants.associateBy {it.id}
    val prefix="note-$key-"
    val receipts=stock.moves.filter {it.action.startsWith(prefix) && it.reason==START_STOCK}.groupBy {it.action.substringBefore("@")}
    // Exclude every new item, including other lines with the same size.
    val staged=receipts.values.flatten().mapTo(hashSetOf()) {it.item}
    val prior=if(staged.size==items.size) emptyMap() else stock.on(cutoff).mapNotNull {held->
        if(held.quantity.signum()<=0 || held.item.id in staged) return@mapNotNull null
        val size=catalog.stockSize(held.item.place,cards.getValue(held.item.variant)) ?: return@mapNotNull null
        size to held.quantity
    }.groupBy({it.first},{it.second}).mapValues {(size,quantities)->
        val total=quantities.sumOf {it}.label()
        if(size.type=="film") "${quantities.size} рул. · $total кг" else "$total шт"
    }
    return included.associate {row->
        val base=prefix+row.line
        val lines=orderedReceipts(base,receipts.getValue(base),row.line)
        val names=lines.map {places.getValue(it.place).name}
        val mixed=names.distinct().size>1
        val first=items.getValue(lines.first().item)
        val card=cards.getValue(first.variant)
        val rolls=card.type=="film"
        require(rolls || card.type=="bag" && lines.size==1)
        val amounts=lines.map {move->
            val item=items.getValue(move.item)
            require(item.variant==first.variant && move.place==item.place && (mixed || move.place==first.place) && item.initial==move.after)
            number(move.after).label()
        }
        val warehouse=if(mixed) "Складов · "+names.distinct().size else names.first()
        val title=warehouse+" · "+card.name
        val metres=if(rolls) lines.map {items.getValue(it.item).measured} else emptyList()
        // The price belongs to the catalog, never to acquisition cost or cash flows.
        val sale=number(card.price,2).setScale(2).toPlainString()
        val previous=lines.map {it.place}.distinct().mapNotNull {site->
            val balance=catalog.stockSize(site,card)?.let {prior[it]} ?: return@mapNotNull null
            if(mixed) places.getValue(site).name+" · "+balance else balance
        }.joinToString("\n")
        row.line to NotebookCount(title,rolls,amounts,metres,sale,card.priceUnit,previous,lines.map {it.item},
            warehouse=warehouse,rollWarehouses=if(mixed) names else emptyList(),productName=card.name)
    }
}

// Entered checks are local to a single preview. If a correction changes a
// heading or excludes a line, never use a count for a different product.
internal data class PhysicalCount(val title:String,val rolls:Boolean,val value:String,val cutoff:String,
                                  val sites:List<String> = emptyList()) {
    fun difference(proposed:NotebookCount?,day:String):String? = when {
        proposed==null->"Строка больше не попадает в остатки"
        cutoff!=day->"Дата среза изменилась. Проверьте наличие заново."
        proposed.title!=title || proposed.rolls!=rolls || proposed.rollWarehouses!=sites->"Изменились склад или товар. Проверьте ввод заново."
        else->proposed.difference(value)
    }
}

@Composable
internal fun NotebookCountField(form:MigrationForm,line:Int,proposed:NotebookCount,direct:Boolean=false) {
    val entered=form.counts[line]
    Text(proposed.priceLabel)
    form.result?.matchingLines?.get(line)?.let {group->
        Text("Одинаковый состав в блокноте · строки № "+group.take(8).joinToString(", ")+
            if(group.size>8) "… · всего "+group.size else "",style=MaterialTheme.typography.titleMedium)
        Text("Каждая строка добавит отдельное поступление. Проверьте записи, даже если цены различаются.")
    }
    if(proposed.priorStock.isNotEmpty()) {
        Text("На складе до переноса · "+proposed.priorStock,style=MaterialTheme.typography.titleMedium)
        Text("Совпали материал и размеры. Цвет, форма и цена могут отличаться. Проверьте, не внесли ли вы этот товар раньше. В поле сверки укажите только новую строку.")
    }
    var open by remember(proposed) {mutableStateOf(false)}
    if(!direct && entered==null && !open) {
        TextButton({open=true}) {Text("Сверить наличие · "+proposed.summary())}
        return
    }
    Text(proposed.title+" · "+proposed.summary())
    if(proposed.rollWarehouses.isNotEmpty()) {
        Text("Сверьте склад каждого рулона. Введите веса в порядке номеров.")
        Text(proposed.amounts.indices.joinToString("\n") {proposed.rollText(it)})
    } else if(proposed.rolls) Text("Впишите вес каждого рулона, в том числе одинаковые. Например 3,2; 3,2; 4. Если рулонов нет, укажите 0.")
    if(proposed.hasLengths) Text("Для сверки метража добавьте длину в скобках к каждому рулону, у которого она известна. Например 4(190); 4(185); 3,2. Без скобок сверяются только веса.")
    OutlinedTextField(entered?.value.orEmpty(),{if(it.length<=4096) form.countLine(line,proposed,it)},
        label={Text(if(proposed.rolls) "Вес каждого рулона, кг" else "Количество пакетов, шт")})
    if(entered!=null) {
        val issue=entered.difference(proposed,form.result?.cutoff.orEmpty())
        if(issue==null) Text(when {
            proposed.rolls && '(' in entered.value->"Веса и метраж совпали"
            proposed.hasLengths->"Веса совпали · метраж не проверялся"
            else->"Совпало"
        })
        else Text(issue,color=MaterialTheme.colorScheme.error)
    }
    if(!direct || entered!=null) TextButton({form.clearCount(line);open=false}) {Text("Убрать контрольное значение")}
}

// Scan forward, then wrap. A single unmatched line should stay selected.
internal fun nextCountLine(lines:List<Int>,index:Int,accept:(Int)->Boolean):Int? {
    require(index in lines.indices)
    for(offset in 1..lines.size) {
        val candidate=(index+offset)%lines.size
        if(accept(lines[candidate])) return candidate
    }
    return null
}

@Composable
internal fun NotebookCounting(form:MigrationForm,migration:MigrationTrial,back:()->Unit) {
    val counts=migration.counts
    val lines=remember(migration) {counts.keys.sorted()}
    val original=remember(migration) {migration.archive.associateBy {it.line}}
    var index by remember(migration) {mutableIntStateOf(0)}
    val entered=form.counts
    val issues=remember(migration,entered) {form.countProblems()}
    val lengths=remember(migration,entered) {form.lengthCoverage()}
    val metreLine=nextCountLine(lines,index) {it in lengths.outstanding}
    val line=lines[index]
    val pending=nextCountLine(lines,index) {it !in entered}
    val repeated=nextCountLine(lines,index) {it in migration.matchingLines}
    val overlap=nextCountLine(lines,index) {counts.getValue(it).priorStock.isNotEmpty()}
    val problem=nextCountLine(lines,index) {it in issues}
    key(line) {
        Sheet {
            TextButton(back) {Text("К ведомости")}
            Text("Сверка наличия",style=MaterialTheme.typography.headlineSmall)
            Text("Строка № "+line+" · "+(index+1)+" из "+lines.size)
            Text("Без проверки · "+lines.count {it !in entered}+" · расхождений · "+issues.size)
            NotebookCountField(form,line,counts.getValue(line),direct=true)
            if(index<lines.lastIndex) Button({index++}) {Text("Следующая позиция")}
            if(index>0) OutlinedButton({index--}) {Text("Предыдущая позиция")}
            if(pending!=null && pending!=index) TextButton({index=pending}) {Text("К непроверенной позиции")}
            if(problem!=null && problem!=index) TextButton({index=problem}) {Text("К расхождению")}
            if(repeated!=null && repeated!=index) TextButton({index=repeated}) {Text("К совпадению в блокноте")}
            if(overlap!=null && overlap!=index) TextButton({index=overlap}) {Text("К совпадению на складе")}
            if(line in lengths.outstanding) Text("Метраж этой строки ещё не сверен")
            if(metreLine!=null && metreLine!=index) TextButton({index=metreLine}) {Text("К несверенному метражу")}
            if(issues.keys.any {it !in counts})
                Text("Есть сверки исключённых строк. Проверьте их в ведомости.",color=MaterialTheme.colorScheme.error)
            HorizontalDivider()
            Text("Запись в блокноте",style=MaterialTheme.typography.titleMedium)
            Text(original.getValue(line).raw)
            Text(original.getValue(line).note)
            Text("Пустое поле пропускает сверку. Ноль означает отсутствие товара. Введённые значения не меняют склад.")
        }
    }
}
