package br.com.tchello.pace;
import android.database.*;
import android.database.sqlite.SQLiteDatabase;
import org.json.*;
import java.util.*;
class Journal {
 static void setup(SQLiteDatabase db,android.content.SharedPreferences pref){
  db.beginTransaction();
  try{
   long version=DatabaseUtils.longForQuery(db,"PRAGMA user_version",null);
   if(version>2)throw new IllegalStateException("Cache incompatível");
   if(version<2){
    // Clear display mirrors before committing the marker. A crash retries the
    // migration. Link credentials, appearance and pending control job stay put.
    if(!pref.edit().remove("coverage_summary").remove("last_good").remove("last_sync").remove("partial").commit())
     throw new IllegalStateException("Cache indisponível");
    if(DatabaseUtils.longForQuery(db,"PRAGMA secure_delete=ON",null)!=1)throw new IllegalStateException();
    for(String table:new String[]{"usage","act","detail","archive","ledger","labels","forecast","issued",
        "saved_ledger","legacy_detail","legacy_usage","legacy_act","transfer","receipt","last_good","pace2",
        "incoming_usage","incoming_act","incoming_detail","incoming_archive","incoming_ledger","incoming_labels"})
     db.execSQL("DROP TABLE IF EXISTS "+table);
    create(db);
    db.execSQL("PRAGMA user_version=2");
   }
   db.execSQL("CREATE TABLE IF NOT EXISTS subscription_plan(single INTEGER PRIMARY KEY,provider TEXT NOT NULL)");
   db.execSQL("CREATE TABLE IF NOT EXISTS cost_source(single INTEGER PRIMARY KEY,model TEXT NOT NULL)");
   // A previous V2 snapshot is always from the original Codex bridge.
   db.execSQL("INSERT OR IGNORE INTO subscription_plan SELECT single,'codex' FROM pace2 WHERE single=1");
   // Additive upgrade: never rebuild an existing V2 cache or its checkpoint.
   db.execSQL("CREATE TABLE IF NOT EXISTS applied(single INTEGER PRIMARY KEY,epoch INTEGER,collected INTEGER,generation TEXT)");
   db.setTransactionSuccessful();
  }finally{db.endTransaction();}
 }
 private static void create(SQLiteDatabase db){
  db.execSQL("CREATE TABLE usage(t INTEGER PRIMARY KEY,u REAL,r INTEGER)");
  db.execSQL("CREATE TABLE act(t INTEGER,a TEXT,id TEXT,k TEXT,n INTEGER,PRIMARY KEY(t,a,id))");
  db.execSQL("CREATE TABLE forecast(t INTEGER,h INTEGER,v REAL,m TEXT,PRIMARY KEY(t,h))");
  SyncImage.setup(db);
  db.execSQL("create table if not exists archive(t integer,a text,id text,k text,model text,n integer,primary key(t,a,id))");
  db.execSQL("create table if not exists detail(seq integer primary key,t integer,a text,id text,k text,model text,origin text,task text,calls integer,inp integer,outp integer,rd integer,wr integer,reason integer)");
  db.execSQL("create index if not exists day_idx on detail(t)");
  db.execSQL("create table if not exists issued(t integer,issued_at integer,h integer,due integer,v real,m text,lo real,hi real,renewal integer,balance real,primary key(t,h))");
 }
 static void merge(SQLiteDatabase db,JSONObject j)throws Exception{
  SyncImage.merge(db,j);
 }
 static void issue(SQLiteDatabase db,Pace p,int h,double[] q,String model){
  long now=System.currentTimeMillis()/1000,due=p.t+h*3600L;
  if(now<p.t||now-p.t>900||now>=due||due>=p.reset||q==null)return;
  db.execSQL("insert or ignore into issued values(?,?,?,?,?,?,?,?,?,?)",new Object[]{p.t,now,h,due,p.left-q[1],model,q[0],q[2],p.reset,p.left});
 }
 static boolean stats(Main a,long from){
  String col=new String[]{"id","a","id","model"}[a.group];String kind=a.group==0?" and k='chat'":a.group==2?" and k='rotina'":"";
  String[] args={""+from,""+(from+86400)};
  try(Cursor c=a.s.db.rawQuery("select "+col+",origin,sum(inp),sum(outp),sum(rd),sum(wr),sum(reason),sum(case when task='principal' then calls else 0 end),sum(case when task='auxiliar' then calls else 0 end) from detail where t>=? and t<?"+kind+" group by 1,2 order by sum(inp+outp) desc limit 30",args)){
   if(c.getCount()==0)return false;
   a.line("Tokens registrados",18);a.line("Contadores do Hermes por intervalo de coleta. Tokens não medem a parcela da franquia.",14);
   while(c.moveToNext()){
    a.line((col.equals("id")?"#":"")+c.getString(0)+" · "+c.getString(1),17);
    a.line(String.format(Locale.forLanguageTag("pt-BR"),"%,d entrada · %,d saída\nCache: %,d lidos · %,d gravados\nRaciocínio: %,d\nChamadas: %,d principais · %,d auxiliares",c.getLong(2),c.getLong(3),c.getLong(4),c.getLong(5),c.getLong(6),c.getLong(7),c.getLong(8)),14);
   }return true;
  }
 }
}