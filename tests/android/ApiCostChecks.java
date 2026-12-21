package br.com.tchello.pace;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.widget.TextView;
import static br.com.tchello.pace.PaceFixture.*;
import static br.com.tchello.pace.NativeRender.*;
import static org.junit.Assert.*;

final class ApiCostChecks {
    private static final int COST = 8; // persisted ID, older IDs must not move
    private static final long AT = NOW - 1800;
    private static void add(SQLiteDatabase db, int root, String actor, String model, int tokens) {
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,actor) " +
            "VALUES(?,'hour',?,?,'chat',?,'assinatura','principal',1,0,?,0,0,?, ?,?,?)",
            new Object[]{AT,agent(0),id(root),model,tokens,tokens,AT,AT,actor});
    }
    private static void checkCopy(View root, String expected) {
        StringBuilder labels=new StringBuilder();
        collect(root,new java.util.ArrayList<>(),labels);
        String copy=labels.toString();
        assertTrue(copy,copy.contains(expected));
        for(String redundant:new String[]{"cobrança","Preços padrão","tarifa curta","Gravação de cache:"})
            assertFalse(copy,copy.contains(redundant));
    }
    static void run(NativeRender n) throws Exception {
        assertEquals("US$ 0,00",ApiCost.INSTANCE.usd(0.00000001));
        assertEquals("US$ 0,01",ApiCost.INSTANCE.usd(0.005));
        assertEquals("US$ 1,01",ApiCost.INSTANCE.usd(1.005));
        assertEquals("US$ 1.234,57",ApiCost.INSTANCE.usd(1234.56789));
        assertEquals("—",ApiCost.INSTANCE.usd(Double.NaN));
        PaceFixture a=n.a;
        SQLiteDatabase db=a.s.db;
        db.execSQL("DELETE FROM ledger");
        add(db,0,"","gpt-5.6-luna",10000);
        add(db,1,"","openai/gpt-6.3-astra",5000);
        try(Cursor result=db.rawQuery("SELECT "+ApiCost.INSTANCE.getAggregate()+" FROM ledger",null)) {
            assertTrue(result.moveToFirst()); assertFalse(result.isNull(0));
            assertEquals(.212,result.getDouble(0),1e-10);
        }
        db.execSQL("DELETE FROM ledger");
        add(db,0,"","gpt-6.1-terra-900k",10000);
        add(db,1,"","openai/gpt-6.3-astra",5000);
        add(db,1,"child","gpt-6-luna",2000);
        db.execSQL("UPDATE ledger SET origin='outro provedor',inp=100000 WHERE actor='child'");
        a.s.pref.edit().putString(ActivityRows.key(agent(0),id(1)),"Análise de dados do laboratório").apply();
        a.group=0; a.metric=-1; a.scope=Screen.DAY; a.hour=-1; a.day=DAY;
        ActivityRows.Selection week=new ActivityRows.Selection(a,BEGIN,NOW,true);
        ActivityRows.Selection five=ActivityRows.Selection.shortWindow(a,NOW-18000,NOW);
        for(ActivityRows.Selection s:new ActivityRows.Selection[]{week,five}) {
            assertEquals(COST,s.metric); assertEquals(.261,s.amount(s.total),1e-10);
            try(Cursor c=db.rawQuery(s.period.rank(s.metric,0,10),s.period.args)) {
                assertEquals(2,c.getCount()); assertTrue(c.moveToFirst());
                ActivityRows.Row root=new ActivityRows.Row(c);
                assertEquals(id(1),root.id); assertEquals(.211,s.amount(root),1e-10);
                SessionUsage u=new SessionUsage(a,s.period,root);
                assertEquals(2,u.actors.size()); assertEquals(2,u.models.size());
                assertEquals(.20,u.value(u.ranked(u.actors,COST).get(0).row,COST),1e-10);
                assertTrue(c.moveToNext());assertEquals(.05,s.amount(new ActivityRows.Row(c)),1e-10);
            }
        }
        a.go(1);settle();
        assertEquals(.261,ActivityChecks.graph(a).amount(AT),1e-10);
        assertNull(a.body.findViewWithTag("usage-origin"));
        assertEquals("US$ 0,26",((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        View first=a.body.findViewWithTag("usage-row");
        assertEquals("US$ 0,21",((TextView)first.findViewWithTag("usage-value")).getText().toString());
        n.reveal(first); n.write(a.dock,"cost-ranking"); press(first);
        View sheet=a.dialog.findViewById(android.R.id.content);
        assertEquals("US$ 0,21",((TextView)sheet.findViewWithTag("session-amount")).getText().toString());
        checkCopy(sheet,"Custo equivalente de API");
        n.write(sheet,"cost-sheet");press(sheet.findViewWithTag("session-metric"));press(sheet.findViewWithTag("session-metric-2"));
        assertEquals("7.000",((TextView)sheet.findViewWithTag("session-amount")).getText().toString());
        press(sheet.findViewWithTag("session-metric"));press(sheet.findViewWithTag("session-metric-8"));
        press(sheet.findViewWithTag("session-more"));press(sheet.findViewWithTag("session-intervals"));
        StringBuilder labels=new StringBuilder();
        collect(sheet.findViewWithTag("session-items"),new java.util.ArrayList<>(),labels);
        assertTrue(labels.toString(),labels.toString().contains("US$ 0,20"));
        a.dialog.dismiss();settle();
        press(find(a.body,"Totais do período   ›"));
        View totals=a.dialog.findViewById(android.R.id.content);
        checkCopy(totals,"US$ 0,26");
        assertNotNull(totals.findViewWithTag("totals-metric"));
        checkCopy(totals,"US$ 0,09");
        press(totals.findViewWithTag("totals-input"));
        press(totals.findViewWithTag("totals-output"));
        checkCopy(totals,"100.000");checkCopy(totals,"17.000");
        press(totals.findViewWithTag("totals-metric"));
        press(totals.findViewWithTag("totals-option-2"));
        assertEquals("17.000",((TextView)totals.findViewWithTag("totals-amount")).getText().toString());
        assertEquals(-1,a.metric);assertEquals(-1,a.hour);
        assertEquals("US$ 0,26",((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        n.write(totals,"cost-totals");a.dialog.dismiss();settle();
        press(a.body.findViewWithTag("usage-metric"));
        View menu=a.dialog.findViewById(android.R.id.content);
        checkCopy(menu,"Custo equivalente de API");n.write(menu,"cost-options");
        press(a.dialog.findViewById(android.R.id.content).findViewWithTag("usage-option-2"));
        assertEquals(2,a.s.pref.getInt("usage_metric",-1));
        assertEquals(ActivityRows.compact(10000),((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        ActivityRows.shortRanking(a,NOW-18000,NOW);settle();
        press(a.body.findViewWithTag("short-unit"));
        checkCopy(a.dialog.findViewById(android.R.id.content),"Custo equivalente de API");
        press(a.dialog.findViewById(android.R.id.content).findViewWithTag("usage-option-8"));
        assertEquals(2,a.metric);
        db.execSQL("UPDATE ledger SET origin='assinatura',pp=0.5,short_pp=0.25");
        assertEquals(COST,ActivityRows.Selection.shortWindow(a,NOW-18000,NOW).metric);
        a.s.pref.edit().remove("short_usage_metric").apply();
        a.metric=-1;
        assertEquals(7,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
        assertEquals(7,ActivityRows.Selection.shortWindow(a,NOW-18000,NOW).metric);
        db.execSQL("UPDATE ledger SET pp=NULL,short_pp=NULL WHERE actor='child'");
        assertEquals(COST,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
        assertEquals(COST,ActivityRows.Selection.shortWindow(a,NOW-18000,NOW).metric);
        a.metric=2;assertEquals(2,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
        a.metric=-1;db.execSQL("UPDATE ledger SET model='outro' WHERE actor='child'");
        assertEquals(2,new ActivityRows.Selection(a,BEGIN,NOW,true).metric);
        a.metric=COST;ActivityRows.Selection manual=new ActivityRows.Selection(a,BEGIN,NOW,true);
        assertTrue(Double.isNaN(manual.amount(manual.total)));
        try(Cursor c=db.rawQuery(manual.period.rank(COST,0,10),manual.period.args)) {
            assertTrue(c.moveToFirst()); assertEquals(id(0),new ActivityRows.Row(c).id);
            assertTrue(c.moveToNext());assertTrue(Double.isNaN(manual.amount(new ActivityRows.Row(c))));
        }
    }
}
