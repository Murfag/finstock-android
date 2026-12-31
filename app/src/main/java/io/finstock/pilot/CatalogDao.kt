package io.finstock.pilot

import androidx.room.*

fun starterTemplates():List<Template> {
    val result=mutableListOf<Template>()
    fun add(id:String,name:String,unit:String,role:String,fields:List<Property>,individual:Boolean=false) {
        result.add(Template(ItemType(id,1,name,unit,role,individual,partialSale=!individual,lengthTool=individual),
            fields.mapIndexed { i,f-> f.copy(type=id,version=1,position=i) }))
    }
    fun f(key:String,name:String,unit:String="",options:String="",must:Boolean=false)=
        Property("",1,key,0,name,when { unit.isNotBlank()->"Число";options.isNotBlank()->"Выбор";else->"Текст" },
            unit,must,choices=options)
    val material=f("material","Материал",options="ПНД|ПВД",must=true)
    val width=f("width","Ширина","см",must=true)
    val gauge=f("gauge","Толщина","мкм",must=true)
    add("film","Плёнка","кг","Товар и сырьё",listOf(material,f("grade","Сырьё",options="Первичное|Вторичное"),
        f("colour","Цвет"),f("clarity","Прозрачность",options="Прозрачная|Полупрозрачная|Непрозрачная"),
        f("shape","Форма",options="Рукав|Полурукав|Полотно"),width,gauge,
        f("factory","Производитель"),f("note","Примечание")),true)
    add("bag","Пакет","шт","Товар",listOf(material,width,f("length","Длина","см",must=true),gauge))
    for((key,name) in listOf("tape" to "Скотч","pack" to "Упаковка","bottle" to "Тара","cap" to "Крышка","label" to "Этикетка")) {
        add(key,name,"шт","Расходник",listOf(f("size","Размер"),f("batch","В упаковке","шт"),
            f("multiple","Кратность покупки","шт"),f("factor","Единиц расхода на упаковку","шт")))
    }
    for((key,name) in listOf("water" to "Чистка аквариума","pets" to "Уход за животными"))
        add(key,name,"услуга","Услуга",listOf(f("work","Описание работ"),f("time","Время","мин")))
    return result
}

@Dao
abstract class CatalogDao {
    @Query("SELECT * FROM Measure ORDER BY rowid") protected abstract suspend fun units():List<Measure>
    @Query("SELECT * FROM ItemType ORDER BY rowid") protected abstract suspend fun types():List<ItemType>
    @Query("SELECT * FROM Property ORDER BY position") protected abstract suspend fun properties():List<Property>
    @Query("SELECT * FROM Variant ORDER BY rowid") protected abstract suspend fun variants():List<Variant>
    @Query("SELECT * FROM Attribute") protected abstract suspend fun attributes():List<Attribute>
    @Insert protected abstract suspend fun insertType(row:ItemType)
    @Insert protected abstract suspend fun insertProperties(rows:List<Property>)
    @Insert protected abstract suspend fun insertUnit(row:Measure)
    @Insert protected abstract suspend fun insertVariant(row:Variant)
    @Insert protected abstract suspend fun insertAttributes(rows:List<Attribute>)
    @Query("UPDATE Variant SET archived=:archive WHERE id=:id") abstract suspend fun archiveVariant(id:String,archive:Boolean)

    @Transaction
    open suspend fun catalog()=Catalog(units(),types(),properties(),variants(),attributes())

    @Transaction
    open suspend fun seed() {
        val existing=units().map { it.symbol }.toSet()
        measures.filterNot { it.symbol in existing }.forEach { insertUnit(it) }
        val present=types().map { it.id }.toSet()
        for(t in starterTemplates().filterNot { it.type.id in present }) saveTemplate(t)
    }

    @Transaction
    open suspend fun addUnit(row:Measure) {
        require(row.symbol.trim().isNotEmpty() && row.dimension.isNotBlank() && row.digits in 0..8)
        require(number(row.factor,12).signum()>0 && units().none { it.symbol.equals(row.symbol.trim(),true) })
        insertUnit(row.copy(symbol=row.symbol.trim(),dimension=row.dimension.trim()))
    }

    @Transaction
    open suspend fun saveTemplate(template:Template) {
        val t=template.type
        val last=types().filter { it.id==t.id }.maxByOrNull { it.version }
        require(t.version==(last?.version ?: 0)+1)
        if(last!=null) {
            val old=properties().filter { it.type==last.id && it.version==last.version }
            require(old.all { before->template.fields.any { it.key==before.key } })
        }
        template.validate(units())
        insertType(t)
        insertProperties(template.fields)
    }

    @Transaction
    open suspend fun createVariant(row:Variant,values:Map<String,String>,allowDuplicate:Boolean=false) {
        val catalog=catalog()
        val type=catalog.typeOf(row)
        require(!type.archived && type in catalog.latest && row.name.isNotBlank())
        if(row.price.isNotEmpty()) require(number(row.price,6).signum()>=0)
        require(catalog.units.any { it.symbol==row.priceUnit })
        val template=catalog.template(type)
        val resolved=template.resolve(values,catalog.units)
        if(!allowDuplicate && resolved.values.any { it.isNotBlank() }) {
            val view=CatalogFields(catalog,type.id)
            val same=catalog.search(type.id,"",resolved,"").any { other->
                template.fields.filterNot { it.hidden }.all { field->
                    val a=view.value(other,field.key).orEmpty()
                    val b=resolved[field.key].orEmpty()
                    if(field.format in listOf("Число","Расчёт") && a.isNotBlank() && b.isNotBlank()) number(a).compareTo(number(b))==0
                    else a.equals(b,true)
                }
            }
            if(same) throw MatchingVariant()
        }
        insertVariant(row)
        insertAttributes(resolved.map { (key,value)->Attribute(row.id,key,value) })
    }
}
class MatchingVariant:IllegalArgumentException()
