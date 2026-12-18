package br.com.tchello.pace;

import android.app.*;
import android.database.*;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.*;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;

/** One accounting source per ranking. Assistant events are a separate, non-additive view. */
final class ActivityRows {
    static final String[] FIELDS={"calls","inp","outp","rd","wr","reason"};
    static final String[] LABELS={"Chamadas","Entrada","Saída","Cache lido","Cache gravado","Raciocínio"};
    static final String[] METRICS={"Chamadas","Tokens de entrada","Tokens de saída","Cache lido","Cache gravado","Raciocínio","Registros do assistente"};
    static final int EVENTS=6,WEEKLY=7,PER_PAGE=18;
    static String compact(long n){
        if(n<10000)return count(n);
        double factor=n<999950?1000:n<999950000?1e6:1e9;
        double scaled=Math.round(n*10.0/factor)/10.0;
        String unit=factor==1000?"mil":factor==1e6?(scaled==1?"milhão":"milhões"):(scaled==1?"bilhão":"bilhões");
        return String.format(Main.PT,scaled==Math.floor(scaled)?"%,.0f":"%,.1f",scaled)+" "+unit;
    }
    static String name(String agent){
        if(agent==null||agent.isEmpty())return "Agente não informado";
        return Character.toUpperCase(agent.charAt(0))+agent.substring(1);
    }
    static String key(String a,String id){return "local_name:"+a+":"+id;}
    // Metadata only. Never fall back to a message, argument or identifier.
    // Drop the whole label rather than leaving a piece of a credential on screen.
    private static final java.util.regex.Pattern PRIVATE=java.util.regex.Pattern.compile(
        "(?iu)(?:https?://|www\\.|(?:senha|password|passwd|secret|api[_ -]?key|token|authorization|cookie|bearer|chave privada)\\s*[:= ]\\s*\\S+|"
        +"(?:sk-|gh[pousr]_|github_pat_|xox[baprs]-|AKIA|AIza)[\\w-]{8,}|[a-z0-9._%+-]+@[a-z0-9.-]+\\.[a-z]{2,}|"
        +"[\\w-]{30,}|(?:\\d[ ()+.-]*){10,}|-----BEGIN|eyJ[\\w-]+\\.[\\w-]+\\.|[\\r\\n])");
    static String safe(String raw){
        if(raw==null||raw.length()>512||PRIVATE.matcher(raw).find())return "";
        return raw.replaceAll("[\\p{Cc}\\p{Cf}]","").trim().replaceAll("\\s+"," ");
    }
    static String alias(Main a,String agent,String id){return safe(a.s.pref.getString(key(agent,id),""));}
    static String label(Main a,String agent,String id){
        String chosen=alias(a,agent,id);
        return chosen.isEmpty()?safe(a.s.title(agent,id)):chosen;
    }
    static String channel(Main a,String agent,String id){return safe(a.s.channel(agent,id));}
    static String count(long n){return String.format(Main.PT,"%,d",n);}
    static boolean exists(SQLiteDatabase db,String table){
        return DatabaseUtils.longForQuery(db,"SELECT count(*) FROM sqlite_master WHERE type IN ('table','view') AND name=?",new String[]{table})>0 &&
            DatabaseUtils.longForQuery(db,"SELECT EXISTS(SELECT 1 FROM "+table+")",null)!=0;
    }
    static String accounting(SQLiteDatabase db){return exists(db,"ledger")?"ledger":exists(db,"detail")?"detail":"";}
    static String assistant(SQLiteDatabase db){return exists(db,"archive")?"archive":exists(db,"act")?"act":"";}
    // -1 means the selected source has no activity in this range. Stop on the
    // second distinct profile: models and delegated sessions are not agents.
    static int agentMode(SQLiteDatabase db,String table,long from,long to,boolean subscription){
        if(table.isEmpty())return -1;
        SetOfRows rows=new SetOfRows(table,from,to,1,false,subscription);
        try(Cursor c=db.rawQuery("SELECT DISTINCT a"+rows.where+" LIMIT 2",rows.args)){
            return c.moveToFirst()?(c.moveToNext()?1:0):-1;
        }
    }
    static boolean multipleAgents(Main a,long from,long to){
        SQLiteDatabase db=a.s.db;
        if(a.metric!=EVENTS){
            int mode=agentMode(db,accounting(db),from,to,a.subscription);
            if(mode>=0||a.subscription||a.metric>=0)return mode==1;
        }
        return from!=0 && !a.subscription && agentMode(db,assistant(db),from,to,false)==1;
    }
    static final class SetOfRows {
        final String source,where,group,first,last,model;
        final String[] args;
        final int filter;
        final boolean events,ledger,preview,subscription;
        final long from,to;
        // This ranking owns its page cursor. Never renumber already visible rows.
        final Map<String,Integer> fallbackCounts=new HashMap<>();
        SetOfRows(String name,long from,long to,int type,boolean home,boolean subscription){
            this(name,from,to,type,home,subscription,false);
        }
        private SetOfRows(String name,long from,long to,int type,boolean home,boolean subscription,boolean hourly){
            this.subscription=subscription;this.from=from;this.to=to;
            filter=type;preview=home;source=name;events=name.equals("archive")||name.equals("act");ledger=name.equals("ledger");
            first=ledger?"first_at":"t";last=ledger?"last_at":"t";
            model=name.equals("act")?"'Sem modelo'":"coalesce(nullif(model,''),'Sem modelo')";
            group=type==1?"a":type==3?model:"a,id,k";
            String kind=type==0?" AND k='chat'":type==2?" AND k='rotina'":"";
            String match;
            if(from==0&&to==1){match="t=0";args=new String[0];}
            else{
                // A multi-day interval is never allocated to a day. It may fit a whole cycle.
                match=ledger?"first_at>=? AND last_at>=first_at AND last_at<?"+(to==Long.MAX_VALUE?" AND t>0":"")+(hourly?" AND span='hour' AND t>0":""):"t>=? AND t<?";
                args=new String[]{String.valueOf(from),String.valueOf(to)};
            }
            where=" FROM "+source+" WHERE "+match+kind+(subscription?(events?" AND 0":" AND origin='assinatura'"):"");
        }
        SetOfRows hour(int index){
            long at=from+index*3600L;
            return new SetOfRows(source,at,Math.min(at+3600,to),filter,false,subscription,true);
        }
        // Keep unplaceable intervals in the daily total, never in a bar. Use
        // the local day's origin (not a UTC hour number) for both endpoints.
        String hoursSql(){
            String bucket="("+first+"-"+from+")/3600";
            if(ledger)bucket="CASE WHEN span='hour' AND t>0 AND "+bucket+"=(last_at-"+from+")/3600 THEN "+bucket+" ELSE -1 END";
            return select()+","+bucket+" AS slot"+where+" GROUP BY slot";
        }
        String select(){
            StringBuilder sql=new StringBuilder("SELECT min(a),min(id),min(k),min(").append(model).append("),min(").append(first).append("),max(").append(last).append("),count(*)");
            for(String f:FIELDS){String x=events?(f.equals("calls")?"n":"NULL"):f;sql.append(",sum(").append(x).append("),count(").append(x).append(")");}
            sql.append(",count(distinct ").append(model).append(")");
            sql.append(events?",'',0":",min(origin),count(distinct origin)");
            sql.append(",count(distinct a),count(distinct id)");
            // Only the ledger has a weekly estimate. A missing component makes
            // the group unknown, not a lower, seemingly precise percentage.
            sql.append(ledger?",CASE WHEN count(pp)=count(*) AND min(pp)>=0 AND sum(pp)<=100 AND min(CASE WHEN origin='assinatura' THEN 1 ELSE 0 END)=1 THEN sum(pp) END":",NULL");
            return sql.toString();
        }
        String rowMatch(){return filter==1?" AND a=?":filter==3?" AND "+model+"=?":" AND a=? AND id=? AND k=?";}
        String[] rowArgs(Row row){
            List<String> p=new ArrayList<>(Arrays.asList(args));
            if(filter==3)p.add(row.model);else{p.add(row.agent);if(filter!=1){p.add(row.id);p.add(row.kind);}}
            return p.toArray(new String[0]);
        }
        String rank(int metric,int offset,int limit){
            int order=events?8:metric==WEEKLY?25:8+metric*2;
            return select()+where+" GROUP BY "+group+" ORDER BY "+order+" DESC,8 DESC,6 DESC,1,2,3,4 LIMIT "+limit+" OFFSET "+offset;
        }
    }
    static final class Row {
        final String agent,id,kind,model,origin;
        final long first,last,n;
        final double pp;
        final int models,origins,agents,roots;
        final long[] values=new long[6],known=new long[6];
        Row(Cursor c){
            pp=c.isNull(24)?Double.NaN:c.getDouble(24);
            agent=c.getString(0);id=c.getString(1);kind=c.getString(2);model=c.getString(3);first=c.getLong(4);last=c.getLong(5);n=c.getLong(6);
            for(int i=0;i<6;i++){values[i]=c.getLong(7+i*2);known[i]=c.getLong(8+i*2);}
            models=c.getInt(19);origin=c.getString(20);origins=c.getInt(21);agents=c.getInt(22);roots=c.getInt(23);
        }
        int metric(int chosen){
            if(chosen>=0&&chosen<6)return chosen;
            for(int i:new int[]{2,0,1,3,4,5})if(values[i]>0)return i;
            for(int i:new int[]{2,0,1,3,4,5})if(known[i]>0)return i;
            return 0;
        }
        String value(int metric,boolean shortForm){
            if(known[metric]==0)return "—";
            return (shortForm?compact(values[metric]):count(values[metric]))+(known[metric]<n?"*":"");
        }
        String modality(){return origins>1?origins+" origens":"não confirmado".equals(origin)?"origem incerta":origin;}
        String models(){return models>1?models+" modelos":model;}
        String title(Main a,SetOfRows source){
            if(source.filter==1)return name(agent);
            if(source.filter==3)return model;
            String custom=label(a,agent,id);if(!custom.isEmpty())return custom;
            String place=channel(a,agent,id);
            boolean generic="chat".equals(kind)&&(place.isEmpty()||place.equalsIgnoreCase("Conversa"));
            String who=generic?"Conversa":place.isEmpty()?name(agent):place+" · "+name(agent);
            if("rotina".equals(kind)&&place.isEmpty())who="Rotina · "+who;
            if(first>0){
                boolean multi=generic||source.preview||source.to-source.from>86400;
                who+=" · "+a.date(first,multi?"dd/MM HH:mm":"HH:mm");
                if(!multi&&last/60>first/60&&source.ledger)who+="–"+a.date(last,"HH:mm");
            }
            if(first<=0&&(generic||place.isEmpty()))who+=" · sem horário";
            return who;
        }
        String counters(SetOfRows set){
            if(set.events)return "Registros do assistente: "+count(values[0]);
            StringBuilder msg=new StringBuilder();boolean partial=false;
            for(int i=0;i<6;i++)if(known[i]>0){
                if(msg.length()>0)msg.append("\n");msg.append(LABELS[i]).append(": ").append(value(i,false));
                partial|=known[i]<n;
            }
            if(partial)msg.append("\n* Soma parcial");return msg.toString();
        }
    }
    static Row totals(Main a,SetOfRows set){
        if(set.source.isEmpty())return null;
        try(Cursor c=a.s.db.rawQuery(set.select()+set.where,set.args)){return c.moveToFirst()&&c.getLong(6)>0?new Row(c):null;}
    }
    static void apply(Main a,int metric,boolean sub){
        a.metric=metric;a.subscription=sub;
        a.s.pref.edit().putBoolean("subscription_only",sub).putInt("usage_metric",metric).apply();a.show();
    }
    static TextView link(Main a,String label,Runnable tap){
        TextView b=a.label(label,14,a.accent);b.setTypeface(Typeface.create(Typeface.DEFAULT,550,false));
        a.touch(b,Color.TRANSPARENT,12,tap);return b;
    }
    static void options(Main a,SetOfRows source,Row total,boolean hasArchive,boolean shares){
        LinearLayout body=a.box(false);
        for(boolean sub:new boolean[]{true,false}){
            TextView choice=link(a,(a.subscription==sub?"✓  ":"")+(sub?"Assinatura":"Todas as origens"),()->{
                if(a.dialog!=null)a.dialog.dismiss();apply(a,a.metric,sub);
            });choice.setSelected(a.subscription==sub);body.addView(choice,-1,-2);
        }
        body.addView(a.label("Ordenar por",18,a.fg),-1,-2);
        for(int i=-1;i<=WEEKLY;i++){
            final int idx=i;if(i!=a.metric&&(i==EVENTS&&!hasArchive||i==WEEKLY&&!shares))continue;
            LinearLayout line=a.box(true);String name=i<0?"Automático":i==WEEKLY?"Uso semanal estimado":METRICS[i];
            a.flex(line,a.label((i==a.metric?"✓  ":"")+name,15,i==a.metric?a.accent:a.fg));
            if(!a.large()&&i>=0&&i<EVENTS&&total!=null&&!source.events)line.addView(a.label(total.value(i,true),14,a.muted));
            line.setSelected(i==a.metric);a.touch(line,Color.TRANSPARENT,10,()->{
                if(a.dialog!=null)a.dialog.dismiss();apply(a,idx,a.subscription);
            });body.addView(line,-1,-2);
        }
        PaceUI.sheet(a,"Origem e métrica",body);
    }
    static boolean available(Main a,SetOfRows set){
        if(!set.ledger||set.from<=0||set.to==Long.MAX_VALUE||a.p.t==0||set.to<=set.from)return false;
        // A day spanning two renewals does not have a single weekly denominator.
        Long first=a.p.used.ceilingKey(set.from),last=a.p.used.floorKey(set.to-1);
        if(first==null||last==null||first>last||a.p.used.size()<2)return false;
        if(first<Screen.cycle(a.p)&&last>=Screen.cycle(a.p))return false;
        if(first<Screen.cycle(a.p)&&a.p.breaks.higher(first)!=null&&a.p.breaks.higher(first)<=last)return false;
        try(Cursor c=a.s.db.rawQuery(set.rank(WEEKLY,0,1),set.args)){return c.moveToFirst()&&!c.isNull(24);}
    }
    static String weekly(Main a,double pp){return a.number(pp)+"%";}
    static double delta(Main a){
        Pace p=a.p;long start=Screen.cycle(p);
        return p.t>start?p.span(start,p.t):Double.NaN;
    }
    static String deltaLabel(Main a){
        double n=delta(a);return Double.isFinite(n)?weekly(a,n)+" desde a primeira leitura":a.p.t==Screen.cycle(a.p)?"Saldo · "+a.number(a.p.left)+"%":"Leituras parciais";
    }
    static void reconcile(Main a,LinearLayout list){
        double n=delta(a);String text=deltaLabel(a);
        String detail="O saldo do plano inclui o uso anterior à primeira leitura do ciclo.";
        if(Double.isFinite(n)){
            detail+="\n\n"+text+" · "+Screen.instant(a,Screen.cycle(a.p));
            // Exactly one population, once: not the sum of overlapping rankings.
            try(Cursor c=a.s.db.rawQuery("SELECT sum(pp),min(pp) FROM ledger WHERE first_at>? AND last_at<=? AND last_at>=first_at AND origin='assinatura'",new String[]{""+Screen.cycle(a.p),""+a.p.t})){
                if(c.moveToFirst()&&!c.isNull(0)&&c.getDouble(1)>=0&&c.getDouble(0)<=n){
                    double assigned=c.getDouble(0);String rest=weekly(a,n-assigned);
                    text=weekly(a,n)+" observados · "+rest+" sem atribuição";
                    detail+="\n\nUso atribuído estimado: "+weekly(a,assigned)+"\nSem atribuição: "+rest;
                }
            }
        }else detail+="\n\nSem leituras contínuas para calcular o consumo total.";
        String message=detail+"\n\nAs estimativas usam o limite semanal inteiro, não a proporção de tokens. Agentes e modelos agrupam os mesmos trabalhos.";
        TextView b=link(a,text+"   ›",()->a.explain("Uso no ciclo",message));b.setTextColor(a.muted);list.addView(b,-1,-2);
    }
    // Resolve once for the whole period. Hour selection only narrows the list;
    // it must not run the automatic choice on a different population.
    static final class Selection {
        final SetOfRows period;
        final Row total;
        final boolean shares,hasArchive;
        final int metric;
        final String unit;
        final Row[] hours;
        boolean untimed,partial,plottable;
        Selection(Main a,long from,long until,boolean preview){
            int group=preview?0:a.group;
            String archive=from==0?"":assistant(a.s.db);
            hasArchive=!archive.isEmpty();
            SetOfRows data=new SetOfRows(accounting(a.s.db),from,until,group,preview,a.subscription);
            Row counters=totals(a,data);
            shares=available(a,data);
            boolean events=a.metric==EVENTS||(a.metric<0&&!a.subscription&&hasArchive&&counters==null);
            period=events?new SetOfRows(archive,from,until,group,preview,a.subscription):data;
            total=events?totals(a,period):counters;
            metric=a.metric>=0?a.metric:total==null?-1:events?EVENTS:shares?WEEKLY:total.metric(-1);
            unit=metric<0?"Métrica automática":metric==WEEKLY?"Uso semanal estimado":METRICS[metric];
            hours=new Row[!preview&&a.scope==Screen.DAY?(int)((until-from+3599)/3600):0];
            if(hours.length==0||total==null)return;
            try(Cursor c=a.s.db.rawQuery(period.hoursSql(),period.args)){
                while(c.moveToNext()){
                    int i=c.getInt(25);
                    if(i<0){untimed=true;continue;}
                    hours[i]=new Row(c);
                    plottable|=Double.isFinite(amount(hours[i]));
                    partial|=partial(hours[i]);
                }
            }
        }
        int column(){return metric==EVENTS?0:metric;}
        boolean partial(Row r){return r!=null&&metric>=0&&metric!=WEEKLY&&r.known[column()]>0&&r.known[column()]<r.n;}
        double amount(Row r){
            if(r==null||metric<0)return Double.NaN;
            if(metric==WEEKLY)return shares?r.pp:Double.NaN;
            return r.known[column()]==0?Double.NaN:r.values[column()];
        }
        String value(Main a,Row r,boolean shortForm){
            if(!Double.isFinite(amount(r)))return "—";
            return metric==WEEKLY?weekly(a,r.pp):r.value(column(),shortForm);
        }
        String description(Main a,Row r){
            return !Double.isFinite(amount(r))?"Sem dados · "+unit:
                value(a,r,false).replace("*","")+" "+unit+(partial(r)?", soma parcial":"");
        }
    }
    static boolean show(Main a,long from,long until,boolean preview){
        return show(a,new Selection(a,from,until,preview));
    }
    static boolean show(Main a,Selection s){
        LinearLayout list=a.body;
        boolean selected=a.hour>=0&&a.hour<s.hours.length;
        SetOfRows set=selected?s.period.hour(a.hour):s.period;
        Row all=selected?s.hours[a.hour]:s.total;
        boolean preview=set.preview,percent=s.metric==WEEKLY;
        String unit=s.unit;
        String origin=a.subscription?"Assinatura":"Todas";
        if(preview){
            LinearLayout heading=a.box(true);heading.setTag("cycle-card");
            TextView title=a.label("Conversas",a.large()?18:21,a.fg);title.setAccessibilityHeading(true);a.flex(heading,title);
            TextView more=link(a,"Ver tudo  →",()->{a.scope=Screen.CYCLE;a.group=0;a.hour=-1;a.pos[1]=0;a.go(1);});
            more.setContentDescription("Ver toda a atividade do ciclo");heading.addView(more);list.addView(heading,-1,-2);
            if(all!=null)list.addView(a.label(percent?"Uso estimado do limite semanal":unit+(a.subscription?" · assinatura":" · todas as origens"),14,a.muted),-1,-2);
        }else{
            LinearLayout controls=a.box(!a.large());
            Runnable change=()->options(a,set,all,s.hasArchive,s.shares);
            TextView metricLink=link(a,unit+"  ▾",change);metricLink.setTag("usage-metric");
            String value=s.value(a,all,true);
            TextView totalView=a.label(value,15,a.fg);totalView.setTag("usage-total");
            totalView.setContentDescription(s.description(a,all));
            totalView.setPadding(0,0,a.dp(8),0);
            TextView scope=link(a,origin+"  ▾",()->PaceUI.choice(a,"Origem",new String[]{"Todas as origens","Assinatura"},a.subscription?1:0,i->apply(a,a.metric,i==1)));scope.setTag("usage-origin");scope.setMinimumWidth(a.dp(48));scope.setGravity(Gravity.END|Gravity.CENTER_VERTICAL);
            if(a.large()||a.narrow()||a.font()>1.06f||value.length()>8){
                controls.setOrientation(LinearLayout.VERTICAL);controls.addView(metricLink,-1,-2);LinearLayout row=a.box(true);
                a.flex(row,totalView);row.addView(scope);controls.addView(row,-1,-2);
            }else{
                a.flex(controls,metricLink);controls.addView(totalView);controls.addView(scope);
            }
            list.addView(controls,-1,-2);
        }
        if(all==null||(percent?!s.shares:!Double.isFinite(s.amount(all)))){
            String empty=percent?"Estimativa semanal indisponível":all!=null?"Métrica não informada":a.subscription&&s.metric==EVENTS?"Registros do assistente não informam a origem":a.subscription?"Sem uso confirmado da assinatura":preview?"Sem registros no ciclo":"Sem registros";
            list.addView(a.label(empty,15,a.muted),-1,-2);
            if(!preview&&a.subscription)list.addView(link(a,"Ver todas as origens",()->apply(a,a.metric,false)),-1,-2);
            if(preview&&a.p.t>Screen.cycle(a.p))reconcile(a,list);
            return false;
        }
        if(percent&&!Double.isFinite(all.pp))list.addView(a.label("Sem estimativa para o total",14,a.muted),-1,-2);
        if(s.partial(all))list.addView(a.label("* Soma parcial",14,a.muted),-1,-2);
        render(a,list,set,s,0,list.getChildCount());
        if(preview&&a.p.t>Screen.cycle(a.p))reconcile(a,list);
        if(!preview){
            TextView summary=link(a,"Totais do período   ›",()->a.explain("Totais do filtro",(percent?s.description(a,all)+"\n":"")+all.counters(set)+attribution(a,set)));
            list.addView(summary,-1,-2);
        }
        return true;
    }
    static String attribution(Main a,SetOfRows set){
        return set.events?"\n\nRegistros do assistente não são chamadas ao modelo.":"\n\nOs percentuais são estimativas do limite semanal, não proporções de tokens.";
    }
    static void render(Main a,LinearLayout list,SetOfRows set,Selection s,int offset,int insert){
        int limit=set.preview?3:PER_PAGE;
        try(Cursor c=a.s.db.rawQuery(set.rank(s.column(),offset,limit+1),set.args)){
            while(c.moveToNext()&&c.getPosition()<limit){
                Row row=new Row(c);LinearLayout button=a.box(false);
                LinearLayout line=a.box(true);String main=row.title(a,set);
                String amount=s.value(a,row,true);
                TextView title=PaceUI.weight(a.label(main,16,a.fg),500);
                TextView number=PaceUI.weight(a.label(amount,15,a.accent),620);number.setPadding(a.dp(8),0,0,0);
                button.setTag("usage-row");title.setTag("usage-title");number.setTag("usage-value");
                number.setContentDescription(s.description(a,row));
                boolean stacked=a.large()||number.getPaint().measureText(amount)>a.dp(a.width()*.35f);
                if(set.preview&&!stacked){
                    String place=channel(a,row.agent,row.id).toLowerCase(Main.PT);
                    View v=PaceUI.symbol(a,place,38);
                    if(!place.isEmpty())v.setContentDescription(place);line.addView(v,a.dp(38),a.dp(38));PaceUI.gap(a,line,10);
                }
                if(stacked){
                    button.addView(title,-1,-2);number.setPadding(0,0,0,0);line.addView(number,-1,-2);
                }else{a.flex(line,title);line.addView(number);}
                line.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);button.addView(line,-1,-2);

                if((set.filter==0||set.filter==2)&&set.fallbackCounts.merge(main,1,Integer::sum)>1)
                    button.addView(a.label(name(row.agent)+" · "+range(a,set,row.first,row.last)+" · nº "+set.fallbackCounts.get(main),13,a.muted),-1,-2);
                int inset=set.preview?0:12;button.setPadding(a.dp(inset),a.dp(9),a.dp(inset),a.dp(9));
                a.touch(button,set.preview?Color.TRANSPARENT:a.panel,set.preview?16:12,()->detail(a,set,row));
                if(!set.preview){
                    android.graphics.drawable.Drawable ripple=button.getBackground();
                    button.setBackground(new android.graphics.drawable.InsetDrawable(ripple,0,0,0,a.dp(3)));
                    button.setPadding(a.dp(inset),a.dp(10),a.dp(inset),a.dp(13));button.setMinimumHeight(a.dp(55));
                }
                list.addView(button,insert++,new LinearLayout.LayoutParams(-1,-2));
            }
            if(!set.preview&&c.getCount()>limit){
                TextView more=link(a,"Mostrar mais",()->{});
                more.setOnClickListener(v->{
                    int slot=list.indexOfChild(v);if(slot<0)return;
                    list.removeViewAt(slot);
                    render(a,list,set,s,offset+limit,slot);
                });
                list.addView(more,insert,new LinearLayout.LayoutParams(-1,-2));
            }
        }
    }
    static String range(Main a,SetOfRows source,long start,long last){
        if(start<=0||last<start)return "Sem horário confirmado";
        String pattern=source.events?"dd/MM HH'h'":"dd/MM HH:mm";
        String first=a.date(start,pattern),end=a.date(last,pattern);
        return first+(first.equals(end)?"":" – "+(Screen.day(start)==Screen.day(last)?a.date(last,"HH:mm"):end));
    }
    static void detail(Main a,SetOfRows set,Row row){
        SessionSheet.show(a,set,row);
    }
    static void intervals(Main a,LinearLayout body,SetOfRows set,Row row,int offset){
        String label=set.events?"n":"origin,task,calls,inp,outp,rd,wr,reason";
        String sql="SELECT a,id,k,"+set.model+","+set.first+","+set.last+","+label+set.where+set.rowMatch()+" ORDER BY 5 DESC,6 DESC,1,2,4 LIMIT "+PER_PAGE+" OFFSET "+offset;
        try(Cursor c=a.s.db.rawQuery(sql,set.rowArgs(row))){
            while(c.moveToNext()){
                String agent=c.getString(0),id=c.getString(1),alias=label(a,agent,id);
                String who=alias.isEmpty()?name(agent):alias;
                String model=c.getString(3),title=range(a,set,c.getLong(4),c.getLong(5));
                StringBuilder detail=new StringBuilder(who).append(" · ").append(model);
                if(set.events)detail.append("\nRegistros: ").append(count(c.getLong(6)));
                else{
                    detail.append("\n").append(c.getString(6)).append(" · ").append(c.getString(7));
                    for(int i=0;i<6;i++)if(!c.isNull(i+8))detail.append("\n").append(LABELS[i]).append(": ").append(count(c.getLong(i+8)));
                }
                if(row.n==1){
                    String single=set.filter==3?who:set.filter==1&&!alias.isEmpty()?alias+" · "+model:model;
                    body.addView(a.label(single+(set.events?"":" · "+c.getString(7)),15,a.muted),-1,-2);continue;
                }
                String context=set.filter==3?who:set.filter==1&&!alias.isEmpty()?alias+" · "+model:model;
                if(!set.events&&"auxiliar".equals(c.getString(7)))context+=" · auxiliar";
                int col=set.events?6:8+row.metric(a.metric);
                String amount=c.isNull(col)?"—":compact(c.getLong(col));
                String unit=METRICS[set.events?EVENTS:row.metric(a.metric)].toLowerCase(Main.PT);
                String caption=title+"   ›\n"+context+" · "+amount+" "+unit;
                LinearLayout item=a.box(false);item.addView(a.label(caption,14,a.fg),-1,-2);
                TextView breakdown=a.label(detail.toString(),14,a.muted);breakdown.setVisibility(View.GONE);item.addView(breakdown,-1,-2);
                a.touch(item,Color.TRANSPARENT,12,()->breakdown.setVisibility(breakdown.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE));
                body.addView(item,-1,-2);
            }
        }
        if(row.n>offset+PER_PAGE){TextView more=link(a,"Mais intervalos",()->{});more.setOnClickListener(v->{body.removeView(v);intervals(a,body,set,row,offset+PER_PAGE);});body.addView(more,-1,-2);}
    }
    static void rename(Main a,SetOfRows set,Row row){
        EditText input=new EditText(a);input.setSingleLine();input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(42)});
        input.setText(alias(a,row.agent,row.id));input.setSelection(input.length());input.setHint("Vazio restaura o nome original");
        input.setTextColor(a.fg);input.setHintTextColor(a.muted);input.setBackgroundColor(a.panel);
        input.setSaveEnabled(false);input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);input.setImportantForContentCapture(View.IMPORTANT_FOR_CONTENT_CAPTURE_NO);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING|EditorInfo.IME_ACTION_DONE);
        input.setPadding(a.dp(20),a.dp(14),a.dp(20),a.dp(14));
        AlertDialog d=a.alert().setTitle("Apelido local").setView(input).setNegativeButton("Cancelar",null).setPositiveButton("Salvar",(v,i)->{
            if(!a.open)return;String value=safe(input.getText().toString());String k=key(row.agent,row.id);
            if(value.isEmpty()&&!input.getText().toString().trim().isEmpty()){
                Toast.makeText(a,"Escolha um apelido sem dados privados.",Toast.LENGTH_SHORT).show();return;
            }
            android.content.SharedPreferences.Editor edit=a.s.pref.edit();if(value.isEmpty())edit.remove(k);else edit.putString(k,value);
            edit.apply();a.show();
        }).create();a.showDialog(d);input.requestFocus();
    }

    static void dates(Main a){
        String one=accounting(a.s.db),two=assistant(a.s.db);TreeSet<Long> dates=new TreeSet<>(Collections.reverseOrder());
        for(String source:new String[]{one,two})if(!source.isEmpty()){
            try(Cursor c=a.s.db.rawQuery("SELECT DISTINCT t FROM "+source+" WHERE t>0",null)){
                while(c.moveToNext())dates.add(Screen.day(c.getLong(0)));
            }
        }
        if(dates.isEmpty()){a.explain("Dias com atividade","Ainda não há atividade com data confirmada.");return;}
        List<Long> ids=new ArrayList<>(dates);String[] labels=new String[ids.size()];
        for(int i=0;i<ids.size();i++)labels[i]=a.date(Screen.start(ids.get(i)),"EEE, d MMM yyyy");
        a.showDialog(a.alert().setTitle("Dias com atividade").setItems(labels,(d,i)->Screen.choose(a,ids.get(i))).setNegativeButton("Fechar",null).create());
    }
}