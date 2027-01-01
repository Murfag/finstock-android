package io.finstock.pilot

// The product comes from the generated card, not the label shown next to
// a warehouse. A price edit or moving a roll does not change the product.
data class PlacementProduct(val name:String,val rolls:Boolean)
internal fun NotebookCount.placementProduct()=PlacementProduct(productName,rolls)

// Positions are zero-based in the preview. A corrected row cannot silently
// reuse the former position numbers for a different sequence of rolls.
data class RollPlacement(val sequence:List<Pair<String,String>>, val sites:Map<Int,String>)

internal fun NotebookCount.sequence()=amounts.mapIndexed {i,kg->kg to metres.getOrNull(i).orEmpty()}

internal fun Cutover.destinations(row:NoteRow):List<String> {
    val placement=rollPlaces[row.line]
    if(placement!=null) {
        val rolls=row.rolls.map {number(it.kg).label() to if(it.metres.isBlank()) "" else number(it.metres).label()}
        if(rolls.size<2 || rolls!=placement.sequence || placement.sites.keys.any {it !in rolls.indices})
            throw ImportIssue("Строка "+row.line+" изменилась. Примените один склад ко всей строке и распределите рулоны заново.")
    }
    return List(maxOf(1,row.rolls.size)) {i->placement?.sites?.get(i)?.trim() ?: destination(row.line)}
}

// Old single-site batches keep their original action. For a mixed row
// each action identifies one source position and its opening location.
// A workbook may reorder movements, so never rely on SQLite row order.
internal fun rollAction(base:String,index:Int,place:String)=base+"@"+(index+1)+"@"+place

internal fun orderedReceipts(base:String,moves:List<StockMove>,line:Int):List<StockMove> {
    if(moves.all {it.action==base}) return moves
    val ordered=moves.sortedBy {it.action.substringAfter("@").substringBefore("@").toIntOrNull() ?: 0}
    if(moves.map {it.place}.distinct().size<2 ||
        ordered.indices.any {i->ordered[i].action!=rollAction(base,i,ordered[i].place)})
        throw ImportIssue("Строка "+line+" · проверьте номера рулонов и склады начальных поступлений")
    return ordered
}

private val numberedRoll=Regex("""note-note-[0-9a-f]{64}-([1-9][0-9]*)@([1-9][0-9]*)@.+""")

internal fun StockMove.notebookPosition():Pair<Int,Int>? {
    if(reason!=START_STOCK || !action.startsWith("note-note-")) return null
    val match=numberedRoll.matchEntire(action) ?: return null
    val line=match.groupValues[1].toIntOrNull() ?: return null
    val roll=match.groupValues[2].toIntOrNull() ?: return null
    return line to roll
}

internal fun StockMove.rollLabel():String?=notebookPosition()?.let {(line,roll)->
    "Блокнот · строка "+line+" · рулон № "+roll
}
