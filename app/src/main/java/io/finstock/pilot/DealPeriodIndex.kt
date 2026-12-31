package io.finstock.pilot

// One immutable Analytics snapshot owns the index. An order date alone cannot
// identify a reporting period: fulfillment and recognition can be months apart.
internal class DealPeriodIndex(private val deals:List<Deal>,private val results:Map<String,DealResult>) {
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
