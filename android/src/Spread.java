package br.com.tchello.pace;

import android.view.*;
import android.widget.*;

/** Fit the chart above the floating dock; the scroll child already has end padding. */
final class Spread extends LinearLayout {
    final Main a;
    final int page;
    final LinearLayout outer;
    int viewport;
    Spread(Main a,int page,LinearLayout outer){
        super(a);this.a=a;this.page=page;this.outer=outer;
        setOrientation(VERTICAL);setGravity(Gravity.TOP|Gravity.CENTER_HORIZONTAL);
        if(outer.getParent() instanceof ScrollView){
            ScrollView pane=(ScrollView)outer.getParent();
            pane.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
                if(viewport!=v.getHeight()){viewport=v.getHeight();post(this::requestLayout);}
            });
        }
    }
    int height(int i){
        View v=getChildAt(i);
        // A live reading can wrap to several lines. It must not resize the plot
        // under a finger or change the scale while the cursor is moving.
        return v.getVisibility()==GONE||"plot-selection".equals(v.getTag())?0:v.getMeasuredHeight();
    }
    protected void onMeasure(int w,int h){
        int safe=viewport>0?viewport:a.dp(getResources().getConfiguration().screenHeightDp);
        int limit=safe-a.dp(98)-outer.getPaddingTop();
        int top=Math.min(a.dp(24),Math.round(safe*.032f));
        if(safe<a.dp(750)&&page==0)top=Math.min(top,a.dp(14));
        top=Math.max(0,top-outer.getPaddingTop());
        if(getPaddingTop()!=top)setPadding(0,top,0,0);
        int plot=-1,summary=-1;
        for(int i=0;i<getChildCount();i++){
            View v=getChildAt(i);LayoutParams lp=(LayoutParams)v.getLayoutParams();lp.topMargin=0;
            if(page==0&&v instanceof Explore){plot=i;lp.height=Math.min(a.dp(a.large()?240:216),Math.max(a.dp(a.large()?210:155),Math.round(MeasureSpec.getSize(w)*.54f)));}
            if("cycle-card".equals(v.getTag()))summary=i;
        }
        super.onMeasure(w,h);
        if(limit<a.dp(280))return;
        if(plot>=0&&summary>plot){
            int end=top;for(int i=0;i<getChildCount();i++)end+=height(i)+((LayoutParams)getChildAt(i).getLayoutParams()).topMargin;
            LayoutParams lp=(LayoutParams)getChildAt(plot).getLayoutParams();
            int fit=Math.max(a.dp(a.large()?205:155),lp.height-Math.max(0,end-limit));
            if(fit<lp.height){lp.height=fit;super.onMeasure(w,h);}
        }
        // Never shove content across the fold. Oversized names, font scaling,
        // progress and a live cursor may change heights while the user scrolls.
    }
}