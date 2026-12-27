#!/usr/bin/env python3
"""Host-side gate for build_launcher.py: job planning, priority scope, jobserver and signal behaviour."""
import json
import os
import selectors
import shlex
import shutil
import signal
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[2]
LAUNCHER = Path(__file__).resolve().parent / 'build_launcher.py'
SCRATCH = ROOT / 'build' / 'y900-scheduling'
MAKE = shutil.which('make')

FAKE_MAKE = '''#!{python}
import json, os, signal, sys, time
for sig in (signal.SIGINT, signal.SIGTERM, signal.SIGHUP, signal.SIGQUIT):
    signal.signal(sig, signal.SIG_DFL)
def is_open(fd):
    try:
        os.fstat(fd)
        return True
    except OSError:
        return False
if os.environ.get('FAKE_MAKE_TOUCH'):
    open(os.environ['FAKE_MAKE_TOUCH'], 'w').close()
fds = [int(fd) for fd in os.environ.get('FAKE_MAKE_FDS', '').split(',') if fd]
print(json.dumps({{
    'pid': os.getpid(),
    'argv': sys.argv[1:],
    'nice': os.getpriority(os.PRIO_PROCESS, 0),
    'ppid_nice': os.getpriority(os.PRIO_PROCESS, os.getppid()),
    'affinity': sorted(os.sched_getaffinity(0)),
    'open_fds': [fd for fd in fds if is_open(fd)],
}}), flush=True)
if os.environ.get('FAKE_MAKE_SIGNAL'):
    os.kill(os.getpid(), int(os.environ['FAKE_MAKE_SIGNAL']))
time.sleep(float(os.environ.get('FAKE_MAKE_SLEEP', '0')))
sys.exit(int(os.environ.get('FAKE_MAKE_EXIT', '0')))
'''

PROBE = '''import json, os, time
print(json.dumps({'pid': os.getpid(), 'nice': os.getpriority(os.PRIO_PROCESS, 0),
                  'affinity': sorted(os.sched_getaffinity(0)),
                  'makeflags': os.environ.get('MAKEFLAGS', '')}), flush=True)
time.sleep(float(os.environ.get('PROBE_SLEEP', '0')))
'''


def alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False


def read_line(proc, timeout=20):
    with selectors.DefaultSelector() as selector:
        selector.register(proc.stdout, selectors.EVENT_READ)
        if not selector.select(timeout):
            raise TimeoutError('no output from ' + str(proc.args))
        return proc.stdout.readline()


def json_line(text):
    return json.loads(next(line for line in text.splitlines() if line.startswith('{')))


def read_json(proc, timeout=20):
    while True:
        line = read_line(proc, timeout)
        if not line:
            raise AssertionError('exited before reporting: ' + proc.stderr.read())
        if line.startswith('{'):
            return json.loads(line)


class LauncherTests(unittest.TestCase):
    def setUp(self):
        SCRATCH.mkdir(parents=True, exist_ok=True)
        scratch = tempfile.TemporaryDirectory(dir=SCRATCH)
        self.addCleanup(scratch.cleanup)
        self.dir = Path(scratch.name)
        self.fake_make = self.write('fake-make.py', FAKE_MAKE.format(python=sys.executable), executable=True)
        self.probe = self.write('probe.py', PROBE)
        self.env = {key: value for key, value in os.environ.items() if key not in ('MAKEFLAGS', 'GNUMAKEFLAGS')}
        self.env['PYTHONDONTWRITEBYTECODE'] = '1'
        self.granted = len(os.sched_getaffinity(0))
        self.nice = os.getpriority(os.PRIO_PROCESS, 0)

    def write(self, name, text, executable=False):
        path = self.dir / name
        path.write_text(text)
        if executable:
            path.chmod(0o755)
        return path

    def makefile(self, recipe):
        return self.write('Makefile', 'all:\n\t' + recipe + '\n')

    def probe_recipe(self, prefix=''):
        return '@' + prefix + shlex.quote(sys.executable) + ' ' + shlex.quote(str(self.probe))

    def command(self, args, make=None):
        return [sys.executable, '-B', str(LAUNCHER)] + (['--make', str(make)] if make else []) + list(args)

    def spawn(self, *args, make=None, env=None, **kwargs):
        return subprocess.Popen(self.command(args, make), env=env or self.env, stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, text=True, **kwargs)

    def run_launcher(self, *args, make=None, env=None, **kwargs):
        return subprocess.run(self.command(args, make), env=env or self.env, capture_output=True, text=True,
                              timeout=30, **kwargs)

    def plan(self, *args, **kwargs):
        proc = self.run_launcher('--plan', *args, **kwargs)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        return json.loads(proc.stdout)

    def fake(self, *args, **kwargs):
        """Run the fake make through the launcher; return its report and the completed process."""
        proc = self.run_launcher(*args, make=self.fake_make, **kwargs)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        return json.loads(proc.stdout), proc

    def test_plan_defaults_from_granted_cpus(self):
        plan = self.plan('--', 'target', 'CC=gcc')
        self.assertEqual((plan['granted_cpus'], plan['reserve'], plan['jobs'], plan['nice']),
                         (self.granted, 1, max(1, self.granted - 1), 10))
        self.assertTrue(plan['add_jobs'])
        self.assertEqual(plan['argv'], ['make', '-j%d' % max(1, self.granted - 1), 'target', 'CC=gcc'])

    def test_reserve_beyond_granted_cpus_clamps_to_one_job(self):
        plan = self.plan('--reserve', str(self.granted + 5))
        self.assertEqual((plan['granted_cpus'], plan['jobs'], plan['add_jobs']), (self.granted, 1, True))
        _, proc = self.fake('--reserve', str(self.granted + 5), '--', 'target')
        self.assertIn('지킬 수 없어', proc.stderr)
        _, proc = self.fake('--reserve', str(self.granted - 1), '--', 'target')
        self.assertIn('중 %d개를 비워' % (self.granted - 1), proc.stderr)

    def test_granted_cpus_follow_affinity_not_numbering(self):
        cpus = sorted(os.sched_getaffinity(0))
        if len(cpus) < 2:
            self.skipTest('needs two or more granted CPUs')
        subset = set(cpus[1::2])
        restrict = {'preexec_fn': lambda: os.sched_setaffinity(0, subset)}
        plan = self.plan(**restrict)
        self.assertEqual((plan['granted_cpus'], plan['jobs']), (len(subset), max(1, len(subset) - 1)))
        report, _ = self.fake('--', 'target', **restrict)
        self.assertEqual(report['argv'], ['-j%d' % max(1, len(subset) - 1), 'target'])
        self.assertEqual(report['affinity'], sorted(subset))

    def test_only_make_gets_the_nice_value(self):
        for nice in (0, 3, 10):
            with self.subTest(nice=nice):
                report, _ = self.fake('--nice', str(nice), '--')
                self.assertEqual(report['nice'], min(19, self.nice + nice))
                self.assertEqual(report['ppid_nice'], self.nice)

    def test_plan_and_run_agree(self):
        report, _ = self.fake('--reserve', '2', '--', '-C', 'build dir', 'target')
        plan = self.plan('--reserve', '2', '--', '-C', 'build dir', 'target')
        self.assertEqual(report['argv'], plan['argv'][1:])

    def test_double_dash_ends_launcher_options(self):
        report, _ = self.fake('--', '-j4', '--', 'target')
        self.assertEqual(report['argv'], ['-j4', '--', 'target'])
        report, _ = self.fake('--', '--nice', '7', 'target')
        self.assertEqual(report['argv'], ['-j%d' % max(1, self.granted - 1), '--nice', '7', 'target'])
        self.assertEqual(report['nice'], self.nice + 10)

    def test_explicit_parallelism_is_passed_through(self):
        forms = (['-j2'], ['-j'], ['-j', '2'], ['-sj2'], ['-ksj'], ['--jobs=3'], ['--jobs'], ['--jobs', '3'])
        for form in forms:
            with self.subTest(form=form):
                report, proc = self.fake('--', *form, 'target')
                self.assertEqual(report['argv'], form + ['target'])
                self.assertIn('명시된 -j/--jobs', proc.stderr)

    def test_makeflags_parallelism_is_passed_through(self):
        forms = ('-j3', ' -j3 --jobserver-auth=fifo:/tmp/GMfifo-x', 'j', 'ksj', '--jobs 3', '-k -j 2', '-sj3')
        for makeflags in forms:
            with self.subTest(makeflags=makeflags):
                env = dict(self.env, MAKEFLAGS=makeflags)
                report, proc = self.fake('--', 'target', env=env)
                self.assertEqual(report['argv'], ['target'])
                self.assertNotIn('jobserver fd', proc.stderr)
        for makeflags in ('-j2', '--jobs=4'):
            with self.subTest(gnumakeflags=makeflags):
                report, proc = self.fake('--', 'target', env=dict(self.env, GNUMAKEFLAGS=makeflags))
                self.assertEqual(report['argv'], ['target'])
                self.assertIn('명시된 -j/--jobs', proc.stderr)

    def test_jobserver_fds_are_inherited_by_make(self):
        read, write = os.pipe()
        self.addCleanup(os.close, read)
        self.addCleanup(os.close, write)
        self.assertFalse(os.get_inheritable(read))
        env = dict(self.env, MAKEFLAGS=' -j4 --jobserver-auth=%d,%d' % (read, write), FAKE_MAKE_FDS='%d,%d' % (read, write))
        report, proc = self.fake('--', 'target', env=env, pass_fds=(read, write))
        self.assertEqual(report['argv'], ['target'])
        self.assertEqual(report['open_fds'], [read, write])
        self.assertIn('jobserver fd %d,%d 넘김' % (read, write), proc.stderr)
        plan = self.plan('--', 'target', env=env, pass_fds=(read, write))
        self.assertEqual((plan['add_jobs'], plan['jobserver'], plan['jobserver_fds']), (False, True, [read, write]))

    def test_unusable_jobserver_is_left_to_make(self):
        forms = ('-j4 --jobserver-auth=3,4', '-j4 --jobserver-auth=-2,-2', '-j4 --jobserver-auth=fifo:/tmp/GMfifo-x',
                 '-j4 --jobserver-auth=3,4 --jobserver-auth=-2,-2', '--jobserver-fds=-1,-1')
        for form in forms:
            with self.subTest(makeflags=form):
                env = dict(self.env, MAKEFLAGS=form, FAKE_MAKE_FDS='3,4')
                report, proc = self.fake('target', env=env)
                self.assertEqual(report['argv'], ['target'])
                self.assertEqual(report['open_fds'], [])
                self.assertNotIn('jobserver fd', proc.stderr)
                self.assertNotIn('Traceback', proc.stderr)

    def test_plan_does_not_start_make(self):
        touch = self.dir / 'touched'
        plan = self.plan('--', 'target', make=self.fake_make, env=dict(self.env, FAKE_MAKE_TOUCH=str(touch)))
        self.assertEqual(plan['argv'], [str(self.fake_make), '-j%d' % max(1, self.granted - 1), 'target'])
        self.assertFalse(touch.exists())

    def test_reject_priority_raise_even_when_permitted(self):
        for value in ('-5', '20'):
            proc = self.run_launcher('--nice', value, '--', make=self.fake_make)
            self.assertEqual(proc.returncode, 2)
            self.assertFalse(proc.stdout)
            self.assertNotIn('Traceback', proc.stderr)

    def test_make_separator_and_jobserver_option(self):
        self.assertTrue(self.plan('--', '--', '-j2')['add_jobs'])
        self.assertTrue(self.plan('--', '-fjobs.mk')['add_jobs'])
        plan = self.plan('--', '--jobserver-auth=fifo:/tmp/fifo')
        self.assertTrue(plan['jobserver'])
        self.assertFalse(plan['add_jobs'])
        self.assertIsNone(plan['jobs'])

    def test_missing_make_is_127_and_unexecutable_make_is_126(self):
        proc = self.run_launcher('--', make=self.dir / 'missing')
        self.assertEqual((proc.returncode, 'Traceback' in proc.stderr), (127, False))
        self.assertIn('찾을 수 없음', proc.stderr)
        plain = self.write('plain', '#!/bin/sh\n', executable=False)
        proc = self.run_launcher('--', make=plain)
        self.assertEqual((proc.returncode, 'Traceback' in proc.stderr), (126, False))
        self.assertIn('실행 실패', proc.stderr)

    def test_invalid_options_are_rejected(self):
        for option in (['--reserve', '-1'], ['--reserve', 'two'], ['--nice', 'high']):
            with self.subTest(option=option):
                proc = self.run_launcher(*option, '--', make=self.fake_make)
                self.assertEqual(proc.returncode, 2)
                self.assertNotIn('Traceback', proc.stderr)

    def test_exit_status_is_mirrored(self):
        for code in (0, 3, 1):
            with self.subTest(code=code):
                proc = self.run_launcher('--', make=self.fake_make, env=dict(self.env, FAKE_MAKE_EXIT=str(code)))
                self.assertEqual(proc.returncode, code)

    def test_make_killed_by_signal_is_mirrored(self):
        for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGKILL):
            with self.subTest(signal=sig):
                proc = self.run_launcher('--', make=self.fake_make, env=dict(self.env, FAKE_MAKE_SIGNAL=str(sig)))
                self.assertEqual(proc.returncode, -sig)

    def test_signal_to_launcher_reaches_make_at_same_pid(self):
        for sig in (signal.SIGTERM, signal.SIGINT, signal.SIGHUP):
            with self.subTest(signal=sig):
                proc = self.spawn('--', make=self.fake_make, env=dict(self.env, FAKE_MAKE_SLEEP='30'))
                child = json.loads(read_line(proc))['pid']
                self.assertEqual(child, proc.pid)
                self.assertTrue(alive(child))
                os.kill(proc.pid, sig)
                self.assertEqual(proc.wait(timeout=20), -sig)
                proc.stdout.close()
                proc.stderr.close()
                self.assertFalse(alive(child))

    @unittest.skipUnless(MAKE, 'GNU make is not installed')
    def test_real_make_runs_with_planned_jobs_and_nice(self):
        self.makefile(self.probe_recipe())
        proc = self.run_launcher('--', '-C', str(self.dir))
        self.assertEqual(proc.returncode, 0, proc.stderr)
        report = json_line(proc.stdout)
        jobs = max(1, self.granted - 1)
        self.assertEqual(report['nice'], min(19, self.nice + 10))
        self.assertEqual(report['affinity'], sorted(os.sched_getaffinity(0)))
        self.assertRegex(report['makeflags'], r'(^|\s)-j%d(\s|$)' % jobs)
        if jobs > 1:
            self.assertIn('--jobserver-', report['makeflags'])

    @unittest.skipUnless(MAKE, 'GNU make is not installed')
    def test_real_make_exit_status_matches_direct_run(self):
        self.makefile('@exit 7')
        direct = subprocess.run([MAKE, '-C', str(self.dir)], env=self.env, capture_output=True, text=True, timeout=30)
        self.assertNotEqual(direct.returncode, 0)
        proc = self.run_launcher('--', '-C', str(self.dir))
        self.assertEqual(proc.returncode, direct.returncode)
        self.assertIn('Error', proc.stderr)

    @unittest.skipUnless(MAKE, 'GNU make is not installed')
    def test_real_make_keeps_parent_jobserver(self):
        inner = self.write('inner.mk', 'all:\n' + '\t' + self.probe_recipe() + '\n')
        outer = self.write('outer.mk', 'all:\n\t+@%s -B %s -- -f %s\n' % (
            shlex.quote(sys.executable), shlex.quote(str(LAUNCHER)), shlex.quote(str(inner))))
        proc = subprocess.run([MAKE, '-C', str(self.dir), '-f', str(outer), '-j4'], env=self.env,
                              capture_output=True, text=True, timeout=30)
        self.assertEqual(proc.returncode, 0, proc.stderr)
        self.assertNotIn('forced in submake', proc.stderr)
        self.assertNotIn('jobserver unavailable', proc.stderr)
        self.assertIn('jobserver가 이미 있어', proc.stderr)
        report = json_line(proc.stdout)
        self.assertRegex(report['makeflags'], r'(^|\s)-j4(\s|$)')
        self.assertIn('--jobserver-', report['makeflags'])
        self.assertEqual(report['nice'], min(19, self.nice + 10))

    @unittest.skipUnless(MAKE, 'GNU make is not installed')
    def test_terminal_style_signal_matches_direct_make(self):
        self.makefile(self.probe_recipe('PROBE_SLEEP=30 '))
        for sig in (signal.SIGINT, signal.SIGTERM):
            with self.subTest(signal=sig):
                results = []
                for command in (self.command(['--', '-C', str(self.dir)]), [MAKE, '-C', str(self.dir)]):
                    with subprocess.Popen(command, env=self.env, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                          text=True, start_new_session=True) as proc:
                        child = read_json(proc)['pid']
                        os.killpg(proc.pid, sig)
                        results.append((proc.wait(timeout=20), alive(child)))
                self.assertEqual(results[0], results[1])
                self.assertEqual(results[0], (-sig, False))


if __name__ == '__main__':
    unittest.main()
