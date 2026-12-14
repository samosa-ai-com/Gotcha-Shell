// Process spawn with pipes or a pseudo-terminal, for launching PRoot.
// Adapted from Mobile-Harness pocket_spawn.c
// (https://github.com/techjarves/Mobile-Harness), MIT licence, see
// app/src/main/assets/licenses/mobile-harness-MIT.txt.
//
// Java's ProcessBuilder cannot give the child a controlling terminal, and the
// interactive session needs one, so spawning is done here.
#define _GNU_SOURCE
#include <jni.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/prctl.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

static char **to_c_array(JNIEnv *env, jobjectArray array) {
    jsize count = (*env)->GetArrayLength(env, array);
    char **out = calloc((size_t)count + 1, sizeof(char *));
    if (!out) return NULL;
    for (jsize i = 0; i < count; i++) {
        jstring value = (jstring)(*env)->GetObjectArrayElement(env, array, i);
        const char *utf = (*env)->GetStringUTFChars(env, value, NULL);
        out[i] = strdup(utf);
        (*env)->ReleaseStringUTFChars(env, value, utf);
        (*env)->DeleteLocalRef(env, value);
    }
    return out;
}

static void free_c_array(char **array) {
    if (!array) return;
    for (char **p = array; *p; p++) free(*p);
    free(array);
}

static void close_fd(int *fd) {
    if (*fd >= 0) close(*fd);
    *fd = -1;
}

// options = {stdin_fd, rows, cols}. Returns {pid, fd1, fd2, fd3}, or null.
// rows > 0 requests a pty of rows x cols.
// With a pty: fd1 is the pty master, fd2 and fd3 are -1.
// Without:    fd2 reads stdout, fd3 reads stderr. If stdin_fd >= 0 the child
//             reads it as stdin (the caller keeps ownership) and fd1 is -1;
//             otherwise fd1 writes the child's stdin.
JNIEXPORT jintArray JNICALL
Java_com_gotcha_shell_runtime_NativeSpawn_spawn(JNIEnv *env, jobject self, jobjectArray java_argv,
                                                 jobjectArray java_env, jstring java_cwd,
                                                 jintArray java_options) {
    (void)self;
    jint options[3] = {-1, 0, 0};
    (*env)->GetIntArrayRegion(env, java_options, 0, 3, options);
    const int stdin_fd = options[0];
    const jint rows = options[1], cols = options[2];
    const int use_pty = rows > 0;
    char **argv = to_c_array(env, java_argv);
    char **envp = to_c_array(env, java_env);
    const char *cwd_utf = (*env)->GetStringUTFChars(env, java_cwd, NULL);
    char *cwd = strdup(cwd_utf);
    (*env)->ReleaseStringUTFChars(env, java_cwd, cwd_utf);
    jintArray result = NULL;
    int master = -1;
    char *slave_name = NULL;
    int in_pipe[2] = {-1, -1}, out_pipe[2] = {-1, -1}, err_pipe[2] = {-1, -1};
    if (!argv || !envp || !cwd) goto done;

    if (use_pty) {
        master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
        if (master < 0 || grantpt(master) != 0 || unlockpt(master) != 0) goto fail;
        const char *name = ptsname(master);
        if (!name || !(slave_name = strdup(name))) goto fail;
    } else if ((stdin_fd < 0 && pipe2(in_pipe, O_CLOEXEC) != 0) || pipe2(out_pipe, O_CLOEXEC) != 0 ||
               pipe2(err_pipe, O_CLOEXEC) != 0) {
        goto fail;
    }

    pid_t pid = fork();
    if (pid < 0) goto fail;
    if (pid == 0) {
        // Own session (pty) or process group (pipes), so kill(-pid) stops PRoot
        // and everything it started.
        if (use_pty) {
            if (setsid() < 0) _exit(126);
            int slave = open(slave_name, O_RDWR);
            if (slave < 0 || ioctl(slave, TIOCSCTTY, 0) != 0) _exit(126);
            struct winsize size = {
                .ws_row = (unsigned short)rows,
                .ws_col = (unsigned short)(cols > 0 ? cols : 80),
            };
            ioctl(slave, TIOCSWINSZ, &size);
            dup2(slave, STDIN_FILENO);
            dup2(slave, STDOUT_FILENO);
            dup2(slave, STDERR_FILENO);
            if (slave > STDERR_FILENO) close(slave);
        } else {
            setpgid(0, 0);
            dup2(stdin_fd >= 0 ? stdin_fd : in_pipe[0], STDIN_FILENO);
            dup2(out_pipe[1], STDOUT_FILENO);
            dup2(err_pipe[1], STDERR_FILENO);
        }
        // Every inherited descriptor other than 0-2 must not leak into the
        // guest, including Binder and the app's own files.
        for (int fd = 3; fd < 1024; fd++) close(fd);
        signal(SIGPIPE, SIG_DFL);
        // The app's runtime blocks SIGQUIT, SIGUSR1, SIGPIPE and SIGTERM in its
        // threads, and a blocked mask survives fork() and execve(). Unblock
        // everything, or PRoot never sees the SIGQUIT that ends a terminal
        // session and the guest's programs never see SIGPIPE or SIGTERM.
        sigset_t none;
        sigemptyset(&none);
        sigprocmask(SIG_SETMASK, &none, NULL);
        if (chdir(cwd) != 0) _exit(126);
        prctl(PR_SET_DUMPABLE, 1, 0, 0, 0);
        execve(argv[0], argv, envp);
        dprintf(STDERR_FILENO, "exec %s failed: %s\n", argv[0], strerror(errno));
        _exit(127);
    }

    jint values[4];
    values[0] = pid;
    if (use_pty) {
        values[1] = master;
        values[2] = -1;
        values[3] = -1;
        master = -1;
    } else {
        setpgid(pid, pid);
        close_fd(&in_pipe[0]);
        close_fd(&out_pipe[1]);
        close_fd(&err_pipe[1]);
        values[1] = in_pipe[1];
        values[2] = out_pipe[0];
        values[3] = err_pipe[0];
        in_pipe[1] = out_pipe[0] = err_pipe[0] = -1;
    }
    result = (*env)->NewIntArray(env, 4);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, 4, values);
    goto done;

fail:
    close_fd(&master);
done:
    for (int i = 0; i < 2; i++) {
        close_fd(&in_pipe[i]);
        close_fd(&out_pipe[i]);
        close_fd(&err_pipe[i]);
    }
    free(slave_name);
    free_c_array(argv);
    free_c_array(envp);
    free(cwd);
    return result;
}

// Exit code, 128+signal if killed, -2 if still running (no_hang), or
// -128-errno on error.
JNIEXPORT jint JNICALL
Java_com_gotcha_shell_runtime_NativeSpawn_waitFor(JNIEnv *env, jobject self, jint pid,
                                                   jboolean no_hang) {
    (void)env; (void)self;
    int status = 0;
    pid_t value;
    do {
        value = waitpid(pid, &status, no_hang ? WNOHANG : 0);
    } while (value < 0 && errno == EINTR);
    if (value == 0) return -2;
    if (value < 0) return -128 - errno;
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return 128 + WTERMSIG(status);
    return -1;
}

JNIEXPORT jint JNICALL
Java_com_gotcha_shell_runtime_NativeSpawn_kill(JNIEnv *env, jobject self, jint pid, jint sig) {
    (void)env; (void)self;
    // The child leads its own group; fall back to the pid if it exited
    // before the group existed.
    int result = kill(-pid, sig);
    if (result != 0 && errno == ESRCH) result = kill(pid, sig);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_gotcha_shell_runtime_NativeSpawn_setWindowSize(JNIEnv *env, jobject self, jint fd,
                                                         jint rows, jint cols) {
    (void)env; (void)self;
    struct winsize size = {.ws_row = (unsigned short)rows, .ws_col = (unsigned short)cols};
    return ioctl(fd, TIOCSWINSZ, &size);
}
