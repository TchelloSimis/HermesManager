"""Aceitação offline: HOME descartável, sem instalar pacotes, alterar rede ou chamar systemd."""
import contextlib
import hashlib
import io
import json
import os
from pathlib import Path
import sqlite3
import subprocess
import tempfile
import unittest
from unittest import mock

import agent_setup as kit


class AgentSetup(unittest.TestCase):
    def setUp(self):
        base = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        self.home = base/'pasta privada %h $HOME'
        self.home.mkdir()
        self.root = base/'pacote completo'
        self.root.mkdir()
        self.addCleanup(os.umask,os.umask(0o077))
        self.enterContext(mock.patch.dict(os.environ, {'HOME':str(self.home),'PATH':'/usr/bin',
                                                       'CANARY':'SEGREDO'}, clear=True))
        self.enterContext(mock.patch.object(kit,'ROOT',self.root))
        self.enterContext(mock.patch.object(kit.time,'sleep'))
        self.enterContext(mock.patch.object(kit,'network',return_value='127.0.0.1'))
        self.enterContext(mock.patch.object(kit.subprocess,'run',side_effect=self.child))
        self.exec = self.enterContext(mock.patch.object(kit.os,'execve',side_effect=SystemExit))
        self.paths = kit.Kit()
        self.paths.profile.mkdir()
        with contextlib.closing(sqlite3.connect(self.paths.profile/'state.db')) as db:
            db.executescript("create table sessions(id,source,started_at); create table messages(session_id,timestamp,role,content);")
        paths = ['bridge/'+name for name in (*kit.FILES,'agent_setup.py')]
        paths.extend(['AGENTS.md','README.md','SECURITY.md','docs/AGENTE.md','skills/hermes-manager/SKILL.md'])
        lines = []
        for name in paths:
            path = self.root/name
            path.parent.mkdir(parents=True,exist_ok=True)
            path.write_text('cryptography==48.0.0\n' if name.endswith('requirements.txt') else 'fixture')
            lines.append(hashlib.sha256(path.read_bytes()).hexdigest()+'  '+name+'\n')
        self.manifest = self.root/'SHA256SUMS'
        self.manifest.write_text(''.join(lines))
        self.active = self.loaded = self.dropin = self.broken = self.failpip = False
        self.calls = []
        self.apply = ['apply','--approve','--provider','none']
        self.persistent = self.apply+['--persist']
        self.report = dict(provider='none',titles=False,paired=False,synced=False,plan_sample=False,
                           collection='aguardando_vinculo',tls=False, extra='SEGREDO')

    def child(self,args,**kw):
        self.assertNotIn('CANARY',kw['env'])
        self.assertIs(kw['stderr'],subprocess.DEVNULL)
        self.assertNotIn('--allow-restart',args)
        self.calls.append(args)
        result = ''
        p = self.paths
        if args[0]=='systemctl':
            op = args[3]
            if op=='show':
                values = dict(LoadState='loaded' if self.loaded else 'not-found',
                              ActiveState='active' if self.active else 'inactive',
                              FragmentPath=str(p.unit) if self.loaded else '',
                              DropInPaths='alheio' if self.dropin else '',NeedDaemonReload='no',
                              UnitFileState='enabled' if p.link.is_symlink() else '')
                result = '\n'.join(k+'='+v for k,v in values.items())
            elif op=='daemon-reload':
                self.loaded = p.unit.exists()
            elif op in ('start','stop'):
                self.active = op=='start'
                self.report['tls'] = self.active and not self.broken
            else:
                self.fail(op)
        elif 'venv' in args:
            args[-1].mkdir()
        elif 'pip' in args:
            self.assertIn('--only-binary=:all:',args)
            if self.failpip:
                raise subprocess.CalledProcessError(1,args,stderr=b'SEGREDO')
        elif 'setup' in args:
            self.assertEqual(args[4],p.stage)
            p.stage.mkdir()
            for name in ('pair.json','manager.json','token','key.pem'):
                (p.stage/name).write_text('SEGREDO')
            self.report.update(provider=args[args.index('--provider')+1],titles='--titles' in args)
        elif 'report' in args:
            result = json.dumps(self.report)
        else:
            self.assertEqual(args,['openssl','version'])
        return subprocess.CompletedProcess(args,0,stdout=result.encode())

    def invoke(self,args,error=None):
        with contextlib.redirect_stdout(io.StringIO()) as out:
            rc = kit.cli(args)
        self.assertNotIn('SEGREDO',out.getvalue())
        self.assertNotIn(str(self.home),out.getvalue())
        data = json.loads(out.getvalue())
        self.assertEqual(data.get('error'),error,data)
        self.assertEqual(rc,int(error is not None))
        return data

    def test_check_consent(self):
        for args in (['apply','--provider','none'],['apply','--approve'],['serve'],['rollback'],
                     ['apply','--app','--provider','none'],['apply','--approve','--provider','SEGREDO']):
            self.invoke(args,'argumentos_invalidos')
        self.assertFalse(self.calls)
        result = self.invoke(['check'])
        self.assertEqual(result['installation'],'novo')
        self.assertEqual(set(result['checks'].values()),{'ok'})
        self.assertEqual(list(self.home.iterdir()),[self.paths.profile])

    def test_manifest(self):
        original = self.manifest.read_text()
        for text in (original*2,original.replace('bridge/bridge.py','../fora'),original.replace('AGENTS.md','/fora')):
            self.manifest.write_text(text)
            self.invoke(self.apply,'manifesto_invalido')
        self.manifest.write_text(original)
        (self.root/'bridge/manager.py').write_text('alterado')
        self.invoke(self.apply,'integridade')
        self.assertFalse(self.calls)

    def test_secondary_profile(self):
        with mock.patch.dict(os.environ,{'HERMES_HOME':str(self.paths.profile/'profiles/another')}):
            self.assertFalse(self.invoke(['check'])['manual_ready'])
            self.invoke(self.apply,'perfil_incompativel')
        self.assertFalse(self.paths.work.exists())

    def test_existing(self):
        p = self.paths
        p.state.mkdir(parents=True)
        (p.state/'pair.json').write_text('intacto')
        self.assertEqual(self.invoke(['check'])['installation'],'externo')
        self.invoke(self.persistent,'estado_externo_ou_ausente')
        self.invoke(['rollback','--approve'],'estado_externo_ou_ausente')
        self.assertEqual((p.state/'pair.json').read_text(),'intacto')
        self.assertFalse(self.calls)

    def test_systemd_missing(self):
        with mock.patch.object(kit,'control',side_effect=kit.Stop('systemd_indisponivel')):
            self.invoke(self.persistent,'systemd_indisponivel')
            self.assertFalse(self.paths.work.exists())
            ans = self.invoke(['apply','--approve','--provider','anthropic','--titles'])
            self.assertEqual(ans['next'],'serve')
            self.assertTrue(ans['titles'])
            with self.assertRaises(SystemExit):
                kit.main(['serve','--approve'])
            self.assertEqual(self.exec.call_args.args[1],self.paths.manager(self.paths.state,'serve'))
            self.invoke(self.apply,'opcoes_divergentes')

    def test_service(self):
        p = self.paths
        result = self.invoke(self.persistent)
        self.assertTrue(result['service'] and result['enabled'] and result['tls'])
        self.assertFalse(result['paired'])
        text = p.unit.read_text()
        self.assertIn('pasta privada %%h $HOME',text)
        self.assertNotIn('--allow-restart',text)
        self.assertEqual(p.link.resolve(),p.unit)
        self.invoke(self.persistent)
        self.assertEqual(sum('setup' in cmd for cmd in self.calls),1)
        self.assertEqual(sum('start' in cmd for cmd in self.calls),1)
        self.invoke(self.apply,'opcoes_divergentes')
        self.report.update(paired=True,synced=True,collection='parcial')
        self.assertEqual(self.invoke(['status'])['collection'],'parcial')
        self.invoke(['rollback','--approve'])
        self.assertFalse(p.unit.exists() or p.link.is_symlink() or self.active)
        self.assertTrue((p.state/'key.pem').is_file())
        self.assertTrue(self.invoke(['status'])['paired'])

    def test_foreign_unit(self):
        self.loaded = True
        self.invoke(self.persistent,'unidade_existente')
        self.invoke(self.apply,'unidade_existente')
        self.assertFalse(self.paths.work.exists())
        self.loaded = False
        self.invoke(self.persistent)
        self.dropin = True
        self.invoke(['rollback','--approve'],'unidade_divergente')
        self.dropin = False
        self.paths.unit.write_text('alheio')
        self.invoke(['rollback','--approve'],'unidade_divergente')
        self.assertTrue(self.active)
        self.assertEqual(self.paths.unit.read_text(),'alheio')

    def test_broken_tls(self):
        self.broken = True
        self.invoke(self.persistent,'ativacao_falhou_servico_retirado')
        self.assertFalse(self.active or self.paths.link.is_symlink())
        self.assertFalse(self.invoke(['status'])['tls'])
        self.invoke(['rollback','--approve'])
        self.assertFalse(self.active)

    def test_interrupted(self):
        self.failpip = True
        self.invoke(self.apply,'falha_pip')
        self.assertFalse(self.paths.state.exists())
        self.invoke(['rollback','--approve'])
        self.assertFalse(self.paths.work.exists())
        self.failpip = False
        self.invoke(self.apply)
        self.assertTrue(self.paths.state.exists())

    def test_race(self):
        self.paths.state.mkdir(parents=True)
        self.paths.work.mkdir(parents=True)
        with self.assertRaises(kit.Stop):
            kit.move_new(self.paths.work,self.paths.state)
        self.assertTrue(self.paths.work.exists())

    def test_link(self):
        self.paths.work.parent.mkdir(parents=True)
        self.paths.work.symlink_to(self.paths.profile)
        self.invoke(self.apply,'caminho_inseguro')
        self.assertFalse(self.calls)


class LocalReport(unittest.TestCase):
    def test_tls_and_collection(self):
        # A porta e o endereço públicos do protocolo são redirecionados só neste teste.
        import manager as m
        import threading
        root = Path(self.enterContext(tempfile.TemporaryDirectory())).resolve()
        profile = root/'perfil de teste'
        profile.mkdir()
        self.addCleanup(os.umask,os.umask(0o077))
        self.enterContext(mock.patch.dict(m.b.__dict__))
        self.enterContext(mock.patch.object(m.b,'snapshots',m.b.Snapshots()))
        self.enterContext(mock.patch.object(m,'check_host'))
        self.enterContext(mock.patch.object(m,'HERE',root/'runtime/app/bridge'))
        with contextlib.closing(sqlite3.connect(profile/'state.db')) as db:
            db.executescript('create table sessions(id,source,started_at,input_tokens); create table messages(session_id,timestamp,role);')
        address = str(kit.ipaddress.IPv4Address(0x64400002))
        stage = root/'runtime/pending'
        state = root/'privado'
        with contextlib.redirect_stdout(io.StringIO()):
            m.prepare(stage,profile,address,'none',False)
        kit.move_new(stage,state)
        m.open_config(state)
        with m.b.serve('127.0.0.1',0) as server:
            thread = threading.Thread(target=server.serve_forever,daemon=True)
            thread.start()
            connect = m.socket.create_connection
            def local(target,timeout,source_address):
                self.assertEqual(target,(address,m.PORT))
                self.assertEqual(source_address,(address,0))
                return connect(server.server_address,timeout=timeout)
            try:
                with mock.patch.object(m.socket,'create_connection',side_effect=local):
                    result = m.report(state)
                    self.assertTrue(result['tls'])
                    self.assertEqual(result['collection'],'aguardando_vinculo')
                    self.assertFalse(result['paired'])
            finally:
                server.shutdown()
                thread.join(5)
        with mock.patch.object(m.socket,'create_connection',side_effect=ConnectionRefusedError):
            with mock.patch.object(m,'info',return_value=(1,1,None,(1,1))):
                result = m.report(state)
                self.assertTrue(result['paired'] and result['synced'])
                self.assertFalse(result['tls'])
                self.assertEqual(result['collection'],'atrasada')


if __name__=='__main__':
    unittest.main()
