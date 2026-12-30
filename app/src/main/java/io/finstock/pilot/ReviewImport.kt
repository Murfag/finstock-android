package io.finstock.pilot

import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*

@Composable
internal fun ReviewImport(trial: TransferPreview) {
    Text("Совпало записей · " + trial.matched)
    if (trial.same) return
    Text("Добавится · " + trial.additions + "   Изменится · " + trial.changes)
    if (trial.deletions > 0) {
        Text("При замене исчезнет записей · " + trial.deletions, color=MaterialTheme.colorScheme.error)
    }
    if (trial.reordered > 0) Text("Изменён порядок общих записей на листах · " + trial.reordered)
    var expanded by remember(trial) { mutableStateOf(false) }
    OutlinedButton({ expanded = !expanded }) {
        Text(if (expanded) "Скрыть сравнение" else "Сравнить по листам")
    }
    if (!expanded) return
    val tables = remember(trial) { trial.reviews.sortedByDescending { it.different } }
    var selected by remember(trial) { mutableStateOf(tables.first()) }
    Choice("Лист", selected, tables, { it.name + if (it.different) " · есть изменения" else " · совпадает" }) {
        selected = it
    }
    key(selected) {
        Text("Сейчас · " + selected.before.rows.size + "   В файле · " + selected.after.rows.size)
        Text("Совпадает по ключу и значениям · " + selected.matched)
        if (selected.orderChanged) Text("Порядок общих записей изменится.")
        val groups = buildList {
            if (selected.changed.isNotEmpty()) add("Изменятся" to selected.changed)
            if (selected.removed.isNotEmpty()) add("Исчезнут" to selected.removed)
            if (selected.added.isNotEmpty()) add("Добавятся" to selected.added)
        }
        if (groups.isNotEmpty()) {
            var group by remember { mutableIntStateOf(0) }
            Choice("Записи", group, groups.indices.toList(), { i ->
                groups[i].first + " · " + groups[i].second.size
            }) { group = it }
            val rows = groups[group].second
            key(group) { ReviewRows(selected, rows, rows === selected.removed) }
        }
    }
}

@Composable
private fun ReviewRows(table: TableReview, rows: List<Int>, deleted: Boolean) {
    var page by remember { mutableIntStateOf(0) }
    val start = page * 10
    val end = minOf(rows.size, start + 10)
    if (start > 0) TextButton({ page-- }) { Text("Предыдущие записи") }
    Text("${start+1}–$end из ${rows.size}")
    for (pos in start until end) key(rows[pos]) {
        val i = rows[pos]
        val old = if (deleted) i else table.previousRow(i)
        HorizontalDivider()
        Text(when {
            deleted -> "Текущая строка " + (i + 2)
            old < 0 -> "Строка файла " + (i + 2)
            else -> "Текущая строка " + (old + 2) + " → строка файла " + (i + 2)
        })
        val label = remember { table.identifier(i, deleted) }
        var open by remember { mutableStateOf(false) }
        Text(label, maxLines=3)
        TextButton({ open = !open }) { Text(if (open) "Свернуть" else "Показать поля") }
        if (open) {
            val fields = remember { table.fields(i, deleted) }
            if (!deleted && old >= 0) Text("Сейчас → в файле")
            SelectionContainer {
                androidx.compose.foundation.layout.Column {
                    for (field in fields) Text(field)
                }
            }
        }
    }
    if (end < rows.size) TextButton({ page++ }) { Text("Следующие записи") }
}
