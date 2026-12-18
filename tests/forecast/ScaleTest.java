package br.com.tchello.pace;

import java.util.*;
import static br.com.tchello.pace.Pace.*;
import static br.com.tchello.pace.CounterTest.check;

/** A full year on the same 5-minute grid; validate bounded historical lookup. */
class ScaleTest {
    public static void main(String[] args) {
        long initial = ProjectionTest.ORIGIN, now = initial + 365 * DAY + 12300;
        Pace p = new Pace();
        for (long at = initial; at <= now; at += 300) {
            long elapsed = (at - initial) % WEEK;
            p.add(at, elapsed / 9000, at - elapsed + WEEK);
        }
        check(p.context() != null, "long input");
        List<Window> w = p.windows(p.t, DAY, p.t, true);
        check(w.size() >= 5 && w.size() <= 90, "bounded lookup");
        for (Window d : w) {
            check(d.start >= p.t - 90 * DAY && d.start + DAY <= p.t, "known targets only");
            check((p.t - d.start) % DAY == 0, "local hour");
        }
        List<Window> earlier = p.windows(p.t - WEEK, DAY, p.t - WEEK, false);
        for (Window d : earlier) check(d.start + DAY <= p.t - WEEK, "historical cut");
        long[] elapsed = new long[25];
        for (int i = 0; i < elapsed.length; i++) {
            long start = System.nanoTime();
            Projection f = Projection.make(p, new double[][]{p.forecast(6), p.forecast(24), p.forecast(48)});
            elapsed[i] = System.nanoTime() - start;
            check(f.future.containsKey(p.reset) && f.usual.containsKey(p.reset), "support");
            ProjectionTest.ordered(f.future);

        }
        Arrays.sort(elapsed);
        System.out.printf(Locale.ROOT,"ScaleTest OK samples=%d windows=%d personal+chart ms p50=%.2f p95=%.2f%n",
                p.used.size(), w.size(), elapsed[12]/1e6, elapsed[23]/1e6);
    }
}
