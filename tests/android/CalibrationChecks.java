package br.com.tchello.pace;

import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import org.json.JSONArray;
import org.json.JSONObject;

/** Offline readout and first-page extension on the synthetic frozen image. */
public final class CalibrationChecks {
    private static final String MODEL = "gpt-5.3-codex";

    private static JSONObject page(int index, long now) throws Exception {
        JSONObject p = new JSONObject(FrozenPages.PAGES[index]);
        long delta = now / 300 * 300 - FrozenPages.STAMP;
        for (String field : new String[]{"epoch", "collected"}) p.put(field, p.getLong(field) + delta);
        for (String field : new String[]{"samples", "five_hour", "ledger"}) {
            JSONArray rows = p.optJSONArray(field);
            if (rows == null) continue;
            for (int i = 0; i < rows.length(); i++) {
                JSONArray r = rows.getJSONArray(i);
                for (int k : field.equals("ledger") ? new int[]{0,14,15} : new int[]{0,2})
                    r.put(k, r.getLong(k) + delta);
            }
        }
        p.remove("calibration");
        p.remove("attribution_v2");
        return p.put("generation", IMAGE).put("frozen", now);
    }

    private static void reject(SQLiteDatabase db, JSONObject page) throws Exception {
        db.execSQL("SAVEPOINT invalid_calibration");
        try { SyncImage.merge(db, page); fail("invalid calibration"); }
        catch (IOException expected) { /* rejected */ }
        finally { db.execSQL(";ROLLBACK TO invalid_calibration"); db.execSQL("RELEASE invalid_calibration"); }
    }

    // Twelve complete blocks with two jobs each. The final three checks
    // overlap prospective attribution, never the frozen six training blocks.
    private static JSONObject concurrent(long now, boolean shortWindow) throws Exception {
        int steps = shortWindow ? 3 : 24;
        long end = now / 300 * 300, start = end - 12L * steps * 300;
        long reset = start + (shortWindow ? 18000 : 604800);
        JSONObject p = first(start-1,false).put("collected",end);
        p.getJSONObject("pace2").put("provider","codex");
        JSONArray readings = row(row(start,0,reset)), ledger = row(), points = row();
        int used = 0;
        for (int i=0; i<12; i++) {
            long left = start + i * steps * 300L;
            int change = 1 + i%2;
            for (int j=1; j<=steps; j++) {
                if (j==steps) used += change;
                readings.put(row(left+j*300L,used,reset));
            }
            for (int j=0; j<2; j++) {
                Object value = i<9 ? JSONObject.NULL : change * (j==0 ? .4 : .6);
                ledger.put(row(left+1,"hour","fixture",id(i*2+j),"chat",MODEL,"assinatura","principal",
                    1,change*(j==0 ? 400 : 600),0,0,0,0,left+1,left+299,shortWindow ? JSONObject.NULL : value));
                points.put(value);
            }
        }
        if (shortWindow) p.put("five_hour",readings).put("short_pp",points);
        else p.put("samples",readings);
        int n = shortWindow ? 0 : readings.length();
        return p.put("ledger",ledger).put("sizes",row(n,0,0,0,ledger.length(),0)).put("total",n+ledger.length())
            .put("attribution_v2",row(row(shortWindow ? "5h" : "week","active",6,6,3,0,0,true)));
    }

    private static void groupEvidence(Main a, long now) throws Exception {
        SQLiteDatabase db = a.s.db;
        for (boolean shortWindow : new boolean[]{false,true}) {
            db.execSQL("SAVEPOINT group_evidence");
            JSONObject missing = concurrent(now,shortWindow);
            missing.put("attribution_v2",row(row(shortWindow ? "week" : "5h","coverage",0,0,0,0,0,false)));
            reject(db,missing);
            JSONObject p = concurrent(now,shortWindow);
            JSONArray fields = p.getJSONArray("attribution_v2").getJSONArray(0);
            fields.put(2,7); // one more training block than the history permits
            reject(db,p);
            fields.put(2,6).put(4,4); // six rows, but only three assigned blocks
            reject(db,p);
            fields.put(4,3);
            JSONObject unassigned = concurrent(now,shortWindow);
            if (shortWindow) unassigned.remove("short_pp");
            else for (int i=0; i<24; i++) unassigned.getJSONArray("ledger").getJSONArray(i).put(16,JSONObject.NULL);
            reject(db,unassigned);
            JSONArray samples = p.getJSONArray(shortWindow ? "five_hour" : "samples");
            JSONArray first = samples.getJSONArray(0);
            first.put(2, first.getLong(2)-1); // no block across a renewal
            reject(db,p);
            first.put(2, first.getLong(2)+1);
            // A single valid sample can explain a pause but cannot prove a block.
            JSONObject anchor = first(p.getLong("epoch"),false).put("collected",p.getLong("collected"));
            anchor.getJSONObject("pace2").put("provider","codex");
            anchor.put(shortWindow ? "five_hour" : "samples",row(samples.getJSONArray(samples.length()-1)));
            if (!shortWindow) anchor.put("sizes",row(1,0,0,0,0,0)).put("total",1);
            JSONArray paused = row(shortWindow ? "5h" : "week","collecting",1,0,0,0,0,false);
            anchor.put("attribution_v2",row(paused));
            reject(db,anchor);
            paused.put(2,0).put(1,"no_activity");
            SyncImage.merge(db,anchor);
            assertEquals("no_activity",Calibration.INSTANCE.group(a,shortWindow).getReason());
            JSONArray job = p.getJSONArray("ledger").getJSONArray(0);
            job.put(6,"outro provedor");
            reject(db,p);
            job.put(6,"assinatura");
            SyncImage.merge(db,p);
            assertEquals(new Calibration.Group("active",6,6,3,0,0,true),Calibration.INSTANCE.group(a,shortWindow));
            assertNull(Calibration.INSTANCE.group(a,!shortWindow));
            db.execSQL(";ROLLBACK TO group_evidence"); db.execSQL("RELEASE group_evidence");
        }
    }

    public static void check(Main a) throws Exception {
        long now = System.currentTimeMillis() / 1000;
        SQLiteDatabase db = a.s.db;
        Calibration cal = Calibration.INSTANCE;
        PaceFixture fixture = (PaceFixture)a;
        long saved = fixture.displayTime;
        db.beginTransaction();
        try {
            fixture.displayTime = now;
            for (String name : new String[]{"transfer", "pace2", "applied", "subscription_plan", "calibration", "attribution_v2"})
                db.execSQL("DELETE FROM " + name);
            assertNull(cal.read(a, true));
            groupEvidence(a,now);
            JSONArray week = row("week", MODEL, "principal", 6, 6, 6, true);
            JSONArray five = row("5h", MODEL, "principal", 6, 12, 6, true);
            JSONArray data = row(week, five);
            JSONArray huge = row();
            for (int i=0; i<129; i++) huge.put(week);
            for (Object bad : new Object[]{JSONObject.NULL, "[]", row(), huge, row(week, week),
                    row(row("5h", MODEL, "principal", 6, 12, 6, true, "extra")),
                    row(row("5h", "gpt-5-private", "principal", 6, 12, 6, true)),
                    row(row("5h", MODEL, "session", 6, 12, 6, true)),
                    row(row("5h", MODEL, "principal", "6", 12, 6, true)),
                    row(row("5h", MODEL, "principal", 6, 12, 2, true)),
                    row(row("5h", MODEL, "principal", 6, 5.9, 1, false)),
                    row(row("5h", MODEL, "principal", 6, 12, 7, true)),
                    row(row("5h", MODEL, "principal", 49, 12, 0, false)),
                    row(row("5h", MODEL, "principal", 6, 12, 6, 1))})
                reject(db, page(0, now).put("calibration", bad));
            JSONArray active = row("week", "active", 6, 3, 3, 0, 0, true);
            JSONArray groups = row(row("week","collecting",0,0,0,0,0,false),
                row("5h","collecting",4,0,0,0,0,false));
            for (Object bad : new Object[]{JSONObject.NULL, "[]", row(), row(active,active),
                    row(row("day","collecting",0,0,0,0,0,false)),
                    row(row("week","private",0,0,0,0,0,false)),
                    row(row("week","active",6,3,0,0,0,false)),
                    row(row("week","active",6,0,0,0,0,true)),
                    row(row("week","active",5,3,0,0,0,true)),
                    row(row("week","active",6,2,0,0,0,true)),
                    row(row("week","validating",6,1,0,0,0,true)),
                    row(row("week","collecting",0,0,0,0,0,1)),
                    row(row("week","collecting",0,0,0,0,false)),
                    row(row("week","collecting",0,0,0,0,0,false,"extra")),
                    row(row("week","collecting","1",0,0,0,0,false)),
                    row(row("week","collecting",1.5,0,0,0,0,false)),
                    row(row("week","collecting",1,0,0,-1,0,false)),
                    row(row("week","collecting",1,0,0,0,1000001,false))})
                reject(db, page(0,now).put("attribution_v2",bad));
            JSONObject v2 = page(0,now).put("attribution_v2",groups);
            v2.getJSONObject("pace2").remove("provider");
            reject(db,v2);
            v2.getJSONObject("pace2").put("provider","anthropic").put("cost_model","claude-v1");
            reject(db,v2);
            JSONObject head = page(0, now).put("calibration", data);
            head.getJSONObject("pace2").remove("provider");
            reject(db, head);
            head.getJSONObject("pace2").put("provider", "anthropic").put("cost_model", "claude-v1");
            reject(db, head);
            SyncImage.merge(db, page(0, now).put("calibration", data).put("attribution_v2",groups));
            reject(db, page(1, now).put("attribution_v2", groups));
            db.execSQL("SAVEPOINT changed");
            db.execSQL("UPDATE transfer SET meta=replace(meta,'collecting','unstable')");
            reject(db, page(1, now));
            db.execSQL(";ROLLBACK TO changed"); db.execSQL("RELEASE changed");
            reject(db, page(1, now).put("calibration", data));
            db.execSQL("SAVEPOINT corrupt");
            db.execSQL("UPDATE transfer SET meta=replace(meta,'principal','vision')");
            reject(db, page(1, now));
            db.execSQL(";ROLLBACK TO corrupt"); db.execSQL("RELEASE corrupt");
            int last = FrozenPages.PAGES.length-1;
            for (int i=1; i<last; i++) SyncImage.merge(db, page(i, now));
            assertNull(cal.read(a, false));
            assertNull(cal.group(a,false));
            db.execSQL("SAVEPOINT evidence");
            db.execSQL("UPDATE incoming_ledger SET last_at=last_at+900 WHERE rowid IN (1,2)");
            reject(db,page(last,now));
            db.execSQL(";ROLLBACK TO evidence"); db.execSQL("RELEASE evidence");
            db.execSQL("SAVEPOINT origins");
            db.execSQL("UPDATE incoming_ledger SET origin='outro provedor' WHERE pp IS NULL");
            reject(db, page(last, now));
            db.execSQL(";ROLLBACK TO origins"); db.execSQL("RELEASE origins");
            SyncImage.merge(db, page(last, now));
            assertEquals(new Calibration.Entry(MODEL, "principal", 6, 6, 6, true), cal.read(a, false).get(0));
            assertEquals(new Calibration.Entry(MODEL, "principal", 6, 12, 6, true), cal.read(a, true).get(0));
            assertEquals(new Calibration.Group("collecting",0,0,0,0,0,false),cal.group(a,false));
            assertEquals(new Calibration.Group("collecting",4,0,0,0,0,false),cal.group(a,true));
            fixture.displayTime = head.getLong("collected") - 1;
            assertNull(cal.group(a,false));
            fixture.displayTime = now;
            String job = SyncImage.request(db);
            assertTrue(job.endsWith(IMAGE));
            JSONObject ack = new JSONObject().put("protocol", 2).put("failed", 0).put("unchanged", true)
                .put("more", false).put("next", "").put("generation", IMAGE).put("frozen", now)
                .put("epoch", head.getLong("epoch")).put("collected", head.getLong("collected"));
            SyncImage.confirm(db, job, ack);
            try { SyncImage.confirm(db, job, ack.put("calibration", data)); fail("changed on confirmation"); }
            catch (IOException expected) { /* no payload allowed */ }
            ack.remove("calibration");
            try { SyncImage.confirm(db, job, ack.put("attribution_v2",groups)); fail("groups on confirmation"); }
            catch (IOException expected) { /* no payload allowed */ }
            long reset = page(0, now).getJSONArray("five_hour").getJSONArray(0).getLong(2);
            fixture.displayTime = reset;
            assertNull(cal.read(a, true));
            assertNull(cal.group(a,true));
            SyncImage.prune(db, reset);
            assertNull(cal.group(a,true));
            fixture.displayTime = now;
            assertNull(cal.read(a, true));
            assertNotNull(cal.read(a, false));
            // A complete legacy image replaces the disclosure, not its first page.
            for (int i=0; i<=last; i++) {
                assertNotNull(cal.read(a, false));
                assertNotNull(cal.group(a,false));
                SyncImage.merge(db, page(i, now));
            }
            assertNull(cal.read(a, false));
            assertNull(cal.group(a,false));
            db.execSQL("DROP TABLE attribution_v2");
            SyncImage.setupShares(db);
            assertEquals(SyncImage.START,SyncImage.request(db));
            // Last version's cal1 prefix survives a resume, but cannot authorize a 304.
            SyncImage.merge(db,page(0,now).put("calibration",data));
            db.execSQL("UPDATE transfer SET meta=substr(meta,instr(meta,'cal1:'))");
            for (int i=1; i<=last; i++) SyncImage.merge(db,page(i,now));
            assertNotNull(cal.read(a,false));
            assertNull(cal.group(a,false));
            assertEquals(SyncImage.START,SyncImage.request(db));
            // Upgrading a previous reader must force one unconditional fetch.
            db.execSQL("DROP TABLE calibration");
            SyncImage.setupShares(db);
            assertEquals(SyncImage.START, SyncImage.request(db));
            // An older reader staged five_hour but ignored the first-page readout.
            SyncImage.merge(db, page(0, now));
            db.execSQL("UPDATE transfer SET meta=substr(meta,instr(meta,'five:'))");
            for (int i=1; i<=last; i++) SyncImage.merge(db, page(i, now));
            assertNull(cal.read(a, true));
            assertEquals(SyncImage.START, SyncImage.request(db));
        } finally {
            fixture.displayTime = saved;
            db.endTransaction();
        }
        System.out.println("Calibration: frozen pages, validation, offline expiry and legacy PASS");
    }
}
