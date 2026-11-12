# Changelog

## Unreleased

### Binder interface

- Interface version 2 (Phase 1). Replaces the spike interface, which Gotcha
  never copied. From this version on, changes are additive only.
  - `run(RunRequest)`: command, working directory, extra environment,
    timeout and an optional stdin descriptor.
  - `install(IInstallCallback)`, `repair()`, `reset()`.
  - Jobs: `startJob`, `pollJob` (output read from byte offsets), `killJob`.
  - Files: `importFile(fd, guestPath)`, `exportFile(guestPath)`.
  - `ShellInfo` gains `installing`, `dataBytes` and `runningJobs`.
  - Removed the spike-only `spikeInstallRootfs` and `spikeSetForeground`.
- Interface version 1 (Phase 0 spike): `getInfo`, `run`, `openSession`.
