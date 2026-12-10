#ifndef KERNELIA_KEXEC_VFS_H
#define KERNELIA_KEXEC_VFS_H

#include <stdint.h>
#include <sys/types.h>

#ifdef __aarch64__

#define KEXEC_TRACE_RING_CAP 24
#define KEXEC_MAX_TRACED_PROCS 256
#define KEXEC_MAX_DIR_CACHE 32

typedef struct {
  int seq;
  unsigned long long nr;
  unsigned long long pc;
  unsigned long long x0;
  unsigned long long x1;
  long long ret;
  int completed;
} SyscallTraceEntry;

typedef struct {
  char name[256];
  uint64_t ino;
  uint8_t type;
} VfsDirEntryItem;

typedef struct {
  int in_use;
  int fd;
  char upper_phys_dir[512];
  VfsDirEntryItem *items;
  int count;
  int pos;
} MergedDirCache;

typedef struct {
  pid_t pid;
  pid_t tgid;
  int active;
  int in_syscall;
  int in_guest;
  int has_emulated_ret;
  long long emulated_ret;
  unsigned int restore_mask; // bits 1..4 for x1..x4
  unsigned long long saved_regs[5];
  unsigned long long active_syscall_nr;
  unsigned long long getcwd_buf;
  unsigned long long getcwd_size;
  unsigned long long stat_buf;
  unsigned long long uname_buf;
  unsigned long long uid_ptrs[3];
  int seq;
  int cur_idx;
  char virtual_exe[512];
  char virtual_chroot[512];
  char pending_virtual_exe[512];
  char pending_opaque_dir[512];
  SyscallTraceEntry ring[KEXEC_TRACE_RING_CAP];
  MergedDirCache dir_cache[KEXEC_MAX_DIR_CACHE];
} TracedProc;

typedef struct {
  uintptr_t main_base;
  uintptr_t main_end;
  uintptr_t interp_base;
  uintptr_t interp_end;
  char self_kexec_path[512];
  char initial_virtual_exe[512];
  char lower_dir[512];
  char upper_dir[512];
  char root_dir[512];
  char raw_lower_dir[512];
  char raw_upper_dir[512];
  char raw_root_dir[512];
  char virtual_hostname[65];
  char telemetry_path[512];
  char sock_dir[256];
  int hostname_overridden;
  int has_cow;
  int has_vfs;
  int fake_root;
  int trace_errors;
  uid_t host_uid;
  gid_t host_gid;
} KexecSupervisorConfig;

int kexec_resolve_cow_host_path(const char *lower, const char *upper, const char *root,
                                const char *virtual_path, char *out_phys, size_t out_sz);
int kexec_run_ptrace_supervisor(pid_t main_child, const KexecSupervisorConfig *cfg);

#endif // __aarch64__
#endif // KERNELIA_KEXEC_VFS_H
