package io.finstock.pilot

import java.time.LocalDate

// Used only by synthetic device and JVM tests. The independent linear scan
// deliberately mirrors report inclusion, not the compact date index.
internal fun dealPeriodProbe():String {
    val days=List(1850) {LocalDate.of(2020,1,1).plusDays(it.toLong()).toString()}
    val deals=List(12600) {i->Deal("item"+i,"client"+(i%5),days[(i*37)%1800])}
    val results=deals.withIndex().associate { (i,deal)->
        val offset=(i*37)%1800+i%4
        val delivered=if(i%11==0) null else days[offset]
        val paid=if(i%7==0) null else days[offset+i%31]
        val earned=if(delivered==null) null else paid
        deal.id to DealResult(100L,if(paid==null) 0L else 100L,delivered,earned,80L,null,paid)
    }
    val spans=List(12) {i->
        val at=20+i*157
        Triple(days[at],days[at+6],if(i%3==0) "client"+(i%5) else "")
    }
    fun full(first:String,last:String,client:String):List<Deal> {
        val span=first..last
        return deals.filter {deal->
            if(client.isNotBlank() && deal.customer!=client) return@filter false
            val result=results.getValue(deal.id)
            val delivery=result.fulfilled ?: return@filter false
            if(delivery>last) return@filter false
            val paid=result.recognized
            if(paid==null || paid>last) delivery in span else paid in span
        }
    }
    val expected=spans.map {(first,last,client)->full(first,last,client)}
    val compact=DealPeriodIndex(deals,results)
    val previous=PreviousDealPeriodIndex(deals,results)
    for((first,last,client) in listOf(
        Triple(days.first(),days.last(),""),
        Triple(days[100],days[106],"client3"),
        Triple(days[1800],days.last(),"")
    )) {
        val wanted=full(first,last,client)
        check(compact.select(first,last,client)==wanted && previous.select(first,last,client)==wanted)
    }
    // Every series starts with fresh indexes, including their construction.
    // Vary the order so one implementation isn't always first after a GC.
    val runs=Array(3) {ArrayList<LongArray>()}
    repeat(6) {round->
        repeat(3) {step->
            val variant=(round+step)%3
            val start=System.nanoTime()
            val query:(String,String,String)->List<Deal> = when(variant) {
                0 -> ::full
                1 -> PreviousDealPeriodIndex(deals,results)::select
                else -> DealPeriodIndex(deals,results)::select
            }
            val built=System.nanoTime()
            var firstQuery=0L
            var total=0L
            for((i,span) in spans.withIndex()) {
                val begin=System.nanoTime()
                val rows=query(span.first,span.second,span.third)
                val elapsed=System.nanoTime()-begin
                if(i==0) firstQuery=elapsed
                total+=elapsed
                check(rows==expected[i])
            }
            val build=if(variant==0) 0L else built-start
            runs[variant].add(longArrayOf(build,build+firstQuery,total,build+total))
        }
    }
    // Median for each metric, not a sum of independently aggregated samples.
    return runs.flatMap {series->
        (0..3).map {i->
            val ordered=series.map {it[i]}.sorted()
            (ordered[2]+ordered[3])/2000L
        }
    }.joinToString(",")
}

// Frozen 0.15.166 implementation. Only compiled in the two test source sets.
private class PreviousDealPeriodIndex(private val deals:List<Deal>,private val results:Map<String,DealResult>) {
    private val events=java.util.TreeMap<String,MutableList<Int>>()
    init {
        for((position,deal) in deals.withIndex()) {
            val result=results.getValue(deal.id)
            val delivered=result.fulfilled ?: continue
            events.getOrPut(delivered) {mutableListOf()}.add(position)
            val earned=result.recognized
            if(earned!=null && earned!=delivered) events.getOrPut(earned) {mutableListOf()}.add(position)
        }
    }

    fun select(first:String,last:String,client:String):List<Deal> {
        require(first<=last)
        if(events.isEmpty()) return emptyList()
        // When the entire timeline is visible each fulfilled deal qualifies.
        if(first<=events.firstKey() && last>=events.lastKey()) return deals.filter {
            (client.isBlank() || it.customer==client) && results.getValue(it.id).fulfilled!=null
        }
        val positions=mutableListOf<Int>()
        for((day,bucket) in events.subMap(first,true,last,true)) {
            for(position in bucket) {
                val deal=deals[position]
                if(client.isNotBlank() && deal.customer!=client) continue
                val result=results.getValue(deal.id)
                // A delivery that is still unpaid at the cutoff is expected
                // on its delivery date. Once recognized, count it once on the
                // recognition date even if both events are inside the window.
                val effective=result.recognized?.takeIf {it<=last} ?: result.fulfilled
                if(day==effective) positions.add(position)
            }
        }
        // Keep Room's original row order for drill-down and valuation comparisons.
        positions.sort()
        return positions.map {deals[it]}
    }
}
