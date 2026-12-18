package br.com.tchello.pace;

import android.database.Cursor;
import android.graphics.*;
import android.view.*;
import android.widget.*;

/** A single navigable chart, with 48dp alternate controls and a native date selector. */
final class CalendarGrid extends View {
    final Main a;
    final long first,today;
    final Screen.Day[] days=new Screen.Day[91];
    final long[] intervals=new long[91];
    final boolean measured;
    long collected;
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
    float step,left,top,row,downX,downY;
    int tapped=-1;
    CalendarGrid(Main m,long start,long end){
        super(m);a=m;first=start;today=end;
        long now=a.now();boolean seen=false;
        for(int i=0;i<days.length;i++){
            days[i]=new Screen.Day(a.p,first+i,now);
            seen|=days[i].count>0;
        }
        measured=seen;
        if(!measured){
            try(Cursor c=a.s.db.rawQuery("SELECT collected FROM pace2 WHERE single=1",null)){
                if(c.moveToFirst())collected=c.getLong(0);
            }
            // One source per day. A record in the assistant archive may also
            // appear in accounting; never add the two views of the same work.
            load(ActivityRows.accounting(a.s.db));
            load(ActivityRows.assistant(a.s.db));
        }
        setFocusable(true);setContentDescription((measured?"Consumo diário do plano":"Intervalos de atividade por dia")+". Setas para navegar; toque para abrir o seletor de data.");
        int i=(int)(a.day-first);
        if(i>=0&&i<days.length&&a.scope==Screen.DAY){
            String value=measured?days[i].summary(a):intervals[i]==0?"Sem registros":ActivityRows.count(intervals[i])+(intervals[i]==1?" intervalo":" intervalos");
            setStateDescription(a.date(Screen.start(a.day),"EEEE d MMMM")+" · "+value+(!measured&&partial(i)?" · dia parcial":""));
        }
        setOnClickListener(v->{if(tapped>=0){long d=first+tapped;tapped=-1;Screen.choose(a,d);}else Screen.period(a);});
    }
    private void load(String source){
        if(source.isEmpty())return;
        ActivityRows.SetOfRows set=new ActivityRows.SetOfRows(source,Screen.start(first),Screen.start(first+days.length),1,false,false);
        long[] counts=new long[days.length];
        try(Cursor c=a.s.db.rawQuery("SELECT "+set.first+","+set.last+",count(*)"+set.where+" GROUP BY 1,2",set.args)){
            while(c.moveToNext()){
                long d=Screen.day(c.getLong(0));
                if(d==Screen.day(c.getLong(1)))counts[(int)(d-first)]+=c.getLong(2);
            }
        }
        for(int i=0;i<days.length;i++)if(intervals[i]==0)intervals[i]=counts[i];
    }
    boolean partial(int i){
        if(measured)return days[i].count>0&&days[i].complete<days[i].duration;
        long day=first+i;
        return intervals[i]>0&&(day==today||Screen.start(day)<a.s.epoch||Screen.start(day+1)>collected);
    }
    protected void onMeasure(int width,int height){
        int w=MeasureSpec.getSize(width);paint.setTextSize(android.util.TypedValue.applyDimension(2,12,getResources().getDisplayMetrics()));
        left=Math.max(paint.measureText("Dom"),paint.measureText("Qua"))+a.dp(10);top=paint.getFontSpacing()+a.dp(8);
        step=(w-left)/13f;row=Math.max(step,paint.getFontSpacing()*.62f);
        setMeasuredDimension(w,Math.round(top+7*row));
    }
    // Paint the same sample in the legend and in the grid. Equidistant dots
    // close the perimeter without a seam, even on small mdpi squares.
    void tile(Canvas c,float x,float y,float radius,double value,boolean partial,boolean selected){
        float density=getResources().getDisplayMetrics().density;
        float r=selected?radius-1.8f*density:radius,corner=r*.32f;
        paint.setStyle(Paint.Style.FILL);
        if(value>=0){
            int fill=Screen.heat(a,value);paint.setColor(fill);
            c.drawRoundRect(x-r,y-r,x+r,y+r,corner,corner,paint);
            if(partial){
                paint.setColor(Math.abs(Color.luminance(fill)-Color.luminance(a.fg))>Math.abs(Color.luminance(fill)-Color.luminance(a.bg))?a.fg:a.bg);
                float dot=Math.min(1.05f*density,r*.15f),edge=r-dot*1.25f;
                Path path=new Path();path.addRoundRect(x-edge,y-edge,x+edge,y+edge,corner,corner,Path.Direction.CW);
                PathMeasure pm=new PathMeasure(path,true);int n=4*Math.max(2,Math.round(pm.getLength()/(16*dot)));
                float[] point=new float[2];
                for(int j=0;j<n;j++){
                    pm.getPosTan(j*pm.getLength()/n,point,null);c.drawCircle(point[0],point[1],dot,paint);
                }
            }
        }else{
            paint.setColor(a.muted);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(density);
            c.drawRoundRect(x-r+density,y-r+density,x+r-density,y+r-density,corner,corner,paint);
        }
        if(selected){
            float edge=radius+.25f*density;
            paint.setStyle(Paint.Style.STROKE);paint.setColor(a.fg);paint.setStrokeWidth(1.65f*density);
            c.drawRoundRect(x-edge,y-edge,x+edge,y+edge,edge*.4f,edge*.4f,paint);
        }
        paint.setStyle(Paint.Style.FILL);
    }
    void legend(){
        LinearLayout line=a.box(true);line.setMinimumHeight(a.dp(48));
        line.addView(new View(a){protected void onDraw(Canvas c){tile(c,getWidth()/2f,getHeight()/2f,getWidth()*.45f,4,true,false);}},a.dp(19),a.dp(19));
        TextView label=a.label(" Parcial",13,a.accent);a.flex(line,label);
        line.addView(a.label((measured?"0%":"1")+"  ",13,a.muted));
        for(int value:new int[]{0,1,4,8,12}){
            if(!measured&&value==0)continue;
            View sw=new View(a);sw.setBackground(a.shape(Screen.heat(a,value),3));
            line.addView(sw,a.dp(a.large()?10:14),a.dp(a.large()?10:14));line.addView(new View(a),a.dp(3),1);
        }
        line.addView(a.label(measured?"12%+":"12+",13,a.muted));
        String title=measured?"Consumo observado":"Intervalos de atividade";
        String scale=measured?"Percentual do plano medido no dia, antes dos filtros: 0%, abaixo de 4%, de 4% a menos de 8%, de 8% a menos de 12% e a partir de 12%.":
            "Intervalos registrados por dia, antes dos filtros: 1 a 3, 4 a 7, 8 a 11 e 12 ou mais. Não indicam consumo do plano.";
        String help=scale+"\n\nContorno pontilhado: dia parcial\nBorda externa: seleção\nQuadrado vazio: sem "+(measured?"leitura":"registros")+"\nPonto: fora do histórico\nEspaço em branco: futuro";
        line.setContentDescription(title+". Escala e símbolos do calendário, incluindo dia parcial");
        a.touch(line,Color.TRANSPARENT,12,()->a.explain(title,help));a.body.addView(line,-1,-2);
        if(!measured)Screen.center(a,a.body,"Intervalos de atividade por dia",13,a.muted);
    }
    protected void onDraw(Canvas c){
        paint.setColor(a.muted);String[] labels={"Seg","","Qua","","Sex","","Dom"};
        for(int i=0;i<7;i++)c.drawText(labels[i],0,top+row*(i+.5f)-(paint.ascent()+paint.descent())/2,paint);
        float last=-1;String prior="";
        for(int i=0;i<13;i++){
            String raw=a.date(Screen.start(first+7*i),"MMM").replace(".","");
            String month=Character.toUpperCase(raw.charAt(0))+raw.substring(1);
            if(!prior.equals(month)){
                float x=Math.min(left+i*step,getWidth()-paint.measureText(month));
                if(x>last){c.drawText(month,x,-paint.ascent()+a.dp(1),paint);last=x+paint.measureText(month)+a.dp(7);}
                prior=month;
            }
        }
        float r=step/2-a.dp(1.5f);long earliest=Screen.earliest(a);
        for(int i=0;i<days.length&&first+i<=today;i++){
            float x=left+step*(i/7+.5f),y=top+row*(i%7+.5f);
            if(first+i<earliest){paint.setColor(a.tint);c.drawCircle(x,y,a.dp(1.3f),paint);continue;}
            double value=measured?(days[i].count>0?days[i].total:-1):(intervals[i]>0?intervals[i]:-1);
            tile(c,x,y,r,value,partial(i),first+i==a.day&&a.scope==Screen.DAY);
        }
    }
    public boolean onTouchEvent(MotionEvent e){
        switch(e.getActionMasked()){
            case MotionEvent.ACTION_DOWN:downX=e.getX();downY=e.getY();tapped=-1;return true;
            case MotionEvent.ACTION_POINTER_DOWN:case MotionEvent.ACTION_CANCEL:downX=-10000;return true;
            case MotionEvent.ACTION_UP:
                if(Math.hypot(e.getX()-downX,e.getY()-downY)<=ViewConfiguration.get(a).getScaledTouchSlop()&&downX>=left&&downY>=top&&downY<top+7*row){
                    tapped=(int)((downX-left)/step)*7+(int)((downY-top)/row);
                    if(tapped<91&&first+tapped<=today&&first+tapped>=Screen.earliest(a))performClick();tapped=-1;
                }
        }return true;
    }
    public boolean onKeyDown(int k,KeyEvent e){
        int change=k==KeyEvent.KEYCODE_DPAD_LEFT?-7:k==KeyEvent.KEYCODE_DPAD_RIGHT?7:k==KeyEvent.KEYCODE_DPAD_UP?-1:k==KeyEvent.KEYCODE_DPAD_DOWN?1:0;
        if(change==0)return super.onKeyDown(k,e);
        if(a.day+change<=today&&a.day+change>=Screen.earliest(a)){Screen.choose(a,a.day+change);View next=a.body.findViewWithTag("calendar");if(next!=null)next.requestFocus();}
        return true;
    }
}
