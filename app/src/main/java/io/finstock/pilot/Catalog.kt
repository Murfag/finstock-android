package io.finstock.pilot

import androidx.room.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

fun uid()=UUID.randomUUID().toString()
fun number(value:String,scale:Int=8):BigDecimal {
    val raw=value.trim().replace(',','.')
    require(raw.matches(Regex("[+-]?[0-9]{1,14}([.][0-9]{1,12})?")))
    return BigDecimal(raw).also { require(it.stripTrailingZeros().scale()<=scale) }
}
fun BigDecimal.label():String=stripTrailingZeros().toPlainString().replace('.',',')
private fun BigDecimal.positive()=also { require(it.signum()>0) }

@Entity
data class Measure(@PrimaryKey val symbol:String,val dimension:String,val factor:String,val digits:Int) {
    fun read(text:String)=number(text,digits)
    fun into(text:String,target:Measure,perUnit:String?=null):BigDecimal {
        val quantity=read(text)
        val raw=if(dimension==target.dimension) (quantity*number(factor,12).positive()).divide(number(target.factor,12).positive(),12,RoundingMode.HALF_UP)
        else {
            // Cross-dimension coefficients are explicitly stated in target units per source unit.
            require(dimension=="Масса" && target.dimension=="Длина" && perUnit!=null)
            quantity*number(perUnit,12).positive()
        }
        return raw.setScale(target.digits,RoundingMode.HALF_UP)
    }
}

val measures=listOf(
    Measure("шт","Количество","1",0),Measure("рулон","Рулоны","1",0),
    Measure("кг","Масса","1",4),Measure("г","Масса","0.001",2),
    Measure("м","Длина","1",4),Measure("см","Длина","0.01",3),
    Measure("мм","Длина","0.001",3),Measure("мкм","Длина","0.000001",2),
    Measure("л","Объём","1",4),Measure("мл","Объём","0.001",2),
    Measure("ч","Время","60",3),Measure("мин","Время","1",2),Measure("услуга","Услуги","1",0))

data class LengthResult(val net:BigDecimal,val measured:BigDecimal?,val estimate:BigDecimal?,val method:String) {
    val used=measured ?: estimate
    val difference=if(measured!=null && estimate!=null) measured-estimate else null
}
fun rollLength(weight:String,core:String?,gross:Boolean,metres:String,ratio:String,widthCm:String,
               thicknessMicrons:String,density:String,confirmed:Boolean):LengthResult {
    val net=(number(weight).positive() - if(gross) number(requireNotNull(core)).also {require(it.signum()>=0)} else BigDecimal.ZERO).positive()
    val actual=metres.takeIf { it.isNotBlank() }?.let {number(it).positive()}
    val geometric=confirmed && widthCm.isNotBlank() && density.isNotBlank() && thicknessMicrons.isNotBlank()
    val estimate=when {
        ratio.isNotBlank() -> net*number(ratio).positive()
        geometric -> net.divide(number(density).positive()*number(widthCm).positive().movePointLeft(2)*
            number(thicknessMicrons).positive().movePointLeft(6),6,RoundingMode.HALF_UP)
        else -> null
    }
    return LengthResult(net,actual,estimate,when {
        ratio.isNotBlank() -> "Коэффициент м/кг"
        geometric -> "Подтверждённая развёртка"
        else -> "Не хватает данных"
    })
}

@Entity(primaryKeys=["id","version"],foreignKeys=[ForeignKey(Measure::class,["symbol"],["unit"])],indices=[Index("unit")])
data class ItemType(val id:String,val version:Int,val name:String,val unit:String,val role:String="Товар и сырьё",
                    val individual:Boolean=false,val partialUse:Boolean=true,val partialSale:Boolean=true,
                    val archived:Boolean=false,val lengthTool:Boolean=false)
val fieldTypes=listOf("Текст","Число","Выбор","Дата","Признак","Расчёт")
val itemRoles=listOf("Товар и сырьё","Товар","Сырьё","Расходник","Услуга","Полуфабрикат")

@Entity(primaryKeys=["type","version","key"],foreignKeys=[
    ForeignKey(ItemType::class,["id","version"],["type","version"])])
data class Property(val type:String,val version:Int,val key:String,val position:Int,val name:String,
                    val format:String="Текст",val unit:String="",val required:Boolean=false,val preset:String="",
                    val choices:String="",val hidden:Boolean=false,val left:String="",val operator:String="",val right:String="") {
    fun options()=choices.split('|').map { it.trim() }.filter { it.isNotBlank() }.distinct()
    fun validate(value:String,units:List<Measure>) {
        if(value.isBlank()) { require(!required || hidden); return }
        require(value.length<=512)
        when(format) {
            "Число" -> if(unit.isBlank()) number(value) else units.first { it.symbol==unit }.read(value)
            "Дата" -> parseDate(value)
            "Признак" -> require(value in listOf("Да","Нет"))
            "Выбор" -> require(value in options())
        }
    }
}

@Entity(foreignKeys=[ForeignKey(ItemType::class,["id","version"],["type","version"]),
    ForeignKey(Measure::class,["symbol"],["priceUnit"])],indices=[Index("type","version"),Index("priceUnit")])
data class Variant(@PrimaryKey val id:String,val type:String,val version:Int,val name:String,val price:String,
                   val priceUnit:String,val archived:Boolean=false)

@Entity(primaryKeys=["variant","key"],foreignKeys=[ForeignKey(Variant::class,["id"],["variant"])])
data class Attribute(val variant:String,val key:String,val value:String)

data class Template(val type:ItemType,val fields:List<Property>) {
    fun validate(units:List<Measure>) {
        require(type.name.isNotBlank() && type.version>0 && type.role in itemRoles && units.any { it.symbol==type.unit })
        require(fields.map { it.key }.distinct().size==fields.size)
        require(fields.map { it.name.trim().lowercase() }.distinct().size==fields.size)
        for((i,field) in fields.withIndex()) {
            require(field.name.isNotBlank() && field.key.isNotBlank() && field.format in fieldTypes)
            require(field.position==i && field.type==type.id && field.version==type.version)
            if(field.unit.isNotEmpty()) require(units.any { it.symbol==field.unit })
            if(field.format=="Выбор") require(field.options().isNotEmpty())
            if(field.format=="Расчёт") {
                require(field.operator in listOf("+","−","×","÷"))
                for(k in listOf(field.left,field.right)) require(fields.take(i).any { it.key==k && it.format=="Число" && !it.hidden })
                if(field.operator in listOf("+","−")) {
                    val a=fields.first { it.key==field.left }
                    val b=fields.first { it.key==field.right }
                    require(a.unit==b.unit && a.unit==field.unit)
                }
            } else if(field.preset.isNotBlank()) field.validate(field.preset,units)
        }
    }

    fun resolve(values:Map<String,String>,units:List<Measure>):Map<String,String> {
        val result=linkedMapOf<String,String>()
        for(field in fields.filterNot { it.hidden }) {
            val value=if(field.format!="Расчёт") (values[field.key] ?: field.preset).trim() else {
                val left=result[field.left].orEmpty()
                val right=result[field.right].orEmpty()
                if(left.isEmpty() || right.isEmpty()) "" else {
                    val a=number(left);val b=number(right)
                    val scale=units.find { it.symbol==field.unit }?.digits ?: 8
                    when(field.operator) {
                        "+"->a+b
                        "−"->a-b
                        "×"->a*b
                        "÷"->a.divide(b,scale,RoundingMode.HALF_UP)
                        else->error("Формула")
                    }.setScale(scale,RoundingMode.HALF_UP).label()
                }
            }
            field.validate(value,units)
            result[field.key]=value
        }
        return result
    }
}

data class Catalog(val units:List<Measure>,val types:List<ItemType>,val fields:List<Property>,
                   val variants:List<Variant>,val attributes:List<Attribute>) {
    val latest=types.groupBy { it.id }.values.map { group->group.maxBy { it.version } }
    val values=attributes.groupBy { it.variant }.mapValues { (_,items)->items.associate { it.key to it.value } }
    fun template(type:ItemType)=Template(type,fields.filter { it.type==type.id && it.version==type.version }.sortedBy { it.position })
    fun typeOf(v:Variant)=types.first { it.id==v.type && it.version==v.version }
    fun search(id:String,query:String,filters:Map<String,String>,sort:String,archived:Boolean=false):List<Variant> {
        val properties=fields.filter {it.type==id}.groupBy {it.key}.mapValues {(_,versions)->versions.maxBy {it.version}.format}
        val numeric=properties.filterValues {it=="Число" || it=="Расчёт"}.keys
        val term=query.trim()
        val terms=filters.filterValues {it.isNotBlank()}.mapValues {it.value.trim()}
        // Parse each requested decimal only once. An unfinished number never
        // matches a blank attribute. Choice values are complete labels, not text fragments.
        val decimals=terms.filterKeys {it in numeric}.mapValues {(_,value)->
            runCatching {number(value,12)}.getOrNull() ?: return emptyList()
        }
        fun decimal(raw:String)=raw.trim().replace(',','.').toBigDecimalOrNull()
        val rows=variants.filter { v->
            if(v.type!=id || v.archived!=archived) return@filter false
            val row=values[v.id].orEmpty()
            (term.isEmpty() || v.name.contains(term,true) || row.values.any {it.contains(term,true)}) &&
                terms.all { (key,expected)->
                    val actual=row[key].orEmpty()
                    when(properties[key]) {
                        "Число","Расчёт" -> decimal(actual)?.compareTo(decimals.getValue(key))==0
                        "Выбор","Признак" -> actual.equals(expected,true)
                        else -> actual.contains(expected,true)
                    }
                }
        }
        // Sorting used to parse the same value on both sides of every comparison.
        if(sort in numeric) return rows.map {it to decimal(values[it.id]?.get(sort).orEmpty())}
            .sortedBy {it.second}.map {it.first}
        if(properties[sort]=="Дата") return rows.map {v->
            v to values[v.id]?.get(sort)?.takeIf {it.isNotBlank()}?.let {raw->runCatching {parseDate(raw)}.getOrNull()}
        }.sortedBy {it.second}.map {it.first}
        return rows.map {it to (if(sort.isEmpty()) it.name else values[it.id]?.get(sort))?.lowercase()}
            .sortedBy {it.second}.map {it.first}
    }
}

// A price is a ratio. Rounding the number of priced units before multiplying
// would turn, for example, a single item from a 100-piece box into a free item.
internal class PriceUnits(val stock:Measure,val priced:Measure) {
    init { require(stock.dimension==priced.dimension) }
    private val from=number(stock.factor,12).positive()
    private val to=number(priced.factor,12).positive()

    fun total(quantity:BigDecimal,price:String):Long =
        (quantity*from*number(price,6)).movePointRight(2)
            .divide(to,0,RoundingMode.HALF_UP).longValueExact()

    // Persisted sale rows use the stock unit, with at most six decimal places
    // in the price. Never approximate a repeating rate or a fractional piece.
    fun stockPrice(price:String):String? = runCatching {
        val converted=(number(price,6)*from).divide(to,6,RoundingMode.UNNECESSARY)
        number(converted.label(),6).label()
    }.getOrNull()

    fun quantity(input:String):String? = runCatching {
        val converted=(priced.read(input).positive()*to).divide(from,stock.digits,RoundingMode.UNNECESSARY)
        stock.read(converted.label()).label()
    }.getOrNull()
}

internal fun Catalog.priceUnits(v:Variant):PriceUnits? {
    val symbol=typeOf(v).unit
    val stock=units.first {it.symbol==symbol}
    val priced=units.first {it.symbol==v.priceUnit}
    return if(stock.dimension==priced.dimension) PriceUnits(stock,priced) else null
}
