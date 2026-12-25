package br.com.tchello.pace;

import android.os.Bundle;
import android.database.DatabaseUtils;
import android.graphics.Color;
import java.util.*;
import org.json.*;

/** Synthetic-only Activity. Its QA manifest has no INTERNET permission. */
public final class PaceFixture extends Main {
    static final long DAY=Screen.day(System.currentTimeMillis()/1000)-1, MIDNIGHT=Screen.start(DAY);
    static final long NOW=MIDNIGHT+86400, RESET=NOW+172800, BEGIN=RESET-604800;
    static final String IMAGE="0192837465abcdef0192837465abcdef";
    static final String[] AGENT={"aurora","atlas","orion","lince","brisa"};
    static final String[] MODELS={"modelo-grande","modelo-mini","modelo-rápido"};
    static final String TITLE="Revisão do caderno de física", ROUTINE="Resumo diário";
    static String id(int i){return String.format(Locale.ROOT,"a1b2%08x",i);}
    static String agent(int i){return AGENT[i%AGENT.length];}
    int authAttempts;
    int refreshes;
    boolean disconnected;
    long displayTime=NOW;
    @Override public long now(){return displayTime;}
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (!getPackageName().equals("br.com.tchello.pace.bench")) throw new AssertionError();
        if (getIntent().getBooleanExtra("violet",false)) {
            accent=Color.parseColor(dark?"#D2BBFF":"#62439D");
            panel=Screen.blend(bg,accent,dark?.095f:.055f);
            tint=Screen.blend(bg,accent,dark?.16f:.10f);
            soft=Color.parseColor(dark?"#48366C":"#EADCFF");
            track=Screen.blend(panel,fg,.17f);disk=dark?Screen.blend(tint,fg,.18f):Color.WHITE;
        }
        // seed() deliberately closes/reopens the fixture store. A recreated Activity
        // must use its live database, not the original (closed) ViewModel handle.
        if(b!=null && b.getBoolean("retain-transport")){
            // The new Activity also runs the real worker, never a live transport.
            s=new NativeRender.HeldStore(this);retainTransport=true;
        }else if(!s.db.isOpen())s=new Store(this);
        if(b==null)s.pref.edit().clear().putString("url","fixture:offline").putLong("last_sync",NOW).commit();

    }
    @Override public void auth(boolean admin){authAttempts++;if(!admin||!canRestart())throw new AssertionError("auth outside restart");}
    void unauthorized(){super.request("restart");}
    boolean retainTransport;
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        out.putBoolean("retain-transport",retainTransport);
    }
    void syncWorker(){super.request("sync");}
    @Override public void request(String op){
        if (!op.equals("sync") && !op.equals("status")) throw new AssertionError(op);
        refreshes++;
        if(op.equals("status")){
            try {
                JSONObject response=new JSONObject().put("bridge_version",Releases.BUNDLED_BRIDGE).put("service","active").put("enabled",true).put("busy",false).put("checked",NOW).put("uptime",97800).put("work_count",2);
                gatewayResult(!disconnected,response,job(),epoch);
            }catch(JSONException ex){throw new AssertionError(ex);}
        }else if(retainTransport && s instanceof NativeRender.HeldStore){
            syncWorker();
        }else{p=s.load();forecast=Projection.make(p,q);show();}
    }
    // Only synthetic metadata via the same SyncImage protocol as actual usage.
    static final int ROOTS=55, FIRST_ROUTINE=45;
    static String kind(int i){return i>=FIRST_ROUTINE?"rotina":"chat";}
    static int hourFor(int i){return i==0?18:i==1?17:(i*7+3)%24;}
    static long output(int i){return i==0?287630:i==1?172951:i==FIRST_ROUTINE?60192:17000-281*i;}
    static long expected(int group,int hour){
        long n=0;
        for(int i=0;i<ROOTS;i++)if((group!=0||i<FIRST_ROUTINE)&&(group!=2||i>=FIRST_ROUTINE)&&(hour<0||hour==hourFor(i)))n+=output(i);
        if(group!=2 && (hour<0 || hour==18))n+=23843+17420;
        return n;
    }
    long count(String table){return DatabaseUtils.longForQuery(s.db,"SELECT count(*) FROM "+table,null);}
    static JSONArray row(Object... cells) throws JSONException {JSONArray a=new JSONArray();for(Object x:cells)a.put(x);return a;}
    static JSONObject v2(JSONObject image,long cut,long last) throws Exception {
        return image.put("protocol",2).put("epoch",cut).put("collected",System.currentTimeMillis()/1000)
                .put("pace2",new JSONObject().put("attempts",last==0?0:20).put("observed",last)
                .put("estimate",JSONObject.NULL).put("estimated_at",0).put("status","Em calibração"));
    }
    static JSONObject first(long cut,boolean measured) throws Exception {
        JSONArray samples=measured?row(row(cut+5,62,RESET)):row();
        return v2(new JSONObject().put("image",IMAGE).put("failed",0).put("sizes",row(samples.length(),0,0,0,0,0)).put("total",samples.length())
            .put("activity",row()).put("details",row()).put("samples",samples).put("ledger",row()).put("labels",row()).put("archive",row()).put("offset",0).put("more",false).put("next","").put("coverage_summary","Início da coleta"),cut,0);
    }
    void seed() throws Exception {
        JSONArray samples=new JSONArray(),ledger=new JSONArray(),archive=new JSONArray();
        for(int week=11;week>=0;week--){
            long start=BEGIN-week*604800L;double sum=0;
            for(int j=0;j<672 && start+900L*j<=NOW;j++){
                long at=start+j*900L;
                if(j>0){
                    int hour=(int)Math.floorMod((at-1+Pace.REPORT_OFFSET.getTotalSeconds())/3600,24),d=(j-1)/96;
                    double share=(hour==18?5:hour==17?4:hour==8?3:hour==16?2:1)/136.0;
                    boolean selected=at>MIDNIGHT && at<=MIDNIGHT+86400;
                    sum+=share*(week==0?(selected?19.0:10.75):5+((d*7+week*3)%13));
                }
                if(at>MIDNIGHT-86400+3600*4 && at<MIDNIGHT-86400+3600*15 || week==6 && j>=200 && j<311)continue;
                samples.put(row(at,at==NOW?62:Math.min(99,Math.rint(sum*100)/100),start+604800L));
            }
        }
        JSONArray labels=new JSONArray();
        for(int i=0;i<ROOTS;i++){
            String model=MODELS[i%MODELS.length],profile=agent(i);
            String title=i==0?TITLE:i==1||i>=FIRST_ROUTINE||i%3==0?"":"Roteiro de observação · etapa "+i;
            String routine=i<FIRST_ROUTINE?"":i==FIRST_ROUTINE?ROUTINE:"Conferir leituras · lote "+i;
            long at=MIDNIGHT+hourFor(i)*3600L,n=8+output(i)/1200;
            labels.put(row(profile,id(i),title,i>=FIRST_ROUTINE?"Agenda":i%2==1?"Desktop":"Celular",routine,i==0?2:0));
            archive.put(row(at,profile,id(i),kind(i),model,n));
            ledger.put(row(at,"hour",profile,id(i),kind(i),model,i%7==6?"outro provedor":"assinatura","principal",n,34567*n,output(i),27600*n,320*n,i%4==3?JSONObject.NULL:22*n,at+300,at+2590,JSONObject.NULL));
        }
        for(int child=1;child<=2;child++){
            long at=MIDNIGHT+18*3600;
            ledger.put(row(at,"hour",agent(0),id(0),"chat",MODELS[child],"assinatura","auxiliar",17,112000,child==1?23843:17420,54700,0,613,at+510*child,at+1800,JSONObject.NULL));
        }
        ledger.put(row(MIDNIGHT-2*3600,"hour",agent(2),id(2),"chat",MODELS[2],"assinatura","principal",17,10000,325,5400,0,60,MIDNIGHT-7100,MIDNIGHT-6090,JSONObject.NULL));
        int size=samples.length(),total=size+ledger.length()+archive.length()+labels.length();
        JSONObject page=new JSONObject().put("image",IMAGE).put("failed",0).put("sizes",row(size,0,0,archive.length(),ledger.length(),labels.length())).put("total",total)
            .put("activity",row()).put("details",row()).put("samples",samples).put("ledger",row()).put("labels",row()).put("archive",row()).put("offset",0).put("more",true).put("next","ledger-"+IMAGE+"-"+size);
        v2(page,BEGIN-11*604800L-1,NOW-300);
        if(count("usage")==0)s.db.execSQL("insert or replace into usage values (?,?,?)",new Object[]{NOW-400,40,RESET});
        if(count("usage")!=1)throw new AssertionError("unexpected starting snapshot");
        s.merge(page);
        if(count("usage")!=1 || !SyncImage.cursor(s.db).equals(page.getString("next")))throw new AssertionError("partial image leaked");
        String checkpoint=SyncImage.cursor(s.db);
        page.put("offset",size).put("more",false).put("next","").put("samples",row()).put("archive",archive).put("ledger",ledger).put("labels",labels).put("coverage_summary","5 agentes · horários de Brasília");
        page.put("total",total+1);
        try{s.merge(page);throw new AssertionError("accepted bad size");}catch(java.io.IOException expected){}
        if(count("usage")!=1 || count("incoming_ledger")!=0 || count("incoming_usage")!=size)throw new AssertionError("rollback");
        s.db.close();s=new Store(this);
        if(!checkpoint.equals(SyncImage.cursor(s.db)) || count("usage")!=1 || count("incoming_usage")!=size)throw new AssertionError("reopen lost cursor");
        s.merge(page.put("total",total));
        if(count("labels")!=ROOTS || count("ledger WHERE pp IS NOT NULL")!=0 || count("ledger WHERE task='auxiliar'")!=2)throw new AssertionError("metadata");
        if(!s.title(agent(0),id(0)).equals(TITLE)||!s.title(agent(1),id(1)).isEmpty()||!s.title(agent(FIRST_ROUTINE),id(FIRST_ROUTINE)).equals(ROUTINE)||s.delegates(agent(0),id(0))!=2)throw new AssertionError("labels");
        for(String key:s.pref.getAll().keySet())if(key.startsWith("local_name:"))throw new AssertionError("unexpected alias");
        if(count("usage")!=size || count("ledger")!=ledger.length() || !SyncImage.cursor(s.db).equals(SyncImage.START) || !s.pref.getString("coverage_summary","").equals(page.getString("coverage_summary")))throw new AssertionError("commit");
        System.out.println("AndroidSQLite rollback/reopen/resume OK samples="+size+" ledger="+ledger.length()+" labels="+labels.length()+" offset="+size+" total="+total);
    }
    void render(boolean risk){
        p=s.load();day=DAY;page=0;group=0;scope=Screen.DAY;hour=-1;scroll=null;Arrays.fill(pos,0);
        q=risk?new double[][]{{3,5,8},{14,21,31},{29,43,54}}:new double[][]{{1,3,5},{10,13,15},{22,25,29}};
        forecast=Projection.make(p,q);
        if(p.cycleStart!=BEGIN || p.begin<=BEGIN || stale() || forecast.usual.isEmpty() || !forecast.future.containsKey(RESET) || risk!=(forecast.riskAt>0))throw new AssertionError("projection");
        show();
    }
}
