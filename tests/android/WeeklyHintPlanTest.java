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

    private View sheet() { return a.dialog.findViewById(android.R.id.content); }

    private String value(String tag) {
        TextView label = sheet().findViewWithTag(tag);
        return label == null ? null : label.getText().toString();
    }

    private void expand() {
        View toggle = sheet().findViewWithTag("plan-split");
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
        assertEquals("3,5%",value("plan-assigned"));
        assertEquals("4%",value("plan-routines"));
        assertEquals("7,5%",value("plan-total"));
        assertEquals("3%",value("plan-strict"));
        assertEquals("7%",value("plan-rest"));
        assertNull(sheet().findViewWithTag("plan-bar"));
        String text = PlanUseChecks.words(sheet());
        assertTrue(text,text.contains("Estimativas parciais"));
        assertTrue(text,text.contains("Incluem atividade após a última leitura."));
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
        assertEquals("3,8%",value("plan-assigned"));
    }

    @Test public void partialEstimatesUseUnroundedComponentsAcrossAllPages() {
        a.p.add(cut-300,20,cut+3600);
        a.p.add(cut,24,cut+3600);
        add(cut-20,"chat","a",2.,null);
        add(cut-15,"chat","a",1.,1.);
        add(cut-10,"chat","a",null,.5);
        add(cut-5,"chat","a",null,null);
        add(cut+1,"chat","a",null,.25);
        for (int i=0;i<ActivityRows.PER_PAGE;i++) add(cut,"chat","b"+i,null,1.98/ActivityRows.PER_PAGE);
        add(cut,"rotina","r",.34,null);
        add(cut+1,"rotina","r",null,null);
        PlanUse.show(a);
        assertEquals("3,8%",value("plan-estimate"));
        assertEquals("Parcial",value("plan-coverage"));
        assertEquals("5,7%",value("plan-assigned")); // 3.75 + 1.98
        assertEquals("0,3%",value("plan-routines"));
        assertNotNull(value("plan-routine-coverage"));
        assertEquals("6,1%",value("plan-total")); // 5.73 + .34, not 5.7 + .3
        assertEquals("4%",value("plan-observed"));
        assertEquals("3,7%",value("plan-rest"));
        assertFalse(PlanUseChecks.words(sheet()).contains("Estimativas acima do uso medido"));
        NativeRender.press(sheet().findViewWithTag("plan-more"));
        assertEquals("5,7%",value("plan-assigned"));
        assertNull(sheet().findViewWithTag("plan-more"));
    }

    @Test public void knownPartSurvivesWithoutAnyConfidenceMarker() {
        a.p.add(cut-300,20,cut+3600);
        a.p.add(cut,30,cut+3600);
        add(cut-50,"chat","a",3.,null);
        add(cut,"chat","a",null,null);
        add(cut-30,"rotina","r",2.,null);
        a.s.pref.edit().putString(ActivityRows.key("teste","a"),"Caderno").apply();
        for (int i=0;i<3;i++) {
            if (i==1) add(cut+1,"chat","a",null,null);
            if (i==2) a.s.db.execSQL("UPDATE ledger SET weekly_hint=pp WHERE id='a'");
            PlanUse.show(a);
            assertEquals("3%",value("plan-assigned"));
            assertEquals("3%",value("plan-share"));
            assertEquals("5%",value("plan-total"));
            assertEquals("Parcial",value("plan-coverage"));
            assertEquals("2%",value("plan-strict"));
            assertEquals("8%",value("plan-rest"));
            assertNull(sheet().findViewWithTag("plan-bar"));
            assertNull(value("plan-after"));
            String text=PlanUseChecks.words(sheet());
            assertTrue(text.contains("Caderno"));
            assertEquals(text.indexOf("Caderno"),text.lastIndexOf("Caderno"));
            a.dialog.dismiss();
        }
        a.s.db.execSQL("UPDATE ledger SET pp=0,weekly_hint=NULL WHERE pp=3");
        PlanUse.show(a);
        assertEquals("0%",value("plan-assigned"));
        assertEquals("Parcial",value("plan-coverage"));
        a.dialog.dismiss();
        a.s.db.execSQL("UPDATE ledger SET pp=NULL WHERE id='a'");
        PlanUse.show(a);
        assertNull(value("plan-assigned"));
        assertEquals("1 sem estimativa",value("plan-missing"));
        assertFalse(PlanUseChecks.words(sheet()).contains("Caderno"));
    }

    @Test public void legacyColumnsDoNotHideKnownWorkOrBecomeAShortFallback() {
        a.p.add(cut-300,0,cut+3600);
        a.p.add(cut,10,cut+3600);
        a.five=FiveHour.predict(java.util.List.of(
            new long[]{cut-300,Double.doubleToLongBits(0.),cut+3600},
            new long[]{cut,Double.doubleToLongBits(8.),cut+3600}),NOW,null);
        add(cut-10,"chat","a",3.,null);
        add(cut,"chat","a",null,null);
        a.s.db.execSQL("ALTER TABLE ledger DROP COLUMN weekly_hint");
        a.s.db.execSQL("ALTER TABLE ledger DROP COLUMN short_pp");
        PlanUse.show(a);
        assertEquals("3%",value("plan-assigned"));
        assertEquals("Parcial",value("plan-coverage"));
        assertNull(value("plan-rest"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertEquals("8%",value("plan-observed"));
        assertNull(value("plan-assigned"));
        assertNull(value("plan-share"));
        assertEquals("1 sem estimativa",value("plan-missing"));
    }

    @Test public void straddlingPredictionIsNeitherEarnedNorEntirelyAfterTheReading() {
        a.p.add(cut-300,0,cut+3600);
        a.p.add(cut,10,cut+3600);
        add(cut,"chat","a",3.,null);
        add(cut+10,"chat","a",null,4.);
        a.s.db.execSQL("UPDATE ledger SET t=?,first_at=? WHERE pp IS NULL",new Object[]{cut-10,cut-10});
        PlanUse.show(a);
        assertEquals("3%",value("plan-assigned"));
        assertEquals("7%",value("plan-rest"));
        assertEquals("Parcial",value("plan-coverage"));
        assertNull(sheet().findViewWithTag("plan-split"));
        assertFalse(PlanUseChecks.words(sheet()).contains("Incluem atividade após"));
    }

    @Test public void partialShortShareNeverBorrowsWeeklyOrCrossesEitherEdge() {
        long base=cut-300, reset=cut+3600;
        a.p.add(base-300,40,reset-1);
        a.p.add(base,0,reset);
        a.p.add(cut,20,reset);
        a.five=FiveHour.predict(java.util.List.of(
            new long[]{base-300,Double.doubleToLongBits(80.),reset-1},
            new long[]{base,Double.doubleToLongBits(0.),reset},
            new long[]{cut,Double.doubleToLongBits(8.),reset}),NOW,null);
        add(base-10,"chat","a",6.,6.);
        add(base,"chat","a",7.,7.);
        add(cut-80,"chat","a",9.,9.);
        add(cut-60,"chat","a",null,2.);
        add(cut-50,"chat","a",null,null);
        add(cut-40,"chat","a",null,null);
        add(cut,"rotina","r",1.,null);
        add(cut+5,"chat","a",null,1.);
        add(cut+6,"chat","a",null,null);
        // Seed out-of-window and foreign amounts directly to exercise the
        // reader's own guards independently of SyncImage's validation.
        a.s.db.execSQL("UPDATE ledger SET short_pp=4 WHERE first_at IN (?,?)",new Object[]{base-10,base});
        a.s.db.execSQL("UPDATE ledger SET last_at=? WHERE first_at=?",new Object[]{base+1,base});
        a.s.db.execSQL("UPDATE ledger SET t=?,first_at=?,short_pp=4,pp=5 WHERE last_at=?",new Object[]{cut-1,cut-1,cut+6});
        a.s.db.execSQL("UPDATE ledger SET short_pp=1.5 WHERE pp=9");
        a.s.db.execSQL("UPDATE ledger SET short_pp=.5 WHERE k='rotina'");
        a.s.db.execSQL("UPDATE ledger SET origin='outro provedor',pp=5,short_pp=4 WHERE first_at=?",new Object[]{cut-40});
        PlanUse.show(a);
        assertEquals("12%",value("plan-assigned"));
        assertEquals("1%",value("plan-strict"));
        assertEquals("19%",value("plan-rest"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertEquals("8%",value("plan-observed"));
        assertEquals("1,5%",value("plan-assigned"));
        assertEquals("Parcial",value("plan-coverage"));
        assertEquals("0,5%",value("plan-strict"));
        assertEquals("7,5%",value("plan-rest"));
        assertEquals("2%",value("plan-total"));
        assertNull(value("plan-after"));
        assertNull(value("plan-pending"));
        assertNull(sheet().findViewWithTag("plan-bar"));
        NativeRender.press(sheet().findViewWithTag("plan-week"));
        assertEquals("12%",value("plan-assigned"));
    }

    @Test public void cappedPollsAreNotMissingPolls() {
        long reset=cut+3600;
        a.p.add(cut-600,98,reset);
        a.p.add(cut-300,100,reset);
        a.p.add(cut,100,reset);
        a.five=FiveHour.predict(java.util.List.of(
            new long[]{cut-600,Double.doubleToLongBits(98.),reset},
            new long[]{cut-300,Double.doubleToLongBits(100.),reset},
            new long[]{cut,Double.doubleToLongBits(100.),reset}),NOW,null);
        add(cut-500,"chat","a",1.,null);
        assertTrue(Double.isNaN(a.p.span(cut-600,cut)));
        assertTrue(a.five.gaps.contains(cut));
        PlanUse.show(a);
        assertEquals("2%",value("plan-observed"));
        assertNull(value("plan-gap"));
        assertNull(value("plan-rest"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertEquals("2%",value("plan-observed"));
        assertNull(value("plan-gap"));
        a.dialog.dismiss();

        // The same capped plateau must still report a genuine loss of samples.
        a.displayTime=cut+1200;
        a.p.add(cut+1200,100,reset);
        a.five=FiveHour.predict(java.util.List.of(
            new long[]{cut,Double.doubleToLongBits(100.),reset},
            new long[]{cut+1200,Double.doubleToLongBits(100.),reset}),a.now(),null);
        PlanUse.show(a);
        assertNotNull(value("plan-gap"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertNotNull(value("plan-gap"));
    }

    @Test public void correctionAloneShowsLatestReadingWithoutInventingAGap() {
        long reset=cut+3600;
        a.p.add(cut-600,20,reset);
        a.p.add(cut-300,19,reset);
        a.p.add(cut,23,reset);
        a.five=FiveHour.predict(java.util.List.of(
            new long[]{cut-600,Double.doubleToLongBits(12.),reset},
            new long[]{cut-300,Double.doubleToLongBits(11.),reset},
            new long[]{cut,Double.doubleToLongBits(18.),reset}),NOW,null);
        PlanUse.show(a);
        assertEquals("23%",value("plan-latest"));
        assertNull(value("plan-gap"));
        assertNull(value("plan-observed"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertEquals("18%",value("plan-latest"));
        assertNull(value("plan-gap"));
        assertNull(value("plan-observed"));
    }

    @Test public void sameCycleEndpointsMeasureChangeNotContinuity() {
        long start = cut-2400, reset = cut+3600;
        a.p.add(start-300,5,reset-1);
        a.p.add(start,20,reset);
        a.p.add(start+300,21,reset);
        a.p.add(cut,30,reset);
        add(start-10,"chat","old",null,11.);
        add(cut,"chat","a",null,2.);
        a.five = FiveHour.predict(java.util.List.of(
            new long[]{start,Double.doubleToLongBits(12.),reset},
            new long[]{cut,Double.doubleToLongBits(18.),reset}),NOW,null);
        PlanUse.show(a);
        assertEquals("10%",value("plan-observed"));
        assertEquals("20%",value("plan-before"));
        assertEquals("30%",value("plan-latest"));
        assertEquals("2%",value("plan-assigned"));
        assertNotNull(value("plan-gap"));
        assertTrue(Double.isNaN(a.p.span(start,cut)));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertEquals("6%",value("plan-observed"));
        assertEquals("18%",value("plan-latest"));
        assertNotNull(value("plan-gap"));
        assertTrue(a.five.gaps.contains(cut));
        assertNull(value("plan-assigned"));
        a.dialog.dismiss();

        // A small downward correction inside the window isn't just a missed poll.
        a.p.add(cut+10,29,reset);
        a.p.add(cut+20,33,reset);
        a.five = FiveHour.predict(java.util.List.of(
            new long[]{start,Double.doubleToLongBits(12.),reset},
            new long[]{start+300,Double.doubleToLongBits(11.),reset},
            new long[]{cut,Double.doubleToLongBits(18.),reset}),NOW,null);
        PlanUse.show(a);
        assertNull(value("plan-observed"));
        assertEquals("33%",value("plan-latest"));
        assertTrue(PlanUseChecks.words(sheet()).contains("Leituras não comparáveis"));
        assertNull(value("plan-rest"));
        NativeRender.press(sheet().findViewWithTag("plan-short"));
        assertNull(value("plan-observed"));
        assertEquals("18%",value("plan-latest"));
        assertNull(value("plan-rest"));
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
        assertEquals("2%",value("plan-assigned"));
        assertEquals("1%",value("plan-routines"));
        assertEquals("3%",value("plan-total"));
        a.s.db.execSQL("UPDATE ledger SET weekly_hint=NULL");
        a.dialog.dismiss();
        PlanUse.show(a);
        assertNull(value("plan-after"));
        assertNull(value("plan-routine-after"));
        assertNull(value("plan-assigned"));
        assertNull(value("plan-routines"));
        assertNull(value("plan-total"));
        assertEquals("1 sem estimativa",value("plan-missing"));
        assertEquals("1 sem estimativa",value("plan-routine-missing"));
    }
}