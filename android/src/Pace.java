package br.com.tchello.pace;

import java.util.*;

/** One ordered snapshot. All timestamps in seconds, hour keys in UTC epoch hours. */
class Pace {
    static final long HOUR = 3600, DAY = 24 * HOUR, WEEK = 7 * DAY;
    static final int MAX_GAP = 900;
    final TreeMap<Long, Double> used = new TreeMap<>(), hourly = new TreeMap<>();
    final Set<Long> gaps = new HashSet<>();
    final NavigableSet<Long> breaks = new TreeSet<>();
    long t, reset, begin, cycleStart;
    double left;
    private double previousUsed;

    void add(long at, double u, long renewal) {
        if (at <= t || !Double.isFinite(u) || u < 0 || u > 100)
            throw new IllegalArgumentException("Leitura inválida ou fora de ordem");
        // Countdown is rounded to whole hours when far from renewal. A correction
        // breaks continuity but is not by itself evidence of a new allowance.
        boolean changed = reset > 0 && renewal > 0 && Math.abs(renewal - reset) >= HOUR;
        if (t == 0 || changed) cycleStart = at;
        if (t == 0 || changed || at - t > MAX_GAP || u < previousUsed || previousUsed >= 100
                || renewal <= at || reset <= t) {
            if (t != 0) {
                breaks.add(at);
                gaps.add(t / HOUR); // incomplete tail, even if the next reading is days later
            }
            if (at % HOUR != 0) gaps.add(at / HOUR);
            begin = at;
        } else {
            // Assign a measured delta once, to its closing reading (h, h+1].
            // Do not invent a sub-minute split on either side of midnight.
            hourly.merge((at - 1) / HOUR, u - previousUsed, Double::sum);
        }
        previousUsed = u;
        t = at;
        reset = renewal;
        left = 100 - u;
        used.put(at, u);
    }

    double observed(long h) {
        return hourly.getOrDefault(h, Double.NaN);
    }

    double sum(long h, int n) {
        if (n <= 0 || h > t / HOUR - n) return Double.NaN;
        double v = 0;
        for (int j = 0; j < n; j++) {
            if (gaps.contains(h + j)) return Double.NaN;
            v += observed(h + j);
            if (!Double.isFinite(v)) return Double.NaN;
        }
        return v;
    }

    // As-of readings, never a nearest neighbour from the future. This also
    // aligns the Mini grid and analogues to the actual issue minute, not :00.
    double span(long from, long to) {
        if (from >= to || to > t) return Double.NaN;
        Map.Entry<Long, Double> a = used.floorEntry(from), b = used.floorEntry(to);
        if (a == null || from - a.getKey() > MAX_GAP || to - b.getKey() > MAX_GAP
                || b.getKey() <= a.getKey()) return Double.NaN;
        Long cut = breaks.higher(a.getKey());
        if (cut != null && cut <= b.getKey()) return Double.NaN;
        return b.getValue() - a.getValue();
    }

    float[] context() {
        if (left <= 0 || begin > t - 6 * HOUR) return null;
        float[] x = new float[336];
        int seen = 0;
        for (int i = 0; i < x.length; i++) {
            long end = t - (x.length - 1 - i) * HOUR;
            x[i] = (float) span(end - HOUR, end);
            if (Float.isFinite(x[i])) seen++;
            else if (i >= x.length - 6) return null;
        }
        return seen >= 96 ? x : null;
    }

    static final class Window {
        final long start;
        final double initial, total, weight;
        Window(long start, double initial, double total, double weight) {
            this.initial = initial;
            this.start = start;
            this.total = total;
            this.weight = weight;
        }
    }

    // Bins are complete UTC hours. Keep the offset stable for every chart in this process.
    static final java.time.ZoneOffset REPORT_OFFSET=reportOffset();
    private static java.time.ZoneOffset reportOffset(){
        java.time.ZoneOffset offset=java.time.ZoneId.systemDefault().getRules().getOffset(java.time.Instant.now());
        return offset.getTotalSeconds()%3600==0?offset:java.time.ZoneOffset.UTC;
    }
    private static boolean weekend(long time) {
        return Math.floorMod(Math.floorDiv(time + REPORT_OFFSET.getTotalSeconds(), DAY) + 3, 7L) >= 5;
    }

    // One candidate per local day, never across a break. Recency half-life:
    // 14 days. Prefer the same kind of day, then comparable recent loads.
    List<Window> windows(long start, long duration, long cutoff, boolean recent) {
        List<Window> days = new ArrayList<>();
        if (duration <= 0 || cutoff > t || used.isEmpty()) return days;
        double now = recent ? span(cutoff - 6 * HOUR, cutoff) : Double.NaN;
        long first = Math.max(cutoff - 90 * DAY, used.firstKey());
        for (long a = start - DAY; a >= first; a -= DAY) {
            if (a + duration > cutoff) continue;
            double total = span(a, a + duration);
            if (!Double.isFinite(total)) continue;
            double w = Math.exp(-Math.log(2) * (cutoff - a) / (14 * DAY));
            if (weekend(start) != weekend(a)) w *= .5;
            if (Double.isFinite(now)) {
                double before = span(a - 6 * HOUR, a);
                if (!Double.isFinite(before)) continue;
                w *= Math.exp(-Math.abs(Math.log1p(before) - Math.log1p(now)));
            }
            days.add(new Window(a, used.floorEntry(a).getValue(), total, w));
        }
        return days;
    }

    // Disjoint blocks ending at the issue minute. Do not step over a break
    // to meet the minimum: an old segment is not evidence of today's pace.
    List<Window> recentBlocks(long duration) {
        List<Window> blocks = new ArrayList<>();
        if (duration <= 0 || t - begin < 3 * duration) return blocks;
        long first = Math.max(begin, t - DAY);
        for (long a = t - duration; a >= first && blocks.size() < 8; a -= duration) {
            double total = span(a, a + duration);
            if (!Double.isFinite(total)) break;
            blocks.add(new Window(a, used.floorEntry(a).getValue(), total, 1));
        }
        return blocks;
    }

    double[] forecast(int n) {
        if (n <= 0 || n > 168 || left <= 0) return null;
        List<Window> days = windows(t, n * HOUR, t, true);
        if (days.size() < 5) return null;
        days.sort(Comparator.comparingDouble(d -> d.total));
        double weight = 0;
        for (Window d : days) weight += d.weight;
        double[] q = {.1, .5, .9};
        int i = 0;
        double cumulative = 0;
        for (Window d : days) {
            cumulative += d.weight;
            while (i < q.length && cumulative >= weight * q[i]) q[i++] = d.total;
        }
        return q;
    }
}