package br.com.tchello.pace;

import static org.junit.Assert.*;
import static br.com.tchello.pace.PaceFixture.*;
import android.app.AlertDialog;
import org.json.JSONObject;
import android.content.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.io.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class NativeRender {
    PaceFixture a;
    String profile;
    ActivityController<PaceFixture> controller;
    @After public void close(){
        try{if(controller!=null)controller.close();}
        finally{
            if(a!=null && a.s!=null){
                if(a.s.db.isOpen())a.s.db.close();
                assertEquals("br.com.tchello.pace.bench",a.getPackageName());
                assertTrue("dispose synthetic DB before Robolectric resets its directories",a.deleteDatabase("pace"));
                assertFalse(a.getDatabasePath("pace").exists());
            }
        }
    }
    static void settle(){org.robolectric.shadows.ShadowLooper.idleMainLooper(860,java.util.concurrent.TimeUnit.MILLISECONDS);}
    void start(String n,boolean night,boolean violet) throws Exception {
        // Each profile starts as a fresh user. Robolectric can reuse the app data directory.
        Context app=RuntimeEnvironment.getApplication();
        assertEquals("br.com.tchello.pace.bench",app.getPackageName());
        if(app.getDatabasePath("pace").exists())assertTrue(app.deleteDatabase("pace"));
        assertTrue(app.getSharedPreferences("link",Context.MODE_PRIVATE).edit().clear().commit());
        if(n.equals("390cost")) app.getSharedPreferences("link",Context.MODE_PRIVATE)
            .edit().putBoolean("subscription_only",true).apply();
        profile=n;int w=Integer.parseInt(n.substring(0,3)),h=w==390?844:720;float font=n.endsWith("double")?2f:n.endsWith("large")?1.5f:1f;
        RuntimeEnvironment.setQualifiers("pt-rBR-w"+w+"dp-h"+h+"dp-port-"+(night?"night":"notnight")+"-mdpi");
        RuntimeEnvironment.setFontScale(font);
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),PaceFixture.class).putExtra("violet",violet);
        controller=Robolectric.buildActivity(PaceFixture.class,intent).setup().visible().windowFocusChanged(true);
        a=controller.get();assertEquals(font,a.font(),.01);assertEquals(night,a.dark);
        assertSame("ViewModel must use the current application",app,a.s.app);
        assertEquals(app.getDatabasePath("pace").getCanonicalPath(),new File(a.s.db.getPath()).getCanonicalPath());
        assertTrue(a.open);assertEquals(0,a.authAttempts);assertEquals(1,a.refreshes);
        assertNull(find(a.dock,"Desbloquear"));
        // Start with no records. Upgrade, an empty authenticated image and a
        // partial cycle with a single reading must never synthesize previous use.
        a.s.pruneV2();assertEquals(0,a.count("usage"));assertEquals(0,a.count("ledger"));
        if(!n.startsWith("motion")){
            ProviderChecks.run(this);
            ShortSyncChecks.run(this);
            WindowShareChecks.run(this);
            CalibrationChecks.check(a);
            AccuracyChecks.run(this);
            a.show();settle();write(a.dock,"empty");
            a.s.merge(PaceFixture.first(BEGIN-11*604800L-1,false));assertEquals(0,a.count("usage"));
            assertEquals(0,a.s.load().t);assertEquals(0,a.count("ledger"));
            JSONObject seen=PaceFixture.first(BEGIN-11*604800L-1,true);
            seen.put("samples",row(row(NOW,62,RESET)));a.s.merge(seen);
            a.p=a.s.load();assertEquals(1,a.count("usage"));assertEquals(38,a.p.left,.001);assertNull(a.p.context());
            a.forecast=Projection.make(a.p,new double[3][]);assertTrue(a.forecast.future.isEmpty());
            a.day=Screen.day(NOW);a.show();settle();
            Explore firstPlot=a.dock.findViewWithTag("plan-graph");assertNotNull(firstPlot);
            assertTrue(firstPlot.isShown() && firstPlot.future.isEmpty() && firstPlot.usual.isEmpty());
            assertTrue(firstPlot.from<=NOW && firstPlot.to==RESET);
            StringBuilder firstCopy=new StringBuilder();collect(a.body,new ArrayList<>(),firstCopy);
            assertTrue(firstCopy.toString(),firstCopy.toString().contains("Ideal"));
            assertFalse(firstCopy.toString().contains("As próximas leituras"));
            write(a.dock,"first");a.go(1);settle();write(a.dock,"first-day");
            assertEquals(0,rows().size());assertNull(find(a.body,"Agentes"));a.go(0);settle();
        }
        a.seed();a.render(false);settle();capturable(a.getWindow());assertTrue(a.hasWindowFocus());
    }
    static void capturable(Window window){assertTrue((window.getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE)==0);}
    static Bitmap draw(View v){
        assertTrue(v.isAttachedToWindow() && v.isLaidOut() && v.isShown());
        Bitmap b=Bitmap.createBitmap(v.getWidth(),v.getHeight(),Bitmap.Config.ARGB_8888);v.draw(new Canvas(b));return b;
    }
    void write(View v,String name) throws IOException {
        assertTrue(a.open);capturable(a.getWindow());Bitmap b=draw(v);
        try(OutputStream out=new FileOutputStream(System.getProperty("pace.motion.dir")+"/"+profile+"-"+name+".png")){assertTrue(b.compress(Bitmap.CompressFormat.PNG,100,out));}finally{b.recycle();}
    }
    void frame(String name) throws Exception {
        settle();int w=Integer.parseInt(profile.substring(0,3));
        assertTrue(a.hasWindowFocus());assertEquals(w,a.dock.getWidth());assertEquals(w==390?844:720,a.dock.getHeight());
        assertEquals(38,a.p.left,.01);assertEquals(172800,a.p.reset-a.p.t);write(a.dock,name);
    }
    static View find(View v,String key){
        if(!v.isShown())return null;
        if(v.isClickable() && (key.contentEquals(String.valueOf(v.getContentDescription())) || (v instanceof TextView && key.contentEquals(((TextView)v).getText()))))return v;
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++){View t=find(g.getChildAt(i),key);if(t!=null)return t;}}
        return null;
    }
    static void press(View v){assertNotNull(v);assertTrue(v.isEnabled() && v.isShown() && v.performClick());settle();}
    void click(String s){View v=find(a.dock,s);assertNotNull(s,v);press(v);}
    static void collect(View v,List<View> rows,StringBuilder words){
        if(!v.isShown())return;
        if("usage-row".equals(v.getTag()))rows.add(v);
        if(v instanceof TextView)words.append(((TextView)v).getText()).append('\n');
        if(v instanceof ViewGroup){ViewGroup g=(ViewGroup)v;for(int i=0;i<g.getChildCount();i++)collect(g.getChildAt(i),rows,words);}
    }
    List<View> rows(){return rows("Tokens de saída");}
    List<View> rows(String unit){
        ArrayList<View> rows=new ArrayList<>();StringBuilder words=new StringBuilder();collect(a.body,rows,words);
        assertFalse(words.toString().contains("Simular"));assertFalse(words.toString().contains("Simulação"));
        for(int i=0;i<ROOTS;i++)assertFalse(words.toString().contains(id(i)));
        for(View r:rows){
            assertTrue(r.isClickable());assertFalse(title(r).isEmpty());
            TextView value=r.findViewWithTag("usage-value");assertNotNull(value);
            assertTrue(value.getContentDescription().toString().endsWith(" "+unit));
            assertFalse(value.getText().toString().contains("%"));
        }
        return rows;
    }
    static String title(View r){return ((TextView)r.findViewWithTag("usage-title")).getText().toString();}
    void total(){
        TextView value=a.body.findViewWithTag("usage-total");assertNotNull(value);
        String expected=String.format(Main.PT,"%,d Tokens de saída",PaceFixture.expected(a.group,a.hour));
        assertEquals(expected,value.getContentDescription().toString());
        System.out.println("usage "+profile+" group="+a.group+" hour="+a.hour+" total="+expected);
    }
    void reveal(View item){
        Rect r=new Rect(0,0,item.getWidth(),item.getHeight());a.scroll.offsetDescendantRectToMyCoords(item,r);
        a.scroll.scrollTo(0,Math.max(0,r.top-a.dp(12)));settle();
    }
    void exposed(View item){
        Rect r=new Rect();assertTrue(item.isShown() && item.isEnabled() && item.getGlobalVisibleRect(r));
        assertEquals(item.getWidth(),r.width());assertEquals(item.getHeight(),r.height());
        int[] xy=new int[2];a.dock.bar.getLocationOnScreen(xy);assertTrue("covered by dock: "+r+" / "+xy[1],r.bottom<=xy[1]);
    }
    void floating() throws Exception {
        // Mark only the scrolling layer. Both capsule corners must show through.
        int[] bar=new int[2],body=new int[2],root=new int[2];
        a.dock.bar.getLocationOnScreen(bar);a.body.getLocationOnScreen(body);a.dock.getLocationOnScreen(root);
        int mark=0xff04fb93;android.graphics.drawable.ColorDrawable ink=new android.graphics.drawable.ColorDrawable(mark);
        int y=bar[1]-body[1]+a.dp(3);
        assertTrue(y>0 && y+a.dp(6)<a.body.getHeight());
        android.graphics.drawable.Drawable previous=a.body.getForeground();a.body.setForeground(ink);
        Bitmap b=draw(a.dock);
        try {
            int left=bar[0]-root[0],width=a.dock.bar.getWidth(),line=bar[1]-root[1]+a.dp(3);
            for(int x:new int[]{left+a.dp(8),left+width-a.dp(8)})assertEquals("dock corner",mark,b.getPixel(x,line));
            assertNotEquals(mark,b.getPixel(left+width/2,line));
        }finally{a.body.setForeground(previous);b.recycle();}
        frame("floating");
    }
    void singleAgent() throws Exception {
        a.s.db.beginTransaction();
        try {
            for(String table:new String[]{"ledger","archive"})a.s.db.delete(table,"a<>?",new String[]{agent(0)});
            a.group=1;a.show();settle();assertEquals(0,a.group);assertNull(find(a.body,"Agentes"));
            assertEquals(TITLE,title(rows().get(0)));reveal(find(a.body,"Conversas"));frame("single");
            click("Rotinas");assertEquals(2,a.group);assertEquals(ROUTINE,title(rows().get(0)));
            click("Modelos");assertEquals(3,a.group);assertTrue(Arrays.asList(MODELS).contains(title(rows().get(0))));
            click("Conversas");assertEquals(0,a.group);
        }finally{a.s.db.endTransaction();}
        a.show();settle();assertNotNull(find(a.body,"Agentes"));
        System.out.println("Manager "+profile+" single+multi/floating PASS");
    }
    void checkList(int count) throws Exception {
        List<View> list=rows();assertEquals(count,list.size());
        int end=-1;
        for(View r:list){assertTrue(r.getHeight()>=a.dp(48));if(end>=0)assertEquals("unexpected spacing between usage rows",end,r.getTop());end=r.getBottom();}
        View last=list.get(count-1),summary=find(a.body,"Totais do período"),more=find(a.body,"Mostrar mais");
        assertNotNull(summary);assertTrue(summary.getTop()>=end);
        TextView totals=(TextView)summary,metric=a.body.findViewWithTag("usage-metric");
        assertEquals("Totais do período",totals.getText().toString());
        assertTrue(totals.getCompoundDrawablesRelative()[2].isAutoMirrored());
        assertFalse(metric.getCompoundDrawablesRelative()[2].isAutoMirrored());
        if(count<FIRST_ROUTINE){assertNotNull(more);assertEquals(end,more.getTop());assertTrue(more.getBottom()<=summary.getTop());}
        else assertNull(more);
        a.scroll.scrollTo(0,a.body.getHeight());settle();exposed(summary);exposed(last);if(more!=null)exposed(more);
        frame("end"+count);System.out.println("ranking "+profile+" contiguous="+count+" last+actions=visible");
    }
    void modal(String name,String mustContain,int action,String label) throws Exception {
        AlertDialog d=(AlertDialog)a.dialog;assertNotNull(name,d);assertTrue(d.isShowing());capturable(d.getWindow());
        View body=d.findViewById(android.R.id.content);assertNotNull(body);
        StringBuilder words=new StringBuilder();collect(body,new ArrayList<>(),words);
        assertTrue(name+" missing "+mustContain,words.toString().contains(mustContain));
        assertFalse(words.toString().contains(id(0)));write(body,name);
        Button button=d.getButton(action);assertEquals(label,button.getText().toString());
        if(name.equals("confirm")){
            assertEquals("Autenticar",d.getButton(DialogInterface.BUTTON_POSITIVE).getText().toString());
            assertTrue(words.toString(),words.toString().contains("O reinício pode interromper a conexão e as tarefas em curso."));
            assertFalse(words.toString().contains("2 tarefas em andamento"));
            for(Button b:new Button[]{button,d.getButton(DialogInterface.BUTTON_POSITIVE)}){
                Rect bounds=new Rect();assertTrue(b.isShown() && b.isEnabled() && b.getGlobalVisibleRect(bounds));
                assertEquals(b.getWidth(),bounds.width());assertEquals(b.getHeight(),bounds.height());
            }
        }
        press(button);assertFalse(d.isShowing());assertNull(a.dialog);
    }
    void tap(String desc,long time){
        Explore plot=(Explore)find(a.body,desc);assertNotNull(desc,plot);capturable(a.getWindow());draw(plot).recycle();
        float x=plot.x(time);assertTrue(x>0 && x<plot.getWidth());
        for(int action:new int[]{0,1}){MotionEvent e=MotionEvent.obtain(0,action*55,action,x,plot.getHeight()/2,0);assertTrue(plot.dispatchTouchEvent(e));e.recycle();}
        settle();
    }
    void bridgeNotice() throws Exception {
        int reads=a.refreshes;
        assertNull(a.body.findViewWithTag("bridge-update"));
        JSONObject reply=new JSONObject().put("service","active").put("enabled",true).put("checked",NOW)
            .put("work_count",2).put("uptime",97800);
        a.gatewayResult(true,reply,"",a.epoch);settle();
        TextView note=a.body.findViewWithTag("bridge-update");assertNotNull(note);exposed(note);
        assertEquals("Ponte sem versão informada. Disponível: 1.4.1. Atualize pelo Hermes.",note.getText().toString());
        assertFalse(note.isClickable());
        for(Object version:new Object[]{JSONObject.NULL,"nightly","1.4.1","1.5.0",5}) {
            a.gatewayResult(true,reply.put("bridge_version",version),"",a.epoch);settle();
            assertNull(a.body.findViewWithTag("bridge-update"));
        }
        a.gatewayResult(true,reply.put("bridge_version","1.1.0"),"",a.epoch);settle();
        note=a.body.findViewWithTag("bridge-update");assertNotNull(note);exposed(note);
        assertEquals("Ponte 1.1.0 · 1.4.1 disponível. Atualize pelo Hermes.",note.getText().toString());
        frame("bridge-update");
        a.gatewayResult(false,null,"",a.epoch);settle();assertNull(a.body.findViewWithTag("bridge-update"));
        android.content.SharedPreferences p=Releases.prefs(a);
        try {
            p.edit().putString("source",Releases.slug(a)).putLong("at",NOW).putString("bridge","1.5.0").commit();
            a.gatewayResult(true,reply.put("bridge_version","1.4.1"),"",a.epoch);settle();
            note=a.body.findViewWithTag("bridge-update");assertNotNull(note);
            assertEquals("Ponte 1.4.1 · 1.5.0 disponível. Atualize pelo Hermes.",note.getText().toString());
            a.gatewayResult(true,reply.put("bridge_version","v1.1.0"),"",a.epoch);settle();
            assertEquals("Ponte 1.1.0 · 1.5.0 disponível. Atualize pelo Hermes.",Releases.bridgeNotice(a));
            a.gatewayResult(true,reply.put("bridge_version","1.4.1"),"",a.epoch);settle();
            p.edit().putLong("at",NOW-86400).commit();assertFalse(Releases.bridgeOutdated(a));
        } finally {p.edit().clear().commit();}
        a.show();settle();assertTrue(a.canRestart());assertEquals(reads,a.refreshes);assertEquals(0,a.authAttempts);
    }
    void route(String n,boolean night,boolean violet) throws Exception {
        start(n,night,violet);frame("home");TotalsChecks.run(this,false);FivePanelChecks.run(this);List<View> preview=rows();assertEquals(3,preview.size());
        assertEquals(TITLE,title(preview.get(0)));assertTrue(title(preview.get(1)).contains("Desktop · Atlas"));
        try {
            a.displayTime=NOW+900;Explore live=new Explore(a,null);assertFalse(live.future.isEmpty());
            for(long time:new long[]{NOW+901,RESET}){
                a.displayTime=time;Explore expired=new Explore(a,null);assertTrue(expired.future.isEmpty());
                assertTrue(live.describe(live.future.lastKey()).contains("sem previsão"));
            }
        } finally {a.displayTime=NOW;}
        a.s.db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{NOW-21600,NOW-21580,6,NOW,41,"fixture",0,10,RESET,100-a.p.used.get(NOW-21600)});
        a.s.db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{NOW-22500,NOW-22480,6,NOW-900,41,"projection-v210:recent-6h",0,10,RESET,100-a.p.used.get(NOW-22500)});
        a.s.db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{NOW-86400,NOW-86380,24,NOW,99,"fixture",0,10,RESET+604800,80});
        View note=a.body.findViewWithTag("weekly-outlook");assertNotNull(note);
        assertTrue(note.performClick());settle();capturable(a.dialog.getWindow());
        View content=a.dialog.findViewById(android.R.id.content);
        String forecastSummary=sheetText(content);
        assertTrue(forecastSummary,forecastSummary.contains("Saldo previsto") && forecastSummary.contains("Na renovação"));
        assertTrue(forecastSummary,forecastSummary.contains(Screen.interval(a,a.forecast.future.get(RESET))));
        assertFalse(forecastSummary,forecastSummary.contains("Erro médio"));
        View meter=content.findViewWithTag("balance-meter");assertNotNull(meter);
        TextView range=content.findViewWithTag("forecast-range");assertNotNull(range);
        assertEquals(1,range.getLineCount());assertEquals(0,range.getLayout().getEllipsisCount(0));
        assertTrue(range.getLayout().getLineWidth(0)<=range.getWidth()+1);
        write(content,"forecast");
        View toggle=find(content,"Detalhes");assertNotNull(toggle);
        ViewGroup header=(ViewGroup)toggle;
        View fold=header.getChildAt(header.getChildCount()-1);
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO,fold.getImportantForAccessibility());
        Bitmap collapsed=draw(fold);
        assertTrue(toggle.performClick());settle();
        Bitmap expanded=draw(fold);
        assertFalse(collapsed.sameAs(expanded));collapsed.recycle();expanded.recycle();
        assertEquals("Expandido",toggle.getStateDescription());
        String check=sheetText(content);
        assertTrue(check,check.contains("Erro médio inicial") && check.contains("Erro médio\n"));
        assertTrue(check,check.contains("Em 6 horas\n3,0 p.p.\n1 comparação"));
        assertFalse(check,check.contains("Em 24 horas")); // wrong renewal
        assertTrue(check,check.contains("Medido") && check.contains("41%"));
        assertTrue(check,check.contains(Screen.interval(a,a.forecast.future.get(NOW+21600))));
        write(content,"accuracy");
        ScrollView sheetScroll=(ScrollView)toggle.getParent().getParent();
        assertTrue(sheetScroll.getPaddingRight()>=sheetScroll.getVerticalScrollbarWidth());
        sheetScroll.scrollTo(0,sheetScroll.getChildAt(0).getHeight());settle();
        assertFalse(sheetScroll.canScrollVertically(1));
        assertTrue(find(content,"Fechar").isShown());
        write(content,"forecast-end");
        assertTrue(toggle.performClick());settle();assertEquals(forecastSummary,sheetText(content));
        a.dialog.dismiss();settle();
        a.s.db.execSQL("UPDATE ledger SET pp=CASE WHEN id=? THEN 2.0 ELSE 0.1 END WHERE origin='assinatura'",new Object[]{id(0)});
        // Other-provider rows have no plan share: automatic mode must not hide them.
        assertEquals(2,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
        a.s.db.beginTransaction();
        try {
            a.s.db.execSQL("UPDATE ledger SET origin='assinatura',pp=0.1 WHERE origin<>'assinatura'");
            assertEquals(ActivityRows.WEEKLY,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
            a.s.estimatedLeft=37.8;a.s.estimatedAt=NOW;a.s.estimateStatus="calibrado";
            a.render(false);settle();StringBuilder amounts=new StringBuilder();collect(a.body,new ArrayList<>(),amounts);
            assertTrue(amounts.toString(),amounts.toString().contains("Uso estimado do limite semanal"));assertTrue(amounts.toString().contains("37,8%"));
            frame("estimated");
        } finally { a.s.db.endTransaction(); }
        a.s.db.execSQL("UPDATE ledger SET pp=NULL");a.s.estimatedLeft=Double.NaN;a.s.estimatedAt=0;
        a.render(true);frame("risk");a.render(false);settle();
        tap("Saldo por instante",MIDNIGHT+43200);
        assertEquals(0,a.page); assertNull(a.dialog);
        Explore inspected=a.body.findViewWithTag("plan-graph");
        assertTrue(inspected.cursor>=0);assertNull(find(a.body,"×"));
        press(inspected.investigate);
        assertEquals(1,a.page);assertEquals(DAY,a.day);assertEquals(19,a.p.sum(MIDNIGHT/3600,24),.05);frame("day");
        click("Dia anterior");assertEquals(DAY-1,a.day);assertTrue(Double.isNaN(a.p.sum(MIDNIGHT/3600-17,1)));frame("partial");click("Dia seguinte");
        tap("Consumo por hora. Toque para filtrar a atividade.",MIDNIGHT+18*3600+1800);assertEquals(18,a.hour);total();frame("hour");
        assertNotNull(a.body.findViewWithTag("hour-reading"));
        assertNotNull(a.body.findViewWithTag("activity-period"));
        StringBuilder clean=new StringBuilder();collect(a.body,new ArrayList<>(),clean);
        assertFalse(clean.toString().contains("Registros sem hora"));assertFalse(clean.toString().contains("×"));
        tap("Consumo por hora. Toque para filtrar a atividade.",MIDNIGHT+18*3600+1800);
        assertEquals(-1,a.hour);total();
        click("Dia anterior");click("Dia seguinte");assertEquals(-1,a.hour);total();
        List<View> first=rows();assertEquals(18,first.size());assertEquals(TITLE,title(first.get(0)));
        assertTrue(title(first.get(1)).startsWith("Desktop · Atlas · 17:05"));
        reveal(find(a.body,"Conversas"));frame("chats");press(first.get(0));
        SheetChecks.run(this);
        modal("detail","2 delegações confirmadas",DialogInterface.BUTTON_POSITIVE,"Fechar");
        reveal(first.get(2));floating();checkList(18);click("Mostrar mais");checkList(36);click("Mostrar mais");checkList(45);
        reveal(find(a.body,"Conversas"));
        for(int i:new int[]{1,2,3,0}){
            String tab=new String[]{"Conversas","Agentes","Rotinas","Modelos"}[i];click(tab);assertEquals(i,a.group);total();
            List<View> list=rows();assertEquals(new int[]{45,5,10,3}[i],list.size());
            if(i==2)assertEquals(ROUTINE,title(list.get(0)));
            if(i==1)assertEquals("Aurora",title(list.get(0)));
            if(i==3)assertTrue(Arrays.asList(MODELS).contains(title(list.get(0))));
            if(i==0)break;
            reveal(find(a.body,tab));frame(new String[]{"chats","agents","routines","models"}[i]);
        }
        singleAgent();ActivityChecks.run(this);click("Rotinas");click("Gateway");assertEquals(2,a.page);assertTrue(a.canRestart());assertEquals(2,a.workCount);frame("gw");
        bridgeNotice();
        int before=a.refreshes;click("Reiniciar Gateway");modal("confirm","2 agentes ativos",DialogInterface.BUTTON_NEGATIVE,"Cancelar");
        assertTrue(a.job().isEmpty());assertEquals(0,a.authAttempts);assertEquals(before,a.refreshes);assertTrue(a.canRestart());
        a.disconnected=true;click("Atualizar estado");assertFalse(a.canRestart());assertNull(find(a.body,"Reiniciar Gateway"));frame("offline");
        click("Ajustes");assertEquals(3,a.page);frame("settings");assertNull(find(a.body,"Bloquear agora"));
        assertNull(find(a.body,"Saldo estimado"));
        assertNotNull(find(a.body,"Uso do plano"));
        appearance("Sistema");
        for(String mode:new String[]{"Sistema","Claro","Escuro"}) {
            TextView option=(TextView)find(a.body,mode);assertNotNull(mode,option);
            assertTrue(mode,option.getHeight()>=a.dp(48));
            assertEquals(mode,mode.equals("Sistema"),option.isSelected());
            assertEquals(mode,1,option.getLineCount());assertEquals(mode,0,option.getLayout().getEllipsisCount(0));
        }
        assertNull(find(a.body,"Privacidade"));
        for(String label:new String[]{"Computador","Previsões","Paleta"}) {
            click(label);View sheet=a.dialog.findViewById(android.R.id.content);
            assertNotNull(find(sheet,"Fechar"));String text=sheetText(sheet);
            assertFalse(text,text.contains("Janela de 5 h"));
            if(label.equals("Computador")) {
                assertTrue(text,text.contains("Até 90 dias"));
                assertTrue(text,text.contains("Recentes"));
                assertFalse(text,text.contains("Até 70 dias"));
            }
            if(label.equals("Previsões")) {
                long end=System.nanoTime()+5_000_000_000L;
                while(sheet.findViewWithTag("prediction-ready")==null && System.nanoTime()<end){Thread.sleep(10);settle();}
                text=sheetText(sheet);assertTrue(text,text.contains("48 h"));assertFalse(text,text.contains("Janela de 5 h"));
                press(find(sheet,"Histórico semanal"));write(sheet,"prediction-history");press(find(sheet,"Histórico semanal"));
            }
            write(sheet,"settings-"+label.substring(0,4));
            a.dialog.dismiss();settle();
        }
        PlanUseChecks.check(a, (v, name) -> { settle(); write(v, name); });
        settle();
        ReleaseChecks.run(this);
        int beforeManual=a.refreshes;click("Sincronizar agora");assertEquals(beforeManual+1,a.refreshes);
        click("Atividade");assertEquals(DAY,a.day);assertEquals(2,a.group);click("Plano semanal");assertEquals(0,a.page);
        assertNull(find(a.dock,"Bloquear"));assertEquals(0,a.authAttempts);
        View shown=a.getWindow().getDecorView().findViewById(android.R.id.content);
        View beforeStop=shown.findViewWithTag("plan-graph");assertNotNull(beforeStop);
        controller.pause();capturable(a.getWindow());assertTrue(beforeStop.isShown());controller.stop();
        assertSame(beforeStop,shown.findViewWithTag("plan-graph"));assertEquals(View.VISIBLE,beforeStop.getVisibility());
        controller.restart().start().resume().visible().windowFocusChanged(true);settle();
        assertTrue(a.open);assertEquals(0,a.authAttempts);assertNotNull(a.dock.findViewWithTag("plan-graph"));
        a.disconnected=false;click("Gateway");click("Reiniciar Gateway");
        press(((AlertDialog)a.dialog).getButton(DialogInterface.BUTTON_POSITIVE));
        assertEquals(1,a.authAttempts);assertTrue(a.job().isEmpty());
        a.unauthorized();assertFalse(a.busy);assertTrue(a.job().isEmpty());
        a.s.pref.edit().putString("job",UUID.randomUUID().toString()).commit();
        a.unauthorized();assertFalse(a.busy);assertFalse(a.canRestart());
        int checks=a.refreshes;
        a.reconcileOnce(a.job(),a.epoch);org.robolectric.shadows.ShadowLooper.idleMainLooper(11000,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertEquals(checks+1,a.refreshes);assertFalse(a.job().isEmpty());assertEquals(1,a.authAttempts);
        a.s.pref.edit().remove("job").commit();
        System.out.println("profile "+profile+" accent="+Integer.toHexString(a.accent)+" night="+night+" font="+a.font()+" ledger="+a.count("ledger")+" labels="+a.count("labels")+" pp=NULL delegated=2 aliases=0 cancel=OK PASS");
    }
    void appearance(String selected){
        TextView system=(TextView)find(a.body,"Sistema");
        ViewGroup track=(ViewGroup)system.getParent();
        assertEquals(3,track.getChildCount());
        Bitmap image=draw(track);
        for(String name:new String[]{"Sistema","Claro","Escuro"}){
            TextView item=(TextView)find(a.body,name);assertSame(track,item.getParent());
            boolean on=selected.equals(name);
            android.view.accessibility.AccessibilityNodeInfo info=item.createAccessibilityNodeInfo();
            assertTrue(info.isCheckable());assertEquals(on,info.isChecked());assertEquals(on,item.isSelected());
            assertEquals(name,item.getText().toString());assertFalse(item.getPaint().isUnderlineText());
            for(android.graphics.drawable.Drawable icon:item.getCompoundDrawables())assertNull(icon);
            assertEquals(on?a.bg:a.fg,item.getCurrentTextColor());
            int x=item.getLeft()+item.getWidth()/2;
            assertEquals(name,on?a.accent:a.panel,image.getPixel(x,item.getTop()+a.dp(2)));
            assertEquals(name,on?a.accent:a.panel,image.getPixel(x,item.getBottom()-a.dp(3)));
        }
        image.recycle();
        Dock d=a.dock;
        assertEquals(a.dp(67),d.bar.getHeight());assertEquals(a.dp(286),d.bar.getWidth());
        assertEquals(a.dp(17),d.getHeight()-d.getPaddingBottom()-d.bar.getBottom());
        assertEquals(a.dp(112),a.scroll.getChildAt(0).getPaddingBottom());
        for(int i=0;i<4;i++)assertTrue(d.tab(i).getWidth()>=a.dp(48));
    }
    void motion(boolean night) throws Exception {
        start(night?"390dark":"390light",night,false);
        MotionProbe.run(a);assertEquals(0,a.page);assertTrue(a.open);assertEquals(0,a.authAttempts);
        sampleTransitions();
    }
    long gestureStart;
    void send(int action,float x,float y){
        long now=android.os.SystemClock.uptimeMillis();if(action==MotionEvent.ACTION_DOWN)gestureStart=now;
        MotionEvent event=MotionEvent.obtain(gestureStart,now,action,x,y,0);event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{assertTrue(a.dock.dispatchTouchEvent(event));}finally{event.recycle();}
    }
    void moving(String name,boolean drag) throws Exception {
        Dock d=a.dock;assertEquals(0,a.page);assertEquals(drag,d.drag);assertTrue(d.active>0 && d.active<1);
        for(int i=0;i<=1;i++){
            assertTrue(d.pages[i].isShown());assertEquals((i-d.active)*d.deck.getWidth(),d.pages[i].getTranslationX(),1.5f);
        }
        assertTrue(d.tab(0).isSelected());assertTrue(a.hasWindowFocus());write(d,name);
        System.out.println("root-transition "+profile+" "+name+" active="+d.active+" sourceX="+d.pages[0].getTranslationX()+" targetX="+d.pages[1].getTranslationX()+" arrival="+d.tab(1).phase);
    }
    void sampleTransitions() throws Exception {
        float scale=android.animation.ValueAnimator.getDurationScale();
        boolean paused=org.robolectric.shadows.ShadowChoreographer.isPaused();
        java.time.Duration delay=org.robolectric.shadows.ShadowChoreographer.getFrameDelay();
        try{
            MotionProbe.scale(1);org.robolectric.shadows.ShadowChoreographer.setPaused(true);
            org.robolectric.shadows.ShadowChoreographer.setFrameDelay(java.time.Duration.ofMillis(16));
            a.render(false);MotionProbe.tick(5);Dock d=a.dock;float w=d.deck.getWidth(),x=.73f*w,y=d.getPaddingTop()+a.dp(48);
            send(MotionEvent.ACTION_DOWN,x,y);MotionProbe.tick(2);
            send(MotionEvent.ACTION_MOVE,x-.20f*w,y);MotionProbe.tick(3);moving("drag20",true);
            send(MotionEvent.ACTION_MOVE,x-.50f*w,y);MotionProbe.tick(3);moving("drag50",true);
            send(MotionEvent.ACTION_CANCEL,x-.50f*w,y);MotionProbe.tick(40);assertEquals(0f,d.active,0f);assertEquals(0,a.page);
            float bx=d.bar.getLeft()+d.bar.getPaddingLeft()+1.5f*d.bar.step(),by=d.bar.getY()+d.bar.getHeight()/2f;
            send(MotionEvent.ACTION_DOWN,bx,by);MotionProbe.tick(1);send(MotionEvent.ACTION_UP,bx,by);
            for(int k=0;k<16 && d.active<.4f;k++)MotionProbe.tick(1);
            assertTrue(d.active>=.4f && d.active<.75f && d.tab(1).playing());moving("tabmid",false);
            MotionProbe.tick(45);assertEquals(1,a.page);assertEquals(1f,d.active,0f);assertTrue(d.tab(1).isSelected());
            write(d,"tabend");
        }finally{
            MotionProbe.scale(scale);org.robolectric.shadows.ShadowChoreographer.setFrameDelay(delay);
            org.robolectric.shadows.ShadowChoreographer.setPaused(paused);
        }
    }
    // Run the real foreground worker with a delayed transport and controlled Mini.
    // Time network and provider boundaries separately from SQLite + screen work.
    static final class HeldStore extends Store {
        final java.util.concurrent.CountDownLatch started=new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        int syncs,inferences,loads,miniMode,aliasWrites;
        boolean incomplete;
        Pace week;
        List<long[]> brief;
        final java.util.concurrent.CountDownLatch miniStarted=new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch fiveStarted=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch holdMini=new java.util.concurrent.CountDownLatch(0);
        java.util.concurrent.CountDownLatch holdFive=new java.util.concurrent.CountDownLatch(0);
        HeldStore(Main m){super(m);}
        @Override public boolean commitAlias(SharedPreferences.Editor edit){
            aliasWrites++;return super.commitAlias(edit);
        }
        @Override public JSONObject call(String op,String job,JSONObject pair)throws Exception {
            assertEquals("sync",op);assertNull(pair);syncs++;started.countDown();
            assertTrue(release.await(10,java.util.concurrent.TimeUnit.SECONDS));
            if(incomplete)throw new Store.Incomplete(false);
            return new JSONObject().put("unchanged",week==null).put("more",false);
        }
        @Override public Pace load(){loads++;return week!=null?week:super.load();}
        @Override public List<long[]> loadFive(){
            fiveStarted.countDown();
            try{assertTrue(holdFive.await(10,java.util.concurrent.TimeUnit.SECONDS));}
            catch(InterruptedException stop){throw new AssertionError(stop);}
            return brief!=null?brief:super.loadFive();
        }
        @Override public boolean hasMini(){return true;}
        @Override public float[][] mini(float[] input){
            inferences++;miniStarted.countDown();
            try{assertTrue(holdMini.await(8,java.util.concurrent.TimeUnit.SECONDS));}
            catch(InterruptedException stop){throw new AssertionError(stop);}
            if(miniMode==1)throw new IllegalStateException("synthetic");
            if(miniMode==2)return new float[][]{{11,11,11},{49,50,50},{95,96,96}};
            return new float[][]{{1,2,4},{6,9,11},{9,17,20}};
        }
        @Override public float[][] weeklyMini(float[] input,int hours){
            assertEquals(48,hours);inferences++;
            float[][] rows = new float[175][3];
            for (int i=7;i<rows.length;i++) rows[i]=new float[]{0,(i-6)*.4f,i-6};
            return rows;
        }
    }
    private void drainWorker() throws Exception {
        a.worker.submit(()->{}).get(12,java.util.concurrent.TimeUnit.SECONDS);
        settle();
    }
    private HeldStore heldStore() {
        a.s.db.close();HeldStore store=new HeldStore(a);a.s=store;return store;
    }
    void checkWorker()throws Exception {
        a.go(0);settle();a.s.db.close();HeldStore fake=new HeldStore(a);a.s=fake;
        a.p=new Pace();a.forecast=null;a.syncWorker();a.syncWorker();
        try{
            assertTrue(fake.started.await(8,java.util.concurrent.TimeUnit.SECONDS));settle();
            assertTrue(a.busy);assertEquals(1,fake.syncs);assertEquals(NOW,a.p.t);
            assertNotNull(a.dock.findViewWithTag("plan-graph"));assertEquals(0,fake.inferences);
        }finally{fake.release.countDown();}
        a.worker.submit(()->{}).get(12,java.util.concurrent.TimeUnit.SECONDS);settle();
        assertFalse(a.busy);assertEquals(1,fake.inferences);assertNotNull(a.forecast);
        assertTrue(a.forecast.hourly);assertEquals(48,a.forecast.sources.size());
        Projection held=a.forecast;int before=fake.loads;
        a.syncWorker();a.worker.submit(()->{}).get(12,java.util.concurrent.TimeUnit.SECONDS);settle();
        assertEquals(2,fake.syncs);assertEquals(before,fake.loads);assertEquals(1,fake.inferences);
        assertSame(held,a.forecast);assertFalse(a.busy);assertTrue(a.message.isEmpty());
        System.out.println("Sync worker PASS: committed chart before network, coalesced taps, skipped repeated load/forecast");
    }
    private static String sheetText(View v) {
        StringBuilder words=new StringBuilder();collect(v,new ArrayList<>(),words);return words.toString();
    }
    private View forecastDialog() {
        Screen.forecast(a);settle();return a.dialog.findViewById(android.R.id.content);
    }
    private int dayColor(CalendarGrid grid,long day){
        int i=(int)(day-grid.first);
        Bitmap bitmap=draw(grid);
        try{return bitmap.getPixel((int)(grid.left+grid.step*(i/7+.5f)),(int)(grid.top+grid.row*(i%7+.5f)));}
        finally{bitmap.recycle();}
    }
    private View calendarLegend(String peak){
        View line=a.body.findViewWithTag("calendar-legend");assertNotNull(line);
        StringBuilder text=new StringBuilder();collect(line,new ArrayList<>(),text);
        assertTrue(text.toString(),text.toString().contains(peak));
        assertTrue(line.getContentDescription().toString().contains(peak));
        return line;
    }
    private static void visibleInk(int ink,int paper) {
        assertEquals(255,Color.alpha(ink));
        double lo=Color.luminance(ink),hi=Color.luminance(paper);
        double ratio=(Math.max(lo,hi)+.05)/(Math.min(lo,hi)+.05);
        assertTrue(Integer.toHexString(ink)+" on "+Integer.toHexString(paper)+": "+ratio,ratio>=3);
    }
    private void calendarInk(CalendarGrid grid,double peak) {
        Bitmap tile=Bitmap.createBitmap(44,44,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(tile);
        Explore bars=ActivityChecks.graph(a);
        int previous=a.hour;
        try {
            for(int mode:new int[]{1,2})for(int palette=0;palette<=7;palette++) {
                a.s.pref.edit().putInt("appearance",mode).putInt("pace_palette",palette).apply();a.palette();
                for(int i=0;i<=100;i++) {
                    grid.tile(c,22,22,20,peak*i/100,true,false);
                    visibleInk(grid.paint.getColor(),tile.getPixel(22,22));
                }
                grid.tile(c,22,22,20,-1,false,false);visibleInk(grid.paint.getColor(),a.bg);
                // First column predates this history. Sample the dot, not the selection stroke.
                visibleInk(dayColor(grid,grid.first),a.bg);
                a.hour=17;Bitmap b=draw(bars);
                try {
                    int y=(int)bars.bottom-4;
                    int context=b.getPixel((int)bars.x(MIDNIGHT+18*3600+1800),y);
                    visibleInk(context,a.panel);assertNotEquals(a.accent,context);
                    assertEquals(a.accent,b.getPixel((int)bars.x(MIDNIGHT+17*3600+1800),y));
                } finally {b.recycle();}
            }
        } finally {
            a.hour=previous;tile.recycle();
            a.s.pref.edit().remove("appearance").remove("pace_palette").apply();a.palette();
        }
    }
    @Test public void calendarScale() throws Exception {
        start("320heatlarge",false,false);
        a.p.hourly.clear();a.s.epoch=Screen.start(DAY-5);
        double[] totals={95,0,4.5,12,16,20.5,20.5}; // first value is outside the history
        for(int i=0;i<totals.length;i++)a.p.hourly.put(Screen.start(DAY-6+i)/3600,totals[i]);
        a.go(1);settle();
        CalendarGrid grid=a.body.findViewWithTag("calendar");
        assertEquals(a.accent,dayColor(grid,DAY));assertEquals(a.accent,dayColor(grid,DAY-1));
        assertNotEquals("16% is below the visible peak",a.accent,dayColor(grid,DAY-2));
        assertNotEquals(dayColor(grid,DAY-2),dayColor(grid,DAY-3));
        int low=dayColor(grid,DAY-4),zero=dayColor(grid,DAY-5);
        assertNotEquals(zero,low);assertTrue(grid.partial((int)(DAY-grid.first)));
        calendarInk(grid,20.5);
        write(a.dock,"calendar-peak");
        View legend=calendarLegend("20,5%");press(legend);
        TextView help=a.dialog.findViewById(android.R.id.message);
        assertTrue(help.getText().toString().contains("20,5%"));
        assertFalse(help.getText().toString().contains("12% ou mais"));
        a.dialog.dismiss();settle();
        assertTrue(grid.onKeyDown(KeyEvent.KEYCODE_DPAD_UP,new KeyEvent(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_DPAD_UP)));
        settle();assertEquals(DAY-1,a.day);grid=a.body.findViewWithTag("calendar");
        assertEquals(low,dayColor(grid,DAY-4));calendarLegend("20,5%");
        a.p.hourly.tailMap(Screen.start(DAY-3)/3600).clear();a.show();settle();
        grid=a.body.findViewWithTag("calendar");calendarLegend("4,5%");
        assertEquals(a.accent,dayColor(grid,DAY-4));assertEquals(zero,dayColor(grid,DAY-5));
        assertEquals(Color.TRANSPARENT,dayColor(grid,DAY-3));
        a.p.hourly.remove(Screen.start(DAY-4)/3600);a.show();settle();
        grid=a.body.findViewWithTag("calendar");assertTrue(grid.measured);
        assertEquals(zero,dayColor(grid,DAY-5));
        calendarLegend("0%");write(a.dock,"calendar-zero");
        // Only the hidden reading remains: switch to interval counts, never percentages.
        a.p.hourly.remove(Screen.start(DAY-5)/3600);a.show();settle();
        grid=a.body.findViewWithTag("calendar");assertFalse(grid.measured);
        assertEquals(a.accent,dayColor(grid,DAY));
        calendarLegend(grid.intervals[(int)(DAY-grid.first)]+" intervalos");
        write(a.dock,"calendar-intervals");
    }
    @Test public void resetHour() {
        long h=MIDNIGHT+21*3600;
        for(int scenario=0;scenario<4;scenario++) {
            Pace p=new Pace();
            for(long t=MIDNIGHT-300;t<=NOW;t+=300){
                if(scenario==1 && t>=h+600 && t<h+2400)continue;
                p.add(t,t<h+300?99:t==h+300?(scenario==2?99:100):0,
                    t<h+600 || scenario==3?NOW+86400:NOW+432000);
            }
            Screen.Day day=new Screen.Day(p,DAY,NOW);
            assertEquals(scenario==0?24:23,day.complete);
            assertTrue(Double.isNaN(p.span(h,h+3600)));
            if(scenario==0)assertEquals(1.,day.total,0.);
        }
    }
    private void checkSubtotal(String expected, String coverage) {
        click("Totais do período");View body=a.dialog.findViewById(android.R.id.content);
        TextView amount=body.findViewWithTag("totals-amount");
        String value=expected.split(" ",2)[0];
        assertEquals(value,amount.getText().toString());
        assertTrue(sheetText(body),sheetText(body).contains(coverage));
        String spoken=body.findViewWithTag("totals-metric").getContentDescription().toString();
        assertTrue(spoken,spoken.contains(value) && spoken.contains(coverage));
        assertFalse(sheetText(body).contains("Por chamada"));
        a.dialog.dismiss();settle();
    }
    @Test public void resetActivity() throws Exception {
        start("390reset",true,true);
        a.go(1);settle();a.scope=Screen.DAY;a.day=DAY;a.hour=-1;a.group=0;
        a.p=new Pace();long reset=MIDNIGHT+19*3600;
        for(long t=MIDNIGHT;t<=NOW;t+=300)
            a.p.add(t,t<reset?99:0,t<reset?MIDNIGHT+86400:reset+604800);
        a.s.db.execSQL("UPDATE ledger SET pp=0.1,origin='assinatura'");
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);
        assertNotNull(a.body.findViewWithTag("usage-row"));assertTrue(ActivityChecks.graph(a).activity.shares);
        assertTrue(((android.widget.TextView)a.body.findViewWithTag("usage-value")).getText().toString().contains("%"));
        a.s.db.delete("ledger","id<>?",new String[]{id(0)});
        a.s.db.execSQL("UPDATE ledger SET pp=NULL WHERE task='auxiliar'");
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);
        assertTrue(((TextView)a.body.findViewWithTag("usage-value")).getText().toString().endsWith("% parcial"));
        String subtotal=((TextView)a.body.findViewWithTag("usage-value")).getText().toString();
        a.body.findViewWithTag("usage-row").performClick();settle();
        assertEquals(subtotal,((TextView)a.dialog.findViewById(android.R.id.content).findViewWithTag("session-amount")).getText().toString());
        a.dialog.dismiss();settle();
        assertEquals(subtotal,((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        checkSubtotal(subtotal,"1 de 3 intervalos");
        a.hour=18;ActivityChecks.refresh(a,ActivityRows.WEEKLY);checkSubtotal(subtotal,"1 de 3 intervalos");
        a.hour=-1;
        assertTrue(Double.isNaN(new ActivityRows.Selection(a,MIDNIGHT,NOW,false).total.pp));
        a.p.t=MIDNIGHT+19*3600;
        a.s.db.execSQL("UPDATE ledger SET first_at=?,last_at=? WHERE task='auxiliar'",new Object[]{a.p.t+1,a.p.t+60});
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);
        String pending=subtotal.replace(" parcial"," até "+a.date(a.p.t,"HH:mm"));
        assertEquals(pending,((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        assertEquals(pending,((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        checkSubtotal(pending,"até "+a.date(a.p.t,"HH:mm"));
        a.body.findViewWithTag("usage-row").performClick();settle();
        assertEquals(pending,((TextView)a.dialog.findViewById(android.R.id.content).findViewWithTag("session-amount")).getText().toString());
        a.dialog.dismiss();settle();
        a.s.db.execSQL("UPDATE ledger SET first_at=?,last_at=? WHERE task='auxiliar' AND outp=23843",new Object[]{a.p.t-60,a.p.t});
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);
        assertEquals(subtotal,((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        a.s.db.execSQL("UPDATE ledger SET pp=0 WHERE task='principal'");
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);checkSubtotal(ActivityRows.weekly(a,0),"1 de 3 intervalos · 1 pendente");
        a.s.db.execSQL("UPDATE ledger SET pp=NULL");
        ActivityChecks.refresh(a,ActivityRows.WEEKLY);
        assertNotNull(a.body.findViewWithTag("usage-row"));assertNull(a.body.findViewWithTag("activity-hours"));
        assertEquals("—",((android.widget.TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        click("Totais do período");View sheet=a.dialog.findViewById(android.R.id.content);
        assertEquals("—",((TextView)sheet.findViewWithTag("totals-amount")).getText().toString());
        a.dialog.dismiss();settle();
        // Restore the seeded weekly cycle: the reset fixture deliberately put
        // these rows before its last renewal.
        a.p=a.s.load();a.forecast=Projection.make(a.p,a.q);
        a.go(0);settle();
        assertTrue(sheetText(a.body).contains("Ainda sem estimativas para este período."));
        assertFalse(sheetText(a.body).contains("Em Ver tudo"));
        click("Ver toda a atividade do ciclo");assertEquals(Screen.CYCLE,a.scope);
        assertFalse(sheetText(a.body).contains("Em Ver tudo"));
        assertFalse(sheetText(a.body).contains("Selecione outra métrica"));
        assertNotNull(a.body.findViewWithTag("usage-metric"));
    }
    @Test public void preferences() throws Exception {
        start("390prefs",true,false);
        assertFalse(sheetText(a.body).contains("desde a primeira leitura"));
        click("Ajustes");
        a.displayTime=NOW+900;click("Previsões");
        View status=a.dialog.findViewById(android.R.id.content);
        long deadline=System.nanoTime()+5_000_000_000L;
        while(status.findViewWithTag("prediction-ready")==null && System.nanoTime()<deadline){Thread.sleep(10);settle();}
        assertTrue(sheetText(status),sheetText(status).contains("Ativas"));
        a.displayTime=NOW+901;
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1,java.util.concurrent.TimeUnit.SECONDS);
        deadline=System.nanoTime()+5_000_000_000L;
        while(!sheetText(status).contains("Leitura desatualizada") && System.nanoTime()<deadline){Thread.sleep(10);settle();}
        assertTrue(sheetText(status),sheetText(status).contains("Leitura desatualizada"));
        assertFalse(sheetText(status).contains("Ativas"));
        a.dialog.dismiss();settle();a.displayTime=NOW;
        for(String theme:new String[]{"Escuro","Claro"}) {
            click(theme);assertEquals(theme.equals("Escuro"),a.dark);
            assertEquals(theme.equals("Escuro")?2:1,a.s.pref.getInt("appearance",-1));
            assertEquals(3,a.page);assertTrue(find(a.body,theme).isSelected());
            java.util.Set<Integer> accents=new java.util.HashSet<>();
            for(int i=0;i<8;i++) {
                click("Paleta");View select=a.dialog.getWindow().getDecorView().findViewWithTag("color-"+i);press(select);
                assertNull(a.dialog);assertEquals(i,a.s.pref.getInt("pace_palette",-1));
                int color=a.accent;a.palette();assertEquals(color,a.accent);
                if(i>0)assertTrue(accents.add(color));
                appearance(theme);frame("theme-"+theme+"-"+i);
            }
        }
        click("Sistema");assertEquals(0,a.s.pref.getInt("appearance",-1));
        assertTrue(a.dark);assertTrue(find(a.body,"Sistema").isSelected());assertEquals(3,a.page);
    }
    @Test public void initialWeeklyCurve() throws Exception {
        start("390initial",false,true);
        a.p=new Pace();
        for(int i=0;i<=1152;i++) a.p.add(NOW-96*3600+i*300L, i/24.0, NOW+72*3600);
        float[][] output={{1,3,6},{2,15,54},{5,36,70},{9,61,90},{11,80,95},{9,61,90},{8,60,89}};
        a.forecast=Projection.weekly(a.p,output,new double[3][]);
        a.show();settle();
        Explore plot=a.body.findViewWithTag("plan-graph");
        assertEquals(288,plot.future.size());assertTrue(a.forecast.earlyShape);
        assertTrue(plot.describe(NOW+9*3600).contains("Previsão"));
        assertTrue(plot.describe(a.p.reset+1).contains("sem previsão"));
        assertTrue(a.body.findViewWithTag("weekly-outlook").getContentDescription().toString().contains("Fim estimado"));
        write(a.dock,"curve");
        output[3][1]=45;
        a.forecast=Projection.weekly(a.p,output,new double[3][]);
        a.show();settle();
        assertTrue(a.body.findViewWithTag("weekly-outlook").getContentDescription().toString().contains("Risco em uso alto"));
        write(a.dock,"upper-only");
    }
    @Test public void weeklySheet() throws Exception {
        start("390weekly",false,true);
        a.render(true);settle();View sheet=forecastDialog();
        assertTrue(sheetText(sheet).contains(a.forecast.centralAt > 0 ? "Fim estimado" : "Fim com uso alto"));
        if (a.forecast.riskAt != a.forecast.centralAt) assertTrue(sheetText(sheet).contains("Fim com uso alto"));
        write(sheet,"risk");
        a.dialog.dismiss();settle();a.render(false);settle();
        a.displayTime=NOW+900;sheet=forecastDialog();
        int attempts=a.refreshes;
        assertNotNull(sheet.findViewWithTag("forecast-range"));
        a.displayTime++;org.robolectric.shadows.ShadowLooper.idleMainLooper(1100,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertSame(sheet,a.dialog.findViewById(android.R.id.content));assertEquals(attempts,a.refreshes);
        assertTrue(sheetText(sheet).contains("Leitura desatualizada"));
        assertNull(sheet.findViewWithTag("forecast-range"));assertNotNull(find(sheet,"Atualizar"));
        a.dialog.dismiss();settle();a.displayTime=NOW;
        a.forecast=null;sheet=forecastDialog();assertTrue(sheetText(sheet).contains("Sem previsão"));
        assertNull(sheet.findViewWithTag("forecast-range"));a.dialog.dismiss();settle();
        a.p.reset=0;sheet=forecastDialog();assertNull(sheet.findViewWithTag("balance-meter"));
        assertTrue(sheetText(sheet).contains("Não confirmada"));a.dialog.dismiss();settle();

        // One short horizon, ending well before the renewal. All times are São Paulo time.
        a.s.db.execSQL("DELETE FROM issued");a.s.db.execSQL("DELETE FROM usage");
        long at=Screen.start(java.time.LocalDate.of(2026,12,20).toEpochDay())+17*3600, reset=at+6*86400+2*3600+21*60;
        for(int i=16;i>=0;i--)a.s.db.execSQL("INSERT INTO usage VALUES(?,?,?)",
                new Object[]{at-i*900,8-i*.5,reset});
        for(int i=4;i>1;i--){
            long start=at-3600*i;
            a.s.db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{start,start+180,1,start+3600,
                    92+(i-1)*2+(i==2?1:2),"projection-v210:recent-6h",0,10,reset,92+i*2});
        }
        a.s.db.execSQL("INSERT INTO issued VALUES(?,?,?,?,?,?,?,?,?,?)",new Object[]{at-10800,at-10620,3,at,98,
                "projection-v210:recent-6h",0,10,reset,98});
        a.p=new Pace();for(int i=16;i>=0;i--)a.p.add(at-i*900,8-i*.5,reset);
        a.displayTime=at;assertEquals(at,a.p.t);
        a.forecast=Projection.make(a.p,new double[3][]);a.forecast.future.clear();
        a.forecast.future.put(at+21600,new double[]{0,3,7});a.forecast.provisional=true;
        a.forecast.basis="Provisória · 4 períodos de 6 h";
        sheet=forecastDialog();String summary=sheetText(sheet);
        assertTrue(summary,summary.contains("Hoje às 23h") && summary.contains("85% a 92%"));
        assertTrue(summary,summary.contains("87,1%") && !summary.contains("Na renovação"));
        assertFalse(summary,summary.contains("períodos") || summary.contains("acima do ideal"));
        write(sheet,"summary");assertTrue(find(sheet,"Detalhes").performClick());settle();
        String full=sheetText(sheet);
        assertTrue(full,full.contains("4 períodos de 6 h") && full.contains("1,7 p.p.") && full.contains("6,0 p.p."));
        assertTrue(full,full.contains("Previsão das 14:03") && full.contains("98%"));
        write(sheet,"details");a.dialog.dismiss();settle();
        sheet=forecastDialog();assertEquals(summary,sheetText(sheet));a.dialog.dismiss();settle();
        a.displayTime=at+900;sheet=forecastDialog();press(find(sheet,"Detalhes"));
        a.displayTime++;org.robolectric.shadows.ShadowLooper.idleMainLooper(1100,java.util.concurrent.TimeUnit.MILLISECONDS);
        assertTrue(sheetText(sheet),sheetText(sheet).contains("Previsão das 14:03"));
        assertNull(sheet.findViewWithTag("forecast-range"));assertNotNull(find(sheet,"Atualizar"));
        a.dialog.dismiss();settle();
    }
    @Test public void planWindowExpiry() throws Exception {
        start("320expirylarge",false,false);
        int attempts=a.refreshes;
        for(boolean shortFirst:new boolean[]{true,false}) {
            a.displayTime=NOW;
            long weekly=NOW+(shortFirst?6:3),brief=NOW+(shortFirst?3:6);
            a.p=new Pace();a.p.add(NOW-300,20,weekly);a.p.add(NOW,31,weekly);
            TreeMap<Long,Double> history=new TreeMap<>();history.put(NOW-300,100.0);history.put(NOW,96.0);
            a.five=new FiveHour.Result(NOW,brief,96,false,"",history,new TreeMap<>(),Collections.emptySet());
            PlanUse.show(a);View body=a.dialog.findViewById(android.R.id.content);
            assertNull(body.findViewWithTag("plan-details"));
            assertTrue(body.findViewWithTag("plan-week").isSelected());
            settle();
            assertTrue(body.findViewWithTag("plan-short").getHeight() >= a.dp(48));
            if(shortFirst)press(body.findViewWithTag("plan-short"));
            assertEquals(shortFirst?"4%":"11%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            a.displayTime=NOW+3;org.robolectric.shadows.ShadowLooper.idleMainLooper(3100,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertNull(body.findViewWithTag("plan-short"));assertNull(body.findViewWithTag("plan-week"));
            assertNull(body.findViewWithTag("plan-calibration"));
            assertTrue(sheetText(body),sheetText(body).contains(shortFirst?"Exibindo a semana":"Exibindo as 5 h"));

            assertEquals(shortFirst?"11%":"4%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            a.displayTime=NOW+6;org.robolectric.shadows.ShadowLooper.idleMainLooper(3100,java.util.concurrent.TimeUnit.MILLISECONDS);
            assertTrue(sheetText(body).contains("Sem leitura atual"));assertNull(body.findViewWithTag("plan-observed"));
            assertEquals(attempts,a.refreshes);a.dialog.dismiss();settle();
        }
        a.displayTime=NOW;a.go(3);settle();click("Uso do plano");
        View original=a.dialog.findViewById(android.R.id.content);
        press(original.findViewWithTag("plan-short"));
        rotateFixture();assertEquals(3,a.page);assertFalse(original.isAttachedToWindow());
        if(a.dialog==null)click("Uso do plano");
        View reopened=a.dialog.findViewById(android.R.id.content);
        assertNotSame(original,reopened);assertNotNull(reopened.findViewWithTag("plan-use"));
        assertNull(reopened.findViewWithTag("plan-calibration"));
        press(find(reopened,"Fechar"));assertNull(a.dialog);
    }
    @Test public void shortDestination() throws Exception {
        start("390shortday",false,false);
        a.group=3;a.metric=2;a.hour=18;a.day=DAY-1;a.go(1);settle();
        a.s.pref.edit().putInt("short_usage_metric",0).commit();
        TreeMap<Long,Double> history=new TreeMap<>();history.put(NOW-300,100.0);history.put(NOW,96.0);
        a.five=new FiveHour.Result(NOW,NOW+3600,96,false,"",history,new TreeMap<>(),Collections.emptySet());
        a.shortSelected=true;a.go(0);settle();
        assertEquals(3,a.group);assertEquals(18,a.hour);
        View day=a.body.findViewWithTag("short-day");
        assertEquals("Ver conversas de "+a.date(MIDNIGHT,"dd/MM")+" em Atividade",day.getContentDescription());
        press(day);assertEquals(1,a.page);assertEquals(DAY,a.day);assertEquals(Screen.DAY,a.scope);
        assertEquals(-1,a.hour);assertEquals(0,a.group);assertEquals(2,a.metric);
        assertEquals(0,a.s.pref.getInt("short_usage_metric",-1));assertEquals(0,a.scroll.getScrollY());
        assertEquals(TITLE,title(rows().get(0)));
    }
    private void rotateFixture() {
        Store seeded=a.s;
        controller.recreate();a=controller.get();settle();
        // seed() uses an independent connection, outside the ViewModel's lifetime.
        if(seeded!=a.s && seeded.db.isOpen())seeded.db.close();
    }
    @Test public void readingPosition() throws Exception {
        start("320returnlarge",false,false);
        Explore plot=a.body.findViewWithTag("plan-graph");
        assertTrue(plot.performAccessibilityAction(ChartGesture.ZOOM_IN,null));plot.read(MIDNIGHT+43200);
        long start=plot.getWindowStart(),end=plot.getWindowEnd(),cursor=plot.cursor;
        a.go(1);settle();a.day=DAY;a.hour=-1;a.group=0;ActivityChecks.refresh(a,2);
        a.s.pref.edit().putString(ActivityRows.key(agent(34),id(34)),"Oficina")
            .putString(ActivityRows.key(agent(35),id(35)),"Oficina").commit();
        a.show();settle();click("Mostrar mais");List<View> list=rows();assertEquals(36,list.size());
        View target=list.get(35);assertEquals("Oficina",title(target));assertEquals(title(list.get(34)),title(target));
        reveal(target);exposed(target);int[] before=new int[2];target.getLocationOnScreen(before);
        press(target);press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        AlertDialog editor=(AlertDialog)a.dialog;EditText field=(EditText)editor.getCurrentFocus();
        field.setText("www.invalid.example");press(editor.getButton(AlertDialog.BUTTON_POSITIVE));
        assertSame(editor,a.dialog);assertTrue(field.hasFocus());assertNotNull(field.getError());
        assertEquals("www.invalid.example",field.getText().toString());assertFalse(field.isSaveEnabled());
        assertEquals("Oficina",ActivityRows.alias(a,agent(35),id(35)));
        press(editor.getButton(AlertDialog.BUTTON_NEGATIVE));
        assertEquals("Oficina",((TextView)a.dialog.getWindow().getDecorView().findViewWithTag("session-title")).getText().toString());
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        editor=(AlertDialog)a.dialog;field=(EditText)editor.getCurrentFocus();field.setText("Oficina B");
        a.s.db.execSQL("UPDATE ledger SET outp=900000 WHERE id=?",new Object[]{id(41)});
        press(editor.getButton(AlertDialog.BUTTON_POSITIVE));drainWorker();assertNull(a.dialog);
        assertEquals("Oficina B",ActivityRows.alias(a,agent(35),id(35)));
        assertEquals("Oficina",ActivityRows.alias(a,agent(34),id(34)));
        target=rows().get(36);assertEquals("Oficina B",title(target));exposed(target);
        int[] after=new int[2];target.getLocationOnScreen(after);assertEquals(before[1],after[1],2);assertTrue(target.hasFocus());
        click("Ajustes");View tone=find(a.body,"Paleta");reveal(tone);press(tone);
        press(a.dialog.getWindow().getDecorView().findViewWithTag("color-2"));
        assertTrue(find(a.body,"Paleta").hasFocus());
        rotateFixture();assertEquals(3,a.page);
        assertEquals(Arrays.asList(0,1,3),a.dock.trail);assertTrue(a.dock.back());settle();
        assertEquals(1,a.page);assertEquals(DAY,a.day);assertEquals(2,a.metric);
        target=rows().get(36);assertEquals("Oficina B",title(target));exposed(target);
        assertTrue(a.dock.back());settle();assertEquals(0,a.page);assertTrue(a.job().isEmpty());
        plot=a.body.findViewWithTag("plan-graph");assertEquals(start,plot.getWindowStart());
        assertEquals(end,plot.getWindowEnd());assertEquals(cursor,plot.cursor);assertTrue(plot.selection.isShown());
        assertTrue(a.dock.back());assertEquals(-1,plot.cursor);assertFalse(a.dock.back());
    }
    @Test public void aliasRecreation() throws Exception {
        start("320aliasdouble",false,false);a.go(1);settle();press(rows().get(0));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        EditText field=(EditText)a.dialog.getCurrentFocus();field.setText("Rascunho");field.setSelection(3);
        rotateFixture();
        assertFalse(a.s.pref.contains(ActivityRows.key(agent(0),id(0))));
        field=(EditText)a.dialog.getCurrentFocus();assertEquals("Rascunho",field.getText().toString());
        assertEquals(3,field.getSelectionStart());a.dialog.cancel();settle();
        assertEquals(TITLE,((TextView)a.dialog.getWindow().getDecorView().findViewWithTag("session-title")).getText().toString());
        String local=ActivityRows.key(agent(0),id(0));assertFalse(a.s.pref.contains(local));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        field=(EditText)a.dialog.getCurrentFocus();field.setText("www.invalid.example");
        field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);settle();
        assertNotNull(field.getError());assertFalse(a.s.pref.contains(local));
        field.setText("Laboratório");field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);drainWorker();
        assertNull(a.dialog);assertEquals("Laboratório",a.s.pref.getString(local,null));
        press(rows().get(0));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        field=(EditText)a.dialog.getCurrentFocus();field.setText("");
        press(((AlertDialog)a.dialog).getButton(AlertDialog.BUTTON_POSITIVE));drainWorker();
        assertFalse(a.s.pref.contains(local));assertEquals(TITLE,title(rows().get(0)));
    }
    static boolean hasEndMark(View row){
        ViewGroup group=(ViewGroup)row;
        return group.getChildAt(group.getChildCount()-1) instanceof ImageView;
    }
    @Test public void replyDuringGesture() throws Exception {
        start("320replylarge",false,false);a.s.db.close();HeldStore store=new HeldStore(a);a.s=store;
        a.go(3);settle();int reads=a.refreshes;
        a.miniResult="Mini verificado · 12 ms";a.show();settle();View test=find(a.body,"Testar Chronos-3 Mini");
        assertTrue(sheetText(test).contains("12 ms"));assertTrue(sheetText(test).contains("Testar novamente"));
        assertTrue(hasEndMark(find(a.body,"Computador")));assertFalse(hasEndMark(test));
        assertFalse(sheetText(test).contains("›"));reveal(test);exposed(test);
        Dock d=a.dock;float w=d.deck.getWidth(),x=w*.28f,y=ActivityChecks.y(a,test);
        send(MotionEvent.ACTION_DOWN,x,y);send(MotionEvent.ACTION_MOVE,x+.4f*w,y);
        assertTrue(d.drag);String key=UUID.randomUUID().toString();a.s.pref.edit().putString("job",key).commit();
        a.gatewayResult(true,new JSONObject().put("job","rejected"),key,a.epoch);
        assertTrue(a.job().isEmpty());assertSame(d,a.dock);assertTrue(d.touching);
        send(MotionEvent.ACTION_MOVE,x+.12f*w,y);send(MotionEvent.ACTION_CANCEL,x,y);settle();
        assertEquals(3,a.page);assertEquals(0,store.inferences);assertEquals(reads,a.refreshes);
        store.holdMini=new java.util.concurrent.CountDownLatch(1);
        try {
            test=find(a.body,"Testar Chronos-3 Mini");assertTrue(test.performClick());a.testMini();
            settle();assertTrue(a.testing);assertFalse(find(a.body,"Testar Chronos-3 Mini").isEnabled());
            d=a.dock;send(MotionEvent.ACTION_DOWN,x,y);send(MotionEvent.ACTION_MOVE,x+.4f*w,y);
        } finally {store.holdMini.countDown();}
        a.worker.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);settle();
        assertSame(d,a.dock);assertTrue(d.drag);assertFalse(a.testing);assertEquals(1,store.inferences);
        send(MotionEvent.ACTION_CANCEL,x,y);settle();assertEquals(3,a.page);assertEquals(reads,a.refreshes);
        assertNotSame(d,a.dock);assertTrue(d.dead);assertTrue(a.dock.isShown());
        test=find(a.body,"Testar Chronos-3 Mini");assertTrue(test.isEnabled());
        assertTrue(sheetText(test).contains("Saída divergente"));assertTrue(sheetText(test).contains("Testar novamente"));
        store.miniMode=1;
        press(test);a.worker.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);settle();assertEquals(2,store.inferences);
        test=find(a.body,"Testar Chronos-3 Mini");assertTrue(sheetText(test).contains("Mini indisponível"));
        assertTrue(sheetText(test).contains("Testar novamente"));store.miniMode=2;
        press(test);a.worker.submit(()->{}).get(5,java.util.concurrent.TimeUnit.SECONDS);settle();assertEquals(3,store.inferences);
        test=find(a.body,"Testar Chronos-3 Mini");assertTrue(sheetText(test).contains(" ms"));
        assertFalse(hasEndMark(test));
        assertTrue(sheetText(test).contains("Testar novamente"));assertFalse(sheetText(test).contains("›"));
        // Merging the seed is not a successful sync: pruning an empty DB cleared last_sync.
        assertFalse(store.pref.contains("last_sync"));
        assertTrue(sheetText(find(a.body,"Computador")).contains("Sem sincronização"));
        store.release.countDown();a.syncWorker();drainWorker();
        assertEquals(1,store.syncs);assertEquals(NOW,store.pref.getLong("last_sync",0));
        assertFalse(store.pref.getBoolean("partial",true));assertTrue(a.message.isEmpty());
        store.incomplete=true;a.syncWorker();drainWorker();
        assertEquals("Coleta incompleta",a.message);assertEquals(2,store.syncs);
        assertEquals(NOW,store.pref.getLong("last_sync",0));assertFalse(store.pref.getBoolean("partial",true));
        View computer=find(a.body,"Computador");assertTrue(sheetText(computer).contains("Sincronizado às"));
        assertTrue(sheetText(computer).contains(a.date(NOW,"HH:mm")));
        assertTrue(sheetText(computer).contains(a.message));
        store.incomplete=false;a.syncWorker();drainWorker();assertTrue(a.message.isEmpty());assertEquals(3,store.syncs);
        assertFalse(sheetText(find(a.body,"Computador")).contains("Coleta incompleta"));
        click("Computador");android.app.Dialog sheet=a.dialog;d=a.dock;
        a.gatewayResult(false,null,"",a.epoch);settle();assertSame(d,a.dock);assertSame(sheet,a.dialog);
        sheet.dismiss();settle();assertNotSame(d,a.dock);assertEquals(reads,a.refreshes);
        assertTrue(d.dead);assertFalse(d.isAttachedToWindow());draw(a.dock).recycle();
        assertEquals(3,store.syncs);assertTrue(sheetText(find(a.body,"Testar Chronos-3 Mini")).contains("Testar novamente"));
    }
    // A false result can arrive after the Android editor changed its in-process map.
    static final class AliasStore extends Store {
        final java.util.concurrent.CountDownLatch entered=new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release=new java.util.concurrent.CountDownLatch(1);
        int writes;
        boolean accept;
        AliasStore(Main m){super(m);}
        @Override public boolean commitAlias(SharedPreferences.Editor edit){
            assertNotSame(android.os.Looper.getMainLooper().getThread(),Thread.currentThread());
            writes++;entered.countDown();
            try{assertTrue(release.await(10,java.util.concurrent.TimeUnit.SECONDS));}
            catch(InterruptedException stop){throw new AssertionError(stop);}
            if(accept)return super.commitAlias(edit);
            edit.apply(); // require compensation, not just a negative toast
            return false;
        }
    }
    private String persistedAlias(String key)throws Exception {
        assertEquals("br.com.tchello.pace.bench",a.getPackageName());
        File file=new File(a.getApplicationInfo().dataDir,"shared_prefs/link.xml");
        try(InputStream stream=new FileInputStream(file)){
            org.xmlpull.v1.XmlPullParser parser=android.util.Xml.newPullParser();
            parser.setInput(stream,"UTF-8");
            while(parser.next()!=org.xmlpull.v1.XmlPullParser.END_DOCUMENT){
                if(parser.getEventType()==org.xmlpull.v1.XmlPullParser.START_TAG && "string".equals(parser.getName()) &&
                    key.equals(parser.getAttributeValue(null,"name")))return parser.nextText();
            }
            return null;
        }
    }
    private AlertDialog reopenAliasWhileSyncing(){
        assertTrue(a.busy);assertNull(a.dialog);assertEquals(1,a.page);
        press(rows().get(0));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        assertTrue(a.dialog instanceof AlertDialog);assertTrue(a.dialog.isShowing());
        return (AlertDialog)a.dialog;
    }
    @Test public void aliasReceipt() throws Exception {
        start("320receiptlarge",false,false);a.go(1);settle();
        String key=ActivityRows.key(agent(0),id(0));
        for(String draft:new String[]{"Oficina B",""}){
            a.s.db.close();AliasStore store=new AliasStore(a);a.s=store;
            assertTrue(store.pref.edit().putString(key,"Oficina A").commit());a.show();settle();
            assertEquals("Oficina A",title(rows().get(0)));
            press(rows().get(0));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
            press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
            AlertDialog editor=(AlertDialog)a.dialog;EditText input=(EditText)editor.getCurrentFocus();
            input.setText(draft);input.setSelection(draft.length());
            try{
                input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                assertTrue(store.entered.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
                assertSame(editor,a.dialog);assertTrue(editor.isShowing());
                assertFalse(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                assertFalse(editor.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled());
                input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            }finally{store.release.countDown();}
            drainWorker();assertEquals(1,store.writes);assertSame(editor,a.dialog);assertTrue(input.hasFocus());
            assertEquals(draft,input.getText().toString());assertEquals("Não foi possível salvar. Tente novamente.",input.getError().toString());
            assertEquals("Oficina A",store.pref.getString(key,null));assertEquals("Oficina A",persistedAlias(key));
            rotateFixture();editor=(AlertDialog)a.dialog;input=(EditText)editor.getCurrentFocus();
            assertEquals(draft,input.getText().toString());assertEquals(draft.length(),input.getSelectionStart());
            assertEquals("Não foi possível salvar. Tente novamente.",input.getError().toString());
            assertEquals("Oficina A",a.s.pref.getString(key,null));assertEquals(1,store.writes);
            assertTrue(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            // This time the list is interactive before automatic resumption of the editor.
            int from=draft.isEmpty()?0:1;input.setSelection(from,draft.length());
            a.retainTransport=true;rotateFixture();HeldStore resumed=(HeldStore)a.s;
            try{
                assertTrue(resumed.started.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
                assertTrue(a.busy);assertNull(a.dialog);assertEquals("Oficina A",title(rows().get(0)));
                press(rows().get(1));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
                android.app.Dialog other=a.dialog;press(other.getWindow().getDecorView().findViewWithTag("session-alias"));
                assertSame(other,a.dialog);assertNull(other.getWindow().getDecorView().findViewWithTag("alias-input"));
                other.dismiss();settle();
                editor=reopenAliasWhileSyncing();input=(EditText)editor.getCurrentFocus();
                assertTrue(input.hasFocus());assertEquals(draft,input.getText().toString());
                assertEquals(from,input.getSelectionStart());assertEquals(draft.length(),input.getSelectionEnd());
                assertEquals("Não foi possível salvar. Tente novamente.",input.getError().toString());
                assertEquals(0,resumed.aliasWrites);assertEquals("Oficina A",persistedAlias(key));
            }finally{resumed.release.countDown();a.retainTransport=false;}
            drainWorker();assertFalse(a.busy);assertSame(editor,a.dialog);assertSame(input,editor.getCurrentFocus());
            assertEquals(1,resumed.syncs);assertEquals(0,resumed.aliasWrites);assertEquals(1,store.writes);
            assertTrue(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            if(draft.isEmpty())press(editor.getButton(AlertDialog.BUTTON_POSITIVE));
            else input.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
            drainWorker();assertNull(a.dialog);assertEquals(draft.isEmpty()?null:draft,persistedAlias(key));
            assertEquals(1,resumed.aliasWrites);assertFalse(resumed.pref.contains(ActivityRows.key(agent(1),id(1))));
            assertEquals(draft.isEmpty()?TITLE:draft,title(rows().get(0)));
        }
    }
    @Test public void miniStopped() throws Exception {
        start("390stop",false,false);HeldStore store=heldStore();a.go(3);settle();
        store.holdMini=new java.util.concurrent.CountDownLatch(1);
        try{
            press(find(a.body,"Testar Chronos-3 Mini"));
            assertTrue(store.miniStarted.await(5,java.util.concurrent.TimeUnit.SECONDS));
            View testing=find(a.body,"Testar Chronos-3 Mini");assertFalse(testing.isEnabled());
            assertTrue(sheetText(testing).contains("Testando"));assertTrue(testing.getStateDescription().toString().contains("Testando"));
            int session=a.epoch;controller.pause().stop();assertFalse(a.testing);assertNotEquals(session,a.epoch);
            controller.restart().start().resume().visible().windowFocusChanged(true);settle();
            View idle=find(a.body,"Testar Chronos-3 Mini");assertTrue(idle.isEnabled());
            assertTrue(sheetText(idle).contains("Testar"));assertFalse(sheetText(idle).contains("Testando"));
            assertFalse(String.valueOf(idle.getStateDescription()).contains("Testando"));assertEquals(1,store.inferences);
        }finally{store.holdMini.countDown();}
        drainWorker();View action=find(a.body,"Testar Chronos-3 Mini");
        assertEquals(1,store.inferences);assertTrue(action.isEnabled());assertFalse(a.testing);
        assertFalse(sheetText(action).contains("Saída divergente"));assertTrue(a.miniResult.isEmpty());
        assertFalse(String.valueOf(action.getStateDescription()).contains("Testando"));
        store.miniMode=2;press(action);drainWorker();assertEquals(2,store.inferences);
        action=find(a.body,"Testar Chronos-3 Mini");assertTrue(sheetText(action).contains("Testar novamente"));
        assertTrue(action.getStateDescription().toString().contains(" ms"));
    }
    private static Pace measured(int reset,int used){
        Pace p=new Pace();p.add(NOW-300,20,NOW+reset);p.add(NOW,used,NOW+reset);return p;
    }
    private static List<long[]> brief(int reset){
        return Arrays.asList(new long[]{NOW-300,Double.doubleToLongBits(0),NOW+reset},
            new long[]{NOW,Double.doubleToLongBits(4),NOW+reset});
    }
    private void advancePlan(int after, int elapsed){
        a.displayTime=NOW+after;
        org.robolectric.shadows.ShadowLooper.idleMainLooper(elapsed*1000L+100,java.util.concurrent.TimeUnit.MILLISECONDS);
    }
    @Test public void planDuringSync() throws Exception {
        start("320planlarge",false,false);HeldStore store=heldStore();int reads=a.refreshes;
        a.p=measured(2,26);a.forecast=null;a.five=null;a.go(3);settle();
        store.week=measured(12,31);store.brief=brief(4);store.holdFive=new java.util.concurrent.CountDownLatch(1);
        a.syncWorker();View body;
        try{
            assertTrue(store.started.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
            click("Uso do plano");body=a.dialog.findViewById(android.R.id.content);
            assertNull(body.findViewWithTag("plan-short"));
            assertEquals("6%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            store.release.countDown();assertTrue(store.fiveStarted.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
            assertTrue(a.busy);assertSame(store.week,a.p);
            assertEquals("11%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            assertNull(body.findViewWithTag("plan-details"));
        }finally{store.release.countDown();store.holdFive.countDown();}
        drainWorker();assertFalse(a.busy);assertSame(body,a.dialog.findViewById(android.R.id.content));
        assertTrue(body.findViewWithTag("plan-week").isSelected());
        press(body.findViewWithTag("plan-short"));assertTrue(body.findViewWithTag("plan-short").isSelected());

        assertEquals("4%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
        store.brief=brief(7);a.syncWorker();drainWorker();assertEquals(NOW+7,a.five.reset);
        advancePlan(4,4);assertTrue(body.findViewWithTag("plan-short").isSelected());
        assertFalse(sheetText(body).contains("Exibindo a semana"));
        advancePlan(7,3);assertNull(body.findViewWithTag("plan-short"));assertNull(body.findViewWithTag("plan-week"));
        assertTrue(sheetText(body).contains("Exibindo a semana"));
        assertEquals("11%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
        advancePlan(12,5);assertTrue(sheetText(body).contains("Sem leitura atual"));assertNull(body.findViewWithTag("plan-observed"));
        assertEquals(2,store.syncs);assertEquals(reads,a.refreshes);a.dialog.dismiss();settle();
        // Keep the short-only refresh above; now force an intermediate weekly publication too.
        for(PlanReply reply:PlanReply.values())checkShortSelection(reply);
    }
    private enum PlanReply { SAME, SHORT_EXPIRED, MISSING, WEEK_EXPIRED }
    private void checkShortSelection(PlanReply reply) throws Exception {
        boolean missing=reply==PlanReply.MISSING,weekExpires=reply==PlanReply.WEEK_EXPIRED;
        a.displayTime=NOW;HeldStore store=heldStore();int reads=a.refreshes;
        a.p=measured(9,26);a.forecast=null;a.five=FiveHour.predict(brief(5),NOW,null);a.go(3);settle();
        store.week=measured(weekExpires?4:12,31);store.brief=missing?Collections.emptyList():brief(5);
        store.holdFive=new java.util.concurrent.CountDownLatch(1);
        a.syncWorker();View body;
        try{
            assertTrue(store.started.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
            click("Uso do plano");body=a.dialog.findViewById(android.R.id.content);
            press(body.findViewWithTag("plan-short"));assertTrue(body.findViewWithTag("plan-short").isSelected());
            assertEquals("4%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            assertNull(body.findViewWithTag("plan-details"));
            store.release.countDown();assertTrue(store.fiveStarted.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
            assertTrue(a.busy);assertSame(store.week,a.p);assertNull(a.five);
            assertNull(body.findViewWithTag("plan-short"));assertNull(body.findViewWithTag("plan-calibration"));
            assertTrue(sheetText(body),sheetText(body).contains("Atualizando as 5 h. Exibindo a semana."));

            assertEquals("11%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            assertTrue(sheetText(body).contains("Uso medido · semana"));
            if(reply==PlanReply.SHORT_EXPIRED){
                advancePlan(5,5);assertTrue(a.busy);
                assertTrue(sheetText(body),sheetText(body).contains("A janela de 5 h terminou. Exibindo a semana."));
            }
            // The result can reach Main after weekly expiry but before the sheet timer runs.
            if(weekExpires)a.displayTime=NOW+4;
        }finally{store.release.countDown();store.holdFive.countDown();}
        drainWorker();assertFalse(a.busy);assertSame(body,a.dialog.findViewById(android.R.id.content));
        assertNull(body.findViewWithTag("plan-calibration"));
        assertFalse(sheetText(body).contains("Atualizando as 5 h"));
        if(reply==PlanReply.SAME || weekExpires){
            if(weekExpires){
                assertNull(body.findViewWithTag("plan-week"));assertNull(body.findViewWithTag("plan-short"));
            }else{
                assertTrue(body.findViewWithTag("plan-short").isSelected());assertFalse(body.findViewWithTag("plan-week").isSelected());
            }
            assertFalse(sheetText(body).contains("Exibindo a semana"));

            assertEquals("4%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
        }else{
            assertNull(body.findViewWithTag("plan-short"));assertNull(body.findViewWithTag("plan-week"));
            assertTrue(sheetText(body).contains(missing?"Leitura de 5 h indisponível":"A janela de 5 h terminou"));

        }
        if(weekExpires)advancePlan(5,1);
        else{
            if(reply!=PlanReply.SHORT_EXPIRED)advancePlan(5,5);
            assertNull(body.findViewWithTag("plan-short"));assertTrue(sheetText(body).contains("Exibindo a semana"));
            assertEquals("11%",((TextView)body.findViewWithTag("plan-observed")).getText().toString());
            advancePlan(12,7);
        }
        assertTrue(sheetText(body).contains("Sem leitura atual"));assertNull(body.findViewWithTag("plan-observed"));
        assertEquals(1,store.syncs);assertEquals(reads,a.refreshes);a.dialog.dismiss();settle();
    }
    @Test public void delayedChartTap() throws Exception {
        start("390delayed",false,false);a.day=DAY;a.hour=-1;a.go(1);settle();int reads=a.refreshes;
        for(int route=0;route<3;route++){
            Dock d=a.dock;Explore plot=a.body.findViewWithTag("activity-hours");
            reveal(plot);exposed(plot);draw(plot).recycle();
            if(route==0)assertTrue(plot.performAccessibilityAction(ChartGesture.ZOOM_IN,null));
            assertTrue(plot.getWindowEnd()-plot.getWindowStart()<86400);
            int[] xy=new int[2],origin=new int[2];plot.getLocationOnScreen(xy);d.getLocationOnScreen(origin);
            float x=xy[0]-origin[0]+plot.position(MIDNIGHT+13*3600+1800),y=ActivityChecks.y(a,plot);
            send(MotionEvent.ACTION_DOWN,x,y);send(MotionEvent.ACTION_UP,x,y);
            assertEquals(-1,a.hour);assertSame(d,a.dock);
            if(route==0){
                // A receipt between UP and the double-tap deadline must not detach the graph.
                a.gatewayResult(false,null,"",a.epoch);assertEquals("Sem confirmação",a.state);
                assertSame(d,a.dock);assertTrue(plot.isAttachedToWindow());
            }else{
                float step=d.bar.step(),bx=d.bar.getLeft()+d.bar.getPaddingLeft()+1.5f*step,by=d.bar.getY()+d.bar.getHeight()/2f;
                send(MotionEvent.ACTION_DOWN,bx,by);send(MotionEvent.ACTION_MOVE,bx-.45f*step,by);
                assertTrue(d.drag && d.onBar);assertEquals(.55f,d.active,.01f);
                settle();assertSame(d,a.dock);assertTrue(d.drag && d.touching);assertEquals(-1,a.hour);
                if(route==1){
                    send(MotionEvent.ACTION_MOVE,bx-.2f*step,by);assertEquals(.8f,d.active,.01f);
                    send(MotionEvent.ACTION_CANCEL,bx,by);
                }else send(MotionEvent.ACTION_UP,bx-step,by);
            }
            settle();assertEquals(reads,a.refreshes);
            if(route<2){
                assertNotSame(d,a.dock);assertTrue(d.dead);assertEquals(1,a.page);assertEquals(13,a.hour);
                Explore now=a.body.findViewWithTag("activity-hours");assertTrue(now.getStateDescription().toString().contains("13:00"));
                settle();assertEquals(13,a.hour);assertTrue(a.dock.back());settle();assertEquals(-1,a.hour);
            }else{
                assertEquals(0,a.page);assertEquals(-1,a.hour);assertSame(d,a.dock);
                a.go(1);settle();assertEquals(-1,a.hour);
            }
        }
    }
    @Test public void futureDuringRecreation() throws Exception {
        start("390future",false,false);a.shortSelected=false;
        for(int phase=0;phase<3;phase++){
            HeldStore first=heldStore();a.retainTransport=true;a.render(false);settle();
            Explore before=a.body.findViewWithTag("plan-graph");long chosen=RESET;
            assertTrue(before.future.containsKey(chosen));
            // Reset the previous run's zoom and exercise a fresh selection each time.
            assertTrue(before.performAccessibilityAction(ChartGesture.RESTORE,null));
            assertTrue(before.performAccessibilityAction(ChartGesture.ZOOM_IN,null));before.read(chosen);
            long from=before.getWindowStart(),until=before.getWindowEnd();assertTrue(before.selection.isShown());
            a.syncWorker();HeldStore second=null;
            try{
                assertTrue(first.started.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();assertTrue(a.busy);
                int session=a.epoch;rotateFixture();assertNotEquals(session,a.epoch);
                second=(HeldStore)a.s;assertNotSame(first,second);assertTrue(a.busy);
                // The interrupted call still owns the serial worker. No forecast is visible now.
                Explore loading=a.body.findViewWithTag("plan-graph");assertTrue(loading.future.isEmpty());
                assertEquals(-1,loading.cursor);assertFalse(loading.selection.isShown());
                assertEquals(from,loading.getWindowStart());assertEquals(until,loading.getWindowEnd());
                first.release.countDown();assertTrue(second.started.await(5,java.util.concurrent.TimeUnit.SECONDS));
                if(phase==1){
                    // Same domain, no predictive coverage left.
                    second.week=new Pace();second.week.add(BEGIN,0,RESET);second.week.add(NOW,100,RESET);
                }else if(phase==2){
                    second.week=measured(3600,32); // different cycle and deadline
                }
            }finally{first.release.countDown();if(second!=null)second.release.countDown();}
            drainWorker();assertFalse(a.busy);assertEquals(1,first.syncs);assertEquals(1,second.syncs);
            Explore after=a.body.findViewWithTag("plan-graph");assertNotNull(after);
            if(phase==0){
                assertTrue(after.future.containsKey(chosen));assertEquals(chosen,after.cursor);assertTrue(after.selection.isShown());
                assertEquals(from,after.getWindowStart());assertEquals(until,after.getWindowEnd());
                assertTrue(after.readout.getText().toString().contains("Previsão"));
                a.displayTime=NOW+901;a.show();settle();assertEquals(-1,((Explore)a.body.findViewWithTag("plan-graph")).cursor);
                a.displayTime=NOW;
            }else{
                assertFalse(after.future.containsKey(chosen));assertEquals(-1,after.cursor);assertFalse(after.selection.isShown());
                if(phase==1){assertEquals(from,after.getWindowStart());assertEquals(until,after.getWindowEnd());}
                else assertEquals(NOW+3600,after.getWindowEnd());
            }
            second.week=null; // restore the complete fixture, not the interrupted/renewed series
            a.render(false);settle();assertEquals(-1,((Explore)a.body.findViewWithTag("plan-graph")).cursor);
        }
    }
    @Test public void aliasInFlight() throws Exception {
        start("390alias",false,false);a.go(1);settle();String key=ActivityRows.key(agent(0),id(0));
        // Retain a real analysis so the recreated list is available even with the writer blocked.
        HeldStore initial=heldStore();initial.release.countDown();a.syncWorker();drainWorker();assertEquals(1,initial.syncs);
        a.s.db.close();AliasStore store=new AliasStore(a);a.s=store;store.accept=true;
        press(rows().get(0));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        AlertDialog editor=(AlertDialog)a.dialog;((EditText)editor.getCurrentFocus()).setText("Caderno");
        try{
            press(editor.getButton(AlertDialog.BUTTON_POSITIVE));assertTrue(store.entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            rotateFixture();assertNotSame(editor,a.dialog);assertNotNull(a.dialog);
            assertFalse(((AlertDialog)a.dialog).getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
            assertEquals(TITLE,title(rows().get(0)));assertFalse(a.s.pref.contains(key));
            a.retainTransport=true;rotateFixture();HeldStore resumed=(HeldStore)a.s;
            try{
                // The new sync is queued behind this same write. Reopening must join its receipt.
                editor=reopenAliasWhileSyncing();EditText field=editor.getWindow().getDecorView().findViewWithTag("alias-input");
                assertEquals("Caderno",field.getText().toString());assertFalse(field.isEnabled());
                assertFalse(editor.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled());
                assertFalse(editor.getButton(AlertDialog.BUTTON_NEGATIVE).isEnabled());
                field.onEditorAction(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
                editor.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                assertEquals(1,store.writes);assertEquals(0,resumed.aliasWrites);assertEquals(0,resumed.syncs);
                store.release.countDown();assertTrue(resumed.started.await(5,java.util.concurrent.TimeUnit.SECONDS));settle();
                assertTrue(a.busy);assertNull(a.dialog);assertEquals("Caderno",title(rows().get(0)));
            }finally{resumed.release.countDown();a.retainTransport=false;}
            drainWorker();assertEquals(1,resumed.syncs);assertEquals(0,resumed.aliasWrites);
        }finally{store.release.countDown();}
        drainWorker();assertEquals(1,store.writes);assertNull(a.dialog);assertEquals("Caderno",title(rows().get(0)));
        assertEquals("Caderno",persistedAlias(key));
        // Remove the target after the tap but before the serial worker is allowed to write.
        press(rows().get(0));press(a.dialog.getWindow().getDecorView().findViewWithTag("session-more"));
        press(a.dialog.getWindow().getDecorView().findViewWithTag("session-alias"));
        editor=(AlertDialog)a.dialog;((EditText)editor.getCurrentFocus()).setText("Outra sessão");
        java.util.concurrent.CountDownLatch queued=new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.Future<Boolean> barrier=a.worker.submit(()->queued.await(10,java.util.concurrent.TimeUnit.SECONDS));
        try{
            press(editor.getButton(AlertDialog.BUTTON_POSITIVE));assertSame(editor,a.dialog);
            assertTrue(a.s.db.delete("ledger","a=? AND id=?",new String[]{agent(0),id(0)})>0);
        }finally{queued.countDown();}
        assertTrue(barrier.get(5,java.util.concurrent.TimeUnit.SECONDS));drainWorker();assertNull(a.dialog);
        assertEquals("Caderno",a.s.pref.getString(key,null));assertEquals("Caderno",persistedAlias(key));
    }
    @Test public void periodTotals() throws Exception { start("390totals",true,true); TotalsChecks.run(this,true); }
    @Test public void apiCost() throws Exception { start("390cost",true,false); ApiCostChecks.run(this); }
    @Test public void light() throws Exception{route("390light",false,false);checkWorker();}
    @Test public void dark() throws Exception{route("390dark",true,false);}
    @Test public void narrow() throws Exception{route("320light",false,true);}
    @Test public void narrowNight() throws Exception{route("320dark",true,true);}
    @Test public void large() throws Exception{route("320large",false,false);}
    @Test public void largeNight() throws Exception{route("390large",true,true);}
    @Test public void motionLight() throws Exception{motion(false);}
    @Test public void motionDark() throws Exception{motion(true);}
}