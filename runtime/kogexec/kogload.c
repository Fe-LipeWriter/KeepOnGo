// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
/*
 * kogload — carregador ELF em espaço de usuário para executáveis ESTÁTICOS (ET_EXEC / static-pie).
 *
 * linker64 e ld-musl só carregam programas dinâmicos. Binários estáticos (ex.: Codex,
 * codex-code-mode-host) gravados no diretório do app não podem ser executados via execve (W^X),
 * mas mmap(PROT_EXEC) do arquivo é permitido. Então: mapeamos os PT_LOAD, montamos uma pilha nova
 * (argc/argv/envp/auxv) e saltamos para o entry point.
 *
 * Além disso, quando iniciado fora de um tracer (KOG_TRACED != 1), instala um filtro seccomp
 * mínimo (apenas readlinkat + execve/execveat) sob ptrace para:
 *  1. Falsificar readlinkat("/proc/self/exe") com KOG_SELF_EXE (permite que binários estáticos
 *     localizem binários irmãos como codex-code-mode-host e codex-package.json).
 *  2. Redirecionar execve/execveat de binários em KOG_PREFIX via linker64/kogload/ld-musl,
 *     contornando o bloqueio W^X mesmo em processos estáticos sem LD_PRELOAD.
 */
#define _GNU_SOURCE
#include <asm/ptrace.h>
#include <elf.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/elf.h>
#include <linux/filter.h>
#include <linux/seccomp.h>
#include <signal.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <sys/prctl.h>
#include <sys/ptrace.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <sys/wait.h>
#include <unistd.h>

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

#define LINKER "/system/bin/linker64"
#define TERMUX_PREFIX "/data/data/com.termux/files/usr"
#define MAX_PROCS 512

extern char **environ;

static void die(const char *m, const char *p) {
    fprintf(stderr, "kogload: %s: %s\n", p ? p : "", m);
    _exit(127);
}

static int prot_of(uint32_t f) {
    return (f & PF_R ? PROT_READ : 0) | (f & PF_W ? PROT_WRITE : 0) | (f & PF_X ? PROT_EXEC : 0);
}

/* ───────────────────────── tracer seccomp + ptrace ───────────────────────── */

typedef struct {
    pid_t pid;
    char self_exe[PATH_MAX];
    char pending_exe[PATH_MAX];
    int in_readlink_exit;
    uint64_t rl_buf;
    uint64_t rl_size;
    int seen_initial_stop;
} ProcState;

static ProcState procs[MAX_PROCS];
static pid_t g_root_pid = -1;
static char g_kogload_path[PATH_MAX];

static ProcState *proc_get(pid_t pid) {
    for (int i = 0; i < MAX_PROCS; i++) if (procs[i].pid == pid) return &procs[i];
    return NULL;
}

static ProcState *proc_add(pid_t pid, const char *exe) {
    ProcState *p = proc_get(pid);
    if (!p) {
        for (int i = 0; i < MAX_PROCS; i++) {
            if (procs[i].pid == 0) { p = &procs[i]; break; }
        }
    }
    if (!p) return NULL;
    memset(p, 0, sizeof *p);
    p->pid = pid;
    if (exe) snprintf(p->self_exe, sizeof p->self_exe, "%s", exe);
    return p;
}

static void proc_del(pid_t pid) {
    ProcState *p = proc_get(pid);
    if (p) p->pid = 0;
}

static int vm_read(pid_t pid, uint64_t addr, void *buf, size_t len) {
    struct iovec local = { .iov_base = buf, .iov_len = len };
    struct iovec remote = { .iov_base = (void *)(uintptr_t)addr, .iov_len = len };
    return process_vm_readv(pid, &local, 1, &remote, 1, 0) == (ssize_t)len ? 0 : -1;
}

static int vm_write(pid_t pid, uint64_t addr, const void *buf, size_t len) {
    struct iovec local = { .iov_base = (void *)buf, .iov_len = len };
    struct iovec remote = { .iov_base = (void *)(uintptr_t)addr, .iov_len = len };
    return process_vm_writev(pid, &local, 1, &remote, 1, 0) == (ssize_t)len ? 0 : -1;
}

static int vm_read_str(pid_t pid, uint64_t addr, char *out, size_t max) {
    if (!addr || max == 0) return -1;
    size_t off = 0;
    while (off < max - 1) {
        size_t chunk = max - 1 - off;
        if (chunk > 256) chunk = 256;
        struct iovec local = { .iov_base = out + off, .iov_len = chunk };
        struct iovec remote = { .iov_base = (void *)(uintptr_t)(addr + off), .iov_len = chunk };
        ssize_t n = process_vm_readv(pid, &local, 1, &remote, 1, 0);
        if (n <= 0) {
            if (off == 0) return -1;
            break;
        }
        for (ssize_t i = 0; i < n; i++) {
            if (out[off + i] == '\0') return 0;
        }
        off += (size_t)n;
    }
    out[max - 1] = '\0';
    return 0;
}

static int is_system_path(const char *p) {
    static const char *sys[] = {"/system/", "/apex/", "/vendor/", "/product/", "/odm/", "/data/app/", NULL};
    char rp[PATH_MAX];
    if (!realpath(p, rp)) return 0;
    for (int i = 0; sys[i]; i++) if (strncmp(rp, sys[i], strlen(sys[i])) == 0) return 1;
    return 0;
}

static void rewrite_termux_path(const char *in, char *out) {
    const char *pre = getenv("KOG_PREFIX");
    size_t tl = strlen(TERMUX_PREFIX);
    if (pre && strncmp(in, TERMUX_PREFIX, tl) == 0 && (in[tl] == '/' || in[tl] == 0)) {
        snprintf(out, PATH_MAX, "%s%s", pre, in + tl);
        return;
    }
    const char *base = NULL;
    if (strncmp(in, "/usr/bin/", 9) == 0) base = in + 9;
    else if (strncmp(in, "/bin/", 5) == 0) base = in + 5;
    if (base && access(in, F_OK) != 0) {
        if (pre) { snprintf(out, PATH_MAX, "%s/bin/%s", pre, base); if (access(out, F_OK) == 0) return; }
        snprintf(out, PATH_MAX, "/system/bin/%s", base);
        return;
    }
    snprintf(out, PATH_MAX, "%s", in);
}

/* Classifica ELF: 0 = não ELF, 1 = estático, 2 = dinâmico bionic, 3 = dinâmico musl */
static int classify_elf(const char *p) {
    int fd = open(p, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    Elf64_Ehdr eh;
    if (read(fd, &eh, sizeof eh) != sizeof eh || memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0) { close(fd); return 0; }
    if (eh.e_phnum == 0 || eh.e_phnum > 64) { close(fd); return 0; }
    Elf64_Phdr ph[64];
    if (pread(fd, ph, sizeof(Elf64_Phdr) * eh.e_phnum, eh.e_phoff) != (ssize_t)(sizeof(Elf64_Phdr) * eh.e_phnum)) { close(fd); return 0; }
    int kind = 1;
    for (int i = 0; i < eh.e_phnum; i++) {
        if (ph[i].p_type == PT_INTERP && ph[i].p_filesz > 0 && ph[i].p_filesz < 256) {
            char interp[256] = {0};
            if (pread(fd, interp, ph[i].p_filesz, ph[i].p_offset) > 0 && strstr(interp, "musl")) kind = 3;
            else kind = 2;
            break;
        }
    }
    close(fd);
    return kind;
}

static void handle_exec_seccomp(pid_t pid, ProcState *ps, struct user_pt_regs *regs, int is_execveat) {
    uint64_t path_reg = is_execveat ? regs->regs[1] : regs->regs[0];
    uint64_t argv_reg = is_execveat ? regs->regs[2] : regs->regs[1];
    uint64_t envp_reg = is_execveat ? regs->regs[3] : regs->regs[2];

    char orig_prog[PATH_MAX];
    if (vm_read_str(pid, path_reg, orig_prog, sizeof orig_prog) < 0) return;
    if (orig_prog[0] != '/' && is_execveat) return; /* relativo a dirfd não-CWD: deixa passar */

    char prog[PATH_MAX];
    rewrite_termux_path(orig_prog, prog);
    if (access(prog, F_OK) != 0) return;
    if (is_system_path(prog)) return;

    char rp[PATH_MAX];
    if (!realpath(prog, rp)) snprintf(rp, sizeof rp, "%s", prog);
    if (is_system_path(rp)) return;

    /* Lê argv do tracee */
    char *orig_argv[256]; int argc = 0;
    while (argc < 250) {
        uint64_t ptr = 0;
        if (vm_read(pid, argv_reg + (uint64_t)argc * 8, &ptr, 8) < 0 || !ptr) break;
        char buf[4096];
        if (vm_read_str(pid, ptr, buf, sizeof buf) < 0) break;
        orig_argv[argc++] = strdup(buf);
    }

    int kind = classify_elf(rp);
    char interp_buf[PATH_MAX] = {0}, interp_arg[PATH_MAX] = {0};
    int has_shebang = 0;
    if (kind == 0) {
        /* Verifica shebang #! */
        int fd = open(rp, O_RDONLY | O_CLOEXEC);
        if (fd >= 0) {
            char head[512] = {0};
            ssize_t n = read(fd, head, sizeof head - 1);
            close(fd);
            if (n > 2 && head[0] == '#' && head[1] == '!') {
                char *nl = strpbrk(head, "\r\n");
                if (nl) *nl = 0;
                char *s = head + 2;
                while (*s == ' ' || *s == '\t') s++;
                char *sp = strpbrk(s, " \t");
                if (sp) { *sp++ = 0; while (*sp == ' ' || *sp == '\t') sp++; if (*sp) snprintf(interp_arg, sizeof interp_arg, "%s", sp); }
                rewrite_termux_path(s, interp_buf);
                if (!realpath(interp_buf, rp)) snprintf(rp, sizeof rp, "%s", interp_buf);
                kind = classify_elf(rp);
                has_shebang = 1;
            }
        }
    }

    if (kind == 0 && !has_shebang) {
        for (int i = 0; i < argc; i++) free(orig_argv[i]);
        return;
    }

    const char *new_prog = rp;
    const char *new_argv[268]; int na = 0;
    const char *musl_ldso = getenv("KOG_MUSL_LDSO");
    const char *musl_lib = getenv("KOG_MUSL_LIBPATH");
    const char *hook_musl = getenv("KOG_HOOK_MUSL");

    if (is_system_path(rp)) {
        new_prog = rp;
        new_argv[na++] = rp;
        if (has_shebang && interp_arg[0]) new_argv[na++] = interp_arg;
        if (has_shebang) new_argv[na++] = prog;
        for (int i = 1; i < argc && na < 266; i++) new_argv[na++] = orig_argv[i];
    } else if (kind == 1 && g_kogload_path[0]) {
        new_prog = LINKER;
        new_argv[na++] = LINKER;
        new_argv[na++] = g_kogload_path;
        new_argv[na++] = rp;
        for (int i = 1; i < argc && na < 266; i++) new_argv[na++] = orig_argv[i];
    } else if (kind == 3 && musl_ldso && access(musl_ldso, F_OK) == 0) {
        new_prog = LINKER;
        new_argv[na++] = LINKER;
        new_argv[na++] = musl_ldso;
        if (musl_lib) { new_argv[na++] = "--library-path"; new_argv[na++] = musl_lib; }
        if (hook_musl && access(hook_musl, F_OK) == 0) { new_argv[na++] = "--preload"; new_argv[na++] = hook_musl; }
        new_argv[na++] = rp;
        if (has_shebang && interp_arg[0]) new_argv[na++] = interp_arg;
        if (has_shebang) new_argv[na++] = prog;
        for (int i = 1; i < argc && na < 266; i++) new_argv[na++] = orig_argv[i];
    } else {
        new_prog = LINKER;
        new_argv[na++] = LINKER;
        new_argv[na++] = rp;
        if (has_shebang && interp_arg[0]) new_argv[na++] = interp_arg;
        if (has_shebang) new_argv[na++] = prog;
        for (int i = 1; i < argc && na < 266; i++) new_argv[na++] = orig_argv[i];
    }
    new_argv[na] = NULL;

    /* Serializa apenas new_prog + new_argv abaixo do SP (mantém envp original para caber em pilhas vfork pequenas) */
    size_t total_str = strlen(new_prog) + 1;
    for (int i = 0; i < na; i++) total_str += strlen(new_argv[i]) + 1;
    size_t ptrs_sz = (size_t)(na + 1) * 8;
    size_t blob_sz = (ptrs_sz + total_str + 31) & ~(size_t)15;
    if (blob_sz < 4096) {
        uint8_t *blob = calloc(1, blob_sz);
        if (blob) {
            uint64_t base = (regs->sp - blob_sz - 128) & ~(uint64_t)15;
            uint64_t *ptrs = (uint64_t *)blob;
            size_t str_off = ptrs_sz;
            uint64_t prog_remote = base + str_off;
            size_t l = strlen(new_prog) + 1;
            memcpy(blob + str_off, new_prog, l); str_off += l;

            int k = 0;
            uint64_t argv_remote = base + (uint64_t)k * 8;
            for (int i = 0; i < na; i++) {
                ptrs[k++] = base + str_off;
                l = strlen(new_argv[i]) + 1;
                memcpy(blob + str_off, new_argv[i], l); str_off += l;
            }
            ptrs[k++] = 0;

            if (vm_write(pid, base, blob, blob_sz) == 0) {
                if (is_execveat) {
                    regs->regs[8] = SYS_execve;
                    regs->regs[2] = envp_reg;
                }
                regs->regs[0] = prog_remote;
                regs->regs[1] = argv_remote;
                struct iovec iov = { .iov_base = regs, .iov_len = sizeof *regs };
                ptrace(PTRACE_SETREGSET, pid, (void *)(uintptr_t)NT_PRSTATUS, &iov);
                snprintf(ps->pending_exe, sizeof ps->pending_exe, "%s", rp);
            }
            free(blob);
        }
    }

    for (int i = 0; i < argc; i++) free(orig_argv[i]);
}

static void forward_sig(int sig) {
    if (g_root_pid > 0) kill(g_root_pid, sig);
}

static void run_tracer(pid_t root_pid, const char *root_exe) {
    g_root_pid = root_pid;
    signal(SIGTERM, forward_sig);
    signal(SIGINT, forward_sig);
    signal(SIGHUP, forward_sig);

    int devnull = open("/dev/null", O_RDWR);
    if (devnull >= 0) { dup2(devnull, 0); dup2(devnull, 1); if (devnull > 2) close(devnull); }

    int st = 0;
    waitpid(root_pid, &st, 0);
    ptrace(PTRACE_SETOPTIONS, root_pid, 0,
        PTRACE_O_TRACESECCOMP | PTRACE_O_TRACECLONE | PTRACE_O_TRACEFORK |
        PTRACE_O_TRACEVFORK | PTRACE_O_TRACEEXEC | PTRACE_O_EXITKILL | PTRACE_O_TRACESYSGOOD);

    ProcState *rp = proc_add(root_pid, root_exe);
    if (rp) rp->seen_initial_stop = 1;
    ptrace(PTRACE_CONT, root_pid, 0, 0);

    pid_t p;
    while ((p = waitpid(-1, &st, __WALL)) > 0) {
        if (WIFEXITED(st) || WIFSIGNALED(st)) {
            proc_del(p);
            if (p == root_pid) {
                if (WIFEXITED(st)) _exit(WEXITSTATUS(st));
                _exit(128 + WTERMSIG(st));
            }
            continue;
        }
        if (!WIFSTOPPED(st)) continue;

        ProcState *ps = proc_get(p);
        if (!ps) ps = proc_add(p, root_exe);
        int sig = WSTOPSIG(st);
        int ev = (st >> 16) & 0xff;

        if (ev == PTRACE_EVENT_CLONE || ev == PTRACE_EVENT_FORK || ev == PTRACE_EVENT_VFORK) {
            unsigned long npid = 0;
            ptrace(PTRACE_GETEVENTMSG, p, 0, &npid);
            if (npid > 0) proc_add((pid_t)npid, ps ? ps->self_exe : root_exe);
            ptrace(PTRACE_CONT, p, 0, 0);
        } else if (ev == PTRACE_EVENT_EXEC) {
            if (ps && ps->pending_exe[0]) {
                snprintf(ps->self_exe, sizeof ps->self_exe, "%s", ps->pending_exe);
                ps->pending_exe[0] = 0;
            }
            ptrace(PTRACE_CONT, p, 0, 0);
        } else if (ev == PTRACE_EVENT_SECCOMP) {
            struct user_pt_regs regs;
            struct iovec iov = { .iov_base = &regs, .iov_len = sizeof regs };
            if (ptrace(PTRACE_GETREGSET, p, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
                long nr = (long)regs.regs[8];
                if (nr == SYS_readlinkat && ps && ps->self_exe[0]) {
                    char pathname[256];
                    if (vm_read_str(p, regs.regs[1], pathname, sizeof pathname) == 0 &&
                        strcmp(pathname, "/proc/self/exe") == 0) {
                        ps->in_readlink_exit = 1;
                        ps->rl_buf = regs.regs[2];
                        ps->rl_size = regs.regs[3];
                        ptrace(PTRACE_SYSCALL, p, 0, 0);
                        continue;
                    }
                } else if ((nr == SYS_execve || nr == SYS_execveat) && ps) {
                    handle_exec_seccomp(p, ps, &regs, nr == SYS_execveat);
                }
            }
            ptrace(PTRACE_CONT, p, 0, 0);
        } else if (ps && ps->in_readlink_exit && (sig == (SIGTRAP | 0x80) || sig == SIGTRAP)) {
            ps->in_readlink_exit = 0;
            struct user_pt_regs regs;
            struct iovec iov = { .iov_base = &regs, .iov_len = sizeof regs };
            if (ptrace(PTRACE_GETREGSET, p, (void *)(uintptr_t)NT_PRSTATUS, &iov) == 0) {
                size_t len = strlen(ps->self_exe);
                if (len > ps->rl_size) len = (size_t)ps->rl_size;
                if (len > 0 && vm_write(p, ps->rl_buf, ps->self_exe, len) == 0) {
                    regs.regs[0] = (uint64_t)len;
                    ptrace(PTRACE_SETREGSET, p, (void *)(uintptr_t)NT_PRSTATUS, &iov);
                }
            }
            ptrace(PTRACE_CONT, p, 0, 0);
        } else {
            if (sig == SIGSTOP && ps && !ps->seen_initial_stop) {
                ps->seen_initial_stop = 1;
                sig = 0;
            }
            ptrace(PTRACE_CONT, p, 0, sig);
        }
    }
    _exit(0);
}

static void install_seccomp(void) {
    struct sock_filter f[] = {
        BPF_STMT(BPF_LD | BPF_W | BPF_ABS, offsetof(struct seccomp_data, nr)),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_readlinkat, 2, 0),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_execve, 1, 0),
        BPF_JUMP(BPF_JMP | BPF_JEQ | BPF_K, SYS_execveat, 0, 1),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_TRACE),
        BPF_STMT(BPF_RET | BPF_K, SECCOMP_RET_ALLOW),
    };
    struct sock_fprog prog = { .len = (unsigned short)(sizeof f / sizeof f[0]), .filter = f };
    prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0);
    prctl(PR_SET_SECCOMP, SECCOMP_MODE_FILTER, &prog);
}

/* ───────────────────────── carregador ELF estático ───────────────────────── */

int main(int argc, char **argv) {
    if (argc < 2) die("uso: kogload <programa> [args...]", "kogload");
    if (getenv("KOG_STATIC_LOADER")) snprintf(g_kogload_path, sizeof g_kogload_path, "%s", getenv("KOG_STATIC_LOADER"));
    else {
        ssize_t n = readlink("/proc/self/exe", g_kogload_path, sizeof g_kogload_path - 1);
        if (n > 0) g_kogload_path[n] = 0;
    }

    const char *path = argv[1];
    char **pargv = argv + 1;
    int pargc = argc - 1;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    char magic[4] = {0};
    if (fd >= 0 && (pread(fd, magic, 4, 0) != 4 || memcmp(magic, ELFMAG, SELFMAG) != 0)) { close(fd); fd = -1; }
    if (fd < 0 && getenv("KOG_SELF_EXE")) {
        path = getenv("KOG_SELF_EXE");
        fd = open(path, O_RDONLY | O_CLOEXEC);
        pargv = argv;
        pargc = argc;
    }
    if (fd < 0) die("não foi possível abrir", path);

    char real_exe[PATH_MAX];
    if (!realpath(path, real_exe)) snprintf(real_exe, sizeof real_exe, "%s", path);

    if (!getenv("KOG_TRACED")) {
        pid_t child = fork();
        if (child < 0) die("fork", path);
        if (child > 0) {
            close(fd);
            run_tracer(child, real_exe);
        }
        setenv("KOG_TRACED", "1", 1);
        ptrace(PTRACE_TRACEME, 0, 0, 0);
        raise(SIGSTOP);
        install_seccomp();
    }

    Elf64_Ehdr eh;
    if (pread(fd, &eh, sizeof eh, 0) != sizeof eh || memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0) die("não é ELF", path);
    if (eh.e_machine != EM_AARCH64) die("arquitetura não suportada", path);
    if (eh.e_phentsize != sizeof(Elf64_Phdr) || eh.e_phnum == 0 || eh.e_phnum > 64) die("cabeçalhos inválidos", path);
    Elf64_Phdr ph[64];
    if (pread(fd, ph, sizeof(Elf64_Phdr) * eh.e_phnum, eh.e_phoff) != (ssize_t)(sizeof(Elf64_Phdr) * eh.e_phnum)) die("leitura de phdr", path);

    uintptr_t pg = (uintptr_t)sysconf(_SC_PAGESIZE);
#define DOWN(x) ((x) & ~(pg - 1))
#define UP(x) (((x) + pg - 1) & ~(pg - 1))

    uintptr_t lo = UINTPTR_MAX, hi = 0;
    for (int i = 0; i < eh.e_phnum; i++) {
        if (ph[i].p_type == PT_INTERP) die("programa dinâmico (use linker64/ld-musl)", path);
        if (ph[i].p_type != PT_LOAD) continue;
        if (ph[i].p_filesz > ph[i].p_memsz) die("segmento ELF inválido", path);
        if (DOWN(ph[i].p_vaddr) < lo) lo = DOWN(ph[i].p_vaddr);
        if (UP(ph[i].p_vaddr + ph[i].p_memsz) > hi) hi = UP(ph[i].p_vaddr + ph[i].p_memsz);
    }
    if (lo >= hi || (hi - lo) > (2ULL << 30)) die("sem segmentos carregáveis", path);

    uintptr_t bias = 0;
    if (eh.e_type == ET_EXEC) {
        void *r = mmap((void *)lo, hi - lo, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (r == MAP_FAILED || (uintptr_t)r != lo) die("faixa de endereços ocupada", path);
    } else {
        void *r = mmap(NULL, hi - lo, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (r == MAP_FAILED) die("sem espaço de endereçamento", path);
        bias = (uintptr_t)r - lo;
    }

    for (int i = 0; i < eh.e_phnum; i++) {
        Elf64_Phdr *p = &ph[i];
        if (p->p_type != PT_LOAD) continue;
        int prot = prot_of(p->p_flags);
        uintptr_t seg = bias + p->p_vaddr, page = DOWN(seg);
        uintptr_t file_end = seg + p->p_filesz, mem_end = seg + p->p_memsz;
        if (p->p_filesz) {
            if (mmap((void *)page, UP(file_end) - page, prot | PROT_WRITE, MAP_PRIVATE | MAP_FIXED, fd,
                     DOWN(p->p_offset)) == MAP_FAILED)
                die("mmap do segmento falhou", path);
        }
        if (p->p_memsz > p->p_filesz) {
            uintptr_t zpage = UP(file_end);
            if (p->p_filesz && zpage > file_end) memset((void *)file_end, 0, (mem_end < zpage ? mem_end : zpage) - file_end);
            uintptr_t from = p->p_filesz ? zpage : page;
            if (UP(mem_end) > from &&
                mmap((void *)from, UP(mem_end) - from, prot | PROT_WRITE, MAP_PRIVATE | MAP_FIXED | MAP_ANONYMOUS, -1, 0) == MAP_FAILED)
                die("mmap do bss falhou", path);
        }
        mprotect((void *)page, UP(mem_end) - page, prot);
    }
    close(fd);

    uintptr_t phdr_addr = 0;
    for (int i = 0; i < eh.e_phnum; i++)
        if (ph[i].p_type == PT_PHDR) phdr_addr = bias + ph[i].p_vaddr;
    if (!phdr_addr)
        for (int i = 0; i < eh.e_phnum; i++)
            if (ph[i].p_type == PT_LOAD && ph[i].p_offset == 0) { phdr_addr = bias + ph[i].p_vaddr + eh.e_phoff; break; }

    Elf64_auxv_t aux[64];
    int an = 0;
    int afd = open("/proc/self/auxv", O_RDONLY | O_CLOEXEC);
    if (afd >= 0) {
        ssize_t n = read(afd, aux, sizeof aux - sizeof(Elf64_auxv_t));
        close(afd);
        an = n > 0 ? (int)(n / sizeof(Elf64_auxv_t)) : 0;
    }
    int have_execfn = 0;
    for (int i = 0; i < an; i++) {
        switch (aux[i].a_type) {
        case AT_PHDR: aux[i].a_un.a_val = phdr_addr; break;
        case AT_PHENT: aux[i].a_un.a_val = sizeof(Elf64_Phdr); break;
        case AT_PHNUM: aux[i].a_un.a_val = eh.e_phnum; break;
        case AT_ENTRY: aux[i].a_un.a_val = bias + eh.e_entry; break;
        case AT_BASE: aux[i].a_un.a_val = 0; break;
        case AT_EXECFN: aux[i].a_un.a_val = (uintptr_t)path; have_execfn = 1; break;
        }
        if (aux[i].a_type == AT_NULL) { an = i; break; }
    }
    if (!have_execfn && an < 62) { aux[an].a_type = AT_EXECFN; aux[an].a_un.a_val = (uintptr_t)path; an++; }
    aux[an].a_type = AT_NULL; aux[an].a_un.a_val = 0; an++;

    int nargc = pargc, nenv = 0;
    while (environ && environ[nenv]) nenv++;
    size_t stack_size = 8 << 20;
    char *st = mmap(NULL, stack_size, PROT_READ | PROT_WRITE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_STACK, -1, 0);
    if (st == MAP_FAILED) die("sem memória para a pilha", path);
    size_t words = 1 + (size_t)nargc + 1 + (size_t)nenv + 1 + (size_t)an * 2;
    uintptr_t *sp = (uintptr_t *)(((uintptr_t)(st + stack_size) - words * 8 - 64) & ~(uintptr_t)15);
    size_t k = 0;
    sp[k++] = (uintptr_t)nargc;
    for (int i = 0; i < pargc; i++) sp[k++] = (uintptr_t)pargv[i];
    sp[k++] = 0;
    for (int i = 0; i < nenv; i++) sp[k++] = (uintptr_t)environ[i];
    sp[k++] = 0;
    for (int i = 0; i < an; i++) { sp[k++] = aux[i].a_type; sp[k++] = aux[i].a_un.a_val; }

    uintptr_t entry = bias + eh.e_entry;
    __asm__ volatile("mov sp, %0\n"
                     "mov x0, xzr\n"
                     "mov x29, xzr\n"
                     "mov x30, xzr\n"
                     "br %1\n" ::"r"(sp), "r"(entry) : "memory");
    __builtin_unreachable();
}
