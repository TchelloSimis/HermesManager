package br.com.tchello.pace;

class CounterTest {
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    public static void main(String[] args) {
        Pace p = new Pace();
        p.add(3300, 8.2, 200000);
        p.add(3600, 8.2, 196700);
        p.add(3900, 8.2, 197000);
        check(p.begin == 3300, "fractional jitter");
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
        System.out.println("CounterTest OK");
    }
}
