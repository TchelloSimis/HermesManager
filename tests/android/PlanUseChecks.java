package br.com.tchello.pace;

import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Collections;
import java.util.TreeMap;
import static org.junit.Assert.*;

/** Invoke on an open, linked fixture, with no dialog. No changes survive the check. */
public final class PlanUseChecks {
    private static View sheet(Main a) {
        PlanUse.show(a);
        return a.dialog.findViewById(android.R.id.content);
    }

    static String words(View v) {
        StringBuilder out = new StringBuilder();
        if (v instanceof TextView) out.append(((TextView)v).getText()).append('\n');
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup)v;
            for (int i=0; i<g.getChildCount(); i++) out.append(words(g.getChildAt(i)));
        }
        return out.toString();
    }

    static void clean(View v) {
        String text = (v instanceof TextView ? ((TextView)v).getText() : "") + " " + v.getContentDescription() + " " + v.getStateDescription();
        assertFalse(text, text.matches("(?isu).*(calibra|provisóri|treino|sem amostras).*"));
        if (v instanceof ViewGroup group) {
            for (int i=0; i<group.getChildCount(); i++) clean(group.getChildAt(i));
        }
    }

    private static void details(View v) {
        View button = v.findViewWithTag("plan-details");
        assertNotNull(button);
        assertEquals("Recolhido", button.getStateDescription());
        NativeRender.press(button);
        assertEquals("Expandido", button.getStateDescription());
        assertTrue(button.getHeight() >= ((Main)button.getContext()).dp(48));
        clean(v);
    }

    static void value(View v, String tag, String expected) {
        TextView text = v.findViewWithTag(tag);
        assertNotNull(tag, text);
        assertEquals(tag, expected, text.getText().toString());
    }

    private static void insert(SQLiteDatabase db, long t, String root, String origin, Double pp, Double shortPp) {
        insert(db,t,root,"chat",origin,pp,shortPp);
    }

    private static void insert(SQLiteDatabase db, long t, String root, String kind, String origin, Double pp, Double shortPp) {
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp,short_pp) " +
            "VALUES(?,'hour','fixture',?,?,'gpt-5',?,'principal',1,20000,500,0,0,0,?,?,?,?)",
            new Object[]{t,root,kind,origin,t,t,pp,shortPp});
    }

    private static void routines(Main a, long t, Capture capture) throws Exception {
        SQLiteDatabase db = a.s.db;
        db.execSQL("DELETE FROM ledger");
        insert(db,t-100,"a","assinatura",2.0,0.5);
        insert(db,t-95,"a","rotina","assinatura",6.0,3.0); // already a chat family
        insert(db,t-80,"r","rotina","assinatura",1.0,0.5);
        insert(db,t,"r","rotina","assinatura",2.0,1.0); // inclusive right edge
        db.execSQL("UPDATE ledger SET task='auxiliar',actor='delegate' WHERE id='r' AND pp=2");
        insert(db,t-70,"b","rotina","assinatura",1.0,1.0);
        insert(db,t-65,"b","rotina","assinatura",null,null);
        insert(db,t-60,"c","rotina","outro provedor",2.0,1.0);
        insert(db,t-300,"base","rotina","assinatura",5.0,2.0);
        insert(db,t+1,"later","rotina","assinatura",5.0,2.0);
        a.p = new Pace();
        a.p.add(t-300,20,t+3600);
        a.p.add(t,30,t+3600);
        TreeMap<Long,Double> history = new TreeMap<>();
        history.put(t-300,90.0); history.put(t,86.0);
        a.five = new FiveHour.Result(t,t+1800,86,false,"",history,new TreeMap<>(),Collections.emptySet());
        View v = sheet(a);
        // The partly priced routine is listed once by its normal alias, never
        // charged to the reconciliation. Withdrawing its only share hides it.
        value(v,"plan-routines","4%");
        value(v,"plan-strict","5%");
        value(v,"plan-rest","5%");
        value(v,"plan-routine-coverage","Parcial");
        value(v,"plan-routine-missing","2 de 4 sem estimativa");
        assertTrue(words(v).contains("Oculto"));
        assertFalse(words(v).contains("Externo"));
        assertNull(v.findViewWithTag("plan-bar"));
        assertTrue(v.findViewWithTag("plan-short").performClick());
        value(v,"plan-routines","2,5%");
        value(v,"plan-rest","2%");
        value(v,"plan-routine-coverage","Parcial");
        a.dialog.dismiss();
        db.execSQL("UPDATE ledger SET pp=NULL,short_pp=NULL WHERE id='b'");
        v = sheet(a);
        value(v,"plan-rest","5%");
        assertFalse(words(v).contains("Só as estimativas completas"));
        value(v,"plan-before","20%");
        value(v,"plan-observed","10%");
        value(v,"plan-assigned","2%");
        value(v,"plan-routines","3%");
        value(v,"plan-share","2%");
        value(v,"plan-routine-share","3%");
        value(v,"plan-routine-missing","3 de 4 sem estimativa");
        assertNull(v.findViewWithTag("plan-missing"));
        String text = words(v);
        assertTrue(text.contains("Bot Chat") && text.contains("Rotinas"));
        assertTrue(text.contains("Não identificado") && text.contains("Na primeira leitura"));
        assertFalse(text.contains("Oculto") || text.contains("Externo"));
        NativeRender.settle();
        TextView share = v.findViewWithTag("plan-share");
        TextView title = (TextView)((ViewGroup)share.getParent()).getChildAt(0);
        assertTrue(title.getLineCount() > 1);
        assertEquals(0, title.getLayout().getEllipsisCount(title.getLineCount()-1));
        assertTrue(share.getTop() >= title.getBottom() || title.getRight() + a.dp(12) <= share.getLeft());
        assertEquals(1, share.getLineCount());
        assertEquals(0, share.getLayout().getEllipsisCount(0));
        capture.write(v,"plan-routines");
        Bitmap bar = NativeRender.draw(v.findViewWithTag("plan-bar"));
        try {
            int w=bar.getWidth(), y=bar.getHeight()/2;
            assertEquals(a.fg, bar.getPixel(w/10,y));
            assertEquals(a.accent, bar.getPixel(3*w/10,y));
            assertEquals(Screen.blend(a.soft,a.fg,.43f), bar.getPixel(3*w/4,y));
        } finally { bar.recycle(); }
        ScrollView scroll = (ScrollView)v.findViewWithTag("plan-use").getParent();
        if (scroll.canScrollVertically(1)) {
            scroll.scrollTo(0,scroll.getChildAt(0).getHeight());
            NativeRender.settle();
            View last = v.findViewWithTag("plan-routine-share");
            android.graphics.Rect visible = new android.graphics.Rect();
            assertTrue(last.getLocalVisibleRect(visible));
            assertEquals(last.getHeight(),visible.height());
            assertTrue(scroll.getChildAt(0).getRight() <= scroll.getWidth()-scroll.getVerticalScrollbarWidth());
            capture.write(v,"plan-routines-end");
            scroll.scrollTo(0,0);
        }
        assertTrue(v.findViewWithTag("plan-short").performClick());
        value(v,"plan-before","10%");
        value(v,"plan-observed","4%");
        value(v,"plan-assigned","0,5%");
        value(v,"plan-routines","1,5%");
        value(v,"plan-rest","2%");
        a.dialog.dismiss();

        db.execSQL("UPDATE ledger SET short_pp=NULL WHERE actor='delegate'");
        v = sheet(a);
        value(v,"plan-routines","3%");
        assertTrue(v.findViewWithTag("plan-short").performClick());
        value(v,"plan-routines","0,5%");
        value(v,"plan-routine-share","0,5%");
        value(v,"plan-routine-coverage","Parcial");
        value(v,"plan-strict","0,5%");
        value(v,"plan-rest","3,5%");
        assertNull(v.findViewWithTag("plan-bar"));
        a.dialog.dismiss();

        a.p = new Pace();
        a.p.add(t-300,20,t+3600);
        a.p.add(t,24,t+3600);
        v = sheet(a);
        assertNull(v.findViewWithTag("plan-bar"));
        assertNull(v.findViewWithTag("plan-rest"));
        assertTrue(words(v).contains("Estimativas acima do uso medido"));
        a.dialog.dismiss();
        db.execSQL("DELETE FROM ledger WHERE id!='r'");
        v = sheet(a);
        assertNull(v.findViewWithTag("plan-assigned"));
        value(v,"plan-routines","3%");
        value(v,"plan-rest","1%");
        assertFalse(words(v).contains("Conversas"));
        a.dialog.dismiss();
        db.execSQL("UPDATE ledger SET pp=0");
        v = sheet(a);
        value(v,"plan-routines","0%");
        value(v,"plan-rest","4%");
        a.dialog.dismiss();
        db.execSQL("DELETE FROM ledger");
        db.execSQL("DELETE FROM detail");
        v = sheet(a);
        assertNull(v.findViewWithTag("plan-assigned"));
        assertNull(v.findViewWithTag("plan-routines"));
        value(v,"plan-observed","4%");
        assertNull(v.findViewWithTag("plan-rest"));
        assertNull(v.findViewWithTag("plan-bar"));
        assertFalse(words(v).contains("Rotinas") || words(v).contains("Estimativas"));
        a.dialog.dismiss();

        // Only a short window, with a single reading. No weekly fallback.
        a.p = new Pace();
        history.remove(t-300);
        insert(db,t,"r","rotina","assinatura",3.0,1.0);
        v = sheet(a);
        assertTrue(words(v).contains("Uso na primeira leitura · 5 h"));
        assertNull(v.findViewWithTag("plan-observed"));
        value(v,"plan-before","14%");
        assertNull(v.findViewWithTag("plan-routines"));
        assertNull(v.findViewWithTag("plan-rest"));
        assertNull(v.findViewWithTag("plan-bar"));
        a.dialog.dismiss();
        a.five = null;
    }

    public static void check(Main a) {
        try { check(a, (sheet, name) -> {}); }
        catch (Exception e) { throw new AssertionError(e); }
    }

    @FunctionalInterface public interface Capture { void write(View sheet, String name) throws Exception; }

    public static void check(Main a, Capture capture) throws Exception {
        assertNull(a.dialog);
        assertTrue(a.linked());
        SQLiteDatabase db = a.s.db;
        Pace saved = a.p;
        FiveHour.Result five = a.five;
        String provider = a.s.planProvider;
        long t = a.now();
        String one = ActivityRows.key("fixture","a"), two = ActivityRows.key("fixture","b"), three = ActivityRows.key("fixture","c");
        assertFalse(a.s.pref.contains(one) || a.s.pref.contains(two) || a.s.pref.contains(three));
        db.beginTransaction();
        try {
            a.s.pref.edit().putString(one,"Bot Chat").putString(two,"Oculto").putString(three,"Externo").apply();
            db.execSQL("DELETE FROM ledger");
            insert(db,t-100,"a","assinatura",1.25,0.25);
            insert(db,t-50,"a","assinatura",0.75,0.25);
            db.execSQL("UPDATE ledger SET task='auxiliar',actor='delegate' WHERE id='a' AND pp=.75");
            insert(db,t-70,"b","assinatura",3.0,null);
            insert(db,t-30,"b","assinatura",null,null);
            insert(db,t-20,"c","outro provedor",5.0,1.0);
            insert(db,t-400,"old","assinatura",8.0,1.0);
            a.s.planProvider = "codex";
            db.execSQL("DELETE FROM calibration");
            db.execSQL("DELETE FROM attribution_v2");
            db.execSQL("INSERT OR REPLACE INTO subscription_plan(single,provider) VALUES(1,'codex')");
            db.execSQL("INSERT OR REPLACE INTO last_good(single,at) VALUES(1,?)", new Object[]{t});
            db.execSQL("INSERT OR REPLACE INTO pace2(single,epoch,collected) VALUES(1,?,?)", new Object[]{t-300,t});
            db.execSQL("INSERT INTO calibration VALUES(?,?,?,0,'gpt-6.3-astra','principal',6,7,3,1)," +
                "(?,?,?,0,'gpt-6.1-terra','principal',4,1,0,0)", new Object[]{t-300,t,t+3600,t-300,t,t+3600});
            a.five = null;
            a.p = new Pace();
            a.p.add(t-300,0,t+3600);
            a.p.add(t,11,t+3600);
            View v = sheet(a);
            value(v,"plan-assigned","5%");
            value(v,"plan-coverage","Parcial");
            value(v,"plan-strict","2%");
            value(v,"plan-rest","9%");
            value(v,"plan-missing","1 de 3 sem estimativa");
            assertTrue(words(v).contains("Oculto"));
            assertFalse(words(v).contains("Externo"));
            assertNull(v.findViewWithTag("plan-bar"));
            a.dialog.dismiss();
            db.execSQL("UPDATE ledger SET pp=NULL WHERE id='b'");
            v = sheet(a);
            value(v,"plan-observed","11%");
            assertNull(v.findViewWithTag("plan-before"));
            value(v,"plan-assigned","2%");
            value(v,"plan-rest","9%");
            value(v,"plan-missing","2 de 3 sem estimativa");
            assertNotNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-short"));
            String text = words(v);
            assertTrue(text.contains("Bot Chat"));
            assertEquals(text.indexOf("Bot Chat"),text.lastIndexOf("Bot Chat"));
            assertFalse(text.contains("Oculto") || text.contains("Externo"));
            assertFalse(v.findViewWithTag("plan-missing").isClickable());
            clean(v);
            assertNull(v.findViewWithTag("plan-calibration"));
            assertNull(v.findViewWithTag("plan-state"));
            capture.write(v,"plan-conversations");
            details(v);
            value(v,"plan-rest","9%");
            assertTrue(words(v).contains("Bot Chat"));
            assertTrue(words(v).contains("GPT-6.3 Astra") && words(v).contains("GPT-6.1 Terra"));
            assertTrue(words(v).contains("4 de 6") && words(v).contains("1% (mín. 6%)"));
            value(v,"plan-state","Disponível");
            value(v,"plan-checks","3");
            assertNull(v.findViewWithTag("plan-group-state"));
            capture.write(v,"plan-samples");
            NativeRender.press(v.findViewWithTag("plan-details"));
            assertNull(v.findViewWithTag("plan-state"));
            value(v,"plan-rest","9%");
            a.dialog.dismiss();
            db.execSQL("INSERT INTO attribution_v2 VALUES(?,?,?,0,'validating',6,1,0,2,0,0)",
                new Object[]{t-300,t,t+3600});
            v = sheet(a);
            details(v);
            value(v,"plan-group-state","Em análise");
            value(v,"plan-group-train","6");
            value(v,"plan-group-checks","1 de 3");
            value(v,"plan-group-excluded","2");
            value(v,"plan-state","Disponível");
            assertTrue(words(v).contains("Tarefas individuais"));
            assertFalse(words(v).contains("Oculto"));
            capture.write(v,"plan-group");
            a.dialog.dismiss();
            db.execSQL("DELETE FROM attribution_v2");
            db.execSQL("DELETE FROM calibration");
            v = sheet(a);
            clean(v);
            assertNull(v.findViewWithTag("plan-details"));
            assertNull(v.findViewWithTag("plan-calibration"));
            value(v,"plan-observed","11%");
            a.dialog.dismiss();

            a.p = new Pace();
            a.p.add(t-300,20,t+3600);
            a.p.add(t,31,t+3600);
            TreeMap<Long,Double> history = new TreeMap<>();
            history.put(t-300,100.0); history.put(t,96.0);
            a.five = new FiveHour.Result(t,t+1800,96,false,"",history,new TreeMap<>(),Collections.emptySet());
            db.execSQL("INSERT INTO attribution_v2 VALUES(?,?,?,0,'active',6,4,1,0,0,1)," +
                "(?,?,?,1,'unstable',0,0,0,1,1,0)",new Object[]{t-300,t,t+3600,t-300,t,t+1800});
            v = sheet(a);
            details(v);
            value(v,"plan-group-state","Disponível");
            value(v,"plan-group-assigned","1");
            assertTrue(v.findViewWithTag("plan-short").performClick());
            value(v,"plan-group-state","Estimativas divergentes do uso medido");
            value(v,"plan-group-disagreements","1");
            assertNull(v.findViewWithTag("plan-group-assigned"));
            clean(v);
            capture.write(v,"plan-group-blocked");
            for (String reason : new String[]{"coverage","ambiguous","unidentified","insufficient","no_activity","collecting"}) {
                db.execSQL("UPDATE attribution_v2 SET reason=?,disagreements=0,excluded=0,train=1 WHERE short=1",new Object[]{reason});
                assertTrue(v.findViewWithTag("plan-week").performClick());
                assertTrue(v.findViewWithTag("plan-short").performClick());
                assertNotNull(v.findViewWithTag("plan-group-state"));
                assertTrue(words(v).contains("Períodos de 15 min"));
                assertFalse(words(v).contains(reason) || words(v).contains("Oculto"));
                clean(v);
            }
            value(v,"plan-group-train","1 de 6");
            db.execSQL("UPDATE attribution_v2 SET train=0,reason='coverage' WHERE short=1");
            NativeRender.press(v.findViewWithTag("plan-week"));
            NativeRender.press(v.findViewWithTag("plan-short"));
            assertNull(v.findViewWithTag("plan-details"));
            assertTrue(words(v).contains("Faltam dados para estimar tarefas simultâneas."));
            assertFalse(words(v).contains("Sincronize novamente"));
            db.execSQL("UPDATE attribution_v2 SET reason='collecting' WHERE short=1");
            NativeRender.press(v.findViewWithTag("plan-week"));
            NativeRender.press(v.findViewWithTag("plan-short"));
            assertNull(v.findViewWithTag("plan-details"));
            assertNull(v.findViewWithTag("plan-group-state"));
            assertFalse(words(v).contains("Faltam dados"));
            value(v,"plan-observed","4%");
            a.dialog.dismiss();
            a.s.planProvider = "anthropic";
            v = sheet(a);
            value(v,"plan-assigned","2%");
            value(v,"plan-before","20%");
            value(v,"plan-rest","9%");
            assertTrue(v.findViewWithTag("plan-short").performClick());
            value(v,"plan-observed","4%");
            value(v,"plan-assigned","0,5%");
            value(v,"plan-rest","3,5%");
            assertNull(v.findViewWithTag("plan-details"));
            assertTrue(v.findViewWithTag("plan-short").isSelected());
            clean(v);
            a.dialog.dismiss();

            a.five = new FiveHour.Result(t-1,t,96,false,"",history,new TreeMap<>(),Collections.emptySet());
            a.p = new Pace();
            a.p.add(t-300,20,t+3600);
            a.p.add(t,21,t+3600);
            v = sheet(a);
            assertNull(v.findViewWithTag("plan-short"));
            assertNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-rest"));
            assertTrue(words(v).contains("Estimativas acima do uso medido"));
            a.dialog.dismiss();
            db.execSQL("UPDATE ledger SET pp=NULL WHERE id='a'");
            v = sheet(a);
            assertNull(v.findViewWithTag("plan-assigned"));
            assertNull(v.findViewWithTag("plan-rest"));
            value(v,"plan-missing","3 sem estimativa");
            assertFalse(words(v).contains("Bot Chat"));
            a.dialog.dismiss();
            a.five = null;
            a.p = new Pace();
            a.p.add(t-1200,20,t+3600);
            a.p.add(t,31,t+3600);
            v = sheet(a);
            value(v,"plan-observed","11%");
            assertNotNull(v.findViewWithTag("plan-gap"));
            assertNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-rest"));
            a.dialog.dismiss();
            a.s.pref.edit().putString(one,"Bot Chat · Revisão dos horários e das atividades da feira de ciências").apply();
            routines(a,t,capture);
            a.p = new Pace();
            a.p.add(t,31,t+3600);
            v = sheet(a);
            assertNull(v.findViewWithTag("plan-rest"));
            assertNull(v.findViewWithTag("plan-bar"));
            value(v,"plan-before","31%");
        } finally {
            if (a.dialog != null) a.dialog.dismiss();
            a.p = saved;
            a.five = five;
            a.s.planProvider = provider;
            db.endTransaction();
            a.s.pref.edit().remove(one).remove(two).remove(three).apply();
        }
    }
}