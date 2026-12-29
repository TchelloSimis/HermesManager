package br.com.tchello.pace;

import android.app.AlertDialog;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import static br.com.tchello.pace.ActivityRows.*;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import java.util.ArrayList;
import static org.junit.Assert.*;
import static br.com.tchello.pace.NativeRender.*;

/** Run after opening the first conversation, before modal() captures and closes it. */
final class SheetChecks {
    private static String words(View root) {
        StringBuilder text = new StringBuilder();
        collect(root, new ArrayList<>(), text);
        return text.toString();
    }

    private static void fullyVisible(View v) {
        Rect r = new Rect();
        assertTrue(v.isShown() && v.getGlobalVisibleRect(r));
        assertEquals(v.getWidth(), r.width());
        assertEquals(v.getHeight(), r.height());
    }

    private static void layout(View v) {
        if (!v.isShown()) return;
        if (v instanceof TextView) {
            TextView t = (TextView)v;
            assertNotNull(t.getLayout());
            for (int i=0; i<t.getLineCount(); i++) assertEquals(0, t.getLayout().getEllipsisCount(i));
            assertTrue(t.getLayout().getHeight() <= t.getHeight()-t.getCompoundPaddingTop()-t.getCompoundPaddingBottom());
        } else if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup)v;
            for (int i=0; i<g.getChildCount(); i++) {
                View child = g.getChildAt(i);
                if (child.isShown()) assertTrue(child.getLeft() >= 0 && child.getRight() <= g.getWidth());
                layout(child);
            }
        }
    }

    static void shares() {
        assertTrue(SessionSheet.validShare(0, 1, "assinatura"));
        assertTrue(SessionSheet.validShare(100, 1, "assinatura"));
        assertFalse(SessionSheet.validShare(1, 2, "assinatura"));
        assertFalse(SessionSheet.validShare(1, 1, "outro provedor"));
        for (double invalid : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -0.01, 100.01})
            assertFalse(SessionSheet.validShare(invalid, 1, "assinatura"));
    }

    static void run(NativeRender n) throws Exception {
        shares();
        AlertDialog d = (AlertDialog)n.a.dialog;
        View root = d.findViewById(android.R.id.content);
        ScrollView scroll = root.findViewWithTag("session-scroll");
        TextView title = root.findViewWithTag("session-title");
        TextView amount = root.findViewWithTag("session-amount");
        View more = root.findViewWithTag("session-more");
        Button close = d.getButton(AlertDialog.BUTTON_POSITIVE);
        assertEquals("Fechar", close.getText().toString());
        fullyVisible(close);
        assertTrue(title.isAccessibilityHeading());
        assertEquals(PaceFixture.TITLE, title.getText().toString());
        assertEquals("328.893", amount.getText().toString());
        assertTrue(amount.getTextSize() > title.getTextSize());
        String initial = words(scroll);
        assertTrue(initial.contains("Tokens de saída"));
        assertTrue(initial.contains("2 delegações confirmadas"));
        assertFalse(initial.contains("Cache") || initial.contains("%") || initial.contains("Apelido"));
        assertNull(scroll.findViewWithTag("session-alias"));
        assertTrue(more.getHeight() >= n.a.dp(48));
        layout(scroll);
        press(more);
        String expanded = words(scroll);
        assertTrue(expanded.contains("6.926.600") && expanded.contains("79.040") && expanded.contains("6.660"));
        assertEquals(expanded.indexOf("328.893"), expanded.lastIndexOf("328.893"));
        View alias = scroll.findViewWithTag("session-alias");
        assertTrue(alias.isClickable() && alias.getHeight() >= n.a.dp(48));
        View toggle = scroll.findViewWithTag("session-intervals");
        assertTrue(toggle.getHeight() >= n.a.dp(48));
        press(toggle);
        LinearLayout items = scroll.findViewWithTag("session-items");
        assertEquals(3, items.getChildCount());
        layout(scroll);
        scroll.scrollTo(0, scroll.getChildAt(0).getHeight()); settle();
        fullyVisible(items.getChildAt(2)); fullyVisible(close);
        View interval = items.getChildAt(2);
        assertTrue(words(interval).contains("287.630"));
        assertEquals("Recolhido",interval.getStateDescription());
        press(interval);
        assertEquals("Expandido",interval.getStateDescription());
        assertTrue(words(interval).contains("Chamadas:"));
        assertTrue(interval.getContentDescription().toString().contains("Tokens de saída: 287.630"));
        assertEquals(words(interval).indexOf("287.630"),words(interval).lastIndexOf("287.630"));
        press(items.getChildAt(2));
        press(scroll.findViewWithTag("session-metric"));
        assertFalse(items.isShown());
        press(scroll.findViewWithTag("session-metric"));
        assertTrue(items.isShown());
        press(toggle);
        assertFalse(items.isShown());
        press(more);
        scroll.scrollTo(0, 0); settle();
        assertTrue(d.isShowing()); assertSame(d, n.a.dialog);
        assertEquals(initial, words(scroll)); assertEquals(0, scroll.getScrollY());
        fullyVisible(title); fullyVisible(close);
        assertNull(scroll.findViewWithTag("session-actors"));
        assertTrue(initial.contains("na conversa inteira"));
        assertTrue(initial.contains("modelo-mini") && initial.contains("23.843"));
        press(close);
        actors(n);
        // Restore the original dialog for the existing detail frame and close test.
        press(n.rows().get(0));
        assertEquals(initial, words(n.a.dialog.findViewById(android.R.id.content).findViewWithTag("session-scroll")));
    }

    private static final String ONE = "aaaaaaaabbbbbbbbccccccccdddddddd";
    private static final String TWO = "11111111222222223333333344444444";
    private static final String ROOT = PaceFixture.id(0);
    private static final long DAY = PaceFixture.MIDNIGHT;

    private static Row root(Main a, SetOfRows set) {
        String[] args = java.util.Arrays.copyOf(set.args, set.args.length+1);
        args[args.length-1] = ROOT;
        try (Cursor c = a.s.db.rawQuery(set.select(a.p.t)+set.where+" AND id=? GROUP BY "+set.group, args)) {
            assertTrue(c.moveToFirst());
            return new Row(c);
        }
    }

    private static ScrollView open(Main a, SetOfRows set) {
        ActivityRows.detail(a, set, root(a, set));
        settle();
        assertTrue(a.dialog.isShowing());
        capturable(a.dialog.getWindow());
        return a.dialog.findViewById(android.R.id.content).findViewWithTag("session-scroll");
    }

    private static void closeSheet(Main a) {
        press(((AlertDialog)a.dialog).getButton(AlertDialog.BUTTON_POSITIVE));
        assertNull(a.dialog);
    }

    private static void reveal(ScrollView scroll, View v) {
        Rect rect = new Rect(0,0,v.getWidth(),v.getHeight());
        scroll.offsetDescendantRectToMyCoords(v, rect);
        scroll.scrollTo(0, Math.max(0, rect.top - 10));
        settle();
        fullyVisible(v);
    }

    private static void actors(NativeRender n) throws Exception {
        Main a = n.a;
        SQLiteDatabase db = a.s.db;
        int metric = a.metric, hour = a.hour, scope = a.scope, group = a.group;
        long day = a.day;
        SetOfRows period = new SetOfRows("ledger", DAY, DAY+86400, 0, false);
        db.beginTransaction();
        try {
            // Same model for two actors, two models for one actor. Do not
            // distinguish authors using task, model, or the global child count.
            db.execSQL("UPDATE ledger SET actor=CASE outp WHEN 23843 THEN ? WHEN 17420 THEN ? ELSE '' END,"
                    + "outp=CASE outp WHEN 23843 THEN 21000 WHEN 17420 THEN 16000 ELSE 56000 END,"
                    + "model=CASE WHEN task='auxiliar' THEN 'modelo-mini' ELSE model END WHERE id=?", new Object[]{ONE,TWO,ROOT});
            db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp,actor) "
                    + "SELECT t,span,a,id,k,'modelo-rápido',origin,task,3,50000,7000,200,0,19,t+1920,t+2220,NULL,actor FROM ledger WHERE actor=?", new Object[]{ONE});
            ScrollView s = open(a, period);
            View participants = s.findViewWithTag("session-actors"), models = s.findViewWithTag("session-models");
            assertTrue(participants.isSelected() && !models.isSelected());
            assertTrue(participants.getHeight() >= a.dp(48) && models.getHeight() >= a.dp(48));
            assertTrue(words(s.findViewWithTag("session-amount")).contains("100.000"));
            View item = s.findViewWithTag("session-part-1");
            assertTrue(words(s.findViewWithTag("session-part-0")).contains("Principal\n56.000"));
            assertTrue(words(item).contains("Subagente 1\n28.000"));
            assertTrue(words(s.findViewWithTag("session-part-2")).contains("Subagente 2\n16.000"));
            assertFalse(words(s).contains(ONE) || words(s).contains(TWO) || words(s).contains(ROOT) || words(s).contains("%"));
            assertFalse(item.getContentDescription().toString().contains(ONE));
            assertTrue(words(s.findViewWithTag("session-part-0")).contains("modelo-grande"));
            assertTrue(words(item).contains("modelo-mini\n21.000"));
            assertTrue(words(item).contains("modelo-rápido\n7.000"));
            assertTrue(words(s.findViewWithTag("session-part-2")).contains("modelo-mini"));
            assertTrue(item.getContentDescription().toString().contains("modelo-rápido"));
            assertFalse(words(s).contains("Chamadas") || words(s).contains("Cache gravado"));
            layout(s);
            if (s.canScrollVertically(1) && a.large()) reveal(s, participants);
            n.write(a.dialog.findViewById(android.R.id.content), "actors");
            reveal(s, item); press(item);
            View expanded = s.findViewWithTag("session-breakdown-1");
            assertFalse(words(expanded).contains("modelo-mini") || words(expanded).contains("modelo-rápido"));
            assertTrue(words(expanded).contains("Chamadas\n20"));
            assertTrue(words(expanded).contains("Cache gravado\n0"));
            layout(s);
            reveal(s, item);
            fullyVisible(((AlertDialog)a.dialog).getButton(AlertDialog.BUTTON_POSITIVE));
            n.write(a.dialog.findViewById(android.R.id.content), "actor-detail");
            press(expanded.findViewWithTag("session-part-intervals"));
            LinearLayout slice = expanded.findViewWithTag("session-part-items");
            assertEquals(2, slice.getChildCount());
            assertTrue(words(slice).contains("Subagente 1 · modelo-rápido"));
            assertFalse(words(slice).contains("Subagente 2") || words(slice).contains("Principal"));
            layout(s);
            press(item); assertFalse(expanded.isShown());
            reveal(s, models); press(models);
            assertTrue(models.isSelected() && !participants.isSelected());
            item = s.findViewWithTag("session-part-1");
            assertTrue(words(item).contains("modelo-mini\n37.000"));
            press(item);
            String cross = words(s.findViewWithTag("session-breakdown-1"));
            assertTrue(cross.contains("Subagente 1\n21.000") && cross.contains("Subagente 2\n16.000"));
            press(s.findViewWithTag("session-breakdown-1").findViewWithTag("session-part-intervals"));
            String timeline = words(s.findViewWithTag("session-part-items"));
            assertTrue(timeline.contains("Subagente 1 · modelo-mini") && timeline.contains("Subagente 2 · modelo-mini"));
            assertFalse(timeline.contains("modelo-rápido"));
            press(participants);
            press(s.findViewWithTag("session-metric"));
            layout(s);
            press(s.findViewWithTag("session-metric-1"));
            assertTrue(words(s.findViewWithTag("session-metric")).contains("8.812.049"));
            assertTrue(s.findViewWithTag("session-amount").getContentDescription().toString().contains("8.812.049"));
            assertTrue(words(s.findViewWithTag("session-part-1")).contains("Subagente 1\n162.000"));
            assertTrue(words(s.findViewWithTag("session-part-2")).contains("Subagente 2\n112.000"));
            assertEquals(metric, a.metric); assertEquals(hour, a.hour); assertEquals(day, a.day);
            assertEquals(scope, a.scope); assertEquals(group, a.group);
            closeSheet(a);
            shortWindow(n);
            if (n.profile.equals("390light")) {
                routine(a);
                edgeCases(a, period);
            }
        } finally {
            db.endTransaction();
            a.metric = metric; a.hour = hour;
        }
    }

    private static void shortWindow(NativeRender n) throws Exception {
        Main a = n.a;
        SQLiteDatabase db = a.s.db;
        long from = DAY + 14*3600, until = from + 18000;
        db.execSQL("UPDATE ledger SET pp=9,short_pp=CASE outp WHEN 56000 THEN 2 WHEN 21000 THEN 1 "
                + "WHEN 7000 THEN 0.5 ELSE 0 END WHERE id=?", new Object[]{ROOT});
        // Keep a weekly-only row within the day, but outside the short window.
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,outp,first_at,last_at,pp,actor) "
                + "SELECT ?,span,a,id,k,'fora',origin,task,1,99,?,?,1,actor FROM ledger WHERE actor=?",
                new Object[]{until,until,until,TWO});
        int original = a.metric;
        a.metric = EVENTS; // an unrelated activity choice must not leak into the plan
        // Only this root has an estimate. Opt into that unit for the partial list.
        assertEquals(2, Selection.shortWindow(a, from, until).metric);
        a.s.pref.edit().putInt("short_usage_metric", WEEKLY).apply();
        Selection selection = Selection.shortWindow(a, from, until);
        a.s.pref.edit().remove("short_usage_metric").apply();
        assertEquals(WEEKLY, selection.metric);
        SetOfRows set = selection.period;
        assertTrue(set.shortWindow);
        Row r = root(a,set);
        SessionUsage u = new SessionUsage(a,set,r);
        assertEquals(WEEKLY, u.initial);
        assertEquals(3.5, u.value(r,WEEKLY), 0);
        for (java.util.List<SessionUsage.Part> parts : java.util.Arrays.asList(u.actors, u.models)) {
            double sum = 0;
            long output = 0, count = 0;
            for (SessionUsage.Part part : parts) {
                sum += u.value(part.row,WEEKLY);
                output += part.row.values[2];
                count += part.row.n;
            }
            assertEquals(r.pp, sum, 0);
            assertEquals(100000, output);
            assertEquals(4, count);
        }
        try (Cursor c = u.intervals(db,0,null,true)) {
            assertEquals("short_pp", c.getColumnName(7));
            assertEquals(4, c.getCount());
            double sum = 0;
            while (c.moveToNext()) sum += c.getDouble(7);
            assertEquals(r.pp, sum, 0);
        }
        LinearLayout list = a.box(false);
        ActivityRows.render(a,list,set,selection,0,0);
        View shortRow = list.findViewWithTag("short-row");
        assertNotNull(shortRow);
        assertTrue(shortRow.performClick());
        settle();
        capturable(a.dialog.getWindow());
        ScrollView s = a.dialog.findViewById(android.R.id.content).findViewWithTag("session-scroll");
        assertTrue(words(s.findViewWithTag("session-period")).contains("14:00–18:59"));
        assertTrue(words(s).contains("Uso de 5 h estimado\n3,5%"));
        assertTrue(words(s).contains("Subagente 1\n1,5%\nmodelo-mini\n1%\nmodelo-rápido\n0,5%"));
        assertTrue(words(s).contains("Subagente 2\n0%"));
        assertFalse(words(s).contains("fora") || words(s).contains("semanal"));
        layout(s);
        fullyVisible(s.findViewWithTag("session-part-2"));
        n.write(a.dialog.findViewById(android.R.id.content), "short-actors");
        press(s.findViewWithTag("session-metric"));
        press(s.findViewWithTag("session-metric-2"));
        assertTrue(words(s).contains("Tokens de saída · 5 h\n100.000"));
        press(s.findViewWithTag("session-more"));
        press(s.findViewWithTag("session-intervals"));
        LinearLayout intervals = s.findViewWithTag("session-items");
        assertEquals(4,intervals.getChildCount());
        press(intervals.getChildAt(0));
        assertTrue(words(intervals).contains("Uso de 5 h estimado: 0,5%"));
        assertFalse(words(s).contains("9%") || words(s).contains("semanal"));
        assertEquals(EVENTS, a.metric);
        closeSheet(a);
        a.metric = original;
        db.execSQL("DELETE FROM ledger WHERE id=? AND model='fora'", new Object[]{ROOT});
        db.execSQL("UPDATE ledger SET short_pp=NULL WHERE actor=?",new Object[]{TWO});
        s = open(a,set);
        assertTrue(words(s).contains("Tokens de saída · 5 h\n100.000"));
        press(s.findViewWithTag("session-metric"));
        assertNull(s.findViewWithTag("session-metric-7"));
        assertFalse(words(s).contains("%"));
        closeSheet(a);
        if (n.profile.equals("390light")) {
            // A legacy schema has weekly shares but no short attribution column.
            db.execSQL("CREATE TEMP TABLE ledger AS SELECT t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,"
                    + "first_at,last_at,pp,actor FROM main.ledger");
            try {
                set = Selection.shortWindow(a, from, until).period;
                u = new SessionUsage(a,set,root(a,set));
                assertFalse(u.share);
                assertEquals(2,u.initial);
                try (Cursor c = u.intervals(db,0,null,true)) {
                    assertEquals(4,c.getCount());
                    while (c.moveToNext()) assertTrue(c.isNull(7));
                }
                db.execSQL("UPDATE temp.ledger SET outp=NULL WHERE id=?", new Object[]{ROOT});
                u = new SessionUsage(a,set,root(a,set));
                assertEquals(0,u.initial);
                assertFalse(u.share);
            } finally { db.execSQL("DROP TABLE temp.ledger"); }
        }
        db.execSQL("UPDATE ledger SET pp=NULL,short_pp=NULL WHERE id=?", new Object[]{ROOT});
    }

    private static void routine(Main a) {
        SQLiteDatabase db = a.s.db;
        String id = PaceFixture.id(PaceFixture.FIRST_ROUTINE);
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,first_at,last_at,actor) "
                + "SELECT t,span,?,?,'rotina',model,origin,task,calls,inp,outp,first_at,last_at,"
                + "CASE WHEN outp=16000 THEN NULL ELSE actor END FROM ledger WHERE id=?",
                new Object[]{PaceFixture.agent(PaceFixture.FIRST_ROUTINE), id, ROOT});
        SetOfRows set = new SetOfRows("ledger", DAY, DAY+86400, 2, false).hour(18);
        try (Cursor c = db.rawQuery(set.select()+set.where+" AND id=? GROUP BY "+set.group,
                new String[]{set.args[0],set.args[1],id})) {
            assertTrue(c.moveToFirst());
            ActivityRows.detail(a,set,new Row(c));
        }
        settle();
        ScrollView s = a.dialog.findViewById(android.R.id.content).findViewWithTag("session-scroll");
        assertTrue(words(s.findViewWithTag("session-title")).contains("Resumo diário"));
        assertTrue(words(s).contains("Principal\n56.000\nmodelo-grande"));
        assertTrue(words(s).contains("Subagente 1\n28.000\nmodelo-mini\n21.000"));
        assertTrue(words(s).contains("Autoria desconhecida\n16.000\nmodelo-mini"));
        assertFalse(words(s).contains("Subagente 2") || words(s).contains(ROOT));
        closeSheet(a);
    }

    private static void edgeCases(Main a, SetOfRows day) {
        SQLiteDatabase db = a.s.db;
        db.execSQL("UPDATE ledger SET pp=0.25,short_pp=7 WHERE id=?", new Object[]{ROOT});
        a.metric = WEEKLY;
        SessionUsage usage = new SessionUsage(a, day, root(a, day));
        try (Cursor c = usage.intervals(db,0,null,true)) {
            assertEquals("pp", c.getColumnName(7));
            assertEquals(4,c.getCount());
            while (c.moveToNext()) assertEquals(.25,c.getDouble(7),0);
        }
        ScrollView s = open(a, day);
        assertEquals(weekly(a,1)+"\n", words(s.findViewWithTag("session-amount")));
        assertTrue(words(s).contains("Subagente 1\n" + weekly(a,.5)));
        closeSheet(a);
        db.execSQL("UPDATE ledger SET pp=NULL,actor=NULL,rd=NULL WHERE actor=?", new Object[]{TWO});
        s = open(a, day);
        String subtotal = weekly(a,.75) + " parcial\n";
        assertEquals(subtotal, words(s.findViewWithTag("session-amount")));
        assertTrue(Double.isNaN(root(a,day).pp));
        assertTrue(words(s).contains("Autoria desconhecida\nSem dados"));
        assertTrue(words(s).contains("Subagente 1\n" + weekly(a,.5)));
        press(s.findViewWithTag("session-models"));
        assertTrue(words(s).contains("modelo-mini\n" + weekly(a,.25) + " parcial"));
        press(s.findViewWithTag("session-actors"));
        press(s.findViewWithTag("session-metric"));
        press(s.findViewWithTag("session-metric-3"));
        assertTrue(words(s).contains("Cache lido · parcial") && words(s).contains("Autoria desconhecida\nSem dados"));
        assertTrue(words(s).contains("3 de 4 intervalos"));
        assertTrue(s.findViewWithTag("session-metric").getContentDescription().toString().contains("3 de 4 intervalos"));
        press(s.findViewWithTag("session-metric"));
        press(s.findViewWithTag("session-metric-7"));
        assertEquals(subtotal, words(s.findViewWithTag("session-amount")));
        closeSheet(a);
        db.execSQL("UPDATE ledger SET pp=NULL WHERE id=?", new Object[]{ROOT});
        s = open(a, day);
        assertTrue(words(s).contains("Indisponível") && !words(s).contains("%"));
        closeSheet(a);
        a.metric = 2;
        a.hour = 18;
        db.execSQL("UPDATE ledger SET origin='outro provedor' WHERE actor IS NULL AND id=?", new Object[]{ROOT});
        db.execSQL("UPDATE ledger SET span='unknown',t=0 WHERE actor=? AND outp=7000", new Object[]{ONE});
        SetOfRows hour = new SetOfRows("ledger", DAY, DAY+86400, 0, false).hour(18);
        s = open(a, hour);
        assertTrue(words(s.findViewWithTag("session-period")).contains("18:00–19:00"));
        assertTrue(words(s).contains("93.000") && words(s).contains("Subagente 1\n21.000"));
        assertTrue(words(s).contains("Autoria desconhecida\n16.000"));
        closeSheet(a);
        a.hour = -1; a.metric = EVENTS;
        s = open(a, new SetOfRows("archive", DAY, DAY+86400, 0, false));
        press(s.findViewWithTag("session-more"));
        assertTrue(words(s).contains("Registros do assistente") && !words(s).contains("Chamadas"));
        assertNull(s.findViewWithTag("session-metric"));
        assertNull(s.findViewWithTag("session-actors"));
        closeSheet(a);
        a.metric = 2;
        for (int i=0; i<21; i++) {
            db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,first_at,last_at,actor) "
                    + "SELECT t,span,a,id,k,?,origin,task,1,1,1,first_at,last_at,? FROM ledger WHERE id=? AND actor=''",
                    new Object[]{"modelo-com-nome-muito-longo-para-comparação-"+i, String.format(java.util.Locale.ROOT,"%032x",i+1), ROOT});
        }
        s = open(a, day);
        assertNotNull(s.findViewWithTag("session-next"));
        for (int page=0; page<3; page++) press(s.findViewWithTag("session-next"));
        assertNull(s.findViewWithTag("session-next"));
        View last = s.findViewWithTag("session-part-23");
        reveal(s,last); press(last); layout(s);
        press(s.findViewWithTag("session-more"));
        press(s.findViewWithTag("session-intervals"));
        LinearLayout items = s.findViewWithTag("session-items");
        press(items.getChildAt(items.getChildCount()-1));
        assertEquals(25, items.getChildCount());
        reveal(s,items.getChildAt(24));
        closeSheet(a);
    }
}
