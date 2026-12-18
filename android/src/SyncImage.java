package br.com.tchello.pace;

import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.IOException;
import java.util.Collections;

/** A signed cursor names an immutable bridge image. Stage in the same SQLite
 * transaction as its checkpoint; expose none of it until all counts match. */
final class SyncImage {
    static final String START = "v2-start";
    private static final String[] keys = {"samples","activity","details","archive","ledger","labels"};
    private static final String[] tables = {"usage","act","detail","archive","ledger","labels"};
    // n = non-negative integer, ? = nullable counter, p = nullable estimate
    private static final String[] types = {"ndn","nsssn","nnssssssnnnnnn","nssssn","nsssssss??????nnp","sslsln"};

    static void setup(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS ledger(t INTEGER,span TEXT,a TEXT,id TEXT,k TEXT,model TEXT,origin TEXT,task TEXT,"+
            "calls INTEGER,inp INTEGER,outp INTEGER,rd INTEGER,wr INTEGER,reason INTEGER,first_at INTEGER,last_at INTEGER,pp REAL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS ledger_day ON ledger(t,a,id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS ledger_interval ON ledger(first_at,last_at)");
        db.execSQL("CREATE TABLE IF NOT EXISTS transfer(single INTEGER PRIMARY KEY,job TEXT,sizes TEXT,meta TEXT,at INTEGER)");
        db.execSQL("CREATE TABLE pace2(single INTEGER PRIMARY KEY,epoch INTEGER,attempts INTEGER,observed INTEGER,estimate REAL,estimated_at INTEGER,status TEXT,collected INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS receipt(single INTEGER PRIMARY KEY,summary TEXT)");
        db.execSQL("CREATE TABLE IF NOT EXISTS last_good(single INTEGER PRIMARY KEY,at INTEGER)");
        db.execSQL("CREATE TABLE IF NOT EXISTS labels(a TEXT,id TEXT,title TEXT,channel TEXT,routine TEXT,delegates INTEGER,PRIMARY KEY(a,id))");
    }

    static String cursor(SQLiteDatabase db) {
        try(Cursor c=db.rawQuery("SELECT job FROM transfer WHERE single=1",null)) {
            return c.moveToFirst()?c.getString(0):START;
        }
    }

    private static String conditional(long epoch,long at,String generation) {
        return START+"-"+epoch+"-"+at+"-"+generation;
    }

    // Only the receipt transaction writes this tag. A checkpoint wins.
    static String request(SQLiteDatabase db) {
        String job=cursor(db);
        if(!START.equals(job))return job;
        try(Cursor c=db.rawQuery("SELECT epoch,collected,generation FROM applied JOIN pace2 USING(single,epoch,collected) "+
                "JOIN last_good USING(single) JOIN receipt USING(single) WHERE single=1 AND at=collected",null)) {
            if(!c.moveToFirst())return START;
            String tag=c.getString(2);
            return tag!=null && tag.matches("[a-f0-9]{32}")?conditional(c.getLong(0),c.getLong(1),tag):START;
        }
    }

    static void confirm(SQLiteDatabase db,String job,JSONObject data) throws Exception {
        require(db.inTransaction() && Boolean.TRUE.equals(data.get("unchanged")) && Boolean.FALSE.equals(data.get("more")));
        require(count(data.get("protocol"))==2 && count(data.get("failed"))==0 && "".equals(data.get("next")));
        require(data.get("generation") instanceof String && data.getString("generation").matches("[0-9a-f]{32}"));
        long epoch=count(data.get("epoch")),at=count(data.get("collected")),now=System.currentTimeMillis()/1000;
        require(epoch>0 && epoch<=at && at<=now+90 && now-at<=900 && Math.abs(now-count(data.get("frozen")))<=90);
        require(job.equals(conditional(epoch,at,data.getString("generation"))) && job.equals(request(db)));
        for(String key:keys)require(!data.has(key));
        require(!data.has("image") && !data.has("expired") && !data.has("pace2"));
    }

    static void expired(SQLiteDatabase db,String job) {
        db.beginTransaction();
        try {
            if(cursor(db).equals(job) && !START.equals(job))discard(db);
            db.setTransactionSuccessful();
        } finally {db.endTransaction();}
    }

    private static void discard(SQLiteDatabase db) {
        db.execSQL("DELETE FROM transfer");
        for(String table:tables)db.execSQL("DELETE FROM incoming_"+table);
    }

    private static final long WINDOW=90L*86400;
    static long nextPrune(SQLiteDatabase db) {
        // Inclusive last valid second. All forecast/issued rows come from usage.
        return DatabaseUtils.longForQuery(db,"SELECT coalesce(min(x)+"+WINDOW+",9223372036854775807) FROM ("+
            "SELECT min(t) x FROM usage UNION ALL SELECT min(t) FROM act UNION ALL SELECT min(t) FROM detail "+
            "UNION ALL SELECT min(t) FROM archive UNION ALL SELECT min(first_at) FROM ledger "+
            "UNION ALL SELECT observed FROM pace2 WHERE observed>0 UNION ALL SELECT estimated_at FROM pace2 WHERE estimated_at>0 "+
            "UNION ALL SELECT at FROM last_good UNION ALL SELECT at+900-"+WINDOW+" FROM transfer)",null);
    }

    static void prune(SQLiteDatabase db,long now) {
        long cutoff=now-WINDOW;
        if(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM transfer WHERE at<"+(now-900),null)>0)discard(db);
        long before=DatabaseUtils.longForQuery(db,"SELECT total_changes()",null);
        for(String table:new String[]{"usage","act","detail","archive","forecast","issued"})
            db.execSQL("DELETE FROM "+table+" WHERE t<"+cutoff);
        db.execSQL("DELETE FROM ledger WHERE first_at<"+cutoff);
        // Child-only labels may have no visible parent row. This deterministic
        // filter is part of applying the image, not a time-based invalidation.
        boolean removed=DatabaseUtils.longForQuery(db,"SELECT total_changes()",null)!=before;
        db.execSQL("DELETE FROM labels WHERE (a,id) NOT IN (SELECT a,id FROM ledger UNION SELECT a,id FROM archive UNION SELECT a,id FROM act UNION SELECT a,id FROM detail)");
        before=DatabaseUtils.longForQuery(db,"SELECT total_changes()",null);
        // Keep the fixed epoch and replay fence even after the last row expires.
        db.execSQL("UPDATE pace2 SET observed=0,attempts=0 WHERE observed>0 AND observed<"+cutoff);
        db.execSQL("UPDATE pace2 SET estimate=NULL,estimated_at=0 WHERE estimated_at>0 AND estimated_at<"+cutoff);
        db.execSQL("UPDATE pace2 SET status='' WHERE collected<"+cutoff);
        db.execSQL("DELETE FROM last_good WHERE at<"+cutoff);
        db.execSQL("DELETE FROM receipt WHERE NOT EXISTS(SELECT 1 FROM last_good)");
        if(removed || DatabaseUtils.longForQuery(db,"SELECT total_changes()",null)!=before)db.execSQL("DELETE FROM applied");
    }

    private static void require(boolean ok) throws IOException {
        if(!ok)throw new IOException("Imagem parcial ou incompatível");
    }

    private static long count(Object value) throws IOException {
        require(value instanceof Integer || value instanceof Long);
        long n=((Number)value).longValue(); require(n>=0); return n;
    }

    private static void insert(SQLiteDatabase db,int index,JSONArray rows,long epoch,long at) throws Exception {
        if(rows.length()==0)return;
        String format=types[index];
        String args=String.join(",",Collections.nCopies(format.length(),"?"));
        String sql="INSERT INTO incoming_"+tables[index]+" VALUES("+args+")";
        try(SQLiteStatement st=db.compileStatement(sql)) {
            for(int i=0;i<rows.length();i++) {
                JSONArray r=rows.getJSONArray(i); require(r.length()==format.length());
                for(int j=0;j<format.length();j++) {
                    Object v=r.get(j); char type=format.charAt(j);
                    if((type=='?'||type=='p') && r.isNull(j))st.bindNull(j+1);
                    else if(type=='s'||type=='l') {
                        require(v instanceof String && ((String)v).length()<=(type=='l'?320:128));
                        if(index==5)require(((String)v).codePoints().noneMatch(ch->Character.isISOControl(ch)||
                            (Character.getType(ch)==Character.FORMAT && ch!=0x200c && ch!=0x200d)));
                        st.bindString(j+1,(String)v);
                    } else if(type=='p'||type=='d') {
                        require(v instanceof Number);
                        double d=((Number)v).doubleValue(); require(d>=0 && d<=100);
                        st.bindDouble(j+1,d);
                    } else st.bindLong(j+1,count(v));
                }
                if(index<4){
                    long stamp=r.getLong(index==2?1:0);
                    require(stamp>epoch && stamp<=at);
                }
                if(index==5)require(!r.getString(0).isEmpty() && r.getString(1).matches("[0-9a-f]{12}") && r.getLong(5)<=Integer.MAX_VALUE);
                if(index==4) {
                    long t=r.getLong(0),a=r.getLong(14),b=r.getLong(15);
                    String span=r.getString(1);
                    // t is the calendar bucket, not the start of consumption.
                    require(a>epoch && a<=b && b<=at && (span.equals("unknown")?t==0:
                        t>epoch && t<=a && ((span.equals("hour") && b-t<3600)||(span.equals("day") && b-t<90000))));
                    require(r.isNull(16)||r.getString(6).equals("assinatura"));
                }
                st.executeInsert();
            }
        }
    }

    static void merge(SQLiteDatabase db,JSONObject page) throws Exception {
        require(db.inTransaction());
        require(!page.has("unchanged") && !page.has("expired"));
        require(count(page.get("protocol"))==2 && count(page.get("failed"))==0);
        require(page.get("image") instanceof String);
        String image=page.getString("image"); require(image.matches("[0-9a-f]{32}"));
        long total=count(page.get("total")),offset=count(page.get("offset")),end=offset;
        JSONArray sizes=page.getJSONArray("sizes"); int fields=sizes.length();
        require(fields==keys.length && offset<=total);
        long now=System.currentTimeMillis()/1000;
        long at=count(page.get("collected")),epoch=count(page.get("epoch"));
        if(page.has("frozen")) {
            long frozen=count(page.get("frozen")); require(frozen<=now+90 && now-frozen<=600);
        }
        String generation=null;
        if(page.has("generation")) {
            require(page.get("generation") instanceof String && page.has("frozen"));
            generation=page.getString("generation");require(generation.matches("[a-f0-9]{32}"));
        }
        require(epoch>0 && epoch<=at && at<=now+90 && now-at<=900);
        try(Cursor c=db.rawQuery("SELECT epoch,collected FROM pace2 WHERE single=1",null)) {
            if(c.moveToFirst())require(epoch==c.getLong(0) && at>=c.getLong(1));
        }
        JSONObject meta=page.getJSONObject("pace2");
        Object source=meta.has("provider")?meta.get("provider"):"codex";
        require("codex".equals(source)||"anthropic".equals(source)||"none".equals(source));
        String provider=(String)source;
        try(Cursor c=db.rawQuery("SELECT provider FROM subscription_plan WHERE single=1",null)){
            if(c.moveToFirst())require(provider.equals(c.getString(0)));
        }
        if("none".equals(provider))require(count(sizes.get(0))==0);
        Object costing=meta.has("cost_model")?meta.get("cost_model"):"";
        boolean claude="anthropic".equals(provider)&&"claude-v1".equals(costing);
        require(claude||"".equals(costing));
        boolean costAllowed=claude||"codex".equals(provider);
        if(!costAllowed)require(meta.isNull("estimate"));
        long attempts=count(meta.get("attempts")),observed=count(meta.get("observed"));
        long estimated=count(meta.get("estimated_at"));
        require((attempts==0 && observed==0)||(attempts>0 && observed>epoch && observed<=at));
        require(meta.has("estimate"));
        Double estimate=null;
        if(!meta.isNull("estimate")){
            require(meta.get("estimate") instanceof Number);
            estimate=((Number)meta.get("estimate")).doubleValue();
            require(estimate>=0 && estimate<=100 && estimated>epoch && estimated<=at);
        }else require(estimated==0);
        require(meta.get("status") instanceof String);
        String status=meta.getString("status");
        require(status.length()<=256 && status.codePoints().noneMatch(Character::isISOControl));
        String stamp=epoch+":"+at+":"+attempts+":"+observed+":"+estimate+":"+estimated+":"+status;
        if(!"codex".equals(provider))stamp="p:"+provider+":"+stamp;
        if(claude)stamp="claude-v1:"+stamp;
        if(generation!=null)stamp="g:"+generation+":"+page.get("frozen")+":"+stamp;
        String base="ledger-"+image+"-";
        require(cursor(db).equals(offset==0?START:base+offset));
        if(offset!=0)try(Cursor c=db.rawQuery("SELECT sizes,meta FROM transfer WHERE single=1",null)) {
            require(c.moveToFirst() && sizes.toString().equals(c.getString(0)) && stamp.equals(c.getString(1)));
        }
        long expected=0;
        for(int i=0;i<fields;i++) {
            long start=expected;
            expected=Math.addExact(expected,count(sizes.get(i)));
            if(offset==0) {
                db.execSQL("CREATE TABLE IF NOT EXISTS incoming_"+tables[i]+" AS SELECT * FROM "+tables[i]+" WHERE 0");
                db.execSQL("DELETE FROM incoming_"+tables[i]);
            }
            JSONArray rows=page.getJSONArray(keys[i]);
            if(rows.length()>0)require(end>=start && end<expected);
            end=Math.addExact(end,rows.length()); require(end<=total && (rows.length()==0 || end<=expected));
            insert(db,i,rows,epoch,at);
        }
        require(expected==total && (end>offset || total==0));
        require(page.get("more") instanceof Boolean && page.getBoolean("more")== (end<total));
        require((end<total?base+end:"").equals(page.get("next")));
        if(end<total) {
            db.execSQL("INSERT OR REPLACE INTO transfer VALUES(1,?,?,?,?)",new Object[]{base+end,sizes.toString(),stamp,at});
            return;
        }
        require(page.get("coverage_summary") instanceof String);
        if(!costAllowed)require(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM incoming_ledger WHERE pp IS NOT NULL",null)==0);
        if(claude){
            if(estimate!=null)require(sizes.getLong(0)>0);
            if(sizes.getLong(0)<2)require(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM incoming_ledger WHERE pp IS NOT NULL",null)==0);
        }
        db.execSQL("INSERT OR REPLACE INTO cost_source VALUES(1,?)",new Object[]{costing});
        String text=page.getString("coverage_summary");require(text.length()<=512);
        for(int i=0;i<fields;i++) {
            String name=tables[i];
            require(DatabaseUtils.longForQuery(db,"SELECT count(*) FROM incoming_"+name,null)==sizes.getLong(i));
            db.execSQL("DELETE FROM "+name);
            db.execSQL("INSERT INTO "+name+" SELECT * FROM incoming_"+name);
            db.execSQL("DELETE FROM incoming_"+name);
        }
        db.execSQL("DELETE FROM transfer");
        for(String table:new String[]{"forecast","issued"})
            db.execSQL("DELETE FROM "+table+" WHERE t NOT IN (SELECT t FROM usage)");
        db.execSQL("INSERT OR REPLACE INTO pace2 VALUES(1,?,?,?,?,?,?,?)",new Object[]{epoch,attempts,observed,estimate,estimated,status,at});
        db.execSQL("INSERT OR REPLACE INTO subscription_plan VALUES(1,?)",new Object[]{provider});
        db.execSQL("INSERT OR REPLACE INTO receipt VALUES(1,?)",new Object[]{text});
        db.execSQL("INSERT OR REPLACE INTO last_good VALUES(1,?)",new Object[]{at});
        db.execSQL("DELETE FROM applied");
        if(generation!=null)db.execSQL("INSERT INTO applied VALUES(1,?,?,?)",new Object[]{epoch,at,generation});
        prune(db,now);
    }
}