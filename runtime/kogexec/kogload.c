/*
 * kogload — carregador ELF em espaço de usuário para executáveis ESTÁTICOS (ET_EXEC / static-pie).
 *
 * linker64 e ld-musl só carregam programas dinâmicos. Binários estáticos (ex.: Codex,
 * aarch64-unknown-linux-musl) gravados no diretório do app não podem ser executados via execve (W^X),
 * mas mmap(PROT_EXEC) do arquivo é permitido. Então: mapeamos os PT_LOAD, montamos uma pilha nova
 * (argc/argv/envp/auxv) e saltamos para o entry point.
 *
 * uso (normalmente via kogexec): linker64 kogload <programa> [args...]
 */
#define _GNU_SOURCE
#include <elf.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <unistd.h>

#ifndef MAP_FIXED_NOREPLACE
#define MAP_FIXED_NOREPLACE 0x100000
#endif

extern char **environ;

static void die(const char *m, const char *p) {
    fprintf(stderr, "kogload: %s: %s\n", p ? p : "", m);
    _exit(127);
}

static int prot_of(uint32_t f) {
    return (f & PF_R ? PROT_READ : 0) | (f & PF_W ? PROT_WRITE : 0) | (f & PF_X ? PROT_EXEC : 0);
}

int main(int argc, char **argv) {
    if (argc < 2) die("uso: kogload <programa> [args...]", "kogload");
    const char *path = argv[1];
    /* argv do programa: normalmente argv[1..] (argv[0] = caminho do programa) */
    char **pargv = argv + 1;
    int pargc = argc - 1;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    char magic[4] = {0};
    if (fd >= 0 && (pread(fd, magic, 4, 0) != 4 || memcmp(magic, ELFMAG, SELFMAG) != 0)) { close(fd); fd = -1; }
    if (fd < 0 && getenv("KOG_SELF_EXE")) {
        /* Reexecução via /proc/self/exe (que aponta para o kogload): o programa é KOG_SELF_EXE e o argv
         * original fica inteiro — o Codex usa argv[0] para despachar (ex.: codex-linux-sandbox). */
        path = getenv("KOG_SELF_EXE");
        fd = open(path, O_RDONLY | O_CLOEXEC);
        pargv = argv;
        pargc = argc;
    }
    if (fd < 0) die("não foi possível abrir", path);
    Elf64_Ehdr eh;
    if (pread(fd, &eh, sizeof eh, 0) != sizeof eh || memcmp(eh.e_ident, ELFMAG, SELFMAG) != 0) die("não é ELF", path);
    if (eh.e_machine != EM_AARCH64) die("arquitetura não suportada", path);
    if (eh.e_phnum == 0 || eh.e_phnum > 64) die("cabeçalhos inválidos", path);
    Elf64_Phdr ph[64];
    if (pread(fd, ph, sizeof(Elf64_Phdr) * eh.e_phnum, eh.e_phoff) != (ssize_t)(sizeof(Elf64_Phdr) * eh.e_phnum)) die("leitura de phdr", path);

    uintptr_t pg = (uintptr_t)sysconf(_SC_PAGESIZE);
#define DOWN(x) ((x) & ~(pg - 1))
#define UP(x) (((x) + pg - 1) & ~(pg - 1))

    uintptr_t lo = UINTPTR_MAX, hi = 0;
    for (int i = 0; i < eh.e_phnum; i++) {
        if (ph[i].p_type == PT_INTERP) die("programa dinâmico (use linker64/ld-musl)", path);
        if (ph[i].p_type != PT_LOAD) continue;
        if (DOWN(ph[i].p_vaddr) < lo) lo = DOWN(ph[i].p_vaddr);
        if (UP(ph[i].p_vaddr + ph[i].p_memsz) > hi) hi = UP(ph[i].p_vaddr + ph[i].p_memsz);
    }
    if (lo >= hi) die("sem segmentos carregáveis", path);

    /* Reserva a faixa: fixa para ET_EXEC, qualquer endereço para static-pie (ET_DYN). */
    uintptr_t bias = 0;
    if (eh.e_type == ET_DYN) {
        void *r = mmap(NULL, hi - lo, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
        if (r == MAP_FAILED) die("sem espaço de endereçamento", path);
        bias = (uintptr_t)r - lo;
    } else {
        void *r = mmap((void *)lo, hi - lo, PROT_NONE, MAP_PRIVATE | MAP_ANONYMOUS | MAP_FIXED_NOREPLACE, -1, 0);
        if (r == MAP_FAILED || (uintptr_t)r != lo) die("faixa de endereços ocupada", path);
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

    /* auxv do processo atual, com os campos do programa substituídos. */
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

    /* Pilha nova: argc, argv (programa como argv[0]), envp, auxv. */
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
