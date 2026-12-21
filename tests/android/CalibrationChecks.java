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
        return p.put("generation", IMAGE).put("frozen", now);
    }

    private static void reject(SQLiteDatabase db, JSONObject page) throws Exception {
        db.execSQL("SAVEPOINT invalid_calibration");
        try { SyncImage.merge(db, page); fail("invalid calibration"); }
        catch (IOException expected) { /* rejected */ }
        finally { db.execSQL(";ROLLBACK TO invalid_calibration"); db.execSQL("RELEASE invalid_calibration"); }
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
            for (String name : new String[]{"transfer", "pace2", "applied", "subscription_plan", "calibration"})
                db.execSQL("DELETE FROM " + name);
            assertNull(cal.read(a, true));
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
            JSONObject head = page(0, now).put("calibration", data);
            head.getJSONObject("pace2").remove("provider");
            reject(db, head);
            head.getJSONObject("pace2").put("provider", "anthropic").put("cost_model", "claude-v1");
            reject(db, head);
            SyncImage.merge(db, page(0, now).put("calibration", data));
            reject(db, page(1, now).put("calibration", data));
            db.execSQL("SAVEPOINT corrupt");
            db.execSQL("UPDATE transfer SET meta=replace(meta,'principal','vision')");
            reject(db, page(1, now));
            db.execSQL(";ROLLBACK TO corrupt"); db.execSQL("RELEASE corrupt");
            int last = FrozenPages.PAGES.length-1;
            for (int i=1; i<last; i++) SyncImage.merge(db, page(i, now));
            assertNull(cal.read(a, false));
            db.execSQL("SAVEPOINT origins");
            db.execSQL("UPDATE incoming_ledger SET origin='outro provedor' WHERE pp IS NULL");
            reject(db, page(last, now));
            db.execSQL(";ROLLBACK TO origins"); db.execSQL("RELEASE origins");
            SyncImage.merge(db, page(last, now));
            assertEquals(new Calibration.Entry(MODEL, "principal", 6, 6, 6, true), cal.read(a, false).get(0));
            assertEquals(new Calibration.Entry(MODEL, "principal", 6, 12, 6, true), cal.read(a, true).get(0));
            String job = SyncImage.request(db);
            assertTrue(job.endsWith(IMAGE));
            JSONObject ack = new JSONObject().put("protocol", 2).put("failed", 0).put("unchanged", true)
                .put("more", false).put("next", "").put("generation", IMAGE).put("frozen", now)
                .put("epoch", head.getLong("epoch")).put("collected", head.getLong("collected"));
            SyncImage.confirm(db, job, ack);
            try { SyncImage.confirm(db, job, ack.put("calibration", data)); fail("changed on confirmation"); }
            catch (IOException expected) { /* no payload allowed */ }
            long reset = page(0, now).getJSONArray("five_hour").getJSONArray(0).getLong(2);
            fixture.displayTime = reset;
            assertNull(cal.read(a, true));
            SyncImage.prune(db, reset);
            fixture.displayTime = now;
            assertNull(cal.read(a, true));
            assertNotNull(cal.read(a, false));
            // A complete legacy image replaces the disclosure, not its first page.
            for (int i=0; i<=last; i++) {
                assertNotNull(cal.read(a, false));
                SyncImage.merge(db, page(i, now));
            }
            assertNull(cal.read(a, false));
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
