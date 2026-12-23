// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
/*
 * kogexec — hook de exec via LD_PRELOAD para Android 10+ (W^X).
 *
 * O SELinux nega execve() de arquivos em /data/data/<app> (app_data_file) para apps
 * com targetSdk >= 29, mas permite que /system/bin/linker64 carregue esses ELFs.
 * Este hook:
 *  1. Reescreve execve(prog) -> execve("/system/bin/linker64", [prog, args...]) para ELFs fora de /system.
 *  2. Interpreta shebangs (#!) e reescreve caminhos do Termux (/data/data/com.termux/files/usr) para KOG_PREFIX.
 *  3. Mantém LD_PRELOAD/LD_LIBRARY_PATH nos filhos mesmo se o programa limpar o ambiente.
 *  4. Falsifica readlink("/proc/self/exe"), que sob linker64 apontaria para o linker (rustc, java e clang usam isso).
 *  5. Binários musl (ex.: Claude Code linux-arm64-musl) rodam via KOG_MUSL_LDSO --preload KOG_HOOK_MUSL; este mesmo
 *     arquivo compilado contra musl é o hook dentro deles, que devolve LD_PRELOAD=KOG_HOOK_BIONIC aos filhos bionic.
 *
 * Variáveis: KOG_PREFIX, KOG_HOOK_BIONIC, KOG_HOOK_MUSL, KOG_MUSL_LDSO, KOG_MUSL_LIBPATH, KOG_STATIC_LOADER.
 */
#define _GNU_SOURCE
#include <dlfcn.h>
#include <elf.h>
#include <stdio.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdlib.h>
#include <string.h>
#include <sys/syscall.h>
#include <unistd.h>

#define LINKER "/system/bin/linker64"
#define TERMUX_PREFIX "/data/data/com.termux/files/usr"
#define MAX_ARGS 4096

extern char **environ;
static char self_exe[PATH_MAX];
static char saved_preload[PATH_MAX + 16];
static char saved_libpath[4 * PATH_MAX];

/* O executável real é um loader (linker64 do bionic, ou ld-musl)? Então o programa é argv[0]. */
static int is_linker(const char *p) {
    size_t l = strlen(p);
    if (l >= 9 && strcmp(p + l - 9, "/linker64") == 0) return 1; /* /system/bin ou /apex/... */
    const char *b = strrchr(p, '/');
    b = b ? b + 1 : p;
    return strncmp(b, "ld-musl", 7) == 0 || strcmp(b, "libldmusl.so") == 0;
}

/* bionic, como a glibc, passa argc/argv/envp aos construtores. */
__attribute__((constructor)) static void kog_init(int argc, char **argv, char **envp) {
    (void)envp;
    const char *s = getenv("KOG_SELF_EXE");
    if (s) strncpy(self_exe, s, sizeof self_exe - 1);
    else if (argc > 0 && argv && argv[0]) {
        /* Iniciado como "linker64 prog" sem passar pelo hook: deduz o programa de argv[0]. */
        char real[PATH_MAX];
        ssize_t n = syscall(SYS_readlinkat, AT_FDCWD, "/proc/self/exe", real, sizeof real - 1);
        if (n > 0) { real[n] = 0; if (is_linker(real)) {
            char *(*rp)(const char *, char *) = (char *(*)(const char *, char *))dlsym(RTLD_NEXT, "realpath");
            if (!rp || !rp(argv[0], self_exe)) strncpy(self_exe, argv[0], sizeof self_exe - 1);
        } }
    }
    const char *p = getenv("LD_PRELOAD");
    if (p) { strcpy(saved_preload, "LD_PRELOAD="); strncat(saved_preload, p, PATH_MAX); }
    const char *l = getenv("LD_LIBRARY_PATH");
    if (l) { strcpy(saved_libpath, "LD_LIBRARY_PATH="); strncat(saved_libpath, l, sizeof saved_libpath - 20); }
}

static int raw_execve(const char *p, char *const a[], char *const e[]) {
    return (int)syscall(SYS_execve, p, a, e);
}

static int file_exists(const char *p) { return syscall(SYS_faccessat, AT_FDCWD, p, F_OK, 0) == 0; }

/* Mapeia caminhos de Termux e /usr/bin, /bin para o prefixo do KeepOnGo. */
static void rewrite_path(const char *in, char *out) {
    const char *pre = getenv("KOG_PREFIX");
    size_t tl = strlen(TERMUX_PREFIX);
    if (pre && strncmp(in, TERMUX_PREFIX, tl) == 0 && (in[tl] == '/' || in[tl] == 0)) {
        snprintf(out, PATH_MAX, "%s%s", pre, in + tl);
        return;
    }
    const char *base = NULL;
    if (strncmp(in, "/usr/bin/", 9) == 0) base = in + 9;
    else if (strncmp(in, "/bin/", 5) == 0) base = in + 5;
    if (base && !file_exists(in)) {
        if (pre) { snprintf(out, PATH_MAX, "%s/bin/%s", pre, base); if (file_exists(out)) return; }
        snprintf(out, PATH_MAX, "/system/bin/%s", base);
        return;
    }
    snprintf(out, PATH_MAX, "%s", in);
}

static int is_system(const char *p) {
    /* /data/app: nativeLibraryDir de APKs instalados, onde o exec direto é permitido. */
    static const char *sys[] = {"/system/", "/apex/", "/vendor/", "/product/", "/odm/", "/data/app/", NULL};
    char rp[PATH_MAX];
    if (!realpath(p, rp)) return 0;
    for (int i = 0; sys[i]; i++) if (strncmp(rp, sys[i], strlen(sys[i])) == 0) return 1;
    return 0;
}

/*
 * Copia envp: troca KOG_SELF_EXE e define LD_PRELOAD conforme o alvo
 * (hook bionic para programas bionic; nenhum para musl, que recebe o hook por --preload).
 */
static char **fix_env(char *const envp[], const char *exe, const char *preload, char *selfbuf, char *prebuf) {
    size_t n = 0;
    while (envp && envp[n]) n++;
    char **out = malloc((n + 4) * sizeof(char *));
    if (!out) return (char **)envp;
    size_t j = 0; int has_lib = 0;
    for (size_t i = 0; i < n; i++) {
        if (strncmp(envp[i], "KOG_SELF_EXE=", 13) == 0) continue;
        if (strncmp(envp[i], "LD_PRELOAD=", 11) == 0) continue;
        if (strncmp(envp[i], "LD_LIBRARY_PATH=", 16) == 0) has_lib = 1;
        out[j++] = envp[i];
    }
    if (preload && *preload) { snprintf(prebuf, PATH_MAX + 16, "LD_PRELOAD=%s", preload); out[j++] = prebuf; }
    if (!has_lib && saved_libpath[0]) out[j++] = saved_libpath;
    if (exe) { snprintf(selfbuf, PATH_MAX + 16, "KOG_SELF_EXE=%s", exe); out[j++] = selfbuf; }
    out[j] = NULL;
    return out;
}

/* Hook bionic a injetar em filhos bionic. */
static const char *bionic_hook(void) {
    const char *h = getenv("KOG_HOOK_BIONIC");
    if (h && *h) return h;
    return saved_preload[0] ? saved_preload + 11 : NULL;
}

enum elf_kind { ELF_NONE, ELF_BIONIC, ELF_MUSL, ELF_STATIC, ELF_OTHER };

/* Classifica um ELF pelo PT_INTERP. */
static enum elf_kind classify(const char *path, const char *buf, ssize_t n) {
    if (n < (ssize_t)sizeof(Elf64_Ehdr) || memcmp(buf, ELFMAG, SELFMAG) != 0) return ELF_NONE;
    const Elf64_Ehdr *eh = (const Elf64_Ehdr *)buf;
    if (eh->e_ident[EI_CLASS] != ELFCLASS64 || eh->e_phentsize != sizeof(Elf64_Phdr)) return ELF_OTHER;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return ELF_OTHER;
    enum elf_kind k = eh->e_type == ET_DYN ? ELF_BIONIC : ELF_STATIC; /* ET_DYN sem interp: carregável pelo linker */
    for (int i = 0; i < eh->e_phnum && i < 64; i++) {
        Elf64_Phdr ph;
        if (pread(fd, &ph, sizeof ph, eh->e_phoff + (off_t)i * eh->e_phentsize) != (ssize_t)sizeof ph) break;
        if (ph.p_type != PT_INTERP) continue;
        char interp[256] = {0};
        size_t l = ph.p_filesz < sizeof interp - 1 ? ph.p_filesz : sizeof interp - 1;
        if (pread(fd, interp, l, ph.p_offset) > 0) {
            if (strstr(interp, "ld-musl")) k = ELF_MUSL;
            else if (strstr(interp, "linker")) k = ELF_BIONIC;
            else k = ELF_OTHER; /* glibc etc.: sem suporte */
        }
        break;
    }
    close(fd);
    return k;
}

static int kog_execve(const char *path, char *const argv[], char *const envp[], int depth) {
    char p[PATH_MAX];
    rewrite_path(path, p);
    /* linker64 exige caminho absoluto ("./hello", "target/debug/app"): prefixa o cwd sem resolver
     * symlinks (o nome chamado — clang++, cc — continua visível como argv[0]). */
    if (p[0] != '/' && p[0]) {
        char cwd[PATH_MAX], abs[PATH_MAX];
        if (getcwd(cwd, sizeof cwd)) {
            const char *rel = (p[0] == '.' && p[1] == '/') ? p + 2 : p;
            if (snprintf(abs, sizeof abs, "%s/%s", cwd, rel) < (int)sizeof abs) strcpy(p, abs);
        }
    }
    int fd = open(p, O_RDONLY | O_CLOEXEC);
    if (fd < 0) return raw_execve(p, argv, envp); /* errno correto (ENOENT/EACCES) */
    char buf[PATH_MAX];
    ssize_t n = read(fd, buf, sizeof buf - 1);
    close(fd);
    if (n < 0) n = 0;
    buf[n] = 0;

    size_t argc = 0;
    while (argv && argv[argc]) argc++;
    if (argc > MAX_ARGS) { errno = E2BIG; return -1; }

    if (n >= 2 && buf[0] == '#' && buf[1] == '!' && depth < 4) {
        char *line = buf + 2, *nl = strchr(line, '\n');
        if (nl) *nl = 0;
        while (*line == ' ' || *line == '\t') line++;
        char *interp = line, *arg = NULL;
        char *sp = strpbrk(line, " \t");
        if (sp) {
            *sp++ = 0;
            while (*sp == ' ' || *sp == '\t') sp++;
            size_t l = strlen(sp);
            while (l && (sp[l - 1] == ' ' || sp[l - 1] == '\t' || sp[l - 1] == '\r')) sp[--l] = 0;
            if (*sp) arg = sp;
        }
        char ip[PATH_MAX];
        rewrite_path(interp, ip);
        if (!file_exists(ip)) {
            /* Interpretador ausente no prefixo (ex.: sh do pacote dash não instalado): usa o do sistema. */
            const char *base = strrchr(ip, '/');
            char sys[PATH_MAX];
            snprintf(sys, sizeof sys, "/system/bin/%s", base ? base + 1 : ip);
            if (file_exists(sys)) strcpy(ip, sys);
        }
        char **na = malloc((argc + 4) * sizeof(char *));
        if (!na) { errno = ENOMEM; return -1; }
        size_t k = 0;
        na[k++] = ip;
        if (arg) na[k++] = arg;
        na[k++] = p;
        for (size_t i = 1; i < argc; i++) na[k++] = argv[i];
        na[k] = NULL;
        int r = kog_execve(ip, na, envp, depth + 1);
        free(na);
        return r;
    }

    char selfbuf[PATH_MAX + 16], prebuf[PATH_MAX + 16];
    enum elf_kind kind = classify(p, buf, n);
    int sys = is_system(p);
    char rp[PATH_MAX];
    if (!realpath(p, rp)) snprintf(rp, sizeof rp, "%s", p);

    if (kind == ELF_MUSL) {
        /* ld-musl [--preload hook] -- prog args: sem LD_PRELOAD (o hook bionic quebraria o processo musl) */
        const char *ldso = getenv("KOG_MUSL_LDSO"), *hook = getenv("KOG_HOOK_MUSL");
        if (ldso && *ldso) {
            char **ne = fix_env(envp, rp, NULL, selfbuf, prebuf);
            char **na = malloc((argc + 8) * sizeof(char *));
            if (!na) { if (ne != envp) free(ne); errno = ENOMEM; return -1; }
            size_t k = 0;
            na[k++] = (char *)ldso;
            if (hook && *hook && file_exists(hook)) { na[k++] = "--preload"; na[k++] = (char *)hook; }
            /* Bibliotecas musl (libstdc++, libgcc_s) num diretório próprio: sobrepõe LD_LIBRARY_PATH (bionic)
             * só para este processo, sem removê-lo do ambiente herdado pelos filhos. */
            const char *mlib = getenv("KOG_MUSL_LIBPATH");
            if (mlib && *mlib) { na[k++] = "--library-path"; na[k++] = (char *)mlib; }
            na[k++] = "--";
            na[k++] = p;
            for (size_t i = 1; i < argc; i++) na[k++] = argv[i];
            na[k] = NULL;
            /* o loader pode estar no APK (exec direto) ou no prefixo (via linker64) */
            int r = is_system(ldso) ? raw_execve(ldso, na, ne) : kog_execve(ldso, na, ne, depth + 1);
            free(na); free(ne);
            return r;
        }
    }

    if (kind == ELF_BIONIC && !sys) {
        char **ne = fix_env(envp, rp, bionic_hook(), selfbuf, prebuf);
        char **na = malloc((argc + 3) * sizeof(char *));
        size_t k = 0;
        na[k++] = (char *)LINKER;
        na[k++] = p; /* o programa verá p como argv[0] (preserva nomes de symlinks: clang++, cc...) */
        for (size_t i = 1; i < argc; i++) na[k++] = argv[i];
        na[k] = NULL;
        int r = raw_execve(LINKER, na, ne);
        free(na); free(ne);
        return r;
    }

    if (kind == ELF_STATIC && !sys) {
        /* Estático no diretório do app: carregador em espaço de usuário (kogload) */
        const char *loader = getenv("KOG_STATIC_LOADER");
        if (loader && *loader) {
            char **ne = fix_env(envp, rp, bionic_hook(), selfbuf, prebuf);
            char **na = malloc((argc + 4) * sizeof(char *));
        if (!na) { errno = ENOMEM; return -1; }
            size_t k = 0;
            int direct = is_system(loader); /* no APK é executável direto; no host vai via linker64 */
            if (!direct) na[k++] = (char *)LINKER;
            na[k++] = (char *)loader;
            na[k++] = p;
            for (size_t i = 1; i < argc; i++) na[k++] = argv[i];
            na[k] = NULL;
            int r = raw_execve(direct ? loader : LINKER, na, ne);
            free(na); free(ne);
            return r;
        }
    }

    /* Sistema, /data/app e outros: exec direto, com o hook bionic no ambiente. */
    char **ne = fix_env(envp, NULL, bionic_hook(), selfbuf, prebuf);
    int r = raw_execve(p, argv, ne);
    free(ne);
    return r;
}

int execve(const char *path, char *const argv[], char *const envp[]) {
    return kog_execve(path, argv, envp, 0);
}

int execv(const char *path, char *const argv[]) { return kog_execve(path, argv, environ, 0); }

int execvpe(const char *file, char *const argv[], char *const envp[]) {
    if (!file || !*file) { errno = ENOENT; return -1; }
    if (strchr(file, '/')) return kog_execve(file, argv, envp, 0);
    const char *path = getenv("PATH");
    if (!path) path = "/system/bin";
    int saw_eacces = 0;
    char cand[PATH_MAX];
    for (const char *s = path; ; ) {
        const char *e = strchr(s, ':');
        size_t l = e ? (size_t)(e - s) : strlen(s);
        snprintf(cand, sizeof cand, "%.*s/%s", (int)l, l ? s : ".", file);
        kog_execve(cand, argv, envp, 0);
        if (errno == EACCES) saw_eacces = 1;
        else if (errno != ENOENT && errno != ENOTDIR) return -1;
        if (!e) break;
        s = e + 1;
    }
    errno = saw_eacces ? EACCES : ENOENT;
    return -1;
}

int execvp(const char *file, char *const argv[]) { return execvpe(file, argv, environ); }

/* /proc/self/exe sob linker64 aponta para o linker: devolvemos o programa real. */
static int is_self_exe(const char *p) {
    if (!self_exe[0] || !p) return 0;
    if (strcmp(p, "/proc/self/exe") == 0) return 1;
    char b[64];
    snprintf(b, sizeof b, "/proc/%d/exe", getpid());
    return strcmp(p, b) == 0;
}

ssize_t readlinkat(int dirfd, const char *p, char *buf, size_t sz) {
    if (is_self_exe(p)) {
        size_t l = strlen(self_exe);
        if (l > sz) l = sz;
        memcpy(buf, self_exe, l);
        return (ssize_t)l;
    }
    return syscall(SYS_readlinkat, dirfd, p, buf, sz);
}

ssize_t readlink(const char *p, char *buf, size_t sz) { return readlinkat(AT_FDCWD, p, buf, sz); }

char *realpath(const char *p, char *resolved) {
    static char *(*real)(const char *, char *);
    if (!real) real = (char *(*)(const char *, char *))dlsym(RTLD_NEXT, "realpath");
    if (is_self_exe(p)) {
        if (!resolved) return strdup(self_exe);
        strcpy(resolved, self_exe);
        return resolved;
    }
    return real(p, resolved);
}
