/*
 * kernelia_glibc_cow.c — Interposición en proceso (libkpatch_glibc.so) y base COW para glibc AArch64.
 *
 * Compilar en host Linux con toolchain GNU (NUNCA contra Android NDK/Bionic):
 *   aarch64-linux-gnu-gcc -shared -fPIC -O2 -D_GNU_SOURCE \
 *     scripts/parches/glibc/kernelia_glibc_cow.c -ldl -o libkpatch_glibc.so
 *
 * Variables de entorno del cartucho Kernelia:
 *   KERNELIA_ROOT       Raíz única (modo base)
 *   KERNELIA_LOWER      Capa lower de solo lectura
 *   KERNELIA_UPPER      Capa upper escribible
 *   KERNELIA_FAKE_ROOT  "1" para emular uid/euid/gid/egid = 0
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
#include <unistd.h>

#ifndef AT_FDCWD
#define AT_FDCWD -100
#endif

static int (*real_open)(const char *, int, ...) = NULL;
static int (*real_openat)(int, const char *, int, ...) = NULL;
static int (*real_access)(const char *, int) = NULL;
static int (*real_faccessat)(int, const char *, int, int) = NULL;
static int (*real_fstatat)(int, const char *, struct stat *, int) = NULL;
static char *(*real_getcwd)(char *, size_t) = NULL;
static uid_t (*real_getuid)(void) = NULL;
static uid_t (*real_geteuid)(void) = NULL;
static gid_t (*real_getgid)(void) = NULL;
static gid_t (*real_getegid)(void) = NULL;

static void init_syms(void) {
  if (!real_open) real_open = dlsym(RTLD_NEXT, "open");
  if (!real_openat) real_openat = dlsym(RTLD_NEXT, "openat");
  if (!real_access) real_access = dlsym(RTLD_NEXT, "access");
  if (!real_faccessat) real_faccessat = dlsym(RTLD_NEXT, "faccessat");
  if (!real_fstatat) real_fstatat = dlsym(RTLD_NEXT, "fstatat");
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
    "/dev/", "/proc/", "/sys/", "/system/", "/apex/", "/vendor/", "/linkerconfig/", NULL
  };
  for (int i = 0; kHostPrefixes[i] != NULL; i++) {
    if (strncmp(path, kHostPrefixes[i], strlen(kHostPrefixes[i])) == 0) return 1;
  }
  return 0;
}

static int path_exists_raw(const char *phys) {
  init_syms();
  if (!real_faccessat) return 0;
  return real_faccessat(AT_FDCWD, phys, F_OK, AT_SYMLINK_NOFOLLOW) == 0;
}

static int is_whiteout(const char *upper, const char *rel) {
  if (!upper || !rel || rel[0] == '\0') return 0;
  char wh[PATH_MAX];
  const char *slash = strrchr(rel, '/');
  if (!slash) {
    snprintf(wh, sizeof(wh), "%s/.wh.%s", upper, rel);
  } else {
    size_t dlen = (size_t)(slash - rel);
    snprintf(wh, sizeof(wh), "%s/%.*s/.wh.%s", upper, (int)dlen, rel, slash + 1);
  }
  return path_exists_raw(wh);
}

static int resolve_cow_path(const char *vpath, int for_write, char *out, size_t out_sz) {
  if (!vpath || should_passthrough_host(vpath)) return 0;
  const char *upper = getenv("KERNELIA_UPPER");
  const char *lower = getenv("KERNELIA_LOWER");
  const char *root = getenv("KERNELIA_ROOT");
  if ((!upper || !upper[0]) && (!lower || !lower[0]) && (!root || !root[0])) return 0;

  if (lower && lower[0] && strncmp(vpath, lower, strlen(lower)) == 0) return 0;
  if (upper && upper[0] && strncmp(vpath, upper, strlen(upper)) == 0) return 0;

  const char *rel = vpath + 1;
  while (*rel == '/') rel++;

  if (upper && upper[0] && is_whiteout(upper, rel)) {
    if (!for_write) {
      errno = ENOENT;
      return -1;
    }
  }

  if (upper && upper[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", upper, rel);
    if (for_write || path_exists_raw(out)) return 1;
  }
  if (lower && lower[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", lower, rel);
    if (path_exists_raw(out)) return 1;
  }
  if (root && root[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", root, rel);
    return 1;
  }
  if (upper && upper[0]) {
    snprintf(out, out_sz, rel[0] ? "%s/%s" : "%s", upper, rel);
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

char *getcwd(char *buf, size_t size) {
  init_syms();
  char *res = real_getcwd(buf, size);
  if (!res) return NULL;
  const char *prefixes[3] = {
    getenv("KERNELIA_UPPER"), getenv("KERNELIA_LOWER"), getenv("KERNELIA_ROOT")
  };
  for (int i = 0; i < 3; i++) {
    const char *p = prefixes[i];
    if (!p || !p[0]) continue;
    size_t plen = strlen(p);
    while (plen > 1 && p[plen - 1] == '/') plen--;
    if (strncmp(res, p, plen) == 0 && (res[plen] == '\0' || res[plen] == '/')) {
      const char *virt = res[plen] ? res + plen : "/";
      memmove(res, virt, strlen(virt) + 1);
      break;
    }
  }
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
