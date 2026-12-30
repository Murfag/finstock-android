package io.finstock.pilot

// Row indices refer to the immutable snapshots. Keep the two original rows
// available for inspection without building a third copy of every cell.
class TableReview internal constructor(
    val before: TableData,
    val after: TableData,
    private val keys: List<Int>
) {
    val name get() = after.name
    private val oldIndex = IntArray(after.rows.size) { -1 }
    val added = mutableListOf<Int>()
    val removed = mutableListOf<Int>()
    val changed = mutableListOf<Int>()
    val orderChanged: Boolean
    val matched get() = after.rows.size - added.size - changed.size
    val different get() = added.isNotEmpty() || removed.isNotEmpty() || changed.isNotEmpty() || orderChanged

    init {
        require(before.name == after.name && before.columns == after.columns && keys.isNotEmpty())
        fun key(row: List<String?>) = keys.map { row[it] }
        val previous = before.rows.indices.associateByTo(HashMap()) { key(before.rows[it]) }
        var last = -1
        var reordered = false
        for ((i, row) in after.rows.withIndex()) {
            val old = previous.remove(key(row))
            if (old == null) {
                added.add(i)
            } else {
                oldIndex[i] = old
                if (old < last) reordered = true
                last = old
                if (row != before.rows[old]) changed.add(i)
            }
        }
        removed.addAll(previous.values.sorted())
        orderChanged = reordered
    }

    fun previousRow(index: Int) = oldIndex[index]
    fun identifier(index: Int, deleted: Boolean): String {
        val row = (if (deleted) before else after).rows[index]
        return keys.joinToString(" · ") { after.columns[it] + " = " + reviewText(row[it]) }
    }

    fun fields(index: Int, deleted: Boolean): List<String> {
        val old = if (deleted) index else oldIndex[index]
        return after.columns.indices.mapNotNull { column ->
            val field = after.columns[column]
            val a = before.rows.getOrNull(old)?.get(column)
            val b = if (deleted) null else after.rows[index][column]
            when {
                deleted -> field + " · " + reviewText(a)
                old < 0 -> field + " · " + reviewText(b)
                a != b -> field + " · " + reviewText(a) + " → " + reviewText(b)
                else -> null
            }
        }
    }
}

internal fun reviewText(value: String?): String = when {
    value == null -> "Нет значения"
    value.isEmpty() -> "Пустая строка"
    else -> "«" + value + "»"
}

class TransferPreview internal constructor(
    val original: Snapshot, val next: Snapshot, val reviews: List<TableReview>
) {
    val same = reviews.none { it.different }
    val matched = reviews.sumOf { it.matched }
    val additions = reviews.sumOf { it.added.size }
    val deletions = reviews.sumOf { it.removed.size }
    val changes = reviews.sumOf { it.changed.size }
    val reordered = reviews.count { it.orderChanged }
    val needsBackup = original.size() != 0 && !same

    init {
        check(original.size() == matched + changes + deletions)
        check(next.size() == matched + changes + additions)
        check(same == (original.sheets == next.sheets))
    }
}
