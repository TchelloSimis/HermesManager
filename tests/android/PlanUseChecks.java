package br.com.tchello.pace;

import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.view.ViewGroup;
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

    private static String words(View v) {
        StringBuilder out = new StringBuilder();
        if (v instanceof TextView) out.append(((TextView)v).getText()).append('\n');
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup)v;
            for (int i=0; i<g.getChildCount(); i++) out.append(words(g.getChildAt(i)));
        }
        return out.toString();
    }

    private static void value(View v, String tag, String expected) {
        TextView text = v.findViewWithTag(tag);
        assertNotNull(tag, text);
        assertEquals(tag, expected, text.getText().toString());
    }

    private static void insert(SQLiteDatabase db, long t, String root, String origin, Double pp, Double shortPp) {
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp,short_pp) " +
            "VALUES(?,'hour','fixture',?,'chat','gpt-5',?,'principal',1,20000,500,0,0,0,?,?,?,?)",
            new Object[]{t,root,origin,t,t,pp,shortPp});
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
        String provider = a.s.planProvider, version = a.bridgeVersion;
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
            a.bridgeVersion = "1.3.0";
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
            value(v,"plan-observed","11%");
            assertNull(v.findViewWithTag("plan-before"));
            value(v,"plan-assigned","2%");
            value(v,"plan-rest","9%");
            value(v,"plan-missing","2");
            assertNotNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-short"));
            String text = words(v);
            assertTrue(text.contains("Bot Chat"));
            assertEquals(text.indexOf("Bot Chat"),text.lastIndexOf("Bot Chat"));
            assertFalse(text.contains("Oculto") || text.contains("Externo"));
            assertFalse(v.findViewWithTag("plan-missing").isClickable());
            assertTrue(v.findViewWithTag("plan-calibration").performClick());
            assertFalse(words(v).contains("Bot Chat"));
            assertTrue(words(v).contains("GPT-6.3 Astra") && words(v).contains("GPT-6.1 Terra"));
            assertTrue(words(v).contains("4 de 6") && words(v).contains("1 de 6 p.p."));
            value(v,"plan-state","Ativo");
            value(v,"plan-checks","3");
            assertNull(v.findViewWithTag("plan-group-state"));
            capture.write(v,"plan-calibration");
            assertTrue(v.findViewWithTag("plan-conversations").performClick());
            value(v,"plan-rest","9%");
            capture.write(v,"plan-conversations");
            db.execSQL("INSERT INTO attribution_v2 VALUES(?,?,?,0,'validating',6,1,0,2,0,0)",
                new Object[]{t-300,t,t+3600});
            assertTrue(v.findViewWithTag("plan-calibration").performClick());
            value(v,"plan-group-state","Em validação");
            value(v,"plan-group-train","6");
            value(v,"plan-group-checks","1 de 3");
            value(v,"plan-group-excluded","2");
            value(v,"plan-state","Ativo");
            assertTrue(words(v).contains("Tarefas isoladas"));
            assertFalse(words(v).contains("Bot Chat") || words(v).contains("Oculto"));
            capture.write(v,"plan-group");
            assertTrue(v.findViewWithTag("plan-conversations").performClick());
            db.execSQL("DELETE FROM attribution_v2");
            db.execSQL("DELETE FROM calibration");
            assertTrue(v.findViewWithTag("plan-calibration").performClick());
            assertTrue(words(v).contains("Sem amostras"));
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
            assertTrue(v.findViewWithTag("plan-calibration").performClick());
            value(v,"plan-group-state","Ativa");
            value(v,"plan-group-assigned","1");
            assertNull(v.findViewWithTag("plan-group-reason"));
            assertTrue(v.findViewWithTag("plan-short").performClick());
            value(v,"plan-group-state","Instável");
            value(v,"plan-group-disagreements","1");
            assertNull(v.findViewWithTag("plan-group-assigned"));
            assertFalse(words(v).contains("Sem amostras"));
            capture.write(v,"plan-group-blocked");
            for (String reason : new String[]{"coverage","ambiguous","unidentified","insufficient","no_activity","collecting"}) {
                db.execSQL("UPDATE attribution_v2 SET reason=?,disagreements=0,excluded=0 WHERE short=1",new Object[]{reason});
                assertTrue(v.findViewWithTag("plan-week").performClick());
                assertTrue(v.findViewWithTag("plan-short").performClick());
                assertNotNull(v.findViewWithTag("plan-group-reason"));
                assertFalse(words(v).contains(reason) || words(v).contains("Bot Chat") || words(v).contains("Oculto"));
            }
            value(v,"plan-group-train","0 de 6");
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
            assertTrue(v.findViewWithTag("plan-calibration").performClick());
            assertTrue(v.findViewWithTag("plan-short").isSelected());
            assertTrue(words(v).contains("Calibração indisponível"));
            a.dialog.dismiss();

            a.five = new FiveHour.Result(t-1,t,96,false,"",history,new TreeMap<>(),Collections.emptySet());
            a.p = new Pace();
            a.p.add(t-300,20,t+3600);
            a.p.add(t,21,t+3600);
            v = sheet(a);
            assertNull(v.findViewWithTag("plan-short"));
            assertNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-rest"));
            assertTrue(words(v).contains("Estimativas acima da leitura"));
            a.dialog.dismiss();
            db.execSQL("UPDATE ledger SET pp=NULL WHERE id='a'");
            v = sheet(a);
            value(v,"plan-assigned","—");
            value(v,"plan-rest","1%");
            value(v,"plan-missing","3");
            assertFalse(words(v).contains("Bot Chat"));
            a.dialog.dismiss();
            a.five = null;
            a.p = new Pace();
            a.p.add(t-1200,20,t+3600);
            a.p.add(t,31,t+3600);
            v = sheet(a);
            assertTrue(words(v).contains("Leituras parciais"));
            assertNull(v.findViewWithTag("plan-bar"));
            assertNull(v.findViewWithTag("plan-rest"));
            a.dialog.dismiss();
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
            a.bridgeVersion = version;
            db.endTransaction();
            a.s.pref.edit().remove(one).remove(two).remove(three).apply();
        }
    }
}
