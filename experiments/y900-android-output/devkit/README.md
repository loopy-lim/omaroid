# setup09 offline ARM64 devkit

From the repository root run `python3 -B experiments/y900-android-output/devkit/pack.py` on the host (Python 3.11+, curl, GnuPG, bsdtar, GNU tar, zstd). It reuses `build/devkit08/packages/` or downloads the pinned Arch Linux ARM packages over HTTPS. The repository verifier checks each size, SHA-256 and detached signature against the pinned Arch Linux ARM signer before extraction. No package hooks run. The mirror is rolling; keep the verified cache for rebuilds.

The recommended Lab 08 path is the [checked Termux installer](../README.md). It verifies the archive hash before extraction into private storage. Rebuilds can produce a different hash with other tar/zstd versions, file modes or signing receipts. Do not change the installer's pinned hash just to make a mismatch pass. The packager stores hard-linked executables as standalone files because Android rejected hard-link creation in Termux.

For a separate manual guest smoke test, stage only `build/devkit08/devkit08.tar.zst` and its `.sha256` file, comparing the digest to the trusted host output. In a fresh, writable, executable directory in the isolated Arch guest as `omarchy`, not on Android shared storage:

```sh
sha256sum -c devkit08.tar.zst.sha256 &&
bsdtar -xf devkit08.tar.zst &&
sh devkit08/run.sh
```

Allow about 1.4 GiB free including the archive. The kit assumes setup09's `/lib/ld-linux-aarch64.so.1`, `/usr/include` (glibc and Linux headers), `/usr/lib` (glibc linker scripts and CRT objects, gcc-libs, GMP, MPFR and the base runtime libraries), `/bin/sh`, coreutils and grep. It does not replace `/usr` or change pacman. The guest can also use `sh devkit08/run.sh gcc --version` or `sh devkit08/run.sh /bin/sh` to run other commands with the kit on PATH. This is a development subset, not full Arch packages; npm and registry dependencies are not included.

With no arguments the script creates a fresh temporary project, compiles frame-duration aggregation with GCC and deadline counting with Clang, links both into a Rust CLI, then uses Node to run and check four fixtures (including 32-bit sum overflow and a deadline boundary). Cargo is version-checked, not used to fetch or build dependencies. Expect `frame-stats: 4 fixtures passed`, `AArch64`, a binary SHA-256 and `DEVKIT08_OK`. Temporary objects are deleted on exit. This is a functional test, not a frame-rate measurement.

For the larger build, download the [Zstandard 1.5.7 release](https://github.com/facebook/zstd/releases/tag/v1.5.7) archive `zstd-1.5.7.tar.gz`, not the auto-generated GitHub source tarball. Use the published SHA-256 file. Copy it and `zstd-build.sh` to private guest storage and run `omaroid-dev bash zstd-build.sh ./zstd-1.5.7.tar.gz`. The script checks the pinned digest, does a clean and incremental build, and runs both outputs. Use a new temporary directory for each repetition.

Host cross-check with registered qemu-aarch64 binfmt and the existing setup09 sysroot, in `build/devkit08`:

```sh
mkdir smoke && bsdtar -C smoke -xf devkit08.tar.zst
sys=$(realpath ../cpu09/sys)
env -i HOME="$PWD/smoke" QEMU_LD_PREFIX="$sys" LD_LIBRARY_PATH="$sys/usr/lib" \
  CFLAGS="--sysroot=$sys" RUSTFLAGS="-C link-arg=--sysroot=$sys" /bin/sh smoke/devkit08/run.sh
```
