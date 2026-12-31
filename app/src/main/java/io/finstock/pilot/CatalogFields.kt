package io.finstock.pilot

import java.math.RoundingMode

internal data class SimilarValues(val data:Map<String,String>,val notices:List<String>)

// The stored row belongs to a particular version. Never relabel its numbers with
// units from today's template, even if the property key has stayed the same.
internal class CatalogFields(private val book:Catalog,type:String) {
    private val units=book.units.associateBy {it.symbol}
    private val versions=book.fields.filter {it.type==type}.groupBy {it.version}
        .mapValues {(_,fields)->fields.associateBy {it.key}}
    private val latest=book.latest.firstOrNull {it.id==type}?.version
    val current=latest?.let {versions[it]}.orEmpty()

    private fun readAs(old:Property,field:Property,raw:String):String? {
        if(old.format!=field.format) return null
        if(field.format=="Выбор" && raw !in field.options()) return null
        if(old.unit==field.unit) return raw
        if(field.format!="Число" && field.format!="Расчёт") return null
        val a=units[old.unit] ?: return null
        val b=units[field.unit] ?: return null
        if(a.dimension!=b.dimension) return null
        return runCatching {
            val normalized=a.read(raw).multiply(number(a.factor,12))
                .divide(number(b.factor,12),b.digits,RoundingMode.UNNECESSARY).label()
            b.read(normalized)
            normalized
        }.getOrNull()
    }

    fun value(row:Variant,key:String):String? {
        val raw=book.values[row.id]?.get(key)?.takeIf {it.isNotBlank()} ?: return null
        if(row.version==latest) return raw
        val old=versions[row.version]?.get(key) ?: return null
        return readAs(old,current[key] ?: return null,raw)
    }

    fun similar(row:Variant):SimilarValues {
        val data=linkedMapOf<String,String>()
        val notes=mutableListOf<String>()
        for(field in current.values) {
            if(field.hidden || field.format=="Расчёт") continue
            val old=versions[row.version]?.get(field.key) ?: continue
            val raw=book.values[row.id]?.get(field.key) ?: continue
            val converted=if(raw.isBlank()) "" else value(row,field.key)
            // An incompatible property must not fall back to the new preset.
            data[field.key]=converted.orEmpty()
            val before=listOf(raw,old.unit).filter {it.isNotBlank()}.joinToString(" ")
            if(converted==null) notes.add(field.name+" · было "+before+". Укажите новое значение.")
            else if(converted.isNotBlank() && old.unit!=field.unit)
                notes.add(field.name+" · "+before+" → "+converted+" "+field.unit)
        }
        return SimilarValues(data,notes)
    }
}
