import os
from pathlib import Path
import shutil
import statistics
import subprocess
import tempfile
import time


def measure(label, work):
    work()
    times = []
    for _ in range(5):
        start = time.monotonic_ns()
        work()
        times.append((time.monotonic_ns() - start) / 1e6)
    print(f'{label}: 중앙값 {statistics.median(times):.1f} ms · 범위 {min(times):.1f}–{max(times):.1f} ms', flush=True)


def benchmark(root):
    env = {key: value for key, value in os.environ.items() if not key.startswith('GIT_')}
    env.update(HOME=str(root), GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL='/dev/null')

    def run(*args):
        return subprocess.check_output(args, cwd=root, env=env, timeout=60)

    run('git', 'init', '-q', '--template=', '.')
    files = [root / f'unit{i}.py' for i in range(500)]
    for path in files:
        path.write_text('value = 42\n')
    run('git', 'add', '.')
    run('git', '-c', 'user.name=bench', '-c', 'user.email=bench@example.invalid', 'commit', '-qm', 'fixture')
    files[0].write_text('value = 1234\n')

    def status():
        if run('git', 'status', '--porcelain') != b' M unit0.py\n':
            raise RuntimeError('Git status mismatch')

    def python():
        if run('python3', '-I', '-c', 'import pathlib; print(sum(len(p.read_bytes()) for p in pathlib.Path().glob("*.py")))') != b'5502\n':
            raise RuntimeError('Python read mismatch')

    def node():
        code = 'const fs=require("node:fs");console.log(fs.readdirSync(".").filter(x=>x.endsWith(".py")).reduce((n,p)=>n+fs.readFileSync(p).length,0))'
        if run('node', '-e', code) != b'5502\n':
            raise RuntimeError('Node read mismatch')

    print('임시 저장소 · 500개 파일 · 예열 1회 후 각 5회 · 프로세스 시작 포함')
    measure('Git status', status)
    measure('Python 파일 읽기', python)
    if shutil.which('node'):
        measure('Node.js 파일 읽기', node)
    else:
        print('SKIP: Node.js 없음 · sudo pacman -S nodejs')


if __name__ == '__main__':
    with tempfile.TemporaryDirectory(dir='/tmp', prefix='desk-bench-') as temp:
        benchmark(Path(temp))
