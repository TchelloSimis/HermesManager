package br.com.tchello.pace;

import android.view.View;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import static br.com.tchello.pace.NativeRender.*;
import static br.com.tchello.pace.PaceFixture.NOW;
import static org.junit.Assert.*;

/** Synthetic window data. Does not make model, service or provider calls. */
public final class FivePanelChecks {
    static long[] sample(long t, double used, long reset) {
        return new long[]{t, Double.doubleToLongBits(used), reset};
    }
    static String words(View v) {
        StringBuilder text=new StringBuilder();collect(v,new ArrayList<>(),text);return text.toString();
    }
    static void touch(View view,int action,float x) {
        MotionEvent e=MotionEvent.obtain(0,1,action,x,view.getHeight()/2f,0);
        try { assertTrue(view.dispatchTouchEvent(e)); } finally {e.recycle();}
    }
    static void limitsAtTop(NativeRender n) {
        PaceFixture a=n.a;
        assertEquals(0,a.scroll.getScrollY());
        for(String tag:new String[]{"five-limit","week-limit"}) {
            View tile=a.body.findViewWithTag(tag);
            assertNotNull(tag,tile);assertTrue(tag,tile.isShown());
            assertTrue(tag+" height="+tile.getHeight(),tile.getHeight()>a.dp(95));
            n.exposed(tile);
            assertFalse(words(tile).contains("✓"));
            android.graphics.Bitmap pixels=draw(tile);
            assertEquals(tag,tile.isSelected()?a.soft:a.panel,pixels.getPixel(tile.getWidth()/2,a.dp(4)));
            pixels.recycle();
        }
    }
    private static void checkPending(PaceFixture a) throws Exception {
        PredictionStatus.Companion.show(a);
        View sheet=a.dialog.findViewById(android.R.id.content);
        try {
            long until=System.nanoTime()+5_000_000_000L;
            while(sheet.findViewWithTag("prediction-ready")==null && System.nanoTime()<until){Thread.sleep(10);settle();}
            assertNotNull(sheet.findViewWithTag("prediction-ready"));
            String summary=words(sheet);
            assertTrue(summary,summary.contains("Janela de 5 h") && !summary.contains("Semana"));
            assertTrue(summary,summary.contains("30 min") && summary.indexOf("30 min")<summary.indexOf("2 h"));
            assertTrue(summary,summary.contains("Sem prazo") && summary.contains("Faltam ciclos"));
            assertTrue(summary,summary.indexOf("2 h")<summary.indexOf("4 h") && summary.contains("Fora desta janela"));
            assertFalse(summary,summary.contains("Passos") || summary.contains("Ativas") || summary.contains("Ciclos anteriores"));
            View history=find(sheet,"Histórico de 5 h");
            press(history);
            assertTrue(words(sheet),words(sheet).contains("Ciclos anteriores\n0"));
            assertEquals("Expandido",history.getStateDescription());
            press(history);
            assertEquals(summary,words(sheet));
        } finally {a.dialog.dismiss();settle();}
    }
    static void run(NativeRender n) throws Exception {
        PaceFixture a=n.a;
        int metric=a.metric, group=a.group, refreshes=a.refreshes;
        long day=a.day;
        Pace week=a.p;
        assertNull(a.five);
        List<long[]> trace=new ArrayList<>();
        long first=NOW-10800;
        for(int i=-42;i<=0;i++) {
            long start=first+i*86400L;
            for(int j=0;j<=(i==0?36:59);j++) {
                if(i<0 && j>=10 && j<=16 || i==0 && j>=19 && j<=21)continue;
                trace.add(sample(start+j*300, i==0?j:j*(.65+(-i%5)*.06), start+18000));
            }
        }
        a.five=FiveHour.predict(trace,NOW,null);
        assertNotNull(a.five);assertEquals(64,a.five.left,.001);
        assertFalse(a.five.stale);assertEquals(NOW+7200,a.five.reset);
        assertEquals(24,a.five.future.size());assertTrue(a.five.usual.containsKey(NOW));
        assertFalse(a.five.usual.containsKey(first+12*300));assertTrue(a.five.usualCycles>0);
        List<ShortAccuracy.Score> scores=java.util.Arrays.asList(
            new ShortAccuracy.Score(15,12,4,1.2,2.5),new ShortAccuracy.Score(240,1,1,4.3,3.5));
        a.five.scores=scores;
        a.shortSelected=true;a.go(0);settle();
        View five=a.body.findViewWithTag("five-limit"),longer=a.body.findViewWithTag("week-limit");
        assertTrue(five.isSelected());assertFalse(longer.isSelected());
        limitsAtTop(n);
        assertTrue(words(five).contains("5 horas"));assertTrue(words(five).contains("64%"));
        assertEquals(38,week.left,.001);assertTrue(words(longer).contains("Semana"));assertTrue(words(longer).contains("38%"));
        assertTrue(five.getContentDescription().toString().contains("64%"));
        assertTrue(longer.getContentDescription().toString().contains("Semana"));
        assertTrue(longer.getContentDescription().toString().contains("38%"));
        View chart=a.body.findViewWithTag("five-chart");assertNotNull(chart);
        String last=chart.getContentDescription().toString();
        assertTrue(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
        assertNotEquals(last,chart.getContentDescription().toString());
        assertTrue(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
        assertEquals(last,chart.getContentDescription().toString());
        assertTrue(last,last.contains("Habitual") && last.contains("abaixo"));
        String currentReading=words(a.body.findViewWithTag("five-reading"));
        assertTrue(currentReading,currentReading.contains(a.date(NOW,"HH:mm")) && currentReading.contains("Habitual"));
        assertFalse(currentReading,currentReading.contains("abaixo"));
        assertFalse(currentReading,currentReading.contains("64%"));
        a.scroll.scrollTo(0,0);settle();limitsAtTop(n);n.write(a.dock,"five");
        for(long t:a.five.future.keySet()) {
            assertTrue(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
            String note=chart.getContentDescription().toString();
            assertTrue(note,note.contains("Previsão") && note.contains(a.date(t,"HH:mm")));
            assertTrue(note,note.contains(a.number(a.five.future.get(t)[1])+"%"));
            TextView reading=a.body.findViewWithTag("five-reading");
            String visible=reading.getText().toString();
            assertTrue(visible,visible.startsWith(a.date(t,"HH:mm")) && visible.contains("Previsão"));
            assertTrue(visible,visible.contains("–") && !visible.contains("Faixa"));
            assertTrue(note,note.contains("Faixa"));
            for(double value:a.five.future.get(t))assertTrue(visible,visible.contains(a.number(value)+"%"));
            assertTrue(note,note.contains(a.five.sources.get(t)) && note.contains("+"+((t-NOW)/60)+" min"));
            if(t==NOW+900) {
                assertTrue(visible,visible.contains("Erro médio 1,2 p.p."));
                assertTrue(note,note.contains("Erro absoluto médio"));
                assertTrue(note,note.contains("Linear 2,5") && note.contains("12 comparações") && note.contains("4 ciclos"));
            } else assertFalse(visible,visible.contains("Erro"));
            if(a.five.usual.containsKey(t))assertTrue(note,note.contains("Habitual "+a.number(a.five.usual.get(t))+"%"));
        }
        assertFalse(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
        String end=chart.getContentDescription().toString();
        assertTrue(chart.onKeyDown(KeyEvent.KEYCODE_DPAD_LEFT,new KeyEvent(0,KeyEvent.KEYCODE_DPAD_LEFT)));
        assertNotEquals(end,chart.getContentDescription().toString());
        String beforeCancel=chart.getContentDescription().toString();
        touch(chart,MotionEvent.ACTION_DOWN,0);
        touch(chart,MotionEvent.ACTION_MOVE,chart.getWidth()-1);
        touch(chart,MotionEvent.ACTION_CANCEL,0);assertEquals(beforeCancel,chart.getContentDescription().toString());
        touch(chart,MotionEvent.ACTION_DOWN,chart.getWidth()-1);
        touch(chart,MotionEvent.ACTION_UP,chart.getWidth()-1);assertEquals(end,chart.getContentDescription().toString());
        assertTrue(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK,null));
        assertEquals(last,chart.getContentDescription().toString());
        // A phase without historical support must not use either neighbouring reference.
        for(long t:a.five.history.descendingKeySet()) {
            if(t==NOW)continue;
            assertTrue(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
            String note=chart.getContentDescription().toString();
            assertTrue(note,note.contains(a.date(t,"HH:mm")));
            if(t==first+12*300)assertTrue(note,note.contains("Sem habitual neste ponto"));
        }
        assertFalse(chart.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
        assertTrue(chart.performClick());assertEquals(last,chart.getContentDescription().toString());
        assertNull(a.body.findViewWithTag("five-details"));
        assertNull(a.body.findViewWithTag("five-precision"));
        ChartChecks.shortPlot(n);
        press(longer);settle();assertFalse(a.shortSelected);assertNotNull(a.body.findViewWithTag("plan-graph"));
        assertNull(a.body.findViewWithTag("five-chart"));assertTrue(a.body.findViewWithTag("week-limit").isSelected());
        limitsAtTop(n);a.scroll.scrollTo(0,0);settle();limitsAtTop(n);n.write(a.dock,"five-week");
        ChartChecks.week(n);
        a.scroll.scrollTo(0,a.dp(20));settle();
        press(a.body.findViewWithTag("five-limit"));settle();assertTrue(a.shortSelected);limitsAtTop(n);
        assertEquals(metric,a.metric);assertEquals(group,a.group);assertEquals(day,a.day);assertSame(week,a.p);
        // Off-grid reset, with old samples deliberately left in the input. The
        // axis, ranking, habitual phase and first reachable point must agree.
        a.five.cycleStart=NOW-610;
        a.five.usual.put(NOW-10,81.5);
        a.five.future.remove(NOW+900);
        a.five.future.remove(a.five.reset);
        a.show();settle();
        ChartGesture shortened=a.body.findViewWithTag("five-chart");
        draw(shortened).recycle();
        assertEquals(NOW-610,shortened.getWindowStart());
        assertTrue(words(a.body).contains(a.date(NOW-610,"HH:mm")+"–"+a.date(NOW,"HH:mm")));
        String current=shortened.getContentDescription().toString();
        assertTrue(current,current.contains("Habitual 81,5%"));
        for(long absent:new long[]{NOW+900,a.five.future.lastKey()+1}) {
            float x=shortened.position(absent);
            touch(shortened,MotionEvent.ACTION_DOWN,x);touch(shortened,MotionEvent.ACTION_UP,x);
            assertEquals(current,shortened.getContentDescription().toString());
        }
        for(int i=0;i<2;i++)assertTrue(shortened.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
        assertFalse(shortened.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,null));
        assertTrue(shortened.getContentDescription().toString().contains(a.date(NOW-600,"HH:mm")));
        a.p=new Pace();a.five=FiveHour.predict(java.util.Collections.singletonList(sample(NOW,100,NOW+3600)),NOW,null);
        a.show();settle();assertNull(a.body.findViewWithTag("week-limit"));
        assertTrue(((TextView)a.body.findViewWithTag("five-outlook")).getText().toString().contains("atingido"));
        assertFalse(words(a.body).contains("Habitual"));
        assertFalse(a.body.findViewWithTag("five-chart").performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
        a.five=FiveHour.predict(java.util.Collections.singletonList(sample(NOW,33.5,NOW+3600)),NOW,null);
        assertTrue(a.five.future.isEmpty());a.five.scores=scores;a.show();settle();
        assertNull(a.body.findViewWithTag("five-details"));
        assertTrue(words(a.body).contains("Sem previsão"));
        assertFalse(words(a.body).contains("Erro"));
        assertTrue(words(a.body.findViewWithTag("five-reading")).contains(a.date(NOW,"HH:mm")));
        if(n.profile.equals("390light") || n.profile.equals("320large")) {
            checkPending(a);
            a.displayTime=NOW+901;a.show();settle();
            assertTrue(words(a.body).contains("Leitura antiga"));
            assertNotNull(find(a.body,"Sincronizar agora"));
            assertFalse(a.body.findViewWithTag("five-reading").isShown());
            assertFalse(words(a.body).contains("Sem previsão"));
            a.displayTime=NOW;
        }
        assertSame(scores,a.five.scores);
        assertEquals(refreshes,a.refreshes);
        // A forecast can be issued repeatedly while viewing the plan, not on every redraw.
        a.p=week;a.show();settle();a.show();settle();
        if(n.profile.equals("390light")) {
            a.selectShort(false);settle();
            org.robolectric.shadows.ShadowLooper.idleMainLooper(306,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(refreshes,a.refreshes);
            a.selectShort(true);settle();a.show();settle();
            a.prompt=true;
            org.robolectric.shadows.ShadowLooper.idleMainLooper(306,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(refreshes,a.refreshes);a.prompt=false;
            org.robolectric.shadows.ShadowLooper.idleMainLooper(31,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("one idle short-plan refresh",refreshes+1,a.refreshes);
        }
        a.p=week;a.five=null;a.show();settle();assertNull(a.body.findViewWithTag("five-limit"));
        assertNotNull(a.body.findViewWithTag("plan-graph"));
        ChartChecks.hours(n);
        System.out.println("FivePanel cycle, cursor, habitual, range, error, zero and legacy PASS "+n.profile);
    }
}
