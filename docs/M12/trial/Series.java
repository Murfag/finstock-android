import java.util.*;
import com.patrykandpatrick.vico.core.cartesian.data.ColumnCartesianLayerModel;
import com.patrykandpatrick.vico.core.cartesian.data.ColumnCartesianLayerModel.Entry;

public class Series {
    private static volatile Object sink;
    static long[] year(int i) {
        long[] y=new long[12];
        for(int month=0;month<12;month++) y[month]=(month-4)*100000L+i;
        return y;
    }
    static void run(int i, boolean vico) {
        var numbers=year(i);
        if(vico) {
            var entries=new ArrayList<Entry>();
            for(int j=0;j<12;j++) entries.add(new Entry((double)j,(double)numbers[j]));
            var model=new ColumnCartesianLayerModel(List.of(entries));
            if(model.getMinY()!=numbers[0] || model.getMaxY()!=numbers[11]) throw new AssertionError();
            sink=model;
        } else {
            var scale=0d;
            for(var n:numbers) scale=Math.max(scale,Math.abs((double)n));
            var bars=new float[12];
            for(int j=0;j<12;j++) bars[j]=(float)(numbers[j]/scale);
            if(bars[0]>=0 || bars[11]!=1f) throw new AssertionError();
            sink=bars;
        }
    }
    public static void main(String[] args) {
        for(int i=0;i<10000;i++) {run(i,true);run(i,false);}
        for(int r=0;r<5;r++) for(boolean b:new boolean[]{true,false}) {
            long start=System.nanoTime();
            for(int i=0;i<50000;i++) run(i,b);
            System.out.printf("%s %.0f ns/model%n",b?"Vico":"Canvas-input",(System.nanoTime()-start)/50000.0);
        }
    }
}
