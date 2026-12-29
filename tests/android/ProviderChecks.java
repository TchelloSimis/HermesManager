package br.com.tchello.pace;
import static org.junit.Assert.*;
import static br.com.tchello.pace.PaceFixture.*;
import org.json.*;
import java.io.IOException;
import java.util.ArrayList;

/** Synthetic signed-image boundary; no subscription, prompts or remote calls. */
final class ProviderChecks {
    static JSONObject sample(String provider,boolean measured)throws Exception{
        JSONObject page=first(BEGIN-11*604800L-1,measured);
        if(measured)page.put("samples",row(row(NOW,62,RESET)));
        page.getJSONObject("pace2").put("provider",provider);
        return page;
    }
    static void reject(PaceFixture a,JSONObject page)throws Exception{
        try{a.s.merge(page);fail("unexpected plan accepted");}catch(IOException expected){}
    }
    static void actors(PaceFixture a,JSONObject legacy)throws Exception{
        final String child="abcdef1234567890abcdef1234567890";
        // A V2 client can have skipped actors even with the current generation.
        // Reproduce its 17-column cache, receipt and in-flight legacy transfer.
        long stamp=legacy.getLong("collected");
        legacy.put("generation",IMAGE).put("frozen",stamp);
        a.s.merge(legacy);
        assertEquals(1,a.count("ledger WHERE actor IS NULL AND inp=230"));
        assertTrue(SyncImage.request(a.s.db).endsWith(IMAGE));
        JSONObject first=new JSONObject(legacy.toString()).put("sizes",row(0,0,0,0,2,0)).put("total",2)
            .put("more",true).put("next","ledger-"+IMAGE+"-1");
        a.s.merge(first);
        for(String table:new String[]{"ledger","incoming_ledger"}){
            a.s.db.execSQL("CREATE TABLE old_rows AS SELECT t,span,a,id,k,model,origin,task,calls,inp,outp,rd,wr,reason,first_at,last_at,pp FROM "+table);
            a.s.db.execSQL("DROP TABLE "+table);
            a.s.db.execSQL("ALTER TABLE old_rows RENAME TO "+table);
        }
        a.s.db.close();a.s=new Store(a);
        assertEquals("none",a.s.planProvider);assertEquals(0,a.count("applied"));
        assertEquals(1,a.count("ledger WHERE actor IS NULL AND inp=230"));
        assertEquals(1,a.count("incoming_ledger WHERE actor IS NULL"));
        assertEquals(first.getString("next"),SyncImage.request(a.s.db));
        JSONObject last=new JSONObject(first.toString()).put("offset",1).put("more",false).put("next","");
        last.getJSONArray("ledger").getJSONArray(0).put(9,42);
        last.put("actors",row(child));reject(a,last); // legacy -> attributed mid-image
        last.remove("actors");a.s.merge(last);
        assertEquals(2,a.count("ledger WHERE actor IS NULL"));

        first.put("actors",row(""));a.s.merge(first);
        a.s.db.close();a.s=new Store(a);
        reject(a,last); // attributed -> legacy
        for(Object bad:new Object[]{JSONObject.NULL,child,row(),row(child,child),row(1),row(false),
                row("null"),row("principal"),row(child.substring(1)),row(child+"0"),row(child.toUpperCase(java.util.Locale.ROOT))}){
            last.put("actors",bad);reject(a,last);
        }
        assertEquals(2,a.count("ledger WHERE actor IS NULL"));
        assertEquals(1,a.count("incoming_ledger WHERE actor='' AND inp=230"));
        assertEquals(first.getString("next"),SyncImage.request(a.s.db));
        last.put("actors",row(child));a.s.merge(last);
        a.s.db.close();a.s=new Store(a);
        assertEquals(1,a.count("ledger WHERE actor='' AND inp=230"));
        assertEquals(1,a.count("ledger WHERE actor='"+child+"' AND inp=42"));
        assertTrue(SyncImage.request(a.s.db).endsWith(IMAGE));
        JSONObject partial=new JSONObject(first.toString()).put("more",false).put("next","");
        partial.getJSONArray("ledger").put(last.getJSONArray("ledger").getJSONArray(0));
        partial.put("actors",row(JSONObject.NULL,"invalid"));reject(a,partial);
        assertEquals(2,a.count("ledger WHERE actor IS NOT NULL"));
        partial.put("actors",row(JSONObject.NULL,child));a.s.merge(partial);
        assertEquals(1,a.count("ledger WHERE actor IS NULL AND inp=230"));
        assertEquals(1,a.count("ledger WHERE actor='"+child+"' AND inp=42"));
        a.s.merge(first);
        SyncImage.expired(a.s.db,first.getString("next"));
        assertEquals(0,a.count("incoming_ledger"));assertEquals(0,a.count("transfer"));
        assertEquals(1,a.count("ledger WHERE actor='"+child+"'"));
        // An unchanged receipt must never carry a second source of authorship.
        JSONObject ack=new JSONObject().put("protocol",2).put("failed",0).put("unchanged",true)
            .put("more",false).put("next","").put("generation",IMAGE).put("collected",stamp)
            .put("frozen",System.currentTimeMillis()/1000).put("epoch",legacy.getLong("epoch"));
        String job=SyncImage.request(a.s.db);
        a.s.db.beginTransaction();
        try{
            SyncImage.confirm(a.s.db,job,ack);
            try{SyncImage.confirm(a.s.db,job,ack.put("actors",row()));fail("actors on unchanged");}
            catch(IOException expected){}
            SyncImage.prune(a.s.db,stamp+91*86400L);
            assertEquals(0,a.count("ledger"));assertEquals(0,a.count("applied"));
        }finally{a.s.db.endTransaction();} // roll back synthetic time advance
        a.s.merge(legacy);assertEquals(1,a.count("ledger WHERE actor IS NULL"));
        assertEquals(1,a.count("ledger"));
        JSONObject blank=sample("none",false).put("actors",row(child));reject(a,blank);
        a.s.merge(blank.put("actors",row()));assertEquals(0,a.count("ledger"));
        System.out.println("Actors legacy/migration/atomicity/expiry PASS");
    }
    static void run(NativeRender n)throws Exception{
        PaceFixture a=n.a;
        a.s.pref.edit().remove("url").commit();a.show();NativeRender.settle();n.write(a.dock,"connect");
        assertNotNull(n.find(a.body,"Escolher arquivo de vínculo"));
        n.click("Copiar pedido para o Hermes");
        android.content.ClipboardManager cb=a.getSystemService(android.content.ClipboardManager.class);
        String request=cb.getPrimaryClip().getItemAt(0).getText().toString();
        assertTrue(request.contains("AGENTS.md")&&request.contains("Não envie"));
        assertTrue(request.contains("https://github.com/TchelloSimis/HermesManager/releases/latest") && request.contains("SHA256SUMS")
            && !request.contains("fixture:") && !request.contains("token=") && !request.contains("que enviei"));
        a.s.pref.edit().putString("url","fixture:offline").commit();
        reject(a,sample("other",false));reject(a,sample("none",true));
        JSONObject counterfeit=sample("anthropic",true);
        counterfeit.getJSONObject("pace2").put("estimate",7.7).put("estimated_at",NOW);
        reject(a,counterfeit);assertEquals(0,a.count("usage"));
        JSONObject p=sample("anthropic",true);
        p.put("sizes",row(1,0,0,1,0,0)).put("total",2).put("more",true).put("next","ledger-"+IMAGE+"-1");
        a.s.merge(p);assertEquals(0,a.count("subscription_plan"));
        p.put("samples",row()).put("archive",row(row(NOW-90,"principal",id(1),"chat","claude-sonnet-4",2))).put("more",false).put("offset",1).put("next","");
        p.getJSONObject("pace2").put("provider","codex");reject(a,p);
        assertEquals(0,a.count("subscription_plan"));p.getJSONObject("pace2").put("provider","anthropic");a.s.merge(p);
        a.s.db.close();a.s=new Store(a);assertEquals("anthropic",a.s.planProvider);
        reject(a,sample("codex",true));assertEquals(1,a.count("usage"));a.p=a.s.load();assertEquals(38,a.p.left,.01);
        a.forecast=Projection.make(a.p,new double[3][]);a.show();n.frame("claude");
        StringBuilder planTitle=new StringBuilder();NativeRender.collect(a.body,new ArrayList<>(),planTitle);
        assertTrue(planTitle.toString().contains("Claude · Semana"));
        a.go(3);NativeRender.settle();StringBuilder text=new StringBuilder();NativeRender.collect(a.body,new ArrayList<>(),text);
        assertTrue(text.toString(),text.toString().contains("Claude · Anthropic"));assertFalse(text.toString().contains("Saldo estimado"));
        a.go(0);NativeRender.settle();
        JSONObject costs=sample("anthropic",true);
        costs.put("samples",row(row(NOW-900,61,RESET),row(NOW,62,RESET))).put("sizes",row(2,0,0,0,1,0)).put("total",3)
             .put("ledger",row(row(NOW-3600,"hour","principal",id(0),"chat","claude-sonnet-4-6","assinatura","principal",2,40000,2900,250,100,JSONObject.NULL,NOW-820,NOW-190,.75)));
        reject(a,costs);
        JSONObject meta=costs.getJSONObject("pace2");meta.put("cost_model","unexpected");reject(a,costs);
        meta.put("cost_model","claude-v1").put("status","calibrado");
        costs.getJSONArray("ledger").getJSONArray(0).put(6,"outro provedor");reject(a,costs);
        costs.getJSONArray("ledger").getJSONArray(0).put(6,"assinatura");
        a.s.merge(costs);a.s.db.close();a.s=new Store(a);assertTrue(a.s.claudeCosts());
        assertEquals(1,a.count("ledger WHERE pp=0.75"));
        a.p=a.s.load();a.forecast=Projection.make(a.p,new double[3][]);a.day=DAY;a.group=0;a.scope=Screen.DAY;
        a.metric=ActivityRows.WEEKLY;a.go(1);NativeRender.settle();
        Explore plot=a.body.findViewWithTag("activity-hours");assertNotNull(plot);
        assertEquals(.75,plot.amount(NOW-3600),.000001);n.frame("claude-cost");
        a.go(3);NativeRender.settle();StringBuilder details=new StringBuilder();NativeRender.collect(a.body,new ArrayList<>(),details);
        assertTrue(details.toString(),details.toString().contains("Uso do plano"));
        android.view.View entry=NativeRender.find(a.body,"Uso do plano");
        assertNotNull(entry);
        PlanUseChecks.clean(entry);
        NativeRender.press(entry);
        android.view.View sheet=a.dialog.findViewById(android.R.id.content);
        PlanUseChecks.clean(sheet);
        PlanUseChecks.value(sheet,"plan-observed","1%");
        PlanUseChecks.value(sheet,"plan-assigned","0,8%");
        PlanUseChecks.value(sheet,"plan-rest","0,3%");
        assertNull(sheet.findViewWithTag("plan-details"));
        a.dialog.dismiss();NativeRender.settle();
        a.metric=-1;a.go(0);NativeRender.settle();
        System.out.println("Claude costs + request clipboard PASS "+n.profile);
        // Separate installations: retire only this temporary fixture's database.
        a.s.db.close();assertTrue(a.deleteDatabase("pace"));a.s=new Store(a);
        JSONObject empty=sample("none",false);
        empty.put("sizes",row(0,0,0,0,1,0)).put("total",1).put("ledger",row(row(NOW-3600,"hour","principal",id(1),"chat","claude-sonnet-4","não confirmado","principal",2,230,96,0,0,JSONObject.NULL,NOW-3300,NOW-100,JSONObject.NULL)));
        a.s.merge(empty);a.p=a.s.load();a.forecast=Projection.make(a.p,new double[3][]);a.show();NativeRender.settle();n.write(a.dock,"no-plan");
        assertEquals("none",a.s.planProvider);assertNotNull(n.find(a.body,"Ver atividade"));
        a.day=DAY;a.go(1);NativeRender.settle();
        java.util.List<android.view.View> priced=n.rows("Custo equivalente de API");
        assertEquals(1,priced.size());
        assertEquals("US$ 0,00",((android.widget.TextView)priced.get(0).findViewWithTag("usage-value")).getText().toString());
        n.write(a.dock,"activity-only");
        a.go(0);NativeRender.settle();actors(a,empty);
        a.s.db.close();assertTrue(a.deleteDatabase("pace"));a.s=new Store(a);
        a.s.merge(first(BEGIN-11*604800L-1,false));a.s.db.execSQL("DROP TABLE subscription_plan");
        a.s.db.close();a.s=new Store(a);assertEquals("codex",a.s.planProvider);assertEquals(1,a.count("subscription_plan"));
        a.s.db.close();assertTrue(a.deleteDatabase("pace"));a.s=new Store(a);a.day=-1;
        a.p=a.s.load();a.forecast=Projection.make(a.p,new double[3][]);a.show();NativeRender.settle();
        System.out.println("Provider migration/atomicity/none/Claude PASS "+n.profile);
    }
}
