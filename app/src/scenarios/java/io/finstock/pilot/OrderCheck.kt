package io.finstock.pilot

// Shared only by the disposable API 34 device and in-memory Room tests.
suspend fun seedOrder(db:PilotDb,day:String) {
    val catalog=db.catalogDao()
    val stock=db.stockDao()
    catalog.seed()
    catalog.createVariant(Variant("kit","pack",1,"Набор","99","шт"),emptyMap())
    catalog.createVariant(Variant("part","cap",1,"Деталь","5","шт"),emptyMap())
    stock.savePlace(Place("site","Цех"))
    stock.receive("ready","kit","site",day,"",START_STOCK,listOf(Intake("4",800)))
    stock.receive("parts","part","site",day,"",START_STOCK,listOf(Intake("50",5000)))
    val plan=ProcessPlan(Recipe("kit",0,"Сборка набора"),listOf(
        Rule(role=STAGE,name="Сборка"),
        Rule(role=INPUT,name="Деталь",unit="шт",variant="part",formula="2"),
        Rule(role=OUTPUT,name="Набор",unit="шт",variant="kit",formula="1")))
    db.recipeDao().save(plan,stock.snapshot(catalog.catalog()),"site","1",false)
    db.tradeDao().saveParty(Party("client","Покупатель",city="Город",supplier=false,customer=true))
    Sales(db).order(CustomerOrder("ORD001","client",day,"","Комплекты"),
        listOf(Ordered("ORD001","kit","20","99","шт"),Ordered("ORD001","part","2","5","шт")))
}

suspend fun finishOrder(db:PilotDb,b:Production,day:String) {
    val service=Sales(db)
    val rows=db.salesState().stock.active()
    val kits=rows.single {it.item.variant=="kit"}.item.id
    val parts=rows.single {it.item.variant=="part"}.item.id
    val one=Deal("one","client",day,orderId="ORD001")
    val two=one.copy(id="two")
    val start=db.journal().ledger().balances.getValue("card")
    service.create(one,listOf(Sold("one","kit","4","99","шт"),Sold("one","part","2","5","шт")))
    service.deliver(Handover("ship1","one",day,"site"),mapOf(kits to "4",parts to "2"))
    val partial=db.salesState()
    check(partial.data.ordered.associate {it.variant to partial.outstanding(it).label()}==mapOf("kit" to "16","part" to "0"))
    check(partial.result(one).due==40600L)
    check(runCatching {
        service.create(one.copy(id="more"),listOf(Sold("more","part","1","5","шт")))
    }.isFailure)
    db.workshopDao().pause(b)
    Workshop(db).finish(b.copy(state=RUNNING),Completion("build16",b.id,1,day),
        listOf(Usage("build16",parts,"32")),listOf(OutputPart("kit","16")))
    val made=db.salesState().stock.active().single {it.item.variant=="kit"}
    check(made.remainingCost==3200L)
    service.create(two,listOf(Sold("two","kit","16","99","шт")))
    service.deliver(Handover("ship2","two",day,"site"),mapOf(made.item.id to "16"))
    service.receipt("client",SettlementInput("",day,50600L,"card"),mapOf("one" to 40600L,"two" to 10000L))
    val interim=db.salesState()
    check(interim.result(one).earned==39600L && interim.result(two).earned==null)
    check(interim.result(two).due==148400L)
    service.receipt("client",SettlementInput("",day,148400L,"card"),mapOf("two" to 148400L))
    val final=db.salesState()
    check(final.data.deals.size==2 && final.data.ordered.all {final.outstanding(it).signum()==0})
    check(final.data.lines.all {final.pending(it).signum()==0})
    check(final.result(two).earned==155200L && final.result(two).due==0L)
    check(final.trade.book.balances.getValue("card")==start+199000L)
    check(final.stock.active().single().quantity.label()=="16")
    check(final.stock.active().single().remainingCost==1600L)
    check(db.inspect(Exchange.read(Exchange.write(db.exportAll()))).same)
}
