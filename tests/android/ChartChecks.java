package br.com.tchello.pace;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import static android.view.MotionEvent.*;
import static android.view.accessibility.AccessibilityNodeInfo.*;
import static br.com.tchello.pace.NativeRender.*;
import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

/** Real pointer streams, including reordered indices. Called by FivePanelChecks on each profile. */
final class ChartChecks {
    private final PaceFixture a;
    private final ChartGesture plot;
    private long clock=SystemClock.uptimeMillis(), down;
    private float y;

    private ChartChecks(NativeRender n, String tag) {
        a=n.a;plot=a.body.findViewWithTag(tag);assertNotNull(tag,plot);
        n.reveal(plot);n.exposed(plot);draw(plot).recycle();
        y=plot.getHeight()/2f;
    }
    private float x(double fraction) {
        return plot.position(plot.getWindowStart()+Math.round(span()*fraction));
    }
    private long span(){return plot.getWindowEnd()-plot.getWindowStart();}
    private void send(int action,String ids,float... xs) {
        assertEquals(ids.length(),xs.length);
        int[] xy=new int[2],origin=new int[2];
        plot.getLocationOnScreen(xy);a.dock.getLocationOnScreen(origin);
        PointerProperties[] ps=new PointerProperties[xs.length];PointerCoords[] cs=new PointerCoords[xs.length];
        for(int i=0;i<xs.length;i++) {
            ps[i]=new PointerProperties();ps[i].id=ids.charAt(i)-'0';ps[i].toolType=TOOL_TYPE_FINGER;
            cs[i]=new PointerCoords();cs[i].x=xs[i]+xy[0]-origin[0];cs[i].y=y+xy[1]-origin[1];cs[i].pressure=1;
        }
        clock+=24;
        if(action==ACTION_DOWN)down=clock;
        MotionEvent e=MotionEvent.obtain(down,clock,action,xs.length,ps,cs,0,0,1,1,0,0,android.view.InputDevice.SOURCE_TOUCHSCREEN,0);
        try {assertTrue(a.dock.dispatchTouchEvent(e));} finally {e.recycle();}
    }
    private void tap(float at){send(ACTION_DOWN,"4",at);send(ACTION_UP,"4",at);}
    private void twice(){clock+=700;float at=x(.5);tap(at);clock+=60;tap(at);settle();}
    private void zoom(double focus,boolean cancel) {
        long before=span(),start=plot.getWindowStart(),anchor=start+Math.round(before*focus);
        float left=x(focus-.09),right=x(focus+.09),farLeft=x(focus-.18),farRight=x(focus+.18);
        float px=x(focus);
        send(ACTION_DOWN,"4",left);
        send(ACTION_POINTER_DOWN|(1<<ACTION_POINTER_INDEX_SHIFT),"47",left,right);
        send(ACTION_MOVE,"74",farRight,farLeft);
        assertFalse(a.dock.eligible || a.dock.drag || a.dock.swallowed);
        assertEquals(a.page,a.dock.active,0f);
        assertEquals(before/2.0,span(),3);
        assertEquals("pinch focus",px,plot.position(anchor),.3f);
        long held=plot.getWindowStart();
        send(ACTION_POINTER_DOWN|(2<<ACTION_POINTER_INDEX_SHIFT),"742",farRight,farLeft,px);
        send(ACTION_POINTER_UP,"742",farRight,farLeft,px);
        send(ACTION_MOVE,"24",px,farLeft);
        assertEquals(held,plot.getWindowStart());
        send(ACTION_POINTER_UP,"42",farLeft,px);
        send(ACTION_MOVE,"2",px);
        assertEquals(held,plot.getWindowStart());
        send(cancel?ACTION_CANCEL:ACTION_UP,"2",px);
        if(cancel){assertEquals(start,plot.getWindowStart());assertEquals(before,span());}
        assertFalse(plot.drag);assertFalse(a.dock.drag);assertFalse(a.dock.touching);
    }
    private void gestures() {
        int page=a.page,filter=a.hour;long day=a.day,original=span(),first=plot.getWindowStart();
        CharSequence note=plot.getContentDescription(),state=plot.getStateDescription();
        zoom(.65,true);zoom(.65,false);
        long after=plot.getWindowStart(),window=span();
        float x0=x(.5),x1=x(.7);
        send(ACTION_DOWN,"4",x0);send(ACTION_MOVE,"4",x1);assertTrue(plot.drag);
        assertEquals(after-.2*window,plot.getWindowStart(),3);
        send(ACTION_CANCEL,"4",x1);assertEquals(after,plot.getWindowStart());
        send(ACTION_DOWN,"4",x0);send(ACTION_MOVE,"4",x1);send(ACTION_UP,"4",x1);
        assertEquals(after-.2*window,plot.getWindowStart(),3);assertEquals(window,span());
        // Reverse only on release, then send the same displacement without any MOVE.
        send(ACTION_DOWN,"4",x0);send(ACTION_MOVE,"4",x1);send(ACTION_UP,"4",x(.3));
        assertEquals(after,plot.getWindowStart(),3);
        send(ACTION_DOWN,"4",x0);send(ACTION_UP,"4",x1);
        assertEquals(after-.2*window,plot.getWindowStart(),3);
        long held=plot.getWindowStart();
        send(ACTION_DOWN,"4",x0);send(ACTION_MOVE,"4",x(.3));send(ACTION_CANCEL,"4",x1);
        assertEquals(held,plot.getWindowStart());assertEquals(window,span());
        assertEquals(note,plot.getContentDescription());assertEquals(state,plot.getStateDescription());
        twice();assertEquals(first,plot.getWindowStart());assertEquals(original,span());
        assertEquals(page,a.page);assertEquals(day,a.day);assertEquals(filter,a.hour);assertNull(a.dialog);
        assertSame(plot,a.body.findViewWithTag(plot.getTag()));
        AccessibilityNodeInfo node=plot.createAccessibilityNodeInfo();
        assertTrue(node.isFocusable());assertTrue(node.isScrollable());
        assertTrue(node.getActionList().stream().anyMatch(i->"Ampliar".contentEquals(String.valueOf(i.getLabel()))));
        assertTrue(plot.performAccessibilityAction(ChartGesture.ZOOM_IN,null));assertTrue(span()<original);
        assertTrue(plot.performAccessibilityAction(ChartGesture.RESTORE,null));assertEquals(original,span());
        assertTrue(plot.onKeyDown(KeyEvent.KEYCODE_PLUS,new KeyEvent(0,KeyEvent.KEYCODE_PLUS)));
        assertTrue(span()<original);
        assertTrue(plot.onKeyDown(KeyEvent.KEYCODE_MINUS,new KeyEvent(0,KeyEvent.KEYCODE_MINUS)));
        assertEquals(original,span());clock+=700;
    }
    static void shortPlot(NativeRender n) throws Exception {
        ChartChecks c=new ChartChecks(n,"five-chart");c.gestures();c.zoom(.7,false);
        c.tap(c.plot.position(NOW+900));settle();
        String note=c.plot.getContentDescription().toString();
        assertTrue(note,note.contains("1,2 p.p."));assertNull(n.a.dialog);
        n.write(n.a.dock,"five-zoom");c.twice();
        assertTrue(c.plot.getContentDescription().toString().contains("Leitura"));
        n.a.scroll.scrollTo(0,0);settle();
    }
    static void week(NativeRender n) throws Exception {
        ChartChecks c=new ChartChecks(n,"plan-graph");c.gestures();
        Explore graph=(Explore)c.plot;
        c.zoom(.7,false);c.tap(graph.x(MIDNIGHT+43200));settle();
        assertEquals(0,n.a.page);assertNull(n.a.dialog);assertTrue(graph.inCycle(graph.cursor));
        assertEquals(View.VISIBLE,graph.investigate.getVisibility());
        assertTrue(graph.readout.getText().toString().contains("saldo"));
        assertTrue(graph.performAccessibilityAction(ACTION_SCROLL_FORWARD,null));
        assertEquals(0,n.a.page);assertNull(n.a.dialog);
        n.write(n.a.dock,"week-zoom");c.twice();assertEquals(-1,graph.cursor);
        if(!graph.future.isEmpty()) {
            long end=graph.future.lastKey();
            assertTrue(graph.describe(end).contains("Previsão"));
            assertTrue(graph.describe(end+1).contains("sem previsão"));
        }
        n.a.scroll.scrollTo(0,0);settle();
    }
    static void hours(NativeRender n) throws Exception {
        PaceFixture a=n.a;int saved=a.pos[1];long day=a.day;
        a.day=DAY;a.go(1);settle();
        ChartChecks c=new ChartChecks(n,"activity-hours");c.gestures();c.zoom(.7,false);
        int scroll=a.scroll.getScrollY();long start=c.plot.getWindowStart();
        float at=c.x(.5);c.send(ACTION_DOWN,"4",at);
        c.y-=a.dp(20);c.send(ACTION_MOVE,"4",at);c.y-=a.dp(32);c.send(ACTION_MOVE,"4",at);
        c.send(ACTION_CANCEL,"4",at);settle();assertTrue("vertical scroll",a.scroll.getScrollY()>scroll);
        assertEquals(start,c.plot.getWindowStart());assertEquals(-1,a.hour);
        c=new ChartChecks(n,"activity-hours");long t=MIDNIGHT+18*3600+1800;
        c.tap(c.plot.position(t));settle();assertEquals(18,a.hour);
        c=new ChartChecks(n,"activity-hours");assertEquals(start,c.plot.getWindowStart());
        String state=c.plot.getStateDescription().toString();
        assertTrue(state,state.contains("18:00–19:00"));
        String unit=((Explore)c.plot).activity.unit;
        assertTrue(state,state.indexOf(unit)>=0 && state.indexOf(unit)==state.lastIndexOf(unit));
        assertTrue(a.body.findViewWithTag("hour-reading").getContentDescription().toString().contains("Limpar filtro de hora"));
        n.write(a.dock,"hour-zoom");
        c.tap(c.plot.position(t));settle();assertEquals(-1,a.hour);
        c=new ChartChecks(n,"activity-hours");c.twice();assertEquals(86400,c.span());assertEquals(-1,a.hour);
        assertTrue(c.plot.performAccessibilityAction(ACTION_SCROLL_FORWARD,null));
        assertTrue(c.plot.performAccessibilityAction(ACTION_CLICK,null));settle();assertEquals(0,a.hour);
        a.hour=-1;a.day=day;a.go(0);settle();a.pos[1]=saved;
        System.out.println("Charts pinch, pointer switch, pan, cancel, inspect, scroll, accessibility PASS "+n.profile);
    }
}
