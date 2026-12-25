package br.com.tchello.pace;

import android.database.sqlite.SQLiteDatabase;
import android.widget.TextView;
import android.view.*;
import static android.view.MotionEvent.*;
import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

/** Run after singleAgent, with the normal day and multi-profile fixture restored. */
final class ActivityChecks {
    static final String GRAPH="Consumo por hora. Toque para filtrar a atividade.";
    static final long AT=MIDNIGHT+18*3600L;
    static Explore graph(PaceFixture a){
        Explore plot=a.body.findViewWithTag("activity-hours");
        assertNotNull(plot);assertTrue(plot.isShown());assertEquals(MIDNIGHT,plot.from);
        assertEquals(NOW,plot.to);assertEquals(a.group,plot.activity.period.filter);
        assertNull(a.body.findViewWithTag("usage-origin"));
        assertTrue(plot.getStateDescription().toString().contains(plot.activity.unit));
        return plot;
    }
    static void refresh(PaceFixture a,int metric){
        a.metric=metric;a.show();NativeRender.settle();
    }
    static void total(PaceFixture a,String expected){
        TextView t=a.body.findViewWithTag("usage-total");assertNotNull(t);
        assertEquals(expected,t.getContentDescription().toString());
    }
    static float y(PaceFixture a,View v){
        int[] p=new int[2],d=new int[2];v.getLocationOnScreen(p);a.dock.getLocationOnScreen(d);
        return p[1]-d[1]+v.getHeight()/2f;
    }
    static void drag(NativeRender n,View item,float distance,int end){
        PaceFixture a=n.a;Dock d=a.dock;float w=d.deck.getWidth(),x=w*.5f,y=y(a,item);
        assertTrue(y>d.getPaddingTop()&&y<d.bar.getTop());
        n.send(ACTION_DOWN,x,y);n.send(ACTION_MOVE,x+distance*w,y);MotionProbe.tick(2);
        assertTrue(d.drag);n.send(end,x+distance*w,y);NativeRender.settle();
        assertNull(a.dialog);assertFalse(d.drag);assertNull(d.settle);
    }
    static void pointers(NativeRender n,int action,String ids,float y,float... xs){
        assertEquals(ids.length(),xs.length);
        PointerProperties[] props=new PointerProperties[xs.length];
        PointerCoords[] pts=new PointerCoords[xs.length];
        for(int i=0;i<xs.length;i++){
            props[i]=new PointerProperties();props[i].id=ids.charAt(i)-'0';props[i].toolType=TOOL_TYPE_FINGER;
            pts[i]=new PointerCoords();pts[i].x=xs[i];pts[i].y=y;pts[i].pressure=1;
        }
        MotionEvent e=MotionEvent.obtain(n.gestureStart,android.os.SystemClock.uptimeMillis(),
            action,xs.length,props,pts,0,0,1,1,0,0,InputDevice.SOURCE_TOUCHSCREEN,0);
        try{assertTrue(n.a.dock.dispatchTouchEvent(e));}finally{e.recycle();}
    }
    static void transfer(NativeRender n,float x,float y,float other){
        Dock d=n.a.dock;float page=d.active,group=d.groups.fraction;
        pointers(n,ACTION_POINTER_DOWN|(1<<ACTION_POINTER_INDEX_SHIFT),"07",y,x,other);
        assertTrue(d.drag && d.eligible);
        pointers(n,ACTION_MOVE,"70",y,other,x);
        assertEquals(page,d.active,.001f);assertEquals(group,d.groups.fraction,.001f);
        pointers(n,ACTION_POINTER_UP|(1<<ACTION_POINTER_INDEX_SHIFT),"70",y,other,x);
        pointers(n,ACTION_MOVE,"7",y,other);
        assertEquals(page,d.active,.001f);assertEquals(group,d.groups.fraction,.001f);
    }
    static float pill(ActivityPager pager){
        android.graphics.Bitmap image=NativeRender.draw(pager.strip);
        try{
            int left=image.getWidth(),right=-1;
            for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++){
                if(image.getPixel(x,y)==pager.a.accent){left=Math.min(left,x);right=Math.max(right,x);}
            }
            assertTrue(right-left>pager.a.dp(36));return (left+right)/2f;
        }finally{image.recycle();}
    }
    static void gestures(NativeRender n) throws Exception {
        PaceFixture a=n.a;refresh(a,2);Dock d=a.dock;
        ActivityPager pager=d.groups;assertNotNull(pager);assertEquals(4,pager.ids.length);
        n.click("Mostrar mais");assertEquals(36,n.rows().size());
        View first=n.rows().get(0);n.reveal(NativeRender.find(a.body,"Conversas"));n.exposed(first);
        int scroll=a.scroll.getScrollY(),refreshes=a.refreshes;float w=d.deck.getWidth(),x=.72f*w,y=y(a,first);
        View original=pager.pages.getChildAt(0);Object arrival=d.tab(1).motion;
        float home=pill(pager),target=pager.strip.getChildAt(1).getX()+pager.strip.getChildAt(1).getWidth()/2f;
        assertTrue(target>home);
        n.send(ACTION_DOWN,x,y);
        for(float fraction:new float[]{.2f,.5f,.12f}){
            n.send(ACTION_MOVE,x-fraction*w,y);MotionProbe.tick(3);
            assertTrue(d.drag);assertEquals(1f,d.active,0);assertTrue(d.tab(1).isSelected());
            assertEquals(0,a.group);assertEquals(1,a.page);assertSame(arrival,d.tab(1).motion);
            assertEquals(2,pager.pages.getChildCount());View incoming=pager.pages.getChildAt(1);
            assertEquals(-fraction*w,original.getTranslationX(),1.5f);
            assertEquals((1-fraction)*w,incoming.getTranslationX(),1.5f);
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,incoming.getImportantForAccessibility());
            assertEquals("Aurora",NativeRender.title(incoming.findViewWithTag("usage-row")));
            assertEquals(fraction,pager.fraction,.001f);
            assertEquals(home+(target-home)*fraction,pill(pager),2f);
            if(fraction==.5f)n.write(d,"group-drag");
        }
        n.send(ACTION_CANCEL,x,y);NativeRender.settle();assertEquals(0,a.group);assertNull(a.dialog);
        assertEquals(home,pill(pager),0);assertSame(original,pager.pages.getChildAt(0));assertEquals(0,original.getTranslationX(),0);
        assertEquals(scroll,a.scroll.getScrollY());assertEquals(36,n.rows().size());assertSame(first,n.rows().get(0));
        n.send(ACTION_DOWN,w-2,y);n.send(ACTION_MOVE,x-.4f*w,y);
        assertFalse(d.drag);assertEquals(1,d.active,0);n.send(ACTION_CANCEL,x,y);
        n.send(ACTION_DOWN,x,y);n.send(ACTION_MOVE,x-.4f*w,y);
        transfer(n,x-.4f*w,y,.65f*w);
        // Lifting a non-owner must not rebase or stop the active pointer.
        pointers(n,ACTION_POINTER_DOWN,"37",y,.15f*w,.65f*w);
        pointers(n,ACTION_MOVE,"37",y,.45f*w,.65f*w);assertEquals(.4f,pager.fraction,.001f);
        pointers(n,ACTION_POINTER_UP,"37",y,.45f*w,.65f*w);
        pointers(n,ACTION_MOVE,"7",y,.82f*w);assertEquals(.23f,pager.fraction,.001f);
        pointers(n,ACTION_CANCEL,"7",y,.82f*w);NativeRender.settle();
        assertFalse(d.drag || d.eligible || d.touching);assertNull(d.tracker);assertNull(a.dialog);
        assertEquals(0,a.group);assertEquals(36,n.rows().size());assertEquals(1,pager.pages.getChildCount());
        n.send(ACTION_DOWN,x,y);n.send(ACTION_MOVE,x,y-40);n.send(ACTION_MOVE,x-.4f*w,y-96);
        assertFalse(d.drag);n.send(ACTION_CANCEL,x,y);NativeRender.settle();assertTrue(a.scroll.getScrollY()>scroll);
        n.reveal(NativeRender.find(a.body,"Conversas"));
        n.send(ACTION_DOWN,w*.5f,y);n.send(ACTION_MOVE,w*.86f,y);MotionProbe.tick(2);
        assertEquals(.64f,d.active,.01f);assertEquals(0,pager.fraction,0);
        n.send(ACTION_MOVE,w*.14f,y);MotionProbe.tick(2);assertEquals(1,d.active,0);assertEquals(.36f,pager.fraction,.01f);
        n.send(ACTION_CANCEL,x,y);NativeRender.settle();assertEquals(0,a.group);assertEquals(1,a.page);
        n.send(ACTION_DOWN,x,y);n.send(ACTION_MOVE,x-.16f*w,y);transfer(n,x-.16f*w,y,.4f*w);
        pointers(n,ACTION_MOVE,"7",y,.2f*w);assertEquals(.36f,pager.fraction,.001f);
        pointers(n,ACTION_UP,"7",y,.2f*w);NativeRender.settle();
        assertFalse(d.drag || d.eligible || d.touching);assertNull(d.settle);assertNull(a.dialog);
        assertEquals(1,a.group);n.total();assertSame(arrival,d.tab(1).motion);
        assertEquals(target,pill(pager),2f);assertTrue(NativeRender.find(a.body,"Agentes").isSelected());assertEquals(1,graph(a).activity.period.filter);
        // The top of Atividade always belongs to the root pager, even between groups.
        a.scroll.scrollTo(0,0);NativeRender.settle();float top=d.getPaddingTop()+a.dp(44);
        n.send(ACTION_DOWN,x,top);n.send(ACTION_MOVE,x-.36f*w,top);MotionProbe.tick(2);
        assertEquals(1.36f,d.active,.01f);transfer(n,x-.36f*w,top,.7f*w);
        pointers(n,ACTION_MOVE,"7",top,.52f*w);assertEquals(1.54f,d.active,.001f);
        assertTrue(d.tab(1).isSelected());assertFalse(d.tab(2).isSelected());
        pointers(n,ACTION_CANCEL,"7",top,.52f*w);NativeRender.settle();
        assertEquals(1f,d.active,0);assertTrue(d.tab(1).isSelected());assertFalse(d.tab(2).playing());
        float step=d.bar.step(),start=d.bar.getLeft()+d.bar.getPaddingLeft()+1.5f*step;
        float base=d.bar.getY()+d.bar.getHeight()/2f;
        n.send(ACTION_DOWN,start,base);n.send(ACTION_MOVE,start+.7f*step,base);
        transfer(n,start+.7f*step,base,start-.5f*step);
        pointers(n,ACTION_MOVE,"7",base,start-.7f*step);assertEquals(1.5f,d.active,.001f);
        pointers(n,ACTION_CANCEL,"7",base,start-.7f*step);NativeRender.settle();
        assertEquals(1f,d.active,0);assertFalse(d.tab(2).playing());
        assertEquals(1,a.page);assertEquals(1,a.group);assertEquals(refreshes,a.refreshes);
        Explore hours=graph(a);n.reveal(hours);float gy=y(a,hours);
        n.send(ACTION_DOWN,x,gy);n.send(ACTION_MOVE,x-.36f*w,gy);MotionProbe.tick(2);
        assertFalse(d.drag);assertEquals(1f,d.active,0);assertTrue(hours.drag);
        n.send(ACTION_CANCEL,x,gy);NativeRender.settle();assertEquals(-1,a.hour);assertEquals(-1,hours.cursor);
        n.reveal(NativeRender.find(a.body,"Agentes"));drag(n,n.rows().get(0),.36f,ACTION_UP);
        assertEquals(0,a.group);assertEquals(36,n.rows().size());assertSame(d,a.dock);assertEquals(1,d.active,0);
        a.hour=18;refresh(a,2);
        for(int group:new int[]{1,2,3}){
            View total=a.body.findViewWithTag("usage-total");n.reveal(total);drag(n,total,-.36f,ACTION_UP);
            assertEquals(group,a.group);assertEquals(18,a.hour);assertEquals(DAY,a.day);assertEquals(Screen.DAY,a.scope);
            assertEquals(2,a.metric);assertEquals(1,a.page);assertEquals(1,a.dock.active,0);
            if(group==2)total(a,"Sem dados · Tokens de saída");
        }
        d=a.dock;View last=a.body.findViewWithTag("usage-total");n.reveal(last);y=y(a,last);
        n.send(ACTION_DOWN,x,y);n.send(ACTION_MOVE,x-.36f*w,y);MotionProbe.tick(2);
        assertEquals(1.36f,d.active,.01f);n.send(ACTION_CANCEL,x,y);NativeRender.settle();assertEquals(3,a.group);
        View chats=NativeRender.find(a.body,"Conversas");n.reveal(chats);
        int[] location=new int[2],origin=new int[2];chats.getLocationOnScreen(location);d.getLocationOnScreen(origin);
        float tx=location[0]-origin[0]+chats.getWidth()/2f,ty=y(a,chats);
        n.send(ACTION_DOWN,tx,ty);n.send(ACTION_UP,tx,ty);NativeRender.settle();
        assertEquals(0,a.group);assertEquals(18,a.hour);assertEquals(refreshes,a.refreshes);
        a.hour=-1;refresh(a,2);
    }
    static void origins(NativeRender n) {
        PaceFixture a=n.a;SQLiteDatabase db=a.s.db;
        db.beginTransaction();
        try {
            refresh(a,2);assertNull(a.body.findViewWithTag("usage-origin"));
            // The hour stays populated even when every row is from another provider.
            db.execSQL("UPDATE ledger SET origin='outro provedor' WHERE t=?",new Object[]{AT});
            a.hour=18;refresh(a,2);
            n.total();assertNull(a.body.findViewWithTag("usage-origin"));
            a.hour=-1;
            for(String origin:new String[]{"assinatura","outro provedor"}) {
                db.execSQL("UPDATE ledger SET origin=?",new Object[]{origin});
                refresh(a,2);
                assertNull(a.body.findViewWithTag("usage-origin"));n.total();
                Explore plot=a.body.findViewWithTag("activity-hours");assertNotNull(plot);
                assertEquals(expected(0,18),plot.amount(AT),0);
            }
            refresh(a,ActivityRows.EVENTS);
            assertNull(a.body.findViewWithTag("usage-origin"));
            assertNotNull(a.body.findViewWithTag("activity-hours"));
        } finally {db.endTransaction();a.hour=-1;refresh(a,2);}
    }
    static void originTabs(NativeRender n) {
        PaceFixture a=n.a;SQLiteDatabase db=a.s.db;
        Object pref=a.s.pref.getAll().get("subscription_only");
        db.beginTransaction();
        try {
            // One subscribed profile today. Yesterday: two other profiles,
            // neither on the subscription. Archive events have no origin.
            db.execSQL("UPDATE ledger SET t=t-86400,first_at=first_at-86400,last_at=last_at-86400 WHERE id=?",new Object[]{id(1)});
            db.execSQL("UPDATE ledger SET origin='outro provedor' WHERE id<>?",new Object[]{id(0)});
            refresh(a,2);
            assertNotNull(NativeRender.find(a.body,"Agentes"));assertTrue(graph(a).activity.total.agents>1);
            ActivityPager pager=a.dock.groups;assertEquals(1,pager.ids[1]);
            pager.slide(1,.4f,pager.getWidth());
            assertNull(pager.pages.getChildAt(1).findViewWithTag("usage-origin"));
            assertEquals(0,a.group);assertEquals(2,a.metric);
            pager.finish(false);assertEquals(pref,a.s.pref.getAll().get("subscription_only"));
            n.click("Dia anterior");assertEquals(DAY-1,a.day);
            assertNotNull(NativeRender.find(a.body,"Agentes"));assertNull(a.body.findViewWithTag("usage-origin"));
            Explore yesterday=a.body.findViewWithTag("activity-hours");assertNotNull(yesterday);
            assertEquals(2,yesterday.activity.total.agents);
            n.click("Dia seguinte");assertEquals(DAY,a.day);assertNotNull(NativeRender.find(a.body,"Agentes"));
            refresh(a,ActivityRows.EVENTS);
            assertNotNull(NativeRender.find(a.body,"Agentes"));assertNull(a.body.findViewWithTag("usage-origin"));
            db.delete("ledger",null,null);refresh(a,-1);
            assertNotNull(NativeRender.find(a.body,"Agentes"));assertEquals(ActivityRows.EVENTS,graph(a).activity.metric);
            assertEquals(pref,a.s.pref.getAll().get("subscription_only"));
        } finally {db.endTransaction();a.day=DAY;a.group=0;refresh(a,2);}
    }
    static void shortRanking(NativeRender n) {
        PaceFixture a=n.a;SQLiteDatabase db=a.s.db;
        long from=AT-3600,until=AT+3600;
        String alias=ActivityRows.key(agent(0),id(0)),saved=a.s.pref.getString(alias,null);
        db.beginTransaction();
        try {
            // Shadow only the synthetic ledger. First simulate the old schema,
            // then remove weekly pp entirely to catch unintended SQL reads.
            String fields="t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,actor";
            String rows=" FROM main.ledger WHERE id IN (?,?)";
            Object[] roots={id(0),id(1)};
            db.execSQL("CREATE TEMP TABLE ledger AS SELECT "+fields+",18.0 AS pp"+rows,roots);
            a.metric=-1;
            ActivityRows.Selection week=new ActivityRows.Selection(a,MIDNIGHT,NOW,true);
            assertEquals(ActivityRows.WEEKLY,week.metric);assertFalse(week.period.shortWindow);
            a.metric=0;
            assertEquals(0,new ActivityRows.Selection(a,MIDNIGHT,NOW,true).metric);
            ActivityRows.Selection old=ActivityRows.Selection.shortWindow(a,from,until);
            assertEquals(2,old.metric);assertFalse(old.shares);assertTrue(Double.isNaN(old.total.pp));
            db.execSQL("UPDATE ledger SET outp=NULL");
            assertEquals(0,ActivityRows.Selection.shortWindow(a,from,until).metric);
            db.execSQL("DROP TABLE temp.ledger");
            db.execSQL("CREATE TEMP TABLE ledger AS SELECT "+fields+",0.5 AS short_pp"+rows,roots);
            db.execSQL("UPDATE ledger SET short_pp=NULL WHERE id=?",new Object[]{id(1)});
            // A partial window can be explored manually, but must not drive automatic ranking.
            assertEquals(2,ActivityRows.Selection.shortWindow(a,from,until).metric);
            a.s.pref.edit().putInt("short_usage_metric",ActivityRows.WEEKLY).apply();
            ActivityRows.Selection s=ActivityRows.Selection.shortWindow(a,from,until);
            assertTrue(s.period.shortWindow);assertTrue(s.period.hour(1).shortWindow);
            assertTrue(s.shares);assertEquals(ActivityRows.WEEKLY,s.metric);
            assertEquals("Uso de 5 h estimado",s.unit);assertTrue(Double.isNaN(s.total.pp));
            assertEquals(4,s.total.n);
            assertEquals(1.5,ActivityRows.Selection.shortWindow(a,AT,until).total.pp,0);
            assertNull(ActivityRows.Selection.shortWindow(a,AT,AT+300).total);
            a.s.pref.edit().putString(alias,"Plano de aula").apply();
            ActivityRows.shortRanking(a,from,until);NativeRender.settle();
            View day=a.body.findViewWithTag("short-day");assertNotNull(day);
            assertEquals("Ver conversas de "+a.date(MIDNIGHT,"dd/MM")+" em Atividade",day.getContentDescription().toString());
            View first=a.body.findViewWithTag("short-row");assertNotNull(first);
            assertEquals("Plano de aula",NativeRender.title(first));
            assertTrue(first.isFocusable());assertTrue(first.getHeight()>=a.dp(48));
            TextView amount=first.findViewWithTag("usage-value");
            assertEquals("1,5% Uso de 5 h estimado",amount.getContentDescription().toString());
            n.reveal(first);n.exposed(first);NativeRender.press(first);
            View sheet=a.dialog.findViewById(android.R.id.content);
            TextView title=sheet.findViewWithTag("session-title"),value=sheet.findViewWithTag("session-amount");
            assertEquals("Plano de aula",title.getText().toString());assertEquals("1,5%",value.getText().toString());
            assertTrue(value.getContentDescription().toString().contains(s.unit));
            a.dialog.dismiss();NativeRender.settle();assertEquals(0,a.metric);
            a.s.pref.edit().remove("short_usage_metric").apply();
            db.execSQL("UPDATE ledger SET short_pp=NULL WHERE task='auxiliar'");
            assertEquals(2,ActivityRows.Selection.shortWindow(a,from,until).metric);
            db.execSQL("UPDATE ledger SET short_pp=0");
            assertEquals(0,ActivityRows.Selection.shortWindow(a,from,until).total.pp,0);
            for(String invalid:new String[]{"short_pp=-1","short_pp=51","short_pp='invalid'","origin='outro provedor'"}) {
                db.execSQL("UPDATE ledger SET "+invalid+" WHERE id=?",new Object[]{id(0)});
                assertFalse(ActivityRows.Selection.shortWindow(a,AT,until).shares);
                db.execSQL("UPDATE ledger SET short_pp=0");
            }
        } finally {
            if(a.dialog!=null)a.dialog.dismiss();
            db.endTransaction();a.s.pref.edit().putString(alias,saved).apply();refresh(a,2);
        }
    }
    static void run(NativeRender n) throws Exception {
        PaceFixture a=n.a;
        assertEquals(1,a.page);assertEquals(Screen.DAY,a.scope);assertEquals(DAY,a.day);
        assertEquals(-1,a.hour);assertEquals(0,a.group);
        int metric=a.metric,scroll=a.scroll.getScrollY();
        Pace plan=a.p;SQLiteDatabase db=a.s.db;
        CalendarGrid grid=a.body.findViewWithTag("calendar");assertTrue(grid.measured);
        assertTrue(grid.partial((int)(DAY-1-grid.first)));assertFalse(grid.partial((int)(DAY-grid.first)));
        gestures(n);
        origins(n);
        originTabs(n);
        shortRanking(n);
        db.beginTransaction();
        try{
            for(String table:new String[]{"ledger","archive"})db.delete(table,"a<>?",new String[]{agent(0)});
            refresh(a,2);assertNull(NativeRender.find(a.body,"Agentes"));
            View row=n.rows().get(0);n.reveal(row);drag(n,row,-.36f,ACTION_UP);assertEquals(2,a.group);
        }finally{db.endTransaction();a.group=0;}
        db.beginTransaction();
        try {
            for(int group:new int[]{0,1,2,3}){
                a.group=group;refresh(a,2);Explore plot=graph(a);
                for(int h=0;h<24;h++){
                    long value=expected(group,h);double amount=plot.amount(MIDNIGHT+h*3600L);
                    if(value==0)assertTrue(Double.isNaN(amount));else assertEquals(value,amount,0);
                }
            }
            a.group=0;
            // Keep one root and its delegates, and a separate day-only interval.
            db.delete("ledger","id NOT IN (?,?)",new String[]{id(0),id(1)});
            db.execSQL("UPDATE ledger SET span='day',t=?,outp=9000 WHERE id=?",new Object[]{MIDNIGHT,id(1)});
            db.execSQL("UPDATE ledger SET calls=3,inp=5,outp=0,rd=7,wr=9,reason=NULL,origin='outro provedor' WHERE task='auxiliar'");
            db.execSQL("UPDATE ledger SET calls=1,inp=2,outp=0,rd=4,wr=5,reason=6 WHERE id=? AND task='principal'",new Object[]{id(0)});
            long[] values={7,12,0,18,23,6};
            for(int i=0;i<values.length;i++){
                refresh(a,i);Explore plot=graph(a);assertEquals(values[i],plot.amount(AT),0);
                assertTrue(plot.describe(AT).contains(ActivityRows.METRICS[i]));
                if(i==1) {
                    assertEquals("Entrada sem cache",plot.activity.unit);
                    View first=a.body.findViewWithTag("usage-row");NativeRender.press(first);
                    TextView value=a.dialog.getWindow().getDecorView().findViewWithTag("session-amount");
                    assertTrue(value.getContentDescription().toString().startsWith("Entrada sem cache: "));
                    a.dialog.dismiss();NativeRender.settle();
                }
                assertTrue(plot.activity.untimed);assertTrue(Double.isNaN(plot.amount(AT-3600)));
            }
            refresh(a,5);assertTrue(graph(a).describe(AT).contains("soma parcial"));
            refresh(a,-1);assertEquals(2,graph(a).activity.metric);
            n.tap(GRAPH,AT+1800);assertEquals(18,a.hour);assertEquals(2,graph(a).activity.metric);
            assertEquals(0,graph(a).amount(AT),0);total(a,"0 Tokens de saída");
            refresh(a,0);total(a,"7 Chamadas");
            refresh(a,ActivityRows.WEEKLY);assertNull(a.body.findViewWithTag("activity-hours"));
            total(a,"Sem dados · Uso semanal estimado");
            db.execSQL("UPDATE ledger SET pp=0.5 WHERE origin='assinatura'");
            refresh(a,-1);assertEquals(2,graph(a).activity.metric);
            db.execSQL("UPDATE ledger SET origin='assinatura',pp=0 WHERE task='auxiliar'");
            refresh(a,-1);assertEquals(ActivityRows.WEEKLY,graph(a).activity.metric);
            assertEquals(.5,graph(a).amount(AT),0);total(a,"0,5% Uso semanal estimado");
            refresh(a,ActivityRows.WEEKLY);assertEquals(.5,graph(a).amount(AT),0);
            refresh(a,ActivityRows.EVENTS);assertNull(a.body.findViewWithTag("usage-origin"));
            db.delete("archive","id<>?",new String[]{id(0)});
            db.execSQL("UPDATE archive SET n=13");refresh(a,ActivityRows.EVENTS);
            assertEquals(13,graph(a).amount(AT),0);total(a,"13 Registros do assistente");
            a.p=new Pace();a.hour=-1;refresh(a,-1);
            grid=a.body.findViewWithTag("calendar");assertFalse(grid.measured);
            assertEquals(4,grid.intervals[(int)(DAY-grid.first)]);assertEquals(2,graph(a).activity.metric);
            assertFalse(graph(a).describe(AT).contains("%"));
            db.delete("ledger",null,null);refresh(a,-1);
            assertEquals(ActivityRows.EVENTS,graph(a).activity.metric);
            refresh(a,2);assertNull(a.body.findViewWithTag("activity-hours"));
            total(a,"Sem dados · Tokens de saída");
        }finally{
            db.endTransaction();a.p=plan;a.group=0;a.hour=-1;a.day=DAY;a.scope=Screen.DAY;
            refresh(a,metric);a.scroll.scrollTo(0,scroll);NativeRender.settle();
        }
        n.total();System.out.println("Activity filters, calendar and hourly drill-down PASS: "+n.profile);
    }
}
