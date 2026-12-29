package br.com.tchello.pace;

import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import java.io.IOException;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class WeeklyHintSyncTest {
    private SQLiteDatabase db;
    private final long now = System.currentTimeMillis()/1000;
    private void setup() {
        Journal.setup(db, RuntimeEnvironment.getApplication().getSharedPreferences("hint-test", Context.MODE_PRIVATE));
    }
    @Before public void open() { db=SQLiteDatabase.create(null); setup(); }
    @After public void close() { db.close(); }
    private long rows(String where) {
        return DatabaseUtils.longForQuery(db,"SELECT count(*) FROM "+where,null);
    }
    private JSONObject page(int offset, boolean more) throws Exception {
        JSONObject p=first(now-90000,false).put("collected",now).put("generation",IMAGE).put("frozen",now);
        p.getJSONObject("pace2").put("provider","codex");
        int total=more ? 2 : offset+1;
        return p.put("sizes",row(0,0,0,0,total,0)).put("total",total).put("offset",offset)
            .put("more",more).put("next",more ? "ledger-"+IMAGE+"-1" : "")
            .put("ledger",row(row(now,"hour","perfil",id(offset),"chat","gpt-5","assinatura",
                "principal",1,100,40,0,0,0,now,now,more ? 0.75 : JSONObject.NULL)))
            .put("weekly_hint",row(more ? 0.75 : 1.5));
    }
    private void merge(JSONObject p) throws Exception {
        db.beginTransaction();
        try { SyncImage.merge(db,p); db.setTransactionSuccessful(); }
        finally { db.endTransaction(); }
    }
    private void reject(JSONObject p) throws Exception {
        assertThrows(IOException.class,()->merge(p));
    }
    @Test public void atomicHintsAndLegacyReplacement() throws Exception {
        JSONObject p=page(0,false).put("five_hour",row(row(now-300,0,now+3600),row(now,4,now+3600)))
            .put("actors",row("")).put("short_pp",row(2));
        merge(p);
        assertEquals(1,rows("ledger WHERE pp IS NULL AND weekly_hint=1.5 AND short_pp=2 AND actor=''"));
        JSONObject ack=new JSONObject().put("unchanged",true).put("more",false).put("protocol",2)
            .put("failed",0).put("next","").put("generation",IMAGE).put("epoch",now-90000)
            .put("collected",now).put("frozen",now);
        db.beginTransaction();
        try {
            String job=SyncImage.request(db);
            SyncImage.confirm(db,job,ack);
            assertThrows(IOException.class,()->SyncImage.confirm(db,job,ack.put("weekly_hint",row())));
        } finally { db.endTransaction(); }
        merge(page(0,true)); setup();
        JSONObject tail=page(1,false);
        tail.remove("weekly_hint"); reject(tail);
        assertEquals(1,rows("ledger WHERE pp IS NULL AND weekly_hint=1.5"));
        assertEquals(1,rows("incoming_ledger WHERE pp=.75 AND weekly_hint=pp"));
        merge(tail.put("weekly_hint",row(100)));
        assertEquals(1,rows("ledger WHERE pp=.75 AND weekly_hint=pp"));
        assertEquals(1,rows("ledger WHERE pp IS NULL AND weekly_hint=100 AND short_pp IS NULL"));
        JSONObject legacy=page(0,false); legacy.remove("weekly_hint"); merge(legacy);
        assertEquals(1,rows("ledger WHERE weekly_hint IS NULL AND pp IS NULL"));
        assertTrue(SyncImage.request(db).endsWith(IMAGE));
    }
    @Test public void emptyVectorStillDistinguishesTheNewProtocol() throws Exception {
        JSONObject p=page(0,false).put("weekly_hint",row(JSONObject.NULL));
        merge(p); setup(); assertEquals(1,rows("weekly_capability"));
        p.remove("weekly_hint"); merge(p); assertEquals(0,rows("weekly_capability"));
    }
    @Test public void invalidHintsDoNotPublish() throws Exception {
        for(Object wrong:new Object[]{JSONObject.NULL,row(),row(1,2),row(true),row("1"),row(0),row(-1),row(101)})
            reject(page(0,false).put("weekly_hint",wrong));
        for(Object[] change:new Object[][]{{4,"avulso"},{6,"não confirmado"},{8,0},{9,JSONObject.NULL},
                {13,41},{16,1.49}}) {
            JSONObject p=page(0,false);
            p.getJSONArray("ledger").getJSONArray(0).put((int)change[0],change[1]); reject(p);
        }
        JSONObject p=page(0,false); p.getJSONObject("pace2").remove("provider"); reject(p);
        p.getJSONObject("pace2").put("provider","anthropic"); reject(p);
        assertEquals(0,rows("ledger")); assertEquals(0,rows("applied"));
    }
    @Test public void upgradeAfterFailed180RefreshPublishesAllPages() throws Exception {
        JSONObject saved=page(0,false); saved.remove("weekly_hint"); merge(saved);
        // 1.8.0 upgraded both V2 ledgers but missed the capability table.
        db.execSQL("DROP TABLE weekly_capability");
        db.execSQL("DELETE FROM applied");
        setup();
        assertEquals(SyncImage.START,SyncImage.request(db));
        assertEquals(1,rows("last_good"));
        merge(page(0,true)); setup();
        assertEquals(1,rows("ledger WHERE weekly_hint IS NULL"));
        merge(page(1,false)); setup();
        assertEquals(1,rows("weekly_capability"));
        assertEquals(1,rows("ledger WHERE pp=.75 AND weekly_hint=pp"));
        assertEquals(1,rows("ledger WHERE pp IS NULL AND weekly_hint=1.5"));
        assertTrue(SyncImage.request(db).endsWith(IMAGE));
    }
    @Test public void upgradeResumesLegacyButRequiresFullReplay() throws Exception {
        JSONObject legacy=page(0,false); legacy.remove("weekly_hint"); merge(legacy);
        JSONObject head=page(0,true); head.remove("weekly_hint"); merge(head);
        db.execSQL("DROP TABLE weekly_capability");
        for(String table:new String[]{"ledger","incoming_ledger"})
            db.execSQL("ALTER TABLE "+table+" DROP COLUMN weekly_hint");
        setup();
        assertEquals(0,rows("applied"));
        assertEquals(1,rows("ledger WHERE weekly_hint IS NULL"));
        assertEquals(head.getString("next"),SyncImage.request(db));
        JSONObject tail=page(1,false); tail.remove("weekly_hint"); merge(tail);
        assertEquals(1,rows("ledger WHERE pp=.75 AND weekly_hint IS NULL"));
        assertEquals(SyncImage.START,SyncImage.request(db));
        merge(page(0,false)); setup();
        assertTrue(SyncImage.request(db).endsWith(IMAGE));
    }
}
