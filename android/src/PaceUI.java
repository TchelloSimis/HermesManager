package br.com.tchello.pace;

import android.app.Dialog;
import android.graphics.*;
import android.graphics.drawable.*;
import android.view.*;
import android.widget.*;

/** Native surfaces shared by the four destinations. */
final class PaceUI {
    static int hot(Main a){return a.c(a.dark?"#ffb2dd":"#80416a");}
    static void colors(Main a){
        int tone=a.s.pref.getInt("pace_palette",0);
        if(tone==0)return; // Main owns Android dynamic colors and its fallback.
        boolean iris=tone==1;
        a.bg=a.c(iris?(a.dark?"#14151d":"#faf9ff"):(a.dark?"#101b18":"#f5fbf7"));
        a.fg=a.c(iris?(a.dark?"#efeff9":"#191b25"):(a.dark?"#e5f1ea":"#14201d"));
        a.accent=a.c(iris?(a.dark?"#b5c4ff":"#404f94"):(a.dark?"#95debf":"#136651"));
        a.panel=a.c(iris?(a.dark?"#21232e":"#eeedf6"):(a.dark?"#1d2b26":"#e6f0ea"));
        a.tint=a.c(iris?(a.dark?"#282b37":"#e6e6f1"):(a.dark?"#253732":"#deeae4"));
        a.soft=a.c(iris?(a.dark?"#29365e":"#dce2ff"):(a.dark?"#154c40":"#b9eed9"));
        a.disk=a.dark?a.c(iris?"#414559":"#40564c"):Color.WHITE;
        a.track=Screen.blend(a.panel,a.fg,.17f);a.muted=Screen.blend(a.fg,a.bg,.26f);
        a.getWindow().setBackgroundDrawable(new ColorDrawable(a.bg));
    }
    static TextView weight(TextView t,int w){t.setTypeface(Typeface.create(Typeface.DEFAULT,w,false));return t;}
    static void gap(Main a,LinearLayout box,int n){box.addView(new View(a),a.dp(n),a.dp(n));}
    /** Study 04 line artwork on a 24-unit grid; no font-dependent symbols. */
    static View symbol(Main a,String kind,int size){
        View v=new View(a){
            final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
            protected void onDraw(Canvas c){
                float scale=a.dp(22)/24f;
                c.save();c.translate(getWidth()/2f-12*scale,getHeight()/2f-12*scale);c.scale(scale,scale);
                ink.setColor(a.accent);ink.setStrokeCap(Paint.Cap.ROUND);ink.setStrokeJoin(Paint.Join.ROUND);
                ink.setStrokeWidth(1.9f);ink.setStyle(Paint.Style.STROKE);
                switch(kind){
                    case "desktop":case "terminal":case "cli":case "pc":
                        c.drawRect(3,5,21,17,ink);c.drawLine(1,20,23,20,ink);break;
                    case "celular":case "mobile":
                        c.drawRoundRect(6,2,18,22,2,2,ink);c.drawLine(11,18,13,18,ink);break;
                    case "sync":
                        c.drawArc(4,4,20,20,210,130,false,ink);c.drawArc(4,4,20,20,30,130,false,ink);
                        c.drawLines(new float[]{3,5,3,10,3,10,8,10,16,14,21,14,21,14,21,19,3,10,7,6,17,18,21,14},ink);break;
                    case "chart":
                        c.drawLines(new float[]{3,4,3,20,3,20,21,20,6,8,11,13,11,13,14,11,14,11,20,16},ink);break;
                    case "model":
                        c.drawRoundRect(3,7,21,19,2,2,ink);c.drawLines(new float[]{12,3,12,7,8,12,8,14,16,12,16,14},ink);break;
                    case "palette":
                        Path p=new Path();p.moveTo(21,11);p.cubicTo(21,-1,2,-1,2,12);p.cubicTo(2,19,11,24,14,21);p.cubicTo(16,19,11,16,17,16);p.quadTo(21,16,21,11);c.drawPath(p,ink);
                        ink.setStrokeWidth(2.8f);c.drawPoints(new float[]{7,11,10,7,15,7,17,11},ink);break;
                    default:
                        Path chat=new Path();chat.moveTo(3,6);chat.quadTo(3,3,6,3);chat.lineTo(18,3);chat.quadTo(21,3,21,6);chat.lineTo(21,15);chat.quadTo(21,18,18,18);chat.lineTo(9,18);chat.lineTo(3,21);chat.close();c.drawPath(chat,ink);
                        c.drawLine(8,9,16,9,ink);c.drawLine(8,13,13,13,ink);
                }
                c.restore();
            }
        };
        if(size>=38)v.setBackground(a.shape(a.panel,size/2));return v;
    }

    static void sheet(Main a,String name,LinearLayout content){
        Dialog d=new Dialog(a,a.dark?android.R.style.Theme_Material_Dialog_NoActionBar:android.R.style.Theme_Material_Light_Dialog_NoActionBar);
        LinearLayout panel=a.box(false);GradientDrawable bg=a.shape(a.bg,30);float r=a.dp(30);
        bg.setCornerRadii(new float[]{r,r,r,r,0,0,0,0});panel.setBackground(bg);
        panel.setPadding(a.dp(18),a.dp(14),a.dp(18),a.dp(18));
        LinearLayout head=a.box(true);TextView title=a.label(name,21,a.fg);title.setAccessibilityHeading(true);a.flex(head,title);
        TextView close=a.button("×",false,d::dismiss);close.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP,24);close.setContentDescription("Fechar");
        close.setPadding(0,0,0,0);head.addView(close,a.dp(48),a.dp(48));panel.addView(head,-1,-2);
        ScrollView scroll=new ScrollView(a);scroll.addView(content);panel.addView(scroll,-1,-2);
        d.setContentView(panel);d.setCanceledOnTouchOutside(true);Window win=d.getWindow();
        win.setGravity(Gravity.BOTTOM);win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        win.setLayout(Math.min(a.dp(540),a.getWindowManager().getCurrentWindowMetrics().getBounds().width()),-2);
        a.showDialog(d);
    }
    static void choice(Main a,String name,String[] options,int selected,java.util.function.IntConsumer fn){
        LinearLayout col=a.box(false);
        for(int i=0;i<options.length;i++){
            int index=i;TextView b=ActivityRows.link(a,(i==selected?"✓   ":"")+options[i],()->{
                if(a.dialog!=null)a.dialog.dismiss();fn.accept(index);
            });b.setSelected(i==selected);b.setTextSize(16);if(i!=selected)b.setTextColor(a.fg);col.addView(b,-1,-2);
        }
        sheet(a,name,col);
    }

    static final String INVITE_REQUEST="Configure a ponte do Hermes Manager neste computador usando o pacote de fontes que enviei. Siga AGENTS.md, confira os requisitos e me pergunte o provedor e as permissões antes de instalar. Não envie o pair.json nem segredos pelo chat. Quando estiver pronta, me mostre como vincular o celular e verifique a primeira sincronização.";
    static void copyRequest(Main a){
        android.content.ClipboardManager clipboard=a.getSystemService(android.content.ClipboardManager.class);
        if(clipboard==null){a.explain("Pedido para o Hermes",INVITE_REQUEST);return;}
        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Hermes Manager",INVITE_REQUEST));
        if(android.os.Build.VERSION.SDK_INT<33)android.widget.Toast.makeText(a,"Pedido copiado",android.widget.Toast.LENGTH_SHORT).show();
    }
    static void start(Main a,boolean linked){
        a.space(36);
        ImageView logo=new ImageView(a);logo.setImageResource(linked?R.drawable.ic_bar_chart:R.mipmap.pace);
        if(linked){logo.setColorFilter(a.accent);logo.setPadding(a.dp(16),a.dp(16),a.dp(16),a.dp(16));logo.setBackground(a.shape(a.soft,28));}
        a.body.addView(logo,a.dp(76),a.dp(76));a.space(18);
        boolean activityOnly=linked&&"none".equals(a.s.planProvider);
        String title=!linked?"Conectar ao computador":activityOnly?"Só atividade":!a.message.isEmpty()?"Saldo indisponível":a.s.epoch>0?"Aguardando a primeira leitura":"Sem leitura do plano";
        Screen.center(a,a.body,title,24,a.fg).setAccessibilityHeading(true);
        if(!linked){
            Screen.center(a,a.body,"Copie o pedido e envie ao seu Hermes junto com o ZIP de fontes.",15,a.muted);
            Controls.command(a,"Copiar pedido para o Hermes",true,()->copyRequest(a));
            a.space(18);
            Screen.center(a,a.body,"Já configurou a ponte? Abra o arquivo pair.json.",15,a.muted);
            Controls.command(a,"Escolher arquivo de vínculo",false,a::pair);
            Controls.command(a,"Como vincular",false,()->a.explain("Vínculo com o computador","1. Instale a ponte no computador que executa o Hermes e gere o convite.\n\n2. Conecte os dois dispositivos à mesma rede Tailscale e inicie a ponte.\n\n3. Transfira o pair.json em privado. Abra aqui e apague a cópia depois de vincular.\n\nA coleta começa na primeira sincronização."));
        }else{
            if("anthropic".equals(a.s.planProvider))Screen.center(a,a.body,"O saldo semanal vem do Claude Code ou de uma leitura manual na ponte.",15,a.muted);
            if(a.s.epoch>0)Screen.center(a,a.body,"Coleta desde "+Screen.instant(a,a.s.epoch),15,a.muted);
            if(a.s.attempts>0)Screen.center(a,a.body,signals(a),14,a.muted);
            if(!a.busy)Controls.command(a,"Sincronizar agora",true,()->a.request("sync"));
            if(a.s.epoch>0)Controls.command(a,"Ver atividade",false,()->a.go(1));
        }
    }
    static String signals(Main a){
        return a.s.attempts==0?"Ainda sem sinais de uso":ActivityRows.count(a.s.attempts)+(a.s.attempts==1?" tentativa registrada":" tentativas registradas")+(a.s.observed>0?" · "+a.date(a.s.observed,"dd/MM HH:mm"):"");
    }
}