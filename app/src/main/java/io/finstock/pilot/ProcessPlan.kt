package io.finstock.pilot

import androidx.room.*
import java.math.BigDecimal
import java.math.RoundingMode

const val PARAM="Параметр"
const val STAGE="Этап"
const val INPUT="Материал"
const val OUTPUT="Выход"

@Entity(primaryKeys=["id","version"])
data class Recipe(val id:String,val version:Int,val name:String,val comment:String="",val draft:Boolean=false)

@Entity(primaryKeys=["recipe","version","position"],foreignKeys=[
    ForeignKey(Recipe::class,["id","version"],["recipe","version"],onDelete=ForeignKey.CASCADE)])
data class Rule(val recipe:String="",val version:Int=0,val position:Int=0,val role:String,val name:String,
                val formula:String="",val unit:String="",val once:String="0",val lot:String="",
                val variant:String="",val minimum:String="",val maximum:String="",val factor:String="",
                val hint:String="",val property:String="")

data class Projection(val rule:Rule,val need:BigDecimal,val available:BigDecimal,val deficit:BigDecimal,
                      val purchase:BigDecimal,val baseUnit:String,val stage:Int,val base:BigDecimal)
data class ProcessPlan(val template:Recipe,val rules:List<Rule>) {
    fun evaluate(qty:String,stock:Stock,place:String):List<Projection> {
        val catalog=stock.catalog
        val params=rules.filter { it.role==PARAM }.map { r->
            val formula=if(r.property.isEmpty()) r.formula else {
                val v=catalog.variants.first { it.id==r.variant }
                val prop=catalog.template(catalog.typeOf(v)).fields.first { it.key==r.property }
                require(prop.unit==r.unit)
                catalog.values.getValue(r.variant).getValue(r.property).also { number(it,12) }
            }
            FormulaField(r.name,formula,r.unit,r.minimum,r.maximum)
        }
        val count=number(qty)
        val engine=Formulas(params,catalog.units,qty)
        engine.validate()
        val stockById=stock.active().filter { it.item.place==place }.groupBy { it.item.variant }
        val current=mutableMapOf<String,BigDecimal>()
        val rows=mutableListOf<Projection>()
        val buffer=mutableMapOf<String,BigDecimal>()
        var stage=0
        fun release() {
            for((key,amount) in buffer) current[key]=(current[key] ?: BigDecimal.ZERO)+amount
            buffer.clear()
        }
        for(r in rules.filterNot { it.role==PARAM }) {
            if(r.role==STAGE) {
                require(r.name.isNotBlank())
                release();stage++
                continue
            }
            require(stage>0 && r.role in listOf(INPUT,OUTPUT))
            val v=catalog.variants.first { it.id==r.variant && !it.archived }
            val type=catalog.typeOf(v)
            require(type.role!="Услуга")
            val basic=catalog.units.first { it.symbol==type.unit }
            val unit=catalog.units.first { it.symbol==r.unit }
            val setup=engine.value(r.once.ifBlank {"0"},r.unit)
            val per=engine.value(r.formula,r.unit)
            require(setup.signum()>=0 && per.signum()>=0)
            val needed=setup+per*count
            require(needed.signum()>0)
            val (numerator,denominator)=when {
                unit.dimension==basic.dimension -> number(unit.factor,12) to number(basic.factor,12)
                basic.symbol=="кг" && unit.symbol=="м" -> BigDecimal.ONE to number(r.factor)
                else -> error("Требуется совместимая единица")
            }
            require(numerator.signum()>0 && denominator.signum()>0)
            val base=(needed*numerator).divide(denominator,12,RoundingMode.HALF_UP)
            if(r.role==OUTPUT || basic.digits==0) basic.read(base.label())
            val was=current.getOrPut(v.id) { stockById[v.id].orEmpty().fold(BigDecimal.ZERO) { a,item->a+item.quantity } }
            val available=(was*denominator).divide(numerator,12,RoundingMode.DOWN)
            val missing=if(r.role==INPUT) (needed-available).max(BigDecimal.ZERO) else BigDecimal.ZERO
            val pack=if(r.lot.isBlank()) BigDecimal.ONE.movePointLeft(basic.digits) else basic.read(r.lot)
            require(pack.signum()>0)
            val buy=(missing*numerator).divide(pack*denominator,0,RoundingMode.CEILING)*pack
            if(r.role==INPUT) current[v.id]=(was-base).max(BigDecimal.ZERO)
            else buffer[v.id]=(buffer[v.id] ?: BigDecimal.ZERO)+base
            rows.add(Projection(r,needed,available,missing,buy,basic.symbol,stage,base))
        }
        require(stage>0 && (1..stage).all { n-> rows.any { it.stage==n && it.rule.role==INPUT } &&
            rows.any { it.stage==n && it.rule.role==OUTPUT } })
        return rows
    }
}

fun processExamples():List<ProcessPlan> {
    fun param(name:String,value:String)=Rule(role=PARAM,name=name,formula=value,unit="см",minimum="0")
    fun stage(name:String,hint:String="")=Rule(role=STAGE,name=name,hint=hint)
    fun item(name:String,unit:String="шт",rate:String="1",role:String=INPUT)=Rule(role=role,name=name,unit=unit,formula=rate)
    return listOf(
        ProcessPlan(Recipe("cut",1,"Нарезка пакетов","Уточните припуск и коэффициент для выбранной плёнки"),listOf(
            param("длина","35"),param("припуск","2"),stage("Нарезка и запайка","Параметры оборудования задаются для каждой партии"),
            item("Плёнка","м","длина + припуск").copy(factor="27",lot="0,01"),
            item("Готовый пакет",role=OUTPUT))),
        ProcessPlan(Recipe("split",1,"Нарезка двух размеров","Задайте долю первого размера от 0 до 1"),listOf(
            param("первый","50"),param("второй","40"),param("запас","2"),
            Rule(role=PARAM,name="доля",formula="0,5",minimum="0",maximum="1"),
            stage("Нарезка"),item("Плёнка","м","первый * доля + второй * (1 - доля) + запас").copy(factor="27",lot="0,01"),
            item("Размер А",rate="доля",role=OUTPUT),item("Размер Б",rate="1 - доля",role=OUTPUT))),
        ProcessPlan(Recipe("set",1,"Сборка комплекта"),listOf(stage("Сборка"),item("Деталь",rate="2"),item("Коробка"),
            item("Комплект",role=OUTPUT))),
        ProcessPlan(Recipe("packing",1,"Подготовка и фасовка","Подставьте собственные нормы"),listOf(
            stage("Подготовка"),item("Сырьё","л",""),item("Промежуточный продукт","л","",OUTPUT),
            stage("Фасовка","Ожидание между этапами не входит в рабочее время"),
            item("Промежуточный продукт","л",""),item("Тара"),item("Крышка"),item("Этикетка"),item("Готовая единица",role=OUTPUT)))
    )
}

@Dao
abstract class RecipeDao {
    @Query("SELECT * FROM Recipe ORDER BY version DESC,rowid DESC") abstract suspend fun versions():List<Recipe>
    @Query("""SELECT r.* FROM Recipe r
        WHERE r.draft=0 AND r.version>0 AND NOT EXISTS (
            SELECT 1 FROM Recipe n WHERE n.id=r.id AND n.draft=0 AND n.version>r.version)
        AND EXISTS (SELECT 1 FROM Rule t WHERE t.recipe=r.id AND t.version=r.version
            AND t.role=:role AND t.variant=:variant)
        ORDER BY r.name,r.id""")
    abstract suspend fun matching(variant:String,role:String=OUTPUT):List<Recipe>
    @Query("SELECT * FROM Rule WHERE recipe=:id AND version=:version ORDER BY position")
    abstract suspend fun rules(id:String,version:Int):List<Rule>
    @Insert protected abstract suspend fun addRecipe(row:Recipe)
    @Insert protected abstract suspend fun addRules(rows:List<Rule>)
    @Query("DELETE FROM Recipe WHERE id=:id AND version=0 AND draft=1") protected abstract suspend fun clearDraft(id:String)
    @Query("SELECT * FROM Recipe WHERE id=:id AND version=0 AND draft=1")
    protected abstract suspend fun draftHeader(id:String):Recipe?

    @Transaction
    open suspend fun readDraft(id:String):ProcessPlan? {
        val header=draftHeader(id) ?: return null
        return ProcessPlan(header,rules(id,0))
    }

    // A draft has a fixed key (id,0). The header alone cannot distinguish
    // edits to stages, formulas or their order. Compare the full saved copy
    // before deleting it, even when publishing from the order screen.
    @Transaction
    open suspend fun save(plan:ProcessPlan,stock:Stock,place:String,qty:String,draft:Boolean,
                          openedDraft:ProcessPlan?=null) {
        val original=plan.template
        require(original.name.isNotBlank() && plan.rules.size<=128)
        val current=readDraft(original.id)
        if(current!=openedDraft || original.draft!=(openedDraft!=null)) throw RecipeDraftChanged()
        val latest=versions().filter { it.id==original.id }.maxOfOrNull { it.version } ?: 0
        if(openedDraft!=null) require(original.version==0)
        else require(original.version==latest)
        val version=if(draft) 0 else latest+1
        if(!draft) plan.evaluate(qty,stock,place)
        if(current!=null) clearDraft(original.id)
        addRecipe(original.copy(version=version,draft=draft))
        addRules(plan.rules.mapIndexed { i,r->r.copy(recipe=original.id,version=version,position=i) })
    }
}

internal class RecipeDraftChanged:IllegalStateException()
