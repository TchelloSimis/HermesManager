package br.com.tchello.pace;

import android.view.View;
import android.view.ViewGroup;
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

    private static void checkLabels(View view) {
        String text = view.getContentDescription() + " " + view.getStateDescription() + " " +
                (view instanceof TextView ? ((TextView)view).getText() : "");
        assertFalse(text, text.contains("provisória") || text.contains("calibrada"));
        if (view instanceof ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++) checkLabels(group.getChildAt(i));
    }

    @Test public void dailyResetAndRowsStayReadableTogether() throws Exception {
        a.p = new Pace();
        a.displayTime = MIDNIGHT+22*3600;
        long reset = H+1800;
        for (long t=MIDNIGHT-300; t<=a.displayTime; t+=300) {
            double used = t < reset ? (t < H ? 82 : 88) : t < reset+900 ? 0 : 4;
            a.p.add(t, used, t<reset ? reset+86400 : reset+Pace.WEEK);
        }
        String[] titles={"Planejar uma trilha no litoral", "Organizar as fotografias do laboratório",
            "Comparar os horários dos trens", "Oficina de escrita", "Lista de compras",
            "Revisar o diário de campo", "Preparar a aula de sexta", "Pesquisar a história da cidade",
            "Conferir despesas de viagem", "Verificar a inscrição no curso"};
        for (int i=0; i<titles.length; i++) {
            long t=H+3600+i*300;
            a.s.pref.edit().putString(key("teste",id(i)),titles[i]).apply();
            a.s.db.execSQL("INSERT INTO ledger(t,span,a,id,k,model,origin,task,calls,outp,first_at,last_at,pp,inp,rd,wr,reason,weekly_hint) "+
                    "VALUES(?,'hour','teste',?,'chat','mini','assinatura','principal',1,5,?,?,NULL,20,0,0,0,?)",
                    new Object[]{H+3600,id(i),t,t,(10-i)*.05});
        }
        ActivityChecks.refresh(a,WEEKLY);
        String text=words(a.body);
        assertTrue(text,text.contains("≥ 10%") && text.contains("22:00"));
        assertFalse(text,text.contains("Mínimo medido") || text.contains("Em andamento") || text.contains("Renovação"));
        for(String title:titles) assertTrue(text,text.contains(title));
        checkLabels(a.body);
        fixture.profile="320hint";
        fixture.write(a.dock,"day");
        a.scroll.scrollTo(0,a.body.getHeight());settle();
        View totals=find(a.body,"Totais do período");assertNotNull(totals);fixture.exposed(totals);
        fixture.write(a.dock,"ranking");
    }

    @Test public void tinyShareLeavesSpaceForTheFullTitleAndStaysInspectable() {
        put(35,null,.0000001,"");
        String title = "Revisar as tabelas de despesas do segundo trimestre";
        a.s.pref.edit().putString(key("teste",id(0)),title).apply();
        ActivityChecks.refresh(a,WEEKLY);
        View row = a.body.findViewWithTag("usage-row");
        TextView name = row.findViewWithTag("usage-title"), amount = row.findViewWithTag("usage-value");
        assertEquals(title,name.getText().toString());
        assertEquals("<0,1%",amount.getText().toString());
        assertEquals(1,amount.getLineCount());
        assertTrue(name.getWidth() >= row.getWidth() * .70);
        assertTrue(name.getRight() + a.dp(12) <= amount.getLeft());
        for (int i=0; i<name.getLineCount(); i++) assertEquals(0,name.getLayout().getEllipsisCount(i));
        assertTrue(amount.getContentDescription().toString().contains("Uso semanal estimado"));
        checkLabels(a.body);
        press(a.body.findViewWithTag("usage-metric"));
        View menu = a.dialog.findViewById(android.R.id.content);
        View chosen = menu.findViewWithTag("usage-option-7");
        assertTrue(chosen.isSelected());
        assertEquals("Uso semanal estimado\n<0,1%\n",words(chosen));
        checkLabels(menu);
        press(chosen);
        press(a.body.findViewWithTag("usage-row"));
        View sheet = a.dialog.findViewById(android.R.id.content);
        assertEquals("<0,1%\n",words(sheet.findViewWithTag("session-amount")));
        press(sheet.findViewWithTag("session-metric"));
        checkLabels(sheet);
    }

    @Test public void currentCyclePreviewAndDayShowTheSameShare() {
        a.metric = WEEKLY;
        put(35,null,.5,"");
        a.body.removeAllViews();
        assertTrue(ActivityRows.show(a,Screen.cycle(a.p),a.p.t+1,true));
        String preview=words(a.body);
        assertFalse(preview,preview.contains("Ainda sem estimativas"));
        assertEquals("0,5%",((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
        ActivityChecks.refresh(a,WEEKLY);
        assertEquals("0,5%",((TextView)a.body.findViewWithTag("usage-value")).getText().toString());
    }

    @Test public void onlyPredictionAfterReadingIsVisibleButNotMeasured() {
        put(41,null,.5,"child");
        a.metric = -1;
        Selection day = new Selection(a,MIDNIGHT,NOW,false);
        assertTrue(day.shares);
        assertEquals(WEEKLY,day.metric);
        ActivityChecks.refresh(a,-1);
        assertEquals("0,5%", ((TextView)a.body.findViewWithTag("usage-total")).getText().toString());
        assertTrue(Double.isNaN(day.total.pp));
        assertFalse(available(a,day.period));
        assertFalse(Selection.shortWindow(a,H,NOW).shares);
        View sheet = open("0,5%");
        assertTrue(words(sheet).contains("0,5%"));
        assertFalse(words(sheet).contains("Aguarda leitura"));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-2"));
        press(sheet.findViewWithTag("session-metric"));
        press(sheet.findViewWithTag("session-metric-7"));
        assertTrue(words(sheet.findViewWithTag("session-amount")).contains("0,5%"));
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
        View sheet = open("1% parcial");
        assertTrue(words(sheet).contains("3 de 4 intervalos"));
        assertTrue(words(sheet.findViewWithTag("session-part-0")).contains("0,8%"));
        press(sheet.findViewWithTag("session-models"));
        assertTrue(words(sheet.findViewWithTag("session-part-1")).contains("parcial"));
        press(sheet.findViewWithTag("session-gaps"));
        LinearLayout gaps = sheet.findViewWithTag("session-gap-items");
        assertEquals(1,gaps.getChildCount());
        assertTrue(words(gaps).contains("18:36"));
        press(sheet.findViewWithTag("session-more"));
        press(sheet.findViewWithTag("session-intervals"));
        LinearLayout items = sheet.findViewWithTag("session-items");
        assertTrue(words(items.getChildAt(1)).contains("0,5%"));
        for (int i : new int[]{2,3}) {
            View interval = items.getChildAt(i);
            assertTrue(words(interval).contains(weekly(a,.25)));
            assertFalse(words(interval).contains("uso semanal estimado"));
            press(interval);
            String expanded = words(interval);
            assertEquals(expanded.indexOf("%"),expanded.lastIndexOf("%"));
            assertTrue(expanded.contains("Chamadas: 7"));
        }
        checkLabels(sheet);
        a.dialog.dismiss(); settle();
        a.s.db.execSQL("UPDATE ledger SET id=? WHERE actor=''",new Object[]{id(1)});
        a.s.db.execSQL("UPDATE ledger SET weekly_hint=NULL WHERE actor='child' AND pp IS NULL");
        ActivityChecks.refresh(a,WEEKLY);
        assertTrue(words(a.body).contains("0,5% parcial"));
        a.s.db.execSQL("UPDATE ledger SET pp=NULL WHERE actor='child'");
        ActivityChecks.refresh(a,WEEKLY);
        ArrayList<View> rows = new ArrayList<>();
        collect(a.body,rows,new StringBuilder());
        assertEquals(2,rows.size());
        TextView missing = rows.get(1).findViewWithTag("usage-value");
        assertEquals("—",missing.getText().toString());
        assertEquals("Sem dados · Uso semanal estimado",missing.getContentDescription());
        checkLabels(a.body);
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
        assertEquals("110%",day.value(a,day.total,false));
        put(29,null,.5,""); put(34,null,null,"child");
        day = new Selection(a,MIDNIGHT,NOW,false);
        assertTrue(Double.isNaN(day.amount(day.hours[18])));
        a.hour = 18;
        View sheet = open("110,5% parcial");
        assertTrue(words(sheet).contains("110,5% parcial"));
        a.dialog.dismiss(); settle();
        new TotalsSheet(a,day.period,day.total,WEEKLY,day.shares).show(); settle();
        View totals = a.dialog.findViewById(android.R.id.content);
        assertEquals("110,5%\n",words(totals.findViewWithTag("totals-amount")));
        assertTrue(words(totals).contains("3 de 4 intervalos"));
        assertTrue(totals.findViewWithTag("totals-metric").getContentDescription().toString().contains("3 de 4 intervalos"));
        assertFalse(words(totals).contains("Estimativa completa indisponível"));
        press(totals.findViewWithTag("totals-metric"));
        checkLabels(totals);
        a.s.db.execSQL("UPDATE ledger SET short_pp=1");
        Selection five = Selection.shortWindow(a,H,H+3600);
        assertEquals("4%",five.value(a,five.total,false));
    }
}
