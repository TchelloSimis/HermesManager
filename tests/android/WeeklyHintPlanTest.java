package br.com.tchello.pace;

import android.database.Cursor;
import android.view.View;
import android.widget.TextView;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static br.com.tchello.pace.PaceFixture.NOW;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, qualifiers="pt-rBR-w320dp-h720dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class WeeklyHintPlanTest {
    private final NativeRender fixture = new NativeRender();
    private PaceFixture a;
    private final long cut = NOW - 60;

    @Before public void setup() {
        fixture.controller = Robolectric.buildActivity(PaceFixture.class).setup().visible().windowFocusChanged(true);
        fixture.a = a = fixture.controller.get();
        a.s.planProvider = "codex";
        a.p = new Pace();
        a.five = null;
        a.s.db.execSQL("DELETE FROM ledger");
        try (Cursor c = a.s.db.rawQuery("SELECT name FROM pragma_table_info('ledger') WHERE name='weekly_hint'", null)) {
            if (!c.moveToFirst()) a.s.db.execSQL("ALTER TABLE ledger ADD COLUMN weekly_hint REAL");
        }
    }

    @After public void close() { fixture.close(); }

    private void add(long t, String kind, String id, Double pp, Double hint) {
        a.s.db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp,weekly_hint) " +
            "VALUES(?,'hour','teste',?,?,'gpt-5','assinatura','principal',1,200,10,0,0,0,?,?,?,?)",
            new Object[]{t,id,kind,t,t,pp,hint});
    }

    private String value(String tag) {
        View sheet = a.dialog.findViewById(android.R.id.content);
        TextView label = sheet.findViewWithTag(tag);
        return label == null ? null : label.getText().toString();
    }

    private void expand() {
        View sheet = a.dialog.findViewById(android.R.id.content);
        View toggle = sheet.findViewWithTag("plan-split");
        assertNotNull(toggle);
        assertEquals("Recolhido",toggle.getStateDescription());
        assertNull(value("plan-share"));
        assertNull(value("plan-after"));
        NativeRender.press(toggle);
        assertEquals("Expandido",toggle.getStateDescription());
    }

    @Test public void oneLinePerEstimateUntilExpanded() throws Exception {
        a.p.add(cut-300,20,cut+3600);
        a.p.add(cut,30,cut+3600);
        String[] titles = {"Preparar o roteiro da visita ao museu", "Organizar o laboratório",
                "Planejar a semana", "Montar a lista de compras", "Conferir a inscrição"};
        for (int i=0; i<titles.length; i++) {
            String id=PaceFixture.id(i);
            a.s.pref.edit().putString(ActivityRows.key("teste",id),titles[i]).apply();
            add(cut-10,"chat",id,null,i==0 ? 1.5 : 0.2);
        }
        add(cut-60,"chat",PaceFixture.id(0),2.,2.);
        add(cut+10,"chat",PaceFixture.id(0),null,.25);
        PlanUse.show(a);NativeRender.settle();
        View sheet=a.dialog.findViewById(android.R.id.content);
        StringBuilder copy=new StringBuilder();
        NativeRender.collect(sheet,new java.util.ArrayList<>(),copy);
        for (String title:titles) assertTrue(copy.toString(),copy.toString().contains(title));
        assertFalse(copy.toString(),copy.toString().contains("Sem confirmação"));
        assertNull(value("plan-coverage"));
        assertEquals("3,8%",value("plan-estimate"));
        fixture.profile="320hint";
        fixture.write(sheet,"collapsed");
        expand();
        assertEquals("1,5%",value("plan-pending"));
        fixture.write(sheet,"expanded");
        NativeRender.press(sheet.findViewWithTag("plan-split"));
        assertNull(value("plan-after"));
        assertEquals("3,8%",value("plan-estimate"));
    }

    @Test public void provisionalPortionIsNotAnotherCharge() {
        a.p.add(cut-300,20,cut+3600);
        a.p.add(cut,30,cut+3600);
        add(cut-5,"chat","a",2.,null);
        add(cut,"chat","a",1.,1.);
        add(cut+1,"chat","a",null,.5);
        add(cut-4,"rotina","r",null,4.);
        add(cut-2,"rotina","r",null,null);
        add(cut-1,"rotina","x",null,null);
        PlanUse.show(a);
        assertEquals("10%",value("plan-observed"));
        assertEquals("3%",value("plan-assigned"));
        assertNull(value("plan-routines"));
        assertEquals("7%",value("plan-rest"));
        expand();
        assertEquals("3%",value("plan-share"));
        assertEquals("3,5%",value("plan-estimate"));
        assertEquals("0,5%",value("plan-after"));
        assertEquals("4%",value("plan-routine-pending"));
        assertEquals("1 de 2 sem estimativa",value("plan-routine-missing"));
        assertEquals("Parcial",value("plan-routine-coverage"));
    }

    @Test public void mixedFamilyShowsOneAmountWithoutChangingTheMeter() {
        a.p.add(cut-300,20,cut+3600);
        a.p.add(cut,30,cut+3600);
        add(cut-15,"chat","a",2.,null);
        add(cut-10,"chat","a",1.,1.);
        add(cut-5,"chat","a",null,.5);
        add(cut+1,"chat","a",null,.25);
        PlanUse.show(a);
        assertEquals("3,8%",value("plan-estimate"));
        expand();
        assertEquals("3%", value("plan-share"));
        assertEquals("0,5%", value("plan-pending"));
        assertEquals("0,3%", value("plan-after"));
        assertNull(value("plan-rest"));
        assertNull(value("plan-status"));
        assertNull(a.dialog.findViewById(android.R.id.content).findViewWithTag("plan-calibration"));
        assertEquals("10%",value("plan-observed"));
        assertNull(value("plan-assigned"));
    }

    @Test public void newCycleCanShowOnlyPredictionsAndThenWithdrawThem() {
        a.p.add(cut,0,cut+Pace.WEEK);
        add(cut-1,"chat","old",null,9.);
        add(cut+1,"rotina","a",null,6.);
        add(cut+2,"chat","a",null,2.);
        add(cut+3,"rotina","b",null,1.);
        PlanUse.show(a);
        assertEquals("2%",value("plan-after"));
        assertEquals("1%",value("plan-routine-after"));
        assertNull(value("plan-routine-missing"));
        assertEquals("0%", value("plan-before"));
        assertEquals("Após a leitura",value("plan-coverage"));
        assertNull(value("plan-observed"));
        assertNull(value("plan-rest"));
        assertNull(value("plan-assigned"));
        a.s.db.execSQL("UPDATE ledger SET weekly_hint=NULL");
        a.dialog.dismiss();
        PlanUse.show(a);
        assertNull(value("plan-after"));
        assertNull(value("plan-routine-after"));
        assertEquals("1 sem estimativa",value("plan-missing"));
        assertEquals("1 sem estimativa",value("plan-routine-missing"));
    }
}