#!/usr/bin/env python3
"""Build the ordinary Linux reaper separately from the historical launcher outputs."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
from android_elf import verify_android_elf
from runtime_supervisor_inputs import SOURCE, SOURCE_SHA, SOURCES, ARTIFACT, RECEIPT, LINK_FLAGS, checked_bytes

ROOT = Path(__file__).resolve().parents[1]
NDK_VERSION = '27.1.12297006'


def source_hashes():
    return {name: hashlib.sha256(checked_bytes(ROOT, name)[1]).hexdigest() for name in SOURCES}


def main():
    sdk = Path(os.environ.get('ANDROID_SDK_ROOT', Path.home()/'Library/Android/sdk'))
    ndk = Path(os.environ['ANDROID_NDK_HOME']) if os.environ.get('ANDROID_NDK_HOME') else sdk/'ndk'/NDK_VERSION
    compiler = ndk/'toolchains/llvm/prebuilt/darwin-x86_64/bin/aarch64-linux-android28-clang'
    if not compiler.is_file():
        print('오류: pinned Android NDK ARM64 clang이 필요합니다. ANDROID_NDK_HOME을 지정하세요.', file=sys.stderr)
        return 2
    revisions = re.findall(r'^Pkg\.Revision\s*=\s*(\S+)\s*$', (ndk/'source.properties').read_text(), re.M)
    if revisions != [NDK_VERSION]: raise RuntimeError('Expected pinned Android NDK '+NDK_VERSION)
    inputs = source_hashes()
    if inputs[SOURCE] != SOURCE_SHA: raise RuntimeError('Expected reviewed ordinary reaping source')
    output, receipt_path = ROOT/ARTIFACT, ROOT/RECEIPT
    for path in (output, receipt_path):
        if path.resolve() != path: raise RuntimeError('Unredirected runtime supervisor output required')
        if path.exists(): checked_bytes(ROOT, str(path.relative_to(ROOT)))
    output.parent.mkdir(parents=True, exist_ok=True)
    flags = ['-std=c11', '-O2', '-Wall', '-Wextra', '-Werror', '-fstack-protector-strong',
        '-fPIE', '-pie', '-ffile-prefix-map='+str(ROOT)+'=.', *LINK_FLAGS,
        '-Wl,-z,relro,-z,now,-z,noexecstack']
    # Temporary output never shares the historical build/native location.
    with tempfile.TemporaryDirectory(prefix='.runtime-supervisor-', dir=output.parent) as temporary:
        binary = Path(temporary)/'libloopy_runtime.so'
        command = [str(compiler), *flags, str(ROOT/SOURCE), '-o', str(binary)]
        subprocess.run(command, check=True)
        _, data = checked_bytes(ROOT, str(binary.relative_to(ROOT)))
        elf = verify_android_elf(data)
        try: unchanged = source_hashes() == inputs
        except OSError as error: raise RuntimeError('Source changed during runtime supervisor build') from error
        if not unchanged: raise RuntimeError('Source changed during runtime supervisor build')
        receipt = dict(compiler=str(compiler), api=28, abi='arm64-v8a', ndk=NDK_VERSION,
            source=SOURCE, output=ARTIFACT, bytes=len(data), command=command, inputs=inputs,
            link_flags=LINK_FLAGS, elf=elf, source_sha256=inputs[SOURCE],
            binary_sha256=hashlib.sha256(data).hexdigest())
        record = Path(temporary)/'runtime-supervisor-receipt.json'
        record.write_text(json.dumps(receipt, indent=2)+'\n')
        os.replace(binary, output)
        os.replace(record, receipt_path)
    print('Built ordinary runtime supervisor: '+str(output))
    return 0


if __name__ == '__main__': sys.exit(main())
