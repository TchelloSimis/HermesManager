package br.com.tchello.pace;

import android.graphics.*;
import android.view.*;
import android.view.accessibility.*;
import android.widget.*;
import java.util.*;

final class Explore extends View {
    final ActivityRows.Selection activity;
    LinearLayout selection;
    TextView investigate;
    final Main a;
    final Pace p;
    final boolean hours;
    final long from,to,observedFrom;
    final boolean week;
    final Paint b=new Paint(Paint.ANTI_ALIAS_FLAG);
    final float text;
    final NavigableMap<Long,Double> usual;
    final NavigableMap<Long,double[]> future;

    TextView readout;

    float left,right,top,bottom,downX,downY;
    boolean drag,cancelled;
    long cursor=-1,prior=-1;
    Explore(Main m,ActivityRows.Selection series){
        super(m);a=m;p=m.p;activity=series;hours=series!=null;setTag(hours?"activity-hours":"plan-graph");
        observedFrom=Screen.cycle(p);week=!hours&&Screen.hasWeek(p);
        from=hours?series.period.from:Screen.axisStart(p);
        to=hours?series.period.to:week?p.reset:Math.max(from+1,p.t);
        text=android.util.TypedValue.applyDimension(2,a.narrow()?11:12,getResources().getDisplayMetrics());
        usual=!week||a.forecast==null?Collections.emptyNavigableMap():a.forecast.usual.subMap(observedFrom,true,to,true);
        future=hours?Collections.emptyNavigableMap():Screen.projected(p,a.forecast);
        setContentDescription(hours?"Consumo por hora. Toque para filtrar a atividade.":"Saldo por instante");
        if(hours)setStateDescription(hourState());
        setFocusable(true);setOnClickListener(v->{
            if(cursor>=0){
                if(hours){if(cursor<a.now()){a.hour=(int)((cursor-from)/3600);a.show();}else read(cursor);}
                else if(inCycle(cursor))Screen.choose(a,Screen.day(cursor));
                else if(cursor<observedFrom||future.isEmpty()||cursor>future.lastKey())a.explain("Saldo ideal",describe(cursor)+(week?"\n\n"+Screen.idealDetail(a):""));
                else a.explain("Previsão de saldo",describe(cursor)+"\n"+a.forecast.basis);
            }else list();
        });
    }
    void legend(LinearLayout parent){
        if(!hours){
            List<View> items=new ArrayList<>();items.add(key("Saldo",0));
            if(week)items.add(key("Ideal",3));
            if(usual.size()>1)items.add(key(a.forecast.usualProvisional?"Habitual inicial":"Habitual",1));
            if(!future.isEmpty())items.add(key(a.forecast.provisional?"Previsão inicial":"Previsão",2));
            int need=0,available=a.dp(Math.min(506,a.width()-(a.narrow()?32:40)));
            for(View item:items){item.measure(0,0);need+=item.getMeasuredWidth();}
            boolean wrap=need>available;
            LinearLayout row=null;
            for(int i=0;i<items.size();i++){
                if(i==0||wrap&&i%2==0){row=a.box(true);parent.addView(row,-1,-2);}
                if(wrap)a.flex(row,items.get(i));else row.addView(items.get(i));
            }
        }
        boolean stack=a.large()||!hours&&a.width()/a.font()<370;
        selection=a.box(!stack);selection.setTag("plot-selection");readout=a.label("",14,a.fg);
        if(stack)selection.addView(readout,-1,-2);else a.flex(selection,readout);
        LinearLayout buttons=a.box(true);
        investigate=ActivityRows.link(a,"Ver dia  →",this::performClick);buttons.addView(investigate);
        TextView clear=ActivityRows.link(a,"×",()->read(-1));clear.setGravity(Gravity.CENTER);clear.setTextSize(23);clear.setContentDescription("Limpar leitura");
        buttons.addView(clear,a.dp(48),a.dp(48));selection.addView(buttons);selection.setVisibility(GONE);parent.addView(selection,-1,-2);

        readout.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
    }
    boolean inCycle(long t){return t>=observedFrom&&t<=p.t;}
    View key(String name,int style){
        LinearLayout item=a.box(true);item.setPadding(a.dp(5),0,a.dp(5),0);
        item.addView(new View(a){protected void onDraw(Canvas c){
            float y=getHeight()/2f;
            if(style==0&&observedFrom==p.t){text();b.setColor(a.accent);c.drawCircle(getWidth()/2f,y,a.dp(4),b);}
            else if(style==3)dots(c,a.dp(2),y,getWidth()-a.dp(2),y);
            else{stroke(style);Path path=new Path();path.moveTo(0,y);path.lineTo(getWidth(),y);c.drawPath(path,b);}
        }},a.dp(21),a.dp(12));
        TextView title=PaceUI.weight(a.label(name,13,a.muted),480);title.setPadding(a.dp(5),a.dp(2),0,a.dp(2));item.addView(title);
        String type=style==0?(observedFrom==p.t?"ponto, primeira leitura do ciclo":"linha contínua, saldo do plano"):style==1?"traços longos, dias comparáveis":style==2?"traços curtos, faixa prevista":"pontos, ritmo uniforme semanal";
        item.setContentDescription(name+", "+type);
        a.touch(item,Color.TRANSPARENT,14,()->{
            if(style==3)a.explain("Saldo ideal",a.percent(Screen.ideal(p,p.t))+" na leitura de "+Screen.instant(a,p.t)+".\n\n"+Screen.idealDetail(a));
            else if(style==0){
                String first=observedFrom==p.t?"Primeira leitura do ciclo":"Primeira leitura do ciclo · "+Screen.instant(a,observedFrom);
                a.explain("Saldo do plano",a.percent(p.left)+" · "+Screen.instant(a,p.t)+"\n\n"+first);
            }
            else Screen.forecast(a);
        });
        return item;
    }
    // Draw the two endpoints explicitly: a dash phase must not shorten the week.
    void dots(Canvas c,float x0,float y0,float x1,float y1){
        text();b.setColor(Screen.blend(a.fg,a.bg,.36f));
        float density=getResources().getDisplayMetrics().density;
        int count=Math.max(1,(int)Math.round(Math.hypot(x1-x0,y1-y0)/(6*density)));
        for(int i=0;i<=count;i++){
            float f=i/(float)count;c.drawCircle(x0+f*(x1-x0),y0+f*(y1-y0),1.45f*density,b);
        }
    }
    int forecastColor(){return !future.isEmpty()&&future.lastEntry().getValue()[2]>=p.left?a.error:PaceUI.hot(a);}
    void stroke(int type){
        b.reset();b.setAntiAlias(true);b.setStyle(Paint.Style.STROKE);b.setStrokeJoin(Paint.Join.ROUND);b.setStrokeCap(Paint.Cap.ROUND);
        b.setColor(type==1?a.muted:type==2?forecastColor():a.accent);
        float density=getResources().getDisplayMetrics().density;
        b.setStrokeWidth(density*(type==0?3.5f:type==1?2.15f:2.9f));
        if(type>0)b.setPathEffect(new DashPathEffect(type==1?new float[]{12*density,6*density}:new float[]{5*density,5*density},0));
    }
    float x(long t){return left+(right-left)*((t-from)/(float)(to-from));}
    float y(double balance){return bottom-(bottom-top)*(float)Math.max(0,Math.min(1,balance/100));}
    void text(){b.reset();b.setAntiAlias(true);b.setTextSize(text);b.setColor(a.muted);}
    protected void onDraw(Canvas c){
        float w=getWidth(),h=getHeight();axes(w,h);
        if(hours)bars(c,w,h);else curve(c,w,h);
        if(cursor>=from&&cursor<=to){
            text();b.setColor(a.fg);b.setStrokeWidth(a.dp(1.4f));float marker=x(hours?cursor+1800:cursor);
            c.drawLine(marker,top,marker,bottom,b);c.drawCircle(marker,top,a.dp(3),b);
        }
    }
    String hourState(){
        return activity.unit+" por hora · "+new String[]{"Conversas","Agentes","Rotinas","Modelos"}[activity.period.filter]+
            (activity.period.subscription?" · Assinatura":" · Todas as origens")+(a.hour<0?"":" · "+describe(from+a.hour*3600L))+
            ". Ponto na base: sem dados. Traço: zero.";
    }
    double amount(long at){return activity.amount(activity.hours[(int)((at-from)/3600)]);}
    void bars(Canvas c,float w,float h){
        int count=activity.hours.length;left=b.measureText("24h")*.5f;right=w-left;
        double max=0;
        for(long t=from;t<Math.min(to,a.now());t+=3600){double n=amount(t);if(Double.isFinite(n))max=Math.max(n,max);}
        for(int i=0;i<count;i++){
            long t=from+3600L*i;double n=amount(t);
            float x=x(t+1800),r=(right-left)/count*.38f;
            boolean partial=activity.partial(activity.hours[i]);
            if(t>=a.now())continue;
            if(!Double.isFinite(n)){
                b.setColor(a.muted);c.drawCircle(x,bottom-a.dp(1.5f),a.dp(1.2f),b);
            }else{
                float height=n==0?a.dp(1):Math.max(a.dp(2),(bottom-top)*(float)(n/max));
                int selected=cursor>=0?(int)((cursor-from)/3600):a.hour;
                b.setColor(selected<0||selected==i?a.accent:Screen.blend(a.panel,a.accent,.3f));
                float radius=Math.min(r,height/3);
                c.drawRoundRect(x-r,bottom-height,x+r,bottom,radius,radius,b);
                if(partial){b.setColor(a.fg);c.drawCircle(x,bottom-height-a.dp(3),a.dp(1.5f),b);}
            }
        }
        text();b.setTextAlign(Paint.Align.CENTER);
        for(int i=0;i<count-2;i+=6)c.drawText(a.date(from+i*3600L,"H")+"h",x(from+i*3600L),h-b.descent(),b);
        c.drawText("24h",right,h-b.descent(),b);
    }
    static long tick(long from,long to,int i,int n){
        if(i==0)return from;if(i==n)return to;
        long span=to-from;
        if(span>=n*86400L)return from+(span*i/(n*86400L))*86400L;
        return from+span*i/n;
    }
    void axes(float w,float h){
        text();top=hours?a.dp(6):b.getFontSpacing()*.8f;bottom=h-b.getFontSpacing()-a.dp(9);
        left=hours?b.measureText("24h")*.5f:b.measureText("100%")+a.dp(8);
        right=w-(hours?left:a.dp(7));
    }
    String pattern(){return to-from<86400?"HH:mm":a.large()?"dd/MM":"d MMM";}
    protected void onSizeChanged(int w,int h,int oldW,int oldH){super.onSizeChanged(w,h,oldW,oldH);axes(w,h);}
    void curve(Canvas c,float w,float h){
        b.setTextAlign(Paint.Align.RIGHT);
        for(int i=0;i<=100;i+=25){
            b.setColor(Screen.blend(a.bg,a.fg,.12f));b.setStrokeWidth(a.dp(.8f));c.drawLine(left,y(i),right,y(i),b);
            b.setColor(a.muted);c.drawText(i==100?"100%":""+i,left-a.dp(6),y(i)-(b.ascent()+b.descent())/2,b);
        }
        String pattern=pattern();int days=(int)((to-from)/86400);
        int ticks=Math.max(1,Math.min(days>0?Math.min(3,days):3,(int)((right-left)/(b.measureText("28 dez.")+a.dp(14)))));
        b.setTextAlign(Paint.Align.CENTER);
        float previous=-1000;
        for(int i=0;i<=ticks;i++){
            long t=tick(from,to,i,ticks);String date=a.date(t,pattern);float half=b.measureText(date)/2;
            if(i!=0&&i!=ticks&&(x(t)-half<previous+a.dp(4)||x(t)+half>right-b.measureText(a.date(to,pattern))/2-a.dp(4)))continue;
            if(i==ticks&&date.equals(a.date(from,pattern)))continue;
            float center=i==0?left+half:i==ticks?right-half:x(t);
            if(i!=ticks&&center+half>right-b.measureText(a.date(to,pattern))-a.dp(4))continue;
            c.drawText(date,center,h-b.descent()-a.dp(1),b);previous=center+half;
        }
        Path line=new Path(),fill=new Path();long last=-1;
        for(Map.Entry<Long,Double> e:p.used.subMap(observedFrom,true,p.t,true).entrySet()){
            long t=e.getKey();float px=x(t),py=y(100-e.getValue());
            if(last<0||p.breaks.contains(t)){
                if(last>=0){fill.lineTo(x(last),bottom);fill.close();}
                fill.moveTo(px,bottom);line.moveTo(px,py);
                b.setColor(a.accent);c.drawCircle(px,py,a.dp(1.8f),b);
            }else line.lineTo(px,py);
            fill.lineTo(px,py);last=t;
        }
        if(last>=0){fill.lineTo(x(last),bottom);fill.close();b.setColor(Screen.blend(a.bg,a.accent,.095f));c.drawPath(fill,b);}
        Path ref=new Path();last=-1;
        for(Map.Entry<Long,Double> e:usual.entrySet()){
            long t=e.getKey();if(last<0||t-last>3600)ref.moveTo(x(t),y(e.getValue()));else ref.lineTo(x(t),y(e.getValue()));last=t;
        }
        if(week)dots(c,x(p.reset-Pace.WEEK),y(100),x(p.reset),y(0));
        stroke(1);c.drawPath(ref,b);stroke(0);c.drawPath(line,b);drawForecast(c);
        text();if(!future.isEmpty()){
            b.setColor(forecastColor());c.drawCircle(x(future.lastKey()),y(p.left-future.lastEntry().getValue()[1]),a.dp(3),b);
        }
        float now=x(p.t),balance=y(p.left);
        b.setColor(a.bg);c.drawCircle(now,balance,a.dp(6.5f),b);b.setColor(a.accent);c.drawCircle(now,balance,a.dp(5),b);
    }
    // Walk all timestamps in both directions. One closed polygon per supported
    // span prevents seams in a translucent band, even at subpixel cadence.
    void drawForecast(Canvas c){
        long prior=p.t,start=p.t;
        for(long t:future.keySet()){
            if(t-prior>900){if(prior>p.t)segment(c,start,prior);start=t;}
            prior=t;
        }
        if(prior>p.t)segment(c,start,prior);
    }
    void segment(Canvas c,long first,long last){
        // Screen.projected excludes the actual observation. The segment starts
        // there only for painting, never request that excluded key inclusively.
        NavigableMap<Long,double[]> run=future.subMap(first,first!=p.t,last,true);
        if(first==last){
            double[] q=run.get(first);text();b.setColor(forecastColor());b.setStrokeWidth(a.dp(2));
            c.drawLine(x(first),y(p.left-q[0]),x(first),y(p.left-q[2]),b);c.drawCircle(x(first),y(p.left-q[1]),a.dp(3),b);return;
        }
        Path band=new Path(),line=new Path();
        if(first==p.t){band.moveTo(x(p.t),y(p.left));line.moveTo(x(p.t),y(p.left));}
        for(Map.Entry<Long,double[]> e:run.entrySet()){
            long at=e.getKey();float px=x(at);double[] q=e.getValue();
            if(at==first){line.moveTo(px,y(p.left-q[1]));band.moveTo(px,y(p.left-q[0]));}
            else{line.lineTo(px,y(p.left-q[1]));band.lineTo(px,y(p.left-q[0]));}
        }
        for(Map.Entry<Long,double[]> e:run.descendingMap().entrySet())band.lineTo(x(e.getKey()),y(p.left-e.getValue()[2]));
        band.close();text();b.setColor(forecastColor());b.setAlpha(a.dark?61:54);c.drawPath(band,b);stroke(2);c.drawPath(line,b);
    }
    String describe(long t){
        if(hours){
            String amount=t>=a.now()?"hora futura":activity.description(a,activity.hours[(int)((t-from)/3600)]);
            return a.date(t,"HH:mm")+" – "+a.date(Math.min(t+3600,to),"HH:mm")+" · "+amount;
        }
        long at=t;String result;
        if(t<=p.t){
            Map.Entry<Long,Double> sample=p.used.floorEntry(t);
            if(sample==null||sample.getKey()<observedFrom||t-sample.getKey()>Pace.MAX_GAP)result="sem leitura";
            else{at=sample.getKey();result="saldo "+a.percent(100-sample.getValue());}
        }else{
            Map.Entry<Long,double[]> near=future.ceilingEntry(t),low=future.floorEntry(t);
            if(near!=null&&low!=null&&t-low.getKey()<near.getKey()-t)near=low;
            if(near==null||Math.abs(near.getKey()-t)>900)result="sem previsão";
            else{at=near.getKey();result="Previsão "+Screen.interval(a,near.getValue());}
        }
        double ideal=Screen.ideal(p,at);
        return a.date(at,"dd/MM HH:mm")+" · "+result+(Double.isFinite(ideal)?"\nIdeal · "+a.percent(ideal):"");
    }
    void read(long t){
        cursor=t;String value=t<0?"":describe(t);
        readout.setText(value);selection.setVisibility(t<0?GONE:VISIBLE);
        investigate.setVisibility(!hours&&inCycle(t)?VISIBLE:GONE);
        setStateDescription(hours&&t<0?hourState():value);invalidate();if(!hours&&a.dock!=null)a.dock.updateBack();
    }
    long at(float px){
        double f=Math.max(0,Math.min(1,(px-left)/Math.max(1,right-left)));
        if(hours)return from+3600*Math.min(activity.hours.length-1,(long)(f*(to-from)/3600));
        // Preserve exact endpoint hits even at weekly scale. Never snap a
        // position past the final supported horizon back to a forecast.
        if(px==x(p.t))return p.t;
        if(px==x(observedFrom))return observedFrom;
        if(!future.isEmpty()&&px==x(future.lastKey()))return future.lastKey();
        return from+Math.round(f*(to-from));
    }
    public boolean onTouchEvent(MotionEvent e){
        int action=e.getActionMasked();float dx=e.getX()-downX,dy=e.getY()-downY;
        if(action==MotionEvent.ACTION_DOWN){downX=e.getX();downY=e.getY();prior=cursor;cancelled=drag=false;return true;}
        if(action==MotionEvent.ACTION_POINTER_DOWN||action==MotionEvent.ACTION_CANCEL){cancelled=true;read(prior);return true;}
        if(cancelled)return true;
        if(action==MotionEvent.ACTION_MOVE){
            if(!drag&&Math.abs(dx)>ViewConfiguration.get(a).getScaledTouchSlop()&&Math.abs(dx)>Math.abs(dy)){
                drag=true;getParent().requestDisallowInterceptTouchEvent(true);
            }
            if(drag)read(at(e.getX()));
        }
        if(action==MotionEvent.ACTION_UP){
            if(drag||Math.hypot(dx,dy)<=ViewConfiguration.get(a).getScaledTouchSlop()){
                long t=at(e.getX());
                // Make the single observed dot tappable without snapping a drag
                // past the supported forecast, or treating the Ideal as activity.
                if(!hours&&!drag&&observedFrom==p.t&&future.isEmpty()&&Math.hypot(e.getX()-x(p.t),e.getY()-y(p.left))<=a.dp(12))t=p.t;
                read(t);if(hours?t<a.now():!drag&&inCycle(t))performClick();
            }
        }return true;
    }
    boolean step(int by){
        long next=cursor<0?(hours?from:p.t):cursor+(hours?3600L:900L)*by;
        long end=hours?from+(Math.min(to,a.now())-1-from)/3600*3600:to;
        if(!hours&&cursor>=0){
            if(cursor<p.t&&next>p.t||cursor>p.t&&next<p.t)next=p.t;
            if(cursor<observedFrom&&next>observedFrom||cursor>observedFrom&&next<observedFrom)next=observedFrom;
            if(!future.isEmpty()&&cursor<future.lastKey()&&next>future.lastKey())next=future.lastKey();
            if(!future.isEmpty()&&cursor>future.lastKey()&&next<future.lastKey())next=future.lastKey();
        }
        read(Math.max(from,Math.min(end,next)));return true;
    }
    public boolean onKeyDown(int k,KeyEvent e){
        if(k==KeyEvent.KEYCODE_ESCAPE&&cursor>=0){read(-1);return true;}
        if(k==KeyEvent.KEYCODE_DPAD_LEFT||k==KeyEvent.KEYCODE_DPAD_RIGHT)return step(k==KeyEvent.KEYCODE_DPAD_LEFT?-1:1);
        return super.onKeyDown(k,e);
    }
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info){
        super.onInitializeAccessibilityNodeInfo(info);info.setScrollable(true);
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD);info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD);
    }
    public boolean performAccessibilityAction(int op,android.os.Bundle data){
        if(op==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD||op==AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)return step(op==AccessibilityNodeInfo.ACTION_SCROLL_FORWARD?1:-1);
        return super.performAccessibilityAction(op,data);
    }
    void list(){
        List<Long> points=new ArrayList<>();List<String> labels=new ArrayList<>();
        if(hours)for(long t=from;t<Math.min(to,a.now());t+=3600){points.add(t);labels.add(describe(t));}
        else{
            for(long d=Screen.day(observedFrom);d<=Screen.day(p.t);d++){
                long t=Math.max(Screen.start(d),observedFrom);points.add(t);
                labels.add(observedFrom==p.t?describe(t):a.date(t,"dd/MM")+" · "+new Screen.Day(p,d,a.now()).summary(a));
            }
            for(long t:future.keySet())if(t==future.lastKey()||(t-p.t)%21600==0){points.add(t);labels.add(describe(t));}
        }
        a.showDialog(a.alert().setTitle(hours?"Filtrar por hora":future.isEmpty()?"Consumo por dia":"Consumo e previsão")
            .setItems(labels.toArray(new String[0]),(d,i)->{cursor=points.get(i);performClick();}).setNegativeButton("Fechar",null).create());
    }
}