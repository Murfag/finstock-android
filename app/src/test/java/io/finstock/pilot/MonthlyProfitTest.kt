package io.finstock.pilot

import java.math.BigDecimal
import org.junit.Assert.*
import org.junit.Test

class MonthlyProfitTest {
    private val sale=Figure("2026-12-31","Продажа",10000L,"same",origin=ReportOrigin.SALE)
    private val loss=Figure("2027-01-01","Потеря",700L,"same",origin=ReportOrigin.LOSS)
    private val rent=Figure("2026-12-20","Аренда",1200L,"rent")
    private val tax=Figure("2027-02-03","Начисление",400L,"same",origin=ReportOrigin.TAX)
    private val report=PeriodResult(listOf(sale),listOf(sale.copy(value=20000L)),listOf(loss,rent),
        listOf(tax),listOf(rent.copy(value=900L)),listOf(sale.copy(value=50000L)),
        BigDecimal.ZERO,emptyList(),emptyList(),0)

    @Test fun monthsReconcileWithPeriodAndRetainDocumentOrigins() {
        val deals=report.monthly(ProfitMetric.DEALS)
        val before=report.monthly(ProfitMetric.BEFORE)
        val net=report.monthly(ProfitMetric.NET)
        assertEquals(listOf(10000L),deals.map {it.value})
        assertEquals(listOf(8800L,-700L),before.map {it.value})
        assertEquals(listOf("2026-12","2027-01","2027-02"),net.map {it.name})
        assertEquals(listOf(8800L,-700L,-400L),net.map {it.value})
        assertEquals(listOf(report.gross,report.before,report.net),
            listOf(deals,before,net).map {months->months.flatMap {it.rows}.sumKnown()})
        assertEquals(listOf(ReportOrigin.SALE,ReportOrigin.LOSS,ReportOrigin.TAX),
            net.flatMap {it.rows}.filter {it.document=="same"}.map {it.origin})
        assertEquals(listOf(10000L,-1200L),net.first().rows.map {it.value})
    }

    @Test fun unknownCostIsLocalToOneMonthAndZeroStaysNumeric() {
        val r=report.copy(common=listOf(rent.copy(value=sale.value),loss.copy(value=null)))
        val months=r.monthly(ProfitMetric.NET)
        assertEquals(listOf(0L,null,-400L),months.map {it.value})
        assertNull(r.net)
        assertNull(months[1].rows.single().value)
        assertTrue(r.copy(earned=emptyList()).monthly(ProfitMetric.DEALS).isEmpty())
    }

    @Test fun exportUsesOnlySelectedDaysAndNeverAllocatesExpensesToAClient() {
        val all=report.monthlyExport("2027-02-05",false)
        assertEquals(listOf("2026-12-31","2027-01-31","2027-02-05"),all.map {it.day}.distinct())
        assertEquals(listOf(10000L,8800L,8800L,-700L,-700L,-400L),all.map {it.value})
        val client=report.monthlyExport("2027-02-05",true)
        assertEquals(10000L,client.single().value)
        assertEquals("Результат сделок",client.single().title)
    }
}
