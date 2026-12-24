# Limitações e estado atual

> Resumo público em inglês: README → *Known limitations*. Este arquivo mantém o histórico técnico por versão.

Atualizado em 2026-12-22 (fase 12, v0.7.4r2). Os resultados detalhados e os testes estão em [RESULTS.md](RESULTS.md).

## Estado
- **Implementado e testado no aparelho:** núcleo Rust (supervisor, adaptadores, log/replay, proxy DNS, instalador de .deb),
  hooks `kogexec` (bionic + musl), carregador `kogload`, build completo do APK sem PC, os 4 agentes iniciando em modo headless,
  Claude Code e OpenCode executando tarefas reais, kill e retomada.
- **Implementado, sem teste em execução:** UI (Views), AgentService (FGS + WakeLock + WifiLock + START_STICKY),
  retomada automática (até 3 seguidas, janela de 6 h), bootstrap do runtime dentro do app.

## Limitações conhecidas

### Validação visual (0.7.4r2)
- O sandbox do app não renderiza layouts (`app_process64`/`dalvikvm64` abortam). Por isso, os compositores, a lista lateral na horizontal e os ícones foram verificados por geometria e por auditoria do código (`LayoutTest`), não por captura de tela, e **dependem de homologação manual**. Ver RESULTS, fase 12.
- Restam glifos que são texto, não ícones de controle: rótulos de teclas no login (↑ ↓ ⌫), "conectado ✓" e "⚠" em textos de estado, e o "▰" do nome da pasta nos resultados de busca.

### Execução em segundo plano
1. **Phantom process killer (Android 12+)**: o sistema pode matar processos filhos mesmo com o FGS ativo. O app não consegue impedir isso,
   só recuperar: evento `killed` → retomada automática pelo id de sessão do agente (validada fora do app).
   Mitigação pelo usuário: Opções do desenvolvedor → "Desativar restrições de processos filhos" (Android 14+).
2. **Economia de energia de fabricantes** (ex.: HyperOS/MIUI, One UI, EMUI, ColorOS): sem liberar a execução em segundo plano, o sistema pode matar o FGS. A tela Agentes mostra a orientação do fabricante identificado ou uma genérica; as instruções específicas não foram verificadas em aparelhos de cada marca.
3. **"Forçar parada"** desativa o START_STICKY (regra do Android): a retomada nesse caso é manual.
4. `specialUse` exige justificativa na revisão da Play Store; para sideload, não há restrição.

### Runtime
5. A técnica `linker64` depende de o Android continuar permitindo mmap executável de arquivos do app. Se o Google fechar
   isso, o plano B é empacotar todos os binários no APK (ADR 7) ou usar `targetSdk 28` (sideload).
6. `/proc/self/exe` só é falsificado para chamadas via libc. Programas que usam syscalls diretas (Bun/Zig, Go) veem o loader.
   O Codex se reexecuta assim para o sandbox Landlock, por isso roda com `--sandbox danger-full-access` (o sandbox do Android é a fronteira).
7. Processos estáticos carregados pelo `kogload` (Codex, `codex-code-mode-host`) agora rodam sob filtro `seccomp + ptrace` mínimo (`readlinkat("/proc/self/exe")` + `execve`/`execveat`), permitindo localizar binários irmãos (`codex-code-mode-host`) e executar ferramentas do prefixo (`git`, `rg`, `python3`) via `linker64`/`kogload`.
8. DNS em musl depende do proxy (só HTTP/HTTPS). Outros protocolos em processos musl (ex.: `ssh` musl) não resolvem nomes.
   Alternativa futura: compilar o musl com `resolv.conf` dentro do prefixo.
9. O applicationId precisa ter 16 caracteres (`dev.keepongo.app`), por causa da relocação de mesmo tamanho.

### Segurança e cadeia de suprimentos (0.7.6r3)
10. **Cadeia de suprimentos Termux/npm** (atualizado na v0.7.6r5/r6): o `InRelease` do Termux é verificado com o `gpgv` embutido e a chave pinada; `Packages` e cada `.deb` são conferidos contra os hashes assinados (validação ponta a ponta em `tools/trust-e2e.sh`). Os agentes instalados via `npm` dependem de HTTPS + `integrity` do npm; o Antigravity, de HTTPS + SHA-512 do próprio manifesto.
11. **Credenciais dos CLIs**: os arquivos de login oficiais (`~/.claude/.credentials.json`, `~/.codex/auth.json`, `~/.local/share/opencode/auth.json`) ficam em armazenamento privado do app (`0700`, `allowBackup=false`), sem criptografia adicional por Keystore porque os CLIs exigem leitura direta em disco durante a execução.
12. **Isolamento de agentes**: `seccomp+ptrace` no `kogload`, `LD_PRELOAD` no `kogexec` e `musl` são camadas de compatibilidade W^X, não sandboxes de segurança. A fronteira real do SO é a sandbox por UID do Android. No modo `edits`, edições fora de `cwd` exigem aprovação explícita; porém comandos `bash` aprovados (ou modo `auto`) e o `codex exec --sandbox danger-full-access` compartilham o escopo de arquivos do app.
   Só funciona para o usuário 0 (`/data/data` → `/data/user/0`).
10. O Claude Code e o OpenCode usam builds `linux-musl`, não suportados oficialmente no Android: atualizações podem quebrar.
11. Download inicial grande: runtime de cerca de 60 MB + Claude de cerca de 330 MB.
12. O npm 11 bloqueia `postinstall` por padrão: por isso os builds musl são instalados diretamente (`--force`) e ligados em `bin/`.

### Produto
13. Sem aprovação interativa de permissões (o modo atual é "aceitar edições" e, no Claude, as ferramentas não autorizadas são negadas).
14. Sem visualização de diffs; sem clone de repositório pela UI (hoje se usa uma tarefa como "clone X").
15. `classes.dex` de 2,4 MB: a kotlin-stdlib inteira, sem R8. Dá para reduzir.
16. Proxy em loopback: protegido por token, mas qualquer app local pode tentar conexões (recebe 407).

### Fase 6 (v0.6.0)
- Login completo do Codex e do Antigravity, modelos/esforço do Antigravity e do Codex: dependem das suas contas.
- Telas novas (popovers, login nativo do OpenCode, Ferramentas, chips da conversa) não foram vistas rodando.
- Compilar o KeepOnGo dentro do próprio app: scripts preparados, não executados no app; `android.jar` precisa ser copiado.
- O hook musl (`libkogexec-musl.so`) só é recompilado onde houver o sysroot Alpine; dentro do app usa a cópia versionada.
- `pkg remove` não remove dependências órfãs nem pacotes da base inicial.
- O Antigravity se atualiza sozinho; uma versão nova pode mudar o comportamento do ACP.

### Fase 7 (v0.7.0)
- **Validação pendente da interface:** os itens abaixo compilam e passam na verificação do APK (244 classes, JNI), mas não foram vistos rodando no aparelho:
  - chip de permissões na conversa;
  - "alterar modo" no cartão de permissão;
  - menu ⋯ com Permissões, Renomear e Excluir;
  - menu de pressionar e segurar na lista;
  - confirmação de exclusão;
  - nome personalizado na lista e no cabeçalho.
- Codex: a troca de modo de permissões só vale a partir da próxima mensagem (o `codex exec` não pede aprovações).
- Claude em "Edições livres": só as ferramentas de edição são aprovadas sem perguntar; comandos de shell (ex.: `mkdir`) passam a pedir aprovação, diferente do `acceptEdits` nativo.
- Excluir uma conversa não remove uma notificação de permissão já exibida; tocar nela não tem efeito.
- Antigravity: a troca de modo ao vivo não foi testada (exige login).

### Correção 0.7.1
- A religação automática após atualizar o app foi corrigida, mas só será comprovada no aparelho ao instalar a 0.7.1 por cima da 0.7.0.
- Codex e Antigravity: execução de comandos não testada (sem login).

## Próximos passos sugeridos
1. Rodar o roteiro da RESULTS.md §5 no aparelho (tela bloqueada e recuperação dentro do app).
2. Aprovação de permissões pela notificação (Claude `--permission-prompt-tool` → MCP local no núcleo Rust).
3. Adaptador ACP genérico (permissões interativas para todos os agentes).
4. musl próprio com `resolv.conf` no prefixo (DNS completo sem proxy).
5. Checkpoints git e "comparar agentes" em worktrees.


### Fase 9 (v0.7.3)
- **Testado automaticamente (JVM/protocolo):** persistência e operações de pastas (criar, renomear, mover, retirar, excluir devolvendo à lista principal, migração de chave), detecção de esforço embutido no id, não reutilização de esforço incompatível, override explícito de padrão, protocolo ACP sem parâmetro redundante em modelo embutido e com nível configurável quando aplicável.
- **Ainda depende de validação manual no aparelho:** interface das pastas e gesto de arrastar sem conflito com o submenu; animações e feedback visual; modais personalizados com teclado/IME; seletores roláveis e acesso pelo menu ⋯ durante execução real; atualização dinâmica de níveis no agente real; execução do Antigravity com conta Google em modelos de esforço embutido; instalação por cima preservando dados.
- **Antigravity:** o catálogo real em cache foi analisado (modelos `...-low/-medium/-high/-xhigh` com opção global de esforço), mas a execução com conta e a confirmação de que o agente aceita todos os modelos configuráveis continuam pendentes.

### Interface 0.7.4 (lista unificada e interface adaptativa)
- **Não vista rodando:** gestos de arraste (pressionar e segurar, linha de inserção, realce, rolagem pelas bordas), deslizar para mover, animações de expansão e as composições média e de três painéis. A lógica de ordenação, a seleção de layout, a atividade e o estado foram testados na JVM; a parte visual e a interação exigem homologação manual no aparelho, em tablet e em multijanela.
- O arraste fica desativado durante a busca, porque a lista é plana nesse modo. Pastas não podem ser aninhadas.
- A Atividade mostra "—" no horário de eventos gravados antes da 0.7.4, cujos cartões não tinham horário.
- Uma mudança de tema claro/escuro com o app aberto só atualiza as cores ao reabrir o app, como antes.
- A verificação de classes no ART (`dalvikvm64`) não executa dentro do sandbox do KeepOnGo; nesta versão, a validação do dex se limitou a d8, aapt2 e assinatura.
- Somente arm64-v8a: o APK não instala em aparelhos de 32 bits ou x86, uma limitação técnica dos binários nativos, não do aparelho de desenvolvimento.

### Anexos (0.7.4r)
- **Imagem nativa ≠ visão garantida:** o bloco de imagem vai ao OpenCode e ao Antigravity porque o *agente* declara suporte, mas o *modelo* escolhido pode não ter visão. No teste, o `big-pickle` do OpenCode não usou o bloco e leu o PNG pelo caminho com Python. O arquivo sempre fica acessível pelo caminho.
- **OpenCode e Antigravity** podem pedir permissão para ler fora da pasta do projeto (`~/attachments`); o pedido aparece como cartão normal. O Claude não pede (`--add-dir`).
- **Codex:** só a referência por caminho; não verificado (binário ausente e login com problemas).
- **Antigravity:** a entrega de anexos não foi testada numa tarefa real.
- As cópias ficam 7 dias em `~/attachments` (para o agente reler em respostas seguintes) e depois são apagadas na abertura do app. Excluir a conversa não apaga as cópias na hora.
- Limite de 200 MB por arquivo. Se algum anexo não puder ser lido, **nada** é enviado e o motivo aparece.
- A seleção e a remoção na interface, o seletor do sistema e a preservação ao girar a tela não foram vistos rodando; a parte pura e a entrega aos agentes foram testadas.

### Interface 0.7.4r
- A barra lateral compacta, o compositor adaptado ao teclado e a remoção da Atividade **não foram vistos rodando**: precisam de homologação em celular deitado, tablet e multijanela.

### Idiomas 0.7.6
- Traduções geradas por IA, sem revisão nativa; podem soar pouco naturais.
- RTL, scripts não latinos e textos longos foram validados por testes e auditoria de código, **não vistos rodando**.
- O prompt de retomada automática enviado ao agente permanece em português (é entrada do agente, não interface).

### Interface adaptativa 0.7.6r
- A hierarquia real de Views não pode ser inspecionada dentro do KeepOnGo (`uiautomator` exige shell/adb). A correção foi validada por testes de lógica e auditoria de código, não visualmente.
- Após trocar de idioma, a direção de layout dos recursos do Android segue a da abertura até reiniciar o app; a interface não depende dela (a direção é aplicada explicitamente nas raízes das telas).

### Fase 14 — KOG-A3 (v0.7.6r4)
- **Auditoria:** sem credenciais/chaves privadas em arquivos ou histórico; identidade e histórico Git preservados. Caminhos pessoais/de desenvolvimento aparecem em documentação histórica; reescrita do histórico só com autorização da Direção (`docs/REPOSITORY_AUDIT.md`).
- **Build:** validado em dois clones limpos e byte-idêntico sob condições equivalentes com `VERSION_CODE` fixo; sem `VERSION_CODE` fixo o hash muda pela versão gerada no relógio. O host de compilação continua sendo Android aarch64 (KeepOnGo/Termux-like); não há suporte a Linux x86_64 nesta etapa.
- **Licenças:** inventário e avisos preparados; licença principal não definida. Obrigações GPL/LGPL de GNU Bash, libstdc++ e libgcc distribuídos no APK exigem revisão jurídica e oferta/fornecimento de fonte antes do Beta público.
- **Assinatura dos repositórios de pacotes:** continua pendente de implementação; HTTPS + SHA-256 do `.deb` contra índice não autenticado. Alternativas e custos em `docs/PACKAGE_TRUST.md`.
- **ACP/OpenCode:** ausência de resposta final não é mais marcada como concluída; `finished ok=true` indica turno protocolado com resposta final, não comprovação do objetivo pelo usuário. Testes automáticos cobrem; validação com OpenCode real em execução permanece recomendada.
- **Homologações da Direção:** quatro agentes operacionais, Codex autenticado/comandos reais, recuperação após atualização com OpenCode e interface adaptativa homologada no aparelho da Direção; isso não é extrapolado para todos os aparelhos Android. Traduções de 10 idiomas continuam sujeitas a revisão comunitária.
- **Validação manual ainda recomendada:** gestos/animações em outros tamanhos de tela, RTL/textos longos em mais dispositivos, instalação por cima da 0.7.6r3/r4 e fluxo completo de pacotes com a nova verificação (quando implementada).

### Beta pública — KOG-A5 (v0.7.6r6)
- **Fonte correspondente** GPL/LGPL preparada como arquivo separado (135 MB); a oferta só é cumprida quando ele for publicado na mesma release do APK.
- **Histórico Git** contém o nome e o e-mail pessoal do autor em todos os commits e tags (não reescrito; decisão da Direção).
- **Assinatura:** o certificado atual vem de um keystore de depuração de longo prazo; uma distribuição pela Google Play terá outro certificado (ver `docs/BUILD.md` §8).
- **Validação visual** continua manual: a tela de licenças em Configurações → Sobre não foi vista rodando dentro deste ambiente.
- Itens antigos acima referem-se às versões indicadas; vários já foram resolvidos (ex.: aprovações interativas existem desde a 0.7.0 para Claude/OpenCode/ACP).
- **Terminal (0.7.7):** entrada em modo linha; programas de tela cheia (vim, less, htop) funcionam parcialmente (sem cores/SGR, teclas só pela barra). Histórico só em memória.
- **Inventário:** versão do Antigravity aparece em branco (sem arquivo de versão); tamanhos sem lista de arquivos são estimados (`Installed-Size`).
- **Google Play:** não está pronto; ver `docs/GOOGLE_PLAY.md`.
- **Validação visual 0.7.7** (terminal/inventário em retrato, paisagem e tablet) pendente de homologação manual.
