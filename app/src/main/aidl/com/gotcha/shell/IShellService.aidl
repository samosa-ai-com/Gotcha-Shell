// Binder interface between Gotcha and Gotcha Shell.
//
// Gotcha carries a copy of this directory. Changes are additive only: never
// reorder, rename or remove methods or fields. Add new ones at the end, raise
// ShellService.INTERFACE_VERSION and note the change in CHANGELOG.md.
//
// Phase 0 (spike): the spike* methods exist only to answer the spike
// questions and will be replaced by install()/repair() in Phase 1.
package com.gotcha.shell;

import com.gotcha.shell.RunResult;
import com.gotcha.shell.ShellInfo;

interface IShellService {
    ShellInfo getInfo();

    /** Runs cmd with /bin/sh -c inside the rootfs. Output is capped at 32 KB per stream. */
    RunResult run(String cmd, int timeoutSeconds);

    /** Starts a login shell on a pty; returns our end of a socket pair carrying its bytes. */
    ParcelFileDescriptor openSession(int rows, int cols);

    /** Spike only: download and unpack an Ubuntu base release ("20.04", "22.04", "24.04") and make it active. */
    String spikeInstallRootfs(String release);

    /** Spike only: run the service in the foreground or not, to compare process-kill behaviour. */
    void spikeSetForeground(boolean foreground);
}
