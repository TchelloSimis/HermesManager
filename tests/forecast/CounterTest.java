package br.com.tchello.pace;

class CounterTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        Pace p = new Pace();
        p.add(3300, 8.2, 197000);
        p.add(3600, 8.2, 197000);
        p.add(3900, 8.2, 197000);
        check(p.begin == 3300, "repeated fractional readings");
        check(Double.isNaN(p.sum(1, 1)), "partial hour is not a completed zero");
        for (int t = 4200; t <= 7200; t += 300) p.add(t, 8.2, 197000);
        check(p.sum(1, 1) == 0, "measured idle");
        p.add(7500, 8.3, 197000);
        p.add(7800, 9, 801800);
        check(p.begin == 7800 && Double.isNaN(p.sum(2, 1)), "rising renewal");
        p.add(8100, 8, 801800);
        check(p.begin == 8100, "correction");
        p.add(9300, 10, 801800);
        check(p.begin == 9300, "gap");
        check(p.cycleStart == 7800 && p.breaks.size() == 3, "cycle vs segment");
        check(Math.abs(p.observed(2) - .1) < 1e-10, "retain partials, not crossings");
        check(Double.isNaN(p.observed(3)), "no pair is not zero");
        p.add(9600, 11, 801800);
        p.add(17000, 11, 801800);
        check(Double.isNaN(p.sum(2,1)), "outage tail");
        p.add(17300, 100, 801800);
        p.add(17600, 100, 801800);
        check(Double.isNaN(p.span(17300,17600)), "capped silence");
        for (double v : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1, 101}) {
            try { p.add(17900, v, 801800); throw new AssertionError("invalid usage"); }
            catch (IllegalArgumentException expected) { check(p.t == 17600, "unchanged state"); }
        }
        Pace day = new Pace();
        for (int i = 0; i <= 96; i++) day.add(10800 + i * 900, i, 300000);
        check(day.sum(3,24) == 96 && Double.isNaN(day.observed(27)), "São Paulo midnight");
        boundaries();
        System.out.println("CounterTest OK");
    }

    private static void boundaries() {
        final long t = 1_800_000_000L, r = t + Pace.DAY;
        Pace p = new Pace();
        p.add(t, 75, r);
        p.add(t+300, 80, r);
        p.add(t+600, 4, r);
        check(p.cycleStart == t+600 && p.begin == t+600 && p.left == 96, "early reset, same renewal");
        p.add(t+900, 82, r);
        check(Double.isNaN(p.span(t, t+900)), "rebound must not repair a crossing");
        check(p.span(t, t+300)==5 && p.span(t+600,t+900)==78, "retain both sides");
        p.add(t+1200, 81.75, r);
        check(p.cycleStart==t+600 && p.begin==t+1200 && p.left==18.25, "small correction");
        p.add(t+1500, 81.75, r);
        check(p.cycleStart==t+600 && p.span(t+1200,t+1500)==0, "indistinguishable from idle");
        p.add(t+1800, 81.75, r+17);
        check(p.cycleStart==t+1800 && Double.isNaN(p.span(t+1500,t+1800)), "same balance, changed timestamp");
        p.add(t+2100, 89, r+17+Pace.HOUR);
        check(p.cycleStart==t+2100 && Double.isNaN(p.span(t+1800,t+2100)), "positive crossing");
        p.add(t+3300, 90, p.reset);
        check(p.cycleStart==t+2100 && p.begin==t+3300, "gap only");
        p.add(t+3600, 100, p.reset);
        p.add(t+3900, 100, p.reset);
        check(p.cycleStart==t+2100 && Double.isNaN(p.span(t+3600,t+3900)), "capped silence");
        p.add(t+4200, 2, p.reset);
        check(p.cycleStart==t+4200 && p.left==98, "new balance after saturation");
        Pace rollover = new Pace();
        rollover.add(t, 18, t+300);
        rollover.add(t+300, 18, t+600);
        check(rollover.cycleStart==t+300 && Double.isNaN(rollover.span(t,t+300)), "expired prior renewal");
        Pace delayed = new Pace();
        delayed.add(t, 18, t+450);
        delayed.add(t+300, 19, t+450);
        delayed.add(t+600, 19, r);
        check(delayed.span(t, t+300)==1 && Double.isNaN(delayed.span(t, t+500)),
                "as-of lookup must not carry a reading past its deadline");
        delayed.add(t+900, 100, r);
        delayed.add(t+1200, 100, r);
        check(delayed.span(t+600,t+900)==81 && Double.isNaN(delayed.span(t+600,t+950)),
                "do not fill capped silence with zeros");
    }
}
