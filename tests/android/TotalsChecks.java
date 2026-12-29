package br.com.tchello.pace;

import android.database.sqlite.SQLiteDatabase;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import static br.com.tchello.pace.NativeRender.*;
import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

/** Synthetic data only. Exercise the same aggregate and views as the list footer. */
final class TotalsChecks {
    private static String copy(View sheet) {
        StringBuilder out=new StringBuilder(); collect(sheet,new ArrayList<>(),out);
        String text=out.toString();
        for(String extra:new String[]{"Totais do filtro", "não cobrança", "tarifa", "Toque", "Proposta", "Na média", "NaN", "Infinity"})
            assertFalse(text,text.contains(extra));
        return text;
    }
    private static View open(PaceFixture a, ActivityRows.SetOfRows set,int metric,boolean shares) {
        new TotalsSheet(a,set,ActivityRows.totals(a,set),metric,shares).show();settle();
        View v=a.dialog.findViewById(android.R.id.content);assertTrue(copy(v).contains("Totais do período"));return v;
    }
    private static void close(PaceFixture a){a.dialog.dismiss();settle();}
    private static void tap(View root,String tag) {View v=root.findViewWithTag("totals-"+tag);assertNotNull(tag,v);press(v);}
    private static void amount(View root,String expected) {
        TextView v=root.findViewWithTag("totals-amount");assertEquals(expected,v.getText().toString());
        assertEquals(1,v.getLineCount());assertEquals(0,v.getLayout().getEllipsisCount(0));
        assertTrue(v.getLayout().getLineWidth(0)<=v.getWidth()+1);
    }
    private static void add(SQLiteDatabase db,long at,String kind,int calls,int input,int output,int read,int write,Integer reason) {
        db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,actor) "+
            "VALUES(?,'hour',?,?,?,'gpt-6.3-astra','assinatura','principal',?,?,?,?,?,?,?,?,'')",
            new Object[]{at,agent(0),id(0),kind,calls,input,output,read,write,reason,at,at});
    }
    static void run(NativeRender n,boolean edges) throws Exception {
        PaceFixture a=n.a;SQLiteDatabase db=a.s.db;
        int before=a.metric, hour=a.hour, group=a.group;
        long good=a.s.pref.getLong("last_good",-1);
        long day=Screen.start(Screen.day(NOW));long at=day+18*3600+900;
        ActivityRows.SetOfRows set=new ActivityRows.SetOfRows("ledger",day,day+86400,0,false);
        db.beginTransaction();
        try {
            a.s.pref.edit().putLong("last_good",at+900).commit();
            db.execSQL("DELETE FROM ledger");
            add(db,at,"chat",650,2000000,315000,98000000,0,21000);
            add(db,at,"rotina",1,100,100,0,0,0);
            add(db,day-30,"chat",1,100,100,0,0,0);
            View v=open(a,set,8,false);amount(v,"US$ 67,80");String first=copy(v);
            for(String word:new String[]{"até 18:30","650","US$ 0,10","100.000.000","98,0%","315.000","6,7%"})
                assertTrue(first,first.contains(word));
            assertTrue(first,first.contains("Entrada total"));assertFalse(first.contains("Tokens de entrada"));
            assertFalse(first.contains("Cache gravado"));n.write(v,"totals");
            tap(v,"input");assertTrue(copy(v).contains("98.000.000"));assertFalse(copy(v).contains("Demais tokens"));
            tap(v,"output");String full=copy(v);
            for(String word:new String[]{"2.000.000","Cache gravado\n0", "21.000","294.000"})assertTrue(full,full.contains(word));
            n.write(v,"totals-details");
            ScrollView scroll=(ScrollView)v.findViewWithTag("totals-input").getParent().getParent().getParent();
            scroll.scrollTo(0,scroll.getChildAt(0).getHeight());settle();assertFalse(scroll.canScrollVertically(1));
            n.write(v,"totals-end");tap(v,"input");assertFalse(copy(v).contains("Cache gravado"));
            assertTrue(copy(v).contains("Demais tokens"));tap(v,"output");assertEquals(first,copy(v));
            tap(v,"input");tap(v,"metric");String options=copy(v);
            assertEquals(options,options.indexOf("Chamadas"),options.lastIndexOf("Chamadas"));
            assertFalse(options.contains("Por chamada"));assertFalse(options.contains("Tokens de entrada"));
            n.write(v,"totals-options");tap(v,"option-3");amount(v,"98.000.000");
            assertTrue(copy(v).contains("Entrada sem cache"));tap(v,"input");
            assertTrue(copy(v).contains("150.769"));tap(v,"metric");tap(v,"option-8");assertEquals(first,copy(v));
            assertEquals(before,a.metric);assertEquals(group,a.group);assertEquals(hour,a.hour);close(a);
            if (!edges) return;
            v=open(a,set.hour(18),1,false);amount(v,"2.000.000");
            assertTrue(copy(v).contains("Entrada sem cache"));assertTrue(copy(v).contains("18:00–18:30"));close(a);
            db.execSQL("UPDATE ledger SET pp=0.5");v=open(a,set,7,true);amount(v,"0,5%");assertFalse(copy(v).contains("Por chamada"));close(a);
            add(db,at+60,"chat",2,20,10,5,5,null);
            db.execSQL("UPDATE ledger SET model='outro',rd=NULL WHERE t=?",new Object[]{at+60});
            v=open(a,set,8,false);amount(v,"—");assertTrue(copy(v).contains("Sem preço"));
            assertNull(v.findViewWithTag("totals-input-bar"));assertNull(v.findViewWithTag("totals-output-bar"));
            assertFalse(copy(v).contains("Por chamada"));assertFalse(copy(v).contains("*"));
            assertTrue(copy(v).contains("21.000 parcial"));
            tap(v,"input");assertTrue(copy(v).contains("98.000.000 parcial"));n.write(v,"totals-partial");
            tap(v,"metric");tap(v,"option-3");amount(v,"98.000.000");
            assertTrue(copy(v).contains("1 de 2 intervalos"));assertFalse(copy(v).contains("Por chamada"));close(a);
            db.execSQL("DELETE FROM ledger");add(db,at,"chat",0,0,0,0,0,0);
            v=open(a,set,2,false);amount(v,"0");assertFalse(copy(v).contains("Por chamada"));
            assertFalse(copy(v).contains("%"));assertNull(v.findViewWithTag("totals-input-bar"));close(a);
            db.execSQL("UPDATE ledger SET calls=2,inp=5,wr=3,rd=2,outp=248,reason=0");
            v=open(a,set,8,false);amount(v,"US$ 0,01");assertTrue(copy(v).contains("US$ 0,00"));tap(v,"input");assertTrue(copy(v).contains("20,0%"));close(a);
            db.execSQL("DELETE FROM archive");db.execSQL("INSERT INTO archive VALUES(?, 'a','x','chat','test',47)",new Object[]{at});
            v=open(a,new ActivityRows.SetOfRows("archive",day,day+86400,0,false),6,false);
            amount(v,"47");assertFalse(copy(v).contains("Chamadas"));assertNull(v.findViewWithTag("totals-input"));
            assertFalse(v.findViewWithTag("totals-metric").isClickable());n.write(v,"totals-events");
        } finally {
            if(a.dialog!=null)close(a);
            db.endTransaction();
            if(good<0)a.s.pref.edit().remove("last_good").commit();else a.s.pref.edit().putLong("last_good",good).commit();
        }
    }
}
