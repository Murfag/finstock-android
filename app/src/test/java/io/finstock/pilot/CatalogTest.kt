package io.finstock.pilot

import org.junit.Test

class CatalogTest {
    @Test fun lengthKeepsMeasurementAndEstimateSeparate() {
        val result=rollLength("10,8",null,false,"1400","101","","","",false)
        check(result.used!!.label()=="1400" && result.estimate!!.label()=="1090,8" && result.difference!!.label()=="309,2")
        check(rollLength("11","1",true,"","","40","50","1000",true).estimate!!.label()=="500")
        check(rollLength("11","1",true,"","","40","50","1000",false).estimate==null)
        check(runCatching { rollLength("11",null,true,"","10","","","",false) }.isFailure)
    }

    @Test fun unitsNeedDimensionOrExplicitRatio() {
        val kg=measures.first { it.symbol=="кг" }
        val cm=measures.first { it.symbol=="см" }
        val m=measures.first { it.symbol=="м" }
        check(cm.into("23,5",m).label()=="0,235")
        check(kg.into("10.8",m,"101").label()=="1090,8")
        check(runCatching { kg.into("15",m) }.isFailure)
        check(runCatching { m.into("15",kg,"101") }.isFailure)
        check(runCatching { measures.first().read("1.5") }.isFailure)
    }

    @Test fun examplesAndCalculatedFields() {
        starterTemplates().forEach { it.validate(measures) }
        val type=ItemType("cord",1,"Шнур","м")
        val fields=listOf(Property("cord",1,"a",0,"Длина","Число","м",true),
            Property("cord",1,"b",1,"Запас","Число","м",true),
            Property("cord",1,"c",2,"Итого","Расчёт","м",true,left="a",right="b",operator="+"))
        val t=Template(type,fields)
        t.validate(measures)
        check(t.resolve(mapOf("a" to "2,5","b" to "1"),measures)["c"]=="3,5")
        check(runCatching { t.resolve(emptyMap(),measures) }.isFailure)
        check(runCatching { Template(type,fields.dropLast(1)+fields.last().copy(left="c")).validate(measures) }.isFailure)
    }

    @Test fun largeCatalogSeparatesLookalikeChoicesFromTextAndExactNumbers() {
        val template=starterTemplates().first {it.type.id=="film"}
        val items=(0 until 10000).map {i->Variant(i.toString(),"film",1,"Плёнка "+i,"","кг",archived=i==9999)}
        val attrs=items.flatMapIndexed {i,v->listOf(
            Attribute(v.id,"material","ПВД"),
            Attribute(v.id,"shape",if(i%2==0) "Рукав" else "Полурукав"),
            Attribute(v.id,"clarity",listOf("Прозрачная","Полупрозрачная","Непрозрачная")[i%3]),
            Attribute(v.id,"width",if(i%5==0) "23,5" else "20"),
            Attribute(v.id,"gauge",if(i%4==0) "80" else "75"))}
        val book=Catalog(measures,listOf(template.type),template.fields,items,attrs)
        val all=book.search("film","",emptyMap(),"width")
        check(all.size==9999 && all.last().id=="9995")
        val filter=mapOf("width" to "23.50","shape" to "Рукав","clarity" to "Прозрачная")
        val matched=book.search("film","пвд",filter,"gauge")
        check(matched.size==334 && matched.all {it.id.toInt()%30==0})
        check(matched.take(167).all {book.values.getValue(it.id)["gauge"]=="75"})
        check(matched.drop(167).all {book.values.getValue(it.id)["gauge"]=="80"})
        check(book.search("film","",mapOf("width" to "23,"),"").isEmpty())
        check(book.search("film","рукав",emptyMap(),"").size==9999)
        check(book.search("film","",mapOf("shape" to "Полурукав"),"",true).single().id=="9999")
    }

    @Test fun customDateOrderCrossesYearAndPreservesOldTemplateValues() {
        val t=ItemType("kit",1,"Комплект","шт")
        val fields=listOf(Property(t.id,1,"when",0,"Дата",format="Дата"))
        val items=listOf("a","b","c").map {Variant(it,t.id,1,"Образец","","шт")}
        val dates=listOf("01.01.2026","30.12.2025","02.02.2026")
        val book=Catalog(measures,listOf(t,t.copy(version=2)),fields+fields.first().copy(version=2),
            items,items.mapIndexed {i,v->Attribute(v.id,"when",dates[i])})
        check(book.search(t.id,"",emptyMap(),"when").map {it.id}==listOf("b","a","c"))
        check(book.typeOf(items.first())==t)
    }

    @Test fun revisedUnitsMatchPhysicalSizeAndLeaveOriginalCardUntouched() {
        val cord=ItemType("cord",1,"Шнур","м")
        val cm=Property("cord",1,"width",0,"Ширина","Число","см")
        val old=Variant("old","cord",1,"Вчера","","м")
        val rows=listOf(old,old.copy(id="new",version=2),old.copy(id="small",version=2))
        val book=Catalog(measures,listOf(cord,cord.copy(version=2)),listOf(cm,cm.copy(version=2,unit="мм")),
            rows,listOf(Attribute("old","width","23,5"),Attribute("new","width","235"),Attribute("small","width","23.5")))
        val similar=CatalogFields(book,"cord").similar(old)
        check(similar.data["width"]=="235" && similar.notices.single()=="Ширина · 23,5 см → 235 мм")
        check(book.values["old"]?.get("width")=="23,5" && book.typeOf(old)==cord)
        fun matches(width:String)=book.search("cord","",mapOf("width" to width),"width").map {it.id}
        check(matches("235,0")==listOf("old","new"))
        check(matches("23.5")==listOf("small"))
        check(matches("")==listOf("small","old","new"))
    }

    @Test fun similarCardNeverRoundsOrUsesDefaultsForIncompatibleFields() {
        val type=ItemType("x",1,"Основа","шт")
        val v=Variant("old","x",1,"Образец","","шт")
        val old=listOf(Property("x",1,"a",0,"Размер","Число","мм"),
            Property("x",1,"b",1,"Масса","Число","г"),
            Property("x",1,"c",2,"Оттенок","Выбор",choices="Медь|Синий"),
            Property("x",1,"d",3,"Код"),
            Property("x",1,"e",4,"Дата","Дата"),
            Property("x",1,"f",5,"В наличии","Признак"),
            Property("x",1,"g",6,"Служебное"))
        val next=listOf(old[0].copy(unit="м",preset="1"),old[1].copy(unit="л",preset="5"),
            old[2].copy(choices="Медь|Белый",preset="Белый"),old[3].copy(format="Число",preset="12"),
            old[4],old[5],old[6].copy(hidden=true)).map {it.copy(version=2)}
        val values=listOf("0,001","20","Синий","123","29.02.2024","Нет","Архив")
        val attrs=old.mapIndexed {i,f->Attribute(v.id,f.key,values[i])}
        val latest=type.copy(version=2)
        val book=Catalog(measures,listOf(type,latest),old+next,listOf(v),attrs)
        val copy=CatalogFields(book,type.id).similar(v)
        check(copy.notices.size==4 && "g" !in copy.data)
        val resolved=book.template(latest).resolve(copy.data,measures)
        for(key in listOf("a","b","c","d")) check(resolved[key]=="")
        check(resolved["e"]=="29.02.2024" && resolved["f"]=="Нет")
        check(book.search("x","",mapOf("d" to "123"),"").isEmpty())
        check(book.search("x","123",emptyMap(),"").single()==v)
    }

    @Test fun similarCardRecalculatesWithNewFormulaAndKeepsValidChoice() {
        val t=ItemType("x",1,"Крепление","шт")
        val old=listOf(Property("x",1,"a",0,"Длина","Число","см"),
            Property("x",1,"b",1,"Запас","Число","см"),
            Property("x",1,"c",2,"Итог","Расчёт","см",left="a",right="b",operator="+"),
            Property("x",1,"d",3,"Цвет","Выбор",choices="Белый|Синий"))
        val next=old.map {it.copy(version=2,unit=if(it.unit=="см") "мм" else "")}.toMutableList()
        next[2]=next[2].copy(operator="−")
        next[3]=next[3].copy(choices="Белый|Зелёный")
        val latest=t.copy(version=2)
        val v=Variant("old","x",1,"Образец","","шт")
        val values=listOf("12","1,5","13,5","Белый")
        val book=Catalog(measures,listOf(t,latest),old+next,listOf(v),
            old.mapIndexed {i,f->Attribute(v.id,f.key,values[i])})
        val copy=CatalogFields(book,"x").similar(v)
        check("c" !in copy.data && copy.data["d"]=="Белый")
        check(book.template(latest).resolve(copy.data,measures)["c"]=="105")
        check(book.values[v.id]?.get("c")=="13,5")
    }

    @Test fun priceRatioRoundsOnlyFinalMoneyAndNeverFractionalInventory() {
        val piece=measures.first {it.symbol=="шт"}
        val box=Measure("коробка","Количество","100",0)
        val bulk=PriceUnits(piece,box)
        check(bulk.stockPrice("354")=="3,54")
        check(bulk.total(number("1"),"354")==354L)
        check(bulk.total(number("49"),"354")==17346L)
        check(bulk.total(number("150"),"354")==53100L)
        check(bulk.quantity("2")=="200" && bulk.quantity("0,5")==null)
        val third=PriceUnits(piece,box.copy(factor="3"))
        check(third.stockPrice("10")==null && third.total(number("2"),"10")==667L)
        check(PriceUnits(box,piece).quantity("1")==null)
        check(PriceUnits(box,piece).quantity("200")=="2")
        val kg=measures.first {it.symbol=="кг"}
        val g=measures.first {it.symbol=="г"}
        val grams=PriceUnits(g,kg)
        check(grams.stockPrice("295")=="0,295" && grams.quantity("1,5")=="1500")
        check(grams.total(number("0,5"),"295")==15L)
        check(PriceUnits(kg,g).quantity("0,01")==null)
        check(runCatching {PriceUnits(piece,kg)}.isFailure)
    }
}
