package br.com.tchello.pace;

import android.animation.ValueAnimator;
import android.graphics.*;
import android.os.SystemClock;
import android.view.*;
import android.widget.*;
import static android.view.MotionEvent.*;
import org.robolectric.shadows.ShadowChoreographer;
import org.robolectric.shadows.ShadowLooper;
import java.io.*;
import java.time.Duration;
import java.util.*;

/** Run on the main looper of a fresh, populated offline fixture, SDK 35, NATIVE,
 * PAUSED. All input goes through the attached content root. Optional output:
 * -Dpace.motion.dir=... saves only the navigation capsule (no account data). */
public final class MotionProbe {
    final Main a;
    long down;
    final FamilyGlyph[] references={new FamilyGlyph(0),new FamilyGlyph(1),new FamilyGlyph(2),new FamilyGlyph(3)};
    private MotionProbe(Main activity){a=activity;}
    static void check(boolean ok,String why){if(!ok)throw new AssertionError("Dock B: "+why);}
    static void tick(int count){while(count-->0)ShadowLooper.getShadowMainLooper().idleFor(Duration.ofMillis(16));}
    static void scale(float n) throws Exception {
        ValueAnimator.class.getDeclaredMethod("setDurationScale",float.class).invoke(null,n);
        check(ValueAnimator.areAnimatorsEnabled()==(n>0),"motion scale "+n);
    }
    public static void run(Main a) throws Exception {
        check(a.open && a.page==0 && a.s.db.isOpen(),"open fixture at Plano");
        // Never call the production transport. The fixture owns ONLY the I/O boundary.
        if(a.linked())check(a.getClass().getDeclaredMethod("request",String.class).getDeclaringClass()!=Main.class,"offline request override required");
        float oldScale=ValueAnimator.getDurationScale();Duration delay=ShadowChoreographer.getFrameDelay();
        boolean paused=ShadowChoreographer.isPaused();
        try{
            scale(1);ShadowChoreographer.setPaused(true);ShadowChoreographer.setFrameDelay(Duration.ofMillis(16));
            tick(4);new MotionProbe(a).exercise();
        }finally{
            scale(oldScale);ShadowChoreographer.setFrameDelay(delay);ShadowChoreographer.setPaused(paused);
        }
    }
    Dock root(){
        ViewGroup content=a.findViewById(android.R.id.content);
        check(content.getChildAt(0)==a.dock && a.dock.isAttachedToWindow() && a.dock.isLaidOut(),"live root");
        return a.dock;
    }
    void send(int action,float x,float y){
        long now=SystemClock.uptimeMillis();if(action==ACTION_DOWN)down=now;
        MotionEvent e=MotionEvent.obtain(down,now,action,x,y,0);e.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try{check(root().dispatchTouchEvent(e),"dispatch "+action);}finally{e.recycle();}
    }
    float slot(float n){Dock.Capsule bar=root().bar;return bar.getLeft()+bar.getPaddingLeft()+bar.step()*(n+.5f);}
    float base(){return root().bar.getY()+root().bar.getHeight()/2f;}
    void tap(int n){send(ACTION_DOWN,slot(n),base());send(ACTION_UP,slot(n),base());tick(1);}
    void at(int n){
        Dock d=root();check(a.page==n && d.active==n && d.settle==null && !d.drag,"settle "+n+" actual "+a.page+"/"+d.active);
        check(a.scroll==d.pages[n] && a.scroll.getTranslationX()==0 && a.scroll.isShown(),"page at zero");
        for(int i=0;i<4;i++){
            Dock.Tab t=d.tab(i);
            check(t.isSelected()==(i==n) && t.isFocusable() && !t.isPressed(),"selection "+i);
            check(t.getContentDescription()!=null && t.getWidth()>=a.dp(48) && t.getHeight()>=a.dp(48),"target "+i);
            if(i!=n && d.pages[i]!=null)check(!d.pages[i].isShown() && !d.pages[i].hasFocus(),"inert neighbour");
        }
    }
    static Bitmap draw(View view){
        Bitmap b=Bitmap.createBitmap(view.getWidth(),view.getHeight(),Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(b));return b;
    }
    void save(String name) throws IOException {
        String dir=System.getProperty("pace.motion.dir");if(dir==null)return;
        File file=new File(dir,root().getWidth()+"-"+(a.dark?"night":"day")+"-"+a.font()+"-"+name+".png");
        Bitmap b=draw(root().bar);
        try(OutputStream stream=new FileOutputStream(file)){check(b.compress(Bitmap.CompressFormat.PNG,100,stream),"PNG");}
        finally{b.recycle();}
    }
    void progress(float p){
        Dock d=root();int i=(int)p;int w=d.deck.getWidth();
        check(Math.abs(d.active-p)<.01f,"progress "+p+" actual "+d.active);
        for(int k=0;k<4;k++){
            float expected=1f+.04f*Math.max(0f,1f-Math.abs(k-p));
            check(Math.abs(d.tab(k).glyphScale()-expected)<.0005f,"scale "+k+" at "+p);
        }
        for(int j=i;j<=Math.ceil(p);j++){
            View page=d.pages[j];check(page!=null && page.isShown() && page.getWidth()==w,"live neighbour "+j);
            check(Math.abs(page.getTranslationX()-(j-p)*w)<2,"page follows finger "+j);
        }
        // Scan through the disc away from any icon. The real painted centre must move too.
        Bitmap b=draw(d.bar);int y=b.getHeight()/2-a.dp(17),min=b.getWidth(),max=-1;
        for(int x=0;x<b.getWidth();x++)if(b.getPixel(x,y)==a.disk){min=Math.min(min,x);max=x;}
        b.recycle();check(max>min && Math.abs((min+max+1)*.5f+d.bar.getLeft()-slot(p))<2,"disc "+p);
    }
    Rect bounds(View v){
        Rect r=new Rect(0,0,v.getWidth(),v.getHeight());root().offsetDescendantRectToMyCoords(v,r);return r;
    }
    // Find actual controls by geometry and behaviour, not copy, order, or a simulator.
    View find(View v,Class<?> type){
        if(!v.isShown())return null;
        if(type!=null && type.isInstance(v))return v;
        if(type==null && v.isClickable() && v.isEnabled() && !(v instanceof Explore) && !(v instanceof SeekBar)
                && v.getWidth()>root().getWidth()/2 && bounds(v).centerY()<root().bar.getTop())return v;
        if(v instanceof ViewGroup){
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++){View hit=find(group.getChildAt(i),type);if(hit!=null)return hit;}
        }
        return null;
    }
    void press(int n){
        Dock d=root();Bitmap rest=draw(d.bar);
        float x=slot(n)+a.dp(n==3?-27:27),y=base();
        send(ACTION_DOWN,x,y);
        check(d.tab(n).isPressed() && !d.tab(n).playing() && d.settle==null,"press on DOWN only "+n);
        if(ValueAnimator.areAnimatorsEnabled())check(d.tab(n).press.isStarted() && d.tab(n).press.getDuration()==210,"pressure clock");
        tick(10);check(d.tab(n).isPressed(),"pressed "+n);
        Bitmap held=draw(d.bar);int changed=0;
        for(int j=0;j<held.getHeight();j++)for(int i=0;i<held.getWidth();i++)if(held.getPixel(i,j)!=rest.getPixel(i,j)){
            check(Math.abs(i+d.bar.getLeft()-slot(n))<=a.dp(15) && Math.abs(j-held.getHeight()/2)<=a.dp(15),"extra pressed halo "+n);changed++;
        }
        check(changed>0,"no pressed feedback "+n);held.recycle();
        send(ACTION_CANCEL,x,y);check(!d.tab(n).isPressed(),"release on CANCEL");tick(18);Bitmap end=draw(d.bar);
        check(!d.tab(n).isPressed() && rest.sameAs(end),"cancel press "+n);end.recycle();rest.recycle();
    }
    void catalogFrame(Dock.Tab tab,Bitmap actual){
        // Draw the catalogue independently at the live phase, not the tab's own drawable.
        Bitmap ref=Bitmap.createBitmap(tab.getWidth(),tab.getHeight(),Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(ref);float side=a.dp(25)*1.04f*tab.pressure;
        c.translate(tab.getWidth()/2f,tab.getHeight()/2f);c.translate(-side/2,-side/2);
        references[tab.index].draw(c,side,a.fg,tab.phase,false);
        check(actual.sameAs(ref),"catalogue shape / ink "+tab.index+" phase="+tab.phase);
        ref.recycle();
    }
    void retap(int n) throws Exception {
        at(n);Dock.Tab t=root().tab(n);Bitmap before=draw(t);save(n+"-before");
        catalogFrame(t,before);
        tap(n);ValueAnimator clock=t.motion;check(t.playing(),"start retap "+n);
        check(clock.getDuration()==new int[]{640,570,560,470}[n] && clock.getStartDelay()==0 &&
            clock.getInterpolator() instanceof android.view.animation.LinearInterpolator,"catalogue clock "+n);
        Set<Integer> poses=new HashSet<>();int peak=0;
        for(int k=1;k<=44;k++){
            tick(1);
            if(k==6){float phase=t.phase;tap(n);check(t.motion==clock && t.phase>=phase,"rewound "+n);}
            if(k==7 || k==11 || k==16 || k==20 || k==24)save(n+"-"+k);
            if(t.phase<=0 || t.phase>=1 || Math.abs(t.pressure-1)>.0001f)continue;
            // Tab alone, on transparency: no disc, page, pressure or colour can
            // substitute for real changing glyph contours at their native size.
            Bitmap frame=draw(t);catalogFrame(t,frame);int hash=1,delta=0;
            for(int y=0;y<frame.getHeight();y++)for(int x=0;x<frame.getWidth();x++){
                int alpha=Color.alpha(frame.getPixel(x,y));hash=31*hash+alpha;
                if(Math.abs(alpha-Color.alpha(before.getPixel(x,y)))>96)delta++;
            }
            frame.recycle();if(delta>0)poses.add(hash);peak=Math.max(peak,delta);
        }
        Bitmap after=draw(t);check(!t.playing() && before.sameAs(after),"original rest "+n);
        check(poses.size()>=3 && peak>=12,"weak glyph "+n+" poses="+poses.size()+" peak="+peak);
        before.recycle();after.recycle();save(n+"-after");
        System.out.println("MotionProbe glyph="+n+" distinct="+poses.size()+" peakAlphaPixels="+peak);
    }
    void exercise() throws Exception {
        at(0);Dock d=root();int w=d.deck.getWidth(),originalY=a.scroll.getScrollY();
        a.scroll.scrollTo(0,0);tick(2);
        for(int i=0;i<4;i++){check(d.tab(i).motion==null,"cold arrival");press(i);}
        View row=find(a.body,null);check(row!=null,"clickable Plano row");Rect r=bounds(row);
        float x=r.left+.77f*r.width(),y=r.centerY();
        send(ACTION_DOWN,x,y);
        for(float p:new float[]{.16f,.48f,.12f}){
            send(ACTION_MOVE,x-w*p,y);tick(2);progress(p);check(a.page==0 && d.tab(1).motion==null,"premature arrival");
        }
        send(ACTION_CANCEL,x-w*.12f,y);tick(26);at(0);check(a.dialog==null && d.tab(1).motion==null,"cancel activated row/tab");
        send(ACTION_DOWN,w-2,y);send(ACTION_MOVE,x-w*.35f,y);tick(2);at(0);send(ACTION_CANCEL,x,y);
        send(ACTION_DOWN,x,y);send(ACTION_MOVE,x,y-a.dp(36));tick(1);send(ACTION_MOVE,x-w*.36f,y-a.dp(88));tick(1);
        at(0);int scrolled=a.scroll.getScrollY();send(ACTION_CANCEL,x,y-a.dp(88));tick(2);
        if(a.body.getHeight()>a.scroll.getHeight())check(scrolled>0,"vertical child scroll");
        a.scroll.scrollTo(0,0);tick(2);
        View plot=find(a.body,Explore.class);check(plot!=null,"populated plot");
        a.scroll.scrollBy(0,Math.max(0,bounds(plot).centerY()-d.getHeight()/2));tick(2);
        Rect graph=bounds(plot);Bitmap warm=draw(plot);warm.recycle();
        send(ACTION_DOWN,graph.centerX(),graph.centerY());send(ACTION_MOVE,graph.left+a.dp(24),graph.centerY());tick(2);
        at(0);check(((Explore)plot).drag,"plot did not own scrub");send(ACTION_CANCEL,graph.centerX(),graph.centerY());tick(2);
        a.scroll.scrollTo(0,0);tick(2);
        send(ACTION_DOWN,x,y);send(ACTION_MOVE,x-w*.36f,y);tick(2);progress(.36f);send(ACTION_UP,x-w*.36f,y);
        check(d.settle!=null && d.settle.getDuration()==316,"swipe spring");
        ValueAnimator swipe=d.tab(1).motion;
        check(d.tab(1).playing() && d.tab(1).phase<.05f,"arrival on release");
        int frames=0;
        while(d.settle!=null && frames<26){
            check(a.page==0 && d.tab(0).isSelected() && !d.tab(1).isSelected(),"selection before settle");
            check(d.tab(1).motion==swipe && d.tab(1).playing(),"swipe clock interrupted");
            tick(1);frames++;
        }
        at(1);check(d.tab(1).playing() && d.tab(1).phase>.05f,"arrival delayed until settle");
        tick(50-frames);check(d.tab(1).motion==swipe && d.tab(1).phase==1f && !d.tab(1).playing(),"single swipe arrival");
        int saved=a.dp(42);a.scroll.scrollTo(0,saved);saved=a.scroll.getScrollY();tick(2);
        tap(3);check(d.tab(3).playing() && !d.tab(1).playing() && d.settle!=null && a.page==1,"tap starts with page");
        tick(4);check(d.tab(3).playing() && d.active>1 && d.active<3 && d.tab(2).motion==null,"explicit response before settle");
        tick(44);at(3);retap(3);
        View command=find(a.body,null);check(command!=null,"ordinary settings button");
        Rect b=bounds(command);float bx=b.left+.22f*b.width(),by=b.centerY();
        send(ACTION_DOWN,bx,by);send(ACTION_MOVE,bx+w*.39f,by);tick(2);progress(2.61f);
        send(ACTION_MOVE,bx+w*.05f,by);tick(2);send(ACTION_UP,bx+w*.05f,by);tick(26);at(3);
        check(a.dock==d && d.tab(2).motion==null,"reversal fired command or gateway");
        send(ACTION_DOWN,slot(3),base());
        for(float p:new float[]{2.25f,.25f,1.5f}){send(ACTION_MOVE,slot(p),base());tick(2);progress(p);check(a.page==3 && d.tab(2).motion==null,"crossed gateway");}
        send(ACTION_CANCEL,slot(1.5f),base());tick(26);at(3);
        send(ACTION_DOWN,slot(3),base());send(ACTION_MOVE,slot(1.1f),base());tick(2);send(ACTION_UP,slot(1.1f),base());tick(48);
        at(1);check(a.scroll.getScrollY()==saved && d.tab(2).motion==null,"direct drag / restore scroll");
        tap(2);tick(22);check(a.dock==d && d.tab(2).playing() && a.page==2,"Gateway rebuilt mid-arrival");
        tick(22);at(2);retap(2);
        d=root(); // Gateway may rebuild the root once its arrival has finished.
        tap(3);check(d.tab(3).playing(),"explicit arrival");
        tap(1);check(!d.tab(3).playing() && d.tab(3).phase==0 && d.tab(1).playing(),"superseded arrival");
        tick(48);at(1);retap(1);
        tap(1);check(d.tab(1).playing(),"retap before new target");
        tap(0);check(!d.tab(1).playing(),"previous tab still moving");
        tick(48);at(0);retap(0);
        // Back interrupts the released target without selecting it or replaying the origin.
        ValueAnimator plan=d.tab(0).motion,activity=d.tab(1).motion;
        send(ACTION_DOWN,slot(0),base());send(ACTION_MOVE,slot(.74f),base());
        check(d.tab(1).motion==activity && a.page==0,"arrival while dragging");
        send(ACTION_UP,slot(.74f),base());
        check(d.settle!=null && d.tab(1).motion!=activity && d.tab(1).playing() && a.page==0,"dock release");
        check(d.back(),"cancel pending swipe");d.settle.end();at(0);
        check(d.tab(1).motion==null && d.tab(1).phase==0f && d.tab(0).motion==plan,"cancelled settle emitted arrival");
        // A confirmed swipe with no remaining distance plays now, Back does not.
        send(ACTION_DOWN,slot(0),base());send(ACTION_MOVE,slot(1),base());
        check(!d.tab(1).playing() && a.page==0,"drag to exact destination");
        send(ACTION_UP,slot(1),base());at(1);check(d.tab(1).playing(),"snap confirmation");
        check(d.back(),"back after snap");d.settle.end();at(0);
        check(d.tab(0).motion==plan && !d.tab(1).playing(),"back replayed arrival");
        scale(0);press(3);
        Dock.Tab keyboard=root().tab(3);
        check(keyboard.requestFocusFromTouch() && keyboard.isFocused() && !keyboard.isSelected(),"focus independent of selection");
        for(int k:new int[]{KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP})
            check(root().dispatchKeyEvent(new KeyEvent(k,KeyEvent.KEYCODE_DPAD_CENTER)),"keyboard activation");
        tick(2);at(3);check(keyboard.isFocused() && !keyboard.playing(),"focus / motion disabled");tap(0);at(0);
        a.scroll.scrollTo(0,originalY);tick(2);at(0);
        System.out.println("MotionProbe PASS width="+w+" dark="+a.dark+" font="+a.font());
    }
}
