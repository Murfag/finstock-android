package io.finstock.pilot

// Only an empty, isolated test database. Source is outside the application source set.
internal suspend fun stageExports(db:PilotDb,inspect:(Int,Snapshot)->Unit) {
    val cat=db.catalogDao()
    cat.seed()
    val stock=db.stockDao()
    stock.savePlace(Place("s","Цех"))
    for(id in listOf("material","label","short","long"))
        cat.createVariant(Variant(id,"pack",1,id,"","шт"),emptyMap())
    val day="2026-03-05"
    suspend fun receive(id:String,variant:String,price:Long)=
        stock.receive(id,variant,"s",day,"",START_STOCK,listOf(Intake("2",price))).single()
    receive("earlier","material",2000L)
    val chosen=receive("later","material",6000L)
    val tag=receive("tags","label",400L)
    val rules=listOf(Rule(role=STAGE,name="Подготовка"),
        Rule(role=INPUT,name="Основа",variant="material",unit="шт",formula="2"),
        Rule(role=INPUT,name="Этикетка",variant="label",unit="шт",formula="1"),
        Rule(role=OUTPUT,name="Первый",variant="short",unit="шт",formula="1"),
        Rule(role=OUTPUT,name="Второй",variant="long",unit="шт",formula="1"))
    db.recipeDao().save(ProcessPlan(Recipe("p",0,"Набор"),rules),stock.snapshot(cat.catalog()),"s","1",false)
    val batch=Production("b","p",1,"1","s","s")
    val work=Workshop(db)
    work.start(batch)
    // Two strips of 1.5 m each. The two cuts consume 2 m including allowances.
    val draft=Completion("mix","b",1,day,100,span="3")
    work.finish(batch,draft,listOf(Usage("mix",chosen,"2"),Usage("mix",tag,"1",1)),
        listOf(OutputPart("short","1","0.95","0.05",direct=50),OutputPart("long","1","0.98","0.02")))
    val stage=db.workshopDao().finished().single()
    check(stage.loss=="1" && stage.span=="3")
    db.workshopDao().record(WorkLog("time",batch.ref(),day,"Производство",30))
    db.workshopDao().record(WorkLog("call","Заказ 7",day,"Звонок",null,"Время уточнить"))
    db.workshopDao().record(WorkLog("future",batch.ref(),"2026-03-06","Проверка",60))
    val a=db.analytics()
    for((i,method) in methods.withIndex()) {
        val common=listOf(6000L,4000L,2000L)[i]
        val audit=a.stageAudit(stage,method,day)
        check(audit.includedWaste==listOf(2000L,1333L,667L)[i])
        check(audit.total==common+350L && audit.produced==audit.total)
        check(audit.outputs.map {it.cost}==listOf(common/2+100L,common/2+250L))
        val statement=statementRows(a,day,day,method)
        val log=statement.table("Журнал работ").rows
        check(log.size==2 && log.single {it[5]=="time"}[2]=="30" && log.single {it[5]=="call"}[2]==null)
        check(log.none {it[5]=="future"})
        inspect(i,statement)
        val costs=statement.table("Состав затрат этапа").rows
        check(costs.size==4 && costs.all {it[3]=="mix"})
        check(costs.any {it[1]!!.contains("Только для выпуска № 2") && it[2]=="2.00"})
        check(costs.sumOf {it[2]!!.toBigDecimal()}==(common+350L).toBigDecimal().movePointLeft(2))
        val summary=statement.table("Этапы производства").rows.single()
        check(summary[1]!!.contains("30 мин") && summary[2]==display(common+350L).replace(',','.'))
        check(statement.table("Выпуск").rows.size==2 && a.report(day,day,method).net==0L)
    }
    check(statementRows(a,"2026-03-06","2026-03-06",methods.first()).sheets.none {it.name=="Этапы производства"})
}
