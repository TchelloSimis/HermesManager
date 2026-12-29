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
public class WeeklyCoverageTest {
    private final NativeRender fixture = new NativeRender();
    private static final long H = MIDNIGHT + 18 * 3600;
    private PaceFixture a;

    @Before public void setup() {
        fixture.controller = Robolectric.buildActivity(PaceFixture.class).setup().visible().windowFocusChanged(true);
        fixture.a = a = fixture.controller.get();
        a.go(1); settle();
        a.scope = Screen.DAY; a.day = DAY; a.hour = -1; a.group = 0;
        a.p = new Pace();
        long reset = H + 1800;
        for (int m = 20; m <= 40; m += 5) {
            long t = H + m * 60;
            a.p.add(t, t < reset ? 49 : (m-30)/5, t < reset ? reset : reset + Pace.WEEK);
        }
    }

    @After public void close() { fixture.close(); }

    private void put(int minute, Double pp, String actor) {
        long t = H + minute * 60;
        a.s.db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,outp,first_at,last_at,pp,actor) " +
            "VALUES(?,'hour','teste',?,'chat',?,'assinatura',?,7,10,?,?,?,?)",
            new Object[]{H,id(0),actor.isEmpty()?"grande":"mini",actor.isEmpty()?"principal":"auxiliar",t,t,pp,actor});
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

    @Test public void gapsRemainReachableWithPendingWork() {
        put(22,.25,""); put(29,null,"child"); put(34,0.,"");
        put(40,null,""); put(41,null,"child");
        a.metric = -1;
        Selection auto = new Selection(a,MIDNIGHT,NOW,false);
        assertNotEquals(WEEKLY,auto.metric);
        assertTrue(Double.isNaN(auto.total.pp));
        String partial = weekly(a,.25) + " parcial";
        View sheet = open(partial);
        Selection weekly = new Selection(a,MIDNIGHT,NOW,false);
        assertTrue(Double.isNaN(weekly.amount(weekly.hours[18])));
        assertEquals(partial,weekly.value(a,weekly.hours[18],false));
        String coverage = "2 de 5 intervalos · 1 pendente";
        assertTrue(words(a.body).contains(coverage));
        assertTrue(words(sheet),words(sheet).contains(coverage));
        assertTrue(sheet.findViewWithTag("session-metric").getContentDescription().toString().contains(coverage));
        press(sheet.findViewWithTag("session-part-0"));
        assertTrue(words(sheet.findViewWithTag("session-breakdown-0")).contains("2 de 3 intervalos"));
        press(sheet.findViewWithTag("session-models"));
        press(sheet.findViewWithTag("session-part-1"));
        assertTrue(words(sheet.findViewWithTag("session-breakdown-1")).contains("0 de 2 intervalos · 1 pendente"));
        press(sheet.findViewWithTag("session-gaps"));
        LinearLayout gaps = sheet.findViewWithTag("session-gap-items");
        assertEquals(2,gaps.getChildCount());
        String atCut = words(gaps.getChildAt(0)), atReset = words(gaps.getChildAt(1));
        assertTrue(atCut,atCut.contains("18:40") && atCut.contains("Sem estimativa") && !atCut.contains("renovação"));
        assertTrue(atReset,atReset.contains("18:29") && atReset.contains("renovação") && atReset.contains("Subagente 1 · mini"));
        press(gaps.getChildAt(1));
        assertTrue(words(gaps).contains("Chamadas: 7"));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-2"));
        assertNull(sheet.findViewWithTag("session-gaps"));
        assertFalse(words(sheet).contains(coverage));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-7"));
        press(sheet.findViewWithTag("session-more"));
        press(sheet.findViewWithTag("session-intervals"));
        LinearLayout items = sheet.findViewWithTag("session-items");
        assertEquals(5,items.getChildCount());
        assertTrue(words(items.getChildAt(0)).contains("Aguarda leitura"));
        assertEquals(WEEKLY,a.metric);
    }

    @Test public void pendingWorkCannotBlankTheWholeModelOrRoutine() {
        put(41,null,"");
        ActivityChecks.refresh(a,WEEKLY);
        View pending = open("Aguarda leitura");
        assertEquals("Aguarda leitura\n", words(pending.findViewWithTag("session-amount")));
        assertFalse(words(pending).contains("Indisponível"));
        assertNull(pending.findViewWithTag("session-gaps"));
        a.dialog.dismiss(); settle();
        put(34,.5,"");
        a.s.db.execSQL("UPDATE ledger SET k='rotina'");
        for (int group : new int[]{3,2}) {
            a.group=group;
            View sheet=open("0,5% até 18:40");
            assertEquals("0,5% até 18:40",((TextView)sheet.findViewWithTag("session-amount")).getText().toString());
            assertNull(sheet.findViewWithTag("session-gaps"));
            a.dialog.dismiss(); settle();
            press(find(a.body,"Totais do período"));
            View totals = a.dialog.findViewById(android.R.id.content);
            assertEquals("0,5%\n",words(totals.findViewWithTag("totals-amount")));
            String spoken = totals.findViewWithTag("totals-metric").getContentDescription().toString();
            assertTrue(spoken,spoken.contains("até 18:40"));
            assertTrue(words(totals).contains("até 18:40"));
            a.dialog.dismiss(); settle();
        }
        a.group=3; put(37,null,"");
        View sheet=open("0,5% parcial");
        press(sheet.findViewWithTag("session-gaps"));
        assertTrue(words(sheet.findViewWithTag("session-gap-items")).contains("18:37"));
        assertTrue(Double.isNaN(new Selection(a,MIDNIGHT,NOW,false).total.pp));
    }

    @Test public void aForecastBreakIsNotAlwaysAnAttributionGap() {
        put(29,0.5,"");
        for (String example : new String[]{"cap", "short", "long", "correction"}) {
            a.p = new Pace();
            long reset = H + Pace.DAY;
            a.p.add(H+300, 98, reset);
            if (example.equals("cap")) {
                a.p.add(H+600, 100, reset);
                a.p.add(H+900, 100, reset);
                a.p.add(H+1200, 0, reset + Pace.WEEK);
            } else {
                a.p.add(H+1500, example.equals("correction") ? 97 : 99, reset);
                if (example.equals("long")) a.p.add(H+3300, 99, reset);
            }
            // The chosen day is no longer in the current cycle.
            a.p.add(H+Pace.DAY, 0, H+Pace.DAY+Pace.WEEK);
            Selection chosen = new Selection(a, MIDNIGHT, MIDNIGHT+Pace.DAY, false);
            assertEquals(example, example.equals("cap") || example.equals("short"), chosen.shares);
            assertTrue(Double.isNaN(a.p.span(H+300,H+1500)));
        }
    }

    @Test public void noShareThenZeroPendingAndComplete() {
        put(40,null,""); put(41,null,"child");
        View sheet = open("—");
        assertTrue(words(sheet).contains("Indisponível"));
        press(sheet.findViewWithTag("session-gaps"));
        assertTrue(words(sheet.findViewWithTag("session-gap-items")).contains("18:40"));
        a.dialog.dismiss(); settle();
        a.s.db.execSQL("UPDATE ledger SET pp=0 WHERE actor=''");
        sheet = open(weekly(a,0)+" até 18:40");
        assertNull(sheet.findViewWithTag("session-gaps"));
        a.dialog.dismiss(); settle();
        a.p.add(H+2700,3,a.p.reset);
        a.s.db.execSQL("UPDATE ledger SET pp=0");
        sheet = open(weekly(a,0));
        assertNull(sheet.findViewWithTag("session-gaps"));
        assertFalse(words(sheet).contains("intervalos"));
    }

    @Test public void aCorrectionIsNotARenewalAndAnotherProviderIsNotPending() {
        put(29,null,""); put(41,null,"child");
        a.s.db.execSQL("UPDATE ledger SET origin='outro provedor' WHERE actor='child'");
        a.p = new Pace();
        a.p.add(H+1500,49,RESET);
        a.p.add(H+1800,0,RESET);
        View sheet = open("—");
        press(sheet.findViewWithTag("session-gaps"));
        String text = words(sheet.findViewWithTag("session-gap-items"));
        assertTrue(text,text.contains("18:29") && text.contains("18:41") && text.contains("Outro provedor"));
        assertFalse(text.contains("renovação") || text.contains("Aguarda leitura"));
    }
}
