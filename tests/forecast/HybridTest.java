package br.com.tchello.pace;

import java.util.Arrays;
import static br.com.tchello.pace.Pace.*;
import static br.com.tchello.pace.CounterTest.check;

final class HybridTest {
    public static void main(String[] args) {
        float[][] mini = {{3,4,5},{8,10,12},{14,16,18},{66,77,88}};
        int[] hours = Projection.horizons();
        check(Arrays.equals(hours,new int[]{6,24,48,72,96}), "weekly checkpoints");
        Pace p = ProjectionTest.fixture(63, 5*DAY+301, 10);
        double[][] raw = new double[3][];
        Projection f = Projection.weekly(p,mini,raw);
        for (int i=0;i<3;i++) {
            double[] history = p.forecast(hours[i]);
            for (int j=0;j<3;j++) check(raw[i][j]==(history[j]+mini[i][j])/2, "blend "+hours[i]);
            check(Arrays.equals(raw[i],f.future.get(p.t+hours[i]*HOUR)), "visible anchor");
        }
        ProjectionTest.ordered(f.future);
        check(f.future.lastKey()==p.reset,"partial last day");
        for (int h : new int[]{72,96}) {
            long at=p.t+h*HOUR;
            check(f.future.get(at)[1]==raw[2][1]+4*(h/24-2), "whole days after anchor");
            check(f.sources.get(at).contains(Projection.MINI) && f.sources.get(at).contains("dias-semelhantes"), "extension provenance");
        }
        Projection history = Projection.weekly(p,null,new double[3][]);
        check(history.future.lastKey()==p.reset && !history.sources.get(p.reset).contains(Projection.MINI), "history alone");
        Projection broken = Projection.weekly(p,new float[][]{null,{2,Float.NaN,4},{5,3,6}},raw);
        check(Arrays.equals(raw[1],p.forecast(24)) && !broken.sources.get(p.reset).contains(Projection.MINI), "invalid Mini");
        Pace cold = ProjectionTest.fixture(0,5*DAY,10);
        Projection sparse = Projection.weekly(cold,mini,raw);
        check(sparse.future.size()==3 && sparse.future.lastKey()==cold.t+48*HOUR, "no simulated ONNX or unsupported tail");
        check(raw[1][1]==10 && sparse.sources.get(cold.t+DAY).equals(Projection.MINI), "24 h Mini fallback");
        Pace near = ProjectionTest.fixture(63,72*HOUR-1,10);
        Projection cut = Projection.weekly(near,mini,raw);
        check(cut.future.lastKey()==near.reset && cut.sources.lastKey()==near.reset, "reset boundary");
        Pace early = ProjectionTest.fixture(63, DAY-1, 10);
        Projection limited = Projection.weekly(early,mini,raw);
        check(raw[1]==null && raw[2]==null && limited.future.lastKey()==early.reset, "no post-reset inputs");
        Projection descending = Projection.weekly(cold,new float[][]{{8,9,10},{1,2,3},{3,4,5}},raw);
        check(descending.sources.get(cold.t+DAY).contains("monotone"), "correction recorded");
        ProjectionTest.ordered(descending.future);
        Pace holes = new Pace();
        for (int d=-15; d<=0; d++) for (int m=0; m<=36; m++)
            holes.add(ProjectionTest.ORIGIN+d*DAY+m*900, m/10.0, ProjectionTest.ORIGIN+5*DAY);
        check(Projection.weekly(holes,mini,raw).future.lastKey()==holes.t+2*DAY,"no joining partial days");
        System.out.println("HybridTest OK");
    }
}
