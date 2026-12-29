package br.com.tchello.pace;

import android.view.View;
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
public class WeeklySegmentsTest {
    private final NativeRender fixture = new NativeRender();
    private static final long H = MIDNIGHT + 18 * 3600, R = H + 1800;
    private PaceFixture a;

    @Before public void setup() {
        fixture.controller = Robolectric.buildActivity(PaceFixture.class).setup().visible().windowFocusChanged(true);
        fixture.a = a = fixture.controller.get();
        a.go(1); settle();
        a.scope = Screen.DAY; a.day = DAY; a.hour = -1; a.group = 0; a.metric = WEEKLY;
        a.p = new Pace();
    }
    @After public void close() { fixture.close(); }

    private void put(int minute, Double pp, int root) {
        long t = H + minute * 60;
        a.s.db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,outp,first_at,last_at,pp,actor) " +
            "VALUES(?,'hour','teste',?,'chat','modelo','assinatura','principal',1,10,?,?,?,'')",
            new Object[]{t/3600*3600,id(root),t,t,pp});
    }
    private Selection day() { return new Selection(a,MIDNIGHT,NOW,false); }
    private String label(View v, String tag) { return ((TextView)v.findViewWithTag(tag)).getText().toString(); }
    private void renew() {
        for (long t = MIDNIGHT; t <= NOW; t += 300)
            a.p.add(t,t < H+300 ? 40 : t < R-300 ? 99 : t < R ? 100 : t == R ? 0 : 60,t < R ? R : R+Pace.WEEK);
    }

    @Test public void unclosedRenewalIsNotAnOutageOrAnEstimatedCharge() {
        for (long t = MIDNIGHT; t <= NOW; t += 300)
            a.p.add(t,t < H ? 40 : t < R ? 49 : t == R ? 0 : 3,t < R ? RESET : R+Pace.WEEK);
        put(2,1.,0); put(32,1.,1);
        a.hour = 18; ActivityChecks.refresh(a,WEEKLY);
        CalendarGrid grid = a.body.findViewWithTag("calendar");
        int i = (int)(DAY-grid.first);
        assertFalse(grid.partial(i));
        assertEquals(12.,grid.days[i].total,0.);
        android.graphics.Bitmap image = draw(grid);
        try {
            float x = grid.left + grid.step*(i/7+.5f), y = grid.top + grid.row*(i%7+.5f);
            float corner = .51f*(grid.step/2-a.dp(1.5f)-1.8f);
            assertEquals(a.accent,image.getPixel((int)x,(int)y));
            // An ordinary change of cycle has no corner symbol or partial outline.
            assertEquals(a.accent,image.getPixel((int)(x+corner),(int)(y-corner)));
            assertEquals(a.accent,image.getPixel((int)(x-corner),(int)(y-corner)));
        } finally { image.recycle(); }
        String spoken = grid.getStateDescription().toString();
        assertTrue(spoken,spoken.contains("pelo menos 12%"));
        View legend = a.body.findViewWithTag("calendar-legend");
        StringBuilder keys = new StringBuilder(); collect(legend,new ArrayList<>(),keys);
        assertFalse(keys.toString().contains("Parcial"));
        assertTrue(keys.toString().contains("12%"));
        // The 9% delta closes at 18:00, in the preceding hour. The two
        // filtered estimates do not replace the plan's observed 3%.
        String hour = label(a.body,"hour-reading");
        assertTrue(hour,hour.contains("18:00–19:00") && hour.contains("2%") && hour.contains("≥ 3% do plano"));
        Explore plot = ActivityChecks.graph(a);
        assertFalse(plot.describe(H-3600).contains("≥"));
        assertTrue(plot.getStateDescription().toString().contains("pelo menos 3%"));
        View period = a.body.findViewWithTag("activity-period");
        assertTrue(period.getContentDescription().toString().contains("pelo menos 12%"));
        StringBuilder words = new StringBuilder(); collect(a.body,new ArrayList<>(),words);
        assertTrue(words.toString().contains("≥ 12% do plano"));
        assertTrue(a.body.findViewWithTag("hour-reading").getContentDescription().toString().contains("pelo menos 3%"));
        assertEquals("2%",label(a.body,"usage-total"));
        press(legend);
        TextView help = a.dialog.findViewById(android.R.id.message);
        assertTrue(help.getText().toString().contains("12%"));
        String all = words + spoken + period.getContentDescription() + legend.getContentDescription() + help.getText();
        for (String retired : new String[]{"renovação", "mínimo medido", "em andamento"})
            assertFalse(retired,all.toLowerCase(java.util.Locale.ROOT).contains(retired));
    }

    @Test public void oneBalanceIsNotDailyUsageAndZeroIsNotMissing() {
        put(2,1.,0);
        ActivityChecks.refresh(a,WEEKLY);
        StringBuilder words = new StringBuilder(); collect(a.body,new ArrayList<>(),words);
        assertTrue(words.toString().contains("1 intervalo"));
        assertFalse(words.toString().contains("Sem dados por hora"));
        assertNull(a.body.findViewWithTag("activity-hours"));
        a.s.db.delete("ledger",null,null);
        a.displayTime = MIDNIGHT + 600;
        a.p.add(MIDNIGHT,37.,RESET);
        ActivityChecks.refresh(a,WEEKLY);
        View date = a.body.findViewWithTag("activity-period");
        assertTrue(date.getContentDescription().toString().contains("Saldo de 63%"));
        assertNull(a.body.findViewWithTag("activity-hours"));
        a.p.add(a.now(),37.,RESET);
        ActivityChecks.refresh(a,WEEKLY);
        String reading = a.body.findViewWithTag("activity-period").getContentDescription().toString();
        assertTrue(reading,reading.contains("0% do plano") && reading.contains("até 00:10"));
        CalendarGrid grid = a.body.findViewWithTag("calendar");
        assertTrue(grid.measured);
        assertFalse(grid.partial((int)(DAY-grid.first)));
        assertFalse(reading.contains("pelo menos"));
    }

    @Test public void dailySumMayExceedOneWindowEvenInOneRootAndHour() {
        renew(); put(2,55.,0); put(32,55.,1);
        assertEquals(120.,new Screen.Day(a.p,DAY,NOW).total,0.);
        assertEquals(110.,day().total.pp,0.);
        a.s.db.execSQL("UPDATE ledger SET id=?,actor='child',task='auxiliar'",new Object[]{id(0)});
        a.metric = -1;
        Selection auto = day();
        assertEquals(WEEKLY,auto.metric);
        assertEquals(110.,auto.amount(auto.hours[18]),0.);
        SessionUsage usage = new SessionUsage(a,auto.period,auto.total,WEEKLY);
        assertEquals(110.,usage.value(usage.models.get(0).row,WEEKLY),0.);
        assertEquals(110.,usage.value(usage.actors.get(0).row,WEEKLY),0.);
        assertEquals(55.,new Selection(a,R,NOW+1,true).total.pp,0.);
        a.s.db.execSQL("UPDATE ledger SET short_pp=55");
        assertFalse(Selection.shortWindow(a,H,H+3600).shares);
        a.hour = 18; ActivityChecks.refresh(a,WEEKLY);
        assertEquals("110%",label(a.body,"usage-total"));
        assertEquals("110%",label(a.body,"usage-value"));
        press(a.body.findViewWithTag("usage-row"));
        View sheet = a.dialog.findViewById(android.R.id.content);
        assertEquals("110%",label(sheet,"session-amount"));
        assertNull(sheet.findViewWithTag("session-gaps"));
        a.dialog.dismiss(); settle();
        put(35,null,0);
        a.metric = -1;
        assertNotEquals(WEEKLY,day().metric);
        a.metric = WEEKLY;
        Selection missing = day();
        assertTrue(Double.isNaN(missing.amount(missing.total)));
        assertEquals("110% parcial",missing.value(a,missing.total,false));
        ActivityChecks.refresh(a,WEEKLY);
        press(a.body.findViewWithTag("usage-row"));
        assertEquals("110% parcial",label(a.dialog.findViewById(android.R.id.content),"session-amount"));
    }

    @Test public void noBorrowingBetweenCyclesOrFromAResetWithoutANewDeadline() {
        renew(); put(2,55.,0); put(3,10.,1); put(32,45.,0);
        // 110 fits the day's 120 but not the first cycle's 60.
        Selection over = day();
        assertTrue(Double.isNaN(over.total.pp));
        assertFalse(over.total.getPartialShare());
        a.p = new Pace();
        a.p.add(H,0,RESET); a.p.add(H+300,75,RESET);
        a.p.add(R,0,RESET); a.p.add(R+300,60,RESET);
        assertFalse(day().shares);
        a.p = new Pace(); a.p.add(H,0,RESET); a.p.add(H+300,100,RESET);
        a.s.db.execSQL("UPDATE ledger SET first_at=?,last_at=?",new Object[]{H+60,H+60});
        assertFalse(day().shares);
    }

    @Test public void budgetsIncludeOtherDatesAndARenewalCanPrecedeAGap() {
        a.p.add(MIDNIGHT-300,0,R);
        for (long t = MIDNIGHT; t <= R; t += 300)
            a.p.add(t,t < H ? 40 : t < R ? 100 : 0,t < R ? R : R+Pace.WEEK);
        a.p.add(R+1800,0,R+Pace.WEEK); a.p.add(R+2100,60,R+Pace.WEEK);
        put(0,55.,0); put(62,55.,0);
        Selection prior = day();
        assertEquals(110.,prior.total.pp,0.);
        put(1,50.,1);
        a.s.db.execSQL("UPDATE ledger SET k='rotina',t=?,first_at=?,last_at=? WHERE id=?",
            new Object[]{MIDNIGHT-3600,MIDNIGHT-60,MIDNIGHT-60,id(1)});
        assertFalse(day().shares);
        assertFalse(new SessionUsage(a,prior.period,prior.total,WEEKLY).share);
    }

    @Test public void historicalGapDoesNotEraseOtherSegmentsOrAddTheUnobservedJump() {
        for (long t = MIDNIGHT; t <= NOW; t += 300) {
            if (t > H+300 && t < H+2100) continue;
            a.p.add(t,t < H+300 ? 0 : t < H+2100 ? 1 : t < H+2400 ? 20 : 21,RESET);
        }
        a.p.add(NOW+300,0,RESET+Pace.DAY);
        a.displayTime = a.p.t;
        put(2,.5,0); put(37,.5,0);
        ActivityChecks.refresh(a,WEEKLY);
        StringBuilder words = new StringBuilder(); collect(a.body,new ArrayList<>(),words);
        assertTrue(words.toString().contains("Sem leituras: 18:05–18:35"));
        CalendarGrid grid = a.body.findViewWithTag("calendar");
        assertTrue(grid.partial((int)(DAY-grid.first)));
        assertTrue(grid.getStateDescription().toString().contains("18:05–18:35"));
        assertTrue(words.toString().contains("Parcial"));
        press(a.body.findViewWithTag("calendar-legend"));
        TextView legend = a.dialog.findViewById(android.R.id.message);
        assertTrue(legend.getText().toString().contains("23 de 24 h completas"));
        a.dialog.dismiss(); settle();
        assertEquals(2.,new Screen.Day(a.p,DAY,NOW).total,0.);
        assertTrue(Double.isNaN(a.p.span(H,H+2400)));
        assertEquals("1%",label(a.body,"usage-total"));
        put(15,.75,0); // No support inside the gap, even with a numeric value.
        ActivityChecks.refresh(a,WEEKLY);
        assertEquals("1% parcial",label(a.body,"usage-value"));
        press(a.body.findViewWithTag("usage-row"));
        View sheet = a.dialog.findViewById(android.R.id.content);
        assertEquals("1% parcial",label(sheet,"session-amount"));
        press(sheet.findViewWithTag("session-gaps"));
        words.setLength(0); collect(sheet.findViewWithTag("session-gap-items"),new ArrayList<>(),words);
        assertTrue(words.toString().contains("18:15"));
        assertFalse(words.toString().contains("0,8%"));
    }
}
