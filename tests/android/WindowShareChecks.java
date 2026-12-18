package br.com.tchello.pace;

import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;
import android.database.sqlite.SQLiteDatabase;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;

/** Independent estimates, atomic publication, legacy fallback and retention. */
final class WindowShareChecks {
    private static JSONObject page(long now, long t) throws Exception {
        JSONObject p=first(t-90000,false).put("collected",now).put("generation",IMAGE).put("frozen",now);
        p.getJSONObject("pace2").put("provider","codex");
        p.put("five_hour",row(row(t-300,0,t+7200),row(t,5,t+7200)))
            .put("samples",row(row(t-300,12,t+432000),row(t,13,t+432000)))
            .put("actors",row("")).put("short_pp",row(3.25)).put("sizes",row(2,0,0,0,1,0))
            .put("total",3).put("ledger",row(row(t,"hour","perfil",id(0),"chat","gpt-5","assinatura",
                "principal",1,100,40,0,0,0,t,t,0.75)));
        return p;
    }
    private static void reject(SQLiteDatabase db, JSONObject p) throws Exception {
        db.execSQL("SAVEPOINT invalid_share");
        try {SyncImage.merge(db,p);fail("invalid short share");}
        catch(IOException expected) { /* invalid image */ }
        finally {db.execSQL(";ROLLBACK TO invalid_share");db.execSQL("RELEASE invalid_share");}
    }
    private static void frozen(NativeRender n,long now) throws Exception {
        SQLiteDatabase db=n.a.s.db;
        long delta=now/300*300-FrozenPages.STAMP;
        for(String raw:FrozenPages.PAGES){
            JSONObject p=new JSONObject(raw);
            for(String field:new String[]{"epoch","collected"})p.put(field,p.getLong(field)+delta);
            for(String series:new String[]{"samples","five_hour","ledger"}){
                JSONArray rows=p.optJSONArray(series);if(rows==null)continue;
                for(int i=0;i<rows.length();i++){
                    JSONArray row=rows.getJSONArray(i);
                    for(int j:series.equals("ledger")?new int[]{0,14,15}:new int[]{0,2})row.put(j,row.getLong(j)+delta);
                }
            }
            SyncImage.merge(db,p);
            if(p.getBoolean("more"))assertEquals(0,n.a.count("ledger"));
        }
        assertEquals(12,n.a.count("ledger"));
        assertEquals(3,n.a.count("ledger WHERE id='00000000000a' AND short_pp=pp*2"));
        assertEquals(2,n.a.count("ledger WHERE id='00000000000a' AND length(actor)=32"));
        assertEquals(1,n.a.count("ledger WHERE actor='' AND pp=.5 AND short_pp=1"));
        assertEquals(9,n.a.count("ledger WHERE pp IS NULL AND short_pp IS NULL"));
    }
    static void run(NativeRender n)throws Exception {
        SQLiteDatabase db=n.a.s.db;
        long now=System.currentTimeMillis()/1000,t=now/300*300-300;
        db.beginTransaction();
        try {
            db.execSQL("SAVEPOINT frozen_pages");
            for(String table:new String[]{"transfer","pace2","applied","subscription_plan","ledger"})db.execSQL("DELETE FROM "+table);
            frozen(n,now);
            db.execSQL(";ROLLBACK TO frozen_pages");db.execSQL("RELEASE frozen_pages");
            for(String table:new String[]{"transfer","pace2","applied","subscription_plan"})db.execSQL("DELETE FROM "+table);
            SyncImage.merge(db,page(now,t));
            assertEquals(1,n.a.count("ledger WHERE pp=.75 AND short_pp=3.25 AND actor=''"));
            db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{t,t+1,1,t+3600,80,"test",1,9,t+432000,87});
            JSONObject correction=page(now,t);correction.getJSONArray("samples").getJSONArray(1).put(1,0);
            SyncImage.merge(db,correction);SyncImage.merge(db,page(now,t));
            assertEquals(1,n.a.count("issued WHERE t="+t+" AND balance IS NULL"));
            for(Object bad:new Object[]{false,"1",-0.5,5.01,101.0})reject(db,page(now,t).put("short_pp",row(bad)));
            reject(db,page(now,t).put("short_pp",row()));
            reject(db,page(now,t).put("five_hour",row(row(t-300,3,t+7200),row(t,5,t+7200))));
            JSONObject reset=page(now,t).put("five_hour",row(row(t-600,80,t+7200),row(t-300,0,t+7200),row(t,5,t+7200)));
            reset.getJSONArray("ledger").getJSONArray(0).put(0,t-400).put(14,t-400).put(15,t-400);
            reject(db,reset);
            JSONObject noSeries=page(now,t);noSeries.remove("five_hour");reject(db,noSeries);
            JSONObject wrong=page(now,t);wrong.getJSONArray("ledger").getJSONArray(0).put(6,"outro provedor").put(16,JSONObject.NULL);reject(db,wrong);
            JSONObject ack=new JSONObject().put("protocol",2).put("unchanged",true).put("more",false).put("next","")
                .put("failed",0).put("epoch",t-90000).put("collected",now).put("frozen",now).put("generation",IMAGE).put("short_pp",row());
            try {SyncImage.confirm(db,SyncImage.request(db),ack);fail("shares on unchanged");}catch(IOException expected){}
            JSONObject head=page(now,t).put("ledger",row()).put("actors",row()).put("short_pp",row())
                .put("more",true).put("next","ledger-"+IMAGE+"-2");
            SyncImage.merge(db,head);
            JSONObject tail=page(now,t).put("offset",2).put("samples",row());tail.remove("five_hour");tail.remove("short_pp");
            reject(db,tail);assertEquals(1,n.a.count("ledger WHERE short_pp=3.25"));
            SyncImage.merge(db,tail.put("short_pp",row(4.25)));
            assertEquals(1,n.a.count("ledger WHERE pp=.75 AND short_pp=4.25"));
            SyncImage.prune(db,t+70L*86400+1);
            assertEquals(1,n.a.count("ledger WHERE pp=.75 AND short_pp IS NULL"));
            JSONObject legacy=page(now,t);legacy.remove("short_pp");SyncImage.merge(db,legacy);
            assertEquals(1,n.a.count("ledger WHERE pp=.75 AND short_pp IS NULL"));
        } finally {db.endTransaction();}
    }
}
