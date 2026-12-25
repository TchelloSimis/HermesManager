"""Synthetic signed requests only. No system service or user state."""
import base64, gzip, json, os, sys, tempfile, time, unittest, uuid
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch
import bridge as b


def public(k):
    return base64.b64encode(k.public_key().public_bytes(b.serialization.Encoding.DER,
        b.serialization.PublicFormat.SubjectPublicKeyInfo)).decode()


def signed(k, op, job, stamp):
    msg=f'{op}:{stamp}:{job}:0'.encode()
    sig=k.sign(msg,b.ec.ECDSA(b.hashes.SHA256()))
    return dict(key=public(k),op=op,job=job,stamp=stamp,cursor=0,sig=base64.b64encode(sig).decode())


def condition(p):
    return 'v2-start-{}-{}-{}'.format(p['epoch'],p['collected'],p['generation'])


class Channel(unittest.TestCase):
    def setUp(self):
        home=Path(self.enterContext(tempfile.TemporaryDirectory(dir=os.environ['TMPDIR'])))
        self.enterContext(patch.multiple(b,HOME=home,ROOT=home,LOG=home/'unused',ENABLE=True))
        self.state=self.enterContext(patch.object(b,'state',return_value=('active','before')))
        self.dispatch=self.enterContext(patch.object(b,'dispatch'))
        self.enterContext(patch.dict(sys.modules,gateway_activity=SimpleNamespace(workload=lambda:0)))
        self.now=int(time.time())
        self.clock=self.enterContext(patch.object(time,'time',return_value=self.now))
        self.owner,self.reader,self.other=[b.ec.generate_private_key(b.ec.SECP256R1()) for _ in range(3)]
        b.init(); (home/'token').write_text('test')
        b.api(dict(op='pair',token='test',key=public(self.owner)))
        self.db=self.enterContext(closing(b.database()))
        with self.db as c:
            b.activate(c,self.now-3600)
            c.execute("insert into coverage values('qa',?,1)",(self.now,))
            c.execute('insert into archive_ready values(1)')
            c.execute("update pace_meta set v=? where k='last_good'",(self.now,))
            c.executemany('insert into samples values(?,?,?)',[(self.now-i,4,self.now+300) for i in range(4)])

    def grant(self, signer=None, key=None):
        return signed(signer or self.owner,'authorize-read',uuid.uuid4().hex+':'+public(key or self.reader),self.clock.return_value)

    def read(self, job='v2-start', op='sync'):
        return b.api(signed(self.reader,op,job,self.clock.return_value))

    def test_authority_and_recovery(self):
        with self.assertRaises(PermissionError):self.read()
        req=self.grant()
        for forgery in [dict(req,job=req['job'].split(':')[0]+':'+public(self.other)),self.grant(self.other),
                        self.grant(key=self.owner),dict(req,op='restart'),dict(req,cursor=1)]:
            with self.assertRaises(Exception):b.api(forgery)
        for diff in (-91,91):
            self.clock.return_value=self.now+diff
            with self.assertRaises(PermissionError):b.api(req)
        self.clock.return_value=self.now
        b.api(req)  # ACK lost. The next process proves possession, never replaces either key.
        b.init(); self.assertEqual(self.read()['total'],4)
        fresh=self.grant();self.assertIs(b.api(fresh)['authorized'],True)
        for bad in [req,fresh,self.grant(key=self.other),self.grant(self.reader,self.other),
                    dict(op='pair',key=public(self.reader),token='test')]:
            with self.assertRaises(PermissionError):b.api(bad)
        job=str(uuid.uuid4())
        with self.assertRaises(PermissionError):self.read(job,'restart')
        for bad in ('ledger-start','labels-start','detail-0',''):
            with self.assertRaises(PermissionError):self.read(bad)
        self.assertEqual(self.read(job,'status')['job'],'unknown')
        self.assertEqual(self.db.execute('select count(*) from jobs').fetchone(),(0,))
        self.assertEqual(b.api(signed(self.owner,'status',job,self.now))['job'],'rejected')
        self.assertEqual(b.api(signed(self.owner,'restart',job,self.now))['job'],'rejected')
        self.dispatch.assert_not_called()
        job=str(uuid.uuid4())
        self.assertEqual(b.api(signed(self.owner,'restart',job,self.now))['job'],'waiting')
        self.assertEqual(self.read(job,'status')['job'],'waiting'); self.state.return_value=('active','after')
        self.assertEqual(self.read(job,'status')['job'],'replaced');self.dispatch.assert_called_once()
        self.assertEqual(self.db.execute('select pk from phone').fetchall(),[(public(self.owner),)])

    def test_expired_while_checking_service(self):
        job=str(uuid.uuid4())
        def slow():
            self.clock.return_value=self.now+91
            return 'active','before'
        self.state.side_effect=slow
        self.assertEqual(b.api(signed(self.owner,'restart',job,self.now))['job'],'rejected')
        self.dispatch.assert_not_called()

    def test_ready_generation_and_writer(self):
        b.api(self.grant()); p=self.read(); job=condition(p)
        with patch.object(b.telemetry,'summary',side_effect=AssertionError):
            same=self.read(job); self.assertIs(same['unchanged'],True); self.assertIs(same['more'],False)
            self.assertNotIn('samples',same)
        with self.assertRaises(Exception):b.api(dict(signed(self.reader,'sync',job,self.now),job='v2-start'))
        with self.db as c:
            c.execute('begin immediate'); c.execute('update samples set u=22')
            with ThreadPoolExecutor(2) as pool:
                a=pool.submit(self.read,job); d=pool.submit(self.read)
                self.assertIs(a.result(2)['unchanged'],True)
                self.assertEqual(d.result(2)['samples'],p['samples'])
        changed=self.read(job);self.assertNotEqual(condition(changed),job)
        self.assertEqual(changed['samples'][0][1],22)
        for sql in ["insert into pace_meta values('loading',1)",'update coverage set ok=0','delete from archive_ready']:
            self.db.execute(sql);self.db.commit()
            self.assertTrue(self.read(condition(changed))['pending'])
            with self.db as c:
                c.execute("delete from pace_meta where k='loading'");c.execute('update coverage set ok=1')
                c.execute('delete from archive_ready');c.execute('insert into archive_ready values(1)')
        for delta in (-91,901):
            self.clock.return_value=self.now+delta
            self.assertTrue(self.read(job)['pending'])

    def test_resume_ttl_and_privacy(self):
        b.api(self.grant())
        with self.db as c:
            c.execute("insert into archive values(?,'qa','abc','chat','CANARY',2)",(self.now,))
            c.execute("insert into labels values('qa','abcdef123456','sk-ABC12345678901234567890123456789','','')")
        with patch.object(b,'READ_ROWS',1):
            p=self.read(); job=p['next']; self.assertTrue(job)
            self.db.execute('update samples set u=55');self.db.commit(); newer=self.read()
            self.assertNotEqual(p['image'],newer['image'])
            while p['more']:
                p=self.read(p['next']);self.assertNotIn('CANARY',str(p));self.assertNotIn('ABC12345',str(p))
                if p['samples']:self.assertEqual(p['samples'][0][1],4)
            self.clock.return_value=self.now+600;self.assertEqual(self.read(job)['offset'],1)
            self.clock.return_value+=1;self.assertEqual(self.read(job),{'expired':True})
            self.assertEqual(self.db.execute("select count(*) from sqlite_master where name='transfer'").fetchone(),(0,))

    def test_no_cut_by_reader_and_no_unready_hit(self):
        with self.db as c:c.execute("delete from pace_meta where k='epoch'")
        b.api(self.grant())
        self.assertEqual(self.read(),{'start_required':True})
        self.assertEqual(b.telemetry.epoch(self.db),0)
        self.assertEqual(self.db.execute('select count(*) from samples').fetchone(),(4,))
        with self.assertRaises(PermissionError):self.read('ledger-start')
        empty=b.api(signed(self.owner,'sync','v2-start',self.now))
        self.assertEqual(empty['total'],0)
        self.assertNotIn('unchanged',self.read(condition(empty)))
        self.assertEqual(b.telemetry.epoch(self.db),self.now)

    def test_legacy_disk_resume_and_new_process(self):
        b.api(self.grant())
        with self.db as c,patch.object(b.telemetry,'PAGE',1):legacy=b.telemetry.image(c,'v2-start')
        self.assertEqual(self.read(legacy['next'])['image'],legacy['image'])
        with patch.object(b,'READ_ROWS',2):
            first=self.read();job=condition(first)
            with patch.object(b,'snapshots',b.Snapshots()) as fresh:
                try:
                    self.assertEqual(self.read(first['next']),{'expired':True})
                    refrozen=self.read(job);self.assertNotEqual(refrozen['generation'],first['generation'])
                    self.assertEqual(refrozen['samples'],first['samples'])
                finally:
                    if fresh.conn:fresh.conn.close()

    def test_clock_skew_and_monotonic_expiry(self):
        b.api(self.grant());req=signed(self.reader,'sync','v2-start',self.now)
        for delta in (-90,90):
            self.clock.return_value=self.now+delta
            self.assertEqual(b.api(req)['total'],4)
        for delta in (-91,91):
            self.clock.return_value=self.now+delta
            with self.assertRaises(PermissionError):b.api(req)
        self.clock.return_value=self.now
        with patch.object(b,'READ_ROWS',2),patch.object(b.time,'monotonic',return_value=10000) as tick:
            first=self.read();tick.return_value+=601
            self.assertEqual(self.read(first['next']),{'expired':True})
            self.clock.return_value=self.now+900
            self.assertTrue(self.read(condition(first))['unchanged'])
            self.clock.return_value+=1
            self.assertTrue(self.read(condition(first))['pending'])

    def test_rollback_and_no_authority_without_owner(self):
        b.api(self.grant());first=self.read()
        self.db.execute('update samples set u=57');self.db.rollback()
        self.assertTrue(self.read(condition(first))['unchanged'])
        with self.db as c:c.execute('delete from phone')
        with self.assertRaises(PermissionError):self.read(condition(first))
        with self.db as c:c.execute('insert into phone values(?)',(public(self.other),))
        with self.assertRaises(PermissionError):self.read(condition(first))

    def test_tls_gzip_and_keepalive(self):
        import http.client, ssl, threading
        b.api(self.grant())
        # Ephemeral loopback fixture only, just like test_bridge.test_tls.
        b.pair('127.0.0.1',38443);srv=b.serve('127.0.0.1',0)
        self.addCleanup(srv.server_close);self.addCleanup(srv.shutdown)
        threading.Thread(target=srv.serve_forever,daemon=True).start()
        tls=ssl.create_default_context(cafile=str(b.ROOT/'cert.pem'))
        conn=http.client.HTTPSConnection('127.0.0.1',srv.server_port,context=tls,timeout=5)
        self.addCleanup(conn.close)
        def get(job):
            req=signed(self.reader,'sync',job,self.now)
            conn.request('POST','/pace',json.dumps(req),{'Accept-Encoding':'gzip'})
            res=conn.getresponse();self.assertEqual(res.status,200)
            self.assertEqual(res.getheader('Cache-Control'),'no-store');self.assertEqual(res.getheader('Content-Encoding'),'gzip')
            return json.loads(gzip.decompress(res.read()))
        with patch.object(b,'READ_ROWS',2):
            p=get('v2-start');socket=conn.sock;self.assertIsNotNone(socket)
            self.assertEqual(get(p['next'])['offset'],2);self.assertIs(conn.sock,socket)

    def test_concurrent_registration(self):
        def try_key(k):
            try:return b.api(self.grant(key=k))['authorized']
            except PermissionError:return False
        with ThreadPoolExecutor(2) as pool:
            self.assertEqual(sum(pool.map(try_key,[self.reader,self.other])),1)


if __name__=='__main__':unittest.main()
