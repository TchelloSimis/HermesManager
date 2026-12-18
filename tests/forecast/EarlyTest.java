package br.com.tchello.pace;

import java.util.*;
import static br.com.tchello.pace.CounterTest.check;
import static br.com.tchello.pace.Pace.*;

/** The only data source is a fresh post-cut counter at an arbitrary issue minute. */
final class EarlyTest {
    static final long CUT = 1800000441L;

    private static Pace run(int quarters, long remaining) {
        Pace p = new Pace();
        for (int i = 0; i <= quarters; i++)
            p.add(CUT + 900L*i, 17 + i/8.0, CUT + quarters*900L + remaining);
        return p;
    }

    private static void shortCurve(int quarters, int hours) {
        Pace p = run(quarters, 2*DAY);
        Projection f = Projection.make(p,null);
        check(f.future.size() == hours*4, "supported quarters after " + quarters);
        check(f.provisional==(hours>0) && !f.usualProvisional, "flags");
        check(p.context()==null && p.forecast(6)==null, "provisional evidence is not a model anchor");
        ProjectionTest.ordered(f.future);
        if (hours > 0) {
            check(("projection-v210:recent-"+hours+"h").equals(f.provisionalSource), "journal origin");
            check(f.future.firstKey()==p.t+900 && f.future.lastKey()==p.t+hours*HOUR, "support");
            check(f.future.lastEntry().getValue()[1]==hours*.5, "first balance not spend");
        }
    }

    public static void main(String[] args) {
        shortCurve(11,0); shortCurve(12,1); shortCurve(35,1); shortCurve(36,3);
        shortCurve(71,3); shortCurve(72,6);
        Pace p = run(12, 2*DAY);
        p.add(p.t+901, 21, p.reset);
        check(Projection.make(p,null).future.isEmpty(), "gap");
        for (int i=1;i<=12;i++) p.add(p.t+900, 21+i*.25, p.reset);
        check(!Projection.make(p,null).future.isEmpty(), "recovery");
        p.add(p.t+900, 23, p.reset);
        check(Projection.make(p,null).future.isEmpty(), "counter correction");
        p = run(12, 2*DAY);
        p.add(p.t+900, 19, p.t+WEEK);
        check(Projection.make(p,null).future.isEmpty(), "new cycle with rising usage");
        Pace idle = new Pace();
        for (int i=0;i<=72;i++) idle.add(CUT+i*900, 61, CUT+DAY);
        check(Projection.make(idle,null).future.isEmpty(), "no evidence of active use");
        idle.add(idle.t+900, 82, idle.reset);
        check(Projection.make(idle,null).future.isEmpty(), "one isolated jump");
        idle.add(idle.t+900, 100, idle.reset);
        check(Projection.make(idle,null).future.isEmpty(), "exhausted");
        for (long seconds : new long[]{-1,0,899,WEEK+1})
            check(Projection.make(run(12,seconds),null).future.isEmpty(), "invalid renewal");
        p=run(36, 4100);
        Projection shortEnd=Projection.make(p,null);
        check(shortEnd.future.lastKey()==p.reset && shortEnd.future.size()==5, "exact endpoint");
        check(shortEnd.future.lastEntry().getValue()[1]==.5, "as-of, not a split");
        p=run(191, DAY*2);
        check(Projection.make(p,null).usual.isEmpty(), "one day plus incomplete day");
        p=run(192, DAY*2);
        Projection f=Projection.make(p,null);
        check(f.provisional && f.usualProvisional, "independent provisional labels");
        check(f.usual.firstKey()==p.t && f.usual.firstEntry().getValue()==p.left, "actual anchor");
        check(f.usual.lastKey()==p.t+DAY && f.usual.lastEntry().getValue()==p.left-12, "one-day limit");
        Pace broken = new Pace();
        for(int i=0;i<=192;i++) if (i!=48) broken.add(CUT+i*900, i*.125, CUT+WEEK);
        check(Projection.make(broken,null).usual.isEmpty(), "no stitching across a hole");
        Pace clock = new Pace();
        for(int i=0;i<=192;i++) clock.add(CUT+i*900, 35+(i+90)/96, CUT+WEEK);
        Projection g=Projection.make(clock,null);
        check(g.usual.get(clock.t+HOUR)==clock.left && g.usual.get(clock.t+2*HOUR)==clock.left-1,
              "same local time and no future neighbour");
        Pace risk = new Pace();
        for (int i=0;i<=12;i++) risk.add(CUT+i*900, 96.5 + i*.25, CUT+DAY);
        Projection near=Projection.make(risk,null);
        check(near.riskAt==risk.t+1800 && near.future.lastEntry().getValue()[2]==1, "first uncapped crossing");
        double[][] mini={{.1,.2,.3},null,{4,5,6}};
        Projection strong=Projection.make(p,mini);
        check(!strong.provisional && strong.provisionalSource==null && strong.usualProvisional,
                "strong forecast independent of early habit");
        check(strong.future.size()==2 && Arrays.equals(strong.future.get(p.t+6*HOUR),mini[0])
                && Arrays.equals(strong.future.get(p.t+48*HOUR),mini[2]), "no filling between model anchors");
        Projection mature=Projection.make(ProjectionTest.fixture(30,DAY,50),ProjectionTest.Q);
        check(!mature.provisional && !mature.usualProvisional && mature.provisionalSource==null,
                "preserve frozen reference and mature route");
        // A lone gap cannot turn two partial days into a day, even next to renewal.
        check(Projection.make(run(191,900),null).usual.isEmpty(), "short reset still needs two days");
        Pace clipped=run(192,4100);
        check(Projection.make(clipped,null).usual.lastKey()==clipped.reset, "no habitual past reset");
        System.out.println("EarlyTest OK");
    }
}
