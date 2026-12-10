#define _GNU_SOURCE
#include "kexec_vfs.h"

#ifdef __aarch64__

#include <asm/ptrace.h>
#include <asm-generic/unistd.h>
#include <dirent.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/stat.h>
#include <signal.h>
#include <stddef.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ptrace.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/uio.h>
#include <sys/un.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

_Static_assert(offsetof(struct stat, st_uid) == 24, "aarch64 stat st_uid offset");
_Static_assert(offsetof(struct stat, st_gid) == 28, "aarch64 stat st_gid offset");
_Static_assert(offsetof(struct statx, stx_uid) == 20, "aarch64 statx stx_uid offset");
_Static_assert(offsetof(struct statx, stx_gid) == 24, "aarch64 statx stx_gid offset");
_Static_assert(offsetof(struct utsname, nodename) == 65, "aarch64 utsname nodename offset");
_Static_assert(sizeof(((struct utsname *)0)->nodename) == 65, "aarch64 utsname nodename size");

#ifndef NT_PRSTATUS
#define NT_PRSTATUS 1
#endif
#ifndef NT_ARM_SYSTEM_CALL
#define NT_ARM_SYSTEM_CALL 0x404
#endif
#ifndef PTRACE_O_TRACESYSGOOD
#define PTRACE_O_TRACESYSGOOD 0x00000001
#endif
#ifndef PTRACE_O_TRACEFORK
#define PTRACE_O_TRACEFORK 0x00000002
#endif
#ifndef PTRACE_O_TRACEVFORK
#define PTRACE_O_TRACEVFORK 0x00000004
#endif
#ifndef PTRACE_O_TRACECLONE
#define PTRACE_O_TRACECLONE 0x00000008
#endif
#ifndef PTRACE_O_TRACEEXEC
#define PTRACE_O_TRACEEXEC 0x00000010
#endif
#ifndef PTRACE_O_EXITKILL
#define PTRACE_O_EXITKILL 0x00100000
#endif
#ifndef __WALL
#define __WALL 0x40000000
#endif
#ifndef AT_FDCWD
#define AT_FDCWD -100
#endif
#ifndef AT_SYMLINK_NOFOLLOW
#define AT_SYMLINK_NOFOLLOW 0x100
#endif
#ifndef AT_REMOVEDIR
#define AT_REMOVEDIR 0x200
#endif
#ifndef AT_SYMLINK_FOLLOW
#define AT_SYMLINK_FOLLOW 0x400
#endif
#ifndef AT_EMPTY_PATH
#define AT_EMPTY_PATH 0x1000
#endif
#ifndef __NR_newfstatat
#define __NR_newfstatat 79
#endif
#ifndef __NR_renameat
#define __NR_renameat 38
#endif
#ifndef __NR_mknodat
#define __NR_mknodat 33
#endif
#ifndef __NR_chroot
#define __NR_chroot 51
#endif
#ifndef __NR_openat2
#define __NR_openat2 437
#endif
#ifndef __NR_clone3
#define __NR_clone3 435
#endif
#ifndef __NR_fchmodat2
#define __NR_fchmodat2 452
#endif
#ifndef __NR_pkey_mprotect
#define __NR_pkey_mprotect 288
#endif
#ifndef __NR_pkey_alloc
#define __NR_pkey_alloc 289
#endif
#ifndef __NR_pkey_free
#define __NR_pkey_free 290
#endif
#ifndef __NR_io_uring_setup
#define __NR_io_uring_setup 425
#endif
#ifndef __NR_io_uring_enter
#define __NR_io_uring_enter 426
#endif
#ifndef __NR_io_uring_register
#define __NR_io_uring_register 427
#endif
#ifndef __NR_landlock_create_ruleset
#define __NR_landlock_create_ruleset 444
#endif
#ifndef __NR_landlock_add_rule
#define __NR_landlock_add_rule 445
#endif
#ifndef __NR_landlock_restrict_self
#define __NR_landlock_restrict_self 446
#endif
#ifndef __NR_memfd_secret
#define __NR_memfd_secret 447
#endif
#ifndef __NR_futex_waitv
#define __NR_futex_waitv 449
#endif
#ifndef __NR_bind
#define __NR_bind 200
#endif
#ifndef __NR_connect
#define __NR_connect 203
#endif
#ifndef RENAME_NOREPLACE
#define RENAME_NOREPLACE (1U << 0)
#endif
#ifndef RENAME_EXCHANGE
#define RENAME_EXCHANGE (1U << 1)
#endif

#define GUEST_ENTER_MAGIC "/__kernelia_guest_enter__"
#define KEXEC_OPAQUE_MARKER ".wh..wh..opq"

typedef struct {
  uint64_t d_ino;
  int64_t d_off;
  uint16_t d_reclen;
  uint8_t d_type;
  char d_name[];
} KernelDirent64;

typedef struct {
  int exists;
  int in_upper;
  int in_lower;
  int whiteouted;
  int lower_blocked;
  int is_dir;
  int is_symlink;
  int is_host;
  mode_t mode;
  int err_no;
  char clean_vpath[512];
  char phys_path[512];
  char upper_phys_path[512];
} VfsResolution;

static int ptrace_read_bytes(pid_t pid, uintptr_t addr, void *buf, size_t len) {
  if (addr == 0) return -1;
  uint8_t *out = (uint8_t *)buf;
  size_t off = 0;
  while (off < len) {
    uintptr_t cur = addr + off;
    uintptr_t aligned = cur & ~(sizeof(unsigned long) - 1);
    size_t skip = (size_t)(cur - aligned);
    errno = 0;
    long word = ptrace(PTRACE_PEEKDATA, pid, (void *)aligned, NULL);
    if (word == -1L && errno != 0) return -1;
    const uint8_t *wb = (const uint8_t *)&word;
    size_t chunk = sizeof(unsigned long) - skip;
    if (chunk > len - off) chunk = len - off;
    memcpy(out + off, wb + skip, chunk);
    off += chunk;
  }
  return 0;
}

static int ptrace_write_bytes(pid_t pid, uintptr_t addr, const void *buf, size_t len) {
  if (addr == 0) return -1;
  const uint8_t *in = (const uint8_t *)buf;
  size_t off = 0;
  while (off < len) {
    uintptr_t cur = addr + off;
    uintptr_t aligned = cur & ~(sizeof(unsigned long) - 1);
    size_t skip = (size_t)(cur - aligned);
    size_t chunk = sizeof(unsigned long) - skip;
    if (chunk > len - off) chunk = len - off;

    unsigned long word = 0;
    if (skip != 0 || chunk < sizeof(unsigned long)) {
      errno = 0;
      long existing = ptrace(PTRACE_PEEKDATA, pid, (void *)aligned, NULL);
      if (existing == -1L && errno != 0) return -1;
      word = (unsigned long)existing;
    }
    uint8_t *wb = (uint8_t *)&word;
    memcpy(wb + skip, in + off, chunk);
    if (ptrace(PTRACE_POKEDATA, pid, (void *)aligned, (void *)word) != 0) {
      return -1;
    }
    off += chunk;
  }
  return 0;
}

static int ptrace_read_string(pid_t pid, uintptr_t addr, char *out, size_t max_len) {
  if (addr == 0 || max_len == 0) return -1;
  size_t off = 0;
  while (off + 1 < max_len) {
    uintptr_t cur = addr + off;
    uintptr_t aligned = cur & ~(sizeof(unsigned long) - 1);
    size_t skip = (size_t)(cur - aligned);
    errno = 0;
    long word = ptrace(PTRACE_PEEKDATA, pid, (void *)aligned, NULL);
    if (word == -1L && errno != 0) return -1;
    const char *wb = (const char *)&word;
    for (size_t i = skip; i < sizeof(unsigned long) && off + 1 < max_len; i++) {
      char c = wb[i];
      out[off++] = c;
      if (c == '\0') return 0;
    }
  }
  out[max_len - 1] = '\0';
  return 0;
}

static const char *where_pc(const KexecSupervisorConfig *cfg, unsigned long long pc,
                            unsigned long long *out_off) {
  if (pc >= cfg->interp_base && pc < cfg->interp_end) {
    *out_off = pc - cfg->interp_base;
    return "interp";
  }
  if (pc >= cfg->main_base && pc < cfg->main_end) {
    *out_off = pc - cfg->main_base;
    return "main";
  }
  *out_off = pc;
  return "host";
}

static void dump_syscall_ring(const KexecSupervisorConfig *cfg, const SyscallTraceEntry *ring,
                              int total_count) {
  int count = total_count < KEXEC_TRACE_RING_CAP ? total_count : KEXEC_TRACE_RING_CAP;
  int start = total_count < KEXEC_TRACE_RING_CAP ? 0 : (total_count % KEXEC_TRACE_RING_CAP);
  fprintf(stderr, "KEXEC_SYSCALLS total=%d shown=%d:", total_count, count);
  for (int i = 0; i < count; i++) {
    const SyscallTraceEntry *e = &ring[(start + i) % KEXEC_TRACE_RING_CAP];
    unsigned long long off = 0;
    const char *region = where_pc(cfg, e->pc, &off);
    if (e->completed) {
      fprintf(stderr, " #%d[x8=%llu@%s+0x%llx x0=0x%llx x1=0x%llx -> %lld]",
              e->seq, e->nr, region, off, e->x0, e->x1, e->ret);
    } else {
      fprintf(stderr, " #%d[x8=%llu@%s+0x%llx x0=0x%llx x1=0x%llx -> INFLIGHT]",
              e->seq, e->nr, region, off, e->x0, e->x1);
    }
  }
  fprintf(stderr, "\n");
  fflush(stderr);
}

static void clear_proc_dir_cache(TracedProc *proc) {
  if (!proc) return;
  for (int i = 0; i < KEXEC_MAX_DIR_CACHE; i++) {
    if (proc->dir_cache[i].in_use) {
      free(proc->dir_cache[i].items);
      memset(&proc->dir_cache[i], 0, sizeof(proc->dir_cache[i]));
    }
  }
}

static void invalidate_fd_cache_tgid(TracedProc *procs, TracedProc *proc, int fd) {
  if (!proc || fd < 0) return;
  pid_t tgid = proc->tgid > 0 ? proc->tgid : proc->pid;
  for (int p = 0; p < KEXEC_MAX_TRACED_PROCS; p++) {
    if (!procs[p].active) continue;
    pid_t ptgid = procs[p].tgid > 0 ? procs[p].tgid : procs[p].pid;
    if (ptgid != tgid && procs[p].pid != proc->pid) continue;
    for (int i = 0; i < KEXEC_MAX_DIR_CACHE; i++) {
      if (procs[p].dir_cache[i].in_use && procs[p].dir_cache[i].fd == fd) {
        free(procs[p].dir_cache[i].items);
        memset(&procs[p].dir_cache[i], 0, sizeof(procs[p].dir_cache[i]));
      }
    }
  }
}

static TracedProc *find_active_proc(TracedProc *procs, pid_t pid) {
  for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) {
    if (procs[i].active && procs[i].pid == pid) return &procs[i];
  }
  return NULL;
}

static TracedProc *find_or_add_proc(TracedProc *procs, pid_t pid) {
  TracedProc *empty_slot = NULL;
  for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) {
    if (procs[i].active && procs[i].pid == pid) return &procs[i];
    if (!procs[i].active && !empty_slot) empty_slot = &procs[i];
  }
  if (empty_slot) {
    memset(empty_slot, 0, sizeof(*empty_slot));
    empty_slot->pid = pid;
    empty_slot->tgid = pid;
    empty_slot->active = 1;
  }
  return empty_slot;
}

static void read_proc_ids(pid_t pid, pid_t *out_tgid, pid_t *out_ppid) {
  *out_tgid = 0;
  *out_ppid = 0;
  char path[64];
  snprintf(path, sizeof(path), "/proc/%d/status", (int)pid);
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return;
  char buf[2048];
  ssize_t n = read(fd, buf, sizeof(buf) - 1);
  close(fd);
  if (n <= 0) return;
  buf[n] = '\0';
  const char *tg = strstr(buf, "Tgid:");
  if (tg) *out_tgid = (pid_t)atoi(tg + 5);
  const char *pp = strstr(buf, "PPid:");
  if (pp) *out_ppid = (pid_t)atoi(pp + 5);
}

static int path_has_prefix(const char *p, const char *prefix) {
  size_t plen = strlen(prefix);
  if (strncmp(p, prefix, plen) != 0) return 0;
  return p[plen] == '\0' || p[plen] == '/';
}

static int is_host_passthrough_path(const char *p, char *rewritten, size_t sz) {
  if (!p || p[0] != '/') return 0;

  if (strcmp(p, "/dev/stdin") == 0) {
    snprintf(rewritten, sz, "/proc/self/fd/0");
    return 1;
  }
  if (strcmp(p, "/dev/stdout") == 0) {
    snprintf(rewritten, sz, "/proc/self/fd/1");
    return 1;
  }
  if (strcmp(p, "/dev/stderr") == 0) {
    snprintf(rewritten, sz, "/proc/self/fd/2");
    return 1;
  }
  if (path_has_prefix(p, "/dev/fd")) {
    snprintf(rewritten, sz, "/proc/self/fd%s", p + 7);
    return 1;
  }
  if (path_has_prefix(p, "/dev/shm")) {
    return 0; // map /dev/shm into virtual rootfs (/tmp or /dev/shm)
  }

  static const char *const kHostPrefixes[] = {
      "/data", "/system", "/vendor", "/apex", "/product",
      "/system_ext", "/odm", "/linkerconfig", "/sys", "/proc", "/dev",
  };
  for (size_t i = 0; i < sizeof(kHostPrefixes) / sizeof(kHostPrefixes[0]); i++) {
    if (path_has_prefix(p, kHostPrefixes[i])) {
      snprintf(rewritten, sz, "%s", p);
      return 1;
    }
  }
  return 0;
}

static int phys_to_virtual(const KexecSupervisorConfig *cfg, const char *phys, char *out_vpath,
                           size_t sz) {
  const char *roots[6] = {
      cfg->upper_dir,     cfg->lower_dir,     cfg->root_dir,
      cfg->raw_upper_dir, cfg->raw_lower_dir, cfg->raw_root_dir,
  };
  for (int i = 0; i < 6; i++) {
    const char *r = roots[i];
    if (!r || r[0] == '\0') continue;
    size_t rlen = strlen(r);
    while (rlen > 1 && r[rlen - 1] == '/') rlen--;
    if (strncmp(phys, r, rlen) == 0) {
      if (phys[rlen] == '\0') {
        snprintf(out_vpath, sz, "/");
        return 1;
      }
      if (phys[rlen] == '/') {
        snprintf(out_vpath, sz, "%s", phys + rlen);
        return 1;
      }
    }
  }
  return 0;
}

static void join_root_rel(const char *root, const char *rel_or_vpath, char *out, size_t sz) {
  const char *rel = rel_or_vpath;
  while (*rel == '/') rel++;
  if (*rel == '\0') {
    snprintf(out, sz, "%s", root);
  } else {
    snprintf(out, sz, "%s/%s", root, rel);
  }
}

static void make_whiteout_path(const char *upper_dir, const char *parent_vpath, const char *name,
                               char *out, size_t sz) {
  char pdir[512];
  join_root_rel(upper_dir, parent_vpath, pdir, sizeof(pdir));
  snprintf(out, sz, "%s/.wh.%s", pdir, name);
}

static int mkdir_p_mode(const char *path, mode_t mode) {
  char tmp[512];
  snprintf(tmp, sizeof(tmp), "%s", path);
  size_t len = strlen(tmp);
  if (len == 0) return -1;
  if (tmp[len - 1] == '/') tmp[len - 1] = '\0';

  for (char *p = tmp + 1; *p; p++) {
    if (*p == '/') {
      *p = '\0';
      if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
        // Ignore intermediate Android system dir errors if already mounted
        struct stat st;
        if (stat(tmp, &st) != 0 || !S_ISDIR(st.st_mode)) return -1;
      }
      *p = '/';
    }
  }
  if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
    struct stat st;
    if (stat(tmp, &st) != 0 || !S_ISDIR(st.st_mode)) return -1;
  }
  return 0;
}

static void ensure_upper_parent_dirs(const KexecSupervisorConfig *cfg, const char *vpath) {
  if (!cfg->has_cow || cfg->upper_dir[0] == '\0') return;
  char clean[512];
  snprintf(clean, sizeof(clean), "%s", vpath);
  char *slash = strrchr(clean, '/');
  if (!slash || slash == clean) {
    mkdir_p_mode(cfg->upper_dir, 0755);
    return;
  }
  *slash = '\0';
  char upper_parent[512];
  join_root_rel(cfg->upper_dir, clean, upper_parent, sizeof(upper_parent));
  mkdir_p_mode(upper_parent, 0755);
}

static void clear_whiteout_for_vpath(const KexecSupervisorConfig *cfg, const char *vpath) {
  if (!cfg->has_cow || cfg->upper_dir[0] == '\0') return;
  char tmp[512];
  snprintf(tmp, sizeof(tmp), "%s", vpath);
  char *slash = strrchr(tmp, '/');
  if (!slash || slash[1] == '\0') return;
  const char *name = slash + 1;
  *slash = '\0';
  const char *parent = (tmp[0] == '\0') ? "/" : tmp;
  char wh[512];
  make_whiteout_path(cfg->upper_dir, parent, name, wh, sizeof(wh));
  unlink(wh);
}

static int copy_file_contents(const char *src, const char *dst, mode_t mode) {
  int in_fd = open(src, O_RDONLY | O_CLOEXEC);
  if (in_fd < 0) return -1;
  int out_fd = open(dst, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, (mode & 0777) | 0600);
  if (out_fd < 0) {
    close(in_fd);
    return -1;
  }
  char buf[16384];
  ssize_t n;
  int ok = 0;
  while ((n = read(in_fd, buf, sizeof(buf))) > 0) {
    ssize_t off = 0;
    while (off < n) {
      ssize_t w = write(out_fd, buf + off, (size_t)(n - off));
      if (w <= 0) {
        ok = -1;
        break;
      }
      off += w;
    }
    if (ok != 0) break;
  }
  if (n < 0) ok = -1;
  fchmod(out_fd, mode & 07777);
  close(out_fd);
  close(in_fd);
  return ok;
}

static int copy_up_single(const KexecSupervisorConfig *cfg, const VfsResolution *res) {
  if (!cfg->has_cow || res->is_host || !res->exists || res->in_upper) return 0;
  ensure_upper_parent_dirs(cfg, res->clean_vpath);
  clear_whiteout_for_vpath(cfg, res->clean_vpath);

  struct stat st;
  if (lstat(res->phys_path, &st) != 0) return -1;

  if (S_ISDIR(st.st_mode)) {
    return mkdir_p_mode(res->upper_phys_path, st.st_mode & 07777);
  }
  if (S_ISLNK(st.st_mode)) {
    char target[512];
    ssize_t len = readlink(res->phys_path, target, sizeof(target) - 1);
    if (len < 0) return -1;
    target[len] = '\0';
    unlink(res->upper_phys_path);
    return symlink(target, res->upper_phys_path);
  }
  if (S_ISREG(st.st_mode)) {
    return copy_file_contents(res->phys_path, res->upper_phys_path, st.st_mode);
  }
  return -1;
}

static int copy_up_tree_recursive(const char *src, const char *dst) {
  struct stat st;
  if (lstat(src, &st) != 0) return -1;
  if (S_ISDIR(st.st_mode)) {
    if (mkdir_p_mode(dst, st.st_mode & 07777) != 0) return -1;
    DIR *d = opendir(src);
    if (!d) return -1;
    struct dirent *de;
    while ((de = readdir(d)) != NULL) {
      if (strcmp(de->d_name, ".") == 0 || strcmp(de->d_name, "..") == 0) continue;
      char sub_src[512], sub_dst[512];
      snprintf(sub_src, sizeof(sub_src), "%s/%s", src, de->d_name);
      snprintf(sub_dst, sizeof(sub_dst), "%s/%s", dst, de->d_name);
      if (copy_up_tree_recursive(sub_src, sub_dst) != 0) {
        closedir(d);
        return -1;
      }
    }
    closedir(d);
    return 0;
  }
  if (S_ISLNK(st.st_mode)) {
    char target[512];
    ssize_t len = readlink(src, target, sizeof(target) - 1);
    if (len < 0) return -1;
    target[len] = '\0';
    unlink(dst);
    return symlink(target, dst);
  }
  if (S_ISREG(st.st_mode)) {
    return copy_file_contents(src, dst, st.st_mode);
  }
  return 0;
}

static int copy_up_merged_dir(const char *lo_src, const char *up_dst) {
  struct stat lst;
  if (lstat(lo_src, &lst) != 0 || !S_ISDIR(lst.st_mode)) return 0;
  char opq[512];
  snprintf(opq, sizeof(opq), "%s/%s", up_dst, KEXEC_OPAQUE_MARKER);
  if (access(opq, F_OK) == 0) return 0;

  if (mkdir_p_mode(up_dst, lst.st_mode & 07777) != 0) return -1;
  DIR *d = opendir(lo_src);
  if (!d) return -1;
  struct dirent *de;
  while ((de = readdir(d)) != NULL) {
    if (strcmp(de->d_name, ".") == 0 || strcmp(de->d_name, "..") == 0) continue;
    char wh[512];
    snprintf(wh, sizeof(wh), "%s/.wh.%s", up_dst, de->d_name);
    if (access(wh, F_OK) == 0) {
      unlink(wh);
      continue;
    }
    char sub_lo[512], sub_up[512];
    snprintf(sub_lo, sizeof(sub_lo), "%s/%s", lo_src, de->d_name);
    snprintf(sub_up, sizeof(sub_up), "%s/%s", up_dst, de->d_name);
    struct stat ust, clst;
    if (lstat(sub_up, &ust) == 0) {
      if (S_ISDIR(ust.st_mode) && lstat(sub_lo, &clst) == 0 && S_ISDIR(clst.st_mode)) {
        if (copy_up_merged_dir(sub_lo, sub_up) != 0) {
          closedir(d);
          return -1;
        }
      }
    } else {
      if (copy_up_tree_recursive(sub_lo, sub_up) != 0) {
        closedir(d);
        return -1;
      }
    }
  }
  closedir(d);
  return 0;
}

static int resolve_virtual_cow(const KexecSupervisorConfig *cfg, const char *raw_vpath,
                               int follow_last, VfsResolution *out) {
  memset(out, 0, sizeof(*out));
  if (!cfg->has_vfs || !raw_vpath || raw_vpath[0] == '\0') {
    out->err_no = ENOENT;
    return -1;
  }

  char queue[1024];
  snprintf(queue, sizeof(queue), "%s", raw_vpath);

  char cur_v[512];
  strcpy(cur_v, "/");

  int symlinks = 0;
  int lower_blocked = 0;
  const char *base_lower = cfg->lower_dir[0] ? cfg->lower_dir : cfg->root_dir;

  if (cfg->has_cow && cfg->upper_dir[0] != '\0') {
    char root_opq[512];
    snprintf(root_opq, sizeof(root_opq), "%s/%s", cfg->upper_dir, KEXEC_OPAQUE_MARKER);
    if (access(root_opq, F_OK) == 0) lower_blocked = 1;
  }

  while (queue[0] != '\0') {
    // Extract next path component
    char *p = queue;
    while (*p == '/') p++;
    if (*p == '\0') {
      queue[0] = '\0';
      break;
    }
    char comp[256];
    size_t clen = 0;
    while (p[clen] != '\0' && p[clen] != '/' && clen + 1 < sizeof(comp)) {
      comp[clen] = p[clen];
      clen++;
    }
    comp[clen] = '\0';

    char rest[1024];
    const char *rp = p + clen;
    while (*rp == '/') rp++;
    snprintf(rest, sizeof(rest), "%s", rp);
    snprintf(queue, sizeof(queue), "%s", rest);

    int is_last = (queue[0] == '\0');

    if (strcmp(comp, ".") == 0) continue;
    if (strcmp(comp, "..") == 0) {
      if (strcmp(cur_v, "/") != 0) {
        char *sl = strrchr(cur_v, '/');
        if (sl && sl != cur_v) *sl = '\0';
        else strcpy(cur_v, "/");
      }
      continue;
    }

    char next_v[512];
    if (strcmp(cur_v, "/") == 0) {
      snprintf(next_v, sizeof(next_v), "/%s", comp);
    } else {
      snprintf(next_v, sizeof(next_v), "%s/%s", cur_v, comp);
    }

    int wh_blocked = 0;
    if (cfg->has_cow && cfg->upper_dir[0] != '\0') {
      char wh[512];
      make_whiteout_path(cfg->upper_dir, cur_v, comp, wh, sizeof(wh));
      if (access(wh, F_OK) == 0) {
        wh_blocked = 1;
      }
    }

    char up_path[512];
    char lo_path[512];
    up_path[0] = '\0';
    lo_path[0] = '\0';
    struct stat st_up, st_lo;
    int in_up = 0, in_lo = 0;

    if (cfg->has_cow && cfg->upper_dir[0] != '\0') {
      join_root_rel(cfg->upper_dir, next_v, up_path, sizeof(up_path));
      if (!wh_blocked && lstat(up_path, &st_up) == 0) in_up = 1;
    }
    if (!in_up && !wh_blocked && !lower_blocked && base_lower[0] != '\0') {
      join_root_rel(base_lower, next_v, lo_path, sizeof(lo_path));
      if (lstat(lo_path, &st_lo) == 0) in_lo = 1;
    }

    if (!in_up && !in_lo) {
      if (!is_last) {
        out->err_no = ENOENT;
        snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", next_v);
        return -1;
      }
      out->exists = 0;
      out->whiteouted = wh_blocked;
      out->lower_blocked = lower_blocked;
      snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", next_v);
      const char *write_root = (cfg->has_cow && cfg->upper_dir[0]) ? cfg->upper_dir : base_lower;
      join_root_rel(write_root, next_v, out->upper_phys_path, sizeof(out->upper_phys_path));
      snprintf(out->phys_path, sizeof(out->phys_path), "%s", out->upper_phys_path);
      return 0;
    }

    const struct stat *st = in_up ? &st_up : &st_lo;
    const char *phys = in_up ? up_path : lo_path;
    if (in_up && S_ISDIR(st_up.st_mode)) {
      char opq[512];
      snprintf(opq, sizeof(opq), "%s/%s", up_path, KEXEC_OPAQUE_MARKER);
      if (access(opq, F_OK) == 0) lower_blocked = 1;
    }

    if (S_ISLNK(st->st_mode) && (!is_last || follow_last)) {
      if (++symlinks > 20) {
        out->err_no = ELOOP;
        return -1;
      }
      char tgt[512];
      ssize_t tlen = readlink(phys, tgt, sizeof(tgt) - 1);
      if (tlen < 0) {
        out->err_no = errno;
        return -1;
      }
      tgt[tlen] = '\0';

      if (tgt[0] == '/') {
        char host_chk[512];
        if (is_host_passthrough_path(tgt, host_chk, sizeof(host_chk))) {
          out->is_host = 1;
          out->exists = 1;
          if (queue[0] != '\0') {
            snprintf(out->phys_path, sizeof(out->phys_path), "%s/%s", host_chk, queue);
          } else {
            snprintf(out->phys_path, sizeof(out->phys_path), "%s", host_chk);
          }
          snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", out->phys_path);
          return 0;
        }
        strcpy(cur_v, "/");
      }
      char combined[1024];
      if (queue[0] != '\0') {
        snprintf(combined, sizeof(combined), "%s/%s", tgt, queue);
      } else {
        snprintf(combined, sizeof(combined), "%s", tgt);
      }
      snprintf(queue, sizeof(queue), "%s", combined);
      continue;
    }

    snprintf(cur_v, sizeof(cur_v), "%s", next_v);
    if (is_last) {
      out->exists = 1;
      out->in_upper = in_up;
      out->in_lower = in_lo;
      out->is_dir = S_ISDIR(st->st_mode);
      out->is_symlink = S_ISLNK(st->st_mode);
      out->mode = st->st_mode;
      snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", cur_v);
      snprintf(out->phys_path, sizeof(out->phys_path), "%s", phys);
      const char *write_root = (cfg->has_cow && cfg->upper_dir[0]) ? cfg->upper_dir : base_lower;
      join_root_rel(write_root, cur_v, out->upper_phys_path, sizeof(out->upper_phys_path));
      return 0;
    }
  }

  // Resolved either to root "/" or to a directory via trailing ".", "..", or "/"
  if (strcmp(cur_v, "/") == 0) {
    out->exists = 1;
    out->is_dir = 1;
    out->mode = S_IFDIR | 0755;
    strcpy(out->clean_vpath, "/");
    if (cfg->has_cow && cfg->upper_dir[0] && access(cfg->upper_dir, F_OK) == 0) {
      out->in_upper = 1;
      snprintf(out->phys_path, sizeof(out->phys_path), "%s", cfg->upper_dir);
      snprintf(out->upper_phys_path, sizeof(out->upper_phys_path), "%s", cfg->upper_dir);
    } else {
      out->in_lower = 1;
      snprintf(out->phys_path, sizeof(out->phys_path), "%s", base_lower);
      snprintf(out->upper_phys_path, sizeof(out->upper_phys_path), "%s",
               cfg->has_cow ? cfg->upper_dir : base_lower);
    }
    return 0;
  }

  int wh_blocked = 0;
  if (cfg->has_cow && cfg->upper_dir[0] != '\0') {
    char tmp[512];
    snprintf(tmp, sizeof(tmp), "%s", cur_v);
    char *sl = strrchr(tmp, '/');
    if (sl && sl[1] != '\0') {
      const char *name = sl + 1;
      *sl = '\0';
      const char *parent = tmp[0] ? tmp : "/";
      char wh[512];
      make_whiteout_path(cfg->upper_dir, parent, name, wh, sizeof(wh));
      if (access(wh, F_OK) == 0) wh_blocked = 1;
    }
  }

  char up_path[512];
  char lo_path[512];
  up_path[0] = '\0';
  lo_path[0] = '\0';
  struct stat st_up, st_lo;
  int in_up = 0, in_lo = 0;

  if (cfg->has_cow && cfg->upper_dir[0] != '\0') {
    join_root_rel(cfg->upper_dir, cur_v, up_path, sizeof(up_path));
    if (!wh_blocked && lstat(up_path, &st_up) == 0) in_up = 1;
  }
  if (!in_up && !wh_blocked && !lower_blocked && base_lower[0] != '\0') {
    join_root_rel(base_lower, cur_v, lo_path, sizeof(lo_path));
    if (lstat(lo_path, &st_lo) == 0) in_lo = 1;
  }

  if (!in_up && !in_lo) {
    out->exists = 0;
    out->whiteouted = wh_blocked;
    out->lower_blocked = lower_blocked;
    snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", cur_v);
    const char *write_root = (cfg->has_cow && cfg->upper_dir[0]) ? cfg->upper_dir : base_lower;
    join_root_rel(write_root, cur_v, out->upper_phys_path, sizeof(out->upper_phys_path));
    snprintf(out->phys_path, sizeof(out->phys_path), "%s", out->upper_phys_path);
    return 0;
  }

  const struct stat *st = in_up ? &st_up : &st_lo;
  const char *phys = in_up ? up_path : lo_path;
  out->exists = 1;
  out->in_upper = in_up;
  out->in_lower = in_lo;
  out->lower_blocked = lower_blocked;
  out->is_dir = S_ISDIR(st->st_mode);
  out->is_symlink = S_ISLNK(st->st_mode);
  out->mode = st->st_mode;
  snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", cur_v);
  snprintf(out->phys_path, sizeof(out->phys_path), "%s", phys);
  const char *write_root = (cfg->has_cow && cfg->upper_dir[0]) ? cfg->upper_dir : base_lower;
  join_root_rel(write_root, cur_v, out->upper_phys_path, sizeof(out->upper_phys_path));
  return 0;
}

static void apply_chroot_to_vpath(const TracedProc *proc, char *vpath, size_t vpath_sz) {
  if (!proc || proc->virtual_chroot[0] == '\0' || strcmp(proc->virtual_chroot, "/") == 0) {
    return;
  }
  size_t clen = strlen(proc->virtual_chroot);
  if (strcmp(vpath, proc->virtual_chroot) == 0) {
    snprintf(vpath, vpath_sz, "/");
  } else if (strncmp(vpath, proc->virtual_chroot, clen) == 0 && vpath[clen] == '/') {
    const char *rest = vpath + clen;
    memmove(vpath, rest, strlen(rest) + 1);
  }
}

static int resolve_child_path(const KexecSupervisorConfig *cfg, const TracedProc *proc, pid_t pid,
                              int dirfd, const char *raw_path, int follow_last,
                              VfsResolution *out) {
  memset(out, 0, sizeof(*out));
  if (!raw_path || raw_path[0] == '\0') {
    out->err_no = ENOENT;
    return -1;
  }

  if (raw_path[0] == '/') {
    char host_buf[512];
    if (is_host_passthrough_path(raw_path, host_buf, sizeof(host_buf))) {
      out->is_host = 1;
      out->exists = 1;
      snprintf(out->phys_path, sizeof(out->phys_path), "%s", host_buf);
      snprintf(out->clean_vpath, sizeof(out->clean_vpath), "%s", host_buf);
      return 0;
    }
    const char *v = raw_path;
    char dev_shm_v[512];
    char chroot_v[1024];
    if (path_has_prefix(raw_path, "/dev/shm")) {
      snprintf(dev_shm_v, sizeof(dev_shm_v), "/tmp%s", raw_path + 8);
      v = dev_shm_v;
    }
    char phys_chk[512];
    if (proc && proc->virtual_chroot[0] != '\0' && strcmp(proc->virtual_chroot, "/") != 0 &&
        !phys_to_virtual(cfg, v, phys_chk, sizeof(phys_chk))) {
      if (strcmp(v, "/") == 0) {
        snprintf(chroot_v, sizeof(chroot_v), "%s", proc->virtual_chroot);
      } else {
        snprintf(chroot_v, sizeof(chroot_v), "%s%s", proc->virtual_chroot, v);
      }
      v = chroot_v;
    }
    return resolve_virtual_cow(cfg, v, follow_last, out);
  }

  // Relative path: inspect /proc/<pid>/cwd or /proc/<pid>/fd/<dirfd>
  char proc_link[64];
  if (dirfd == AT_FDCWD) {
    snprintf(proc_link, sizeof(proc_link), "/proc/%d/cwd", (int)pid);
  } else {
    snprintf(proc_link, sizeof(proc_link), "/proc/%d/fd/%d", (int)pid, dirfd);
  }
  char base_phys[512];
  ssize_t blen = readlink(proc_link, base_phys, sizeof(base_phys) - 1);
  if (blen < 0) {
    // Could not read dirfd; pass through untouched
    out->is_host = 1;
    out->exists = 1;
    snprintf(out->phys_path, sizeof(out->phys_path), "%s", raw_path);
    return 0;
  }
  base_phys[blen] = '\0';

  char base_v[512];
  if (!phys_to_virtual(cfg, base_phys, base_v, sizeof(base_v))) {
    // Base dir is a host directory (e.g. /data/... or /system/...)
    out->is_host = 1;
    out->exists = 1;
    snprintf(out->phys_path, sizeof(out->phys_path), "%s", raw_path);
    return 0;
  }

  char joined_v[1024];
  if (strcmp(base_v, "/") == 0) {
    snprintf(joined_v, sizeof(joined_v), "/%s", raw_path);
  } else {
    snprintf(joined_v, sizeof(joined_v), "%s/%s", base_v, raw_path);
  }
  return resolve_virtual_cow(cfg, joined_v, follow_last, out);
}

static uintptr_t write_scratch_str(pid_t pid, uintptr_t sp, size_t offset_below_sp,
                                   const char *str) {
  size_t len = strlen(str) + 1;
  uintptr_t addr = (sp - offset_below_sp) & ~(uintptr_t)0xF;
  if (ptrace_write_bytes(pid, addr, str, len) != 0) return 0;
  return addr;
}

static void save_and_rewrite_path_arg(TracedProc *proc, struct user_pt_regs *regs, int arg_idx,
                                      int dirfd_arg_idx, uintptr_t scratch_addr) {
  if (arg_idx >= 1 && arg_idx <= 4) {
    if (!(proc->restore_mask & (1U << arg_idx))) {
      proc->saved_regs[arg_idx] = regs->regs[arg_idx];
      proc->restore_mask |= (1U << arg_idx);
    }
  }
  regs->regs[arg_idx] = (unsigned long long)scratch_addr;
  if (dirfd_arg_idx >= 0) {
    if (dirfd_arg_idx >= 1 && dirfd_arg_idx <= 4 && !(proc->restore_mask & (1U << dirfd_arg_idx))) {
      proc->saved_regs[dirfd_arg_idx] = regs->regs[dirfd_arg_idx];
      proc->restore_mask |= (1U << dirfd_arg_idx);
    }
    regs->regs[dirfd_arg_idx] = (unsigned long long)(long long)AT_FDCWD;
  }
}

static void redirect_to_emulated_getpid(pid_t pid, TracedProc *proc, long long ret_val) {
  int safe_sys = __NR_getpid;
  struct iovec sys_iov = {&safe_sys, sizeof(safe_sys)};
  if (ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_ARM_SYSTEM_CALL, &sys_iov) == 0) {
    proc->has_emulated_ret = 1;
    proc->emulated_ret = ret_val;
  }
}

static int should_emulate_seccomp_syscall(unsigned long long nr, const struct user_pt_regs *regs,
                                          long long *out_ret, KexecSupervisorConfig *cfg,
                                          pid_t pid, const TracedProc *proc) {
  switch (nr) {
    case __NR_fchownat:
      if (proc && proc->in_guest && cfg->has_vfs && cfg->fake_root) {
        return 0; // Handled in handle_guest_syscall_entry with VFS path existence check
      }
      *out_ret = 0;
      return 1;
    case __NR_fchown:
    case __NR_setfsuid:
    case __NR_setfsgid:
    case __NR_setgroups:
      *out_ret = 0;
      return 1;
    case __NR_setregid:
    case __NR_setgid:
    case __NR_setresgid: {
      gid_t arg0 = (gid_t)regs->regs[0];
      *out_ret = (cfg->fake_root || arg0 == cfg->host_gid || arg0 == (gid_t)-1) ? 0 : -EPERM;
      return 1;
    }
    case __NR_setreuid:
    case __NR_setuid:
    case __NR_setresuid: {
      uid_t arg0 = (uid_t)regs->regs[0];
      *out_ret = (cfg->fake_root || arg0 == cfg->host_uid || arg0 == (uid_t)-1) ? 0 : -EPERM;
      return 1;
    }
    case __NR_sethostname: {
      if (!cfg->fake_root) {
        *out_ret = -EPERM;
        return 1;
      }
      size_t len = (size_t)regs->regs[1];
      if (len > 64) {
        *out_ret = -EINVAL;
        return 1;
      }
      if (proc && proc->in_guest) {
        char buf[65];
        memset(buf, 0, sizeof(buf));
        if (len > 0 && ptrace_read_bytes(pid, (uintptr_t)regs->regs[0], buf, len) != 0) {
          *out_ret = -EFAULT;
          return 1;
        }
        buf[len] = '\0';
        snprintf(cfg->virtual_hostname, sizeof(cfg->virtual_hostname), "%s", buf);
        cfg->hostname_overridden = 1;
      }
      *out_ret = 0;
      return 1;
    }
    case __NR_syslog:
    case __NR_setdomainname:
      *out_ret = cfg->fake_root ? 0 : -EPERM;
      return 1;
    case __NR_mount:
    case __NR_umount2:
    case __NR_pivot_root:
    case __NR_acct:
    case __NR_swapon:
    case __NR_swapoff:
    case __NR_reboot:
    case __NR_settimeofday:
    case __NR_clock_settime:
    case __NR_adjtimex:
    case __NR_clock_adjtime:
      *out_ret = -EPERM;
      return 1;
    case __NR_capset:
      if (cfg->fake_root) {
        *out_ret = 0;
        return 1;
      }
      return 0;
    case __NR_openat2:
    case __NR_clone3:
    case __NR_fchmodat2:
    case __NR_rseq:
    case __NR_pkey_mprotect:
    case __NR_pkey_alloc:
    case __NR_pkey_free:
    case __NR_io_uring_setup:
    case __NR_io_uring_enter:
    case __NR_io_uring_register:
    case __NR_landlock_create_ruleset:
    case __NR_landlock_add_rule:
    case __NR_landlock_restrict_self:
    case __NR_memfd_secret:
    case __NR_futex_waitv:
#ifdef __NR_process_madvise
    case __NR_process_madvise:
#endif
#ifdef __NR_unshare
    case __NR_unshare:
#endif
#ifdef __NR_setns
    case __NR_setns:
#endif
#ifdef __NR_keyctl
    case __NR_keyctl:
#endif
#ifdef __NR_add_key
    case __NR_add_key:
#endif
#ifdef __NR_request_key
    case __NR_request_key:
#endif
#ifdef __NR_bpf
    case __NR_bpf:
#endif
#ifdef __NR_perf_event_open
    case __NR_perf_event_open:
#endif
#ifdef __NR_userfaultfd
    case __NR_userfaultfd:
#endif
#ifdef __NR_kcmp
    case __NR_kcmp:
#endif
#ifdef __NR_quotactl
    case __NR_quotactl:
#endif
#ifdef __NR_membarrier
    case __NR_membarrier:
#endif
      *out_ret = -ENOSYS;
      return 1;
#ifdef __NR_vhangup
    case __NR_vhangup:
      *out_ret = cfg->fake_root ? 0 : -EPERM;
      return 1;
#endif
    default:
      return 0;
  }
}

static int is_elf64_aarch64_file(const char *path) {
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  Elf64_Ehdr eh;
  ssize_t n = pread(fd, &eh, sizeof(eh), 0);
  close(fd);
  if (n != (ssize_t)sizeof(eh)) return 0;
  return memcmp(eh.e_ident, ELFMAG, SELFMAG) == 0 &&
         eh.e_ident[EI_CLASS] == ELFCLASS64 &&
         eh.e_ident[EI_DATA] == ELFDATA2LSB &&
         eh.e_machine == EM_AARCH64 &&
         (eh.e_type == ET_EXEC || eh.e_type == ET_DYN);
}

static int parse_shebang_line(const char *path, char *out_interp, size_t interp_sz,
                              char *out_arg, size_t arg_sz) {
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  char hdr[256];
  ssize_t n = pread(fd, hdr, sizeof(hdr) - 1, 0);
  close(fd);
  if (n < 3 || hdr[0] != '#' || hdr[1] != '!') return 0;
  hdr[n] = '\0';

  char *nl = strpbrk(hdr, "\r\n");
  if (nl) *nl = '\0';

  char *p = hdr + 2;
  while (*p == ' ' || *p == '\t') p++;
  if (*p == '\0') return 0;

  char *interp = p;
  while (*p != '\0' && *p != ' ' && *p != '\t') p++;
  if (*p != '\0') {
    *p++ = '\0';
    while (*p == ' ' || *p == '\t') p++;
  }
  snprintf(out_interp, interp_sz, "%s", interp);

  if (*p != '\0') {
    // Trim trailing whitespace on optional arg
    size_t alen = strlen(p);
    while (alen > 0 && (p[alen - 1] == ' ' || p[alen - 1] == '\t')) {
      p[--alen] = '\0';
    }
    snprintf(out_arg, arg_sz, "%s", p);
  } else {
    out_arg[0] = '\0';
  }
  return 1;
}

static void handle_execve_syscall(const KexecSupervisorConfig *cfg, TracedProc *proc, pid_t pid,
                                  struct user_pt_regs *regs, int is_execveat) {
  int dirfd = is_execveat ? (int)(long)regs->regs[0] : AT_FDCWD;
  uintptr_t path_ptr = is_execveat ? regs->regs[1] : regs->regs[0];
  uintptr_t argv_ptr = is_execveat ? regs->regs[2] : regs->regs[1];
  uintptr_t envp_ptr = is_execveat ? regs->regs[3] : regs->regs[2];
  int flags = is_execveat ? (int)(long)regs->regs[4] : 0;

  char raw_path[512];
  if (ptrace_read_string(pid, path_ptr, raw_path, sizeof(raw_path)) != 0) {
    return;
  }

  char self_pid_exe[64];
  snprintf(self_pid_exe, sizeof(self_pid_exe), "/proc/%d/exe", (int)pid);
  if ((strcmp(raw_path, "/proc/self/exe") == 0 || strcmp(raw_path, self_pid_exe) == 0) &&
      proc->virtual_exe[0] != '\0') {
    snprintf(raw_path, sizeof(raw_path), "%s", proc->virtual_exe);
  }

  VfsResolution res;
  if (is_execveat && (flags & AT_EMPTY_PATH) && raw_path[0] == '\0') {
    char proc_fd[64];
    snprintf(proc_fd, sizeof(proc_fd), "/proc/%d/fd/%d", (int)pid, dirfd);
    char fd_phys[512];
    ssize_t flen = readlink(proc_fd, fd_phys, sizeof(fd_phys) - 1);
    if (flen < 0) {
      redirect_to_emulated_getpid(pid, proc, -ENOENT);
      return;
    }
    fd_phys[flen] = '\0';
    char vpath[512];
    if (phys_to_virtual(cfg, fd_phys, vpath, sizeof(vpath))) {
      resolve_virtual_cow(cfg, vpath, 1, &res);
    } else {
      res.is_host = 1;
      res.exists = 1;
      snprintf(res.phys_path, sizeof(res.phys_path), "%s", fd_phys);
    }
  } else {
    int follow = (flags & AT_SYMLINK_NOFOLLOW) ? 0 : 1;
    if (resolve_child_path(cfg, proc, pid, dirfd, raw_path, follow, &res) != 0) {
      redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
      return;
    }
  }

  if (!res.exists) {
    redirect_to_emulated_getpid(pid, proc, -ENOENT);
    return;
  }

  // Host executables (/system/bin/..., /data/app/...) execute directly without kexec wrapping
  if (res.is_host) {
    proc->pending_virtual_exe[0] = '\0';
    return;
  }

  if (res.is_dir) {
    redirect_to_emulated_getpid(pid, proc, -EACCES);
    return;
  }

  // Resolve optional #! shebangs inside cartridge
  char final_phys[512];
  char final_vpath[512];
  char shebang_interp[512];
  char shebang_arg[256];
  int has_shebang = 0;

  snprintf(final_phys, sizeof(final_phys), "%s", res.phys_path);
  snprintf(final_vpath, sizeof(final_vpath), "%s", res.clean_vpath);

  if (!is_elf64_aarch64_file(final_phys)) {
    if (parse_shebang_line(final_phys, shebang_interp, sizeof(shebang_interp),
                           shebang_arg, sizeof(shebang_arg))) {
      VfsResolution interp_res;
      if (resolve_child_path(cfg, proc, pid, AT_FDCWD, shebang_interp, 1, &interp_res) != 0 ||
          !interp_res.exists || !is_elf64_aarch64_file(interp_res.phys_path)) {
        redirect_to_emulated_getpid(pid, proc, -ENOENT);
        return;
      }
      has_shebang = 1;
      snprintf(final_phys, sizeof(final_phys), "%s", interp_res.phys_path);
      snprintf(final_vpath, sizeof(final_vpath), "%s", interp_res.clean_vpath);
    } else {
      redirect_to_emulated_getpid(pid, proc, -ENOEXEC);
      return;
    }
  }

  // Read original argv[] from child process
  enum { MAX_EXEC_ARGS = 512 };
  char **orig_args = (char **)calloc(MAX_EXEC_ARGS, sizeof(char *));
  const char **new_strs = (const char **)calloc(MAX_EXEC_ARGS + 20, sizeof(char *));
  if (!orig_args || !new_strs) {
    free(orig_args);
    free(new_strs);
    redirect_to_emulated_getpid(pid, proc, -ENOMEM);
    return;
  }
  int orig_argc = 0;
  if (argv_ptr != 0) {
    while (orig_argc < MAX_EXEC_ARGS) {
      uintptr_t ap = 0;
      if (ptrace_read_bytes(pid, argv_ptr + (uintptr_t)orig_argc * sizeof(uintptr_t), &ap,
                            sizeof(ap)) != 0 ||
          ap == 0) {
        break;
      }
      char tmp[1024];
      if (ptrace_read_string(pid, ap, tmp, sizeof(tmp)) != 0) break;
      orig_args[orig_argc] = strdup(tmp);
      orig_argc++;
    }
  }

  // Construct new argv preserving cartridge context even if envp is cleared by guest
  int total_strs = 0;
  new_strs[total_strs++] = cfg->self_kexec_path;
  new_strs[total_strs++] = "--kexec-bin";
  new_strs[total_strs++] = final_phys;
  new_strs[total_strs++] = "--kexec-vpath";
  new_strs[total_strs++] = final_vpath;
  if (cfg->lower_dir[0] != '\0') {
    new_strs[total_strs++] = "--kexec-lower";
    new_strs[total_strs++] = cfg->lower_dir;
  }
  if (cfg->upper_dir[0] != '\0') {
    new_strs[total_strs++] = "--kexec-upper";
    new_strs[total_strs++] = cfg->upper_dir;
  }
  if (cfg->root_dir[0] != '\0') {
    new_strs[total_strs++] = "--kexec-root";
    new_strs[total_strs++] = cfg->root_dir;
  }
  new_strs[total_strs++] = "--kexec-fake-root";
  new_strs[total_strs++] = cfg->fake_root ? "1" : "0";
  new_strs[total_strs++] = "--";

  if (has_shebang) {
    new_strs[total_strs++] = shebang_interp;
    if (shebang_arg[0] != '\0') {
      new_strs[total_strs++] = shebang_arg;
    }
    new_strs[total_strs++] = res.clean_vpath;
    for (int i = 1; i < orig_argc && total_strs < MAX_EXEC_ARGS + 18; i++) {
      new_strs[total_strs++] = orig_args[i];
    }
  } else {
    if (orig_argc > 0) {
      for (int i = 0; i < orig_argc && total_strs < MAX_EXEC_ARGS + 18; i++) {
        new_strs[total_strs++] = orig_args[i];
      }
    } else {
      new_strs[total_strs++] = final_vpath;
    }
  }

  // Compute scratch layout cleanly below child's sp
  size_t str_bytes = 0;
  for (int i = 0; i < total_strs; i++) str_bytes += strlen(new_strs[i]) + 1;
  size_t ptr_bytes = (size_t)(total_strs + 1) * sizeof(uintptr_t);
  size_t total_need = ((str_bytes + ptr_bytes + 64) + 15) & ~(size_t)15;

  uintptr_t base = (regs->sp - 256 - total_need) & ~(uintptr_t)0xF;
  uintptr_t str_cursor = base + ptr_bytes;
  uintptr_t ptr_cursor = base;

  int write_ok = 1;
  for (int i = 0; i < total_strs; i++) {
    size_t slen = strlen(new_strs[i]) + 1;
    if (ptrace_write_bytes(pid, str_cursor, new_strs[i], slen) != 0 ||
        ptrace_write_bytes(pid, ptr_cursor, &str_cursor, sizeof(uintptr_t)) != 0) {
      write_ok = 0;
      break;
    }
    str_cursor += slen;
    ptr_cursor += sizeof(uintptr_t);
  }
  uintptr_t null_ptr = 0;
  if (write_ok && ptrace_write_bytes(pid, ptr_cursor, &null_ptr, sizeof(uintptr_t)) != 0) {
    write_ok = 0;
  }

  for (int i = 0; i < orig_argc; i++) free(orig_args[i]);
  free(orig_args);
  free(new_strs);

  if (!write_ok) {
    redirect_to_emulated_getpid(pid, proc, -E2BIG);
    return;
  }

  snprintf(proc->pending_virtual_exe, sizeof(proc->pending_virtual_exe), "%s", final_vpath);

  if (is_execveat) {
    int sys_execve = __NR_execve;
    struct iovec sys_iov = {&sys_execve, sizeof(sys_execve)};
    ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_ARM_SYSTEM_CALL, &sys_iov);
  }

  if (!(proc->restore_mask & (1U << 1))) {
    proc->saved_regs[1] = regs->regs[1];
    proc->restore_mask |= (1U << 1);
  }
  if (!(proc->restore_mask & (1U << 2))) {
    proc->saved_regs[2] = regs->regs[2];
    proc->restore_mask |= (1U << 2);
  }

  regs->regs[0] = (unsigned long long)(base + ptr_bytes); // first string is cfg->self_kexec_path
  regs->regs[1] = (unsigned long long)base;               // new argv[]
  regs->regs[2] = (unsigned long long)envp_ptr;           // original envp[]
  struct iovec reg_iov = {regs, sizeof(*regs)};
  ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &reg_iov);
}

static TracedProc *dir_cache_owner(TracedProc *procs, TracedProc *proc) {
  if (!proc) return NULL;
  if (proc->tgid > 0 && proc->tgid != proc->pid) {
    TracedProc *leader = find_active_proc(procs, proc->tgid);
    if (leader) return leader;
  }
  return proc;
}

static MergedDirCache *get_or_build_merged_dir(const KexecSupervisorConfig *cfg, TracedProc *procs,
                                               TracedProc *proc, pid_t pid, int fd) {
  if (!cfg->has_cow || cfg->upper_dir[0] == '\0' || cfg->lower_dir[0] == '\0') return NULL;
  TracedProc *owner = dir_cache_owner(procs, proc);
  if (!owner) return NULL;

  char proc_fd[64];
  snprintf(proc_fd, sizeof(proc_fd), "/proc/%d/fd/%d", (int)pid, fd);
  char phys_dir[512];
  ssize_t plen = readlink(proc_fd, phys_dir, sizeof(phys_dir) - 1);
  if (plen < 0) return NULL;
  phys_dir[plen] = '\0';

  // Map either upper or lower physical fd back to virtual path so stale lower cwds still see upper files.
  char vpath[512];
  if (!phys_to_virtual(cfg, phys_dir, vpath, sizeof(vpath))) return NULL;

  char upper_dir_phys[512];
  join_root_rel(cfg->upper_dir, vpath, upper_dir_phys, sizeof(upper_dir_phys));
  struct stat ust;
  if (stat(upper_dir_phys, &ust) != 0 || !S_ISDIR(ust.st_mode)) {
    return NULL;
  }

  char opq_path[512];
  snprintf(opq_path, sizeof(opq_path), "%s/%s", upper_dir_phys, KEXEC_OPAQUE_MARKER);
  int is_opaque = (access(opq_path, F_OK) == 0);

  char lower_dir[512];
  join_root_rel(cfg->lower_dir, vpath, lower_dir, sizeof(lower_dir));
  struct stat lst;
  int merge_lower = (!is_opaque && stat(lower_dir, &lst) == 0 && S_ISDIR(lst.st_mode));

  if (!merge_lower && !is_opaque) {
    int has_wh = 0;
    DIR *dchk = opendir(upper_dir_phys);
    if (dchk) {
      struct dirent *de;
      while ((de = readdir(dchk)) != NULL) {
        if (strncmp(de->d_name, ".wh.", 4) == 0) {
          has_wh = 1;
          break;
        }
      }
      closedir(dchk);
    }
    if (!has_wh) return NULL;
  }

  for (int i = 0; i < KEXEC_MAX_DIR_CACHE; i++) {
    if (owner->dir_cache[i].in_use && owner->dir_cache[i].fd == fd) {
      if (strcmp(owner->dir_cache[i].upper_phys_dir, upper_dir_phys) == 0) {
        return &owner->dir_cache[i];
      }
      free(owner->dir_cache[i].items);
      memset(&owner->dir_cache[i], 0, sizeof(owner->dir_cache[i]));
      break;
    }
  }

  MergedDirCache *slot = NULL;
  for (int i = 0; i < KEXEC_MAX_DIR_CACHE; i++) {
    if (!owner->dir_cache[i].in_use) {
      slot = &owner->dir_cache[i];
      break;
    }
  }
  if (!slot) {
    slot = &owner->dir_cache[0];
    free(slot->items);
    memset(slot, 0, sizeof(*slot));
  }

  int cap = 64;
  VfsDirEntryItem *items = (VfsDirEntryItem *)calloc((size_t)cap, sizeof(VfsDirEntryItem));
  if (!items) return NULL;
  int count = 0;

  int seen_cap = 256;
  char (*seen_names)[256] = calloc((size_t)seen_cap, 256);
  int seen_count = 0;
  int wh_cap = 128;
  char (*wh_names)[256] = calloc((size_t)wh_cap, 256);
  int wh_count = 0;

  DIR *du = opendir(upper_dir_phys);
  if (du) {
    struct dirent *de;
    while ((de = readdir(du)) != NULL) {
      if (strncmp(de->d_name, ".wh.", 4) == 0) {
        if (wh_count >= wh_cap && wh_names) {
          int next_wh = wh_cap * 2;
          char (*grown_wh)[256] = realloc(wh_names, (size_t)next_wh * 256);
          if (grown_wh) {
            wh_names = grown_wh;
            wh_cap = next_wh;
          }
        }
        if (wh_names && wh_count < wh_cap) {
          snprintf(wh_names[wh_count++], 256, "%s", de->d_name + 4);
        }
        continue;
      }
      if (seen_count >= seen_cap && seen_names) {
        int next_seen = seen_cap * 2;
        char (*grown_seen)[256] = realloc(seen_names, (size_t)next_seen * 256);
        if (grown_seen) {
          seen_names = grown_seen;
          seen_cap = next_seen;
        }
      }
      if (seen_names && seen_count < seen_cap) {
        snprintf(seen_names[seen_count++], 256, "%s", de->d_name);
      }
      if (count >= cap) {
        cap *= 2;
        VfsDirEntryItem *grown =
            (VfsDirEntryItem *)realloc(items, (size_t)cap * sizeof(VfsDirEntryItem));
        if (!grown) break;
        items = grown;
      }
      snprintf(items[count].name, sizeof(items[count].name), "%s", de->d_name);
      items[count].ino = (uint64_t)de->d_ino;
      items[count].type = de->d_type;
      count++;
    }
    closedir(du);
  }

  DIR *dl = merge_lower ? opendir(lower_dir) : NULL;
  if (dl) {
    struct dirent *de;
    while ((de = readdir(dl)) != NULL) {
      int skip = 0;
      for (int i = 0; i < seen_count; i++) {
        if (strcmp(seen_names[i], de->d_name) == 0) {
          skip = 1;
          break;
        }
      }
      if (!skip) {
        for (int i = 0; i < wh_count; i++) {
          if (strcmp(wh_names[i], de->d_name) == 0) {
            skip = 1;
            break;
          }
        }
      }
      if (skip) continue;
      if (count >= cap) {
        cap *= 2;
        VfsDirEntryItem *grown =
            (VfsDirEntryItem *)realloc(items, (size_t)cap * sizeof(VfsDirEntryItem));
        if (!grown) break;
        items = grown;
      }
      snprintf(items[count].name, sizeof(items[count].name), "%s", de->d_name);
      items[count].ino = (uint64_t)de->d_ino;
      items[count].type = de->d_type;
      count++;
    }
    closedir(dl);
  }

  free(seen_names);
  free(wh_names);

  slot->in_use = 1;
  slot->fd = fd;
  snprintf(slot->upper_phys_dir, sizeof(slot->upper_phys_dir), "%s", upper_dir_phys);
  slot->items = items;
  slot->count = count;
  slot->pos = 0;
  return slot;
}

static int handle_getdents64(const KexecSupervisorConfig *cfg, TracedProc *procs, TracedProc *proc,
                             pid_t pid, struct user_pt_regs *regs) {
  int fd = (int)(long)regs->regs[0];
  uintptr_t dirp = (uintptr_t)regs->regs[1];
  size_t max_bytes = (size_t)regs->regs[2];

  MergedDirCache *cache = get_or_build_merged_dir(cfg, procs, proc, pid, fd);
  if (!cache) return 0; // Not a merged upper+lower directory; let kernel run normally

  if (cache->pos >= cache->count) {
    redirect_to_emulated_getpid(pid, proc, 0);
    return 1;
  }

  uint8_t *out_buf = (uint8_t *)calloc(1, max_bytes > 0 ? max_bytes : 1);
  if (!out_buf) return 0;

  size_t written = 0;
  while (cache->pos < cache->count) {
    const VfsDirEntryItem *item = &cache->items[cache->pos];
    size_t name_len = strlen(item->name) + 1;
    size_t reclen = (offsetof(KernelDirent64, d_name) + name_len + 7) & ~(size_t)7;
    if (written + reclen > max_bytes) {
      if (written == 0) {
        free(out_buf);
        redirect_to_emulated_getpid(pid, proc, -EINVAL);
        return 1;
      }
      break;
    }
    KernelDirent64 *kd = (KernelDirent64 *)(out_buf + written);
    kd->d_ino = item->ino ? item->ino : (uint64_t)(cache->pos + 1);
    kd->d_off = (int64_t)(cache->pos + 1);
    kd->d_reclen = (uint16_t)reclen;
    kd->d_type = item->type;
    memcpy(kd->d_name, item->name, name_len);
    written += reclen;
    cache->pos++;
  }

  if (written > 0 && ptrace_write_bytes(pid, dirp, out_buf, written) != 0) {
    free(out_buf);
    redirect_to_emulated_getpid(pid, proc, -EFAULT);
    return 1;
  }
  free(out_buf);
  redirect_to_emulated_getpid(pid, proc, (long long)written);
  return 1;
}

static void resolve_virtual_hostname(const KexecSupervisorConfig *cfg, char *out, size_t out_sz) {
  if (!out || out_sz == 0) return;
  if (cfg->hostname_overridden && cfg->virtual_hostname[0] != '\0') {
    snprintf(out, out_sz, "%s", cfg->virtual_hostname);
    return;
  }
  if (cfg->has_vfs) {
    VfsResolution res;
    if (resolve_virtual_cow(cfg, "/etc/hostname", 1, &res) == 0 && res.exists && !res.is_dir) {
      int fd = open(res.phys_path, O_RDONLY | O_CLOEXEC);
      if (fd >= 0) {
        char buf[65];
        ssize_t n = read(fd, buf, sizeof(buf) - 1);
        close(fd);
        if (n > 0) {
          buf[n] = '\0';
          char *start = buf;
          while (*start == ' ' || *start == '\t' || *start == '\r' || *start == '\n') start++;
          size_t slen = strlen(start);
          while (slen > 0 && (start[slen - 1] == ' ' || start[slen - 1] == '\t' ||
                              start[slen - 1] == '\r' || start[slen - 1] == '\n')) {
            start[--slen] = '\0';
          }
          if (slen > 0) {
            snprintf(out, out_sz, "%s", start);
            return;
          }
        }
      }
    }
  }
  if (cfg->virtual_hostname[0] != '\0') {
    snprintf(out, out_sz, "%s", cfg->virtual_hostname);
  } else {
    snprintf(out, out_sz, "kernelia");
  }
}

static int write_atomic_proc_file(const char *final_phys, const char *content, size_t wlen) {
  char tmp_phys[544];
  snprintf(tmp_phys, sizeof(tmp_phys), "%s.tmp.%d", final_phys, (int)getpid());
  int fd = open(tmp_phys, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
  if (fd < 0) return -1;
  size_t off = 0;
  int ok = 0;
  while (off < wlen) {
    ssize_t w = write(fd, content + off, wlen - off);
    if (w <= 0) {
      ok = -1;
      break;
    }
    off += (size_t)w;
  }
  fchmod(fd, 0444);
  close(fd);
  if (ok != 0 || rename(tmp_phys, final_phys) != 0) {
    unlink(tmp_phys);
    return -1;
  }
  return 0;
}

static int synthesize_proc_override(const KexecSupervisorConfig *cfg, pid_t pid, const char *vpath,
                                    char *out_phys, size_t out_sz) {
  if (!cfg->has_vfs || !vpath) return 0;
  char pid_mounts[64];
  char pid_mountinfo[64];
  snprintf(pid_mounts, sizeof(pid_mounts), "/proc/%d/mounts", (int)pid);
  snprintf(pid_mountinfo, sizeof(pid_mountinfo), "/proc/%d/mountinfo", (int)pid);

  int is_mounts = (strcmp(vpath, "/proc/mounts") == 0 ||
                   strcmp(vpath, "/proc/self/mounts") == 0 ||
                   strcmp(vpath, pid_mounts) == 0);
  int is_mountinfo = (strcmp(vpath, "/proc/self/mountinfo") == 0 ||
                      strcmp(vpath, pid_mountinfo) == 0);
  if (!is_mounts && !is_mountinfo) return 0;

  const char *write_root = (cfg->has_cow && cfg->upper_dir[0] != '\0')
                               ? cfg->upper_dir
                               : (cfg->lower_dir[0] != '\0' ? cfg->lower_dir : cfg->root_dir);
  if (!write_root || write_root[0] == '\0') return 0;

  char proc_dir[512];
  snprintf(proc_dir, sizeof(proc_dir), "%s/proc", write_root);
  if (mkdir_p_mode(proc_dir, 0755) != 0) return 0;

  snprintf(out_phys, out_sz, "%s/%s", proc_dir, is_mountinfo ? ".kexec_mountinfo" : ".kexec_mounts");
  const char *content = is_mountinfo
      ? "1 1 0:1 / / rw,relatime - ext4 /dev/root rw\n"
        "2 1 0:2 / /proc rw,nosuid,nodev,noexec - proc proc rw\n"
        "3 1 0:3 / /sys rw,nosuid,nodev,noexec - sysfs sysfs rw\n"
        "4 1 0:4 / /tmp rw,nosuid,nodev - tmpfs tmpfs rw\n"
        "5 1 0:5 / /dev/pts rw,nosuid,noexec - devpts devpts rw\n"
      : "rootfs / rootfs rw 0 0\n"
        "/dev/root / ext4 rw,relatime 0 0\n"
        "proc /proc proc rw,nosuid,nodev,noexec,relatime 0 0\n"
        "sysfs /sys sysfs rw,nosuid,nodev,noexec,relatime 0 0\n"
        "tmpfs /tmp tmpfs rw,nosuid,nodev 0 0\n"
        "tmpfs /dev/shm tmpfs rw,nosuid,nodev 0 0\n"
        "devpts /dev/pts devpts rw,nosuid,noexec,relatime 0 0\n";
  return write_atomic_proc_file(out_phys, content, strlen(content)) == 0 ? 1 : 0;
}

static int synthesize_proc_fallback(const KexecSupervisorConfig *cfg, pid_t pid, const char *vpath,
                                    char *out_phys, size_t out_sz) {
  if (!cfg->has_vfs || !vpath) return 0;
  const char *fname = NULL;
  if (strcmp(vpath, "/proc/stat") == 0) fname = ".kexec_stat";
  else if (strcmp(vpath, "/proc/uptime") == 0) fname = ".kexec_uptime";
  else if (strcmp(vpath, "/proc/loadavg") == 0) fname = ".kexec_loadavg";
  else if (strcmp(vpath, "/proc/version") == 0) fname = ".kexec_version";
  else if (strcmp(vpath, "/proc/meminfo") == 0) fname = ".kexec_meminfo";
  else if (strcmp(vpath, "/proc/cpuinfo") == 0) fname = ".kexec_cpuinfo";
  else if (strcmp(vpath, "/proc/filesystems") == 0) fname = ".kexec_filesystems";
  else if (strcmp(vpath, "/proc/vmstat") == 0) fname = ".kexec_vmstat";
  else if (strcmp(vpath, "/proc/diskstats") == 0) fname = ".kexec_diskstats";
  else return 0;

  const char *write_root = (cfg->has_cow && cfg->upper_dir[0] != '\0')
                               ? cfg->upper_dir
                               : (cfg->lower_dir[0] != '\0' ? cfg->lower_dir : cfg->root_dir);
  if (!write_root || write_root[0] == '\0') return 0;

  char proc_dir[512];
  snprintf(proc_dir, sizeof(proc_dir), "%s/proc", write_root);
  if (mkdir_p_mode(proc_dir, 0755) != 0) return 0;

  snprintf(out_phys, out_sz, "%s/%s", proc_dir, fname);

  char content[8192];
  int len = 0;
  if (strcmp(vpath, "/proc/stat") == 0) {
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    if (ncpu < 1) ncpu = 1;
    if (ncpu > 64) ncpu = 64;
    len = snprintf(content, sizeof(content), "cpu  %ld 0 %ld %ld 0 0 0 0 0 0\n",
                   ncpu * 100, ncpu * 50, ncpu * 10000);
    for (long i = 0; i < ncpu && len < (int)sizeof(content) - 128; i++) {
      len += snprintf(content + len, sizeof(content) - (size_t)len,
                      "cpu%ld 100 0 50 10000 0 0 0 0 0 0\n", i);
    }
    len += snprintf(content + len, sizeof(content) - (size_t)len,
                    "intr 1000\nctxt 5000\nbtime 1700000000\nprocesses 256\n"
                    "procs_running 1\nprocs_blocked 0\n"
                    "softirq 100 0 50 0 0 0 0 0 0 0 50\n");
  } else if (strcmp(vpath, "/proc/uptime") == 0) {
    struct timespec ts;
    memset(&ts, 0, sizeof(ts));
#ifdef CLOCK_BOOTTIME
    if (clock_gettime(CLOCK_BOOTTIME, &ts) != 0)
#endif
      clock_gettime(CLOCK_MONOTONIC, &ts);
    double up = (double)ts.tv_sec + (double)ts.tv_nsec / 1e9;
    if (up < 1.0) up = 1.0;
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    if (ncpu < 1) ncpu = 1;
    len = snprintf(content, sizeof(content), "%.2f %.2f\n", up, up * 0.75 * (double)ncpu);
  } else if (strcmp(vpath, "/proc/loadavg") == 0) {
    len = snprintf(content, sizeof(content), "0.15 0.12 0.10 1/64 %d\n", (int)pid);
  } else if (strcmp(vpath, "/proc/meminfo") == 0) {
    long pages = sysconf(_SC_PHYS_PAGES);
    long av_pages = sysconf(_SC_AVPHYS_PAGES);
    long psize = sysconf(_SC_PAGESIZE);
    if (psize <= 0) psize = 4096;
    unsigned long long total_kb = (pages > 0) ? ((unsigned long long)pages * (unsigned long long)psize) / 1024ULL : (8ULL * 1024ULL * 1024ULL);
    unsigned long long free_kb = (av_pages > 0) ? ((unsigned long long)av_pages * (unsigned long long)psize) / 1024ULL : (total_kb / 2ULL);
    unsigned long long avail_kb = free_kb + (total_kb / 8ULL);
    if (avail_kb > total_kb) avail_kb = total_kb;
    len = snprintf(content, sizeof(content),
                   "MemTotal:       %8llu kB\nMemFree:        %8llu kB\nMemAvailable:   %8llu kB\n"
                   "Buffers:          131072 kB\nCached:           524288 kB\n"
                   "SwapTotal:             0 kB\nSwapFree:              0 kB\n",
                   total_kb, free_kb, avail_kb);
  } else if (strcmp(vpath, "/proc/cpuinfo") == 0) {
    long ncpu = sysconf(_SC_NPROCESSORS_ONLN);
    if (ncpu < 1) ncpu = 1;
    if (ncpu > 32) ncpu = 32;
    for (long i = 0; i < ncpu && len < (int)sizeof(content) - 192; i++) {
      len += snprintf(content + len, sizeof(content) - (size_t)len,
                      "processor\t: %ld\nBogoMIPS\t: 38.40\n"
                      "Features\t: fp asimd evtstrm aes pmull sha1 sha2 crc32 atomics\n"
                      "CPU architecture: 8\n\n",
                      i);
    }
  } else if (strcmp(vpath, "/proc/filesystems") == 0) {
    len = snprintf(content, sizeof(content),
                   "nodev\tsysfs\nnodev\tproc\nnodev\ttmpfs\nnodev\tdevpts\n\text4\n");
  } else if (strcmp(vpath, "/proc/vmstat") == 0) {
    len = snprintf(content, sizeof(content),
                   "nr_free_pages 524288\nnr_active_anon 131072\n"
                   "nr_inactive_anon 65536\nnr_active_file 131072\n"
                   "nr_inactive_file 65536\npgpgin 1024\npgpgout 2048\n");
  } else if (strcmp(vpath, "/proc/diskstats") == 0) {
    len = snprintf(content, sizeof(content),
                   " 259 0 loop0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0 0\n");
  } else {
    struct utsname u;
    if (uname(&u) == 0) {
      len = snprintf(content, sizeof(content), "Linux version %s (%s) (%s)\n",
                     u.release, u.machine, u.version);
    } else {
      len = snprintf(content, sizeof(content),
                     "Linux version 6.1.0-kernelia (aarch64) #1 SMP PREEMPT\n");
    }
  }

  size_t wlen = (len > 0) ? (size_t)(len < (int)sizeof(content) ? len : (int)sizeof(content) - 1) : 0;
  return write_atomic_proc_file(out_phys, content, wlen) == 0 ? 1 : 0;
}

static int maybe_synthesize_proc_vfile(const KexecSupervisorConfig *cfg, pid_t pid,
                                       const VfsResolution *res, char *out_phys, size_t out_sz) {
  if (!cfg || !res || !res->is_host) return 0;
  if (synthesize_proc_override(cfg, pid, res->clean_vpath, out_phys, out_sz)) return 1;
  struct stat hst;
  if ((access(res->phys_path, R_OK) != 0 || lstat(res->phys_path, &hst) != 0) &&
      synthesize_proc_fallback(cfg, pid, res->clean_vpath, out_phys, out_sz)) {
    return 1;
  }
  return 0;
}

static int resolve_hashed_unix_sock(const KexecSupervisorConfig *cfg, const char *clean_vpath,
                                    char *out_phys, size_t out_sz) {
  if (!cfg || cfg->sock_dir[0] == '\0' || !clean_vpath || clean_vpath[0] == '\0') return 0;
  uint64_t h = 14695981039346656037ULL;
  for (const char *p = clean_vpath; *p; p++) {
    h ^= (unsigned char)(*p);
    h *= 1099511628211ULL;
  }
  snprintf(out_phys, out_sz, "%s/%016llx", cfg->sock_dir, (unsigned long long)h);
  return 1;
}

static void handle_guest_syscall_entry(const KexecSupervisorConfig *cfg, TracedProc *procs,
                                       TracedProc *proc, pid_t pid, struct user_pt_regs *regs) {
  unsigned long long nr = regs->regs[8];

  // Guest-enter marker faccessat(AT_FDCWD, "/__kernelia_guest_enter__", ...)
  if (nr == __NR_faccessat) {
    char pbuf[64];
    if (ptrace_read_string(pid, regs->regs[1], pbuf, sizeof(pbuf)) == 0 &&
        strcmp(pbuf, GUEST_ENTER_MAGIC) == 0) {
      proc->in_guest = 1;
      redirect_to_emulated_getpid(pid, proc, 0);
      return;
    }
  }

  if (!proc->in_guest || !cfg->has_vfs) return;

  int regs_dirty = 0;

  switch (nr) {
    case __NR_execve:
      handle_execve_syscall(cfg, proc, pid, regs, 0);
      return;
    case __NR_execveat:
      handle_execve_syscall(cfg, proc, pid, regs, 1);
      return;

    case __NR_getdents64:
      handle_getdents64(cfg, procs, proc, pid, regs);
      return;

    case __NR_close:
      invalidate_fd_cache_tgid(procs, proc, (int)(long)regs->regs[0]);
      return;

#ifdef __NR_close_range
    case __NR_close_range: {
      unsigned int first_fd = (unsigned int)regs->regs[0];
      unsigned int last_fd = (unsigned int)regs->regs[1];
      pid_t tgid = proc->tgid > 0 ? proc->tgid : proc->pid;
      for (int p = 0; p < KEXEC_MAX_TRACED_PROCS; p++) {
        if (!procs[p].active) continue;
        pid_t ptgid = procs[p].tgid > 0 ? procs[p].tgid : procs[p].pid;
        if (ptgid != tgid && procs[p].pid != proc->pid) continue;
        for (int i = 0; i < KEXEC_MAX_DIR_CACHE; i++) {
          if (procs[p].dir_cache[i].in_use) {
            unsigned int cfd = (unsigned int)procs[p].dir_cache[i].fd;
            if (cfd >= first_fd && cfd <= last_fd) {
              free(procs[p].dir_cache[i].items);
              memset(&procs[p].dir_cache[i], 0, sizeof(procs[p].dir_cache[i]));
            }
          }
        }
      }
      return;
    }
#endif

    case __NR_dup3:
      invalidate_fd_cache_tgid(procs, proc, (int)(long)regs->regs[1]);
      return;

    case __NR_lseek: {
      int fd = (int)(long)regs->regs[0];
      long long offset = (long long)regs->regs[1];
      int whence = (int)(long)regs->regs[2];
      if (offset == 0 && whence == SEEK_SET) {
        invalidate_fd_cache_tgid(procs, proc, fd);
      }
      return;
    }

    case __NR_chroot: {
      if (!cfg->fake_root) {
        redirect_to_emulated_getpid(pid, proc, -EPERM);
        return;
      }
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[0], raw, sizeof(raw)) != 0) {
        redirect_to_emulated_getpid(pid, proc, -EFAULT);
        return;
      }
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, AT_FDCWD, raw, 1, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.is_dir) {
        redirect_to_emulated_getpid(pid, proc, -ENOTDIR);
        return;
      }
      if (res.is_host) {
        redirect_to_emulated_getpid(pid, proc, -EPERM);
        return;
      }
      if (strcmp(res.clean_vpath, "/") == 0) {
        proc->virtual_chroot[0] = '\0';
      } else {
        snprintf(proc->virtual_chroot, sizeof(proc->virtual_chroot), "%s", res.clean_vpath);
      }
      redirect_to_emulated_getpid(pid, proc, 0);
      return;
    }

    case __NR_getcwd:
      proc->getcwd_buf = regs->regs[0];
      proc->getcwd_size = regs->regs[1];
      return;

    case __NR_uname:
      proc->uname_buf = regs->regs[0];
      return;

    case __NR_getresuid:
    case __NR_getresgid:
      proc->uid_ptrs[0] = regs->regs[0];
      proc->uid_ptrs[1] = regs->regs[1];
      proc->uid_ptrs[2] = regs->regs[2];
      return;

    case __NR_openat2:
      redirect_to_emulated_getpid(pid, proc, -ENOSYS);
      return;

    case __NR_openat: {
      int dirfd = (int)(long)regs->regs[0];
      int flags = (int)(long)regs->regs[2];
      mode_t mode = (mode_t)(regs->regs[3] & 07777);
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, (flags & O_NOFOLLOW) ? 0 : 1, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (res.is_host) {
        char proc_override[512];
        int acc_host = flags & O_ACCMODE;
        if (acc_host == O_RDONLY &&
            maybe_synthesize_proc_vfile(cfg, pid, &res, proc_override, sizeof(proc_override))) {
          uintptr_t sc = write_scratch_str(pid, regs->sp, 768, proc_override);
          if (sc) {
            save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
            regs_dirty = 1;
          }
          break;
        }
        if (strcmp(raw, res.phys_path) != 0) {
          uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.phys_path);
          if (sc) {
            save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
            regs_dirty = 1;
          }
        }
        break;
      }

      int acc = flags & O_ACCMODE;
      int is_write = (acc != O_RDONLY) || (flags & (O_CREAT | O_TRUNC | O_APPEND));
      if (!is_write) {
        if (!res.exists) {
          redirect_to_emulated_getpid(pid, proc, -ENOENT);
          return;
        }
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.phys_path);
        if (sc) {
          save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
          regs_dirty = 1;
        }
      } else {
        if ((flags & (O_CREAT | O_EXCL)) == (O_CREAT | O_EXCL) && res.exists) {
          redirect_to_emulated_getpid(pid, proc, -EEXIST);
          return;
        }
        if (!res.exists && !(flags & O_CREAT)) {
          redirect_to_emulated_getpid(pid, proc, -ENOENT);
          return;
        }
        if (res.exists && res.in_lower && cfg->has_cow) {
          if (res.is_dir) {
            mkdir_p_mode(res.upper_phys_path, res.mode & 07777);
          } else if (flags & O_TRUNC) {
            ensure_upper_parent_dirs(cfg, res.clean_vpath);
            clear_whiteout_for_vpath(cfg, res.clean_vpath);
            int fd = open(res.upper_phys_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC,
                          (res.mode & 0777) | 0600);
            if (fd >= 0) close(fd);
          } else {
            if (copy_up_single(cfg, &res) != 0) {
              redirect_to_emulated_getpid(pid, proc, -EIO);
              return;
            }
          }
        } else if (!res.exists && (flags & O_CREAT)) {
          ensure_upper_parent_dirs(cfg, res.clean_vpath);
          clear_whiteout_for_vpath(cfg, res.clean_vpath);
          (void)mode;
        }
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
        if (sc) {
          save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
          regs_dirty = 1;
        }
      }
      break;
    }

    case __NR_faccessat:
    case __NR_faccessat2: {
      int dirfd = (int)(long)regs->regs[0];
      int amode = (int)(long)regs->regs[2];
      int flags = (nr == __NR_faccessat2) ? (int)(long)regs->regs[3] : 0;
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      if (nr == __NR_faccessat2 && (flags & AT_EMPTY_PATH) && raw[0] == '\0') return;
      VfsResolution res;
      int follow = (flags & AT_SYMLINK_NOFOLLOW) ? 0 : 1;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, follow, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.exists) {
        char sock_phys[256];
        struct stat sst;
        if (!res.is_host && resolve_hashed_unix_sock(cfg, res.clean_vpath, sock_phys, sizeof(sock_phys)) &&
            lstat(sock_phys, &sst) == 0) {
          uintptr_t sc = write_scratch_str(pid, regs->sp, 768, sock_phys);
          if (sc) {
            save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
            regs_dirty = 1;
          }
          break;
        }
        redirect_to_emulated_getpid(pid, proc, -ENOENT);
        return;
      }
      const char *target_phys = res.phys_path;
      char proc_override[512];
      if (res.is_host &&
          maybe_synthesize_proc_vfile(cfg, pid, &res, proc_override, sizeof(proc_override))) {
        if (amode & (W_OK | X_OK)) {
          redirect_to_emulated_getpid(pid, proc, -EACCES);
          return;
        }
        target_phys = proc_override;
      }
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, target_phys);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
        regs_dirty = 1;
      }
      break;
    }

#ifdef __NR_fstat
    case __NR_fstat:
      proc->stat_buf = regs->regs[1];
      return;
#endif

    case __NR_newfstatat:
    case __NR_statx: {
      int dirfd = (int)(long)regs->regs[0];
      int flags = (nr == __NR_newfstatat) ? (int)(long)regs->regs[3] : (int)(long)regs->regs[2];
      proc->stat_buf = (nr == __NR_newfstatat) ? regs->regs[2] : regs->regs[4];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      if ((flags & AT_EMPTY_PATH) && raw[0] == '\0') return;

      int follow = (flags & AT_SYMLINK_NOFOLLOW) ? 0 : 1;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, follow, &res) != 0) {
        proc->stat_buf = 0;
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.exists) {
        char sock_phys[256];
        struct stat sst;
        if (!res.is_host && resolve_hashed_unix_sock(cfg, res.clean_vpath, sock_phys, sizeof(sock_phys)) &&
            lstat(sock_phys, &sst) == 0) {
          uintptr_t sc = write_scratch_str(pid, regs->sp, 768, sock_phys);
          if (sc) {
            save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
            regs_dirty = 1;
          }
          break;
        }
        proc->stat_buf = 0;
        redirect_to_emulated_getpid(pid, proc, -ENOENT);
        return;
      }
      const char *target_phys = res.phys_path;
      char proc_override[512];
      if (res.is_host &&
          maybe_synthesize_proc_vfile(cfg, pid, &res, proc_override, sizeof(proc_override))) {
        target_phys = proc_override;
      }
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, target_phys);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_readlinkat: {
      int dirfd = (int)(long)regs->regs[0];
      uintptr_t buf_ptr = (uintptr_t)regs->regs[2];
      size_t bufsz = (size_t)regs->regs[3];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;

      if (raw[0] == '\0' && dirfd >= 0) {
        char proc_fd[64];
        snprintf(proc_fd, sizeof(proc_fd), "/proc/%d/fd/%d", (int)pid, dirfd);
        char target_phys[512];
        ssize_t tlen = readlink(proc_fd, target_phys, sizeof(target_phys) - 1);
        if (tlen > 0) {
          target_phys[tlen] = '\0';
          char vpath[512];
          if (phys_to_virtual(cfg, target_phys, vpath, sizeof(vpath))) {
            apply_chroot_to_vpath(proc, vpath, sizeof(vpath));
            size_t vlen = strlen(vpath);
            size_t wlen = vlen < bufsz ? vlen : bufsz;
            if (wlen > 0 && ptrace_write_bytes(pid, buf_ptr, vpath, wlen) == 0) {
              redirect_to_emulated_getpid(pid, proc, (long long)wlen);
              return;
            }
          }
        }
        return;
      }

      char self_pid_exe[64];
      snprintf(self_pid_exe, sizeof(self_pid_exe), "/proc/%d/exe", (int)pid);
      if ((strcmp(raw, "/proc/self/exe") == 0 || strcmp(raw, self_pid_exe) == 0) &&
          proc->virtual_exe[0] != '\0') {
        char vexe[512];
        snprintf(vexe, sizeof(vexe), "%s", proc->virtual_exe);
        apply_chroot_to_vpath(proc, vexe, sizeof(vexe));
        size_t vlen = strlen(vexe);
        size_t wlen = vlen < bufsz ? vlen : bufsz;
        if (wlen > 0 && ptrace_write_bytes(pid, buf_ptr, vexe, wlen) == 0) {
          redirect_to_emulated_getpid(pid, proc, (long long)wlen);
          return;
        }
      }

      // Virtualize /proc/self/fd/<n> and /proc/<pid>/fd/<n> so musl realpath() returns guest paths
      int fd_num = -1;
      if (strncmp(raw, "/proc/self/fd/", 14) == 0 && raw[14] >= '0' && raw[14] <= '9') {
        fd_num = atoi(raw + 14);
      } else {
        int qpid = 0;
        if (sscanf(raw, "/proc/%d/fd/%d", &qpid, &fd_num) != 2) {
          fd_num = -1;
        }
      }
      if (fd_num >= 0) {
        char proc_fd[64];
        snprintf(proc_fd, sizeof(proc_fd), "/proc/%d/fd/%d", (int)pid, fd_num);
        char target_phys[512];
        ssize_t tlen = readlink(proc_fd, target_phys, sizeof(target_phys) - 1);
        if (tlen > 0) {
          target_phys[tlen] = '\0';
          char vpath[512];
          if (phys_to_virtual(cfg, target_phys, vpath, sizeof(vpath))) {
            apply_chroot_to_vpath(proc, vpath, sizeof(vpath));
            size_t vlen = strlen(vpath);
            size_t wlen = vlen < bufsz ? vlen : bufsz;
            if (wlen > 0 && ptrace_write_bytes(pid, buf_ptr, vpath, wlen) == 0) {
              redirect_to_emulated_getpid(pid, proc, (long long)wlen);
              return;
            }
          }
        }
      }

      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, 0, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.is_host) {
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.phys_path);
        if (sc) {
          save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
          regs_dirty = 1;
        }
      }
      break;
    }

    case __NR_mkdirat: {
      int dirfd = (int)(long)regs->regs[0];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, 0, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (res.is_host) break;
      if (res.exists) {
        redirect_to_emulated_getpid(pid, proc, -EEXIST);
        return;
      }
      int needs_opaque = 0;
      if (cfg->has_cow && !res.lower_blocked && res.whiteouted) {
        const char *base_lo = cfg->lower_dir[0] ? cfg->lower_dir : cfg->root_dir;
        char lo_check[512];
        join_root_rel(base_lo, res.clean_vpath, lo_check, sizeof(lo_check));
        struct stat lst;
        if (lstat(lo_check, &lst) == 0 && S_ISDIR(lst.st_mode)) {
          needs_opaque = 1;
        }
      }
      ensure_upper_parent_dirs(cfg, res.clean_vpath);
      clear_whiteout_for_vpath(cfg, res.clean_vpath);
      if (needs_opaque) {
        snprintf(proc->pending_opaque_dir, sizeof(proc->pending_opaque_dir), "%s",
                 res.upper_phys_path);
      }
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_mknodat: {
      int dirfd = (int)(long)regs->regs[0];
      mode_t mode = (mode_t)regs->regs[2];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, 0, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (res.is_host) break;
      if (res.exists) {
        redirect_to_emulated_getpid(pid, proc, -EEXIST);
        return;
      }
      ensure_upper_parent_dirs(cfg, res.clean_vpath);
      clear_whiteout_for_vpath(cfg, res.clean_vpath);
      if (cfg->fake_root && (S_ISCHR(mode) || S_ISBLK(mode))) {
        mode_t fmode = (mode & 0666) ? (mode & 0666) : 0644;
        int fd = open(res.upper_phys_path, O_WRONLY | O_CREAT | O_EXCL | O_CLOEXEC, fmode);
        if (fd >= 0) {
          close(fd);
          redirect_to_emulated_getpid(pid, proc, 0);
        } else {
          redirect_to_emulated_getpid(pid, proc, -errno);
        }
        return;
      }
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_unlinkat: {
      int dirfd = (int)(long)regs->regs[0];
      int flags = (int)(long)regs->regs[2];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, 0, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.exists) {
        char sock_phys[256];
        if (!(flags & AT_REMOVEDIR) && !res.is_host &&
            resolve_hashed_unix_sock(cfg, res.clean_vpath, sock_phys, sizeof(sock_phys)) &&
            unlink(sock_phys) == 0) {
          redirect_to_emulated_getpid(pid, proc, 0);
          return;
        }
        redirect_to_emulated_getpid(pid, proc, -ENOENT);
        return;
      }
      if (res.is_host) break;
      if ((flags & AT_REMOVEDIR) && !res.is_dir) {
        redirect_to_emulated_getpid(pid, proc, -ENOTDIR);
        return;
      }
      if (!(flags & AT_REMOVEDIR) && res.is_dir) {
        redirect_to_emulated_getpid(pid, proc, -EISDIR);
        return;
      }
      {
        char sock_phys[256];
        if (!(flags & AT_REMOVEDIR) &&
            resolve_hashed_unix_sock(cfg, res.clean_vpath, sock_phys, sizeof(sock_phys))) {
          unlink(sock_phys);
        }
      }
      if (cfg->has_cow) {
        if (flags & AT_REMOVEDIR) {
          // Verify merged directory emptiness before removing whiteouts/dir
          int non_empty = 0;
          if (res.in_upper) {
            DIR *du = opendir(res.upper_phys_path);
            if (du) {
              struct dirent *de;
              while ((de = readdir(du)) != NULL) {
                if (strcmp(de->d_name, ".") == 0 || strcmp(de->d_name, "..") == 0) continue;
                if (strncmp(de->d_name, ".wh.", 4) == 0) continue;
                non_empty = 1;
                break;
              }
              closedir(du);
            }
          }
          const char *base_lo = cfg->lower_dir[0] ? cfg->lower_dir : cfg->root_dir;
          char lo_dir[512];
          join_root_rel(base_lo, res.clean_vpath, lo_dir, sizeof(lo_dir));
          int dir_is_opaque = res.lower_blocked;
          if (!dir_is_opaque && res.in_upper) {
            char opq_chk[512];
            snprintf(opq_chk, sizeof(opq_chk), "%s/%s", res.upper_phys_path, KEXEC_OPAQUE_MARKER);
            if (access(opq_chk, F_OK) == 0) dir_is_opaque = 1;
          }
          if (!non_empty && !dir_is_opaque) {
            DIR *dl = opendir(lo_dir);
            if (dl) {
              struct dirent *de;
              while ((de = readdir(dl)) != NULL) {
                if (strcmp(de->d_name, ".") == 0 || strcmp(de->d_name, "..") == 0) continue;
                char wh[512];
                make_whiteout_path(cfg->upper_dir, res.clean_vpath, de->d_name, wh, sizeof(wh));
                if (access(wh, F_OK) != 0) {
                  non_empty = 1;
                  break;
                }
              }
              closedir(dl);
            }
          }
          if (non_empty) {
            redirect_to_emulated_getpid(pid, proc, -ENOTEMPTY);
            return;
          }
          if (res.in_upper) {
            // Remove leftover .wh.* markers inside the empty virtual directory
            DIR *du = opendir(res.upper_phys_path);
            if (du) {
              struct dirent *de;
              while ((de = readdir(du)) != NULL) {
                if (strncmp(de->d_name, ".wh.", 4) == 0) {
                  char wh_sub[512];
                  snprintf(wh_sub, sizeof(wh_sub), "%s/%s", res.upper_phys_path, de->d_name);
                  unlink(wh_sub);
                }
              }
              closedir(du);
            }
            if (rmdir(res.upper_phys_path) != 0) {
              redirect_to_emulated_getpid(pid, proc, -errno);
              return;
            }
          }
          struct stat lst;
          if (lstat(lo_dir, &lst) == 0) {
            ensure_upper_parent_dirs(cfg, res.clean_vpath);
            char tmp[512];
            snprintf(tmp, sizeof(tmp), "%s", res.clean_vpath);
            char *sl = strrchr(tmp, '/');
            if (sl && sl[1] != '\0') {
              const char *name = sl + 1;
              *sl = '\0';
              const char *parent = tmp[0] ? tmp : "/";
              char wh[512];
              make_whiteout_path(cfg->upper_dir, parent, name, wh, sizeof(wh));
              int fd = open(wh, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
              if (fd >= 0) close(fd);
            }
          }
          redirect_to_emulated_getpid(pid, proc, 0);
          return;
        }

        char lo_check[512];
        const char *base_lo = cfg->lower_dir[0] ? cfg->lower_dir : cfg->root_dir;
        join_root_rel(base_lo, res.clean_vpath, lo_check, sizeof(lo_check));
        struct stat lst;
        int also_in_lower = (lstat(lo_check, &lst) == 0);

        if (also_in_lower) {
          if (res.in_upper) {
            unlink(res.upper_phys_path);
          }
          ensure_upper_parent_dirs(cfg, res.clean_vpath);
          char tmp[512];
          snprintf(tmp, sizeof(tmp), "%s", res.clean_vpath);
          char *sl = strrchr(tmp, '/');
          if (sl && sl[1] != '\0') {
            const char *name = sl + 1;
            *sl = '\0';
            const char *parent = tmp[0] ? tmp : "/";
            char wh[512];
            make_whiteout_path(cfg->upper_dir, parent, name, wh, sizeof(wh));
            int fd = open(wh, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
            if (fd >= 0) close(fd);
          }
          redirect_to_emulated_getpid(pid, proc, 0);
          return;
        }
      }
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.phys_path);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_renameat:
    case __NR_renameat2: {
      int old_dfd = (int)(long)regs->regs[0];
      int new_dfd = (int)(long)regs->regs[2];
      unsigned int rflags = (nr == __NR_renameat2) ? (unsigned int)regs->regs[4] : 0U;
      char old_raw[512], new_raw[512];
      if (ptrace_read_string(pid, regs->regs[1], old_raw, sizeof(old_raw)) != 0 ||
          ptrace_read_string(pid, regs->regs[3], new_raw, sizeof(new_raw)) != 0) {
        return;
      }
      VfsResolution old_res, new_res;
      if (resolve_child_path(cfg, proc, pid, old_dfd, old_raw, 0, &old_res) != 0 || !old_res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(old_res.err_no ? old_res.err_no : ENOENT));
        return;
      }
      if (resolve_child_path(cfg, proc, pid, new_dfd, new_raw, 0, &new_res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(new_res.err_no ? new_res.err_no : ENOENT));
        return;
      }
      if (old_res.is_host && new_res.is_host) break;
      if ((rflags & RENAME_NOREPLACE) && new_res.exists) {
        redirect_to_emulated_getpid(pid, proc, -EEXIST);
        return;
      }
      if (!old_res.is_host && !new_res.is_host &&
          strcmp(old_res.clean_vpath, new_res.clean_vpath) == 0) {
        redirect_to_emulated_getpid(pid, proc, 0);
        return;
      }
      if (!(rflags & RENAME_EXCHANGE) && new_res.exists) {
        if (!old_res.is_dir && new_res.is_dir) {
          redirect_to_emulated_getpid(pid, proc, -EISDIR);
          return;
        }
        if (old_res.is_dir && !new_res.is_dir) {
          redirect_to_emulated_getpid(pid, proc, -ENOTDIR);
          return;
        }
      }

      if (cfg->has_cow && !old_res.is_host) {
        const char *base_lo = cfg->lower_dir[0] ? cfg->lower_dir : cfg->root_dir;
        char old_lo[512];
        join_root_rel(base_lo, old_res.clean_vpath, old_lo, sizeof(old_lo));
        struct stat old_lst;
        int old_also_in_lower = (!old_res.lower_blocked && lstat(old_lo, &old_lst) == 0);

        if (old_res.in_lower || old_also_in_lower) {
          ensure_upper_parent_dirs(cfg, old_res.clean_vpath);
          if (old_res.in_lower) {
            if (old_res.is_dir) {
              copy_up_tree_recursive(old_res.phys_path, old_res.upper_phys_path);
            } else {
              copy_up_single(cfg, &old_res);
            }
          } else if (old_res.is_dir && S_ISDIR(old_lst.st_mode)) {
            copy_up_merged_dir(old_lo, old_res.upper_phys_path);
          }
          // Create whiteout at old location in upper so lower doesn't reappear
          char tmp[512];
          snprintf(tmp, sizeof(tmp), "%s", old_res.clean_vpath);
          char *sl = strrchr(tmp, '/');
          if (sl && sl[1] != '\0') {
            const char *name = sl + 1;
            *sl = '\0';
            char wh[512];
            make_whiteout_path(cfg->upper_dir, tmp[0] ? tmp : "/", name, wh, sizeof(wh));
            int fd = open(wh, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
            if (fd >= 0) close(fd);
          }
        }
        if (old_res.is_dir) {
          char new_lo[512];
          join_root_rel(base_lo, new_res.clean_vpath, new_lo, sizeof(new_lo));
          struct stat new_lst;
          if (!new_res.lower_blocked && lstat(new_lo, &new_lst) == 0 && S_ISDIR(new_lst.st_mode)) {
            snprintf(proc->pending_opaque_dir, sizeof(proc->pending_opaque_dir), "%s",
                     new_res.upper_phys_path);
          }
        }
      }
      if ((rflags & RENAME_EXCHANGE) && new_res.exists && !new_res.is_host && new_res.in_lower &&
          cfg->has_cow) {
        ensure_upper_parent_dirs(cfg, new_res.clean_vpath);
        if (new_res.is_dir) {
          copy_up_tree_recursive(new_res.phys_path, new_res.upper_phys_path);
        } else {
          copy_up_single(cfg, &new_res);
        }
      }
      if (!new_res.is_host) {
        ensure_upper_parent_dirs(cfg, new_res.clean_vpath);
        clear_whiteout_for_vpath(cfg, new_res.clean_vpath);
      }
      const char *old_target_path = old_res.is_host ? old_res.phys_path : old_res.upper_phys_path;
      const char *new_target_path = new_res.is_host ? new_res.phys_path : new_res.upper_phys_path;
      uintptr_t sc1 = write_scratch_str(pid, regs->sp, 768, old_target_path);
      uintptr_t sc2 = write_scratch_str(pid, regs->sp, 1536, new_target_path);
      if (sc1 && sc2) {
        save_and_rewrite_path_arg(proc, regs, 1, 0, sc1);
        save_and_rewrite_path_arg(proc, regs, 3, 2, sc2);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_symlinkat: {
      int new_dfd = (int)(long)regs->regs[1];
      char link_raw[512];
      if (ptrace_read_string(pid, regs->regs[2], link_raw, sizeof(link_raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, new_dfd, link_raw, 0, &res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (res.is_host) break;
      if (res.exists) {
        redirect_to_emulated_getpid(pid, proc, -EEXIST);
        return;
      }
      ensure_upper_parent_dirs(cfg, res.clean_vpath);
      clear_whiteout_for_vpath(cfg, res.clean_vpath);
      uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
      if (sc) {
        save_and_rewrite_path_arg(proc, regs, 2, 1, sc);
        regs_dirty = 1;
      }
      break;
    }

    case __NR_linkat: {
      int old_dfd = (int)(long)regs->regs[0];
      int new_dfd = (int)(long)regs->regs[2];
      int flags = (int)(long)regs->regs[4];
      char old_raw[512], new_raw[512];
      if (ptrace_read_string(pid, regs->regs[1], old_raw, sizeof(old_raw)) != 0 ||
          ptrace_read_string(pid, regs->regs[3], new_raw, sizeof(new_raw)) != 0) {
        return;
      }
      VfsResolution old_res, new_res;
      if ((flags & AT_EMPTY_PATH) && old_raw[0] == '\0') {
        char proc_fd[64];
        snprintf(proc_fd, sizeof(proc_fd), "/proc/%d/fd/%d", (int)pid, old_dfd);
        char fd_phys[512];
        ssize_t flen = readlink(proc_fd, fd_phys, sizeof(fd_phys) - 1);
        if (flen < 0) {
          redirect_to_emulated_getpid(pid, proc, -ENOENT);
          return;
        }
        fd_phys[flen] = '\0';
        char vpath[512];
        if (phys_to_virtual(cfg, fd_phys, vpath, sizeof(vpath))) {
          if (resolve_virtual_cow(cfg, vpath, 1, &old_res) != 0 || !old_res.exists) {
            redirect_to_emulated_getpid(pid, proc, -(old_res.err_no ? old_res.err_no : ENOENT));
            return;
          }
        } else {
          memset(&old_res, 0, sizeof(old_res));
          old_res.is_host = 1;
          old_res.exists = 1;
          snprintf(old_res.phys_path, sizeof(old_res.phys_path), "%s", fd_phys);
        }
      } else if (resolve_child_path(cfg, proc, pid, old_dfd, old_raw,
                                    (flags & AT_SYMLINK_FOLLOW) ? 1 : 0, &old_res) != 0 ||
                 !old_res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(old_res.err_no ? old_res.err_no : ENOENT));
        return;
      }
      if (resolve_child_path(cfg, proc, pid, new_dfd, new_raw, 0, &new_res) != 0) {
        redirect_to_emulated_getpid(pid, proc, -(new_res.err_no ? new_res.err_no : ENOENT));
        return;
      }
      if (old_res.is_host && new_res.is_host) break;
      if (new_res.exists) {
        redirect_to_emulated_getpid(pid, proc, -EEXIST);
        return;
      }
      if (old_res.is_dir) {
        redirect_to_emulated_getpid(pid, proc, -EPERM);
        return;
      }
      if (!old_res.is_host && old_res.in_lower && cfg->has_cow) {
        if (copy_up_single(cfg, &old_res) != 0) {
          redirect_to_emulated_getpid(pid, proc, -EIO);
          return;
        }
      }
      if (!new_res.is_host) {
        ensure_upper_parent_dirs(cfg, new_res.clean_vpath);
        clear_whiteout_for_vpath(cfg, new_res.clean_vpath);
      }
      const char *old_target_path = old_res.is_host ? old_res.phys_path : old_res.upper_phys_path;
      const char *new_target_path = new_res.is_host ? new_res.phys_path : new_res.upper_phys_path;

      // Execute hardlink in supervisor; on Android SELinux hardlink block (EACCES/EPERM/EXDEV),
      // transparently materialize a symlink or file copy preserving st_mode so apk/tar/dpkg succeed.
      if (linkat(AT_FDCWD, old_target_path, AT_FDCWD, new_target_path, 0) == 0) {
        redirect_to_emulated_getpid(pid, proc, 0);
        return;
      }
      int link_err = errno;
      if (link_err == EACCES || link_err == EPERM || link_err == EXDEV) {
        struct stat st;
        if (lstat(old_target_path, &st) == 0) {
          if (S_ISDIR(st.st_mode)) {
            redirect_to_emulated_getpid(pid, proc, -EPERM);
            return;
          }
          if (S_ISLNK(st.st_mode)) {
            char sym_tgt[512];
            ssize_t slen = readlink(old_target_path, sym_tgt, sizeof(sym_tgt) - 1);
            if (slen >= 0) {
              sym_tgt[slen] = '\0';
              if (symlink(sym_tgt, new_target_path) == 0) {
                redirect_to_emulated_getpid(pid, proc, 0);
                return;
              }
              link_err = errno;
            }
          } else {
            if (copy_file_contents(old_target_path, new_target_path, st.st_mode) == 0) {
              redirect_to_emulated_getpid(pid, proc, 0);
              return;
            }
            link_err = errno ? errno : EIO;
          }
        }
      }
      redirect_to_emulated_getpid(pid, proc, -link_err);
      return;
    }

    case __NR_chdir:
    case __NR_statfs: {
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[0], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, AT_FDCWD, raw, 1, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.is_host) {
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.phys_path);
        if (sc) {
          regs->regs[0] = (unsigned long long)sc; // x0 is return value so no restore needed
          regs_dirty = 1;
        }
      }
      break;
    }

    case __NR_truncate: {
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[0], raw, sizeof(raw)) != 0) return;
      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, AT_FDCWD, raw, 1, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.is_host) {
        if (res.in_lower && cfg->has_cow) copy_up_single(cfg, &res);
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
        if (sc) {
          regs->regs[0] = (unsigned long long)sc;
          regs_dirty = 1;
        }
      }
      break;
    }

    case __NR_utimensat:
    case __NR_fchmodat:
    case __NR_fchmodat2: {
      if (regs->regs[1] == 0) return; // futimens(dirfd, times)
      int dirfd = (int)(long)regs->regs[0];
      int flags = (nr == __NR_utimensat) ? (int)(long)regs->regs[3]
                  : (nr == __NR_fchmodat2) ? (int)(long)regs->regs[3] : 0;
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) return;
      if ((flags & AT_EMPTY_PATH) && raw[0] == '\0') return;
      VfsResolution res;
      int follow = (flags & AT_SYMLINK_NOFOLLOW) ? 0 : 1;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, follow, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      if (!res.is_host) {
        if (res.in_lower && cfg->has_cow) copy_up_single(cfg, &res);
        uintptr_t sc = write_scratch_str(pid, regs->sp, 768, res.upper_phys_path);
        if (sc) {
          save_and_rewrite_path_arg(proc, regs, 1, 0, sc);
          regs_dirty = 1;
        }
      }
      break;
    }

    case __NR_fchown: {
      if (cfg->fake_root) {
        redirect_to_emulated_getpid(pid, proc, 0);
        return;
      }
      break;
    }

    case __NR_fchownat: {
      if (!cfg->fake_root) break;
      int dirfd = (int)(long)regs->regs[0];
      int flags = (int)(long)regs->regs[4];
      char raw[512];
      if (ptrace_read_string(pid, regs->regs[1], raw, sizeof(raw)) != 0) {
        redirect_to_emulated_getpid(pid, proc, -EFAULT);
        return;
      }
      if ((flags & AT_EMPTY_PATH) && raw[0] == '\0') {
        redirect_to_emulated_getpid(pid, proc, 0);
        return;
      }
      VfsResolution res;
      int follow = (flags & AT_SYMLINK_NOFOLLOW) ? 0 : 1;
      if (resolve_child_path(cfg, proc, pid, dirfd, raw, follow, &res) != 0 || !res.exists) {
        redirect_to_emulated_getpid(pid, proc, -(res.err_no ? res.err_no : ENOENT));
        return;
      }
      redirect_to_emulated_getpid(pid, proc, 0);
      return;
    }

    case __NR_bind:
    case __NR_connect: {
      uintptr_t addr_ptr = (uintptr_t)regs->regs[1];
      socklen_t addrlen = (socklen_t)regs->regs[2];
      if (addr_ptr == 0 || addrlen < sizeof(sa_family_t) + 2 || addrlen > sizeof(struct sockaddr_un) + 16) {
        break;
      }
      struct sockaddr_un sun;
      memset(&sun, 0, sizeof(sun));
      size_t to_read = addrlen < sizeof(sun) ? (size_t)addrlen : sizeof(sun);
      if (ptrace_read_bytes(pid, addr_ptr, &sun, to_read) != 0) break;
      if (sun.sun_family != AF_UNIX || sun.sun_path[0] != '/') {
        break; // Passthrough AF_INET, AF_INET6, or Linux abstract @sockets
      }
      char raw_sock[sizeof(sun.sun_path) + 1];
      size_t path_max = to_read > offsetof(struct sockaddr_un, sun_path)
                        ? to_read - offsetof(struct sockaddr_un, sun_path) : 0;
      if (path_max == 0) break;
      memcpy(raw_sock, sun.sun_path, path_max);
      raw_sock[path_max] = '\0';
      if (raw_sock[0] != '/') break;

      VfsResolution res;
      if (resolve_child_path(cfg, proc, pid, AT_FDCWD, raw_sock, 0, &res) != 0) break;
      if (res.is_host) break;

      const char *base_phys = (nr == __NR_bind)
                              ? res.upper_phys_path
                              : (res.exists ? res.phys_path : res.upper_phys_path);
      char final_phys[sizeof(sun.sun_path)];
      if (strlen(base_phys) < sizeof(sun.sun_path) - 1) {
        snprintf(final_phys, sizeof(final_phys), "%s", base_phys);
        if (nr == __NR_bind) ensure_upper_parent_dirs(cfg, res.clean_vpath);
      } else if (resolve_hashed_unix_sock(cfg, res.clean_vpath, final_phys, sizeof(final_phys))) {
        mkdir_p_mode(cfg->sock_dir, 0755);
      } else {
        break;
      }

      struct sockaddr_un out_sun;
      memset(&out_sun, 0, sizeof(out_sun));
      out_sun.sun_family = AF_UNIX;
      snprintf(out_sun.sun_path, sizeof(out_sun.sun_path), "%s", final_phys);
      socklen_t out_len = (socklen_t)(offsetof(struct sockaddr_un, sun_path) + strlen(out_sun.sun_path) + 1);
      uintptr_t sc_addr = (regs->sp - 768) & ~(uintptr_t)0xF;
      if (ptrace_write_bytes(pid, sc_addr, &out_sun, out_len) == 0) {
        proc->saved_regs[1] = regs->regs[1];
        proc->saved_regs[2] = regs->regs[2];
        proc->restore_mask |= (1U << 1) | (1U << 2);
        regs->regs[1] = (unsigned long long)sc_addr;
        regs->regs[2] = (unsigned long long)out_len;
        regs_dirty = 1;
      }
      break;
    }

    default:
      break;
  }

  if (regs_dirty) {
    struct iovec reg_iov = {regs, sizeof(*regs)};
    ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &reg_iov);
  }
}

static void handle_guest_syscall_exit(const KexecSupervisorConfig *cfg, TracedProc *proc,
                                      pid_t pid, struct user_pt_regs *regs) {
  int dirty = 0;

  if (proc->restore_mask != 0) {
    for (int i = 1; i <= 4; i++) {
      if (proc->restore_mask & (1U << i)) {
        regs->regs[i] = proc->saved_regs[i];
        dirty = 1;
      }
    }
    proc->restore_mask = 0;
  }

  if (proc->has_emulated_ret) {
    regs->regs[0] = (unsigned long long)proc->emulated_ret;
    proc->has_emulated_ret = 0;
    dirty = 1;
  } else if (proc->in_guest) {
    unsigned long long nr = proc->active_syscall_nr;
    if (cfg->fake_root &&
        (nr == __NR_getuid || nr == __NR_geteuid || nr == __NR_getgid || nr == __NR_getegid)) {
      regs->regs[0] = 0;
      dirty = 1;
    } else if (nr == __NR_getcwd && (long long)regs->regs[0] > 0 && proc->getcwd_buf != 0) {
      char phys[512];
      if (ptrace_read_string(pid, (uintptr_t)proc->getcwd_buf, phys, sizeof(phys)) == 0) {
        char vpath[512];
        if (phys_to_virtual(cfg, phys, vpath, sizeof(vpath))) {
          apply_chroot_to_vpath(proc, vpath, sizeof(vpath));
          size_t vlen = strlen(vpath) + 1;
          if (vlen <= (size_t)proc->getcwd_size) {
            if (ptrace_write_bytes(pid, (uintptr_t)proc->getcwd_buf, vpath, vlen) == 0) {
              regs->regs[0] = (unsigned long long)vlen;
              dirty = 1;
            }
          }
        }
      }
      proc->getcwd_buf = 0;
      proc->getcwd_size = 0;
    } else if ((nr == __NR_mkdirat || nr == __NR_renameat || nr == __NR_renameat2) &&
               (long long)regs->regs[0] == 0 && proc->pending_opaque_dir[0] != '\0') {
      char opq[512];
      snprintf(opq, sizeof(opq), "%s/%s", proc->pending_opaque_dir, KEXEC_OPAQUE_MARKER);
      int fd = open(opq, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0644);
      if (fd >= 0) close(fd);
    } else if (cfg->fake_root && (long long)regs->regs[0] == 0 && proc->stat_buf != 0 &&
               (nr == __NR_newfstatat || nr == __NR_statx
#ifdef __NR_fstat
                || nr == __NR_fstat
#endif
               )) {
      size_t uid_off = (nr == __NR_statx) ? offsetof(struct statx, stx_uid)
                                          : offsetof(struct stat, st_uid);
      uint32_t ug[2] = {0, 0};
      if (ptrace_read_bytes(pid, (uintptr_t)proc->stat_buf + uid_off, ug, sizeof(ug)) == 0) {
        int changed = 0;
        if (ug[0] == (uint32_t)cfg->host_uid) {
          ug[0] = 0;
          changed = 1;
        }
        if (ug[1] == (uint32_t)cfg->host_gid) {
          ug[1] = 0;
          changed = 1;
        }
        if (changed) {
          ptrace_write_bytes(pid, (uintptr_t)proc->stat_buf + uid_off, ug, sizeof(ug));
        }
      }
    } else if (cfg->fake_root && (long long)regs->regs[0] == 0 &&
               (nr == __NR_getresuid || nr == __NR_getresgid)) {
      _Static_assert(sizeof(uid_t) == 4 && sizeof(gid_t) == 4, "uid_t/gid_t must be 32-bit");
      uint32_t zero_id = 0;
      for (int i = 0; i < 3; i++) {
        if (proc->uid_ptrs[i] != 0) {
          ptrace_write_bytes(pid, (uintptr_t)proc->uid_ptrs[i], &zero_id, sizeof(zero_id));
        }
      }
    } else if (nr == __NR_uname && (long long)regs->regs[0] == 0 && proc->uname_buf != 0) {
      char node[65];
      memset(node, 0, sizeof(node));
      resolve_virtual_hostname(cfg, node, sizeof(node));
      ptrace_write_bytes(pid, (uintptr_t)proc->uname_buf + offsetof(struct utsname, nodename),
                         node, sizeof(node));
    }
  }
  proc->stat_buf = 0;
  proc->uname_buf = 0;
  proc->uid_ptrs[0] = 0;
  proc->uid_ptrs[1] = 0;
  proc->uid_ptrs[2] = 0;
  proc->pending_opaque_dir[0] = '\0';

  if (dirty) {
    struct iovec reg_iov = {regs, sizeof(*regs)};
    ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &reg_iov);
  }
}

int kexec_resolve_cow_host_path(const char *lower, const char *upper, const char *root,
                                const char *virtual_path, char *out_phys, size_t out_sz) {
  if (!virtual_path || virtual_path[0] == '\0' || !out_phys || out_sz == 0) return -1;
  KexecSupervisorConfig cfg;
  memset(&cfg, 0, sizeof(cfg));
  if (lower && lower[0]) snprintf(cfg.lower_dir, sizeof(cfg.lower_dir), "%s", lower);
  if (upper && upper[0]) snprintf(cfg.upper_dir, sizeof(cfg.upper_dir), "%s", upper);
  if (root && root[0]) snprintf(cfg.root_dir, sizeof(cfg.root_dir), "%s", root);
  cfg.has_cow = (cfg.lower_dir[0] != '\0' && cfg.upper_dir[0] != '\0' &&
                 strcmp(cfg.lower_dir, cfg.upper_dir) != 0);
  cfg.has_vfs = (cfg.lower_dir[0] != '\0' || cfg.upper_dir[0] != '\0' || cfg.root_dir[0] != '\0');
  if (!cfg.has_vfs) return -1;

  VfsResolution res;
  if (resolve_virtual_cow(&cfg, virtual_path, 1, &res) == 0 && res.exists && !res.is_dir) {
    snprintf(out_phys, out_sz, "%s", res.phys_path);
    return 0;
  }
  return -1;
}

typedef struct {
  unsigned long long syscalls_total;
  unsigned long long seccomp_emulated;
  unsigned long long vfs_ops;
  unsigned long long exec_chains;
  unsigned long long last_nr;
  long long last_flush_ms;
  char last_exe[256];
} KexecXrayStats;

static long long xray_monotonic_ms(void) {
  struct timespec ts;
  if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) return 0;
  return (long long)ts.tv_sec * 1000LL + (long long)(ts.tv_nsec / 1000000LL);
}

static void xray_write_json_escaped(FILE *fp, const char *src) {
  for (size_t i = 0; src && src[i] != '\0'; i++) {
    unsigned char c = (unsigned char)src[i];
    if (c == '"' || c == '\\') {
      fputc('\\', fp);
      fputc((int)c, fp);
    } else if (c >= 0x20) {
      fputc((int)c, fp);
    }
  }
}

static void xray_flush_telemetry(const KexecSupervisorConfig *cfg, TracedProc *procs,
                                 KexecXrayStats *stats, int alive, int force) {
  if (!cfg || cfg->telemetry_path[0] == '\0' || !stats) return;
  long long now = xray_monotonic_ms();
  if (!force && (now - stats->last_flush_ms) < 200) return;
  stats->last_flush_ms = now;

  int active_procs = 0;
  for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) {
    if (procs[i].active) active_procs++;
  }

  char tmp_path[528];
  snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", cfg->telemetry_path);
  FILE *fp = fopen(tmp_path, "w");
  if (!fp) return;
  fprintf(fp,
          "{\"syscalls\":%llu,\"seccomp\":%llu,\"vfs\":%llu,\"execs\":%llu,"
          "\"procs\":%d,\"lastNr\":%llu,\"alive\":%d,\"exe\":\"",
          stats->syscalls_total, stats->seccomp_emulated, stats->vfs_ops,
          stats->exec_chains, active_procs, stats->last_nr, alive);
  xray_write_json_escaped(fp, stats->last_exe);
  fprintf(fp, "\"}");
  fclose(fp);
  rename(tmp_path, cfg->telemetry_path);
}

int kexec_run_ptrace_supervisor(pid_t main_child, const KexecSupervisorConfig *in_cfg) {
  KexecSupervisorConfig runtime_cfg = *in_cfg;
  if (runtime_cfg.virtual_hostname[0] == '\0') {
    resolve_virtual_hostname(&runtime_cfg, runtime_cfg.virtual_hostname,
                             sizeof(runtime_cfg.virtual_hostname));
  }
  const KexecSupervisorConfig *cfg = &runtime_cfg;

  int status = 0;
  if (waitpid(main_child, &status, 0) < 0) {
    if (cfg->trace_errors) {
      fprintf(stderr, "KEXEC_PTRACE waitpid init falló: %s\n", strerror(errno));
    }
    return 127;
  }

  long opts = PTRACE_O_TRACESYSGOOD | PTRACE_O_TRACEFORK | PTRACE_O_TRACEVFORK |
              PTRACE_O_TRACECLONE | PTRACE_O_TRACEEXEC | PTRACE_O_EXITKILL;
  if (ptrace(PTRACE_SETOPTIONS, main_child, 0, (void *)opts) != 0 && cfg->trace_errors) {
    fprintf(stderr, "KEXEC_PTRACE SETOPTIONS falló: %s\n", strerror(errno));
  }

  TracedProc *procs = (TracedProc *)calloc(KEXEC_MAX_TRACED_PROCS, sizeof(TracedProc));
  if (!procs) return 127;

  TracedProc *main_proc = find_or_add_proc(procs, main_child);
  if (main_proc) {
    snprintf(main_proc->virtual_exe, sizeof(main_proc->virtual_exe), "%s",
             cfg->initial_virtual_exe);
  }

  KexecXrayStats xray;
  memset(&xray, 0, sizeof(xray));
  snprintf(xray.last_exe, sizeof(xray.last_exe), "%s", cfg->initial_virtual_exe);
  xray_flush_telemetry(cfg, procs, &xray, 1, 1);

  ptrace(PTRACE_SYSCALL, main_child, 0, 0);

  while (1) {
    pid_t pid = waitpid(-1, &status, __WALL);
    if (pid < 0) {
      if (errno == EINTR) continue;
      break;
    }

    TracedProc *proc = find_or_add_proc(procs, pid);

    if (WIFEXITED(status)) {
      int code = WEXITSTATUS(status);
      if (pid == main_child) {
        if (cfg->trace_errors && code != 0 && proc) {
          fprintf(stderr, "KEXEC_PTRACE_EXIT code=%d\n", code);
          dump_syscall_ring(cfg, proc->ring, proc->seq);
        }
        xray_flush_telemetry(cfg, procs, &xray, 0, 1);
        for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) clear_proc_dir_cache(&procs[i]);
        free(procs);
        return code;
      }
      if (proc) {
        clear_proc_dir_cache(proc);
        proc->active = 0;
      }
      continue;
    }

    if (WIFSIGNALED(status)) {
      int sig = WTERMSIG(status);
      if (pid == main_child) {
        if (cfg->trace_errors && proc) {
          fprintf(stderr, "KEXEC_PTRACE_KILLED sig=%d(%s)\n", sig, strsignal(sig));
          dump_syscall_ring(cfg, proc->ring, proc->seq);
        }
        xray_flush_telemetry(cfg, procs, &xray, 0, 1);
        for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) clear_proc_dir_cache(&procs[i]);
        free(procs);
        return 128 + sig;
      }
      if (proc) {
        clear_proc_dir_cache(proc);
        proc->active = 0;
      }
      continue;
    }

    if (WIFSTOPPED(status)) {
      int stopsig = WSTOPSIG(status);
      int event = (status >> 16) & 0xFF;
      int sig_to_deliver = 0;

      if (stopsig == (SIGTRAP | 0x80)) {
        if (proc && !proc->in_syscall) {
          struct user_pt_regs regs;
          struct iovec iov = {&regs, sizeof(regs)};
          if (ptrace(PTRACE_GETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
            proc->cur_idx = proc->seq % KEXEC_TRACE_RING_CAP;
            proc->ring[proc->cur_idx].seq = proc->seq;
            proc->ring[proc->cur_idx].nr = regs.regs[8];
            proc->ring[proc->cur_idx].pc = regs.pc;
            proc->ring[proc->cur_idx].x0 = regs.regs[0];
            proc->ring[proc->cur_idx].x1 = regs.regs[1];
            proc->ring[proc->cur_idx].ret = 0;
            proc->ring[proc->cur_idx].completed = 0;
            proc->seq++;
            proc->in_syscall = 1;
            proc->active_syscall_nr = regs.regs[8];
            proc->restore_mask = 0;

            long long emu_ret = 0;
            xray.syscalls_total++;
            xray.last_nr = regs.regs[8];
            if (proc->virtual_exe[0] != '\0') {
              snprintf(xray.last_exe, sizeof(xray.last_exe), "%s", proc->virtual_exe);
            }
            if (should_emulate_seccomp_syscall(regs.regs[8], &regs, &emu_ret, &runtime_cfg, pid,
                                               proc)) {
              xray.seccomp_emulated++;
              redirect_to_emulated_getpid(pid, proc, emu_ret);
            } else {
              if (proc->in_guest && runtime_cfg.has_vfs) {
                xray.vfs_ops++;
                if (regs.regs[8] == __NR_execve || regs.regs[8] == __NR_execveat) {
                  xray.exec_chains++;
                }
              }
              handle_guest_syscall_entry(&runtime_cfg, procs, proc, pid, &regs);
            }
            if (cfg->telemetry_path[0] != '\0' && (xray.syscalls_total & 63ULL) == 0ULL) {
              xray_flush_telemetry(cfg, procs, &xray, 1, 0);
            }
          }
        } else if (proc) {
          unsigned long long exit_nr = proc->active_syscall_nr;
          int is_fake_uid_exit =
              (cfg->fake_root && proc->in_guest &&
               (exit_nr == __NR_getuid || exit_nr == __NR_geteuid ||
                exit_nr == __NR_getgid || exit_nr == __NR_getegid));
          int needs_exit_regs =
              cfg->trace_errors || proc->restore_mask != 0 || proc->has_emulated_ret ||
              is_fake_uid_exit || proc->getcwd_buf != 0 || proc->uname_buf != 0 ||
              (proc->stat_buf != 0 && cfg->fake_root) ||
              proc->uid_ptrs[0] != 0 || proc->uid_ptrs[1] != 0 || proc->uid_ptrs[2] != 0 ||
              proc->pending_opaque_dir[0] != '\0';
          if (needs_exit_regs) {
            struct user_pt_regs regs;
            struct iovec iov = {&regs, sizeof(regs)};
            if (ptrace(PTRACE_GETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
              handle_guest_syscall_exit(&runtime_cfg, proc, pid, &regs);
              proc->ring[proc->cur_idx].ret = (long long)regs.regs[0];
            }
          } else {
            proc->stat_buf = 0;
            proc->uname_buf = 0;
            proc->uid_ptrs[0] = 0;
            proc->uid_ptrs[1] = 0;
            proc->uid_ptrs[2] = 0;
            proc->pending_opaque_dir[0] = '\0';
          }
          proc->ring[proc->cur_idx].completed = 1;
          proc->in_syscall = 0;
        }
      } else if (stopsig == SIGTRAP && event != 0) {
        if (event == PTRACE_EVENT_FORK || event == PTRACE_EVENT_VFORK ||
            event == PTRACE_EVENT_CLONE) {
          unsigned long child_id = 0;
          if (ptrace(PTRACE_GETEVENTMSG, pid, 0, &child_id) == 0 && child_id > 0) {
            TracedProc *child_proc = find_or_add_proc(procs, (pid_t)child_id);
            if (child_proc && proc) {
              child_proc->in_guest = proc->in_guest;
              snprintf(child_proc->virtual_exe, sizeof(child_proc->virtual_exe), "%s",
                       proc->virtual_exe);
              snprintf(child_proc->virtual_chroot, sizeof(child_proc->virtual_chroot), "%s",
                       proc->virtual_chroot);
              if (event == PTRACE_EVENT_CLONE) {
                pid_t ctgid = 0, cppid = 0;
                read_proc_ids((pid_t)child_id, &ctgid, &cppid);
                child_proc->tgid = (ctgid > 0) ? ctgid : (pid_t)child_id;
              } else {
                child_proc->tgid = (pid_t)child_id;
              }
            }
          }
        } else if (event == PTRACE_EVENT_EXEC && proc) {
          xray.exec_chains++;
          clear_proc_dir_cache(proc);
          proc->tgid = proc->pid;
          proc->in_guest = 0;
          proc->restore_mask = 0;
          proc->has_emulated_ret = 0;
          if (proc->pending_virtual_exe[0] != '\0') {
            snprintf(proc->virtual_exe, sizeof(proc->virtual_exe), "%s",
                     proc->pending_virtual_exe);
            proc->pending_virtual_exe[0] = '\0';
            snprintf(xray.last_exe, sizeof(xray.last_exe), "%s", proc->virtual_exe);
          }
          xray_flush_telemetry(cfg, procs, &xray, 1, 0);
        }
        sig_to_deliver = 0;
      } else if (stopsig == SIGSTOP && proc && proc->seq == 0) {
        if (!proc->in_guest) {
          pid_t ctgid = 0, cppid = 0;
          read_proc_ids(pid, &ctgid, &cppid);
          if (ctgid > 0) proc->tgid = ctgid;
          TracedProc *parent = find_active_proc(procs, ctgid);
          if (!parent || parent == proc) parent = find_active_proc(procs, cppid);
          if (parent && parent != proc) {
            proc->in_guest = parent->in_guest;
            snprintf(proc->virtual_exe, sizeof(proc->virtual_exe), "%s", parent->virtual_exe);
            snprintf(proc->virtual_chroot, sizeof(proc->virtual_chroot), "%s",
                     parent->virtual_chroot);
          }
        }
        sig_to_deliver = 0;
      } else if (stopsig == SIGSYS) {
        xray.seccomp_emulated++;
        struct user_pt_regs regs;
        memset(&regs, 0, sizeof(regs));
        struct iovec iov = {&regs, sizeof(regs)};
        if (ptrace(PTRACE_GETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
          if (cfg->trace_errors) {
            unsigned long long pc_off = 0;
            const char *pc_reg = where_pc(cfg, regs.pc, &pc_off);
            fprintf(stderr, "KEXEC_SIGSYS_RECOVER pid=%d x8=%llu pc=%s+0x%llx\n",
                    (int)pid, regs.regs[8], pc_reg, pc_off);
          }
          regs.regs[0] = (unsigned long long)(-ENOSYS);
          ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov);
        }
        if (proc) proc->in_syscall = 0;
        sig_to_deliver = 0;
      } else {
        if (cfg->trace_errors && (stopsig == SIGSEGV || stopsig == SIGILL ||
                                   stopsig == SIGBUS || stopsig == SIGABRT)) {
          struct user_pt_regs regs;
          memset(&regs, 0, sizeof(regs));
          struct iovec iov = {&regs, sizeof(regs)};
          unsigned long long pc = 0, sp_reg = 0, lr_reg = 0, x8 = 0;
          if (ptrace(PTRACE_GETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
            pc = regs.pc;
            sp_reg = regs.sp;
            lr_reg = regs.regs[30];
            x8 = regs.regs[8];
          }
          unsigned long long pc_off = 0;
          const char *pc_reg = where_pc(cfg, pc, &pc_off);
          fprintf(stderr,
                  "KEXEC_PTRACE_STOP pid=%d sig=%d(%s) pc=%s+0x%llx sp=0x%llx x8=%llu lr=0x%llx\n",
                  (int)pid, stopsig, strsignal(stopsig), pc_reg, pc_off, sp_reg, x8, lr_reg);
          if (proc) dump_syscall_ring(cfg, proc->ring, proc->seq);
        }
        sig_to_deliver = stopsig;
      }

      ptrace(PTRACE_SYSCALL, pid, 0, (void *)(uintptr_t)sig_to_deliver);
    }
  }

  for (int i = 0; i < KEXEC_MAX_TRACED_PROCS; i++) clear_proc_dir_cache(&procs[i]);
  free(procs);
  return 127;
}

#endif // __aarch64__
