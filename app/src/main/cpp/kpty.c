#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

#ifndef MFD_CLOEXEC
#define MFD_CLOEXEC 0x0001U
#endif

#ifndef AT_EMPTY_PATH
#define AT_EMPTY_PATH 0x1000
#endif

#ifndef __NR_memfd_create
#if defined(__aarch64__)
#define __NR_memfd_create 279
#elif defined(__x86_64__)
#define __NR_memfd_create 319
#elif defined(__arm__)
#define __NR_memfd_create 385
#elif defined(__i386__)
#define __NR_memfd_create 356
#endif
#endif

#ifndef __NR_execveat
#if defined(__aarch64__)
#define __NR_execveat 281
#elif defined(__x86_64__)
#define __NR_execveat 322
#elif defined(__arm__)
#define __NR_execveat 387
#elif defined(__i386__)
#define __NR_execveat 358
#endif
#endif

typedef struct {
  int stage_errno_ptmx;
  int stage_errno_unlock;
  int stage_errno_ptsname;
  int stage_errno_slave;
  int stage_errno_pipe;
  int stage_errno_fork;
  int stage_errno_setsid;
  int stage_errno_sctty;
  int stage_errno_chdir;
  int stage_errno_exec_direct;
  int stage_errno_memfd_create;
  int stage_errno_memfd_write;
  int stage_errno_execveat;
  int stage_errno_proc_self_fd;
  int pty_num;
  int failed_stage; // 0 = ok, 1..N = step index
} KptyDiagnosticReport;

static int k_memfd_create(const char *name, unsigned int flags) {
#ifdef __NR_memfd_create
  return (int)syscall(__NR_memfd_create, name, flags);
#else
  errno = ENOSYS;
  return -1;
#endif
}

static int k_execveat(int dirfd, const char *pathname, char *const argv[],
                      char *const envp[], int flags) {
#ifdef __NR_execveat
  return (int)syscall(__NR_execveat, dirfd, pathname, argv, envp, flags);
#else
  errno = ENOSYS;
  return -1;
#endif
}

static int copy_fd_to_memfd(const char *src_path, int *out_create_errno,
                            int *out_write_errno) {
  int src = open(src_path, O_RDONLY | O_CLOEXEC);
  if (src < 0) {
    *out_create_errno = errno;
    return -1;
  }

  int mfd = k_memfd_create("kernelia_exec", MFD_CLOEXEC);
  if (mfd < 0) {
    *out_create_errno = errno;
    close(src);
    return -1;
  }
  *out_create_errno = 0;

  char buf[8192];
  ssize_t n;
  while ((n = read(src, buf, sizeof(buf))) > 0) {
    ssize_t off = 0;
    while (off < n) {
      ssize_t w = write(mfd, buf + off, (size_t)(n - off));
      if (w < 0) {
        if (errno == EINTR) continue;
        *out_write_errno = errno;
        close(src);
        close(mfd);
        return -1;
      }
      off += w;
    }
  }
  if (n < 0) {
    *out_write_errno = errno;
    close(src);
    close(mfd);
    return -1;
  }
  close(src);
  *out_write_errno = 0;
  return mfd;
}

static void exec_with_step_diagnostics(const char *exe_path,
                                       char *const argv[],
                                       char *const envp[],
                                       KptyDiagnosticReport *rep) {
  // Attempt 1: direct execve
  execve(exe_path, argv, envp);
  rep->stage_errno_exec_direct = errno;

  // Attempt 2: memfd_create + copy + execveat(AT_EMPTY_PATH)
  int mfd = copy_fd_to_memfd(exe_path, &rep->stage_errno_memfd_create,
                             &rep->stage_errno_memfd_write);
  if (mfd >= 0) {
    k_execveat(mfd, "", argv, envp, AT_EMPTY_PATH);
    rep->stage_errno_execveat = errno;

    // Attempt 3: execve via /proc/self/fd/<mfd>
    char proc_fd[64];
    snprintf(proc_fd, sizeof(proc_fd), "/proc/self/fd/%d", mfd);
    execve(proc_fd, argv, envp);
    rep->stage_errno_proc_self_fd = errno;

    close(mfd);
  } else {
    rep->stage_errno_execveat = -1;
    rep->stage_errno_proc_self_fd = -1;
  }
}

static void format_report_json(const KptyDiagnosticReport *r, int master_fd,
                               pid_t child_pid, const char *exe_path,
                               char *out, size_t out_sz) {
  snprintf(
      out, out_sz,
      "{\"masterFd\":%d,\"pid\":%d,\"ptyNum\":%d,\"failedStage\":%d,"
      "\"exePath\":\"%s\","
      "\"steps\":["
      "{\"step\":\"open_ptmx\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"tiocsptlck\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"tiocgptn\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"open_slave\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"pipe_cloexec\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"fork\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"setsid\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"tiocsctty\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"chdir\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"execve_direct\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"memfd_create\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"memfd_write\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"execveat_memfd\",\"errno\":%d,\"msg\":\"%s\"},"
      "{\"step\":\"execve_proc_fd\",\"errno\":%d,\"msg\":\"%s\"}"
      "]}",
      master_fd, (int)child_pid, r->pty_num, r->failed_stage, exe_path,
      r->stage_errno_ptmx, r->stage_errno_ptmx > 0 ? strerror(r->stage_errno_ptmx) : "ok",
      r->stage_errno_unlock, r->stage_errno_unlock > 0 ? strerror(r->stage_errno_unlock) : "ok",
      r->stage_errno_ptsname, r->stage_errno_ptsname > 0 ? strerror(r->stage_errno_ptsname) : "ok",
      r->stage_errno_slave, r->stage_errno_slave > 0 ? strerror(r->stage_errno_slave) : "ok",
      r->stage_errno_pipe, r->stage_errno_pipe > 0 ? strerror(r->stage_errno_pipe) : "ok",
      r->stage_errno_fork, r->stage_errno_fork > 0 ? strerror(r->stage_errno_fork) : "ok",
      r->stage_errno_setsid, r->stage_errno_setsid > 0 ? strerror(r->stage_errno_setsid) : "ok",
      r->stage_errno_sctty, r->stage_errno_sctty > 0 ? strerror(r->stage_errno_sctty) : "ok",
      r->stage_errno_chdir, r->stage_errno_chdir > 0 ? strerror(r->stage_errno_chdir) : "ok",
      r->stage_errno_exec_direct,
      r->stage_errno_exec_direct > 0 ? strerror(r->stage_errno_exec_direct)
                                     : (r->stage_errno_exec_direct == 0 ? "ok" : "skipped"),
      r->stage_errno_memfd_create,
      r->stage_errno_memfd_create > 0 ? strerror(r->stage_errno_memfd_create)
                                      : (r->stage_errno_memfd_create == 0 ? "ok" : "skipped"),
      r->stage_errno_memfd_write,
      r->stage_errno_memfd_write > 0 ? strerror(r->stage_errno_memfd_write)
                                     : (r->stage_errno_memfd_write == 0 ? "ok" : "skipped"),
      r->stage_errno_execveat,
      r->stage_errno_execveat > 0 ? strerror(r->stage_errno_execveat)
                                  : (r->stage_errno_execveat == 0 ? "ok" : "skipped"),
      r->stage_errno_proc_self_fd,
      r->stage_errno_proc_self_fd > 0 ? strerror(r->stage_errno_proc_self_fd)
                                      : (r->stage_errno_proc_self_fd == 0 ? "ok" : "skipped"));
}

static char **jstring_array_to_c(JNIEnv *env, jobjectArray arr, int *out_len) {
  int len = arr ? (*env)->GetArrayLength(env, arr) : 0;
  char **res = (char **)calloc((size_t)(len + 1), sizeof(char *));
  if (!res) {
    *out_len = 0;
    return NULL;
  }
  for (int i = 0; i < len; i++) {
    jstring js = (jstring)(*env)->GetObjectArrayElement(env, arr, i);
    const char *utf = js ? (*env)->GetStringUTFChars(env, js, NULL) : NULL;
    res[i] = utf ? strdup(utf) : strdup("");
    if (utf) (*env)->ReleaseStringUTFChars(env, js, utf);
    if (js) (*env)->DeleteLocalRef(env, js);
  }
  res[len] = NULL;
  *out_len = len;
  return res;
}

static void free_c_array(char **arr, int len) {
  if (!arr) return;
  for (int i = 0; i < len; i++) free(arr[i]);
  free(arr);
}

JNIEXPORT jstring JNICALL Java_com_example_pty_KptyNative_nativeLaunchPty(
    JNIEnv *env, jobject thiz, jstring j_exe_path, jstring j_cwd,
    jobjectArray j_argv, jobjectArray j_envp, jint cols, jint rows) {
  const char *exe_path = (*env)->GetStringUTFChars(env, j_exe_path, NULL);
  const char *cwd = (*env)->GetStringUTFChars(env, j_cwd, NULL);

  int argc = 0, envc = 0;
  char **argv = jstring_array_to_c(env, j_argv, &argc);
  char **envp = jstring_array_to_c(env, j_envp, &envc);

  KptyDiagnosticReport rep;
  memset(&rep, 0, sizeof(rep));
  rep.stage_errno_exec_direct = -1;
  rep.stage_errno_memfd_create = -1;
  rep.stage_errno_memfd_write = -1;
  rep.stage_errno_execveat = -1;
  rep.stage_errno_proc_self_fd = -1;
  rep.pty_num = -1;

  int master = -1;
  pid_t pid = -1;
  char report_json[4096];

  master = open("/dev/ptmx", O_RDWR | O_NOCTTY | O_CLOEXEC);
  if (master < 0) {
    rep.stage_errno_ptmx = errno;
    rep.failed_stage = 1;
    goto done;
  }

  int unlock = 0;
  if (ioctl(master, TIOCSPTLCK, &unlock) != 0) {
    rep.stage_errno_unlock = errno;
    rep.failed_stage = 2;
    close(master);
    master = -1;
    goto done;
  }

  char slave_name[128] = {0};
  int pty_num = -1;
  if (ioctl(master, TIOCGPTN, &pty_num) == 0) {
    rep.pty_num = pty_num;
    snprintf(slave_name, sizeof(slave_name), "/dev/pts/%d", pty_num);
  } else {
    if (ptsname_r(master, slave_name, sizeof(slave_name)) != 0) {
      rep.stage_errno_ptsname = errno;
      rep.failed_stage = 3;
      close(master);
      master = -1;
      goto done;
    }
  }

  // Test opening slave early in parent OR verify in child; verify accessibility now
  int slave_test = open(slave_name, O_RDWR | O_NOCTTY | O_CLOEXEC);
  if (slave_test < 0) {
    rep.stage_errno_slave = errno;
    rep.failed_stage = 4;
    close(master);
    master = -1;
    goto done;
  }
  close(slave_test);

  struct winsize ws;
  memset(&ws, 0, sizeof(ws));
  ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
  ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
  ioctl(master, TIOCSWINSZ, &ws);

  int err_pipe[2] = {-1, -1};
  if (pipe2(err_pipe, O_CLOEXEC) != 0) {
    rep.stage_errno_pipe = errno;
    rep.failed_stage = 5;
    close(master);
    master = -1;
    goto done;
  }

  pid = fork();
  if (pid < 0) {
    rep.stage_errno_fork = errno;
    rep.failed_stage = 6;
    close(err_pipe[0]);
    close(err_pipe[1]);
    close(master);
    master = -1;
    goto done;
  }

  if (pid == 0) {
    // Child process
    close(err_pipe[0]);
    close(master);

    if (setsid() < 0) {
      rep.stage_errno_setsid = errno;
      rep.failed_stage = 7;
      (void)write(err_pipe[1], &rep, sizeof(rep));
      _exit(127);
    }

    int slave = open(slave_name, O_RDWR);
    if (slave < 0) {
      rep.stage_errno_slave = errno;
      rep.failed_stage = 8;
      (void)write(err_pipe[1], &rep, sizeof(rep));
      _exit(127);
    }

    if (ioctl(slave, TIOCSCTTY, 0) != 0) {
      rep.stage_errno_sctty = errno;
      // Non-fatal on some Android kernels, keep recording
    }

    dup2(slave, STDIN_FILENO);
    dup2(slave, STDOUT_FILENO);
    dup2(slave, STDERR_FILENO);
    if (slave > STDERR_FILENO) close(slave);

    if (cwd && cwd[0] != '\0') {
      if (chdir(cwd) != 0) {
        rep.stage_errno_chdir = errno;
      }
    }

    exec_with_step_diagnostics(exe_path, argv, envp, &rep);
    rep.failed_stage = 10;
    (void)write(err_pipe[1], &rep, sizeof(rep));
    close(err_pipe[1]);
    _exit(127);
  }

  // Parent process
  close(err_pipe[1]);
  KptyDiagnosticReport child_rep;
  ssize_t rbytes;
  do {
    rbytes = read(err_pipe[0], &child_rep, sizeof(child_rep));
  } while (rbytes < 0 && errno == EINTR);
  close(err_pipe[0]);

  if (rbytes == (ssize_t)sizeof(child_rep)) {
    // Child failed to exec and wrote exact per-step diagnostic report
    rep = child_rep;
    int status = 0;
    waitpid(pid, &status, 0);
    pid = -1;
    close(master);
    master = -1;
  } else {
    // Exec succeeded (pipe closed by FD_CLOEXEC!)
    rep.stage_errno_exec_direct = 0;
    rep.failed_stage = 0;
  }

done:
  format_report_json(&rep, master, pid, exe_path, report_json, sizeof(report_json));

  free_c_array(argv, argc);
  free_c_array(envp, envc);
  (*env)->ReleaseStringUTFChars(env, j_exe_path, exe_path);
  (*env)->ReleaseStringUTFChars(env, j_cwd, cwd);

  return (*env)->NewStringUTF(env, report_json);
}

JNIEXPORT jbyteArray JNICALL Java_com_example_pty_KptyNative_nativeReadPty(
    JNIEnv *env, jobject thiz, jint fd, jint max_bytes) {
  if (fd < 0 || max_bytes <= 0) return NULL;
  char *buf = (char *)malloc((size_t)max_bytes);
  if (!buf) return NULL;

  ssize_t n;
  do {
    n = read(fd, buf, (size_t)max_bytes);
  } while (n < 0 && errno == EINTR);

  if (n <= 0) {
    free(buf);
    return NULL;
  }

  jbyteArray out = (*env)->NewByteArray(env, (jsize)n);
  if (out) {
    (*env)->SetByteArrayRegion(env, out, 0, (jsize)n, (const jbyte *)buf);
  }
  free(buf);
  return out;
}

JNIEXPORT jint JNICALL Java_com_example_pty_KptyNative_nativeWritePty(
    JNIEnv *env, jobject thiz, jint fd, jbyteArray data) {
  if (fd < 0 || !data) return -1;
  jsize len = (*env)->GetArrayLength(env, data);
  jbyte *bytes = (*env)->GetByteArrayElements(env, data, NULL);
  if (!bytes) return -1;

  ssize_t total = 0;
  while (total < len) {
    ssize_t w = write(fd, bytes + total, (size_t)(len - total));
    if (w < 0) {
      if (errno == EINTR) continue;
      (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
      return -errno;
    }
    total += w;
  }
  (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
  return (jint)total;
}

JNIEXPORT jint JNICALL Java_com_example_pty_KptyNative_nativeResizePty(
    JNIEnv *env, jobject thiz, jint fd, jint cols, jint rows) {
  if (fd < 0) return -1;
  struct winsize ws;
  memset(&ws, 0, sizeof(ws));
  ws.ws_col = (unsigned short)(cols > 0 ? cols : 80);
  ws.ws_row = (unsigned short)(rows > 0 ? rows : 24);
  if (ioctl(fd, TIOCSWINSZ, &ws) != 0) return -errno;
  return 0;
}

JNIEXPORT void JNICALL Java_com_example_pty_KptyNative_nativeClosePty(
    JNIEnv *env, jobject thiz, jint fd, jint pid) {
  if (fd >= 0) close(fd);
  if (pid > 0) {
    kill((pid_t)pid, SIGHUP);
    int status = 0;
    waitpid((pid_t)pid, &status, WNOHANG);
  }
}

JNIEXPORT jstring JNICALL Java_com_example_pty_KptyNative_nativeWaitPidStatus(
    JNIEnv *env, jobject thiz, jint pid) {
  char out[128];
  if (pid <= 0) {
    snprintf(out, sizeof(out), "invalid_pid=%d", pid);
    return (*env)->NewStringUTF(env, out);
  }
  int status = 0;
  pid_t r = 0;
  for (int i = 0; i < 20; i++) {
    r = waitpid((pid_t)pid, &status, WNOHANG);
    if (r == (pid_t)pid || r < 0) break;
    usleep(10000);
  }
  if (r == 0) {
    snprintf(out, sizeof(out), "still_running");
  } else if (r < 0) {
    snprintf(out, sizeof(out), "waitpid_errno=%d(%s)", errno, strerror(errno));
  } else if (WIFEXITED(status)) {
    snprintf(out, sizeof(out), "exit=%d", WEXITSTATUS(status));
  } else if (WIFSIGNALED(status)) {
    int sig = WTERMSIG(status);
    snprintf(out, sizeof(out), "signal=%d(%s)", sig, strsignal(sig));
  } else {
    snprintf(out, sizeof(out), "raw_status=0x%x", status);
  }
  return (*env)->NewStringUTF(env, out);
}

JNIEXPORT jstring JNICALL Java_com_example_pty_KptyNative_nativeProbeExec(
    JNIEnv *env, jobject thiz, jstring j_target_path) {
  const char *target = (*env)->GetStringUTFChars(env, j_target_path, NULL);
  KptyDiagnosticReport rep;
  memset(&rep, 0, sizeof(rep));
  rep.stage_errno_exec_direct = -1;
  rep.stage_errno_memfd_create = -1;
  rep.stage_errno_memfd_write = -1;
  rep.stage_errno_execveat = -1;
  rep.stage_errno_proc_self_fd = -1;
  rep.pty_num = -1;

  // Probe PTY allocation cleanly
  int master = open("/dev/ptmx", O_RDWR | O_NOCTTY | O_CLOEXEC);
  if (master < 0) {
    rep.stage_errno_ptmx = errno;
  } else {
    int unlock = 0;
    if (ioctl(master, TIOCSPTLCK, &unlock) != 0) {
      rep.stage_errno_unlock = errno;
    }
    int pty_num = -1;
    if (ioctl(master, TIOCGPTN, &pty_num) == 0) {
      rep.pty_num = pty_num;
      char slave_name[128];
      snprintf(slave_name, sizeof(slave_name), "/dev/pts/%d", pty_num);
      int slave = open(slave_name, O_RDWR | O_NOCTTY | O_CLOEXEC);
      if (slave < 0) {
        rep.stage_errno_slave = errno;
      } else {
        close(slave);
      }
    } else {
      rep.stage_errno_ptsname = errno;
    }
    close(master);
  }

  // Probe exec matrix in an isolated forked child running `-c exit 0` or `--help`
  int err_pipe[2] = {-1, -1};
  if (pipe2(err_pipe, O_CLOEXEC) == 0) {
    pid_t pid = fork();
    if (pid == 0) {
      close(err_pipe[0]);
      int devnull = open("/dev/null", O_RDWR);
      if (devnull >= 0) {
        dup2(devnull, STDIN_FILENO);
        dup2(devnull, STDOUT_FILENO);
        dup2(devnull, STDERR_FILENO);
        if (devnull > STDERR_FILENO) close(devnull);
      }
      char *const argv[] = {(char *)target, "-c", "exit 0", NULL};
      char *const envp[] = {"PATH=/system/bin:/bin", NULL};
      exec_with_step_diagnostics(target, argv, envp, &rep);
      (void)write(err_pipe[1], &rep, sizeof(rep));
      close(err_pipe[1]);
      _exit(127);
    } else if (pid > 0) {
      close(err_pipe[1]);
      KptyDiagnosticReport child_rep;
      ssize_t rbytes = read(err_pipe[0], &child_rep, sizeof(child_rep));
      close(err_pipe[0]);
      int status = 0;
      waitpid(pid, &status, 0);
      if (rbytes == (ssize_t)sizeof(child_rep)) {
        rep.stage_errno_exec_direct = child_rep.stage_errno_exec_direct;
        rep.stage_errno_memfd_create = child_rep.stage_errno_memfd_create;
        rep.stage_errno_memfd_write = child_rep.stage_errno_memfd_write;
        rep.stage_errno_execveat = child_rep.stage_errno_execveat;
        rep.stage_errno_proc_self_fd = child_rep.stage_errno_proc_self_fd;
        rep.failed_stage = 10;
      } else {
        rep.stage_errno_exec_direct = 0;
        rep.failed_stage = 0;
      }
    } else {
      rep.stage_errno_fork = errno;
      close(err_pipe[0]);
      close(err_pipe[1]);
    }
  } else {
    rep.stage_errno_pipe = errno;
  }

  char report_json[4096];
  format_report_json(&rep, -1, -1, target, report_json, sizeof(report_json));
  (*env)->ReleaseStringUTFChars(env, j_target_path, target);
  return (*env)->NewStringUTF(env, report_json);
}

typedef struct {
  int stage;      // 0=ok, 1=mmap, 2=mprotect, 3=exec_wrong_ret, 4=open, 5=write, 6=fork, 7=unsupported_arch
  int err;
  int signal_num;
  int executed_ok;
} MemProbeOutcome;

static const unsigned char *get_ret42_stub(size_t *out_len) {
#if defined(__aarch64__)
  // mov w0, #42 (0x52800540); ret (0xD65F03C0)
  static const unsigned char stub[] = {
      0x40, 0x05, 0x80, 0x52,
      0xc0, 0x03, 0x5f, 0xd6,
  };
  *out_len = sizeof(stub);
  return stub;
#elif defined(__x86_64__) || defined(__i386__)
  // mov eax, 42; ret
  static const unsigned char stub[] = {0xb8, 0x2a, 0x00, 0x00, 0x00, 0xc3};
  *out_len = sizeof(stub);
  return stub;
#else
  *out_len = 0;
  return NULL;
#endif
}

static MemProbeOutcome run_mem_probe_forked(int mode, const char *probe_file_path) {
  MemProbeOutcome out = {0, 0, 0, 0};
  size_t stub_len = 0;
  const unsigned char *stub = get_ret42_stub(&stub_len);
  if (!stub || stub_len == 0) {
    out.stage = 7;
    out.err = ENOTSUP;
    return out;
  }

  size_t page_sz = (size_t)sysconf(_SC_PAGESIZE);
  if (page_sz < 4096) page_sz = 4096;

  if (mode == 3) {
    int wfd = open(probe_file_path, O_CREAT | O_WRONLY | O_TRUNC | O_CLOEXEC, 0644);
    if (wfd < 0) {
      out.stage = 4;
      out.err = errno;
      return out;
    }
    ssize_t wr = write(wfd, stub, stub_len);
    if (wr != (ssize_t)stub_len) {
      out.stage = 5;
      out.err = errno;
      close(wfd);
      return out;
    }
    close(wfd);
  }

  int pfd[2] = {-1, -1};
  if (pipe2(pfd, O_CLOEXEC) != 0) {
    out.stage = 6;
    out.err = errno;
    return out;
  }

  pid_t pid = fork();
  if (pid < 0) {
    out.stage = 6;
    out.err = errno;
    close(pfd[0]);
    close(pfd[1]);
    return out;
  }

  if (pid == 0) {
    close(pfd[0]);
    MemProbeOutcome c = {0, 0, 0, 0};
    void *mem = MAP_FAILED;

    if (mode == 1) {
      // Mode 1: Anonymous RW -> copy -> mprotect(RX)
      mem = mmap(NULL, page_sz, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
      if (mem == MAP_FAILED) {
        c.stage = 1;
        c.err = errno;
        (void)write(pfd[1], &c, sizeof(c));
        _exit(1);
      }
      memcpy(mem, stub, stub_len);
      __builtin___clear_cache((char *)mem, (char *)mem + stub_len);
      if (mprotect(mem, page_sz, PROT_READ | PROT_EXEC) != 0) {
        c.stage = 2;
        c.err = errno;
        (void)write(pfd[1], &c, sizeof(c));
        _exit(1);
      }
    } else if (mode == 2) {
      // Mode 2: Anonymous RWX simultaneous
      mem = mmap(NULL, page_sz, PROT_READ | PROT_WRITE | PROT_EXEC, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
      if (mem == MAP_FAILED) {
        c.stage = 1;
        c.err = errno;
        (void)write(pfd[1], &c, sizeof(c));
        _exit(1);
      }
      memcpy(mem, stub, stub_len);
      __builtin___clear_cache((char *)mem, (char *)mem + stub_len);
    } else {
      // Mode 3: File-backed mmap(PROT_READ | PROT_EXEC) from filesDir
      int rfd = open(probe_file_path, O_RDONLY | O_CLOEXEC);
      if (rfd < 0) {
        c.stage = 4;
        c.err = errno;
        (void)write(pfd[1], &c, sizeof(c));
        _exit(1);
      }
      mem = mmap(NULL, page_sz, PROT_READ | PROT_EXEC, MAP_PRIVATE, rfd, 0);
      close(rfd);
      if (mem == MAP_FAILED) {
        c.stage = 1;
        c.err = errno;
        (void)write(pfd[1], &c, sizeof(c));
        _exit(1);
      }
      __builtin___clear_cache((char *)mem, (char *)mem + stub_len);
    }

    typedef int (*stub_fn)(void);
    stub_fn fn = (stub_fn)mem;
    int ret = fn();
    if (ret == 42) {
      c.executed_ok = 1;
      c.stage = 0;
      c.err = 0;
    } else {
      c.stage = 3;
      c.err = ret;
    }
    (void)write(pfd[1], &c, sizeof(c));
    close(pfd[1]);
    munmap(mem, page_sz);
    _exit(0);
  }

  close(pfd[1]);
  MemProbeOutcome child_out = {0, 0, 0, 0};
  ssize_t rbytes = read(pfd[0], &child_out, sizeof(child_out));
  close(pfd[0]);

  int status = 0;
  waitpid(pid, &status, 0);
  if (rbytes == (ssize_t)sizeof(child_out)) {
    return child_out;
  }
  if (WIFSIGNALED(status)) {
    out.stage = 3;
    out.signal_num = WTERMSIG(status);
    out.err = EACCES;
  } else {
    out.stage = 6;
    out.err = ECHILD;
  }
  return out;
}

static void format_mem_probe_item(char *buf, size_t sz, const char *name, const MemProbeOutcome *m) {
  const char *stage_name = "ok";
  switch (m->stage) {
    case 1: stage_name = "mmap"; break;
    case 2: stage_name = "mprotect"; break;
    case 3: stage_name = m->signal_num ? "signal" : "exec"; break;
    case 4: stage_name = "open"; break;
    case 5: stage_name = "write"; break;
    case 6: stage_name = "fork"; break;
    case 7: stage_name = "arch"; break;
    default: stage_name = "ok"; break;
  }
  const char *msg = m->executed_ok
      ? "OK (ret=42)"
      : (m->signal_num ? strsignal(m->signal_num) : (m->err > 0 ? strerror(m->err) : "failed"));
  snprintf(buf, sz,
           "{\"mode\":\"%s\",\"ok\":%s,\"stage\":\"%s\",\"errno\":%d,\"signal\":%d,\"msg\":\"%s\"}",
           name, m->executed_ok ? "true" : "false", stage_name, m->err, m->signal_num, msg ? msg : "");
}

JNIEXPORT jstring JNICALL Java_com_example_pty_KptyNative_nativeProbeMemExec(
    JNIEnv *env, jobject thiz, jstring j_files_dir) {
  const char *files_dir = (*env)->GetStringUTFChars(env, j_files_dir, NULL);
  char file_probe_path[512];
  snprintf(file_probe_path, sizeof(file_probe_path), "%s/kernelia_mmap_probe.bin", files_dir);

  MemProbeOutcome m_wx = run_mem_probe_forked(1, file_probe_path);
  MemProbeOutcome m_rwx = run_mem_probe_forked(2, file_probe_path);
  MemProbeOutcome m_file = run_mem_probe_forked(3, file_probe_path);

  char j1[256], j2[256], j3[256], out_json[1024];
  format_mem_probe_item(j1, sizeof(j1), "anon_wx_mprotect", &m_wx);
  format_mem_probe_item(j2, sizeof(j2), "anon_rwx_mmap", &m_rwx);
  format_mem_probe_item(j3, sizeof(j3), "filesdir_mmap_rx", &m_file);

  snprintf(out_json, sizeof(out_json), "{\"probes\":[%s,%s,%s]}", j1, j2, j3);
  (*env)->ReleaseStringUTFChars(env, j_files_dir, files_dir);
  return (*env)->NewStringUTF(env, out_json);
}

