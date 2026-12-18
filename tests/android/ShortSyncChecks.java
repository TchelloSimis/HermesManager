package br.com.tchello.pace;

import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/** Synthetic V2 snapshots. Never publish fixture metadata to SharedPreferences. */
final class ShortSyncChecks {
    private static final long WINDOW = 70L * 86400;

    private static long count(SQLiteDatabase db, String table) {
        return DatabaseUtils.longForQuery(db, "SELECT count(*) FROM " + table, null);
    }

    private static JSONObject image(long at, String provider) throws Exception {
        JSONObject p = first(at - WINDOW - 86400, false).put("collected", at)
            .put("generation", IMAGE).put("frozen", at).put("actors", row());
        p.getJSONObject("pace2").put("provider", provider);
        return p;
    }

    private static void reject(SQLiteDatabase db, JSONObject p) throws Exception {
        try { SyncImage.merge(db, p); fail("invalid five_hour page accepted"); }
        catch (IOException expected) { /* rejected by the image validator */ }
    }

    static void run(NativeRender n) throws Exception {
        Store store = n.a.s;
        SQLiteDatabase db = store.db;
        String before = SyncImage.request(db);
        long at = System.currentTimeMillis() / 1000;
        long t = at / 300 * 300 - 600;
        long reset = t + 18000;
        db.beginTransaction();
        try {
            // Exercise different providers without changing the installation or its link.
            for (String table : new String[]{"transfer", "pace2", "subscription_plan", "applied"})
                db.execSQL("DELETE FROM " + table);
            JSONArray good = row(row(t, 0, reset), row(t+300, 12.345678901234, reset));
            reject(db, image(at, "none").put("five_hour", good));
            JSONObject unbound = image(at, "codex").put("five_hour", good);
            unbound.getJSONObject("pace2").remove("provider");
            reject(db, unbound);
            JSONArray huge = new JSONArray();
            for (int i=20160; i>=0; i--) huge.put(row(at-300L*i, 0, at-300L*i+1));
            for (Object bad : new Object[]{JSONObject.NULL, false, "[]", row(), huge, row(1),
                    row(row(t, 1)), row(row(t, 1, reset, 0)), row(row(""+t, 0, reset)),
                    row(row(t+.5, 0, reset)), row(row(t, "1", reset)), row(row(t, false, reset)),
                    row(row(t, JSONObject.NULL, reset)), row(row(t, -0.01, reset)),
                    row(row(t, 100.001, reset)), row(row(t, 10, t)), row(row(t, 10, reset+1)),
                    row(row(t, 10, reset-.5)), row(row(at+1, 0, at+10)),
                    row(row(at-WINDOW-1, 0, at-WINDOW)),
                    row(row(t, 0, reset),row(t, 1, reset)), row(row(t, 0, reset),row(t+1, 1, reset)),
                    row(row(t+300, 2, reset),row(t, 3, reset))}) {
                reject(db, image(at, "anthropic").put("five_hour", bad));
            }
            reject(db, image(at, "codex").put("epoch", t).put("five_hour", good));
            assertEquals(0, count(db, "subscription_plan"));
            SyncImage.merge(db, image(at, "anthropic").put("five_hour", good));
            assertEquals(0, count(db, "usage"));
            List<long[]> rows = store.loadFive();
            assertEquals(2, rows.size());
            assertArrayEquals(new long[]{t, Double.doubleToLongBits(0), reset}, rows.get(0));
            assertArrayEquals(new long[]{t+300, Double.doubleToLongBits(12.345678901234), reset}, rows.get(1));
            String tag = SyncImage.request(db);
            assertTrue(tag.endsWith(IMAGE));
            JSONObject ack = new JSONObject().put("protocol", 2).put("failed", 0).put("unchanged", true)
                .put("more", false).put("next", "").put("generation", IMAGE).put("collected", at)
                .put("frozen", at).put("epoch", at-WINDOW-86400);
            SyncImage.confirm(db, tag, ack);
            try { SyncImage.confirm(db, tag, ack.put("five_hour", good)); fail("data on unchanged"); }
            catch (IOException expected) {}
            JSONObject head = image(at, "anthropic").put("sizes", row(1,0,0,0,1,0)).put("total", 2)
                .put("samples", row(row(t, 41, t+604800))).put("more", true)
                .put("five_hour", row(row(at, 100, at+1))).put("next", "ledger-"+IMAGE+"-1");
            String job = head.getString("next");
            JSONObject tail = image(at, "anthropic").put("sizes", head.getJSONArray("sizes")).put("total", 2)
                .put("offset", 1).put("actors", row(IMAGE)).put("ledger", row(row(t,"hour","a",id(0),"chat",
                    "m","assinatura","auxiliar",1,2,3,0,0,JSONObject.NULL,t,at,JSONObject.NULL)));
            SyncImage.merge(db, head);
            assertEquals(job, SyncImage.request(db));
            assertEquals(2, store.loadFive().size());
            assertEquals(0, count(db, "usage"));
            assertEquals(1, count(db, "incoming_five_hour"));
            reject(db, tail.put("five_hour", good));
            tail.remove("five_hour");
            SyncImage.expired(db, job+"0");
            assertEquals(job, SyncImage.request(db));
            SyncImage.expired(db, job);
            assertEquals(0, count(db, "incoming_five_hour"));
            assertEquals(tag, SyncImage.request(db));
            SyncImage.merge(db, head);
            SyncImage.prune(db, at+901);
            assertEquals(0, count(db, "transfer"));
            assertEquals(0, count(db, "incoming_five_hour"));
            assertEquals(2, store.loadFive().size());
            SyncImage.merge(db, head);
            db.execSQL("DELETE FROM incoming_five_hour");
            reject(db, tail);
            assertEquals(2, store.loadFive().size());
            SyncImage.expired(db, job);
            SyncImage.merge(db, head);
            SyncImage.merge(db, tail);
            assertEquals(1, count(db, "ledger WHERE actor='"+IMAGE+"'"));
            assertEquals(1, count(db, "usage WHERE u=41"));
            assertEquals(0, count(db, "incoming_five_hour"));
            assertEquals(1, store.loadFive().size());
            assertArrayEquals(new long[]{at, Double.doubleToLongBits(100), at+1}, store.loadFive().get(0));
            assertEquals(at+WINDOW, SyncImage.nextPrune(db));
            SyncImage.prune(db, at+WINDOW);
            assertEquals(1, count(db, "five_hour"));
            SyncImage.prune(db, at+WINDOW+1);
            assertEquals(0, count(db, "five_hour"));
            assertEquals(0, count(db, "applied"));
            assertEquals(1, count(db, "usage"));
            SyncImage.merge(db, image(at, "anthropic").put("five_hour", good));
            SyncImage.merge(db, image(at, "anthropic"));
            assertTrue(store.loadFive().isEmpty());
            db.execSQL("DELETE FROM subscription_plan");
            SyncImage.merge(db, image(at, "codex").put("five_hour", good));
            assertEquals(2, store.loadFive().size());
        } finally {
            db.endTransaction(); // deliberately roll back all synthetic images
        }
        assertEquals(before, SyncImage.request(db));
        System.out.println("Short sync V2 validation/atomicity/expiry PASS");
    }
}
