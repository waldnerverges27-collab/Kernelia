/*
 * kernelia-glibc-vfs.h — Macros de integración directa en fuentes GNU glibc (aarch64).
 *
 * Basado en la técnica original de Kernelia sobre musl (raiz.c / syscall.h / getcwd.c),
 * pensado para inyectarse en sysdeps/unix/sysv/linux/aarch64/sysdep.h sobre glibc 2.38+.
 */
#ifndef KERNELIA_GLIBC_VFS_H
#define KERNELIA_GLIBC_VFS_H

#include <asm/unistd.h>
#include <errno.h>

#ifdef __aarch64__

/* Interceptores a aplicar antes de svc #0 en syscalls *at / UID / seccomp fallback:
 *  - __NR_openat (56), __NR_openat2 (437), __NR_faccessat (48), __NR_newfstatat (79), __NR_statx (291)
 *  - __NR_mkdirat (34), __NR_unlinkat (35), __NR_symlinkat (36), __NR_linkat (37), __NR_renameat (38)
 *  - __NR_chroot (51), __NR_mknodat (33) -> chroot virtual COW y nodos de dispositivo virtuales
 *  - __NR_getcwd (17): recorta KERNELIA_UPPER / KERNELIA_LOWER / KERNELIA_ROOT y chroot virtual
 *  - __NR_clone3 (435), __NR_fchmodat2 (452), __NR_rseq (293) -> -ENOSYS seguro en seccomp-bpf
 *  - __NR_getuid/__NR_geteuid/__NR_getgid/__NR_getegid -> 0 cuando KERNELIA_FAKE_ROOT=1
 */
long __kernelia_glibc_syscall6(long nr, long a0, long a1, long a2,
                               long a3, long a4, long a5);

#endif /* __aarch64__ */
#endif /* KERNELIA_GLIBC_VFS_H */
