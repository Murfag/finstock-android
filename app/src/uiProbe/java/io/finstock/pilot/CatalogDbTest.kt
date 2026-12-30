package io.finstock.pilot

import androidx.room.Room
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CatalogDbTest {
    @Test fun filterSortDuplicateAndPreserveOldTemplate()=runBlocking {
        val db=Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(),PilotDb::class.java).build()
        try {
            val dao=db.catalogDao()
            dao.seed();dao.seed()
            val catalog=dao.catalog()
            val film=catalog.latest.single { it.id=="film" }
            for((width,gauge) in listOf("20" to "80","20" to "75","23,5" to "55","9" to "80","100" to "40")) {
                dao.createVariant(Variant(uid(),"film",1,"Плёнка $width × $gauge","295","кг"),
                    mapOf("material" to "ПВД","width" to width,"gauge" to gauge))
            }
            val duplicate=runCatching { dao.createVariant(Variant(uid(),"film",1,"Копия","300","кг"),
                mapOf("material" to "ПВД","width" to "23.50","gauge" to "55")) }
            check(duplicate.exceptionOrNull() is MatchingVariant)
            val actual=dao.catalog()
            check(actual.search("film","",mapOf("width" to "20.0"),"gauge").map { actual.values[it.id]?.get("gauge") }==listOf("75","80"))
            check(actual.search("film","",emptyMap(),"width").map { actual.values[it.id]?.get("width") }==listOf("9","20","20","23,5","100"))
            val t=catalog.template(film)
            dao.saveTemplate(Template(film.copy(version=2,name="Мой шаблон"),t.fields.map { it.copy(version=2,hidden=it.key=="gauge") }))
            dao.seed()
            val updated=dao.catalog()
            check(updated.latest.single { it.id=="film" }.name=="Мой шаблон")
            check(updated.variants.all { updated.typeOf(it)==film })
            check(updated.latest.size==starterTemplates().size)
        } finally { db.close() }
    }
}
