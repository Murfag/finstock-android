package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RecipeDbTest {
    private val catalog=Catalog(measures,listOf("м","кг","шт","л").map { ItemType(it,1,it,it) },emptyList(),
        listOf("м","кг","шт","л","тара").map {Variant(it,if(it=="тара") "шт" else it,1,it,"","")},emptyList())
    private val stock=Stock(catalog,listOf(Place("s","Склад")),listOf(StockItem("i","м","s","","600",null,"","")),
        listOf(StockMove("r","a","i","s","2026-03-01",RECEIPT,"0","600",null,"")))
    private fun example(name:String):ProcessPlan {
        val p=processExamples().first {it.template.id==name}
        return p.copy(template=p.template.copy(version=0),rules=p.rules.map { it.copy(variant=it.unit) })
    }

    @Test fun shortageAndVersionHistory()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val p=example("cut")
            val line=p.evaluate("2000",stock,"s").first()
            check(listOf(line.need,line.available,line.deficit,line.purchase).map {it.label()}==listOf("740","600","140","140"))
            val kg=p.copy(rules=p.rules.map { if(it.role==INPUT) it.copy(variant="кг") else it })
            check(kg.evaluate("2000",stock,"s").first().purchase.label()=="27,41")
            val dao=db.recipeDao()
            dao.save(p,stock,"s","2000",true)
            dao.save(p,stock,"s","2000",false)
            val original=dao.versions().single()
            dao.save(kg.copy(template=original),stock,"s","2000",false)
            check(dao.versions().map { it.version }==listOf(2,1))
            check(dao.rules("cut",1).first { it.role==INPUT }.variant=="м")
            check(runCatching { dao.save(kg.copy(template=original),stock,"s","2000",false) }.isFailure)
            check(stock.active().single().quantity.label()=="600")
        } finally { db.close() }
    }

    @Test fun suggestOnlyLatestPublishedOutputWithoutDiscardingPreviousRecipes()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val dao=db.recipeDao()
            val p=example("cut")
            val target=p.rules.first {it.role==OUTPUT}.variant
            check(target=="шт")
            dao.save(p,stock,"s","20",true)
            check(dao.matching(target).isEmpty())
            dao.save(p,stock,"s","20",false)
            val first=dao.matching(target).single()
            check(first.id=="cut" && dao.matching("м").isEmpty())
            val second=p.copy(template=p.template.copy(id="other",name="Запасной"))
            dao.save(second,stock,"s","20",false)
            check(dao.matching(target).size==2)
            val updated=p.copy(template=first,rules=p.rules.map {if(it.role==OUTPUT) it.copy(variant="тара") else it})
            dao.save(updated,stock,"s","20",true)
            check(dao.matching(target).size==2)
            dao.save(updated,stock,"s","20",false)
            check(dao.matching(target).single().id=="other")
            check(dao.matching("тара").single().version==2)
            check(dao.versions().contains(first))
        } finally {db.close()}
    }

    @Test fun kitsAndIntermediate() {
        val kit=example("set")
        val plan=kit.copy(rules=kit.rules.map { if(it.name=="Деталь") it.copy(once="1",lot="6") else it })
        check(kit.evaluate("12",stock,"s").map { it.need.label() }==listOf("24","12","12"))
        val row=plan.evaluate("12",stock,"s").first()
        check(row.need.label()=="25" && row.purchase.label()=="30")
        val pack=example("packing")
        val actual=pack.copy(rules=pack.rules.map { if(it.unit=="л") it.copy(formula="1") else it })
        check(actual.evaluate("10",stock,"s").first {it.stage==2}.deficit.signum()==0)
    }
    @Test fun rejectInvalidExpressions() {
        val fields=listOf(FormulaField("масса","4","кг"),FormulaField("штук","5","шт"))
        for(bad in listOf("масса+штук","qty/0","java.lang.Runtime","1+","(".repeat(18)+"1"+")".repeat(18)))
            check(runCatching { Formulas(fields,measures,"5").value(bad,"кг") }.isFailure)
        check(runCatching { Formulas(listOf(FormulaField("a","b"),FormulaField("b","a")),measures,"2").validate() }.isFailure)
    }
}
