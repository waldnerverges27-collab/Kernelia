#define _GNU_SOURCE
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/auxv.h>
#include <sys/mman.h>
#include <sys/ptrace.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <ucontext.h>
#include <unistd.h>

#ifdef __aarch64__
#include <asm-generic/unistd.h>
#endif

#include "kexec_vfs.h"

#ifndef AT_EXECFN
#define AT_EXECFN 31
#endif
#ifndef AT_RANDOM
#define AT_RANDOM 25
#endif
#ifndef AT_SECURE
#define AT_SECURE 23
#endif
#ifndef AT_CLKTCK
#define AT_CLKTCK 17
#endif
#ifndef AT_FLAGS
#define AT_FLAGS 8
#endif
#ifndef AT_HWCAP
#define AT_HWCAP 16
#endif
#ifndef AT_HWCAP2
#define AT_HWCAP2 26
#endif
#ifndef R_AARCH64_RELATIVE
#define R_AARCH64_RELATIVE 1027
#endif
#ifndef AT_FDCWD
#define AT_FDCWD -100
#endif

typedef struct {
  uintptr_t base_addr;
  uintptr_t load_bias;
  uintptr_t span_end;
  uintptr_t entry;
  uintptr_t phdr_addr;
  uint16_t phnum;
  uint16_t phentsize;
  char interp[512];
  int has_interp;
} LoadedElf;

#ifdef __aarch64__
static uintptr_t g_main_base = 0;
static uintptr_t g_main_end = 0;
static uintptr_t g_interp_base = 0;
static uintptr_t g_interp_end = 0;
static uintptr_t g_stack_base = 0;
static uintptr_t g_stack_end = 0;
static uint8_t g_sigalt_buf[65536];

static void write_str_fd(int fd, const char *s) {
  if (!s) return;
  size_t len = 0;
  while (s[len]) len++;
  size_t off = 0;
  while (off < len) {
    ssize_t w = write(fd, s + off, len - off);
    if (w <= 0) break;
    off += (size_t)w;
  }
}

static void write_hex_fd(int fd, uintptr_t v) {
  char buf[20];
  buf[0] = '0';
  buf[1] = 'x';
  for (int i = 0; i < 16; i++) {
    int shift = (15 - i) * 4;
    unsigned nib = (unsigned)((v >> shift) & 0xFU);
    buf[2 + i] = (char)(nib < 10 ? ('0' + nib) : ('a' + nib - 10));
  }
  buf[18] = '\0';
  write_str_fd(fd, buf);
}

static void write_dec_fd(int fd, long v) {
  char buf[32];
  int idx = 31;
  buf[idx] = '\0';
  unsigned long uv = v < 0 ? (unsigned long)(-v) : (unsigned long)v;
  if (uv == 0) {
    buf[--idx] = '0';
  } else {
    while (uv > 0 && idx > 1) {
      buf[--idx] = (char)('0' + (uv % 10));
      uv /= 10;
    }
  }
  if (v < 0 && idx > 0) buf[--idx] = '-';
  write_str_fd(fd, &buf[idx]);
}

static void kexec_crash_handler(int sig, siginfo_t *info, void *uctx) {
  write_str_fd(STDERR_FILENO, "\nKEXEC_CRASH sig=");
  write_dec_fd(STDERR_FILENO, sig);
  if (info) {
    write_str_fd(STDERR_FILENO, " code=");
    write_dec_fd(STDERR_FILENO, info->si_code);
    write_str_fd(STDERR_FILENO, " addr=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)info->si_addr);
  }
  if (uctx) {
    ucontext_t *uc = (ucontext_t *)uctx;
    write_str_fd(STDERR_FILENO, " pc=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)uc->uc_mcontext.pc);
    write_str_fd(STDERR_FILENO, " sp=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)uc->uc_mcontext.sp);
    write_str_fd(STDERR_FILENO, " x0=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)uc->uc_mcontext.regs[0]);
    write_str_fd(STDERR_FILENO, " x8=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)uc->uc_mcontext.regs[8]);
    write_str_fd(STDERR_FILENO, " x30=");
    write_hex_fd(STDERR_FILENO, (uintptr_t)uc->uc_mcontext.regs[30]);
  }
  write_str_fd(STDERR_FILENO, " main=[");
  write_hex_fd(STDERR_FILENO, g_main_base);
  write_str_fd(STDERR_FILENO, "..");
  write_hex_fd(STDERR_FILENO, g_main_end);
  write_str_fd(STDERR_FILENO, "] interp=[");
  write_hex_fd(STDERR_FILENO, g_interp_base);
  write_str_fd(STDERR_FILENO, "..");
  write_hex_fd(STDERR_FILENO, g_interp_end);
  write_str_fd(STDERR_FILENO, "]\n");
  _exit(128 + sig);
}

static void install_crash_handlers(void) {
  stack_t ss;
  memset(&ss, 0, sizeof(ss));
  ss.ss_sp = g_sigalt_buf;
  ss.ss_size = sizeof(g_sigalt_buf);
  ss.ss_flags = 0;
  sigaltstack(&ss, NULL);

  struct sigaction sa;
  memset(&sa, 0, sizeof(sa));
  sa.sa_sigaction = kexec_crash_handler;
  sigemptyset(&sa.sa_mask);
  sa.sa_flags = SA_SIGINFO | SA_ONSTACK | SA_RESETHAND;
  sigaction(SIGSEGV, &sa, NULL);
  sigaction(SIGILL, &sa, NULL);
  sigaction(SIGBUS, &sa, NULL);
  sigaction(SIGABRT, &sa, NULL);
  sigaction(SIGFPE, &sa, NULL);
  sigaction(SIGSYS, &sa, NULL);
}

static int is_already_ptraced(void) {
  int fd = open("/proc/self/status", O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  char buf[2048];
  ssize_t n = read(fd, buf, sizeof(buf) - 1);
  close(fd);
  if (n <= 0) return 0;
  buf[n] = '\0';
  const char *p = strstr(buf, "TracerPid:");
  if (!p) return 0;
  p += 10;
  while (*p == ' ' || *p == '\t') p++;
  return atoi(p) != 0;
}

static void resolve_canon_dir(const char *raw, char *out, size_t out_sz) {
  if (!raw || raw[0] == '\0') {
    out[0] = '\0';
    return;
  }
  char *resolved = realpath(raw, NULL);
  if (resolved != NULL) {
    snprintf(out, out_sz, "%s", resolved);
    free(resolved);
  } else {
    snprintf(out, out_sz, "%s", raw);
  }
}

static void derive_virtual_exe(const char *phys_target, char *out, size_t out_sz) {
  char canon_target[512];
  resolve_canon_dir(phys_target, canon_target, sizeof(canon_target));
  const char *env_names[3] = {"KERNELIA_UPPER", "KERNELIA_LOWER", "KERNELIA_ROOT"};
  for (int i = 0; i < 3; i++) {
    const char *r = getenv(env_names[i]);
    if (!r || r[0] == '\0') continue;
    char canon_r[512];
    resolve_canon_dir(r, canon_r, sizeof(canon_r));
    const char *cands[2] = {r, canon_r};
    const char *tgts[2] = {phys_target, canon_target};
    for (int ci = 0; ci < 2; ci++) {
      size_t rlen = strlen(cands[ci]);
      while (rlen > 1 && cands[ci][rlen - 1] == '/') rlen--;
      if (strncmp(tgts[ci], cands[ci], rlen) == 0 && tgts[ci][rlen] == '/') {
        snprintf(out, out_sz, "%s", tgts[ci] + rlen);
        return;
      }
    }
  }
  snprintf(out, out_sz, "%s", phys_target);
}

static uintptr_t page_floor(uintptr_t v, uintptr_t page_sz) {
  return v & ~(page_sz - 1);
}

static uintptr_t page_ceil(uintptr_t v, uintptr_t page_sz) {
  return (v + page_sz - 1) & ~(page_sz - 1);
}

static int pread_all(int fd, void *buf, size_t count, off_t offset) {
  size_t total = 0;
  char *dst = (char *)buf;
  while (total < count) {
    ssize_t n = pread(fd, dst + total, count - total, offset + (off_t)total);
    if (n < 0) {
      if (errno == EINTR) continue;
      return -1;
    }
    if (n == 0) return -1;
    total += (size_t)n;
  }
  return 0;
}

static int resolve_cartridge_path_cfg(const char *virtual_path, const char *upper,
                                      const char *lower, const char *root,
                                      char *out, size_t out_sz) {
  if (!virtual_path || virtual_path[0] == '\0') return -1;
  if (kexec_resolve_cow_host_path(lower, upper, root, virtual_path, out, out_sz) == 0) {
    return 0;
  }
  const char *rel = virtual_path[0] == '/' ? virtual_path + 1 : virtual_path;
  if (upper && upper[0] != '\0') {
    snprintf(out, out_sz, "%s/%s", upper, rel);
    if (access(out, R_OK) == 0) return 0;
  }
  if (lower && lower[0] != '\0') {
    snprintf(out, out_sz, "%s/%s", lower, rel);
    if (access(out, R_OK) == 0) return 0;
  }
  if (root && root[0] != '\0') {
    snprintf(out, out_sz, "%s/%s", root, rel);
    if (access(out, R_OK) == 0) return 0;
  }
  snprintf(out, out_sz, "%s", virtual_path);
  return access(out, R_OK) == 0 ? 0 : -1;
}

static void apply_relative_relas(const Elf64_Phdr *phdrs, uint16_t phnum,
                                 uintptr_t load_bias, uintptr_t map_start, uintptr_t map_end) {
#ifdef __aarch64__
  const Elf64_Dyn *dyn = NULL;
  for (uint16_t i = 0; i < phnum; i++) {
    if (phdrs[i].p_type == PT_DYNAMIC) {
      dyn = (const Elf64_Dyn *)(load_bias + phdrs[i].p_vaddr);
      break;
    }
  }
  if (!dyn) return;

  uintptr_t rela_addr = 0;
  size_t rela_sz = 0;
  size_t rela_ent = sizeof(Elf64_Rela);
  for (const Elf64_Dyn *d = dyn; d->d_tag != DT_NULL; d++) {
    if (d->d_tag == DT_RELA) rela_addr = load_bias + d->d_un.d_ptr;
    else if (d->d_tag == DT_RELASZ) rela_sz = (size_t)d->d_un.d_val;
    else if (d->d_tag == DT_RELAENT && d->d_un.d_val > 0) rela_ent = (size_t)d->d_un.d_val;
  }
  if (!rela_addr || rela_sz == 0) return;

  for (size_t off = 0; off + rela_ent <= rela_sz; off += rela_ent) {
    const Elf64_Rela *r = (const Elf64_Rela *)(rela_addr + off);
    if (ELF64_R_TYPE(r->r_info) == R_AARCH64_RELATIVE) {
      uintptr_t target_addr = load_bias + r->r_offset;
      if (target_addr >= map_start && target_addr + sizeof(uintptr_t) <= map_end) {
        *(uintptr_t *)target_addr = load_bias + (uintptr_t)r->r_addend;
      }
    }
  }
#else
  (void)phdrs;
  (void)phnum;
  (void)load_bias;
  (void)map_start;
  (void)map_end;
#endif
}

static int load_elf64(const char *path, LoadedElf *out, int is_interp) {
  memset(out, 0, sizeof(*out));
  int fd = open(path, O_RDONLY | O_CLOEXEC);
  if (fd < 0) {
    fprintf(stderr, "kexec: no se pudo abrir %s: %s\n", path, strerror(errno));
    return -1;
  }

  Elf64_Ehdr eh;
  if (pread_all(fd, &eh, sizeof(eh), 0) != 0) {
    fprintf(stderr, "kexec: error leyendo cabecera ELF de %s\n", path);
    close(fd);
    return -1;
  }

  if (memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0 ||
      eh.e_ident[EI_CLASS] != ELFCLASS64 ||
      eh.e_ident[EI_DATA] != ELFDATA2LSB ||
      eh.e_machine != EM_AARCH64 ||
      (eh.e_type != ET_EXEC && eh.e_type != ET_DYN)) {
    fprintf(stderr, "kexec: ELF no compatible (requiere ELF64 aarch64 ET_EXEC/ET_DYN)\n");
    close(fd);
    return -1;
  }

  if (eh.e_phnum == 0 || eh.e_phentsize != sizeof(Elf64_Phdr)) {
    fprintf(stderr, "kexec: program headers inválidos\n");
    close(fd);
    return -1;
  }

  Elf64_Phdr *phdrs = (Elf64_Phdr *)calloc(eh.e_phnum, sizeof(Elf64_Phdr));
  if (!phdrs) {
    close(fd);
    return -1;
  }
  if (pread_all(fd, phdrs, (size_t)eh.e_phnum * sizeof(Elf64_Phdr), (off_t)eh.e_phoff) != 0) {
    free(phdrs);
    close(fd);
    return -1;
  }

  uintptr_t page_sz = (uintptr_t)sysconf(_SC_PAGESIZE);
  if (page_sz < 4096) page_sz = 4096;

  uintptr_t min_vaddr = UINTPTR_MAX;
  uintptr_t max_vaddr = 0;
  for (uint16_t i = 0; i < eh.e_phnum; i++) {
    if (phdrs[i].p_type == PT_LOAD) {
      uintptr_t start = page_floor(phdrs[i].p_vaddr, page_sz);
      uintptr_t end = page_ceil(phdrs[i].p_vaddr + phdrs[i].p_memsz, page_sz);
      if (start < min_vaddr) min_vaddr = start;
      if (end > max_vaddr) max_vaddr = end;
    } else if (phdrs[i].p_type == PT_INTERP && phdrs[i].p_filesz > 0 &&
               phdrs[i].p_filesz < sizeof(out->interp)) {
      if (pread_all(fd, out->interp, phdrs[i].p_filesz, (off_t)phdrs[i].p_offset) == 0) {
        out->interp[phdrs[i].p_filesz] = '\0';
        out->has_interp = 1;
      }
    }
  }

  if (min_vaddr >= max_vaddr) {
    fprintf(stderr, "kexec: sin segmentos PT_LOAD válidos\n");
    free(phdrs);
    close(fd);
    return -1;
  }

  size_t total_span = (size_t)(max_vaddr - min_vaddr);
  size_t num_pages = total_span / page_sz;
  int *page_prots = (int *)calloc(num_pages, sizeof(int));
  if (!page_prots) {
    free(phdrs);
    close(fd);
    return -1;
  }

  void *hint = (eh.e_type == ET_EXEC) ? (void *)min_vaddr : NULL;
  int res_flags = MAP_PRIVATE | MAP_ANONYMOUS | ((eh.e_type == ET_EXEC) ? MAP_FIXED : 0);
  void *reserve = mmap(hint, total_span, PROT_READ | PROT_WRITE, res_flags, -1, 0);
  if (reserve == MAP_FAILED) {
    fprintf(stderr, "kexec: mmap span (%zu B) falló: %s\n", total_span, strerror(errno));
    free(page_prots);
    free(phdrs);
    close(fd);
    return -1;
  }

  uintptr_t load_bias = (uintptr_t)reserve - min_vaddr;

  for (uint16_t i = 0; i < eh.e_phnum; i++) {
    if (phdrs[i].p_type != PT_LOAD) continue;

    if (phdrs[i].p_filesz > 0) {
      if (pread_all(fd, (void *)(load_bias + phdrs[i].p_vaddr),
                    (size_t)phdrs[i].p_filesz, (off_t)phdrs[i].p_offset) != 0) {
        fprintf(stderr, "kexec: pread segmento %u falló\n", i);
        free(page_prots);
        free(phdrs);
        close(fd);
        return -1;
      }
    }

    int seg_prot = 0;
    if (phdrs[i].p_flags & PF_R) seg_prot |= PROT_READ;
    if (phdrs[i].p_flags & PF_W) seg_prot |= PROT_WRITE;
    if (phdrs[i].p_flags & PF_X) seg_prot |= PROT_EXEC;

    uintptr_t seg_start = page_floor(phdrs[i].p_vaddr, page_sz);
    uintptr_t seg_end = page_ceil(phdrs[i].p_vaddr + phdrs[i].p_memsz, page_sz);
    for (uintptr_t p = seg_start; p < seg_end; p += page_sz) {
      size_t idx = (size_t)((p - min_vaddr) / page_sz);
      if (idx < num_pages) {
        page_prots[idx] |= seg_prot;
      }
    }
  }

  if (eh.e_type == ET_DYN && !out->has_interp && !is_interp) {
    apply_relative_relas(phdrs, eh.e_phnum, load_bias, (uintptr_t)reserve,
                         (uintptr_t)reserve + total_span);
  }

  for (size_t idx = 0; idx < num_pages; idx++) {
    uintptr_t page_addr = (uintptr_t)reserve + idx * page_sz;
    int prot = page_prots[idx];
    if (prot & PROT_EXEC) {
      __builtin___clear_cache((char *)page_addr, (char *)(page_addr + page_sz));
    }
    if (mprotect((void *)page_addr, page_sz, prot) != 0) {
      fprintf(stderr, "kexec: mprotect página %zu falló: %s\n", idx, strerror(errno));
      free(page_prots);
      free(phdrs);
      close(fd);
      return -1;
    }
  }

  out->base_addr = (uintptr_t)reserve;
  out->load_bias = load_bias;
  out->span_end = (uintptr_t)reserve + total_span;
  out->entry = load_bias + eh.e_entry;
  out->phnum = eh.e_phnum;
  out->phentsize = eh.e_phentsize;
  out->phdr_addr = load_bias + min_vaddr + eh.e_phoff;
  for (uint16_t i = 0; i < eh.e_phnum; i++) {
    if (phdrs[i].p_type == PT_PHDR) {
      out->phdr_addr = load_bias + phdrs[i].p_vaddr;
      break;
    }
  }

  free(page_prots);
  free(phdrs);
  close(fd);
  return 0;
}

static void build_cartridge_ld_library_path_cfg(const char *upper, const char *lower,
                                                const char *root, char *out, size_t out_sz) {
  out[0] = '\0';

  if (upper && upper[0] != '\0') {
    snprintf(out + strlen(out), out_sz - strlen(out),
             "%s/lib/aarch64-linux-gnu:%s/usr/lib/aarch64-linux-gnu:%s/lib64:%s/usr/lib64:%s/lib:%s/usr/lib:",
             upper, upper, upper, upper, upper, upper);
  }
  if (lower && lower[0] != '\0') {
    snprintf(out + strlen(out), out_sz - strlen(out),
             "%s/lib/aarch64-linux-gnu:%s/usr/lib/aarch64-linux-gnu:%s/lib64:%s/usr/lib64:%s/lib:%s/usr/lib:",
             lower, lower, lower, lower, lower, lower);
  } else if (root && root[0] != '\0') {
    snprintf(out + strlen(out), out_sz - strlen(out),
             "%s/lib/aarch64-linux-gnu:%s/usr/lib/aarch64-linux-gnu:%s/lib64:%s/usr/lib64:%s/lib:%s/usr/lib:",
             root, root, root, root, root, root);
  }
  size_t len = strlen(out);
  if (len > 0 && out[len - 1] == ':') out[len - 1] = '\0';
}
#endif

int main(int argc, char **argv, char **envp) {
#ifndef __aarch64__
  (void)argc;
  (void)argv;
  (void)envp;
  fprintf(stderr, "kexec: la ejecución userland ELF64 requiere arquitectura aarch64.\n");
  return ENOTSUP;
#else
  if (argc < 2) {
    fprintf(stderr, "Uso: %s <ruta_elf64> [args...]\n", argv[0]);
    return 2;
  }

  const char *target_path = NULL;
  const char *explicit_vpath = NULL;
  const char *cli_lower = NULL;
  const char *cli_upper = NULL;
  const char *cli_root = NULL;
  const char *cli_fake_root = NULL;
  int guest_arg_start = 1;

  if (strcmp(argv[1], "--kexec-bin") == 0) {
    int i = 1;
    while (i < argc) {
      if (strcmp(argv[i], "--kexec-bin") == 0 && i + 1 < argc) {
        target_path = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--kexec-vpath") == 0 && i + 1 < argc) {
        explicit_vpath = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--kexec-lower") == 0 && i + 1 < argc) {
        cli_lower = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--kexec-upper") == 0 && i + 1 < argc) {
        cli_upper = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--kexec-root") == 0 && i + 1 < argc) {
        cli_root = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--kexec-fake-root") == 0 && i + 1 < argc) {
        cli_fake_root = argv[i + 1];
        i += 2;
      } else if (strcmp(argv[i], "--") == 0) {
        guest_arg_start = i + 1;
        break;
      } else {
        guest_arg_start = i;
        break;
      }
    }
  } else {
    target_path = argv[1];
    guest_arg_start = 1;
  }

  if (!target_path || target_path[0] == '\0' || guest_arg_start >= argc) {
    fprintf(stderr, "kexec: argumentos inválidos\n");
    return 2;
  }

  int trace = (getenv("KERNELIA_KEXEC_TRACE") != NULL);
  int disable_ptrace = (getenv("KERNELIA_NO_PTRACE") != NULL);
  const char *fake_root_env = cli_fake_root ? cli_fake_root : getenv("KERNELIA_FAKE_ROOT");
  int fake_root = (fake_root_env != NULL && strcmp(fake_root_env, "1") == 0);

  const char *env_lower = cli_lower ? cli_lower : getenv("KERNELIA_LOWER");
  const char *env_upper = cli_upper ? cli_upper : getenv("KERNELIA_UPPER");
  const char *env_root = cli_root ? cli_root : getenv("KERNELIA_ROOT");
  int has_vfs = ((env_lower && env_lower[0]) || (env_upper && env_upper[0]) ||
                 (env_root && env_root[0]));

  LoadedElf main_elf;
  if (load_elf64(target_path, &main_elf, 0) != 0) {
    return 126;
  }
  g_main_base = main_elf.base_addr;
  g_main_end = main_elf.span_end;

  LoadedElf interp_elf;
  uintptr_t entry_addr = main_elf.entry;
  uintptr_t at_base = 0;

  if (main_elf.has_interp) {
    char resolved_interp[512];
    if (resolve_cartridge_path_cfg(main_elf.interp, env_upper, env_lower, env_root,
                                   resolved_interp, sizeof(resolved_interp)) != 0) {
      fprintf(stderr, "kexec: intérprete %s no encontrado en cartucho ni en host\n", main_elf.interp);
      return 127;
    }
    if (load_elf64(resolved_interp, &interp_elf, 1) != 0) {
      return 127;
    }
    g_interp_base = interp_elf.base_addr;
    g_interp_end = interp_elf.span_end;
    entry_addr = interp_elf.entry;
    at_base = interp_elf.load_bias;
  }

  size_t stack_sz = 4 * 1024 * 1024;
  void *stack_mem = mmap(NULL, stack_sz, PROT_READ | PROT_WRITE,
                         MAP_PRIVATE | MAP_ANONYMOUS | MAP_STACK, -1, 0);
  if (stack_mem == MAP_FAILED) {
    fprintf(stderr, "kexec: mmap stack falló: %s\n", strerror(errno));
    return 126;
  }
  g_stack_base = (uintptr_t)stack_mem;
  g_stack_end = (uintptr_t)stack_mem + stack_sz;

  uintptr_t sp = g_stack_end;

  sp -= 16;
  uint8_t *rand_bytes = (uint8_t *)sp;
  for (int i = 0; i < 16; i++) rand_bytes[i] = (uint8_t)(0xA5 ^ (i * 17) ^ (uint8_t)getpid());
  int urand_fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
  if (urand_fd >= 0) {
    ssize_t rn = read(urand_fd, rand_bytes, 16);
    (void)rn;
    close(urand_fd);
  }

  char virtual_exe[512];
  if (explicit_vpath && explicit_vpath[0] != '\0') {
    snprintf(virtual_exe, sizeof(virtual_exe), "%s", explicit_vpath);
  } else {
    derive_virtual_exe(target_path, virtual_exe, sizeof(virtual_exe));
  }

  size_t execfn_len = strlen(virtual_exe) + 1;
  sp -= execfn_len;
  char *execfn_ptr = (char *)sp;
  memcpy(execfn_ptr, virtual_exe, execfn_len);

  char ld_path_val[2048];
  if (has_vfs && !disable_ptrace) {
    snprintf(ld_path_val, sizeof(ld_path_val),
             "/lib/aarch64-linux-gnu:/usr/lib/aarch64-linux-gnu:/lib64:/usr/lib64:/lib:/usr/lib:/usr/local/lib");
  } else {
    build_cartridge_ld_library_path_cfg(env_upper, env_lower, env_root,
                                        ld_path_val, sizeof(ld_path_val));
  }
  char *injected_ld = NULL;
  int has_ld_path = (getenv("LD_LIBRARY_PATH") != NULL);
  if (!has_ld_path && ld_path_val[0] != '\0') {
    size_t need = strlen("LD_LIBRARY_PATH=") + strlen(ld_path_val) + 1;
    sp -= need;
    injected_ld = (char *)sp;
    snprintf(injected_ld, need, "LD_LIBRARY_PATH=%s", ld_path_val);
  }

  char *injected_preload = NULL;
  int is_glibc_interp = (main_elf.has_interp && strstr(main_elf.interp, "ld-linux") != NULL);
  if (is_glibc_interp && getenv("LD_PRELOAD") == NULL) {
    static const char *const kPatchCandidates[3] = {
      "/lib/libkpatch_glibc.so",
      "/lib/aarch64-linux-gnu/libkpatch_glibc.so",
      "/usr/lib/libkpatch_glibc.so",
    };
    char kpatch_phys[512];
    for (int ci = 0; ci < 3; ci++) {
      if (resolve_cartridge_path_cfg(kPatchCandidates[ci], env_upper, env_lower, env_root,
                                     kpatch_phys, sizeof(kpatch_phys)) == 0) {
        const char *preload_val = (has_vfs && !disable_ptrace) ? kPatchCandidates[ci] : kpatch_phys;
        size_t need = strlen("LD_PRELOAD=") + strlen(preload_val) + 1;
        sp -= need;
        injected_preload = (char *)sp;
        snprintf(injected_preload, need, "LD_PRELOAD=%s", preload_val);
        break;
      }
    }
  }

  int target_argc = argc - guest_arg_start;
  char **target_argv = &argv[guest_arg_start];

  int envc = 0;
  while (envp && envp[envc] != NULL) envc++;
  int extra_env = (injected_ld ? 1 : 0) + (injected_preload ? 1 : 0);

  uintptr_t guest_uid = fake_root ? 0 : (uintptr_t)getuid();
  uintptr_t guest_euid = fake_root ? 0 : (uintptr_t)geteuid();
  uintptr_t guest_gid = fake_root ? 0 : (uintptr_t)getgid();
  uintptr_t guest_egid = fake_root ? 0 : (uintptr_t)getegid();

  typedef struct { uintptr_t a_type; uintptr_t a_val; } AuxEntry;
  AuxEntry auxv[] = {
      {AT_PHDR, main_elf.phdr_addr},
      {AT_PHENT, main_elf.phentsize},
      {AT_PHNUM, main_elf.phnum},
      {AT_PAGESZ, (uintptr_t)sysconf(_SC_PAGESIZE)},
      {AT_HWCAP, (uintptr_t)getauxval(AT_HWCAP)},
      {AT_HWCAP2, (uintptr_t)getauxval(AT_HWCAP2)},
      {AT_BASE, at_base},
      {AT_FLAGS, 0},
      {AT_ENTRY, main_elf.entry},
      {AT_UID, guest_uid},
      {AT_EUID, guest_euid},
      {AT_GID, guest_gid},
      {AT_EGID, guest_egid},
      {AT_SECURE, 0},
      {AT_CLKTCK, 100},
      {AT_RANDOM, (uintptr_t)rand_bytes},
      {AT_EXECFN, (uintptr_t)execfn_ptr},
      {AT_NULL, 0},
  };
  size_t aux_count = sizeof(auxv) / sizeof(auxv[0]);

  size_t ptr_slots = 1 /* argc */ + (size_t)target_argc + 1 + (size_t)(envc + extra_env) + 1 + aux_count * 2;
  sp = (sp - ptr_slots * sizeof(uintptr_t)) & ~((uintptr_t)0xF);

  uintptr_t *p = (uintptr_t *)sp;
  *p++ = (uintptr_t)target_argc;
  for (int i = 0; i < target_argc; i++) *p++ = (uintptr_t)target_argv[i];
  *p++ = 0;
  for (int i = 0; i < envc; i++) *p++ = (uintptr_t)envp[i];
  if (injected_ld) *p++ = (uintptr_t)injected_ld;
  if (injected_preload) *p++ = (uintptr_t)injected_preload;
  *p++ = 0;
  for (size_t i = 0; i < aux_count; i++) {
    *p++ = auxv[i].a_type;
    *p++ = auxv[i].a_val;
  }

  int already_traced = is_already_ptraced();
  int use_ptrace = 0;

  if (!disable_ptrace && !already_traced && (main_elf.has_interp || has_vfs || trace)) {
    KexecSupervisorConfig cfg;
    memset(&cfg, 0, sizeof(cfg));
    cfg.main_base = g_main_base;
    cfg.main_end = g_main_end;
    cfg.interp_base = g_interp_base;
    cfg.interp_end = g_interp_end;

    ssize_t exe_len = readlink("/proc/self/exe", cfg.self_kexec_path, sizeof(cfg.self_kexec_path) - 1);
    if (exe_len > 0) {
      cfg.self_kexec_path[exe_len] = '\0';
    } else {
      snprintf(cfg.self_kexec_path, sizeof(cfg.self_kexec_path), "%s", argv[0]);
    }
    snprintf(cfg.initial_virtual_exe, sizeof(cfg.initial_virtual_exe), "%s", virtual_exe);
    if (env_lower) {
      snprintf(cfg.raw_lower_dir, sizeof(cfg.raw_lower_dir), "%s", env_lower);
      resolve_canon_dir(env_lower, cfg.lower_dir, sizeof(cfg.lower_dir));
    }
    if (env_upper) {
      snprintf(cfg.raw_upper_dir, sizeof(cfg.raw_upper_dir), "%s", env_upper);
      resolve_canon_dir(env_upper, cfg.upper_dir, sizeof(cfg.upper_dir));
    }
    if (env_root) {
      snprintf(cfg.raw_root_dir, sizeof(cfg.raw_root_dir), "%s", env_root);
      resolve_canon_dir(env_root, cfg.root_dir, sizeof(cfg.root_dir));
    }
    cfg.has_cow = (cfg.lower_dir[0] != '\0' && cfg.upper_dir[0] != '\0' &&
                   strcmp(cfg.lower_dir, cfg.upper_dir) != 0);
    cfg.has_vfs = has_vfs;
    cfg.fake_root = fake_root;
    cfg.trace_errors = trace;
    cfg.host_uid = getuid();
    cfg.host_gid = getgid();
    const char *xray_env = getenv("KERNELIA_XRAY_PATH");
    if (xray_env && xray_env[0] != '\0') {
      snprintf(cfg.telemetry_path, sizeof(cfg.telemetry_path), "%s", xray_env);
    }
    const char *sock_env = getenv("KERNELIA_SOCK_DIR");
    if (sock_env && sock_env[0] != '\0') {
      snprintf(cfg.sock_dir, sizeof(cfg.sock_dir), "%s", sock_env);
    }

    fflush(NULL);
    pid_t child = fork();
    if (child > 0) {
      return kexec_run_ptrace_supervisor(child, &cfg);
    } else if (child == 0) {
      if (ptrace(PTRACE_TRACEME, 0, NULL, NULL) == 0) {
        raise(SIGSTOP);
        use_ptrace = 1;
      } else if (trace) {
        fprintf(stderr, "KEXEC_PTRACE TRACEME falló: %s\n", strerror(errno));
      }
    }
  } else if (already_traced) {
    use_ptrace = 1;
  }

  install_crash_handlers();

  if (use_ptrace) {
    // Signal supervisor that host linker64/kexec setup finished and guest ELF execution begins.
    syscall(__NR_faccessat, AT_FDCWD, "/__kernelia_guest_enter__", F_OK, 0);
  }

  __asm__ volatile(
      "mov sp, %0\n"
      "mov x0, #0\n"
      "br %1\n"
      :
      : "r"(sp), "r"(entry_addr)
      : "x0", "memory");
  return 127;
#endif
}
