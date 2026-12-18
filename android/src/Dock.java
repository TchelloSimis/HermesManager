package br.com.tchello.pace;

import android.animation.*;
import android.graphics.*;
import android.graphics.drawable.Drawable;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.animation.LinearInterpolator;
import android.widget.*;

/** TchelloUI Dock B. One coordinate drives pages, disc, scale and tint. */
final class Dock extends FrameLayout {
    final Main a;
    final ScrollView[] pages=new ScrollView[4];
    final TextView[] notices=new TextView[4];
    final FrameLayout deck;
    final Capsule bar;
    final int slop;
    float active,downX,downY,origin;
    boolean eligible,drag,onBar,dead;
    int edgeLeft,edgeRight;
    ValueAnimator settle;
    VelocityTracker tracker;
    boolean swallowed,touching,pendingStatus;
    int target=-1,restoreTab=-1;
    View pageFocus;
    final Runnable status=this::requestStatus;
    void requestStatus(){
        if(pendingStatus && !dead && a.dock==this && a.open && a.page==2 && !touching && settle==null && !tab(2).playing()){
            pendingStatus=false;
            if(a.linked())a.request("status"); // Main.show replaces the entire Dock.
        }
    }
    Dock(Main m){
        super(m);a=m;
        if(m.dock!=null)trail.addAll(m.dock.trail);
        if(trail.isEmpty())trail.add(0);
        visit(m.page);active=m.page;slop=ViewConfiguration.get(a).getScaledTouchSlop();
        edgeLeft=edgeRight=a.dp(24);
        setMotionEventSplittingEnabled(false);
        if(m.dock!=null && m.dock.bar.hasFocus() && !m.dock.isInTouchMode())
            restoreTab=m.dock.bar.indexOfChild(m.dock.bar.getFocusedChild());
        setBackgroundColor(m.bg);deck=new FrameLayout(a);addView(deck,-1,-1);
        bar=new Capsule();FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(Math.min(a.dp(286),a.dp(a.width()-30)),a.dp(67),Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);
        lp.bottomMargin=a.dp(17);addView(bar,lp);
        setOnApplyWindowInsetsListener((v,i)->{
            Insets b=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            Insets g=i.getInsets(WindowInsets.Type.systemGestures());
            edgeLeft=Math.max(g.left,a.dp(24));edgeRight=Math.max(g.right,a.dp(24));
            setPadding(b.left,b.top,b.right,b.bottom);return i;
        });
    }
    final java.util.ArrayList<Integer> trail=new java.util.ArrayList<>();
    private Runnable unregister;
    private void visit(int n){
        int i=trail.indexOf(n);
        if(i<0)trail.add(n);else trail.subList(i+1,trail.size()).clear();
    }
    boolean back(){
        if(dead||!a.open||a.dialog!=null)return false;
        if(settle!=null||drag){drag=false;eligible=false;choose(a.page,false);return true;}
        if(a.page==1&&a.hour>=0){a.hour=-1;a.show();return true;}
        if(a.page==0&&a.body!=null){
            Explore graph=a.body.findViewWithTag("plan-graph");
            if(graph!=null&&graph.cursor>=0){graph.read(-1);return true;}
        }
        if(trail.size()<2)return false;
        choose(trail.get(trail.size()-2),false);return true;
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(android.os.Build.VERSION.SDK_INT<33&&e.getKeyCode()==KeyEvent.KEYCODE_BACK&&e.getAction()==KeyEvent.ACTION_UP&&!e.isCanceled()&&back())return true;
        return super.dispatchKeyEvent(e);
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();updateBack();}
    @Override protected void onDetachedFromWindow(){clearBack();super.onDetachedFromWindow();}
    private void clearBack(){if(unregister!=null){unregister.run();unregister=null;}}
    void updateBack(){
        if(android.os.Build.VERSION.SDK_INT<33||!isAttachedToWindow()||dead)return;
        Explore graph=pages[0]==null?null:pages[0].findViewWithTag("plan-graph");
        if(trail.size()<2&&(graph==null||graph.cursor<0)){clearBack();return;}
        if(unregister==null)unregister=Back33.listen(this);
    }
    private static final class Back33 {
        static Runnable listen(Dock dock){
            android.window.OnBackInvokedDispatcher dispatcher=dock.a.getOnBackInvokedDispatcher();
            android.window.OnBackInvokedCallback callback=dock::back;
            dispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,callback);
            return ()->dispatcher.unregisterOnBackInvokedCallback(callback);
        }
    }
    void display(int n){
        ensure(n);move(n);
        a.scroll=pages[n];a.body=(LinearLayout)a.scroll.getChildAt(0);
        for(int i=0;i<4;i++)tab(i).setSelected(i==n);
        if(restoreTab>=0){tab(restoreTab).requestFocus();restoreTab=-1;}
    }
    void ensure(int n){
        if(pages[n]!=null)return;
        LinearLayout old=a.body;
        ScrollView pane=new ScrollView(a);pages[n]=pane;pane.setTag(n);
        pane.setVerticalScrollBarEnabled(false);pane.setOverScrollMode(OVER_SCROLL_NEVER);
        pane.setBackgroundColor(a.bg);pane.setSaveFromParentEnabled(false);
        LinearLayout box=a.box(false);box.setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        int x=a.dp(Math.max(a.narrow()?16:20,(a.width()-506)/2));
        box.setPadding(x,a.dp(6),x,a.dp(112));pane.addView(box,-1,-2);
        a.body=box;
        try{notices[n]=Screen.build(a,n);}finally{a.body=old;}
        pane.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        pane.setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);pane.setFocusable(false);
        deck.addView(pane,-1,-1);
        pane.addOnLayoutChangeListener(new OnLayoutChangeListener(){
            public void onLayoutChange(View v,int l,int t,int r,int b,int ol,int ot,int or,int ob){
                pane.removeOnLayoutChangeListener(this);pane.scrollTo(0,a.pos[n]);
            }
        });
    }
    void updateProgress(){for(TextView v:notices)if(v!=null){v.setText(a.progress);v.setVisibility(a.progress.isEmpty()?GONE:VISIBLE);}}
    static float emphasis(int i,float v){return Math.max(0,1-Math.abs(i-v));}
    void move(float pos){
        active=DockMotion.clamp(pos);
        ensure((int)active);ensure((int)Math.ceil(active));
        for(int i=0;i<4;i++)if(pages[i]!=null){
            ScrollView v=pages[i];boolean current=i==a.page;
            v.setVisibility(Math.abs(i-active)<1?VISIBLE:INVISIBLE);
            v.setTranslationX((i-active)*deck.getWidth());
            v.setImportantForAccessibility(current?IMPORTANT_FOR_ACCESSIBILITY_AUTO:IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
            v.setDescendantFocusability(current?FOCUS_AFTER_DESCENDANTS:FOCUS_BLOCK_DESCENDANTS);v.setFocusable(current);
        }
        bar.invalidate();for(int i=0;i<4;i++)bar.getChildAt(i).invalidate();
    }
    Tab tab(int i){return (Tab)bar.getChildAt(i);}
    void stop(){
        dead=true;clearBack();removeCallbacks(status);cancelSettle();releaseTracker();
        for(int i=0;i<4;i++)tab(i).end();
    }
    void cancelSettle(){
        target=-1;
        if(settle!=null){ValueAnimator old=settle;settle=null;old.cancel();}
    }
    void choose(int n,boolean explicit){
        if(dead || (explicit && n==target))return;
        cancelSettle();
        // DockArrivals: a tap is explicit; a drag is provisional until release
        // AND entry into the actual target. Never play a tab we merely cross.
        if(explicit)tab(n).arrive();
        if(!ValueAnimator.areAnimatorsEnabled() || Math.abs(n-active)<.001f){
            if(!explicit && n!=a.page)tab(n).arrive();
            finish(n);return;
        }
        target=n;
        settle=ValueAnimator.ofFloat(active,n);settle.setDuration(316);
        settle.setInterpolator(t->DockMotion.spring(t*.316f,455,.88f));
        settle.addUpdateListener(new ValueAnimator.AnimatorUpdateListener(){
            boolean pending=!explicit && n!=a.page;
            public void onAnimationUpdate(ValueAnimator v){
                move((Float)v.getAnimatedValue());
                if(pending && Math.round(active)==n){pending=false;tab(n).arrive();}
            }
        });
        settle.addListener(new AnimatorListenerAdapter(){
            public void onAnimationEnd(Animator v){if(v==settle){settle=null;target=-1;finish(n);}}
        });
        settle.start();
    }
    void finish(int n){
        if(dead)return;
        int old=a.page;a.remember();a.page=n;visit(n);display(n);updateBack();
        // Like SwipePages, retain the real panes and scroll positions until Main
        // changes the data and replaces this Dock. Only the settled pane can focus.
        if(old==n && pageFocus!=null && !isInTouchMode())pageFocus.requestFocus();
        pageFocus=null;
        if(old!=n){
            tab(n).sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
            pendingStatus=n==2 && a.linked();
        }
        if(pendingStatus)postOnAnimation(status);
        if(n==3)Releases.visible(a);
    }
    // Local coordinates, including scroll offsets and the translation of each pane.
    // A clickable row/button is NOT a horizontal gesture owner. Its normal DOWN is
    // cancelled only after horizontal intent wins, never on a tap or vertical scroll.
    boolean control(View v,int x,int y){
        if(v.getVisibility()!=VISIBLE || x<0 || y<0 || x>=v.getWidth() || y>=v.getHeight())return false;
        if(v instanceof Explore || v instanceof SeekBar || v instanceof HorizontalScrollView || v instanceof EditText)return true;
        if(v instanceof TextView && (((TextView)v).hasSelection() || ((TextView)v).isTextSelectable()))return true;
        if(v instanceof ViewGroup){
            ViewGroup g=(ViewGroup)v;
            for(int i=g.getChildCount()-1;i>=0;i--){
                View child=g.getChildAt(i);
                if(control(child,Math.round(x+g.getScrollX()-child.getX()),Math.round(y+g.getScrollY()-child.getY())))return true;
            }
        }
        return false;
    }
    private void cancelChild(MotionEvent e){
        if(swallowed)return;
        MotionEvent cancel=MotionEvent.obtain(e);cancel.setAction(MotionEvent.ACTION_CANCEL);
        super.dispatchTouchEvent(cancel);cancel.recycle();swallowed=true;
    }
    private void releaseTracker(){if(tracker!=null){tracker.recycle();tracker=null;}}
    private void abandon(MotionEvent e){
        cancelChild(e);eligible=false;releaseTracker();
        if(drag){drag=false;choose(a.page,false);}
    }
    @Override public void onWindowFocusChanged(boolean focus){
        super.onWindowFocusChanged(focus);
        if(!focus && touching && !dead){
            long now=android.os.SystemClock.uptimeMillis();
            MotionEvent cancel=MotionEvent.obtain(now,now,MotionEvent.ACTION_CANCEL,downX,downY,0);
            dispatchTouchEvent(cancel);cancel.recycle();
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        if(dead)return false;
        int what=e.getActionMasked();float x=e.getX(),y=e.getY();
        if(what==MotionEvent.ACTION_DOWN){
            releaseTracker();touching=true;downX=x;downY=y;drag=false;origin=active;
            onBar=bar.inside(x-bar.getLeft(),y-bar.getTop());
            swallowed=!onBar && settle!=null; // never activate a moving page's controls
            eligible=x>edgeLeft && x<getWidth()-edgeRight && (onBar ||
                    !control(deck,Math.round(x-deck.getX()),Math.round(y-deck.getY())));
            if(eligible && !onBar)tracker=VelocityTracker.obtain();
        }
        if(tracker!=null)tracker.addMovement(e);
        if(what==MotionEvent.ACTION_CANCEL || (what==MotionEvent.ACTION_POINTER_DOWN && (eligible || onBar)))abandon(e);
        if(eligible && (what==MotionEvent.ACTION_MOVE || what==MotionEvent.ACTION_UP)){
            float dx=x-downX,dy=y-downY;
            int axis=DockMotion.axis(dx,dy,slop);
            if(onBar && (x<bar.getLeft()-slop || x>bar.getRight()+slop || y<bar.getTop()-slop || y>bar.getBottom()+slop)){
                abandon(e);
            }else if(!drag && axis<0){
                if(onBar)abandon(e);else{eligible=false;releaseTracker();}
            }else if(!drag && axis>0){
                cancelChild(e);cancelSettle();origin=active;drag=true;pageFocus=a.scroll.findFocus();
            }
            if(drag){
                int w=Math.max(1,deck.getWidth());
                move(onBar ? DockMotion.dock(x-bar.getLeft()-bar.getPaddingLeft(),bar.step()) : origin-dx/w);
                if(what==MotionEvent.ACTION_UP){
                    int n=Math.round(active);
                    if(!onBar){
                        tracker.computeCurrentVelocity(1000);
                        n=DockMotion.target(origin,dx,w,tracker.getXVelocity(),a.dp(32),
                                4*ViewConfiguration.get(a).getScaledMinimumFlingVelocity());
                    }
                    drag=false;eligible=false;choose(n,false);
                }
            }
        }
        boolean handled=swallowed || super.dispatchTouchEvent(e);
        if(what==MotionEvent.ACTION_UP || what==MotionEvent.ACTION_CANCEL){
            releaseTracker();touching=eligible=false;
            if(pendingStatus)postOnAnimation(status);
        }
        return handled || eligible || onBar;
    }
    @Override public boolean shouldDelayChildPressedState(){return false;}
    final class Capsule extends LinearLayout {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Capsule(){
            super(a);setOrientation(HORIZONTAL);setGravity(Gravity.CENTER);setPadding(a.dp(7),0,a.dp(7),0);
            setBackground(a.shape(a.tint,36));setMotionEventSplittingEnabled(false);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
            for(int i=0;i<4;i++)addView(new Tab(i),new LinearLayout.LayoutParams(0,a.dp(67),1));
        }
        @Override public boolean shouldDelayChildPressedState(){return false;}
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);info.setClassName(TabWidget.class.getName());
            info.setCollectionInfo(AccessibilityNodeInfo.CollectionInfo.obtain(1,4,false,
                    AccessibilityNodeInfo.CollectionInfo.SELECTION_MODE_SINGLE));
        }
        float step(){return (getWidth()-getPaddingLeft()-getPaddingRight())/4f;}
        boolean inside(float x,float y){float r=getHeight()/2f;return Math.hypot(x-Math.max(r,Math.min(getWidth()-r,x)),y-r)<=r;}
        @Override public boolean dispatchTouchEvent(MotionEvent e){
            if(e.getActionMasked()==MotionEvent.ACTION_DOWN && !inside(e.getX(),e.getY()))return false;
            super.dispatchTouchEvent(e);return true; // rounded corners alone pass through
        }
        protected void dispatchDraw(Canvas c){
            paint.setColor(a.disk);c.drawCircle(getPaddingLeft()+step()*(active+.5f),getHeight()/2f,Math.min(step(),a.dp(51))/2f,paint);
            super.dispatchDraw(c);
        }
    }
    final class Tab extends View {
        final int index;
        final Drawable glyph;
        final DockGlyph parts;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        float phase,pressure=1;
        ValueAnimator motion,press;
        Tab(int i){
            super(a);index=i;parts=new DockGlyph(i);
            glyph=a.getDrawable(new int[]{R.drawable.ic_speed,R.drawable.ic_bar_chart,R.drawable.ic_dns,R.drawable.ic_settings}[i]).mutate();
            setContentDescription(a.heading(i));setFocusable(true);
            setDefaultFocusHighlightEnabled(false);setOnClickListener(v->choose(i,true));
        }
        @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
            super.onInitializeAccessibilityNodeInfo(info);
            info.getExtras().putCharSequence("AccessibilityNodeInfo.roleDescription","Aba");
            info.setCollectionItemInfo(AccessibilityNodeInfo.CollectionItemInfo.obtain(0,1,index,1,false,isSelected()));
        }
        boolean playing(){return motion!=null && motion.isStarted();}
        void end(){
            if(press!=null)press.cancel();
            if(motion!=null)motion.cancel();
            phase=0;pressure=1;setPressed(false);
        }
        void arrive(){
            if(dead || !ValueAnimator.areAnimatorsEnabled() || playing())return;
            phase=0;motion=ValueAnimator.ofFloat(0,1);motion.setDuration(DockGlyph.DURATION[index]);
            motion.setInterpolator(new LinearInterpolator());
            motion.addUpdateListener(v->{phase=(Float)v.getAnimatedValue();invalidate();});
            motion.addListener(new AnimatorListenerAdapter(){
                public void onAnimationEnd(Animator v){
                    if(index==2 && pendingStatus && !dead)postOnAnimation(status);
                }
            });
            motion.start();
        }
        @Override public boolean onTouchEvent(MotionEvent e){
            boolean handled=super.onTouchEvent(e);
            // A scrolling ancestor may postpone a normal View's unpress beyond UP.
            if(e.getActionMasked()==MotionEvent.ACTION_UP || e.getActionMasked()==MotionEvent.ACTION_CANCEL)setPressed(false);
            return handled;
        }
        @Override public void setPressed(boolean pressed){
            if(pressed==isPressed())return;
            super.setPressed(pressed);
            if(press!=null)press.cancel();
            if(dead || !ValueAnimator.areAnimatorsEnabled()){pressure=1;invalidate();return;}
            press=ValueAnimator.ofFloat(pressure,pressed?.935f:1);press.setDuration(210);
            press.setInterpolator(t->DockMotion.spring(t*.210f,1050,.86f));
            press.addUpdateListener(v->{pressure=(Float)v.getAnimatedValue();invalidate();});press.start();
        }
        @Override protected void drawableStateChanged(){super.drawableStateChanged();invalidate();}
        @Override protected void onDraw(Canvas c){
            boolean reduced=!ValueAnimator.areAnimatorsEnabled();
            float f=emphasis(index,active);
            float side=a.dp(25)*(1+.055f*f)*(reduced?1:pressure);
            int ink=Screen.blend(a.accent,a.fg,f);
            paint.setColor(ink);glyph.setTint(ink);glyph.setAlpha(reduced && isPressed()?204:255);
            c.save();c.translate(getWidth()/2f,getHeight()/2f);
            if(isFocused()&&!isInTouchMode())c.drawRoundRect(-a.dp(9),a.dp(16.5f),a.dp(9),a.dp(19.5f),a.dp(2),a.dp(2),paint);
            parts.draw(c,index,glyph,paint,side,reduced?0:phase);c.restore();
        }
    }
}