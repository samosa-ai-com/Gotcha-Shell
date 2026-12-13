package com.gotcha.shell;

oneway interface IInstallCallback {
    /**
     * phase is "download", "verify", "extract" or "configure" for the Linux
     * system. total is -1 when unknown. (The retired runtime install used to
     * report "download-runtime", "verify-runtime" and "install-runtime";
     * installRuntime now returns at once and never reports progress.)
     */
    void onProgress(String phase, long done, long total);
}
