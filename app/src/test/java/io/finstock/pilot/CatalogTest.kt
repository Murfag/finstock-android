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
}
