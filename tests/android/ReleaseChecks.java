package br.com.tchello.pace;

import static org.junit.Assert.*;
import android.content.SharedPreferences;
import android.os.Looper;
import android.view.View;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.shadows.ShadowLooper;

/** Called by NativeRender only, in the offline bench package. */
final class ReleaseChecks {
    static final String GOOD="{\"draft\":false,\"prerelease\":false,\"tag_name\":\"v1.0.0\",\"html_url\":\"https://invalid.example/other\",\"assets\":[{\"tag_name\":\"v9.0.0\"}]}";
    static Releases.Result parse(String body) throws IOException {
        return Releases.response(200,new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)),null,null,0);
    }
    static void rules() throws Exception {
        String announcement=GOOD.replace("{\"draft\"", "{\"body\":\"Bridge: 1.0.0\",\"draft\"");
        assertEquals("1.0.0",parse(announcement).bridge);
        assertNull(parse(GOOD).bridge);
        for(String invalid:new String[]{"Bridge: nightly","Bridge: 1.0.0-rc1","Bridge: 2.0.0","Bridge: 1.0.0\\nBridge: 1.0.0","Other: 1.0.0"})
            assertNull(parse(announcement.replace("Bridge: 1.0.0",invalid)).bridge);
        assertTrue(Releases.newer("v1.0.0","1.0.0-rc2"));
        assertTrue(Releases.newer("2.10.0","v2.9.99"));
        assertTrue(Releases.newer("1.0.10","1.0.9+build.1"));
        assertFalse(Releases.newer("1.0.9","1.0.9+build.2"));
        assertFalse(Releases.newer("v0.9.0","2.0.0-rc2"));
        assertFalse(Releases.newer("v3.1.1","qa"));
        assertFalse(Releases.newer("3.1.1","3.1.1-01"));
        for(String tag:new String[]{"v3.0","3.0.0-beta","3.0.0+1","03.0.0","3.00.0","3.0.0/../x","3.0.0?x","3.0.0\n","3.0.0%2F","3.0.0#x"}){
            assertFalse(tag,Releases.newer(tag,"2.0.0"));assertNull(Releases.link("sample/app",tag));
        }
        for(String slug:new String[]{"","user/..","a/.","a@b/c","a/b/c","/a/b","a/b?x","a/b%2f","a/b#x","https://example.org/a/b"})assertNull(Releases.link(slug,"1.2.3"));
        assertEquals("https://github.com/sample/app/releases/tag/v1.0.0",Releases.link("sample/app",parse(GOOD).tag));
        for(String body:new String[]{GOOD.replace("false","true"),GOOD.replace("prerelease\":false","prerelease\":true"),GOOD.replace("draft","other"),GOOD.replace("false","\"false\""),GOOD.replace("v1.0.0","3.0.0-beta"),GOOD.replace("{\"draft","{\"draft\":false,\"draft"),GOOD+"{}","[]","{}","not-json"})
            assertEquals(body,Releases.Error.INVALID,parse(body).error);
        assertEquals(Releases.Error.INVALID,Releases.response(200,new ByteArrayInputStream(new byte[Releases.LIMIT+1]),null,null,0).error);
        assertEquals(Releases.Error.MISSING,Releases.response(404,null,null,null,0).error);
        for(int code:new int[]{301,302,307,308,401,500})assertEquals(Releases.Error.HTTP,Releases.response(code,null,null,null,0).error);
        assertEquals(360,Releases.response(429,null,"360",null,0).waitSeconds);
        assertEquals(900,Releases.response(403,null,null,"1000",100).waitSeconds);
        assertTrue(Releases.fresh(10,10+Releases.DAY-1));assertFalse(Releases.fresh(10,10+Releases.DAY));assertFalse(Releases.fresh(10,9));
    }
    static void await(SharedPreferences p) throws Exception {
        for(int i=0;i<500 && !p.contains("at");i++){
            Thread.sleep(5);ShadowLooper.idleMainLooper();
        }
        assertTrue("worker did not complete",p.contains("at"));NativeRender.settle();
    }
    static void run(NativeRender n) throws Exception {
        rules();Main a=n.a;assertTrue(Releases.bench(a));assertEquals(3,a.page);
        SharedPreferences p=Releases.prefs(a);assertTrue(p.getAll().isEmpty());
        int scroll=a.scroll.getScrollY(),refreshes=n.a.refreshes;
        AtomicInteger calls=new AtomicInteger();CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        Releases.fixtureVersion="1.0.0-rc2";Releases.fixtureRepo="sample/app";
        Releases.fixture=slug->{
            if(Looper.myLooper()==Looper.getMainLooper()||!"sample/app".equals(slug))throw new AssertionError();
            switch(calls.incrementAndGet()){
                case 1:
                    entered.countDown();
                    try{if(!release.await(5,TimeUnit.SECONDS))throw new IOException();}
                    catch(InterruptedException e){throw new IOException(e);}
                    return parse(GOOD);
                case 2:return Releases.response(404,null,null,null,0);
                case 3:throw new java.net.UnknownHostException("private-canary");
                case 4:return Releases.response(429,null,"120",null,0);
                default:throw new AssertionError("unexpected request");
            }
        };
        try{
            a.show();NativeRender.settle();Releases.Panel panel=a.body.findViewWithTag(Releases.PANEL);
            assertNotNull(panel);assertTrue(panel.automatic.isChecked());assertTrue(entered.await(3,TimeUnit.SECONDS));
            assertTrue(panel.automatic.isEnabled()&&panel.automatic.isShown());
            assertTrue(p.getBoolean(Releases.AUTO,true));assertFalse(panel.check.isEnabled());
            Releases.visible(a);a.show();NativeRender.settle();assertEquals(1,calls.get());
            panel=a.body.findViewWithTag(Releases.PANEL);assertTrue(panel.automatic.isChecked());
            a.explain("Privacidade","Teste local");NativeRender.settle();android.app.Dialog held=a.dialog;
            release.countDown();await(p);assertSame(held,a.dialog);assertTrue(held.isShowing());assertEquals(3,a.page);
            held.dismiss();NativeRender.settle();assertNull(a.dialog);
            assertEquals("https://github.com/sample/app/releases/tag/v1.0.0",panel.target);
            assertTrue(panel.status.getText().toString().contains("1.0.0 disponível"));
            View banner=a.body.findViewWithTag("release-notice");assertTrue(banner.isShown());
            a.scroll.scrollTo(0,0);NativeRender.settle();n.exposed(banner);n.frame("update");
            n.reveal(panel);n.exposed(panel.open);n.exposed(panel.status);
            Releases.visible(a);assertEquals(1,calls.get());assertTrue(p.contains("at"));
            Releases.fixtureVersion="1.0.0";Releases.visible(a);assertEquals(View.GONE,panel.open.getVisibility());
            assertEquals(View.GONE,banner.getVisibility());
            assertTrue(panel.status.getText().toString().contains("Nenhuma versão"));
            Releases.fixtureVersion="1.0.0-rc2";
            NativeRender.press(panel.check);await(p);assertEquals(2,calls.get());assertNull(panel.target);
            assertTrue(panel.status.getText().toString().contains("indisponível"));
            assertFalse(panel.status.getText().toString().contains("Nenhuma versão"));
            Releases.visible(a);assertEquals(2,calls.get());assertTrue(p.contains("at"));
            assertTrue(panel.automatic.isEnabled()&&panel.automatic.isShown());panel.automatic.performClick();assertFalse(p.getBoolean(Releases.AUTO,true));
            p.edit().putLong("at",a.now()-Releases.DAY).putLong("attempt",a.now()-Releases.DAY).apply();
            Releases.visible(a);assertEquals(2,calls.get());assertFalse(panel.status.getText().toString().contains("Tentativa"));
            NativeRender.press(panel.check);await(p);assertEquals(3,calls.get());assertNull(panel.target);
            assertTrue(panel.status.getText().toString().contains("conexão"));assertFalse(p.getAll().toString().contains("private-canary"));
            NativeRender.press(panel.check);await(p);assertEquals(4,calls.get());assertFalse(panel.check.isEnabled());
            assertTrue(panel.status.getText().toString().contains("limitada"));assertEquals(refreshes,n.a.refreshes);
        }finally{
            release.countDown();Releases.fixture=null;Releases.fixtureRepo=null;Releases.fixtureVersion=null;
            p.edit().clear().apply();a.show();NativeRender.settle();a.scroll.scrollTo(0,scroll);a.remember();
        }
        assertTrue(p.getAll().isEmpty());assertEquals(3,a.page);assertEquals(scroll,a.scroll.getScrollY());assertNull(a.dialog);
        System.out.println("Release checks offline PASS "+n.profile);
    }
}
