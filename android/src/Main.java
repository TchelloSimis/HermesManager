package br.com.tchello.pace;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.hardware.biometrics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public class Main extends Activity {
    static final Locale PT = Locale.forLanguageTag("pt-BR");
    static final ZoneId SP = Pace.REPORT_OFFSET;
    static final String[] NAMES = {"Plano semanal", "Atividade", "Gateway", "Ajustes"};
    final ExecutorService worker = Executors.newSingleThreadExecutor();
    Store s;
    Pace p = new Pace();
    Projection forecast;
    double[][] q = new double[3][];
    int[] horizons = {6,24,48}, pos = new int[4];
    boolean open, prompt, busy, online, enabled, waiting, active, testing;
    volatile int epoch;
    int page, group, scope, hour = -1;
    long day = -1, checked, uptime = -1;
    int workCount=-1;
    private String dispatchPermit;
    final Handler mainThread=new Handler(Looper.getMainLooper());
    final Runnable poll=()->{if(open&&page==2&&!busy&&!testing&&waiting&&!job().isEmpty())request("status");};
    String message = "", state = "Sem leitura", engine = "Histórico pessoal", progress = "", miniResult = "";
    android.net.Uri pending;
    LinearLayout body;
    ScrollView scroll;
    Dock dock;
    Dialog dialog;
    int fg,bg,accent,panel,tint,muted,soft,disk,error,track;
    boolean dark;
    boolean subscription;
    int metric=-1; // automatic, six token/call families, assistant records
    static final String PERSONAL="personal-v2", MINI="chronos-3-mini@452ad96b913e2b78";
    static final String PROJECTED="projection-v2";

    // Keep each route's three quantiles together. A failed Mini never removes a personal anchor.
    static String combine(int hours,double[] personal,float[] mini,double[][] pred,int j){
        if(hours==24||mini==null||(hours==48&&personal!=null)){
            pred[j]=personal;return PERSONAL;
        }
        double[] q=new double[3];
        for(int i=0;i<3;i++)q[i]=personal==null?mini[i]:(personal[i]+mini[i])/2;
        pred[j]=q;
        return personal==null?MINI:PERSONAL+"+"+MINI;
    }
    static String issuedSource(String source,double[] raw,double[] shown){
        if(raw==null)return PROJECTED+":dias-semelhantes";
        return Arrays.equals(raw,shown)?source:source+"+"+PROJECTED+":monotone";
    }
    int dp(float n){return Math.round(n*getResources().getDisplayMetrics().density);}
    float font(){return getResources().getConfiguration().fontScale;}
    int width(){return getResources().getConfiguration().screenWidthDp;}
    boolean narrow(){return width()<356;}
    boolean large(){return font()>1.2f || width()<305;}
    int c(String x){return Color.parseColor(x);}
    String fmt(double n){return String.format(PT,"%.1f",n);}
    String number(double n){
        if(Math.abs(n-Math.rint(n))<.000001)return Long.toString(Math.round(n));
        if(n>0&&n<.05)return "<0,1";
        if(n>99.95&&n<100)return ">99,9";
        return fmt(n);
    }
    String percent(double n){return (n>0&&n<.05?"<0,1":n>99.95&&n<100?">99,9":fmt(n))+"%";}
    String date(long t,String pattern){return Instant.ofEpochSecond(t).atZone(SP).format(DateTimeFormatter.ofPattern(pattern,PT));}
    long now(){return System.currentTimeMillis()/1000;}
    // The original freshness rule is inclusive through age 900, not through renewal.
    long planDeadline(){return Math.min(p.t+901,p.reset>0?p.reset:Long.MAX_VALUE);}
    boolean stale(){long at=now();return p.t<=0 || at<p.t || at>=planDeadline();}
    boolean linked(){return s.pref.contains("url");}
    String heading(int tab){
        if(tab!=0)return NAMES[tab];
        if(!linked())return "Hermes Manager";
        if("anthropic".equals(s.planProvider))return "Claude · Semana";
        return "none".equals(s.planProvider)?"Visão geral":NAMES[tab];
    }

    protected void onCreate(Bundle b){
        super.onCreate(b);
        if(android.os.Build.VERSION.SDK_INT>=33)setRecentsScreenshotEnabled(true);
        getWindow().setDecorFitsSystemWindows(false);
        getWindow().setNavigationBarContrastEnforced(false);
        s=new Store(this);
        subscription=s.pref.getBoolean("subscription_only",false);
        metric=s.pref.getInt("usage_metric",-1);
        palette();
        if(b!=null){
            page=b.getInt("page");group=b.getInt("group");day=b.getLong("day",-1);
            scope=b.getInt("scope");hour=b.getInt("hour",-1);
            subscription=b.getBoolean("subscription");metric=b.getInt("metric",-1);
            int[] saved=b.getIntArray("scroll");if(saved!=null)pos=saved;
        }

    }
    protected void onSaveInstanceState(Bundle b){
        remember();b.putInt("page",page);b.putInt("group",group);b.putLong("day",day);
        b.putBoolean("subscription",subscription);b.putInt("metric",metric);
        b.putInt("scope",scope);b.putInt("hour",hour);b.putIntArray("scroll",pos);
        super.onSaveInstanceState(b);
    }
    void palette(){
        int theme=s.pref.getInt("appearance",0);
        dark=theme==2 || (theme==0 && (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES);
        fg=c(dark?"#efeff9":"#191b25");bg=c(dark?"#14151d":"#faf9ff");accent=c(dark?"#b5c4ff":"#404f94");
        panel=c(dark?"#21232e":"#eeedf6");tint=c(dark?"#282b37":"#e6e6f1");soft=c(dark?"#29365e":"#dce2ff");
        error=c(dark?"#ffb4ab":"#a73327");
        if(Build.VERSION.SDK_INT>=31){
            accent=getColor(dark?android.R.color.system_accent1_200:android.R.color.system_accent1_700);
            fg=getColor(dark?android.R.color.system_neutral1_50:android.R.color.system_neutral1_900);
            bg=getColor(dark?android.R.color.system_neutral1_900:android.R.color.system_neutral1_10);
            soft=getColor(dark?android.R.color.system_accent1_800:android.R.color.system_accent1_100);
            panel=Screen.blend(bg,accent,dark?.095f:.055f);tint=Screen.blend(bg,accent,dark?.16f:.10f);
        }
        disk=dark?Screen.blend(tint,fg,.18f):Color.WHITE;
        muted=Screen.blend(fg,bg,.24f);track=Screen.blend(panel,fg,.17f);
        PaceUI.colors(this);
        getWindow().setBackgroundDrawable(new ColorDrawable(bg));
        getWindow().setStatusBarColor(Color.TRANSPARENT);getWindow().setNavigationBarColor(Color.TRANSPARENT);
        int mask=WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS|WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow().getDecorView().setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        WindowInsetsController controller=getWindow().getInsetsController();
        if(controller!=null)controller.setSystemBarsAppearance(dark?0:mask,mask);
    }
    private CancellationSignal challenge;
    private long lastCheck, stoppedAt;
    private boolean analysisConfirmed;
    private final Runnable firstReading=new Runnable(){
        @Override public void run(){
            if(!open||p.t>0||!linked()||isDestroyed()||"none".equals(s.planProvider))return;
            if(page==0&&!busy&&!testing&&!prompt&&dialog==null&&dock!=null&&!dock.touching&&dock.settle==null)request("sync");
            else mainThread.postDelayed(this,30000);
        }
    };
    protected void onResume(){
        super.onResume();
        if(open)return;
        open=true;
        if(pending!=null){request("pair");return;}
        if(!linked()){show();return;}
        long elapsed=SystemClock.elapsedRealtime();
        // Cache is for immediate display, not a substitute for a manual sync.
        if(s.pruneDue() || p.t>0 && !p.used.isEmpty() && p.used.firstKey()<now()-90*Pace.DAY){
            s.pruneV2();lastCheck=0;analysisConfirmed=false;
            p=new Pace();forecast=null;q=new double[3][];miniInput=null;miniOutput=null;
        }
        if(page==2 && lastCheck>0 && elapsed-lastCheck<30000)request("status");
        else if(stoppedAt>0&&lastCheck>0&&elapsed-lastCheck<30000&&!stale()&&forecast!=null)show();
        else request("sync");
    }
    protected void onStop(){
        // The system device-credential activity can temporarily cover our window.
        // Never authorize a new request merely because we came back to foreground.
        if(!prompt)suspendView();
        super.onStop();
    }
    protected void onDestroy(){
        if(challenge!=null)challenge.cancel();
        if(open)suspendView();
        mainThread.removeCallbacksAndMessages(null);worker.shutdown();super.onDestroy();
    }
    void remember(){if(scroll!=null && scroll.getHeight()>0)pos[page]=scroll.getScrollY();}
    private void suspendView(){
        cancelExpiry();
        mainThread.removeCallbacks(poll);
        mainThread.removeCallbacks(firstReading);
        stoppedAt=SystemClock.elapsedRealtime();
        if(busy){lastCheck=0;analysisConfirmed=false;forecast=null;}
        remember();open=false;epoch++;online=active=enabled=busy=testing=false;progress="";
        dispatchPermit=null;
        if(dialog!=null)dialog.dismiss();
        if(dock!=null)dock.stop();dock=null;scroll=null;
    }
    void auth(boolean admin){
        if(!admin||prompt||!canRestart()||isFinishing()||isDestroyed())return;
        prompt=true;int id=epoch;
        CancellationSignal attempt=new CancellationSignal();challenge=attempt;
        new BiometricPrompt.Builder(this).setTitle("Autorizar reinício")
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG|BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            .build().authenticate(attempt,getMainExecutor(),new BiometricPrompt.AuthenticationCallback(){
                public void onAuthenticationError(int e,CharSequence msg){
                    if(challenge!=attempt)return;
                    prompt=false;challenge=null;
                    if(id==epoch&&!isDestroyed()&&e!=BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED&&e!=BiometricPrompt.BIOMETRIC_ERROR_CANCELED)
                        Toast.makeText(Main.this,msg,Toast.LENGTH_LONG).show();
                }
                public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult r){
                    if(challenge!=attempt||attempt.isCanceled())return;
                    challenge=null;
                    prompt=false;if(id!=epoch||isDestroyed()||isFinishing())return;
                        if(!canRestart())return;
                        String key=UUID.randomUUID().toString();
                        if(s.pref.edit().putString("job",key).commit()){
                            dispatchPermit=key;
                            try{request("restart");}finally{dispatchPermit=null;}
                        }
                        else{
                            state="Não foi possível salvar o pedido";online=false;show();
                            Toast.makeText(Main.this,"Pedido não enviado",Toast.LENGTH_LONG).show();
                        }
                }
            });
    }
    String job(){return s.pref.getString("job","");}
    boolean canRestart(){return open && pending==null && page==2 && active && online && enabled && !waiting && !busy && !testing && job().isEmpty();}
    void progress(int e,String text){runOnUiThread(()->{
        if(e!=epoch||!open||!busy)return;progress=text;
        if(dock!=null)dock.updateProgress();
    });}
    void request(String op){
        if(!open||busy||testing||prompt)return;
        if("restart".equals(op)){
            // Only the successful reauthentication callback can grant one send.
            // A persisted job is a status-query handle, never permission to replay.
            if(dispatchPermit==null||!dispatchPermit.equals(job())||pending!=null)return;
            dispatchPermit=null;
        }
        mainThread.removeCallbacks(poll);
        if(!op.equals("status")&&!op.equals("restart"))mainThread.removeCallbacks(firstReading);
        busy=true;int e=epoch;android.net.Uri file=pending;pending=null;String key=job();
        boolean status=op.equals("status")||op.equals("restart");
        Pace shown=p;boolean haveAnalysis=shown.t>0&&forecast!=null&&analysisConfirmed;
        progress=status?(op.equals("status")?"Consultando…":"Enviando…"):"Sincronizando…";
        if(status)online=false;else message="";
        show();
        worker.execute(()->{
            String msg="";JSONObject result=null;boolean ok=false,incomplete=false;
            try{
                if(!status && shown.t==0 && linked()){
                    Pace saved=s.load();
                    if(saved.t>0)runOnUiThread(()->{if(e==epoch && open && p.t==0){p=saved;if(day<0)day=Screen.day(p.t);show();}});
                }
                if(e!=epoch)return;
                if(file!=null){
                    JSONObject j=new JSONObject(Store.read(getContentResolver().openInputStream(file),8192));
                    s.call("pair","",j);
                }
                if(linked()){
                    result=s.call(file!=null?"sync":op,key,null);
                    int parts=1;
                    while(!status && result.optBoolean("more")){
                        if(e!=epoch)return;
                        progress(e,"Sincronizando · "+(++parts));
                        result=s.call("sync","",null);
                    }
                    if(!status)s.pref.edit().putLong("last_sync",now()).putBoolean("partial",false).apply();
                    ok=true;
                }
            }catch(Store.UnconfirmedReader ex){
                msg="Leitura recusada. Confira a versão da ponte (2.1 ou superior) e o vínculo.";
            }catch(Store.NeedsUnlock ex){
                msg="Desbloqueie o celular e tente novamente.";
            }catch(Store.Incomplete ex){
                incomplete=true;
                msg=ex.pending?"Coleta em andamento":"Coleta incompleta";
            }catch(Exception ex){
                msg=ex instanceof SecurityException?"Acesso recusado. Confira o vínculo e o relógio.":
                    file!=null&&!linked()?"Não foi possível vincular. Verifique o convite e a conexão.":
                    "Sem conexão com o computador";
            }
            if(e!=epoch)return;
            String note=msg;boolean success=ok,collectionNotice=incomplete;JSONObject value=result;
            if(status){runOnUiThread(()->{if(e==epoch&&open){gatewayResult(success,value,key,e);
                if(!success && op.equals("restart"))reconcileOnce(key,e);
                if(!success && note.startsWith("Desbloqueie"))Toast.makeText(this,note,Toast.LENGTH_LONG).show();
            }});return;}
            // Keep the published forecast. On cold start still analyze the last complete local image.
            if(haveAnalysis && shown.used.firstKey()>=now()-90*Pace.DAY && (collectionNotice || (success && value.optBoolean("unchanged")))){
                runOnUiThread(()->{
                    if(e!=epoch||!open)return;
                    busy=false;progress="";message=note;
                    if(success)lastCheck=SystemClock.elapsedRealtime();
                    redrawAfterSync();
                });
                return;
            }
            try{
                Pace data=s.load();double[][] pred=new double[3][];
                if(e!=epoch)return;
                if(haveAnalysis && shown.t==data.t && shown.reset==data.reset && shown.used.equals(data.used)
                        && shown.breaks.equals(data.breaks) && !engine.contains("indisponível")){
                    runOnUiThread(()->{
                        if(e!=epoch||!open)return;
                        busy=false;progress="";message=note;
                        if(success)lastCheck=SystemClock.elapsedRealtime();
                        redrawAfterSync();
                    });return;
                }
                String model="Aguardando histórico";
                String[] sources={PERSONAL,PERSONAL,PERSONAL};
                if(data.t>0){
                    // Publish only a complete, committed image before inference.
                    if(data.t!=shown.t && (shown.t>0 || data.used.size()>1))runOnUiThread(()->{
                        if(e!=epoch||!open||data.t==p.t)return;
                        p=data;forecast=null;q=new double[3][];
                        if(day<0)day=Screen.day(p.t);
                        if(page==0&&dialog==null&&(dock==null||!dock.touching&&dock.settle==null))show();
                    });
                    for(int j=0;j<3;j++)pred[j]=data.forecast(horizons[j]);
                    if(pred[0]!=null || pred[1]!=null || pred[2]!=null)model="Histórico pessoal";
                    float[] x=data.context();
                    if(x!=null&&s.hasMini())try{
                        float[][] outputs=memoMini(x);
                        for(int j=0;j<3;j++)sources[j]=combine(horizons[j],pred[j],outputs[j],pred,j);
                        model="Histórico + Chronos-3 Mini";
                    }catch(Exception|LinkageError err){model="Histórico · Mini indisponível";}
                }
                Projection estimate=Projection.make(data,pred);
                if(estimate.provisional)model="Previsão inicial";
                if(success&&data.t>0&&e==epoch){
                    if(estimate.provisional){
                        for(int h:new int[]{1,3,6}){
                            double[] point=estimate.future.get(data.t+h*Pace.HOUR);
                            if(point!=null)Journal.issue(s.db,data,h,point,estimate.provisionalSource);
                        }
                    }else for(int j=0;j<3;j++){
                        double[] point=estimate.future.get(data.t+horizons[j]*3600L);
                        if(point!=null)Journal.issue(s.db,data,horizons[j],point,issuedSource(sources[j],pred[j],point));
                    }
                }
                String eng=model;
                runOnUiThread(()->{
                    if(e!=epoch||!open)return;
                    busy=false;progress="";message=note;engine=eng;
                    if(success)lastCheck=SystemClock.elapsedRealtime();
                    p=data;q=pred;forecast=estimate;analysisConfirmed=success&&!eng.contains("indisponível");
                    if(day<0)day=Screen.day(p.t>0?p.t:now());
                    if(p.t==0&&linked()&&(success||collectionNotice)&&!"none".equals(s.planProvider))mainThread.postDelayed(firstReading,60000);
                    redrawAfterSync();
                });
            }catch(RuntimeException ex){runOnUiThread(()->{
                if(e!=epoch||!open)return;busy=false;progress="";message="Não foi possível atualizar a análise local.";show();
            });}
        });
    }
    private float[] miniInput;
    private float[][] miniOutput;
    private float[][] memoMini(float[] input) throws Exception {
        if(!Arrays.equals(input,miniInput)){
            float[][] output=s.mini(input);
            miniInput=input.clone();miniOutput=output;
        }
        return miniOutput;
    }
    private void redrawAfterSync(){
        int session=epoch;
        Runnable draw=new Runnable(){public void run(){
            if(!open||epoch!=session||busy||testing||prompt)return;
            if(dialog!=null||dock!=null&&(dock.touching||dock.drag||dock.settle!=null)){
                mainThread.postDelayed(this,120);return;
            }
            if(page==2)request("status");else show();
        }};
        draw.run();
    }
    static boolean terminalJob(String result){return "replaced".equals(result)||"rejected".equals(result);}
    void reconcileOnce(String key,int session){
        mainThread.postDelayed(()->{
            if(session==epoch&&open&&page==2&&!busy&&!testing&&!prompt&&!key.isEmpty()&&key.equals(job()))request("status");
        },5000);
    }
    void gatewayResult(boolean success,JSONObject value,String key,int e){
        if(!open||e!=epoch)return;
        success=success&&value!=null;
        mainThread.removeCallbacks(poll);
        busy=false;progress="";online=success;enabled=success&&value.optBoolean("enabled");
        waiting=success&&value.optBoolean("busy");active=success&&"active".equals(value.optString("service"));
        Object count=success?value.opt("work_count"):null;
        long agents=count instanceof Integer||count instanceof Long?((Number)count).longValue():-1;
        workCount=agents>=0&&agents<=Integer.MAX_VALUE?(int)agents:-1;
        if(success){checked=value.optLong("checked",0);uptime=value.optLong("uptime",-1);}
        state=!success?"Sem confirmação":active?"Em funcionamento":"Serviço indisponível";
        boolean pending=false;
        if(!key.isEmpty()&&key.equals(job())){
            String result=success?value.optString("job"):"";
            if(terminalJob(result)){
                state="replaced".equals(result)?"Nova instância do Gateway detectada":"Pedido recusado · não executado";
                s.pref.edit().remove("job").commit();
            }else{
                pending="waiting".equals(result);waiting|=pending;
                state=pending?"Reinício em andamento":"Reinício não confirmado";
            }
        }
        show();
        // One status query chain for a verified waiting receipt, never for cooldown alone.
        if(page==2&&pending)mainThread.postDelayed(poll,5000);
    }
    void testMini(){
        if(busy||testing||!open)return;testing=true;int e=epoch;miniResult="Testando neste aparelho…";show();
        worker.execute(()->{
            String r;
            try{
                float[] x=new float[336];for(int i=0;i<336;i++)x[i]=i%5;
                long t=SystemClock.elapsedRealtime();float[][] a=s.mini(x);
                r=Arrays.deepEquals(a,new float[][]{{11,11,11},{49,50,50},{95,96,96}})?"Mini verificado · "+(SystemClock.elapsedRealtime()-t)+" ms":"Saída divergente";
            }catch(Exception|LinkageError err){r="Mini indisponível";}
            String text=r;runOnUiThread(()->{if(e==epoch&&open){testing=false;miniResult=text;if(page==2)request("status");else show();}});
        });
    }
    protected void onActivityResult(int code,int result,Intent d){
        super.onActivityResult(code,result,d);
        if(code==7&&result==RESULT_OK&&d!=null){pending=d.getData();if(open)request("pair");}
    }
    void pair(){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),7);}
    void showDialog(Dialog d){
        if(!open)return;
        if(dialog!=null)dialog.dismiss();dialog=d;
        d.getWindow().getDecorView().setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS);
        d.setOnDismissListener(x->{if(dialog==x){dialog=null;wakeExpiry();}});d.show();
        if(d instanceof AlertDialog){
            for(int button:new int[]{DialogInterface.BUTTON_POSITIVE,DialogInterface.BUTTON_NEGATIVE,DialogInterface.BUTTON_NEUTRAL}){
                Button v=((AlertDialog)d).getButton(button);
                if(v!=null){v.setTextColor(accent);v.setAllCaps(false);v.setMinHeight(dp(48));}
            }
        }
    }
    AlertDialog.Builder alert(){return new AlertDialog.Builder(this,dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert);}
    void explain(String title,String content){showDialog(alert().setTitle(title).setMessage(content).setPositiveButton("Fechar",null).create());}
    LinearLayout box(boolean row){LinearLayout l=new LinearLayout(this);l.setOrientation(row?0:1);l.setGravity(Gravity.CENTER);return l;}
    GradientDrawable shape(int color,int r){GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(dp(r));return d;}
    void touch(View v,int fill,int radius,Runnable action){
        v.setBackground(new RippleDrawable(ColorStateList.valueOf((fg&0xffffff)|0x22000000),shape(fill,radius),shape(Color.WHITE,radius)));
        v.setOnClickListener(b->action.run());v.setFocusable(true);v.setMinimumHeight(dp(48));
    }
    TextView label(String text,int size,int color){
        TextView t=new TextView(this);t.setText(text);t.setTextSize(size);t.setTextColor(color);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setIncludeFontPadding(false);t.setPadding(0,dp(3),0,dp(3));
        t.setFontFeatureSettings("tnum");
        if(size>=18){t.setTypeface(Typeface.create(Typeface.DEFAULT,size>=22?620:540,false));t.setLetterSpacing(-.018f);}
        return t;
    }
    TextView line(String text,int size){TextView t=label(text,size,fg);body.addView(t,-1,-2);return t;}
    TextView button(String text,boolean primary,Runnable action){
        TextView t=label(text,16,primary?bg:accent);t.setTypeface(Typeface.create(Typeface.DEFAULT,540,false));
        t.setGravity(Gravity.CENTER);t.setPadding(dp(12),dp(6),dp(12),dp(6));touch(t,primary?accent:tint,36,action);
        t.setMinimumHeight(dp(primary?56:48));return t;
    }
    void action(String text,Runnable fn){space(10);body.addView(button(text,true,fn),-1,-2);}
    void space(int n){body.addView(new View(this),1,dp(n));}
    void flex(LinearLayout l,View v){l.addView(v,new LinearLayout.LayoutParams(0,-2,1));}

    void go(int n){if(!open)return;remember();page=n;scroll=null;if(n==2 && linked()&&!busy&&!testing)request("status");else show();}
    void show(){
        if(!open)return;remember();
        cancelExpiry();
        if(dock!=null)dock.stop();
        dock=new Dock(this);setContentView(dock);dock.display(page);
        if(page==3)Releases.visible(this);
    }
    private PlanExpiry expiry;
    private void cancelExpiry(){
        if(expiry==null)return;
        mainThread.removeCallbacks(expiry);
        ViewTreeObserver tree=expiry.tree;
        if(tree!=null&&tree.isAlive())tree.removeOnPreDrawListener(expiry);
        expiry=null;
    }
    private void wakeExpiry(){if(page==0&&expiry!=null&&expiry.tree!=null)dock.invalidate();}
    @Override public boolean dispatchTouchEvent(MotionEvent event){
        boolean handled=super.dispatchTouchEvent(event);
        int action=event.getActionMasked();
        if(action==MotionEvent.ACTION_UP||action==MotionEvent.ACTION_CANCEL)wakeExpiry();
        return handled;
    }
    void plan(){
        // Dock can build and keep this pane while a different tab is selected.
        cancelExpiry();
        long at=now(),due=planDeadline();
        if(open&&dock!=null&&p.t>0&&at>=p.t&&at<due){
            expiry=new PlanExpiry();
            mainThread.postDelayed(expiry,(due-at)*1000L);
        }
        Screen.plan(this);
    }
    private final class PlanExpiry implements Runnable,ViewTreeObserver.OnPreDrawListener {
        final int session=epoch,first=body.getChildCount();
        final Dock owner=dock;
        final LinearLayout content=body;
        ViewTreeObserver tree;
        public void run(){
            if(expiry!=this)return;
            if(!open||session!=epoch||dock!=owner||owner.dead){cancelExpiry();return;}
            // Defer to the next idle frame, not a retry timer or a new network request.
            tree=owner.getViewTreeObserver();
            tree.addOnPreDrawListener(this);
            owner.invalidate();
        }
        public boolean onPreDraw(){
            if(expiry!=this)return true;
            if(!open||session!=epoch||dock!=owner||owner.dead){cancelExpiry();return true;}
            if(page!=0||dialog!=null||owner.touching||owner.drag||owner.settle!=null)return true;
            cancelExpiry();
            if(!stale())return true;
            // Keep the same ScrollView, header, progress, cached tabs and Dock animations.
            Explore previous=plot();
            boolean focused=previous!=null&&previous.hasFocus();
            LinearLayout saved=body;
            try{
                body=content;
                content.removeViews(first,content.getChildCount()-first);
                Screen.plan(Main.this);
                Explore current=plot();
                if(previous!=null&&current!=null){
                    if(previous.cursor>=0)current.read(previous.cursor);
                    if(focused)current.requestFocus();
                }
            }finally{body=saved;}
            return false; // Lay out the new verdict before displaying this frame.
        }
        Explore plot(){
            for(int i=first;i<content.getChildCount();i++){
                View v=content.getChildAt(i);if(v instanceof Explore)return (Explore)v;
            }
            return null;
        }
    }
    void activity(){Screen.activity(this);}
    void gateway(){Controls.gateway(this);}
}