# Third-party sources

| Path | Upstream | Version | Licence |
|---|---|---|---|
| `proot/` | https://github.com/termux/proot (submodule) | `61681c6` (v5.1.107.91) | GPL-2.0 |
| `libandroid-shmem/` | https://github.com/termux/libandroid-shmem (submodule) | `7f0bd7e` (v0.7) | BSD-3-Clause |
| `talloc/` | talloc 2.4.3 release, copied from Mobile-Harness | 2.4.3 | LGPL-3.0-or-later |

The submodule commits are the ones Mobile-Harness
(https://github.com/techjarves/Mobile-Harness, MIT) builds against.
Licence texts shipped in the APK are in `app/src/main/assets/licenses/`.

## Local changes

- `talloc/replace.h` is a small Bionic portability shim written by
  Mobile-Harness in place of Samba's generated configuration (see
  `talloc/README.md`).

No changes to the PRoot or libandroid-shmem sources.
