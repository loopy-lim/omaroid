from pathlib import Path
import subprocess
import tempfile
import unittest


DESK = Path(__file__).parent.resolve() / 'guest' / 'omaroid-desk'


class DeskTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.source = self.root / 'source'
        self.dest = self.root / 'destination'
        self.stub('ssh', '''printf '%s' "${TERM:-}" > term
printf '%s\\n' "$@" > args
case "${!#}" in
    *pbpaste) cat source; exit "${FAIL:-0}";;
    *pbcopy) cat > destination;;
esac''')
        self.stub('sftp', 'printf "%s\\n" "$@" > args')
        self.stub('wl-paste', 'cat source; exit "${FAIL:-0}"')
        self.stub('wl-copy', 'cat > destination')

    def stub(self, name, body):
        path = self.root / name
        path.write_text('#!/bin/bash\nset -eu\n' + body + '\n')
        path.chmod(0o700)

    def desk(self, *args, fail=False):
        env = dict(HOME=str(self.root), PATH=f'{self.root}:/usr/bin:/bin', FAIL=str(int(fail)))
        return subprocess.run(['bash', DESK, *args], cwd=self.root, env=env, capture_output=True, timeout=10)

    def test_ssh_and_sftp(self):
        for command in ('remote', 'files'):
            for target in ('-V', 'a;b', 'me@-bad', 'a b', 'host\ncmd', '$(date)'):
                self.assertEqual(self.desk(command, target).returncode, 2)
            self.assertFalse((self.root / 'args').exists())
            self.assertEqual(self.desk(command, 'dev@mac.local').returncode, 0)
            args = (self.root / 'args').read_text().splitlines()
            if command == 'remote':
                self.assertEqual((self.root / 'term').read_text(), 'xterm-256color')
            self.assertIn('ForwardAgent=no', args)
            self.assertEqual(args[args.index('--') + 1], 'dev@mac.local')
            self.assertNotIn('StrictHostKeyChecking=no', args)
            (self.root / 'args').unlink()

    def test_clipboard_only_replaces_after_complete_valid_read(self):
        for command in ('to-mac', 'from-mac'):
            for data in ('한글\n$PATH\n'.encode(), b'x' * 65536):
                self.source.write_bytes(data)
                result = self.desk(command, 'mac')
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(self.dest.read_bytes(), data)
            for data in (b'', b'a\0b', b'x' * 65537, b'\xff', b'partial'):
                self.source.write_bytes(data)
                self.dest.write_bytes(b'keep')
                result = self.desk(command, 'mac', fail=data == b'partial')
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(self.dest.read_bytes(), b'keep')

    def test_benchmark_isolates_git_environment(self):
        index = self.root / 'outside-index'
        gitdir = self.root / 'outside-git'
        env = dict(PATH='/usr/bin:/bin', HOME=str(self.root), GIT_INDEX_FILE=str(index), GIT_DIR=str(gitdir))
        result = subprocess.run(['python3', '-I', DESK.with_name('desk-bench.py')], env=env,
                                capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertFalse(index.exists())
        self.assertFalse(gitdir.exists())

    def test_project_restore_is_data_not_shell(self):
        env = dict(HOME=str(self.root), PATH='/usr/bin:/bin')
        project = self.root / '프로젝트 $(touch injected)'
        project.mkdir()
        script = DESK.with_name('omaroid-studio')

        def run(action, cwd=self.root):
            return subprocess.run(['bash', script, action], cwd=cwd, input=b'pwd -P\n', env=env,
                                  capture_output=True, timeout=5, check=True).stdout.decode().strip()

        run('remember', project)
        self.assertEqual(run('resume'), str(project))
        self.assertFalse((self.root / 'injected').exists())
        project.rmdir()
        project.symlink_to(self.root.parent)
        self.assertEqual(run('resume'), str(self.root))
        run('forget')
        self.assertFalse((self.root / '.local/state/omaroid/project').exists())

    def test_dropped_ssh_does_not_retry_without_a_terminal(self):
        self.stub('ssh', 'echo try >> attempts; exit 255')
        result = subprocess.run(['bash', DESK, 'remote', 'mac'], cwd=self.root,
                                env=dict(PATH=f'{self.root}:/usr/bin:/bin'), input=b'y\n', timeout=5)
        self.assertEqual(result.returncode, 255)
        self.assertEqual((self.root / 'attempts').read_text(), 'try\n')

    def test_existing_project_survives(self):
        projects = self.root / 'Projects'
        projects.mkdir()
        (projects / 'existing').write_text('keep')
        result = subprocess.run(['/bin/bash', DESK, 'dev'], cwd=self.root, capture_output=True,
                                env=dict(HOME=str(self.root), PATH=f'{self.root}:/usr/bin:/bin'), timeout=10)
        self.assertEqual(result.returncode, 0)
        self.assertEqual((projects / 'existing').read_text(), 'keep')
