package br.com.tchello.pace;

import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static br.com.tchello.pace.ActivityRows.*;
import static br.com.tchello.pace.NativeRender.*;
import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35, qualifiers="pt-rBR-w320dp-h720dp-port-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class WeeklyHintActivityTest {
    private final NativeRender fixture = new NativeRender();
    private static final long H = MIDNIGHT + 18 * 3600;
    private PaceFixture a;

    @Before public void setup() {
        fixture.controller = Robolectric.buildActivity(PaceFixture.class).setup().visible().windowFocusChanged(true);
        fixture.a = a = fixture.controller.get();
        a.go(1); settle();
        a.scope = Screen.DAY; a.day = DAY; a.hour = -1; a.group = 0;
        try (android.database.Cursor c = a.s.db.rawQuery("SELECT * FROM ledger LIMIT 0",null)) {
            if (c.getColumnIndex("weekly_hint") < 0) a.s.db.execSQL("ALTER TABLE ledger ADD COLUMN weekly_hint REAL");
        }
        a.p = new Pace();
        long reset = H + 1800;
        for (int m = 20; m <= 40; m += 5) {
            long t = H + m * 60;
            a.p.add(t, t < reset ? 49 : (m-30)/5, t < reset ? reset : reset + Pace.WEEK);
        }
    }

    @After public void close() { fixture.close(); }

    private void put(int minute, Double pp, Double hint, String actor) {
        long t = H + minute * 60;
        a.s.db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,outp,first_at,last_at,pp,actor,inp,rd,wr,reason,weekly_hint) " +
            "VALUES(?,'hour','teste',?,'chat',?,'assinatura',?,7,10,?,?,?,?,100,0,0,0,?)",
            new Object[]{H,id(0),actor.isEmpty()?"grande":"mini",actor.isEmpty()?"principal":"auxiliar",t,t,pp,actor,hint});
    }

    private View open(String amount) {
        ActivityChecks.refresh(a,WEEKLY);
        for (String tag : new String[]{"usage-total","usage-value"})
            assertEquals(amount, ((TextView)a.body.findViewWithTag(tag)).getText().toString());
        press(a.body.findViewWithTag("usage-row"));
        return a.dialog.findViewById(android.R.id.content);
    }

    private String words(View root) {
        StringBuilder text = new StringBuilder();
        collect(root, new ArrayList<>(), text);
        return text.toString();
    }

    @Test public void currentCyclePreviewAfterUpgradeShowsProvisionalShare() {
        a.metric = WEEKLY;
        put(35,null,.5,"");
        a.body.removeAllViews();
        assertTrue(ActivityRows.show(a,Screen.cycle(a.p),a.p.t+1,true));
        String preview=words(a.body);
        assertFalse(preview,preview.contains("Ainda sem estimativas"));
        assertEquals("0,5% · provisória",((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        ActivityChecks.refresh(a,WEEKLY);
        assertEquals("0,5% · provisória",((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
    }

    @Test public void onlyPredictionAfterReadingIsVisibleButNotMeasured() {
        put(41,null,.5,"child");
        a.metric = -1;
        Selection day = new Selection(a,MIDNIGHT,NOW,false);
        assertTrue(day.shares);
        assertEquals(WEEKLY,day.metric);
        ActivityChecks.refresh(a,-1);
        assertEquals("0,5% · provisória", ((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        assertTrue(Double.isNaN(day.total.pp));
        assertFalse(available(a,day.period));
        assertFalse(Selection.shortWindow(a,H,NOW).shares);
        View sheet = open("0,5% · provisória");
        assertTrue(words(sheet).contains("0,5% · provisória"));
        assertFalse(words(sheet).contains("Aguarda leitura"));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-2"));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-7"));
        assertTrue(words(sheet.findViewWithTag("session-amount")).contains("0,5% · provisória"));
        assertNull(sheet.findViewWithTag("session-gaps"));
        assertTrue(Double.isNaN(new Selection(a,MIDNIGHT,NOW,false).amount(day.hours[18])));
        a.dialog.dismiss(); settle();
        a.s.db.execSQL("UPDATE ledger SET weekly_hint=NULL");
        a.metric = -1;
        assertNotEquals(WEEKLY,new Selection(a,MIDNIGHT,NOW,false).metric);
        open("Aguarda leitura");
    }

    @Test public void mixedAcrossResetCountsMarkerOnceAndShowsOnlyRealGap() {
        put(22,.25,.25,""); put(29,null,.25,"child"); put(34,.5,null,"child"); put(36,null,null,"");
        a.metric = -1;
        assertEquals(WEEKLY,new Selection(a,MIDNIGHT,NOW,false).metric);
        View sheet = open("1% parcial · provisória");
        assertTrue(words(sheet).contains("3 de 4 intervalos"));
        assertTrue(words(sheet.findViewWithTag("session-part-0")).contains("0,8% · provisória"));
        press(sheet.findViewWithTag("session-models"));
        assertTrue(words(sheet.findViewWithTag("session-part-1")).contains("parcial · provisória"));
        press(sheet.findViewWithTag("session-gaps"));
        LinearLayout gaps = sheet.findViewWithTag("session-gap-items");
        assertEquals(1,gaps.getChildCount());
        assertTrue(words(gaps).contains("18:36"));
        press(sheet.findViewWithTag("session-more"));
        press(sheet.findViewWithTag("session-intervals"));
        LinearLayout items = sheet.findViewWithTag("session-items");
        assertTrue(words(items.getChildAt(1)).contains("0,5% · calibrada"));
        assertTrue(words(items.getChildAt(2)).contains("provisória"));
        assertTrue(words(items.getChildAt(3)).contains("provisória"));
        a.dialog.dismiss(); settle();
        a.s.db.execSQL("UPDATE ledger SET id=? WHERE actor=''",new Object[]{id(1)});
        a.s.db.execSQL("UPDATE ledger SET weekly_hint=NULL WHERE actor='child' AND pp IS NULL");
        ActivityChecks.refresh(a,WEEKLY);
        assertTrue(words(a.body).contains("0,5% parcial · calibrada"));
        a.s.db.execSQL("UPDATE ledger SET pp=NULL WHERE actor='child'");
        ActivityChecks.refresh(a,WEEKLY);
        assertTrue(words(a.body).contains("Indisponível"));
    }

    @Test public void renewalSubtotalCanExceedOneWindowWithoutChangingChartOrShortShares() {
        long reset = H + 1800;
        a.p = new Pace();
        for (long t = MIDNIGHT; t <= NOW; t += 300)
            a.p.add(t,t < H+300 ? 40 : t < reset-300 ? 99 : t < reset ? 100 : t == reset ? 0 : 60,
                    t < reset ? reset : reset+Pace.WEEK);
        put(2,55.,null,""); put(32,55.,55.,"child");
        a.metric = WEEKLY;
        Selection day = new Selection(a,MIDNIGHT,NOW,false);
        assertEquals(110.,day.amount(day.hours[18]),0.);
        assertEquals("110% · provisória",day.value(a,day.total,false));
        put(29,null,.5,""); put(34,null,null,"child");
        day = new Selection(a,MIDNIGHT,NOW,false);
        assertTrue(Double.isNaN(day.amount(day.hours[18])));
        a.hour = 18;
        View sheet = open("110,5% parcial · provisória");
        assertTrue(words(sheet).contains("110,5% parcial · provisória"));
        a.dialog.dismiss(); settle();
        new TotalsSheet(a,day.period,day.total,WEEKLY,day.shares).show(); settle();
        View totals = a.dialog.findViewById(android.R.id.content);
        assertTrue(words(totals.findViewWithTag("totals-amount")).contains("110,5% parcial · provisória"));
        a.s.db.execSQL("UPDATE ledger SET short_pp=1");
        Selection five = Selection.shortWindow(a,H,H+3600);
        assertEquals("4%",five.value(a,five.total,false));
    }
}
