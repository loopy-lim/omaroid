"""Linux-only real process regression; source prepared, not executed by this agent."""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time
import unittest

ROOT=Path(__file__).resolve().parents[1]


def stat(pid):
    path=Path('/proc')/str(pid)
    if path.stat().st_uid!=os.getuid():raise ValueError('owned child UID differs')
    head,tail=(path/'stat').read_text().rsplit(') ',1)
    if int(head.split(' (',1)[0])!=pid:raise ValueError('owned PID differs')
    fields=tail.split()
    return dict(pid=pid,state=fields[0],ppid=int(fields[1]),birth=fields[19])


def await_condition(operation,description):
    deadline=time.monotonic()+3
    while time.monotonic()<deadline:
        if operation():return
        time.sleep(.002)
    raise AssertionError(description)


@unittest.skipUnless(sys.platform.startswith('linux'),'requires real Linux subreaper/proc kernel, never emulated on Darwin')
class AdoptedExit(unittest.TestCase):
    def test_daemon_is_reaped_while_leader_lives_and_leader_status_is_preserved(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);launcher=root/'supervisor';fixture=root/'orphan'
            for source,output in ((ROOT/'native/runtime-supervisor.c',launcher),
                                  (ROOT/'tests/native/runtime_orphan_fixture.c',fixture)):
                subprocess.run(['cc','-std=c11','-Wall','-Wextra','-Werror',str(source),'-o',str(output)],check=True,timeout=30)
            pids=root/'pids';daemon_gate=root/'daemon-release';leader_gate=root/'leader-release';sentinel_gate=root/'sentinel-release'
            supervisor=subprocess.Popen([str(launcher),str(fixture),str(pids),str(daemon_gate),str(leader_gate)],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
            sentinel=subprocess.Popen([str(fixture),'--sentinel',str(sentinel_gate)],stdout=subprocess.PIPE,stderr=subprocess.PIPE)
            try:
                await_condition(pids.exists,'owned fork fixture did not become ready')
                leader,daemon=map(int,pids.read_text().split())
                owned=stat(daemon)
                self.assertEqual(owned['ppid'],supervisor.pid)
                self.assertEqual(stat(leader)['ppid'],supervisor.pid)
                daemon_gate.write_bytes(b'owned-release')
                def reaped():
                    try:return stat(daemon)['birth']!=owned['birth']
                    except FileNotFoundError:return True
                # Z/X of the SAME birth still fails: the actual child must be reaped.
                await_condition(reaped,'adopted daemon remains unreaped while leader is alive')
                self.assertIsNone(supervisor.poll());self.assertIsNone(sentinel.poll())
                self.assertNotIn(stat(leader)['state'],('Z','X','x'))
                leader_gate.write_bytes(b'owned-release')
                output,error=supervisor.communicate(timeout=3)
                self.assertEqual(supervisor.returncode,17);self.assertEqual((output,error),(b'',b''))
                self.assertIsNone(sentinel.poll(),'unrelated owned sentinel was signalled')
                sentinel_gate.write_bytes(b'owned-release');output,error=sentinel.communicate(timeout=3)
                self.assertEqual(sentinel.returncode,0);self.assertEqual((output,error),(b'',b''))
            finally:
                # Release only this test's owned gates even on RED; no global process signals.
                for gate in (daemon_gate,leader_gate,sentinel_gate):gate.write_bytes(b'owned-cleanup-release')
                for process in (supervisor,sentinel):
                    try:process.communicate(timeout=3)
                    except subprocess.TimeoutExpired:
                        process.terminate()
                        try:process.communicate(timeout=3)
                        except subprocess.TimeoutExpired:process.kill();process.communicate(timeout=3)


if __name__=='__main__':unittest.main(verbosity=2)
