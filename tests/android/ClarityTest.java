package br.com.tchello.pace;

import android.view.View;
import java.util.ArrayList;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import static br.com.tchello.pace.NativeRender.*;
import static br.com.tchello.pace.PaceFixture.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class ClarityTest {
    private final NativeRender n = new NativeRender();
    private PaceFixture a;
    @Before public void open() throws Exception {
        n.start("320focuslarge",true,true);
        a=n.a;
    }
    @After public void close() { n.close(); }
    private String words(View v) {
        StringBuilder out=new StringBuilder();
        collect(v,new ArrayList<>(),out);
        return out.toString();
    }
    @Test public void onlyOneRefreshAndPrimaryActionPerState() throws Exception {
        n.click("Gateway");assertNotNull(n.find(a.body,"Atualizar estado"));
        a.disconnected=true;n.click("Atualizar estado");
        assertNull(n.find(a.body,"Atualizar estado"));assertNull(n.find(a.body,"Reiniciar Gateway"));
        assertTrue(words(a.body).contains("Última resposta"));
        a.gatewayResult(false,null,"",a.epoch,"Acesso recusado. Confira o vínculo e o relógio.");settle();
        assertTrue(words(a.body).contains("Acesso recusado"));
        a.disconnected=false;n.click("Tentar novamente");assertTrue(a.canRestart());
        assertFalse(words(a.body).contains("Acesso recusado"));
        assertNotNull(n.find(a.body,"Reiniciar Gateway"));
        n.click("Plano semanal");a.p=new Pace();a.s.planProvider="none";a.show();settle();
        assertNull(n.find(a.body,"Atualizar saldo"));assertNotNull(n.find(a.body,"Sincronizar agora"));
        n.click("Ver atividade");assertEquals(1,a.page);
    }
    @Test public void linkFailureIsVisibleOnGatewayAndLocalFailureIsNotAPendingRestart() throws Exception {
        n.click("Gateway");int reads=a.refreshes;
        a.restartStorageFailure();settle();
        assertTrue(words(a.body).contains("Reinício não enviado"));
        assertNull(n.find(a.body,"Verificar reinício"));
        assertFalse(a.canRestart());assertEquals(reads,a.refreshes);assertEquals(0,a.authAttempts);
        n.click("Atualizar estado");assertTrue(a.canRestart());
        a.s.pref.edit().remove("url").commit();a.message="Convite inválido";a.show();settle();
        assertTrue(words(a.body).contains(a.message));assertNotNull(n.find(a.body,"Escolher arquivo de vínculo"));
    }
    @Test public void estimateOpensValuesNotEstimatorState() throws Exception {
        a.s.estimatedLeft=37.8;a.s.estimatedAt=NOW;a.s.estimateStatus="calibrado";
        a.show();settle();
        View link=n.find(a.body, Screen.estimate(a));assertNotNull(link);press(link);
        View body=a.dialog.findViewById(android.R.id.content);
        String text=words(body);
        assertFalse(text,text.contains("calibrad"));
        assertTrue(text,text.contains("37,8%") && text.contains("38,0%"));
        assertTrue(text,text.contains("Saldo") && text.contains("Estimativa"));
        n.write(body,"balance");press(n.find(body,"Fechar"));assertNull(a.dialog);
    }
    @Test public void syncShowsTimeOnceAndKeepsTheFailure() throws Exception {
        a.s.pref.edit().putLong("last_sync",NOW).commit();a.message="Coleta incompleta";
        n.click("Ajustes");View computer=n.find(a.body,"Computador");String text=words(computer);
        assertTrue(text,text.contains(a.date(NOW,"HH:mm")) && text.contains(a.message));
        assertFalse(text,text.contains("Última sincronização completa"));
        assertTrue(computer.getStateDescription().toString().contains(a.message));
        n.frame("sync-error");
    }
}
