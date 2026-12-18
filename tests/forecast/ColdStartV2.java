package br.com.tchello.pace;
import static br.com.tchello.pace.Pace.*;
import java.util.*;
/** No fallback to a former user's curves, even if Day 0 begins mid-cycle. */
final class ColdStartV2 {
    static void need(boolean x,String note){if(!x)throw new AssertionError(note);}
    public static void main(String[] ignored){
        Pace p=new Pace(); long dawn=1800000000L, reset=dawn+2*DAY;
        need(p.context()==null && Projection.make(p,null).future.isEmpty(),"empty");
        p.add(dawn,62,reset);
        need(p.left==38 && p.begin==dawn && p.cycleStart==dawn,"opened mid-cycle");
        need(p.hourly.isEmpty() && p.forecast(6)==null && p.context()==null,"prior consumption");
        need(Projection.make(p,null).future.isEmpty(),"first reading");
        long firstMini=0,firstHistorical=0;int misses=0;
        for(int n=1;n<=24*12*19;n++){
            long at=dawn+n*300L;
            if(at>=reset)reset+=WEEK;
            if(n>=15*24*12&&n<15*24*12+12)continue;
            double used=n<2*24*12?62+n/36:(at-(reset-WEEK))/(2*HOUR);
            p.add(at,used,reset);
            if(n%12!=0)continue;
            float[] x=p.context();
            if(x!=null){
                int valid=0;need(x.length==336,"model shape");
                for(int i=0;i<x.length;i++)if(Float.isFinite(x[i])){valid++;need(x[i]>=0,"negative");}else need(i<330,"last six hours must be intact");
                need(valid>=96,"warmup");if(firstMini==0)firstMini=n/12;
            }
            if(p.forecast(24)!=null && firstHistorical==0)firstHistorical=n/12;
            if(at>=dawn+15*DAY+HOUR && at<dawn+15*DAY+7*HOUR){need(x==null,"hole treated as zero");misses++;}
        }
        need(firstMini>=96&&firstMini<=110 && firstHistorical>=120 && misses==6,"cold history thresholds");
        need(p.context()!=null&&p.forecast(24)!=null,"recovery");
        System.out.println("ColdStartV2 PASS: synthetic first Mini="+firstMini+"h first 24h personal="+firstHistorical+"h unavailable after gap="+misses+" checks");
    }
}
