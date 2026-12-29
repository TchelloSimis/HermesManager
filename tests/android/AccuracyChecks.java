package br.com.tchello.pace;

import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.json.JSONObject;

/** Synthetic, committed-image semantics inside a transaction that is always rolled back. */
final class AccuracyChecks {
    private static final long WINDOW = 70L * 86400;
    private static final String PLAN = "anthropic";
    private final SQLiteDatabase db;
    private final long epoch, t, reset;
    private final List<long[]> data = new ArrayList<>();

    private AccuracyChecks(SQLiteDatabase db) {
        this.db = db;
        t = System.currentTimeMillis() / 300000 * 300 - 86400;
        epoch = t - WINDOW;
        reset = t + 14400;
    }

    private long scalar(String sql) { return DatabaseUtils.longForQuery(db, sql, null); }
    private void add(long at, double used, long end) {
        long[] r = {at, Double.doubleToLongBits(used), end};
        data.add(r);
        db.execSQL("INSERT INTO five_hour VALUES(?,?,?)", new Object[]{at, r[1], end});
        db.execSQL("UPDATE pace2 SET collected=" + at);
    }
    private void start() {
        data.clear();
        for (String table : new String[]{"transfer", "pace2", "subscription_plan", "five_hour", "short_issued"})
            db.execSQL("DELETE FROM " + table);
        db.execSQL("INSERT INTO pace2(single,epoch,collected) VALUES(1," + epoch + "," + t + ")");
        db.execSQL("INSERT INTO subscription_plan VALUES(1,'anthropic')");
        for (int j = -6; j <= 0; j++) add(t + j*300, 20+j, reset);
    }
    private Clock clock(long at) { return Clock.fixed(Instant.ofEpochSecond(at), ZoneOffset.UTC); }
    private void issue(long at, long now, double value, double linear, int... horizons) {
        Map<Long,double[]> future = new TreeMap<>();
        Map<Long,Double> control = new HashMap<>();
        Map<Long,String> sources = new HashMap<>();
        for (int h : horizons) {
            long due = at + h*60L;
            future.put(due, new double[]{0, value, value});
            control.put(due, linear);
            sources.put(due, "teste");
        }
        ShortAccuracy.issue(db, epoch, PLAN, data, clock(now), at, reset, future, control, sources);
    }
    private List<ShortAccuracy.Score> scores(long now) {
        return ShortAccuracy.scores(db, epoch, PLAN, data, now);
    }
    private void check(ShortAccuracy.Score s, int minutes, int n, int cycles, double model, double control) {
        assertEquals(minutes, s.minutes);
        assertEquals(n, s.count);
        assertEquals(cycles, s.cycles);
        assertEquals(model, s.mae, 1e-9);
        assertEquals(control, s.baseline, 1e-9);
    }
    private void paired() {
        start();
        issue(t, t+27, 77, 76, 15, 30);
        issue(t, t+51, 1, 2, 15, 30);
        assertEquals(2, scalar("SELECT count(*) FROM short_issued WHERE issued_at=" + (t+27)));
        assertTrue(scores(t+27).isEmpty());
        add(t+300, 21, reset);
        issue(t+300, t+310, 0, 0, 15);
        add(t+600, 22, reset);
        add(t+930, 25, reset);
        assertTrue(scores(t+929).isEmpty());
        check(scores(t+930).get(0), 15, 1, 1, 2, 1);
        add(t+1200, 26, reset);
        issue(t+1200, t+1210, 71, 70, 15);
        add(t+1500, 27, reset);
        add(t+1800, 28, reset);
        add(t+2100, 30, reset);
        List<ShortAccuracy.Score> result = scores(t+2100);
        assertEquals(2, result.size());
        check(result.get(0), 15, 2, 1, 1.5, .5);
        check(result.get(1), 30, 1, 1, 5, 4);
        assertTrue(ShortAccuracy.scores(db, epoch+1, PLAN, data, t+2100).isEmpty());
        assertTrue(ShortAccuracy.scores(db, epoch, "codex", data, t+2100).isEmpty());
        for (int i = 0; i <= 6; i++) add(reset + 300*i, i, reset + 18000);
        ShortAccuracy.issue(db, epoch, PLAN, data, clock(reset+1801), reset+1800, reset+18000,
            Collections.singletonMap(reset+2700, new double[]{80,90,91}),
            Collections.singletonMap(reset+2700, 91.), Collections.singletonMap(reset+2700, "teste"));
        for (int i = 7; i <= 9; i++) add(reset + 300*i, i, reset + 18000);
        check(scores(reset+2700).get(0), 15, 3, 2, 4./3, 1./3);
        SyncImage.prune(db, t+WINDOW);
        assertEquals(2, scalar("SELECT count(*) FROM short_issued WHERE t="+t));
        SyncImage.prune(db, t+WINDOW+1);
        assertEquals(0, scalar("SELECT count(*) FROM short_issued WHERE t="+t));
    }
    private void shortLead() {
        start();
        issue(t, t+61, 79, 80, 5);
        assertEquals(0, scalar("SELECT count(*) FROM short_issued"));
        issue(t, t+60, 79, 80, 5);
        add(t+300, 21, reset);
        check(scores(t+300).get(0), 5, 1, 1, 0, 1);
    }
    private void rejection() {
        start();
        issue(t, t-1, 77, 76, 15);
        issue(t, t+899, 77, 76, 15);
        issue(t, t+901, 77, 76, 30);
        issue(t, t, 77, 76, 240);
        issue(t, t, 77, Double.NaN, 15);
        issue(t, t, 90, 70, 15);
        assertEquals(0, scalar("SELECT count(*) FROM short_issued"));
        add(t+300, 21, reset);
        issue(t, t+1, 77, 76, 15);
        assertEquals(0, scalar("SELECT count(*) FROM short_issued"));
        for (int bad = 0; bad < 4; bad++) {
            start();
            issue(t, t+1, 77, 76, 15);
            add(t+300, 21, reset);
            if (bad != 0) add(t+600, bad == 1 ? 20 : 22, bad == 2 ? reset+1 : reset);
            add(t + (bad == 3 ? 1201 : 900), 25, reset);
            assertTrue("invalid path " + bad, scores(t+1300).isEmpty());
        }
    }
    private void earlyReset() {
        // Both endpoints may even show the same remaining balance. Only
        // the path (or changed deadline) tells us to reject the old issue.
        for (int mode = 0; mode < 3; mode++) {
            start();
            issue(t, t+1, 79, 80, 5, 15);
            add(t+300, 21, reset);
            add(t+600, mode == 0 ? 0 : 21, mode == 1 ? reset + 1 : reset);
            add(t+900, 21, reset);
            List<ShortAccuracy.Score> pairs = scores(t+900);
            assertEquals(mode == 2 ? 2 : 1, pairs.size());
            check(pairs.get(0), 5, 1, 1, 0, 1);
            if (mode == 2) check(pairs.get(1), 15, 1, 1, 0, 1);
        }
        start();
        issue(t, t+1, 79, 80, 5, 15);
        add(t+300, 21, reset);
        for (int i = 0; i <= 6; i++) add(t+600+i*300, Math.min(i, 5), reset);
        issue(t+2400, t+2401, 95, 94, 5, 15);
        add(t+2700, 5, reset);
        for (int i = 0; i <= 6; i++) add(t+3000+i*300, i, reset);
        issue(t+4800, t+4801, 93, 92, 5);
        add(t+5100, 7, reset);
        List<ShortAccuracy.Score> pairs = scores(t+5100);
        assertEquals(1, pairs.size());
        check(pairs.get(0), 5, 3, 3, 0, 1);
        assertEquals(5, scalar("SELECT count(*) FROM short_issued"));
        assertEquals(t+3000, FiveHour.predict(data, t+5100, null).cycleStart);
    }
    private void tolerance() {
        for (int offset = 300; offset <= 301; offset++) {
            start();
            long origin = t+6*300+200;
            for (int i = 1; i <= 6; i++) add(t + i*300 + Math.min(200, i*100), 20+i, reset);
            issue(origin, origin+5, 70, 71, 15);
            add(origin+300, 27, reset);
            add(origin+600, 28, reset);
            add(origin+751, 29, reset); // earlier than due, but already in its UTC bucket
            add(origin+900+offset, 30, reset);
            List<ShortAccuracy.Score> result = scores(origin+1201);
            if (offset == 300) check(result.get(0), 15, 1, 1, 0, 1);
            else assertTrue(result.isEmpty());
        }
    }
    private void fromPredictor() throws Exception {
        start();
        data.clear();
        db.execSQL("DELETE FROM five_hour");
        for (int cycle=-2; cycle<=0; cycle++) {
            long end = reset + cycle*18000L;
            for (int i=0; i <= (cycle == 0 ? 12 : 59); i++) add(end-18000 + i*300, i, end);
        }
        FiveHour.Result f = FiveHour.predict(data, t+10, x -> new float[][]{{3,4,5},{10,20,30},{30,40,50}});
        assertNotNull(f);
        assertEquals(84., f.future.get(t+1800)[1], 1e-9);
        assertEquals(82., f.linear.get(t+1800), 1e-9);
        ShortAccuracy.issue(db, epoch, PLAN, data, clock(t+12), f.at, f.reset, f.future, f.linear, f.sources);
        assertTrue(scores(t+12).isEmpty());
        for (int j=1; j<=6; j++) data.add(new long[]{t+j*300, Double.doubleToLongBits(12+j), reset});
        org.json.JSONArray rows = row();
        for (long[] r : data) rows.put(row(r[0], Double.longBitsToDouble(r[1]), r[2]));
        JSONObject image = first(epoch, false).put("five_hour", rows);
        image.getJSONObject("pace2").put("provider", PLAN);
        SyncImage.merge(db, image);
        SyncImage.merge(db, image);
        // Read-only/reopen path: no forecast was generated for this second snapshot.
        check(scores(t+1800).get(0), 30, 1, 1, 2, 0);
        db.execSQL("DELETE FROM subscription_plan");
        image.getJSONObject("pace2").put("provider", "codex");
        SyncImage.merge(db, image);
        assertEquals(0, scalar("SELECT count(*) FROM short_issued"));
    }
    private void replacement() throws Exception {
        for (int mode = 0; mode < 4; mode++) {
            start();
            issue(t, t+2, 77, 76, 15);
            add(t+300, 21, reset);
            add(t+600, 22, reset);
            if (mode == 2) db.execSQL("UPDATE pace2 SET collected=" + (t+950));
            else add(t+900, 25, reset);
            JSONObject image = first(epoch, false);
            image.getJSONObject("pace2").put("provider", PLAN);
            org.json.JSONArray rows = row();
            for (int i=-6; i<=3; i++) {
                int v = i==3 ? 25 : 20+i;
                if (mode==0 && i==0 || mode==1 && i==3 || mode==3 && i==2) v++;
                rows.put(row(t+300*i, v, reset));
            }
            SyncImage.merge(db, image.put("five_hour", rows));
            assertEquals(1, scalar("SELECT count(*) FROM short_issued WHERE invalid=1"));
            image.remove("five_hour");
            SyncImage.merge(db, image);
            assertEquals(0, scalar("SELECT count(*) FROM short_issued"));
        }
    }
    // Exercise the actual weekly accuracy join. Every issue and target has
    // identical r and balance; only the two middle paths cross a boundary.
    static void weekly(Main a) {
        SQLiteDatabase db = a.s.db;
        Pace saved = a.p;
        Projection chart = a.forecast;
        long from = NOW - 4 * Pace.HOUR;
        db.beginTransaction();
        try {
            db.execSQL("DELETE FROM issued");
            db.execSQL("DELETE FROM usage");
            for (int j=0; j<=16; j++) {
                long at = from + j*900L;
                db.execSQL("INSERT INTO usage VALUES(?,?,?)", new Object[]{at, j==9 ? 0 : 5, j==5 ? RESET+1 : RESET});
                if (j%4==0 && j<16) db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",
                    new Object[]{at, at+1, 1, at+3600, j==0 || j==12 ? 94 : 31, "teste", 0, 64, RESET, 95});
            }
            a.p = a.s.load();
            a.forecast = Projection.make(a.p, new double[3][]);
            a.forecast.future.put(NOW+3600, new double[]{1, 2, 3});
            a.forecast.sources.put(NOW+3600, Projection.PERSONAL);
            a.forecast.basis = "Dias semelhantes · faixa experimental";
            a.forecast.getCalibration().put(1, new WeeklyBands.Rule(24, 1, 1, 8, 6));
            a.forecast.getCalibration().put(3, new WeeklyBands.Rule(1, 0, 1, 0, 0));
            a.forecast.weights.put(6, new WeeklyBlend.Weight(1, 2, 3));
            assertEquals(from+9*900L, a.p.cycleStart);
            Screen.forecast(a);
            NativeRender.settle();
            StringBuilder text = new StringBuilder();
            android.view.View sheet = a.dialog.findViewById(android.R.id.content);
            assertNotNull(sheet.findViewWithTag("forecast-range"));
            String summary = FivePanelChecks.words(sheet);
            assertFalse(summary, summary.contains("Dias semelhantes") || summary.contains("comparação") || summary.contains("ajuste"));
            NativeRender.press(NativeRender.find(sheet, "Detalhes"));
            NativeRender.collect(sheet, new ArrayList<>(), text);
            assertTrue(text.toString(), text.toString().contains("Dias semelhantes"));
            assertFalse(text.toString(), text.toString().contains("experimental"));
            assertTrue(text.toString(), text.toString().contains("1 h\n6 de 8"));
            assertTrue(text.toString(), text.toString().contains("3 h\n1 comparação"));
            assertTrue(text.toString(), text.toString().contains("6 h\n50,0% · 1 comparação"));
            assertTrue(text.toString(), text.toString().contains("Em 1 hora\n1,0 p.p.\n2 comparações"));
            a.dialog.dismiss();NativeRender.settle();
            // Origin overwritten by a restored balance in the same second. The new
            // path to the target is continuous but the old issue no longer applies.
            db.execSQL("UPDATE usage SET u=0 WHERE t=?",new Object[]{from});
            a.p=a.s.load();a.forecast=null;Screen.forecast(a);NativeRender.settle();text.setLength(0);
            NativeRender.press(NativeRender.find(a.dialog.findViewById(android.R.id.content), "Detalhes"));
            NativeRender.collect(a.dialog.findViewById(android.R.id.content), new ArrayList<>(), text);
            assertTrue(text.toString(),text.toString().contains("Em 1 hora\n1,0 p.p.\n1 comparação"));
            assertFalse(text.toString().contains("2 comparações"));
        } finally {
            a.p = saved;
            a.forecast = chart;
            db.endTransaction();
            if (a.dialog != null) a.dialog.dismiss();
            NativeRender.settle();
        }
    }
    static void run(NativeRender n) throws Exception {
        verify(n.a.s.db);
        weekly(n.a);
    }
    static void verify(SQLiteDatabase db) throws Exception {
        String before = SyncImage.request(db);
        AccuracyChecks c = new AccuracyChecks(db);
        long prior = c.scalar("SELECT count(*) FROM short_issued");
        db.beginTransaction();
        try {
            c.paired();
            c.shortLead();
            c.rejection();
            c.earlyReset();
            c.tolerance();
            c.fromPredictor();
            c.replacement();
        } finally {
            db.endTransaction();
        }
        assertEquals(before, SyncImage.request(db));
        assertEquals(prior, c.scalar("SELECT count(*) FROM short_issued"));
        System.out.println("5h prospective journal / paired MAE / correction fences PASS");
    }
}