package br.com.tchello.pace;

import java.util.*;
import static br.com.tchello.pace.CounterTest.check;
import static br.com.tchello.pace.Pace.*;

class ProjectionTest {
    static final long ORIGIN = 1700017200L; // hourly fixture, independent of JVM timezone
    static final double[][] Q = {{1, 2, 4}, {3, 5, 9}, {6, 10, 15}};

    static Pace fixture(int days, long untilReset, double base) {
        Pace p = new Pace();
        for (int i = -days; i < 0; i++) {
            double u = 0;
            for (int k = 0; k < 288; k++) {
                long at = ORIGIN + i * DAY + k * 300;
                if (k == 12 || k == 60 || k == 110 || k == 230) u++;
                // Blocks spanning multiple days, with real breaks every week.
                long r = ORIGIN + (Math.floorDiv(i, 7) + 1) * WEEK;
                p.add(at, u + Math.floorMod(i, 7) * 4, r);
            }
        }
        long end = ORIGIN + 2400;
        for (long t = ORIGIN; t <= end; t += 300) p.add(t, base, end + untilReset);
        return p;
    }

    static void ordered(NavigableMap<Long, double[]> curve) {
        double[] prev = new double[3];
        for (double[] q : curve.values()) {
            for (int j = 0; j < 3; j++)
                check(Double.isFinite(q[j]) && q[j] >= prev[j] && (j == 0 || q[j] >= q[j-1]), "order");
            prev = q;
        }
    }

    private static Pace burst(int minute) {
        Pace p = new Pace();
        for (long d = -42; d < 0; d++) {
            long end = ORIGIN + (Math.floorDiv(d, 7) + 1) * WEEK;
            for (int k = 0; k < 96; k++)
                p.add(ORIGIN + d * DAY + k * 900, Math.floorMod(d, 7) + (k*15 >= minute ? 1 : 0), end);
        }
        p.add(ORIGIN, 95, ORIGIN + DAY);
        return p;
    }

    static void quarters() {
        Pace p = fixture(63, 48 * HOUR, 91);
        Projection full = Projection.make(p, Q);
        ordered(full.future);
        check(full.future.size() == 192 && full.future.lastKey() == p.reset, "48h density");
        long prior = p.t;
        for (long at : full.future.keySet()) {
            check(at - prior == 900, "quarter gap");
            prior = at;
        }
        int[] h = {6, 24, 48};
        for (int j=0; j<3; j++) check(Arrays.equals(full.future.get(p.t + h[j]*HOUR), Q[j]), "anchors");
        double[][] q = {{1,3,6}, null, null};
        Projection early = Projection.make(burst(15), q), late = Projection.make(burst(45), q);
        for (long at=ORIGIN+HOUR; at<=ORIGIN+DAY; at+=HOUR)
            check(early.future.containsKey(at) && Arrays.equals(early.future.get(at), late.future.get(at)), "hourly control");
        check(Arrays.equals(early.future.get(ORIGIN+900),q[0])
                && Arrays.equals(late.future.get(ORIGIN+900),new double[3]), "cosmetic interpolation");
        check(early.riskAt==ORIGIN+900 && late.riskAt==ORIGIN+2700, "risk must follow burst");
        Pace cold = fixture(0, DAY, 20);
        Projection sparse = Projection.make(cold,q);
        check(sparse.future.size()==1 && Arrays.equals(sparse.future.get(cold.t+6*HOUR),q[0])
                && sparse.usual.isEmpty() && sparse.riskAt==0, "unsupported hours stay empty");
        check(Projection.make(cold,null).future.isEmpty(), "no history or anchors");
    }

    static void earlyReset() {
        for (int change : new int[]{0, 1, 300, -300}) {
            Pace p = fixture(63, 4 * DAY + 1300, 91);
            long at = p.t + 300;
            double opening = change == 0 ? 3 : 91;
            p.add(at, opening, p.reset + change);
            check(p.cycleStart == at && p.context() == null, "restart recent input");
            Projection f = Projection.make(p, null);
            check(f.usual.firstKey() == at && f.usual.get(at) == p.left, "habit anchored after early reset");
            check(!f.future.isEmpty() && f.future.firstKey() > at, "intact analogues survive");
            for (int i = 1; i <= 24; i++) p.add(at + 900*i, opening + i*.25, p.reset);
            float[] x = p.context();
            check(x != null && Float.isNaN(x[329]), "crossing missing from Mini");
            for (int i = 330; i <= 335; i++) check(x[i] == 1f, "recent demand since restart");
            check(p.windows(p.t, 24 * HOUR, p.t, true).stream().noneMatch(w -> w.start < at && w.start + DAY >= at),
                    "no crossing day");
        }
    }

    public static void main(String[] args) {
        quarters();
        Pace p = fixture(63, 4 * DAY + 1300, 91);
        Projection f = Projection.make(p, Q);
        check(f.usual.firstKey() == p.cycleStart && f.usual.lastKey() == p.reset, "habit extent");
        check(f.future.lastKey() == p.reset && f.future.firstKey() > p.t, "future extent");
        check(f.riskAt == p.t + 18 * HOUR + 1800, "first upper crossing at last burst, not anchor: " + (f.riskAt - p.t));
        int[] h = {6, 24, 48};
        for (int i = 0; i < 3; i++) check(Arrays.equals(f.future.get(p.t + h[i] * HOUR), Q[i]), "anchor");
        check(f.future.get(p.t + HOUR)[1] > f.future.get(p.t + 2 * HOUR)[1] * .9, "burst shape");
        check(f.future.get(p.reset)[1] > 10, "continuation");
        Projection partialRisk = Projection.make(fixture(30, 3 * DAY, 94), Q);
        check(partialRisk.future.containsKey(partialRisk.riskAt)
                && partialRisk.future.get(partialRisk.riskAt)[2] >= 6, "risk on supported grid");
        ordered(f.future);
        check(f.usual.firstEntry().getValue() == 9, "measured opening balance");
        Pace revised = fixture(63, 4 * DAY + 1300, 91);
        revised.add(revised.t + 300, 94, revised.reset);
        Projection advanced = Projection.make(revised, Q);
        check(f.usual.entrySet().stream().filter(e -> e.getKey() != p.t)
                .allMatch(e -> e.getValue().equals(advanced.usual.get(e.getKey()))), "habit frozen after first balance");
        check(Projection.make(fixture(63, 4 * DAY + 1300, 13), Q).riskAt == 0, "safe");
        check(Projection.make(new Pace(), Q).future.isEmpty(), "empty");
        check(Projection.make(fixture(0, DAY, 20), null).future.isEmpty(), "cold start");
        Pace shortRun = fixture(30, 4100, 11);
        Projection shortF = Projection.make(shortRun, Q);
        check(shortF.future.lastKey() == shortRun.reset, "short reset");
        check(shortF.future.get(shortRun.reset)[1] == 1, "short reset ignores later anchors");
        check(shortF.future.size() == 5, "four quarters and exact partial endpoint");
        Projection bad = Projection.make(p, new double[][]{{4,3,5}, {1,Double.NaN,9}, {3}});
        ordered(bad.future);
        Projection mixed = Projection.make(p,new double[][]{{0,5,7},{0,2,3},{2,10,16}});
        ordered(mixed.future);

        check(p.context() == null, "no Mini across new cycle");
        for (int i = 0; i < 72; i++) p.add(p.t + 300, i == 71 ? 93 : 91, p.reset);
        float[] x = p.context();
        check(x != null && x[335] == 2 && x[334] == 0, "Mini sees latest partial clock hour");
        earlyReset();
        p.add(p.t + 901, 95, p.reset);
        check(p.context() == null, "outage invalidates context immediately");
        p.add(p.t + DAY, 35, p.t + WEEK);
        check(Projection.make(p, Q).usual.firstEntry().getValue() == 65, "no imaginary full balance after gap");
        p.add(p.t + 300, 36, p.t + 200);
        check(Projection.make(p, Q).future.isEmpty(), "no expired forecast");
        System.out.println("ProjectionTest OK");
    }
}