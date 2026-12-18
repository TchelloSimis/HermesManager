package br.com.tchello.pace;

import android.graphics.*;
import android.view.*;
import android.widget.*;

final class Controls {
    static void section(Main a,String title){
        a.space(18);a.line(title,20).setAccessibilityHeading(true);a.space(6);
    }
    static void tile(Main a,String title,String note,boolean first,boolean last,Runnable fn){
        LinearLayout row=a.box(true);row.setPadding(a.dp(14),a.dp(10),a.dp(14),a.dp(10));
        LinearLayout text=a.box(false);
        if(!a.large()){
            String art=title.startsWith("Sincronizar")?"sync":title.startsWith("Paleta")?"palette":title.startsWith("Computador")?"pc":title.startsWith("Testar")?"model":title.startsWith("Dados")?"mobile":"chart";
            View v=PaceUI.symbol(a,art,32);
            row.addView(v,a.dp(32),a.dp(32));PaceUI.gap(a,row,10);
        }
        a.flex(row,text);
        if(fn!=null){TextView arrow=a.label("  ›",22,a.accent);arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);row.addView(arrow);if(title.equals("Sincronizar agora")){row.setContentDescription(title);row.setStateDescription(note);}}

        if(fn!=null)a.touch(row,a.panel,20,fn);
        android.graphics.drawable.GradientDrawable d=a.shape(a.panel,20);
        float t=a.dp(first?24:6),b=a.dp(last?24:6);d.setCornerRadii(new float[]{t,t,t,t,b,b,b,b});
        if(fn==null)row.setBackground(d);else row.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf((a.fg&0xffffff)|0x20000000),d,null));
        TextView top=a.label(title,16,a.fg);top.setTypeface(Typeface.create(Typeface.DEFAULT,550,false));text.addView(top,-1,-2);
        if(!note.isEmpty())text.addView(a.label(note,14,a.muted),-1,-2);
        a.body.addView(row,-1,-2);if(!last)a.space(3);
    }
    static void command(Main a,String name,boolean primary,Runnable fn){
        a.space(primary?10:4);TextView v=a.button(name,primary,fn);boolean ready=!a.busy&&!a.testing;
        if(!primary)v.setBackgroundColor(Color.TRANSPARENT);
        v.setEnabled(ready);if(!ready)v.setAlpha(.6f);a.body.addView(v,-1,-2);
    }
    static String duration(long s){
        long days=s/86400,h=s/3600%24,m=s/60%60;
        if(days>0)return days+(days==1?" dia":" dias")+(h==0?"":" e "+h+" h");
        if(h>0)return h+" h"+(m==0?"":" e "+m+" min");
        return m>0?m+" min":"menos de um minuto";
    }
    static void gateway(Main a){
        boolean pending=!a.job().isEmpty();
        a.space(32);LinearLayout note=a.box(false);a.body.addView(note,-1,-2);
        ImageView server=new ImageView(a);server.setImageResource(R.drawable.ic_dns);server.setColorFilter(a.online||a.busy?a.accent:a.error);
        note.addView(server,a.dp(64),a.dp(64));PaceUI.gap(a,note,12);
        TextView title=Screen.center(a,note,a.online?a.state:a.busy?"Aguardando resposta":pending?"Reinício não confirmado":"Sem confirmação",24,a.online||a.busy?a.fg:a.error);
        if(!a.online&&a.busy&&!a.progress.isEmpty())title.setVisibility(View.GONE);
        title.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        Screen.center(a,note,"Computador"+(a.online&&a.active&&a.uptime>=0?" · há "+duration(a.uptime):""),16,a.muted);
        if(!a.online&&a.checked>0)Screen.center(a,note,"Última consulta · "+a.date(a.checked,"dd/MM HH:mm"),14,a.muted);
        if(pending&&!a.busy&&(!a.online||"Reinício não confirmado".equals(a.state)))Screen.center(a,note,"O pedido não será reenviado.",15,a.fg);
        String agents=a.workCount<0?"":a.workCount==0?"Nenhum agente ativo informado":a.workCount==1?"1 agente ativo":a.workCount+" agentes ativos";
        if(a.online){
            Screen.center(a,note,agents.isEmpty()?"Contagem de agentes indisponível":agents,16,a.fg);
            if(a.checked>0)Screen.center(a,note,"Consulta · "+a.date(a.checked,"dd/MM HH:mm"),14,a.muted);
        }
        a.space(12);
        if(a.canRestart())command(a,"Reiniciar Gateway",true,()->{
            if(a.canRestart())a.showDialog(a.alert().setTitle("Reiniciar o Gateway?")
                .setMessage((agents.isEmpty()?"":agents+".\n\n")+"A conexão pode cair e tarefas em andamento podem ser interrompidas.")
                .setNegativeButton("Cancelar",null).setPositiveButton("Autenticar",(d,i)->{if(a.canRestart())a.auth(true);}).create());
        });
        else if(a.online&&!pending&&!a.enabled)a.line("Reinício desativado no computador.",15);
        else if(a.online&&!pending&&a.waiting)a.line("Reinício temporariamente indisponível.",15);
        if(!a.canRestart()&&!a.busy)command(a,pending?"Consultar solicitação":"Tentar novamente",true,()->a.request("status"));
    }
    static void settings(Main a){
        TextView notice=a.button("",false,()->{});
        notice.setTag("release-notice");notice.setVisibility(View.GONE);
        notice.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        notice.setTextColor(a.accent);notice.setBackground(a.shape(a.tint,20));
        a.body.addView(notice,-1,-2);
        section(a,"Aparência");
        Screen.tabs(a,new String[]{"Sistema","Claro","Escuro"},a.s.pref.getInt("appearance",0),i->{
            a.s.pref.edit().putInt("appearance",i).apply();a.palette();a.show();
        });
        a.space(10);
        String[] palettes={android.os.Build.VERSION.SDK_INT>=31?"Cores do Android":"Padrão","Íris","Eucalipto"};
        int selected=a.s.pref.getInt("pace_palette",0);
        tile(a,"Paleta",palettes[selected],true,true,()->PaceUI.choice(a,"Paleta",palettes,selected,i->{
            a.s.pref.edit().putInt("pace_palette",i).apply();a.palette();a.show();
        }));
        section(a,"Sincronização");
        long last=a.s.pref.getLong("last_sync",0);
        if(a.linked()){
            tile(a,"Sincronizar agora",last>0?"Última · "+a.date(last,"dd/MM HH:mm"):"Sem sincronização",true,false,()->a.request("sync"));
            tile(a,"Computador vinculado",a.s.epoch==0?"Aguardando sincronização":a.s.planName(),false,true,()->{
                String summary=a.s.pref.getString("coverage_summary","");
                String offset=Pace.REPORT_OFFSET.getTotalSeconds()==0?"UTC":"UTC"+Pace.REPORT_OFFSET.getId();
                a.explain("Computador",(a.s.epoch>0?"Coleta desde "+Screen.instant(a,a.s.epoch)+". ":"")+"Horários em "+offset+".\n\n"+summary+(a.s.pref.getBoolean("partial",false)?" · perfis incompletos":""));
            });
        }else command(a,"Escolher arquivo de vínculo",true,a::pair);
        if(a.linked()&&a.s.epoch>0&&!"none".equals(a.s.planProvider)){
        section(a,a.s.planName());
        tile(a,"Previsão do ciclo",a.forecast==null||a.forecast.future.isEmpty()?"Indisponível":a.stale()?"Leitura desatualizada":a.forecast.provisional?"Provisória":a.engine,true,false,()->Screen.forecast(a));
        if(a.s.claudeCosts())tile(a,"Consumo por sessão",a.s.estimateStatus.isEmpty()?"Aguardando leituras":a.s.estimateStatus,false,false,()->Screen.calibration(a));
        else if("codex".equals(a.s.planProvider)&&a.s.attempts>0)tile(a,"Saldo estimado",Screen.estimated(a)?a.percent(a.s.estimatedLeft)+" · "+a.date(a.s.estimatedAt,"HH:mm"):a.s.estimateStatus.isEmpty()?"Indisponível":a.s.estimateStatus,false,false,()->Screen.calibration(a));
        if(a.s.hasMini())tile(a,"Testar Chronos-3 Mini",a.miniResult,false,true,a::testMini);
        }
        a.space(18);
        tile(a,"Dados no aparelho","Até 90 dias",true,true,()->a.explain("Privacidade","O app recebe contadores e, se habilitados na ponte, os nomes das conversas e rotinas. Não recebe o texto das mensagens. Apelidos ficam neste aparelho. Títulos podem aparecer em capturas e nos Recentes."));
        Releases.section(a);
    }
}