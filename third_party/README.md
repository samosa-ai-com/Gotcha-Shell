# Third-party sources

| Path | Upstream | Version | Licence |
|---|---|---|---|
| `proot/` | https://github.com/termux/proot (submodule) | `61681c6` (v5.1.107.91) | GPL-2.0 |
| `libandroid-shmem/` | https://github.com/termux/libandroid-shmem (submodule) | `7f0bd7e` (v0.7) | BSD-3-Clause |
| `talloc/` | talloc 2.4.3 release, copied from Mobile-Harness | 2.4.3 | LGPL-3.0-or-later |

The submodule commits are the ones Mobile-Harness
(https://github.com/techjarves/Mobile-Harness, MIT) builds against.

All three are built from these sources into the APK (from versionCode 6),
as `libproot.so`, `libprootloader.so`, `libtalloc.so` and
`libandroid-shmem.so`. Their licence texts, and the commits they were built
from (`proot-SOURCE.txt`), are in `app/src/main/assets/licenses/`.

## The licence rules

Gotcha Shell's own code is AGPL-3.0-or-later. PRoot is GPL-2.0-*only*, and
GPL-2.0-only code cannot be combined with AGPL-3.0 code into one program. Two
programs that talk only through arguments, the environment, files and pipes
are not one program, so:

- **PRoot always runs as its own process.** `libshellspawn.so` forks and
  `execve()`s it. Never link PRoot, talloc or libandroid-shmem into Shell's
  own code, `dlopen` them, or include their headers from it.
- talloc and libandroid-shmem are shared libraries that only PRoot loads.
  talloc's LGPL-3.0 allows this because it stays a replaceable library with
  its source and build here.
- Keep their source here, under `third_party/`. Never copy it into Shell's
  own sources.

GPL-2.0 and LGPL-3.0 require that everyone who gets an APK can get the source
of these parts. This repository is that source, so:

- Every APK handed out, to testers too, is built from a commit that is
  public on the day it is handed out.
- A change to any of the three is published here before or with the APK that
  carries it.
- `proot-SOURCE.txt` names the versions a release was built from. Update it
  whenever one of them moves.
- Never remove a licence text from `app/src/main/assets/licenses/`, or the
  `checkReleaseApkLicences` task that checks them.

## Local changes

- `talloc/replace.h` is a small Bionic portability shim written by
  Mobile-Harness in place of Samba's generated configuration (see
  `talloc/README.md`).

No changes to the PRoot or libandroid-shmem sources.
