package br.com.tchello.pace;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.JsonReader;
import android.util.JsonToken;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Public metadata only. Rendering a neighbouring Dock pane must never start I/O. */
final class Releases {
    static final long DAY=86400;
    static final int LIMIT=512*1024;
    static final String PANEL="release-panel", AUTO="release-auto";
    private static final String NUM="(0|[1-9][0-9]*)";
    private static final String CORE="v?"+NUM+"\\."+NUM+"\\."+NUM;
    private static final Pattern STABLE=Pattern.compile(CORE);
    private static final Pattern LOCAL=Pattern.compile(CORE+"(?:-([a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*))?(?:\\+[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*)?");
    static boolean repo(String s){
        return s!=null && s.matches("[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?/[A-Za-z0-9._-]{1,100}")
            && !s.endsWith("/.") && !s.endsWith("/..");
    }
    static boolean stable(String s){return s!=null && s.length()<=64 && STABLE.matcher(s).matches();}
    static boolean local(String s){
        if(s==null || s.length()>128)return false;
        Matcher m=LOCAL.matcher(s);
        if(!m.matches())return false;
        if(m.group(4)!=null)for(String id:m.group(4).split("\\."))if(id.matches("0[0-9]+"))return false;
        return true;
    }
    static boolean newer(String tag,String installed){
        if(!stable(tag)||!local(installed))return false;
        Matcher t=STABLE.matcher(tag),v=LOCAL.matcher(installed);
        if(!t.matches() || !v.matches())return false;
        for(int i=1;i<=3;i++){
            String x=t.group(i),y=v.group(i);
            if(x.length()!=y.length())return x.length()>y.length();
            if(!x.equals(y))return x.compareTo(y)>0;
        }
        return v.group(4)!=null;
    }
    static String link(String slug,String tag){
        return repo(slug)&&stable(tag)?"https://github.com/"+slug+"/releases/tag/"+tag:null;
    }
    static boolean fresh(long at,long now){return at>0 && now>=at && now-at<DAY;}

    enum Error {
        NONE(""), MISSING("Versão pública indisponível no GitHub."),
        RATE("Consulta limitada pelo GitHub."), INVALID("Não foi possível confirmar uma versão estável."),
        NETWORK("Não foi possível acessar o GitHub. Confira a conexão."),
        TIMEOUT("O GitHub demorou para responder."), HTTP("GitHub indisponível para consulta.");
        final String text;
        Error(String text){this.text=text;}
    }
    static final class Result {
        final String tag;
        final Error error;
        final long waitSeconds;
        Result(String t,Error e,long wait){tag=t;error=e;waitSeconds=wait;}
        Result(Error e){this("",e,0);}
    }
    static long seconds(String s){
        return s!=null&&s.matches("[0-9]{1,12}")?Long.parseLong(s):0;
    }
    static Result response(int code,InputStream in,String retry,String reset,long now) throws IOException {
        if(code==404)return new Result(Error.MISSING);
        if(code==403||code==429)return new Result("",Error.RATE,
            Math.min(DAY,Math.max(60,Math.max(seconds(retry),seconds(reset)-now))));
        if(code!=200)return new Result(Error.HTTP);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] buffer=new byte[8192];
        long deadline=System.nanoTime()+12_000_000_000L;
        for(int n;(n=in.read(buffer))!=-1;){
            if(System.nanoTime()-deadline>=0)throw new SocketTimeoutException();
            if(bytes.size()+n>LIMIT)return new Result(Error.INVALID);
            bytes.write(buffer,0,n);
        }
        // Reject duplicate or coerced fields; skip assets, notes and all supplied URLs.
        try(JsonReader r=new JsonReader(new InputStreamReader(new ByteArrayInputStream(bytes.toByteArray()),StandardCharsets.UTF_8.newDecoder()))){
            String tag=null;boolean draft=false,pre=false;
            r.beginObject();
            while(r.hasNext()){
                switch(r.nextName()){
                    case "tag_name":
                        if(tag!=null||r.peek()!=JsonToken.STRING)return new Result(Error.INVALID);
                        tag=r.nextString();break;
                    case "draft":
                        if(draft||r.nextBoolean())return new Result(Error.INVALID);
                        draft=true;break;
                    case "prerelease":
                        if(pre||r.nextBoolean())return new Result(Error.INVALID);
                        pre=true;break;
                    default:r.skipValue();
                }
            }
            r.endObject();
            if(draft&&pre&&stable(tag)&&r.peek()==JsonToken.END_DOCUMENT)return new Result(tag,Error.NONE,0);
        }catch(IOException|RuntimeException bad){return new Result(Error.INVALID);}
        return new Result(Error.INVALID);
    }
    interface Transport {Result fetch(String slug) throws IOException;}
    private static Result fetch(String slug) throws IOException {
        // App installs no java.net.Authenticator. Fail closed if a cookie jar appears.
        if(!repo(slug)||CookieHandler.getDefault()!=null)return new Result(Error.HTTP);
        URL url=new URL("https://api.github.com/repos/"+slug+"/releases/latest");
        HttpsURLConnection c=(HttpsURLConnection)url.openConnection();
        try{
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(5000);c.setReadTimeout(6000);
            c.setRequestMethod("GET");c.setRequestProperty("Accept","application/vnd.github+json");
            c.setRequestProperty("User-Agent","Hermes-Manager");
            c.setRequestProperty("X-GitHub-Api-Version","2026-03-10");
            int code=c.getResponseCode();
            if(code!=200)return response(code,null,c.getHeaderField("Retry-After"),
                "0".equals(c.getHeaderField("X-RateLimit-Remaining"))?c.getHeaderField("X-RateLimit-Reset"):null,System.currentTimeMillis()/1000);
            if(c.getContentLengthLong()>LIMIT)return new Result(Error.INVALID);
            try(InputStream in=c.getInputStream()){return response(code,in,null,null,0);}
        }finally{c.disconnect();}
    }

    // All admission, preference writes and view updates are serialized on the UI thread.
    static Transport fixture;
    static String fixtureVersion,fixtureRepo;
    private static Object flight;
    private static WeakReference<Main> current=new WeakReference<>(null);
    static boolean bench(Main a){return a.getPackageName().endsWith(".bench");}
    static SharedPreferences prefs(Main a){return a.getSharedPreferences("release-checks",0);}
    static String slug(Main a){return bench(a)&&fixture!=null?fixtureRepo:a.getString(R.string.release_repo);}
    static String version(Main a){
        if(bench(a)&&fixture!=null)return fixtureVersion;
        try{return a.getPackageManager().getPackageInfo(a.getPackageName(),0).versionName;}
        catch(Exception missing){return null;}
    }
    private static boolean settings(Main a){
        return a!=null&&a.open&&!a.isDestroyed()&&!a.isFinishing()&&a.page==3&&a.body!=null;
    }
    static void section(Main a){
        if(!repo(slug(a)))return;
        Controls.section(a,"Atualizações");
        Panel panel=new Panel(a);a.body.addView(panel,-1,-2);panel.paint();
    }
    static void visible(Main a){
        if(!settings(a)||!repo(slug(a)))return;
        current=new WeakReference<>(a);
        refresh(a);
        if(prefs(a).getBoolean(AUTO,true))start(a,false);
    }
    private static void refresh(Main a){
        if(!settings(a))return;
        Panel panel=a.body.findViewWithTag(PANEL);
        if(panel!=null)panel.paint();
    }
    static void start(Main a,boolean manual){
        if(!settings(a)||flight!=null||!repo(slug(a))||!local(version(a)))return;
        Transport transport=bench(a)?fixture:Releases::fetch;
        if(transport==null)return;
        SharedPreferences p=prefs(a);String slug=slug(a);long now=a.now();
        if(slug.equals(p.getString("source",""))){
            if(!manual&&(fresh(p.getLong("attempt",0),now)||fresh(p.getLong("at",0),now)))return;
            if(p.getLong("until",0)>now && now>=p.getLong("attempt",0))return;
        }
        current=new WeakReference<>(a);
        Object id=new Object();flight=id;
        p.edit().putString("source",slug).putLong("attempt",now).remove("at").remove("until").remove("tag").remove("error").apply();
        refresh(a);
        Handler ui=new Handler(Looper.getMainLooper());
        Runnable timeout=()->finish(id,p,new Result(Error.TIMEOUT));
        ui.postDelayed(timeout,15000);
        new Thread(()->{
            Result result;
            try{result=transport.fetch(slug);}
            catch(SocketTimeoutException e){result=new Result(Error.TIMEOUT);}
            catch(IOException|RuntimeException e){result=new Result(Error.NETWORK);}
            Result answer=result;
            ui.post(()->{ui.removeCallbacks(timeout);finish(id,p,answer);});
        },"ReleaseCheck").start();
    }
    private static void finish(Object id,SharedPreferences p,Result result){
        if(flight!=id)return;
        flight=null;
        Main a=current.get();long now=a==null?System.currentTimeMillis()/1000:a.now();
        p.edit().putLong("at",now).putString("tag",result.tag).putString("error",result.error.text)
            .putLong("until",now+result.waitSeconds).apply();
        refresh(a);
    }

    static final class Panel extends LinearLayout {
        final Main a;
        final TextView status,check,open;
        final Switch automatic;
        final Runnable expire=this::paint;
        String target;
        Panel(Main activity){
            super(activity);a=activity;setTag(PANEL);setOrientation(VERTICAL);
            status=a.label("",16,a.fg);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            status.setPadding(0,a.dp(3),0,a.dp(9));addView(status,-1,-2);
            open=a.button("Ver versão no GitHub",true,()->{
                String url=target;paint();
                if(settings(a)&&url!=null&&url.equals(target)&&!bench(a)){
                    try{a.startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));}
                    catch(RuntimeException unavailable){status.setText("Não foi possível abrir o GitHub neste aparelho.");}
                }
            });
            addView(open,-1,-2);
            automatic=new Switch(a);automatic.setText("Verificar ao abrir Ajustes");automatic.setTextColor(a.fg);
            automatic.setTextSize(16);automatic.setMinHeight(a.dp(52));automatic.setSwitchPadding(a.dp(10));
            int[][] states={{android.R.attr.state_checked},{}};
            automatic.setThumbTintList(new android.content.res.ColorStateList(states,new int[]{a.accent,a.muted}));
            automatic.setTrackTintList(new android.content.res.ColorStateList(states,new int[]{a.tint,a.panel}));
            automatic.setChecked(prefs(a).getBoolean(AUTO,true));
            automatic.setOnCheckedChangeListener((v,on)->{
                prefs(a).edit().putBoolean(AUTO,on).apply();if(on)visible(a);
            });
            addView(automatic,-1,-2);
            addView(a.label("No máximo uma vez por dia. O GitHub recebe seu endereço IP, sem dados da ponte.",14,a.muted),-1,-2);
            addView(new View(a),1,a.dp(10));
            check=a.button("Verificar agora",false,()->start(a,true));addView(check,-1,-2);
        }
        protected void onDetachedFromWindow(){removeCallbacks(expire);super.onDetachedFromWindow();}
        protected void onAttachedToWindow(){super.onAttachedToWindow();paint();}
        void paint(){
            removeCallbacks(expire);target=null;
            SharedPreferences p=prefs(a);long now=a.now();String installed=version(a),repo=slug(a);
            long at=repo.equals(p.getString("source",""))?p.getLong("at",0):0;
            String tag=p.getString("tag",""),error=p.getString("error","");
            boolean valid=local(installed),fresh=fresh(at,now),limited=fresh&&p.getLong("until",0)>now;
            String text=valid?"Versão instalada: "+installed:"Versão instalada não reconhecida.";
            if(flight!=null)text+="\nConsultando o GitHub…";
            else if(valid&&fresh){
                if(!error.isEmpty())text+="\n"+error;
                else if(newer(tag,installed)){
                    target=link(repo,tag);text="Versão "+tag.replaceFirst("^v","")+" disponível\n"+text;
                }else if(stable(tag))text+="\nNenhuma versão estável mais recente.";
                else text+="\n"+Error.INVALID.text;
                text+="\n"+(error.isEmpty()?"Verificação":"Tentativa")+" · "+a.date(at,"dd/MM HH:mm");
                if(limited)text+="\nTente após "+a.date(p.getLong("until",0),"dd/MM HH:mm:ss")+".";
                if(isAttachedToWindow())postDelayed(expire,1000*((limited?p.getLong("until",0):at+DAY)-now));
            }
            status.setText(text);status.setTextColor(target!=null?a.accent:a.fg);
            TextView notice=a.body==null?null:a.body.findViewWithTag("release-notice");
            if(notice!=null){
                notice.setText(target==null?"":"Atualização disponível · "+tag.replaceFirst("^v","")+"   ›");
                notice.setVisibility(target==null?GONE:VISIBLE);
                notice.setOnClickListener(v->open.performClick());
            }
            open.setVisibility(target==null?GONE:VISIBLE);
            check.setEnabled(valid&&flight==null&&!limited);check.setAlpha(check.isEnabled()?1f:.55f);
            automatic.setEnabled(valid);
        }
    }
}
