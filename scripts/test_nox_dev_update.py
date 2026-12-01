import tempfile
import unittest
import zipfile
from copy import deepcopy
from pathlib import Path
from unittest.mock import patch
import nox_dev_update as mod
from nox_dev_update import *

class PolicyTests(unittest.TestCase):
    def setUp(self):
        self.sha = 'a' * 40
        self.pr = {'number':5,'state':'open','head':{'ref':BRANCH,'sha':self.sha,'repo':{'full_name':REPO}}}
        self.workflow = {'id':1,'head_sha':self.sha,'head_branch':BRANCH,'path':WORKFLOW,'event':'pull_request','status':'completed','conclusion':'success','head_repository':{'full_name':REPO}}

    def test_valid(self):
        validate_run(1,self.sha,self.pr,self.workflow)

    def test_bad_workflow(self):
        for field,val in [('head_sha','b'*40),('head_branch','main'),('path','other'),('event','push'),('status','in_progress'),('conclusion','failure'),('id',2),('head_repository',{'full_name':'other/repo'})]:
            with self.subTest(field=field), self.assertRaises(RuntimeError):
                validate_run(1,self.sha,self.pr,dict(self.workflow,**{field:val}))

    def test_moved_pr(self):
        pr=deepcopy(self.pr);pr['head']['sha']='b'*40
        with self.assertRaises(RuntimeError): validate_run(1,self.sha,pr,self.workflow)

    def test_artifact(self):
        a={'name':ARTIFACT,'expired':False,'digest':'sha256:'+'1'*64,'size_in_bytes':123,'id':2}
        self.assertEqual(choose_artifact([a]),a)
        for items in [[],[a,a],[dict(a,expired=True)],[dict(a,digest=None)],[dict(a,name='other')],[dict(a,size_in_bytes=LIMIT+1)]]:
            with self.assertRaises(RuntimeError): choose_artifact(items)

    def test_package_signature_and_version(self):
        check_update((PACKAGE,52),(PACKAGE,52),'a','a')
        check_update((PACKAGE,52),(PACKAGE,53),'a','a')
        for candidate,signer in [(('other',53),'a'),((PACKAGE,51),'a'),((PACKAGE,53),'b')]:
            with self.assertRaises(RuntimeError): check_update((PACKAGE,52),candidate,'a',signer)

    def test_archive(self):
        with tempfile.TemporaryDirectory() as d:
            root=Path(d); z=root/'ok.zip'; out=root/'out.apk'
            with zipfile.ZipFile(z,'w') as f: f.writestr('app-dev.apk',b'fake')
            with self.assertRaises(RuntimeError): extract_apk(z,out,'0'*64)
            extract_apk(z,out,digest(z)); self.assertEqual(out.read_bytes(),b'fake')

    def test_archive_traversal_and_extra_files(self):
        for names in [['../app-dev.apk'],['app-dev.apk','evil'],['nested/app-dev.apk']]:
            with self.subTest(names=names), tempfile.TemporaryDirectory() as d:
                root=Path(d); z=root/'bad.zip'
                with zipfile.ZipFile(z,'w') as f:
                    for n in names: f.writestr(n,b'fake')
                with self.assertRaises(RuntimeError): extract_apk(z,root/'out.apk',digest(z))

class ExecutionTests(unittest.TestCase):
    def setUp(self):
        self.sha = 'a'*40
        self.patches = []
        def mock(name, **kwargs):
            p = patch.object(mod, name, **kwargs); self.patches.append(p); return p.start()
        p = patch.object(Path, 'is_file', return_value=True)
        self.patches.append(p); p.start()
        self.validate = mock('validate_run')
        self.api = mock('api', return_value={'artifacts': []})
        self.artifact = mock('choose_artifact', return_value={'id':1,'digest':'sha256:'+'1'*64})
        self.download = mock('download')
        self.extract = mock('extract_apk')
        self.info = mock('apk_info', return_value=(PACKAGE,52))
        self.cert = mock('cert', return_value='a')
        self.device = mock('adb_device', return_value=('adb','-s','test'))
        self.pull = mock('pull_installed')
        self.run = mock('run', return_value='Success')
        self.digest = mock('digest', side_effect=['new','old','new'])
    def tearDown(self):
        for p in reversed(self.patches): p.stop()
    def test_prepare_does_not_install(self):
        self.assertEqual(mod.update(1,self.sha)['status'],'PREPARED')
        self.assertFalse(any('install' in c.args for c in self.run.call_args_list))
    def test_verified_install(self):
        self.assertEqual(mod.update(1,self.sha,True)['status'],'INSTALLED_VERIFIED')
        self.assertEqual(sum('install' in c.args for c in self.run.call_args_list),1)
        self.assertEqual(self.pull.call_count,2)
    def test_unknown_install_not_retried(self):
        self.run.side_effect=['signed',RuntimeError('install failed')]
        self.digest.side_effect=['new','old','different']
        self.assertEqual(mod.update(1,self.sha,True)['status'],'UNKNOWN_NO_RETRY')
        self.assertEqual(sum('install' in c.args for c in self.run.call_args_list),1)
    def test_head_changed_prevents_install(self):
        self.validate.side_effect=[None,RuntimeError('moved')]
        with self.assertRaises(RuntimeError): mod.update(1,self.sha,True)
        self.assertFalse(any('install' in c.args for c in self.run.call_args_list))
    def test_persistent_unknown_prevents_next_install(self):
        with tempfile.TemporaryDirectory() as d:
            pending = Path(d)/'pending.json'
            pending.write_text('{"signedSha256":"previous"}')
            with self.assertRaises(RuntimeError): mod.update(1,self.sha,True,pending)
            self.assertTrue(pending.exists())
            self.assertFalse(any('install' in c.args for c in self.run.call_args_list))
    def test_verified_install_clears_pending(self):
        with tempfile.TemporaryDirectory() as d:
            pending = Path(d)/'pending.json'
            self.assertEqual(mod.update(1,self.sha,True,pending)['status'],'INSTALLED_VERIFIED')
            self.assertFalse(pending.exists())

if __name__ == '__main__': unittest.main()
