package io.finstock.pilot

import androidx.room.*
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate

const val RUNNING="В работе"
const val PAUSED="Пауза"
const val FINISHED="Завершено"

@Entity(foreignKeys=[ForeignKey(Recipe::class,["id","version"],["recipe","version"])],
    indices=[Index("recipe","version")])
data class Production(@PrimaryKey val id:String,val recipe:String,val version:Int,val qty:String,
    val fromSite:String,val toSite:String,val orderRef:String="",val stage:Int=1,val state:String=RUNNING)

@Entity(primaryKeys=["batch","position"])
data class Target(val batch:String,val position:Int,val stage:Int,val role:String,val variant:String,
    val need:String,val unit:String,val base:String,val baseUnit:String)

@Entity(indices=[Index("batch","stage",unique=true)])
data class Completion(@PrimaryKey val id:String,val batch:String,val stage:Int,val day:String,
    val direct:Long=0,val note:String="",val span:String="",val estimated:Boolean=false,val loss:String="",
    val totalLoss:Boolean=false)

@Entity(primaryKeys=["action","item"])
data class Usage(val action:String,val item:String,val quantity:String,val directTo:Int=-1)
@Entity(primaryKeys=["action","position"])
data class YieldRow(val action:String,val position:Int,val item:String,val weight:String,val direct:Long,
    val length:String,val allowance:String,val timeShare:String)

@Entity(indices=[Index("reference"),Index("day")])
data class WorkLog(@PrimaryKey val id:String,val reference:String,val day:String,val activity:String,
    val minutes:Int?,val note:String="")
@Entity
data class HourGoal(@PrimaryKey val id:Int=1,val rate:Long?=null)

data class OutputPart(val variant:String,val quantity:String,val length:String="",val allowance:String="",
                      val weight:String="",val direct:Long=0,val timeShare:String="") {
    fun basis():BigDecimal {
        val qty=number(quantity)
        require(qty.signum()>0 && direct>=0)
        if(length.isNotBlank()) {
            require(number(length).signum()>0 && number(allowance.ifBlank {"0"}).signum()>=0)
            return qty*(number(length)+number(allowance.ifBlank {"0"}))
        }
        require(allowance.isBlank())
        return number(weight.ifBlank {quantity}).also { require(it.signum()>0) }
    }
}

fun splitFinal(total:Long,basis:List<BigDecimal>):List<Long> {
    require(total>=0 && basis.isNotEmpty() && basis.all {it.signum()>0})
    val sum=basis.reduce(BigDecimal::add)
    var left=total
    return basis.mapIndexed { i,b->
        if(i==basis.lastIndex) left else (b*total.toBigDecimal()).divide(sum,0,RoundingMode.DOWN).longValueExact().also {left-=it}
    }
}
fun workHours(minutes:BigDecimal,part:String,whole:String):BigDecimal {
    val q=number(part)
    val all=number(whole)
    require(q.signum()>=0 && q<=all && all.signum()>0)
    return (minutes*q).divide(all*60.toBigDecimal(),10,RoundingMode.HALF_UP)
}
fun earnedPerHour(profit:Long?,hours:BigDecimal?):Long? {
    if(profit==null || hours==null || hours.signum()<=0) return null
    return profit.toBigDecimal().divide(hours,0,RoundingMode.HALF_UP).longValueExact()
}

@Dao
abstract class WorkshopDao {
    @Query("SELECT * FROM Production ORDER BY rowid DESC") abstract suspend fun batches():List<Production>
    @Query("SELECT * FROM Target WHERE batch=:batch ORDER BY position") abstract suspend fun plan(batch:String):List<Target>
    @Query("SELECT * FROM Usage ORDER BY rowid") abstract suspend fun allUsage():List<Usage>
    @Query("SELECT * FROM Target ORDER BY batch,position") abstract suspend fun allTargets():List<Target>
    @Query("SELECT * FROM YieldRow ORDER BY action,position") abstract suspend fun allYields():List<YieldRow>
    @Query("SELECT * FROM Completion ORDER BY rowid") abstract suspend fun finished():List<Completion>
    @Query("SELECT * FROM Usage WHERE action=:action") abstract suspend fun used(action:String):List<Usage>
    @Query("SELECT * FROM YieldRow WHERE action=:action ORDER BY position") abstract suspend fun output(action:String):List<YieldRow>
    @Query("SELECT * FROM WorkLog ORDER BY day DESC,rowid DESC") abstract suspend fun times():List<WorkLog>
    @Query("SELECT * FROM HourGoal WHERE id=1") abstract suspend fun goal():HourGoal?
    @Insert abstract suspend fun add(batch:Production)
    @Insert abstract suspend fun addTargets(rows:List<Target>)
    @Update abstract suspend fun update(batch:Production)
    @Insert abstract suspend fun complete(stage:Completion)
    @Insert abstract suspend fun inputs(rows:List<Usage>)
    @Insert abstract suspend fun products(rows:List<YieldRow>)
    @Update abstract suspend fun reviseInputs(rows:List<Usage>)
    @Update abstract suspend fun reviseOutputs(rows:List<YieldRow>)
    @Update abstract suspend fun reviseMovements(rows:List<StockMove>)
    @Update abstract suspend fun reviseItems(rows:List<StockItem>)
    @Update abstract suspend fun reviseCompletion(stage:Completion)
    @Upsert abstract suspend fun rate(goal:HourGoal)
    @Insert protected abstract suspend fun addTime(log:WorkLog)
    @Transaction open suspend fun record(log:WorkLog) {
        require(log.activity.isNotBlank() && log.reference.isNotBlank() && LocalDate.parse(log.day).toString()==log.day)
        require(log.minutes==null || log.minutes in 1..1440)
        addTime(log)
    }
    @Transaction open suspend fun pause(old:Production) {
        check(old.state in listOf(RUNNING,PAUSED) && old==batches().first {it.id==old.id})
        update(old.copy(state=if(old.state==RUNNING) PAUSED else RUNNING))
    }
}

fun costsByOutput(total:Long,used:List<Usage>,events:List<StockMove>,basis:List<BigDecimal>,extra:List<Long>):List<Long?> {
    val byItem=events.associate {it.item to it.amount}
    require(byItem.size==events.size)
    return distributeCosts(total,used,byItem,basis,extra)
}

internal fun distributeCosts(total:Long,used:List<Usage>,charges:Map<String,Long?>,
                             basis:List<BigDecimal>,extra:List<Long>):List<Long?> {
    require(basis.size==extra.size && total>=0 && extra.all {it>=0})
    val direct=extra.toMutableList()
    var shared=total
    for(line in used) {
        val cost=charges.getValue(line.item) ?: return List(basis.size) {null}
        if(line.directTo<0) shared=Math.addExact(shared,cost)
        else direct[line.directTo]=Math.addExact(direct[line.directTo],cost)
    }
    return splitFinal(shared,basis).mapIndexed {i,value->Math.addExact(value,direct[i])}
}

// Use only the principal material. Packaging and other consumables have no
// bearing on cut length. Any missing reel measurement disables the suggestion.
internal fun mainSpan(target:Target,active:List<OnHand>,consumed:Map<String,String>):String? {
    if(target.baseUnit !in listOf("кг","м")) return null
    val selected=active.filter {it.item.variant==target.variant && it.item.id in consumed}
    if(selected.isEmpty()) return null
    return runCatching {
        var sum=BigDecimal.ZERO
        for(x in selected) {
            val value=number(consumed.getValue(x.item.id))
            require(value.signum()>0 && value<=x.quantity)
            if(target.baseUnit=="м") sum+=value
            else {
                val length=number(x.item.measured.ifBlank {x.item.estimated})
                val start=number(x.item.initial)
                require(length.signum()>0 && x.quantity<=start)
                fun remaining(kg:BigDecimal)=(kg*length).divide(start,8,RoundingMode.HALF_UP)
                sum+=remaining(x.quantity)-remaining(x.quantity-value)
            }
        }
        require(sum.signum()>0)
        sum.label()
    }.getOrNull()
}

internal data class CutSummary(val finished:String,val allowance:String,val waste:String)
internal fun summarizeCut(span:String,parts:List<OutputPart>):CutSummary {
    val finished=parts.fold(BigDecimal.ZERO) {s,p->s+number(p.quantity)*number(p.length)}
    val used=parts.fold(BigDecimal.ZERO) {s,p->s+p.basis()}
    return CutSummary(finished.label(),(used-finished).label(),lengthLoss(span,parts))
}

fun lengthLoss(span:String,out:List<OutputPart>):String {
    if(span.isBlank()) return ""
    val consumed=number(span)
    require(consumed.signum()>0 && out.all { it.length.isNotBlank() })
    val waste=consumed-out.fold(BigDecimal.ZERO) {sum,v->sum+v.basis()}
    require(waste.signum()>=0) {"Проверьте отрез, выход и остаток"}
    return waste.label()
}

class Workshop(val db:PilotDb) {
    private val dao=db.workshopDao()
    private val stock=db.stockDao()

    suspend fun start(batch:Production)=db.withTransaction {
        require(batch.stage==1 && batch.state==RUNNING && batch.version>0)
        val header=db.recipeDao().versions().single { it.id==batch.recipe && it.version==batch.version }
        val p=ProcessPlan(header,db.recipeDao().rules(header.id,header.version))
        val s=stock.snapshot(db.catalogDao().catalog())
        require(listOf(batch.fromSite,batch.toSite).all { site->s.places.any {it.id==site && !it.archived} })
        val target=p.evaluate(batch.qty,s,batch.fromSite).mapIndexed {i,r->
            Target(batch.id,i,r.stage,r.rule.role,r.rule.variant,r.need.label(),r.rule.unit,r.base.label(),r.baseUnit)
        }
        dao.add(batch)
        dao.addTargets(target)
    }

    suspend fun finish(batch:Production,c:Completion,inputs:List<Usage>,parts:List<OutputPart>,consumptionDay:String=c.day)=
        post(batch,c,inputs,parts,null,consumptionDay)

    internal suspend fun confirm(review:ProductionReview)=
        post(review.batch,review.record,review.inputs,review.parts,review,review.consumptionDay)

    private suspend fun post(batch:Production,c:Completion,inputs:List<Usage>,parts:List<OutputPart>,
                             checked:ProductionReview?,consumptionDay:String)=db.withTransaction {
        val previous=dao.finished().filter {it.batch==batch.id}
        if(previous.any {it.day>consumptionDay}) throw ProductionIssue("Дата расхода раньше завершения предыдущего этапа.")
        val actual=dao.batches().single {it.id==batch.id}
        require(actual==batch && batch.state==RUNNING)
        val plan=dao.plan(batch.id)
        val stage=plan.filter {it.stage==batch.stage}
        val snapshot=stock.snapshot(db.catalogDao().catalog())
        val current=reviewProduction(batch,c,inputs,parts,stage,snapshot,consumptionDay)
        if(checked!=null && checked!=current) throw ProductionIssue("Остатки или стоимость изменились. Откройте задание заново и проверьте расход.")
        dao.complete(current.record)
        dao.inputs(inputs)
        val events=mutableListOf<StockMove>()
        for((site,lines) in current.raw.groupBy {it.item.place}) {
            val action="use/"+c.id+"/"+site
            stock.issue(action,site,consumptionDay,USE,lines.associate {it.item.id to it.quantity},c.id)
            events+=stock.actionRows(action)
        }
        check(events.associate {it.item to it.amount}==current.raw.associate {it.item.id to it.cost})
        if(!c.totalLoss) {
            dao.products(parts.mapIndexed {i,part->
                val id=stock.receive("make/"+c.id+"/"+i,part.variant,batch.toSite,c.day,batch.id,"Выпуск",
                    listOf(Intake(part.quantity,current.output[i].cost,parameters=c.note)),c.id).single()
                YieldRow(c.id,i,id,part.basis().label(),part.direct,part.length,part.allowance,part.timeShare)
            })
        }
        val last=c.totalLoss || batch.stage==plan.maxOf {it.stage}
        dao.update(if(last) batch.copy(state=FINISHED) else batch.copy(stage=batch.stage+1))
    }

    // Completion order is topological. A stage can only consume existing items.
    suspend fun reprice()=db.withTransaction {
        for(c in dao.finished().filterNot {it.totalLoss}) {
            val out=dao.output(c.id)
            val events=stock.moves().filter {it.reference==c.id && it.reason==USE}
            val costs=costsByOutput(c.direct,dao.used(c.id),events,out.map {number(it.weight,12)},out.map {it.direct})
            out.forEachIndexed {i,p->stock.revalue(p.item,costs[i])}
        }
    }
}

fun Production.ref()="work/"+id+"/"+stage
fun Completion.ref()="work/"+batch+"/"+stage
data class ShopData(val batches:List<Production>,val stages:List<Completion>,val plans:List<Target>,
    val times:List<WorkLog>,val goal:Long?,val outputs:List<YieldRow>) {
    fun minutesByItem(stock:Stock,end:String="9999-12-31"):Map<String,BigDecimal> {
        val result=mutableMapOf<String,BigDecimal>()
        val items=stock.items.associateBy {it.id}
        val events=stock.moves.filter {it.reason==USE}.groupBy {it.reference}
        // Filter before carrying work through intermediate products and splitting between outputs.
        val logs=times.asSequence().filter {it.day<=end}.groupBy {it.reference}
        val made=outputs.groupBy {it.action}
        for(c in stages) {
            if(c.day>end) continue
            var minutes=logs[c.ref()].orEmpty().sumOf {it.minutes?.toLong() ?: 0L}.toBigDecimal()
            for(event in events[c.id].orEmpty()) {
                val inherited=result[event.item] ?: continue
                val q=number(event.before)-number(event.after)
                minutes+=(inherited*q).divide(number(items.getValue(event.item).initial),12,RoundingMode.HALF_UP)
            }
            val group=made[c.id].orEmpty()
            val weights=group.map { number(it.timeShare.ifBlank {it.weight},12) }
            val total=weights.fold(BigDecimal.ZERO,BigDecimal::add)
            group.forEachIndexed {i,r->result[r.item]=(minutes*weights[i]).divide(total,12,RoundingMode.HALF_UP)}
        }
        return result
    }
}
suspend fun WorkshopDao.data():ShopData {
    val batches=batches()
    val stages=finished()
    val targets=allTargets().groupBy {it.batch}
    val yields=allYields().groupBy {it.action}
    return ShopData(batches,stages,batches.flatMap {targets[it.id].orEmpty()},times(),goal()?.rate,
        stages.flatMap {yields[it.id].orEmpty()})
}
