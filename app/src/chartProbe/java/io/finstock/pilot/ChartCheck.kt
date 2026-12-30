@file:Suppress("RestrictedApi")
package io.finstock.pilot

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import com.patrykandpatrick.vico.core.cartesian.*
import com.patrykandpatrick.vico.core.cartesian.data.*
import com.patrykandpatrick.vico.core.cartesian.layer.*
import com.patrykandpatrick.vico.core.common.Fill
import com.patrykandpatrick.vico.core.common.component.LineComponent
import kotlin.math.abs
import kotlin.system.measureNanoTime

// Trial ONLY. Vico core 2.0 internal measuring APIs are not an application contract.
object ChartCheck {
    @JvmStatic fun compare():String {
        val byMonth=(1..12).map {month->
            val day="2026-"+month.toString().padStart(2,'0')+"-01"
            listOf(Figure(day,"A",(month-6)*10000L,"a$month"),Figure(day,"B",5000L,"b$month"))
        }
        val bitmap=Bitmap.createBitmap(480,240,Bitmap.Config.ARGB_8888)
        val canvas=Canvas(bitmap)
        val color=Color.rgb(34,90,160)
        val paint=Paint().apply {this.color=color}
        val layer=ColumnCartesianLayer(ColumnCartesianLayer.ColumnProvider.series(LineComponent(Fill(color),30f)),
            columnCollectionSpacingDp=10f)
        val chart=CartesianChart(layer)
        val bounds=RectF(0f,0f,480f,240f)
        val padding=CartesianLayerPadding(scalableStartDp=5f,scalableEndDp=5f)
        fun frame(vico:Boolean,rows:List<List<Figure>>) {
            bitmap.eraseColor(Color.TRANSPARENT)
            val sums=rows.map {it.sumKnown()}
            if(vico) {
                val x=sums.indices.filter {sums[it]!=null}
                val model=CartesianChartModel(ColumnCartesianLayerModel.build {
                    series(x,x.map {requireNotNull(sums[it])})
                })
                val ranges=MutableCartesianChartRanges()
                chart.updateRanges(ranges,model)
                val measuring=MutableCartesianMeasuringContext(bounds,1f,true,{it},model,ranges,false,false,padding,null)
                val dimensions=MutableCartesianLayerDimensions()
                chart.prepare(measuring,dimensions)
                chart.draw(CartesianDrawingContext(measuring,canvas,dimensions,chart.layerBounds,0f,1f))
            } else {
                val max=sums.filterNotNull().maxOf {abs(it.toDouble())}.coerceAtLeast(1.0)
                for((i,n) in sums.withIndex()) if(n!=null) {
                    val h=(n/max*120).toFloat()
                    canvas.drawRect(5f+i*40,120f-maxOf(0f,h),35f+i*40,120f-minOf(0f,h),paint)
                }
            }
            // An unknown cost gets an explicit marker, never a zero-height bar.
            for(i in sums.indices) if(sums[i]==null) canvas.drawCircle(20f+40*i,120f,4f,paint)
        }
        try {
            for(v in listOf(false,true)) {
                frame(v,byMonth)
                for(i in byMonth.indices)
                    check((0 until 240).any {bitmap.getPixel(20+40*i,it)!=Color.TRANSPARENT}) {"Empty month $i, vico=$v"}
                val partial=byMonth.toMutableList()
                partial[5]=partial[5]+Figure("2026-06-02","C",null,"missing")
                frame(v,partial)
                val selected=partial[220/40]
                check(selected.last().document=="missing" && selected.sumKnown()==null && partial.flatten().sumKnown()==null)
                check(bitmap.getPixel(220,120)==color && bitmap.getPixel(220,115)==Color.TRANSPARENT)
            }
            repeat(20) {frame(true,byMonth);frame(false,byMonth)}
            fun sample(v:Boolean)=measureNanoTime {repeat(25) {frame(v,byMonth)}}/25000L
            val vico=mutableListOf<Long>()
            val native=mutableListOf<Long>()
            repeat(9) {i->
                if(i%2==0) {native+=sample(false);vico+=sample(true)}
                else {vico+=sample(true);native+=sample(false)}
            }
            return "canvas_us="+native.sorted()[4]+",vico_us="+vico.sorted()[4]
        } finally {bitmap.recycle()}
    }
}

class ChartInstrumentation:android.app.Instrumentation() {
    override fun onCreate(arguments:android.os.Bundle?) {
        super.onCreate(arguments)
        start()
    }
    override fun onStart() {
        val out=android.os.Bundle()
        try {
            out.putString("chart",ChartCheck.compare())
            finish(android.app.Activity.RESULT_OK,out)
        } catch(t:Throwable) {
            android.util.Log.e("ChartTrial","Render failure",t)
            finish(android.app.Activity.RESULT_CANCELED,out)
        }
    }
}
