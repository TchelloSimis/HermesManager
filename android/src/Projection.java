package br.com.tchello.pace;

import java.util.*;
import static br.com.tchello.pace.Pace.*;

/** Cumulative demand in pp, not capped at the balance (otherwise risk disappears). */
final class Projection {
    final NavigableMap<Long, Double> usual = new TreeMap<>();
    final NavigableMap<Long, double[]> future = new TreeMap<>();
    String basis = "Sem histórico suficiente";
    boolean provisional, usualProvisional;
    String provisionalSource;
    long riskAt;
    private final long origin;
    private static final int[] HOURS = {6, 24, 48};
    private static final int PATHS = 201;
    private static final long STEP = HOUR / 4;

    private Projection(Pace p) {
        origin = p.t;
    }

    static Projection make(Pace p, double[][] pred) {
        Projection f = new Projection(p);
        if (p.t == 0) return f;
        if (p.reset <= p.t || p.reset - p.t > WEEK) {
            f.basis = "Renovação não confirmada";
            return f;
        }
        // Freeze the reference before this cycle. Never fit the dotted line to
        // the actual spend it is supposed to help the user compare against.
        if (p.cycleStart > 0 && p.t - p.cycleStart <= WEEK)
            f.extend(p, p.cycleStart, new double[3], true);
        if (p.left <= 0) {
            f.riskAt = p.t;
            f.basis = "Sem saldo na última leitura";
            return f;
        }
        if (f.usual.isEmpty()) f.earlyHabit(p);
        long start = p.t;
        double[] base = new double[3];
        for (int i = 0; i < HOURS.length; i++) {
            long end = p.t + HOURS[i] * HOUR;
            if (end > p.reset) break;
            if (pred == null || pred.length <= i || !valid(pred[i])) continue;
            double[] target = pred[i].clone();
            // Independently fitted horizons can disagree. Keep the near anchor
            // and never imply that cumulative consumption can be undone.
            for (int j = 0; j < 3; j++) target[j] = Math.max(base[j], target[j]);
            f.connect(p, start, end, base, target);
            base = target;
            start = end;
        }
        if (start < p.reset) f.extend(p, start, base, false);
        if (f.future.isEmpty()) {
            f.earlyForecast(p);
        } else {
            if (!f.future.containsKey(p.reset)) f.basis = "Histórico insuficiente até a renovação";
            else if (start == p.t && p.t - p.begin < 6 * HOUR)
                f.basis = "Horários semelhantes · ritmo recente incompleto";
            else if (start == p.t) f.basis = "Dias semelhantes · faixa experimental";
            else if (start < p.reset) f.basis = "Após " + (start - p.t) / HOUR + " h, dias semelhantes · faixa experimental";
            else f.basis = "Faixa experimental · sem garantia";
        }
        f.riskAt = f.crossing(p.left);
        return f;
    }

    private static boolean valid(double[] q) {
        return q != null && q.length == 3 && q[0] >= 0 && q[0] <= q[1]
                && q[1] <= q[2] && Double.isFinite(q[2]);
    }

    // Shape BETWEEN known totals: fraction of weighted historical demand up
    // to that clock time. Without a profile, keep only the supported point.
    private void connect(Pace p, long a, long b, double[] low, double[] high) {
        List<Window> days = p.windows(a, b - a, origin, a == origin);
        double total = 0;
        for (Window d : days) total += d.weight * d.total;
        if (days.size() >= 5 && total > 0) {
            Trace[] traces = traces(p, days, b - a);
            for (long at = a + STEP; at < b; at += STEP) {
                double part = 0;
                for (Trace trace : traces) part += trace.day.weight * trace.at(at - a);
                double[] q = new double[3];
                double fraction = Math.min(1, part / total);
                for (int j = 0; j < 3; j++) q[j] = low[j] + fraction * (high[j] - low[j]);
                future.put(at, q);
            }
        }
        future.put(b, high);
    }

    // Advance once through each already validated window. No reading after
    // its endpoint, no new model calls, no linear split of an hourly delta.
    private static final class Trace {
        final Window day;
        final Iterator<Map.Entry<Long, Double>> readings;
        Map.Entry<Long, Double> next;
        double value;

        Trace(Pace p, Window d, long duration) {
            day = d;
            readings = p.used.subMap(d.start, false, d.start + duration, true).entrySet().iterator();
            next = readings.hasNext() ? readings.next() : null;
        }

        double at(long elapsed) {
            while (next != null && next.getKey() <= day.start + elapsed) {
                value = next.getValue() - day.initial;
                next = readings.hasNext() ? readings.next() : null;
            }
            return value;
        }
    }

    private static Trace[] traces(Pace p, List<Window> days, long duration) {
        Trace[] out = new Trace[days.size()];
        for (int i = 0; i < out.length; i++) out[i] = new Trace(p, days.get(i), duration);
        return out;
    }

    private static double median(double[] sorted) {
        int mid = sorted.length / 2;
        return (sorted[mid] + sorted[(sorted.length - 1) / 2]) / 2;
    }

    // When the pre-cycle reference is absent, compare *forward* from the
    // observed balance. Each example is a complete 24h at this same clock
    // time, even if the remaining cycle is shorter. Never tile a single day.
    private void earlyHabit(Pace p) {
        List<Window> days = p.windows(origin, DAY, origin, false);
        if (days.size() < 2) return;
        Trace[] traces = traces(p, days, DAY);
        double[] values = new double[traces.length];
        usualProvisional = true;
        usual.put(origin, p.left);
        long end = Math.min(origin + DAY, p.reset);
        for (long at = origin; at < end;) {
            at = Math.min(end, at + HOUR);
            for (int i = 0; i < traces.length; i++) values[i] = traces[i].at(at - origin);
            Arrays.sort(values);
            usual.put(at, Math.max(0, p.left - median(values)));
        }
    }

    // Freeze the selection for the whole trajectory. If the last two hours
    // show sustained activity, prefer blocks which started at that pace for
    // the median. An isolated burst must not select itself as the forecast.
    private static boolean[] similarStarts(Pace p, List<Window> blocks) {
        boolean[] similar = new boolean[blocks.size()];
        double now = p.span(p.t - HOUR, p.t);
        double prior = p.span(p.t - 2 * HOUR, p.t - HOUR);
        if (!(now > 0 && prior >= now / 2 && prior <= now * 2)) return similar;
        for (int i = 0; i < blocks.size(); i++) {
            long a = blocks.get(i).start;
            double first = p.span(a, a + HOUR);
            similar[i] = first >= now / 2 && first <= now * 2;
        }
        return similar;
    }

    // Cold start only: replay observed cumulative paths, never rescale a
    // short rate to renewal. At most eight paths: empirical P10/P90 are the
    // extrema. Equal paths imply no observed spread, NOT a calibrated band.
    private void earlyForecast(Pace p) {
        if (p.reset - origin < HOUR / 4) return; // no complete forward quarter
        for (int hours : new int[]{6, 3, 1}) {
            long duration = hours * HOUR;
            List<Window> blocks = p.recentBlocks(duration);
            int active = 0;
            for (Window w : blocks) if (w.total > 0) active++;
            if (blocks.size() < 3 || active < 2) continue;
            // Same-clock examples can refine but never unlock a horizon.
            // Yesterday's block may already be in the most recent 24h.
            int recent = blocks.size();
            for (Window day : p.windows(origin, duration, origin, false)) {
                if (blocks.size() >= 8 || blocks.size() == recent + 3) break;
                if (day.start + duration > blocks.get(recent - 1).start) continue;
                blocks.add(day);
            }
            boolean[] similar = similarStarts(p, blocks);
            int matches = 0;
            for (boolean match : similar) if (match) matches++;
            double[] matched = new double[matches];
            Trace[] traces = traces(p, blocks, duration);
            double[] values = new double[traces.length];
            long end = Math.min(origin + duration, p.reset);
            for (long at = origin; at < end;) {
                at = Math.min(end, at + STEP);
                int m = 0;
                for (int i = 0; i < traces.length; i++) {
                    values[i] = traces[i].at(at - origin);
                    if (similar[i]) matched[m++] = values[i];
                }
                Arrays.sort(values);
                Arrays.sort(matched);
                double center = median(matches >= 2 ? matched : values);
                future.put(at, new double[]{values[0], center, values[values.length - 1]});
            }
            provisional = true;
            provisionalSource = "projection-v210:recent-" + hours + "h";
            basis = "Provisória · " + blocks.size() + " períodos de " + hours + " h · sem garantia";
            return;
        }
    }

    // Replay whole local-day blocks, not independently sampled hours. Stratify
    // each daily draw, shuffle between days, then take quantiles of PATH TOTALS.
    // This is a scenario band, not calibrated weekly coverage. No random UI drift.
    private void extend(Pace p, long start, double[] base, boolean reference) {
        long cutoff = reference ? p.cycleStart : origin;
        // If observation resumed partway through a cycle, compare only from
        // that known balance. No assumption of 100% after an outage.
        double referenceBalance = 100;
        if (reference) {
            Long before = p.used.lowerKey(start);
            if (before == null || start - before > MAX_GAP) referenceBalance -= p.used.get(start);
        }
        Random rng = new Random(0);
        double[] prior = new double[PATHS], sample = new double[PATHS];
        int[] order = new int[PATHS];
        for (int i = 0; i < PATHS; i++) {
            order[i] = i;
            // Initial distribution has only three known points. Do not invent tails.
            double rank = Math.max(0, Math.min(2, (i - 20) / 80.0));
            int j = rank < 1 ? 0 : 1;
            prior[i] = base[j] + (rank - j) * (base[j+1] - base[j]);
        }
        for (long a = start; a < p.reset; a += DAY) {
            long end = Math.min(p.reset, a + DAY);
            List<Window> days = p.windows(a, end - a, cutoff, !reference && a == origin);
            if (days.size() < 5) return;
            if (reference && a == start) usual.put(start, referenceBalance);
            int[] draw = new int[PATHS];
            double[] increments = new double[days.size()];
            double weight = 0;
            for (Window d : days) weight += d.weight;
            int k = 0;
            double cumulative = days.get(0).weight;
            for (int i = 0; i < PATHS; i++) {
                while (cumulative < weight * (i + .5) / PATHS) cumulative += days.get(++k).weight;
                int swap = rng.nextInt(i + 1);
                draw[i] = draw[swap];
                draw[swap] = k;
            }
            Trace[] traces = traces(p, days, end - a);
            long step = reference ? HOUR : STEP;
            long at = a;
            while (at < end) {
                long next = Math.min(end, a + ((at - a) / step + 1) * step);
                if (reference && at < origin && origin < next) next = origin;
                at = next;
                for (int i = 0; i < traces.length; i++) increments[i] = traces[i].at(at - a);
                for (int i = 0; i < PATHS; i++) {
                    sample[i] = prior[i] + increments[draw[i]];
                    if (at == end) prior[i] = sample[i];
                }
                // Adjacent quarters usually move few paths. Update the prior
                // rank order without disturbing the identity of any path.
                for (int i = 1; i < PATHS; i++) {
                    int path = order[i], j = i;
                    while (j > 0 && sample[order[j-1]] > sample[path]) {
                        order[j] = order[j-1];
                        j--;
                    }
                    order[j] = path;
                }
                if (reference) usual.put(at, Math.max(0, referenceBalance - sample[order[100]]));
                else future.put(at, new double[]{sample[order[20]], sample[order[100]], sample[order[180]]});
            }
        }
    }

    private long crossing(double balance) {
        // First supported crossing; no interpolation across unsupported hours.
        for (Map.Entry<Long, double[]> e : future.entrySet())
            if (e.getValue()[2] >= balance) return e.getKey();
        return 0;
    }
}