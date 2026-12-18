package br.com.tchello.pace;

import android.app.*;
import android.graphics.*;
import android.view.*;
import android.widget.*;
import android.database.Cursor;
import java.util.*;
import java.time.*;
import java.util.function.IntConsumer;

final class Screen {
    static final int DAY=0,CYCLE=1,ALL=2,UNDATED=3;
    static long start(long day){return LocalDate.ofEpochDay(day).atStartOfDay(Main.SP).toEpochSecond();}
    static long day(long t){return Instant.ofEpochSecond(t).atZone(Main.SP).toLocalDate().toEpochDay();}
    static long cycle(Pace p){return p.cycleStart>0?p.cycleStart:p.begin;}
    // The natural countdown is an estimate, not a reading or an activity boundary.
    // A jump in balance alone says nothing about when the week renews.
    static boolean hasWeek(Pace p){return p.t>0&&p.reset>p.t&&p.reset-p.t<=Pace.WEEK;}
    static long axisStart(Pace p){return hasWeek(p)?Math.min(cycle(p),p.reset-Pace.WEEK):cycle(p);}
    static NavigableMap<Long,double[]> projected(Pace p,Projection f){
        return hasWeek(p)&&f!=null?f.future.subMap(p.t,false,p.reset,true):Collections.emptyNavigableMap();
    }
    static SortedSet<Long> checkpoints(long origin,int[] hours,NavigableMap<Long,double[]> future){
        TreeSet<Long> times=new TreeSet<>();
        for(int h:hours){long t=origin+h*Pace.HOUR;if(future.containsKey(t))times.add(t);}
        // A short forecast can finish before the first journal entry.
        if(!future.isEmpty())times.add(future.lastKey());
        return times;
    }
    static double ideal(Pace p,long t){
        if(!hasWeek(p)||t<p.reset-Pace.WEEK||t>p.reset)return Double.NaN;
        return 100.0*(p.reset-t)/Pace.WEEK;
    }
    static String idealDetail(Main a){
        Pace p=a.p;
        return "Com uso uniforme, o saldo iria de 100% em "+instant(a,p.reset-Pace.WEEK)+
            " a 0% na renovação natural estimada, em "+instant(a,p.reset)+". Não é uma previsão.";
    }
    static int blend(int a,int b,float k){return Color.rgb(Math.round(Color.red(a)*(1-k)+Color.red(b)*k),Math.round(Color.green(a)*(1-k)+Color.green(b)*k),Math.round(Color.blue(a)*(1-k)+Color.blue(b)*k));}
    static LinearLayout card(Main a,int color,int radius,int x,int y){
        LinearLayout l=a.box(false);l.setBackground(a.shape(color,radius));l.setPadding(a.dp(x),a.dp(y),a.dp(x),a.dp(y));a.body.addView(l,-1,-2);return l;
    }
    static LinearLayout panel(Main a){return card(a,a.panel,28,16,12);}
    static TextView center(Main a,LinearLayout parent,String text,int size,int color){TextView t=a.label(text,size,color);t.setGravity(Gravity.CENTER);parent.addView(t,-1,-2);return t;}
    static TextView build(Main a,int page){
        LinearLayout outer=a.body;
        Spread content=new Spread(a,page,outer);outer.addView(content,-1,-2);a.body=content;
        if(page==1 && (a.day<earliest(a)||a.day>day(a.now())))a.day=day(a.now());
        boolean picker=page==1&&a.linked();
        boolean stack=picker && (a.large()||a.width()/a.font()<305);
        LinearLayout head=a.box(!stack);head.setMinimumHeight(a.dp(48));
        TextView h=a.label(a.heading(page),a.narrow()?27:30,a.fg);h.setAccessibilityHeading(true);h.setTypeface(Typeface.create(Typeface.DEFAULT,680,false));h.setLetterSpacing(-.034f);
        if(stack)head.addView(h,-1,-2);else a.flex(head,h);
        if((page==0||page==2)&&a.linked()){
            View refresh=PaceUI.symbol(a,"sync",48);refresh.setContentDescription(page==0?"Atualizar saldo":"Atualizar estado");
            a.touch(refresh,a.panel,24,()->a.request(page==0?"sync":"status"));
            refresh.setEnabled(!a.busy&&!a.testing);if(!refresh.isEnabled())refresh.setAlpha(.55f);
            head.addView(refresh,a.dp(48),a.dp(48));
        }
        if(picker){
            String label=a.scope==DAY?a.date(start(a.day),day(a.now())-a.day>180?"dd/MM/yy":"d 'de' MMM"):new String[]{"","Ciclo atual","Histórico","Sem data"}[a.scope];
            TextView b=a.button(label+"  ▾",false,()->period(a));b.setTextSize(15);b.setContentDescription("Período: "+label+". Alterar data ou intervalo");head.addView(b);
        }
        a.body.addView(head,-1,-2);
        TextView progress=a.line(a.progress,14);progress.setTextColor(a.accent);progress.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        if(a.progress.isEmpty())progress.setVisibility(View.GONE);
        if(!a.message.isEmpty()&&page!=2)a.line(a.message,14).setTextColor(a.error);
        if(page==3)Controls.settings(a);
        else if(!a.linked())PaceUI.start(a,false);
        else if(page==2)a.gateway();
        else if(page==1)a.activity();
        else if(a.p.t>0)a.plan();
        else PaceUI.start(a,true);
        a.body=outer;return progress;
    }
    static String interval(Main a,double[] q){
        double lo=Math.max(0,a.p.left-q[2]),hi=Math.max(0,a.p.left-q[0]);
        return a.number(lo)+"%"+(Math.abs(hi-lo)<.05?"":" a "+a.number(hi)+"%");
    }
    static long earliest(Main a){return Math.min(day(a.now()),Math.max(day(a.s.epoch),day(a.now()-90*Pace.DAY)));}
    static String instant(Main a,long at){return a.date(at,"d MMM 'às' HH:mm");}
    static boolean estimated(Main a){
        double left=a.s.estimatedLeft;long stamp=a.s.estimatedAt;
        return a.p.t>0&&!a.stale()&&left>=0&&left<=a.p.left&&stamp>=a.p.t&&stamp<a.p.reset&&stamp<=a.now();
    }
    static String estimate(Main a){
        return estimated(a)?"Saldo estimado · "+a.percent(a.s.estimatedLeft)+" · "+a.date(a.s.estimatedAt,"dd/MM HH:mm"):"Saldo estimado indisponível";
    }
    static void calibration(Main a){
        LinearLayout box=a.box(false);
        if(a.s.claudeCosts()){
            box.addView(a.label(a.s.estimateStatus.isEmpty()?"Aguardando leituras":a.s.estimateStatus,19,a.fg),-1,-2);
            if(estimated(a))box.addView(a.label(estimate(a),15,a.accent),-1,-2);
            if(a.p.t>0)box.addView(a.label("Saldo observado · "+a.percent(a.p.left)+" · "+instant(a,a.p.t),15,a.muted),-1,-2);
            PaceUI.gap(a,box,8);
            box.addView(a.label("O custo de referência de cada modelo Claude dá pesos diferentes à entrada, à saída e ao cache. A ponte compara esses pesos com as leituras semanais da sua conta. Não é uma cobrança.",15,a.fg),-1,-2);
            box.addView(a.label("A porcentagem aparece em Atividade depois da calibração. O uso fora do Hermes pode ficar sem atribuição.",15,a.muted),-1,-2);
            PaceUI.sheet(a,"Consumo por sessão",box);return;
        }
        box.addView(a.label(estimate(a),19,a.fg),-1,-2);
        box.addView(a.label(PaceUI.signals(a),14,a.muted),-1,-2);
        if(!a.s.estimateStatus.isEmpty())box.addView(a.label(a.s.estimateStatus,15,a.muted),-1,-2);
        if(a.p.t>0)box.addView(a.label("Saldo do plano · "+a.percent(a.p.left)+" · "+instant(a,a.p.t),15,a.fg),-1,-2);
        box.addView(a.label("A estimativa desconta o uso desde a última leitura do plano.",15,a.muted),-1,-2);
        PaceUI.sheet(a,"Estimativa de saldo",box);
    }
    static void plan(Main a){
        Pace p=a.p;boolean stale=a.stale();
        Explore graph=new Explore(a,null);boolean none=graph.future.isEmpty();
        double[] end=graph.future.get(p.reset);long risk=none?0:a.forecast.riskAt;
        String title="Sobra prevista",outlook;int ink=PaceUI.hot(a);
        if(stale){title="Última leitura";outlook=a.date(p.t,"dd/MM · HH:mm");ink=a.muted;}
        else if(p.left<=0){title="Saldo esgotado";outlook=hasWeek(p)?"Até "+a.date(p.reset,"d MMM, HH:mm"):"Atualize";ink=a.error;}
        else if(none){title="Renovação estimada";outlook=hasWeek(p)?a.date(p.reset,"d MMM, HH:mm"):"Não confirmada";ink=a.fg;}
        else if(risk>0){title="Saldo pode acabar";outlook=a.date(risk,"d MMM, HH:mm");ink=a.error;}
        else if(end==null){title="Previsão até";outlook=a.date(graph.future.lastKey(),"d MMM, HH:mm");}
        else outlook=interval(a,end);
        LinearLayout balance=a.box(false),note=a.box(false);
        String amount=a.number(p.left)+"%";
        android.text.SpannableString styled=new android.text.SpannableString(amount);
        styled.setSpan(new android.text.style.RelativeSizeSpan(.65f),amount.length()-1,amount.length(),0);
        TextView big=PaceUI.weight(a.label("",a.narrow()?60:72,a.accent),650);big.setText(styled);big.setLetterSpacing(-.04f);big.setPadding(0,0,0,0);
        TextView cap=a.label(stale?"Saldo desatualizado":"Saldo às "+a.date(p.t,"HH:mm"),14,stale?a.error:a.muted);
        TextView link=a.label(title+"   ›",14,a.fg),answer=a.label(outlook,a.narrow()?19:22,ink);
        int available=a.dp(Math.min(506,a.width()-(a.narrow()?32:40)));
        int need=(int)Math.max(link.getPaint().measureText(link.getText().toString()),answer.getPaint().measureText(outlook))+a.dp(18);
        boolean stack=a.large()||need+cap.getPaint().measureText(cap.getText().toString())>available||need+big.getPaint().measureText(amount)*.76f>available;
        int max=stack?available:available-need;
        if(big.getPaint().measureText(amount)>max)big.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,big.getTextSize()*max/big.getPaint().measureText(amount));
        balance.addView(big,-1,-2);balance.addView(cap,-1,-2);
        link.setGravity(stack?Gravity.START:Gravity.END);answer.setGravity(link.getGravity());note.addView(link,-1,-2);note.addView(answer,-1,-2);
        a.touch(note,Color.TRANSPARENT,18,()->forecast(a));note.setContentDescription(title+". "+outlook+(none?". Sem previsão":"")+". Ver previsão e renovação");
        LinearLayout row=a.box(!stack);a.space(8);
        if(stack){row.addView(balance,-1,-2);PaceUI.gap(a,row,6);row.addView(note,-1,-2);}else{a.flex(row,balance);row.addView(note,need,-2);}
        a.body.addView(row,-1,-2);
        if(estimated(a))a.body.addView(ActivityRows.link(a,estimate(a)+"  ›",()->calibration(a)),-1,-2);
        a.space(10);a.body.addView(graph,-1,a.dp(190));graph.legend(a.body);
        a.space(8);ActivityRows.show(a,cycle(p),p.t+1,true);
    }
    static void forecast(Main a){
        Pace p=a.p;
        if(p.t<=0){a.explain("Previsão indisponível","Sem leitura do plano.");return;}
        LinearLayout box=a.box(false);Projection f=a.forecast;
        NavigableMap<Long,double[]> future=projected(p,f);
        boolean available=!future.isEmpty(),risk=available&&f.riskAt>0;
        String text=!available?"Sem previsão":risk?"Saldo pode acabar em "+instant(a,f.riskAt):"Saldo previsto";
        box.addView(a.label(text,21,risk?a.error:a.accent),-1,-2);
        if(a.stale())box.addView(a.label("Leitura desatualizada",15,a.error),-1,-2);
        if(f!=null)box.addView(a.label(f.basis,15,a.muted),-1,-2);
        if(available){
            for(long t:checkpoints(p.t,a.horizons,future)){double[] q=future.get(t);
                box.addView(a.label((t==p.reset?"Na renovação":instant(a,t))+" · "+interval(a,q),16,a.fg),-1,-2);
            }
            if(!risk)box.addView(a.label("O saldo pode acabar mesmo sem alerta.",14,a.muted),-1,-2);
        }
        PaceUI.gap(a,box,12);box.addView(a.label("Última leitura · "+instant(a,p.t)+" · "+a.number(p.left)+"%",15,a.fg),-1,-2);
        box.addView(a.label(hasWeek(p)&&p.reset>a.now()?"Renovação estimada · "+instant(a,p.reset):"Renovação não confirmada",15,a.fg),-1,-2);
        if(hasWeek(p)){
            PaceUI.gap(a,box,12);
            box.addView(a.label("Ideal na leitura · "+a.percent(ideal(p,p.t)),17,a.fg),-1,-2);
            box.addView(a.label("Ritmo uniforme na semana, não uma previsão.",14,a.muted),-1,-2);
            if(f!=null&&f.usual.size()>1)box.addView(a.label(f.usualProvisional?"Habitual provisório · parte do saldo da última leitura e compara dias completos no mesmo horário.":"Habitual · histórico anterior ao ciclo.",14,a.muted),-1,-2);
        }
        try(Cursor c=a.s.db.rawQuery("SELECT f.issued_at,f.h,f.v,u.t,u.u,f.t,f.due,f.m FROM issued f JOIN usage u ON u.t=(SELECT MIN(t) FROM usage WHERE t BETWEEN f.due AND f.due+360) WHERE f.issued_at>=f.t AND f.issued_at<f.due AND u.t<=? AND u.t<f.renewal AND abs(u.r-f.renewal)<3600 ORDER BY f.t,f.h",new String[]{""+p.t})){
            TreeMap<Integer,Accuracy> stats=new TreeMap<>();long latest=0;String last="";
            while(c.moveToNext()){
                long start=c.getLong(5),read=c.getLong(3);int horizon=c.getInt(1);
                if(!Double.isFinite(p.span(start,read)))continue;
                if(horizon<=0||horizon>168||c.getLong(6)!=start+horizon*Pace.HOUR)continue;
                boolean initial=!c.isNull(7)&&c.getString(7).startsWith("projection-v210:recent-");
                Accuracy bucket=stats.computeIfAbsent(2*horizon+(initial?1:0),h->new Accuracy());
                double predicted=Math.max(0,c.getDouble(2)),seen=100-c.getDouble(4);
                if(read>=latest){latest=read;last="Previsão de "+horizon+" h emitida em "+instant(a,c.getLong(0))+": "+a.percent(predicted)+". Leitura em "+instant(a,read)+": "+a.percent(seen)+".";}
                if(start<bucket.until)continue;
                bucket.until=read;bucket.count++;bucket.error+=Math.abs(predicted-seen);
            }
            if(latest>0){
                PaceUI.gap(a,box,12);box.addView(a.label("Erro médio do saldo",18,a.fg),-1,-2);
                for(Map.Entry<Integer,Accuracy> e:stats.entrySet()){
                    int count=e.getValue().count;
                    box.addView(a.label((e.getKey()%2==1?"Inicial · ":"")+(e.getKey()/2)+" h · "+a.fmt(e.getValue().error/count)+" p.p. · "+count+(count==1?" comparação":" comparações"),15,a.fg),-1,-2);
                }
                box.addView(a.label(last,14,a.muted),-1,-2);
            }
        }
        PaceUI.gap(a,box,12);box.addView(a.button("Atualizar",true,()->{a.dialog.dismiss();a.request("sync");}),-1,-2);
        PaceUI.sheet(a,"Renovação",box);
    }
    static final class Accuracy {long until;int count;double error;}
    static void period(Main a){
        String[] options={"Escolher uma data…","Hoje","Ciclo atual","Todo o histórico datado","Registros sem data","Dias com atividade"};
        a.showDialog(a.alert().setTitle("Período").setItems(options,(d,i)->{
            if(i==0){
                LocalDate l=LocalDate.ofEpochDay(a.day);
                DatePickerDialog picker=new DatePickerDialog(a,a.dark?android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Material_Light_Dialog_Alert,
                    (v,y,m,n)->choose(a,LocalDate.of(y,m+1,n).toEpochDay()),l.getYear(),l.getMonthValue()-1,l.getDayOfMonth());
                picker.getDatePicker().setMinDate(LocalDate.ofEpochDay(earliest(a)).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
                picker.getDatePicker().setMaxDate(LocalDate.ofEpochDay(day(a.now())).atTime(23,59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
                a.showDialog(picker);
            }else if(i==1)choose(a,day(a.now()));
            else if(i==5)ActivityRows.dates(a);
            else{a.scope=i-1;a.hour=-1;a.show();}
        }).setNegativeButton("Cancelar",null).create());
    }
    static void choose(Main a,long d){
        if(d>day(a.now())||d<earliest(a))return;
        a.scope=DAY;a.day=d;a.hour=-1;
        if(a.page==1)a.show();else{a.group=0;a.pos[1]=0;a.go(1);}
    }
    static void tabs(Main a,String[] tabs,int selected,IntConsumer fn){
        // Fit by the actual scaled text advances. A second row beats a clipped destination.
        TextView[] buttons=new TextView[tabs.length];int available=a.dp(Math.min(506,a.width()-(a.narrow()?32:40)));
        int need=a.dp(3)*(tabs.length-1);
        for(int i=0;i<tabs.length;i++){
            final int n=i;
            TextView b=a.button(tabs[n],n==selected,()->{if(n!=selected)fn.accept(n);});buttons[n]=b;
            b.setTextSize(a.narrow()?13:14);b.setMinimumHeight(a.dp(48));b.setSelected(n==selected);
            need+=Math.ceil(b.getPaint().measureText(tabs[n]))+a.dp(12);
        }
        int cols=need<=available?tabs.length:tabs.length==4&&a.font()<1.9?2:1;
        for(int start=0;start<tabs.length;start+=cols){
            LinearLayout row=a.box(true);if(start>0)a.space(4);
            row.setBackground(a.shape(a.panel,28));row.setPadding(a.dp(3),a.dp(3),a.dp(3),a.dp(3));
            for(int i=start;i<start+cols;i++){
                TextView b=buttons[i];boolean on=i==selected;
                b.setPadding(a.dp(4),a.dp(4),a.dp(4),a.dp(4));
                b.setTextColor(on?a.bg:a.fg);
                int index=i;a.touch(b,on?a.accent:Color.TRANSPARENT,26,()->{if(index!=selected)fn.accept(index);});
                row.addView(b,new LinearLayout.LayoutParams(cols<tabs.length?0:-2,-2,1));
            }
            a.body.addView(row,-1,-2);
        }
    }
    static final class Day {
        int count,complete,closed,partial;double total;
        final int duration;
        Day(Pace p,long day){this(p,day,System.currentTimeMillis()/1000);}
        Day(Pace p,long day,long now){
            long until=Math.min(start(day+1),now);
            duration=(int)((start(day+1)-start(day)+3599)/3600);
            for(long h=start(day)/3600;h*3600<until;h++){
                double x=p.observed(h);if(Double.isFinite(x)){total+=x;count++;}
                if((h+1)*3600<=until){
                    closed++;if(Double.isFinite(p.sum(h,1)))complete++;
                    else if(Double.isFinite(x))partial++;
                }
            }
        }
        String coverage(){
            if(closed==0)return "Primeira hora em andamento";
            String result=complete+" de "+closed+" h completas";
            if(partial>0)result+=" · "+partial+(partial==1?" parcial":" parciais");
            return result;
        }
        String summary(Main a){return count==0?"Sem leitura":a.percent(total)+(complete<duration?" parcial":"");}
    }
    static int heat(Main a,double n){return blend(blend(a.bg,a.tint,.8f),a.accent,n==0?.08f:n<4?.29f:n<8?.51f:n<12?.75f:1);}
    static void activity(Main a){
        long today=day(a.now());long end=a.scope==DAY?Math.min(today,a.day+42):today;
        long first=end-Math.floorMod(end+3,7)-12*7;
        a.space(14);CalendarGrid grid=new CalendarGrid(a,first,today);grid.setTag("calendar");a.body.addView(grid,-1,-2);
        grid.legend();
        long from=a.scope==DAY?start(a.day):a.scope==CYCLE?cycle(a.p):a.scope==ALL?1:0;
        long until=a.scope==DAY?start(a.day+1):a.scope==CYCLE?a.p.t+1:a.scope==ALL?Long.MAX_VALUE:1;
        boolean multiple=ActivityRows.multipleAgents(a,from,until);
        if(!multiple&&a.group==1)a.group=0;
        ActivityRows.Selection selected=a.scope==CYCLE&&a.p.t==0?null:new ActivityRows.Selection(a,from,until,false);
        LinearLayout card=card(a,a.panel,28,14,10);
        if(a.scope==DAY){
            if(a.hour>=selected.hours.length)a.hour=-1;
            LinearLayout control=a.box(true);Day stats=new Day(a.p,a.day,a.now());
            LinearLayout middle=a.box(false);
            NavigableMap<Long,Double> samples=a.p.used.subMap(from,true,until,false);
            String sum=stats.count==0?(samples.isEmpty()?a.date(from,"d 'de' MMM"):samples.size()==1?"Saldo · "+a.number(100-samples.firstEntry().getValue())+"%":"Leituras isoladas"):a.number(stats.total)+"% do plano";
            TextView dayAmount=center(a,middle,sum,stats.count>0?19:16,a.fg);
            dayAmount.setContentDescription(stats.count>0?sum+" observado no dia":sum);
            dayAmount.setTypeface(Typeface.create(Typeface.DEFAULT,650,false));dayAmount.setPadding(0,0,0,0);
            String subtitle=a.date(from,"EEEE");
            if(stats.count==0&&samples.size()==1)subtitle+=" · "+a.date(samples.firstKey(),"HH:mm");
            center(a,middle,subtitle,14,a.muted).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            for(int dir:new int[]{-1,1}){
                TextView b=a.button(dir<0?"‹":"›",false,()->choose(a,a.day+dir));b.setBackground(a.shape(a.disk,24));b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,30);b.setPadding(0,0,0,a.dp(3));
                b.setContentDescription(dir<0?"Dia anterior":"Dia seguinte");if(dir>0&&a.day>=today||dir<0&&a.day<=earliest(a)){b.setEnabled(false);b.setAlpha(.4f);}
                control.addView(b,a.dp(48),a.dp(48));if(dir<0)a.flex(control,middle);
            }
            card.addView(control,-1,-2);
            if(stats.complete<stats.duration&&stats.count>0)center(a,card,stats.complete<stats.closed?stats.coverage():"Até "+a.date(a.p.t,"HH:mm"),13,a.muted);
            Explore hours=new Explore(a,selected);
            if(selected.plottable){
                center(a,card,selected.unit+" por hora",13,a.muted);
                card.addView(hours,-1,a.dp(a.large()?104:82));hours.legend(card);
                if(selected.partial)center(a,card,"Ponto sobre a barra: soma parcial",13,a.muted);
            }else if(selected.total!=null&&!selected.untimed){
                center(a,card,selected.unit+" · sem dados por hora",13,a.muted);
            }
            if(selected.untimed)center(a,card,"Intervalos sem hora definida entram só no total do dia.",13,a.muted);
            if(a.hour>=0){
                String reading=hours.describe(from+3600L*a.hour);
                TextView reset=a.button(reading+"   ×",false,()->{a.hour=-1;a.show();});
                reset.setContentDescription(reading+". Limpar filtro de hora");reset.setBackgroundColor(Color.TRANSPARENT);
                card.addView(reset,-1,-2);
            }
        }else{
            if(a.scope==CYCLE&&a.p.t>0){center(a,card,ActivityRows.deltaLabel(a),22,a.fg);
                center(a,card,(from==a.p.t?"Leitura · ":a.date(from,"dd/MM HH:mm")+" a ")+a.date(a.p.t,"dd/MM HH:mm"),14,a.muted);}
            else center(a,card,a.scope==ALL?"Todo o histórico datado":a.scope==UNDATED?"Sem intervalo confirmado":"Sem ciclo medido",18,a.fg);
        }
        if(a.scope!=DAY)card.addView(ActivityRows.link(a,"Ver dia   ›",()->choose(a,a.day)),-1,-2);
        a.space(12);
        if(multiple){
            tabs(a,new String[]{"Conversas","Agentes","Rotinas","Modelos"},a.group,i->{a.group=i;a.show();});
        }else{
            // Persist domain IDs, not transient positions in the shortened strip.

            tabs(a,new String[]{"Conversas","Rotinas","Modelos"},a.group==0?0:a.group-1,
                 i->{a.group=i==0?0:i+1;a.show();});
        }
        if(selected!=null)ActivityRows.show(a,selected);
        if(a.p.t==0&&!a.busy)Controls.command(a,"Sincronizar agora",false,()->a.request("sync"));
    }
}