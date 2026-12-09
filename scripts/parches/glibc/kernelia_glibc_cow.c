/*
 * kernelia_glibc_cow.c — Interposición en proceso (libkpatch_glibc.so) y motor COW para glibc AArch64.
 *
 * Compilar en host Linux con toolchain GNU (NUNCA contra Android NDK/Bionic):
 *   aarch64-linux-gnu-gcc -shared -fPIC -O2 -D_GNU_SOURCE \
 *     scripts/parches/glibc/kernelia_glibc_cow.c -ldl -o libkpatch_glibc.so
 *
 * Variables de entorno del cartucho Kernelia:
 *   KERNELIA_ROOT       Raíz única (modo base)
 *   KERNELIA_LOWER      Capa lower de solo lectura
 *   KERNELIA_UPPER      Capa upper escribible
 *   KERNELIA_FAKE_ROOT  "1" para emular uid/euid/gid/egid = 0 y chown seguro
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#ifndef AT_FDCWD
#define AT_FDCWD -100
#endif
#ifndef AT_REMOVEDIR
#define AT_REMOVEDIR 0x200
#endif
#ifndef AT_SYMLINK_NOFOLLOW
#define AT_SYMLINK_NOFOLLOW 0x100
#endif

static int (*real_open)(const char *, int, ...) = NULL;
static int (*real_open64)(const char *, int, ...) = NULL;
static int (*real_openat)(int, const char *, int, ...) = NULL;
static int (*real_openat64)(int, const char *, int, ...) = NULL;
static int (*real_access)(const char *, int) = NULL;
static int (*real_faccessat)(int, const char *, int, int) = NULL;
static int (*real_stat)(const char *, struct stat *) = NULL;
static int (*real_lstat)(const char *, struct stat *) = NULL;
static int (*real_fstatat)(int, const char *, struct stat *, int) = NULL;
static ssize_t (*real_readlink)(const char *, char *, size_t) = NULL;
static ssize_t (*real_readlinkat)(int, const char *, char *, size_t) = NULL;
static int (*real_mkdir)(const char *, mode_t) = NULL;
static int (*real_mkdirat)(int, const char *, mode_t) = NULL;
static int (*real_unlink)(const char *) = NULL;
static int (*real_unlinkat)(int, const char *, int) = NULL;
static int (*real_rmdir)(const char *) = NULL;
static int (*real_rename)(const char *, const char *) = NULL;
static int (*real_renameat)(int, const char *, int, const char *) = NULL;
static int (*real_symlink)(const char *, const char *) = NULL;
static int (*real_symlinkat)(const char *, int, const char *) = NULL;
static int (*real_chmod)(const char *, mode_t) = NULL;
static int (*real_fchmodat)(int, const char *, mode_t, int) = NULL;
static int (*real_chown)(const char *, uid_t, gid_t) = NULL;
static int (*real_lchown)(const char *, uid_t, gid_t) = NULL;
static int (*real_fchownat)(int, const char *, uid_t, gid_t, int) = NULL;
static char *(*real_getcwd)(char *, size_t) = NULL;
static uid_t (*real_getuid)(void) = NULL;
static uid_t (*real_geteuid)(void) = NULL;
static gid_t (*real_getgid)(void) = NULL;
static gid_t (*real_getegid)(void) = NULL;

static void init_syms(void) {
  if (!real_open) real_open = dlsym(RTLD_NEXT, "open");
  if (!real_open64) real_open64 = dlsym(RTLD_NEXT, "open64");
  if (!real_openat) real_openat = dlsym(RTLD_NEXT, "openat");
  if (!real_openat64) real_openat64 = dlsym(RTLD_NEXT, "openat64");
  if (!real_access) real_access = dlsym(RTLD_NEXT, "access");
  if (!real_faccessat) real_faccessat = dlsym(RTLD_NEXT, "faccessat");
  if (!real_stat) real_stat = dlsym(RTLD_NEXT, "stat");
  if (!real_lstat) real_lstat = dlsym(RTLD_NEXT, "lstat");
  if (!real_fstatat) real_fstatat = dlsym(RTLD_NEXT, "fstatat");
  if (!real_readlink) real_readlink = dlsym(RTLD_NEXT, "readlink");
  if (!real_readlinkat) real_readlinkat = dlsym(RTLD_NEXT, "readlinkat");
  if (!real_mkdir) real_mkdir = dlsym(RTLD_NEXT, "mkdir");
  if (!real_mkdirat) real_mkdirat = dlsym(RTLD_NEXT, "mkdirat");
  if (!real_unlink) real_unlink = dlsym(RTLD_NEXT, "unlink");
  if (!real_unlinkat) real_unlinkat = dlsym(RTLD_NEXT, "unlinkat");
  if (!real_rmdir) real_rmdir = dlsym(RTLD_NEXT, "rmdir");
  if (!real_rename) real_rename = dlsym(RTLD_NEXT, "rename");
  if (!real_renameat) real_renameat = dlsym(RTLD_NEXT, "renameat");
  if (!real_symlink) real_symlink = dlsym(RTLD_NEXT, "symlink");
  if (!real_symlinkat) real_symlinkat = dlsym(RTLD_NEXT, "symlinkat");
  if (!real_chmod) real_chmod = dlsym(RTLD_NEXT, "chmod");
  if (!real_fchmodat) real_fchmodat = dlsym(RTLD_NEXT, "fchmodat");
  if (!real_chown) real_chown = dlsym(RTLD_NEXT, "chown");
  if (!real_lchown) real_lchown = dlsym(RTLD_NEXT, "lchown");
  if (!real_fchownat) real_fchownat = dlsym(RTLD_NEXT, "fchownat");
  if (!real_getcwd) real_getcwd = dlsym(RTLD_NEXT, "getcwd");
  if (!real_getuid) real_getuid = dlsym(RTLD_NEXT, "getuid");
  if (!real_geteuid) real_geteuid = dlsym(RTLD_NEXT, "geteuid");
  if (!real_getgid) real_getgid = dlsym(RTLD_NEXT, "getgid");
  if (!real_getegid) real_getegid = dlsym(RTLD_NEXT, "getegid");
}

static int is_fake_root(void) {
  const char *v = getenv("KERNELIA_FAKE_ROOT");
  return (v != NULL && strcmp(v, "1") == 0);
}

static int should_passthrough_host(const char *path) {
  if (!path || path[0] != '/') return 1;
  static const char *const kHostPrefixes[] = {
    "/dev/", "/proc/", "/sys/", "/system/", "/apex/", "/vendor/", "/linkerconfig/", "/data/", NULL
  };
  for (int i = 0; kHostPrefixes[i] != NULL; i++) {
    if (strncmp(path, kHostPrefixes[i], strlen(kHostPrefixes[i])) == 0) return 1;
  }
  return 0;
}

static int lstat_raw(const char *phys, struct stat *st) {
  init_syms();
  struct stat tmp;
  if (!real_fstatat) return -1;
  return real_fstatat(AT_FDCWD, phys, st ? st : &tmp, AT_SYMLINK_NOFOLLOW);
}

static int path_exists_raw(const char *phys) {
  return lstat_raw(phys, NULL) == 0;
}

static void strip_cartridge_prefix(char *buf) {
  if (!buf || buf[0] != '/') return;
  const char *prefixes[3] = {
    getenv("KERNELIA_UPPER"), getenv("KERNELIA_LOWER"), getenv("KERNELIA_ROOT")
  };
  for (int i = 0; i < 3; i++) {
    const char *p = prefixes[i];
    if (!p || !p[0]) continue;
    size_t plen = strlen(p);
    while (plen > 1 && p[plen - 1] == '/') plen--;
    if (strncmp(buf, p, plen) == 0 && (buf[plen] == '\0' || buf[plen] == '/')) {
      const char *virt = buf[plen] ? buf + plen : "/";
      memmove(buf, virt, strlen(virt) + 1);
      break;
    }
  }
}

static void build_whiteout_path(const char *upper, const char *rel, char *wh, size_t wh_sz) {
  const char *slash = strrchr(rel, '/');
  if (!slash) {
    snprintf(wh, wh_sz, "%s/.wh.%s", upper, rel);
  } else {
    size_t dlen = (size_t)(slash - rel);
    snprintf(wh, wh_sz, "%s/%.*s/.wh.%s", upper, (int)dlen, rel, slash + 1);
  }
}

static int is_whiteout_or_opaque(const char *upper, const char *rel) {
  if (!upper || !upper[0] || !rel || !rel[0]) return 0;
  char wh[PATH_MAX];
  build_whiteout_path(upper, rel, wh, sizeof(wh));
  if (path_exists_raw(wh)) return 1;

  char partial[PATH_MAX];
  size_t rlen = strlen(rel);
  if (rlen >= sizeof(partial)) return 0;
  memcpy(partial, rel, rlen + 1);
  for (size_t i = 0; i < rlen; i++) {
    if (partial[i] == '/') {
      partial[i] = '\0';
      build_whiteout_path(upper, partial, wh, sizeof(wh));
      if (path_exists_raw(wh)) return 1;
      char opq[PATH_MAX];
      snprintf(opq, sizeof(opq), "%s/%s/.wh..wh..opq", upper, partial);
      if (path_exists_raw(opq)) {
        char upper_sub[PATH_MAX];
        snprintf(upper_sub, sizeof(upper_sub), "%s/%s", upper, rel);
        if (!path_exists_raw(upper_sub)) return 1;
      }
      partial[i] = '/';
    }
  }
  return 0;
}

static void ensure_parent_dirs(const char *phys) {
  init_syms();
  if (!real_mkdir || !phys || !phys[0]) return;
  char tmp[PATH_MAX];
  size_t len = strlen(phys);
  if (len >= sizeof(tmp)) return;
  memcpy(tmp, phys, len + 1);
  for (size_t i = 1; i < len; i++) {
    if (tmp[i] == '/') {
      tmp[i] = '\0';
      real_mkdir(tmp, 0755);
      tmp[i] = '/';
    }
  }
}

static void clear_whiteout_if_present(const char *upper, const char *rel) {
  init_syms();
  if (!upper || !upper[0] || !rel || !rel[0] || !real_unlink) return;
  char wh[PATH_MAX];
  build_whiteout_path(upper, rel, wh, sizeof(wh));
  real_unlink(wh);
}

static void copy_up_if_needed(const char *upper, const char *lower, const char *rel) {
  init_syms();
  if (!upper || !upper[0] || !lower || !lower[0] || !rel || !rel[0]) return;
  char upper_phys[PATH_MAX];
  char lower_phys[PATH_MAX];
  snprintf(upper_phys, sizeof(upper_phys), "%s/%s", upper, rel);
  if (path_exists_raw(upper_phys)) return;

  snprintf(lower_phys, sizeof(lower_phys), "%s/%s", lower, rel);
  struct stat st;
  if (lstat_raw(lower_phys, &st) != 0) return;

  ensure_parent_dirs(upper_phys);
  if (S_ISDIR(st.st_mode)) {
    if (real_mkdir) real_mkdir(upper_phys, st.st_mode & 0777);
    return;
  }
  if (S_ISLNK(st.st_mode) && real_readlink && real_symlink) {
    char target[PATH_MAX];
    ssize_t n = real_readlink(lower_phys, target, sizeof(target) - 1);
    if (n > 0) {
      target[n] = '\0';
      real_symlink(target, upper_phys);
    }
    return;
  }
  if (S_ISREG(st.st_mode) && real_open) {
    int in_fd = real_open(lower_phys, O_RDONLY);
    if (in_fd < 0) return;
    int out_fd = real_open(upper_phys, O_WRONLY | O_CREAT | O_TRUNC, st.st_mode & 0777);
    if (out_fd >= 0) {
      char buf[32768];
      ssize_t n;
      while ((n = read(in_fd, buf, sizeof(buf))) > 0) {
        ssize_t off = 0;
        while (off < n) {
          ssize_t w = write(out_fd, buf + off, (size_t)(n - off));
          if (w <= 0) break;
          off += w;
        }
      }
      close(out_fd);
      if (real_chmod) real_chmod(upper_phys, st.st_mode & 0777);
    }
    close(in_fd);
  }
}

static int normalize_rel_vpath(const char *vpath, char *rel_out, size_t rel_sz) {
  if (!vpath || vpath[0] != '/') return 0;
  char clean[PATH_MAX];
  size_t len = 0;
  const char *p = vpath;
  while (*p) {
    while (*p == '/') p++;
    if (!*p) break;
    const char *seg = p;
    while (*p && *p != '/') p++;
    size_t slen = (size_t)(p - seg);
    if (slen == 1 && seg[0] == '.') continue;
    if (slen == 2 && seg[0] == '.' && seg[1] == '.') {
      while (len > 0 && clean[len - 1] != '/') len--;
      if (len > 0 && clean[len - 1] == '/') len--;
      continue;
    }
    if (len > 0) {
      if (len + 1 >= sizeof(clean)) return 0;
      clean[len++] = '/';
    }
    if (len + slen >= sizeof(clean)) return 0;
    memcpy(clean + len, seg, slen);
    len += slen;
  }
  clean[len] = '\0';
  if (len >= rel_sz) return 0;
  memcpy(rel_out, clean, len + 1);
  return 1;
}

static int resolve_cow_path(const char *vpath, int for_write, char *out, size_t out_sz) {
  if (!vpath || should_passthrough_host(vpath)) return 0;
  const char *upper = getenv("KERNELIA_UPPER");
  const char *lower = getenv("KERNELIA_LOWER");
  const char *root = getenv("KERNELIA_ROOT");
  if ((!upper || !upper[0]) && (!lower || !lower[0]) && (!root || !root[0])) return 0;

  if (lower && lower[0] && strncmp(vpath, lower, strlen(lower)) == 0) return 0;
  if (upper && upper[0] && strncmp(vpath, upper, strlen(upper)) == 0) return 0;

  char rel[PATH_MAX];
  if (!normalize_rel_vpath(vpath, rel, sizeof(rel))) return 0;

  int has_dual = (upper && upper[0] && lower && lower[0] && strcmp(upper, lower) != 0);
  if (has_dual && is_whiteout_or_opaque(upper, rel)) {
    if (!for_write) {
      errno = ENOENT;
      return -1;
    }
  }

  if (upper && upper[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", upper, rel);
    if (for_write) {
      ensure_parent_dirs(out);
      if (has_dual) {
        clear_whiteout_if_present(upper, rel);
        copy_up_if_needed(upper, lower, rel);
      }
      return 1;
    }
    if (path_exists_raw(out)) return 1;
  }
  if (lower && lower[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", lower, rel);
    if (path_exists_raw(out)) return 1;
  }
  if (root && root[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", root, rel);
    if (for_write) ensure_parent_dirs(out);
    return 1;
  }
  if (upper && upper[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", upper, rel);
    if (for_write) ensure_parent_dirs(out);
    return 1;
  }
  return 0;
}

int open(const char *pathname, int flags, ...) {
  init_syms();
  mode_t mode = 0;
  if (flags & O_CREAT) {
    va_list ap;
    va_start(ap, flags);
    mode = (mode_t)va_arg(ap, int);
    va_end(ap);
  }
  char resolved[PATH_MAX];
  int wr = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
  int rc = resolve_cow_path(pathname, wr, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  const char *target = (rc > 0) ? resolved : pathname;
  return (flags & O_CREAT) ? real_open(target, flags, mode) : real_open(target, flags);
}

int open64(const char *pathname, int flags, ...) {
  init_syms();
  if (!real_open64) real_open64 = real_open;
  mode_t mode = 0;
  if (flags & O_CREAT) {
    va_list ap;
    va_start(ap, flags);
    mode = (mode_t)va_arg(ap, int);
    va_end(ap);
  }
  char resolved[PATH_MAX];
  int wr = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
  int rc = resolve_cow_path(pathname, wr, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  const char *target = (rc > 0) ? resolved : pathname;
  return (flags & O_CREAT) ? real_open64(target, flags, mode) : real_open64(target, flags);
}

int openat(int dirfd, const char *pathname, int flags, ...) {
  init_syms();
  mode_t mode = 0;
  if (flags & O_CREAT) {
    va_list ap;
    va_start(ap, flags);
    mode = (mode_t)va_arg(ap, int);
    va_end(ap);
  }
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int wr = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
    int rc = resolve_cow_path(pathname, wr, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return (flags & O_CREAT) ? real_openat(dirfd, target, flags, mode) : real_openat(dirfd, target, flags);
}

int openat64(int dirfd, const char *pathname, int flags, ...) {
  init_syms();
  if (!real_openat64) real_openat64 = real_openat;
  mode_t mode = 0;
  if (flags & O_CREAT) {
    va_list ap;
    va_start(ap, flags);
    mode = (mode_t)va_arg(ap, int);
    va_end(ap);
  }
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int wr = (flags & (O_WRONLY | O_RDWR | O_CREAT | O_TRUNC | O_APPEND)) != 0;
    int rc = resolve_cow_path(pathname, wr, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return (flags & O_CREAT) ? real_openat64(dirfd, target, flags, mode) : real_openat64(dirfd, target, flags);
}

int access(const char *pathname, int mode) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  return real_access(rc > 0 ? resolved : pathname, mode);
}

int faccessat(int dirfd, const char *pathname, int mode, int flags) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return real_faccessat(dirfd, target, mode, flags);
}

int stat(const char *pathname, struct stat *statbuf) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  const char *target = (rc > 0) ? resolved : pathname;
  return real_stat ? real_stat(target, statbuf) : real_fstatat(AT_FDCWD, target, statbuf, 0);
}

int lstat(const char *pathname, struct stat *statbuf) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  const char *target = (rc > 0) ? resolved : pathname;
  return real_lstat ? real_lstat(target, statbuf) : real_fstatat(AT_FDCWD, target, statbuf, AT_SYMLINK_NOFOLLOW);
}

int fstatat(int dirfd, const char *pathname, struct stat *statbuf, int flags) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return real_fstatat(dirfd, target, statbuf, flags);
}

ssize_t readlink(const char *pathname, char *buf, size_t bufsiz) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  ssize_t n = real_readlink(target, buf, bufsiz);
  if (n > 0 && (size_t)n < bufsiz) {
    buf[n] = '\0';
    strip_cartridge_prefix(buf);
    n = (ssize_t)strlen(buf);
  }
  return n;
}

ssize_t readlinkat(int dirfd, const char *pathname, char *buf, size_t bufsiz) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  ssize_t n = real_readlinkat(dirfd, target, buf, bufsiz);
  if (n > 0 && (size_t)n < bufsiz) {
    buf[n] = '\0';
    strip_cartridge_prefix(buf);
    n = (ssize_t)strlen(buf);
  }
  return n;
}

int mkdir(const char *pathname, mode_t mode) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  return real_mkdir(rc > 0 ? resolved : pathname, mode);
}

int mkdirat(int dirfd, const char *pathname, mode_t mode) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return real_mkdirat(dirfd, target, mode);
}

static int unlink_cow(int dirfd, const char *pathname, int flags) {
  init_syms();
  if (!pathname || pathname[0] != '/') {
    return real_unlinkat(dirfd, pathname, flags);
  }
  const char *upper = getenv("KERNELIA_UPPER");
  const char *lower = getenv("KERNELIA_LOWER");
  char rel[PATH_MAX];
  if (!upper || !upper[0] || !lower || !lower[0] || strcmp(upper, lower) == 0 ||
      !normalize_rel_vpath(pathname, rel, sizeof(rel)) || !rel[0]) {
    char resolved[PATH_MAX];
    int rc = resolve_cow_path(pathname, 0, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    return real_unlinkat(AT_FDCWD, rc > 0 ? resolved : pathname, flags);
  }

  char upper_phys[PATH_MAX];
  char lower_phys[PATH_MAX];
  snprintf(upper_phys, sizeof(upper_phys), "%s/%s", upper, rel);
  snprintf(lower_phys, sizeof(lower_phys), "%s/%s", lower, rel);

  int in_upper = path_exists_raw(upper_phys);
  int in_lower = path_exists_raw(lower_phys);
  if (!in_upper && (!in_lower || is_whiteout_or_opaque(upper, rel))) {
    errno = ENOENT;
    return -1;
  }
  int ret = 0;
  if (in_upper) {
    ret = real_unlinkat(AT_FDCWD, upper_phys, flags);
    if (ret != 0) return ret;
  }
  if (in_lower) {
    char wh[PATH_MAX];
    build_whiteout_path(upper, rel, wh, sizeof(wh));
    ensure_parent_dirs(wh);
    if (real_open) {
      int fd = real_open(wh, O_WRONLY | O_CREAT | O_TRUNC, 0644);
      if (fd >= 0) close(fd);
    }
  }
  return 0;
}

int unlink(const char *pathname) {
  return unlink_cow(AT_FDCWD, pathname, 0);
}

int rmdir(const char *pathname) {
  return unlink_cow(AT_FDCWD, pathname, AT_REMOVEDIR);
}

int unlinkat(int dirfd, const char *pathname, int flags) {
  return unlink_cow(dirfd, pathname, flags);
}

int rename(const char *oldpath, const char *newpath) {
  init_syms();
  char old_res[PATH_MAX];
  char new_res[PATH_MAX];
  int rc1 = resolve_cow_path(oldpath, 1, old_res, sizeof(old_res));
  if (rc1 < 0) return -1;
  int rc2 = resolve_cow_path(newpath, 1, new_res, sizeof(new_res));
  if (rc2 < 0) return -1;
  int ret = real_rename(rc1 > 0 ? old_res : oldpath, rc2 > 0 ? new_res : newpath);
  if (ret == 0) {
    const char *upper = getenv("KERNELIA_UPPER");
    const char *lower = getenv("KERNELIA_LOWER");
    char rel[PATH_MAX];
    if (upper && lower && strcmp(upper, lower) != 0 &&
        normalize_rel_vpath(oldpath, rel, sizeof(rel)) && rel[0]) {
      char lower_phys[PATH_MAX];
      snprintf(lower_phys, sizeof(lower_phys), "%s/%s", lower, rel);
      if (path_exists_raw(lower_phys)) {
        char wh[PATH_MAX];
        build_whiteout_path(upper, rel, wh, sizeof(wh));
        ensure_parent_dirs(wh);
        int fd = real_open ? real_open(wh, O_WRONLY | O_CREAT | O_TRUNC, 0644) : -1;
        if (fd >= 0) close(fd);
      }
    }
  }
  return ret;
}

int renameat(int olddirfd, const char *oldpath, int newdirfd, const char *newpath) {
  if (oldpath && oldpath[0] == '/' && newpath && newpath[0] == '/') {
    return rename(oldpath, newpath);
  }
  init_syms();
  return real_renameat(olddirfd, oldpath, newdirfd, newpath);
}

int symlink(const char *target, const char *linkpath) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(linkpath, 1, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  return real_symlink(target, rc > 0 ? resolved : linkpath);
}

int symlinkat(const char *target, int newdirfd, const char *linkpath) {
  init_syms();
  char resolved[PATH_MAX];
  const char *dest = linkpath;
  if (linkpath && linkpath[0] == '/') {
    int rc = resolve_cow_path(linkpath, 1, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) dest = resolved;
  }
  return real_symlinkat(target, newdirfd, dest);
}

int chmod(const char *pathname, mode_t mode) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  return real_chmod(rc > 0 ? resolved : pathname, mode);
}

int fchmodat(int dirfd, const char *pathname, mode_t mode, int flags) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  return real_fchmodat(dirfd, target, mode, flags);
}

int chown(const char *pathname, uid_t owner, gid_t group) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  if (is_fake_root()) return 0;
  return real_chown(rc > 0 ? resolved : pathname, owner, group);
}

int lchown(const char *pathname, uid_t owner, gid_t group) {
  init_syms();
  char resolved[PATH_MAX];
  int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
  if (rc < 0) return -1;
  if (is_fake_root()) return 0;
  return real_lchown(rc > 0 ? resolved : pathname, owner, group);
}

int fchownat(int dirfd, const char *pathname, uid_t owner, gid_t group, int flags) {
  init_syms();
  char resolved[PATH_MAX];
  const char *target = pathname;
  if (pathname && pathname[0] == '/') {
    int rc = resolve_cow_path(pathname, 1, resolved, sizeof(resolved));
    if (rc < 0) return -1;
    if (rc > 0) target = resolved;
  }
  if (is_fake_root()) return 0;
  return real_fchownat(dirfd, target, owner, group, flags);
}

char *getcwd(char *buf, size_t size) {
  init_syms();
  char *res = real_getcwd(buf, size);
  if (!res) return NULL;
  strip_cartridge_prefix(res);
  return res;
}

uid_t getuid(void) {
  init_syms();
  return is_fake_root() ? 0 : real_getuid();
}

uid_t geteuid(void) {
  init_syms();
  return is_fake_root() ? 0 : real_geteuid();
}

gid_t getgid(void) {
  init_syms();
  return is_fake_root() ? 0 : real_getgid();
}

gid_t getegid(void) {
  init_syms();
  return is_fake_root() ? 0 : real_getegid();
}
