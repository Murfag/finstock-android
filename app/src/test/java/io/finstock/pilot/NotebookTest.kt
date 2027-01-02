package io.finstock.pilot

import org.junit.Test

class NotebookTest {
    @Test fun sizeUsageKeepsUnknownOutputsAndDecimalWidthsSeparate() {
        val raw="20.08\n9,5см45мк\n2кг(10шт.30см;5шт.40см)\n9.50см45мк 1кг(4шт.25см)\n"+
            "0,7кг+0,7кг\n9,5см40мк 2кг\n12см45мк 1кг(2шт.25см)\n21.08\n3кг\n01.09\n9,5см45мк 2кг"
        val rows=notebook(raw,2026).map {row->
            val type=if(row.line in setOf(5,6,11)) MASS_ARCHIVE else row.type
            SourceRow("note-test",row.line,row.day,type,row.raw,row.issue)
        }
        val usage=filmUsage(rows)
        check(usage.size==4)
        check(usage.map {it.size?.width}==listOf("9,5","9,5","12","9,5"))
        check(usage.first().size?.gauge=="40" && usage.first().pieces==null)
        val combined=usage[1]
        check(combined.month=="2026-08" && combined.rows.map {it.line}==listOf(3,4,5))
        check(combined.knownKg.label()=="3" && combined.unknownKg.label()=="1,4" && combined.total.label()=="4,4")
        check(combined.pieces==19L && combined.metres?.label()=="6" && combined.missingRolls==2)
        check(usage.last().month=="2026-09" && usage.last().missingRolls==1)
        check(usage.last().pieces==null && usage.last().metres==null)
        check(usage.sumOf {it.total}.label()=="9,4")
    }

    @Test fun sizeUsageDoesNotGuessMissingDimensionsOrReadPrivateNotesAsSizes() {
        val a=SourceRow("note-A",1,"2026-01-01",ARCHIVE,"5кг(5шт.25см)","Личная запись")
        val b=a.copy(line=2,type=MASS_ARCHIVE,raw="1кг",note="Личная запись · 99см80мк")
        val c=a.copy(line=3,raw="4кг(6шт.20см)",note="13см45мк · Сверено")
        val all=listOf(c,b,a,a.copy(type=REVIEW),b.copy(source="pm-B"),c.copy(type=GUIDE))
        val grouped=filmUsage(all)
        check(grouped.size==2 && grouped.first().size==MaterialSize("13","45"))
        check(grouped.last().size==null && grouped.last().total.label()=="6")
        check(grouped.last().pieces==5L && grouped.last().missingRolls==1)
        val lines=notebookOutputSheets(all)
        check(lines.none {"Личная запись" in it.rows.toString() || "99см" in it.rows.toString()})
        check(lines.single {it.name=="Выпуск неизвестен"}.rows.single().takeLast(2)==listOf(null,null))
    }

    @Test fun readingBindsDaySourceLineDimensionsAndIndividualRolls() {
        fun sample(source:String="note-demo",date:String="03.05",size:String="15см45мк",kg:String="2кг+3кг")=
            notebook(date+"\n"+size+"\n"+kg,2026).last().reading(source,"2026-05-03")
        val initial=requireNotNull(sample())
        check(initial==sample(size="15.0см 45,0мкм",kg="2,0кг+3.00кг"))
        check(initial.label()=="03.05.2026 · 15 см · 45 мкм · 2 + 3 кг")
        check(initial!=sample(source="note-other") && initial!=initial.copy(line=2))
        check(initial!=sample(date="02.05") && sample(date="04.05")==null)
        check(initial!=sample(size="16см45мк") && initial!=sample(size="15см55мк"))
        check(initial!=sample(kg="3кг+2кг") && initial!=sample(kg="5кг"))
        check(sample(kg="2кг+3")==null && sample(kg="2кг(5шт.20см)")==null)
    }

    @Test fun ignoredHeadingsCannotPassTheirValuesToLaterRows() {
        val stock="ПНД\nПВД\n13см40мк 210р/кг 3кг\nПВД 18см60мк 240р/кг 6кг"
        val items=notebook(stock,null,setOf(2))
        check(items[2].type==REVIEW && items[2].rolls.isEmpty())
        check(items.last().type==PRESENT && items.last().product=="ПВД")
        val raw="14.05\n15см40мк\n1кг(10шт.20см)\n15.05\n12см50мк\n2кг(5шт.30см)\n16.05\n10см50мк 3кг(3шт.25см)"
        val date=notebook(raw,2026,setOf(4))
        check(date[2].type==ARCHIVE && date[5].type==REVIEW && date[5].day.isEmpty())
        check(date.last().day=="2026-05-16" && date.last().type==ARCHIVE)
        val size=notebook(raw,2026,setOf(2))
        check(size[2].type==REVIEW && size[2].product.isEmpty() && size[5].type==ARCHIVE)
    }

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

    @Test fun separateReelsAndDoNotCarryDimensionsAcrossDates() {
        val data=notebook("""19.09
32см75мк 5кг+5кг+4,7кг
5кг (80шт.50см)
20.09
5кг (70шт.50см)
32см75мк 6кг (30шт.40см) ост.1кг
32см75мк 7кг (30шт.40см)""",2026)
        check(data[1].type==REVIEW && "3 экз." in data[1].issue && "14,7 кг" in data[1].issue)
        check(data[2].type==ARCHIVE && data[4].type==REVIEW && data[5].type==REVIEW)
        check(data[6].type==ARCHIVE && data.all {it.rolls.isEmpty()})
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

    @Test fun malformedArchiveBoundariesDoNotInheritDatesOrDimensions() {
        val run="12см70мк 3кг (40шт.25см)"
        for(date in listOf("08.09.26","8.9.","09-09-2026","09/09","2026-09-09","8.9.0000","31.02.2026")) {
            val rows=notebook("07.09\n$run\n$date\n$run\n10.09\n$run",2026)
            check(rows[1].type==ARCHIVE && rows[1].day=="2026-09-07")
            check(rows[2].type==REVIEW && rows[3].type==REVIEW && rows[3].day.isEmpty())
            check(rows[5].type==ARCHIVE && rows[5].day=="2026-09-10")
        }
        for(bad in listOf("0см70мк","12см0мк","-12см70мк")) {
            val rows=notebook("07.09\n$run\n$bad\n3кг(40шт.25см)\n$run",2026)
            check(rows[2].type==REVIEW && rows[3].type==REVIEW && rows[4].type==ARCHIVE)
        }
    }

    @Test fun requireLeadingZeroForRollWeightsAndWidth() {
        val header="ПВД белая\n"
        val row="17см 60мк 240р/кг "
        for(value in listOf(".5кг",",5кг","3кг; .5кг","3кг: ,5кг","3кг(55м).5кг","3кг; .5кг; 3кг")) {
            val item=notebook(header+row+value,null).last()
            check(item.type==REVIEW && item.rolls.isEmpty() && "0,5 кг" in item.issue)
        }
        for(width in listOf(".5",",5")) {
            val item=notebook("ПВД "+width+"см 60мк 240р/кг 8кг",null).single()
            check(item.type==REVIEW && item.rolls.isEmpty())
        }
        for(value in listOf("0,5кг;0.5кг.","0.5кг(40м)0,5кг(39м)","0,5кг,0.5кг","0,5кг:0,5кг")) {
            val item=notebook(header+row+value,null).last()
            check(item.type==PRESENT && item.rolls.size==2 && item.total()=="1")
        }
    }

    @Test fun missingLeadingZeroInHistoryNeverInflatesConsumption() {
        val prefix="18.06\n17см 60мк\n"
        val suffix="кг (24шт.30см)"
        for(value in listOf(".5",",5","+.5","+,5")) {
            val row=notebook(prefix+value+suffix,2026).last()
            check(row.type==REVIEW && row.rolls.isEmpty())
            check(recordedRun(SourceRow("note-test",3,row.day,ARCHIVE,row.raw))==null)
        }
        for(value in listOf("0.5","0,5","+0.5")) {
            val row=notebook(prefix+value+suffix,2026).last()
            check(row.type==ARCHIVE && "0,5 кг" in row.issue && "24 шт" in row.issue)
        }
    }

    @Test fun offerTwoReadingsForOneSpacedWeightOnly() {
        val header="ПВД белая\n"
        val prefix="[X] 17см 60мк 240р/кг "
        fun options(line:String):List<UsageChoice> {
            val row=notebook(header+line,null).last()
            check(row.type==REVIEW && row.rolls.isEmpty())
            return rollWeightChoices(SourceRow("note-test",2,row.day,row.type,line,row.issue),line)
        }
        for(space in listOf(" ","  ","\u00a0","\u202f")) {
            val raw=prefix+"3,2кг(120м)3.2кг(115м);12"+space+"5кг:3,2кг;"
            val choices=options(raw)
            check(choices.size==2 && "22,1 кг" in choices.first().caption && "26,6 кг" in choices.last().caption)
            val rows=choices.map {notebook(header+it.corrected,null).last()}
            check(rows.all {it.type==PRESENT && it.price=="240"})
            check(rows[0].rolls.map {it.kg}==listOf("3,2","3.2","12,5","3,2"))
            check(rows[1].rolls.map {it.kg}==listOf("3,2","3.2","12","5","3,2"))
            check(rows.all {it.rolls.take(2).map {r->r.metres}==listOf("120","115")})
        }
        for(rest in listOf("12 5кг(80м)","12 5кг; 4 5кг","12 5кг; .5кг","12 5кг; -1кг",
            "0 5кг","12 0кг","12 12345кг","12 5кг остаток","2 4 5кг","12 5кг; ещё на складе"))
            check(options(prefix+rest).isEmpty()) {rest}
        check(options("Рукав 17см 60мк 240р/кг 12 5кг").isEmpty())
        check(options("ПНД и ПВД 17см 60мк 240р/кг 12 5кг").isEmpty())
    }

    @Test fun brokenWidthsAndMaterialsNeverMoveStockUnderAnotherHeading() {
        val rest="см60мк 240р/кг 5кг"
        for(prefix in listOf("ПНД 1 7","ПВД 1.2.7","ПВД . 7","ПВД -7","ПНД −7","ПВД 5кг 7","неПНД 7")) {
            val row=notebook(prefix+rest,null).single()
            check(row.type==REVIEW && row.rolls.isEmpty()) {prefix}
        }
        val rows=notebook("ПВД\n17$rest\nПНД 2\n17$rest\nПНД\n17,5$rest",null)
        check(rows[1].type==PRESENT && rows[3].type==REVIEW)
        check(rows.last().product=="ПНД" && rows.last().width=="17,5" && rows.last().type==PRESENT)
    }

    @Test fun yearlessBlocksNeverOverwriteExplicitEditedOrIgnoredDates() {
        val source="30.12\n31.12\n1.1\n1.1\n02.01.2025\n03.01\n04.01\n05.01\n06.01\n07.01\n31.02\n29.02"
        val rows=notebook(source,null).map {SourceRow("note-test",it.line,it.day,it.type,it.raw,it.issue)}
        val groups=notebookDates(rows,mapOf(7 to "04.01.2025"),setOf(9))
        check(groups.map {g->g.headings.map {it.line}}==listOf(listOf(1,2),listOf(3,4),listOf(6),listOf(8),listOf(10),listOf(12)))
        check(groups[0].untilLine==3 && groups[1].untilLine==5)
        check(groups[1].corrected(2025,"2025-01-01")==mapOf(3 to "01.01.2025",4 to "01.01.2025"))
        check(runCatching {groups[0].corrected(2025,"2025-12-30")}.isFailure)
        check(runCatching {groups[0].corrected(1899,"2025-12-31")}.isFailure)
        check(runCatching {groups.last().corrected(2025,"2025-12-31")}.isFailure)
        check(groups.last().corrected(2024,"2024-02-29")==mapOf(12 to "29.02.2024"))
    }

    @Test fun partialKilogramListRequiresAnEditBeforeConsumptionReview() {
        val raw="02.03\n11,5см 65мк 2,5кг + 2.5 + 1"
        val line=notebook(raw,2026).last()
        check(line.type==REVIEW && line.reading("note-a","2026-04-01")==null)
        val row=SourceRow("note-a",2,line.day,line.type,line.raw,line.issue)
        val proposal=requireNotNull(rollReview(row,row.raw)).choices.single()
        check(proposal.corrected=="11,5см 65мк 2,5 кг + 2.5 кг + 1 кг")
        check("3 рул." in proposal.caption && "6 кг" in proposal.caption)
        val fixed=notebook("02.03\n"+proposal.corrected,2026).last()
        val reading=requireNotNull(fixed.reading(row.source,"2026-04-01"))
        check(fixed.type==REVIEW && reading.weights==listOf("2,5","2,5","1"))
        check(reading.width=="11,5" && reading.gauge=="65")
        check(rollReview(row,proposal.corrected)==null)
    }

    @Test fun missingUnitsAreNeverInferredFromCountsDatesOrScrap() {
        fun choice(value:String,header:String="10.06\n15см45мк\n"):RollReview? {
            val line=notebook(header+value,2026).last()
            return rollReview(SourceRow("note-a",line.line,line.day,line.type,line.raw,line.issue),line.raw)
        }
        val good=choice("1 + 0.25КГ + 1")
        check(good?.choices?.single()?.corrected=="1 кг + 0.25 кг + 1 кг")
        for(bad in listOf("2+3","2кг+3кг","2кг+0","1кг+.25","1кг+2.12345","1кг+2 4",
            "1кг+2шт","1кг+3м","1кг+3р","1кг+2(15шт.35см)","1кг+2 остаток",
            "1кг++3","1кг+","1кг+-3","1кг+2+3кг; склад","1кг+02.03.2026")) check(choice(bad)==null)
        check(choice("1кг+2","10.06\n")==null)
        check(choice("1кг+2","31.02\n15см45мк\n")==null)
        check(choice("2кг+"+"1+".repeat(1500)+"1")==null)
    }

    @Test fun incompleteSizeHeaderStopsPreviousDimensionsUntilCorrected() {
        // cleanNote accepts a Latin c before the Cyrillic unit letter.
        val normalized=notebook("04.06\n14см45мк\n21cм45мк\n4кг(10шт.20см)",2026)
        check(normalized.last().type==ARCHIVE && normalized.last().product=="21см45мк")
        for(bad in listOf("16см","17см8Омк","21cm45мк","12см 40мк 25см 80мк","55мк","0см30мк")) {
            val raw="04.06\n14см45мк\n$bad\n4кг (27шт.20см)\n1кг+2кг\n12см40мк\n4кг(25шт.25см)\n3кг(5шт.25см)"
            val rows=notebook(raw,2026)
            check(rows.subList(2,5).all {it.type==REVIEW && it.product.isEmpty()})
            check(rows.last().type==ARCHIVE && rows.last().product=="12см40мк")
            check(rows[4].reading("note-a","2026-06-05")==null)
        }
    }

    @Test fun shiftHeadingsNeverMoveRunsToThePreviousDay() {
        val run="14см60мк 2кг(50шт.30см)"
        for(mark in listOf("08 . 09","8.9 17:30","08.09.2026 03:02:01","8.09. 2026",
            "09.09.2026 г.","2026.09.08","Дата: 08/09/2026","08.09 — смена 2",
            "08.09 (смена №1)","08.09:","08.\u00a009.\u202f2026")) {
            val rows=notebook("07.09\n$run\n$mark\n3кг(60шт.30см)\n$run\n10.09\n$run",2026)
            check(rows.size==7 && rows[1].type==ARCHIVE)
            check(rows[2].raw==mark && rows[2].type==REVIEW && rows[2].day.isEmpty()) {mark}
            check(rows[3].product.isEmpty() && rows.subList(3,5).all {it.day.isEmpty() && it.type==REVIEW}) {mark}
            check(rows.last().day=="2026-09-10" && rows.last().type==ARCHIVE)
        }
    }

    @Test fun decimalWeightsAndWidthsKeepTheCurrentDate() {
        val raw="01.09\n12.5см60мк\n3.25 кг (10шт.20см)\n4.5кг+2.75кг\n1.2кг(15шт.25см)"
        val rows=notebook(raw,2026)
        check(rows.all {it.day=="2026-09-01"})
        check(rows[2].type==ARCHIVE && rows[4].type==ARCHIVE)
        check(rows[3].reading("note-test","2026-12-01")?.weights==listOf("4,5","2,75"))
        check(materialSize(rows.last().product)==MaterialSize("12,5","60"))
        // A note before the first calendar date must not invalidate an
        // existing multi-site receipt when an older backup is reopened.
        val prior="ПВД прозрачная\n08.09 12:00\n14см60мк 320р/кг 3кг;4кг"
        check(notebook(prior,null).last().rolls.size==2)
    }

    @Test fun yearSelectionStopsBeforeAmbiguousEditedAndIgnoredDates() {
        val raw="01.09\n02.09\n03.09 08:15\n04.09\n05.09\n06.09.2026 г.\n07.09\n08.09"
        val rows=notebook(raw,null).map {SourceRow("note-test",it.line,it.day,it.type,it.raw,it.issue)}
        val groups=notebookDates(rows,mapOf(6 to "проверить дату"),setOf(3))
        check(groups.map {it.untilLine}==listOf(3,6,9))
        check(groups.map {it.corrected(2026,"2026-12-01").keys}==listOf(setOf(1,2),setOf(4,5),setOf(7,8)))
    }

    @Test fun damagedCountsDoNotBecomeWholeBags() {
        for(output in listOf("(.5шт.25см)","(,5шт.25см)","(10шт.20см; ,5шт.30см)",
            "(10шт.20см)(.5шт.30см)","(10шт.20см; . 5шт.30см)")) {
            val row=notebook("15.05\n16см45мк 3кг "+output,2026).last()
            check(row.type==REVIEW && row.day=="2026-05-15") {output}
            val old=SourceRow("note-test",2,row.day,ARCHIVE,row.raw)
            check(recordedRun(old)==null && "не разобрано 1" in historyTotals(listOf(old)).single())
            val tail=old.copy(type=REVIEW,note="Сверьте расход и остаток отдельно")
            check(remainderChoices(tail,"3кг "+output+" ост.1кг").isEmpty())
        }
    }

    @Test fun completeOutputsKeepCommasAndFractionalLengths() {
        for(text in listOf("3кг (10шт.20,5см,5шт.30см)","3кг (10шт.20.5см)(5шт.30см)",
            "3кг, 10шт.20,5см, 5шт.30см","3кг(10шт.20,5см5шт.30см)")) {
            val row=notebook("15.05\n16см45мк\n"+text,2026).last()
            check(row.type==ARCHIVE && "15 шт" in row.issue && "3,55 м" in row.issue) {text}
        }
    }

    @Test fun correctedOutputKeepsOrClearsDimensionsAtItsOwnBoundary() {
        val raw="15.05\n14см45мк\n1кг(4шт.30см)\n2кг(10шт.25см)\n3кг(5шт.25см)"
        val changed=mapOf(3 to "1кг(1шт.30см)",4 to "16см70мк 2кг(3шт.25см)")
        val rows=notebook(raw,2026,editedSources=changed)
        check(rows[2].type==ARCHIVE && rows[2].product=="14см45мк")
        check(rows.takeLast(2).all {it.type==REVIEW && it.product.isBlank()})
        val fixed=notebook(raw.replace("2кг","18см60мк 2кг"),2026,editedSources=changed)
        check(fixed.takeLast(2).all {it.type==ARCHIVE && it.product=="18см60мк"})
    }
}
