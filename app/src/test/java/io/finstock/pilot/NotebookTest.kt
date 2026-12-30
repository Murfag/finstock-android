package io.finstock.pilot

import org.junit.Test

class NotebookTest {
    @Test fun datedArchiveWithMultipleOutputs() {
        val notes=notebook("""19.09
32см 75мк
11,25кг(111шт.50см; 333шт.40см)
7кг (100шт.35см)(100шт.20см)
4кг (100шт.20см99шт.30см)
1,2кг (30шт.30см) 5,6кг остаток
3кг(-42шт.45см)
5кг+5кг
ПВД 20см 50мк отрез 400мм
5кг(125шт.35см)""",2026)
        check(notes.none {it.type==PRESENT || it.rolls.isNotEmpty()})
        check(notes.count {it.type==ARCHIVE}==3)
        check(notes.count {it.type==REVIEW}==4)
        val a=notes[2]
        check(a.day=="2026-09-19" && "444 шт" in a.issue && "188,7 м" in a.issue)
        check("55 м" in notes[3].issue && "199 шт" in notes[4].issue)
        check(notes[8].type==GUIDE && notes[9].type==REVIEW)
    }

    @Test fun neverGuessPricesDatesOrWeights() {
        val rows=notebook("""ПВД Белая
21см 80мк 265р/кг 4.1кг(340м)4,2кг(330м)
21см 80мк 2кг 265р/кг 4.1кг
21см 80мк 265р/кг 3.2.1кг
21см 80мк 265р/кг 3кг; 4 2кг
21см 80мк 265р/кг 3кг; -2кг
21см 80мк 265р/кг 4.1кг;4.1кг
22.12
21см 80мк 2кг(90шт.20см)""",null)
        check(rows[1].total()=="8,3" && rows[6].total()=="8,2")
        check(rows.count {it.type==PRESENT}==2)
        check(rows.count {it.type==REVIEW}==6)
    }
    @Test fun bagsRequireAnExplicitMaterialAndPricePerPiece() {
        val notes=notebook("""ПНД прозрачная
[ ] Пакет
[X] 13см*37см 65мк-135

шт.3.74р.
ПВД 18см х 30см 45мк - 300шт. 4,75р
Пакеты ПНД
18см×30см 45мк 55шт.4р/шт
18см×30см 45мк 0шт.4р/шт
18см×30см 45мк 1,5шт.4р/шт
18см×30см 45мк 10шт.4р/кг
18см×30см 45мк 15шт.4р скидка""",null)
        val a=notes.single {it.line==3}
        check(a.type==REVIEW && a.issue.startsWith(BAG_REVIEW))
        check(a.bag==BagInput("37","135","",5) && a.price=="3.74")
        check(notes.single {it.line==5}.type==GUIDE)
        check(notes.filter {it.type==PRESENT}.map {it.bag?.material}==listOf("ПВД","ПНД"))
        check(notes.filter {it.line>=9}.all {it.type==REVIEW})
    }
}
