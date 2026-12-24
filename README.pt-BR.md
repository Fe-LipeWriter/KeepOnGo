# KeepOnGo

**Um ambiente Android para agentes de IA de programação.** · Beta 0.7.6r6 · Android 10+ (arm64-v8a) · Apache-2.0

[English](README.md)

> **Software em Beta.** O KeepOnGo foi validado em um conjunto limitado de aparelhos e contas e não
> tem funcionamento garantido em todos os dispositivos Android. Leia as
> [limitações conhecidas](#limitações-conhecidas) antes de depender dele.

## O que é o KeepOnGo

O KeepOnGo é um app Android para **desenvolvimento orientado a agentes**: você descreve a tarefa, um
agente de IA trabalha numa pasta do aparelho e você acompanha, aprova e responde por uma conversa
pensada para tela pequena. Não é um editor de desktop espremido no celular: o agente edita e executa,
e você supervisiona.

Prioridades, nesta ordem:

1. **Trabalho longo em segundo plano**, inclusive com a tela bloqueada, e recuperação de sessões
   interrompidas.
2. **Suas contas e assinaturas** pelo login oficial de cada agente. Chaves de API não são
   obrigatórias (mas funcionam onde o agente oferece).
3. **Leveza:** Views nativas do Android, núcleo em Rust e nenhum framework pesado. Linguagens e
   ferramentas são instaladas só quando um projeto precisa.
4. **Autossuficiência:** o próprio KeepOnGo é desenvolvido, compilado e assinado num celular Android,
   dentro do KeepOnGo.

## Agentes suportados

| Agente | Integração | Login |
|---|---|---|
| **Claude Code** (Anthropic) | `stream-json`, pedidos de permissão na interface | Login oficial do `claude` (assinatura ou conta do Console) |
| **Codex** (OpenAI) | `codex exec --json` | `codex login` oficial (navegador ou código de dispositivo) |
| **Antigravity** (Google) | Servidor ACP oficial (`antigravity acp`) | Conta Google pelo CLI oficial |
| **OpenCode** | ACP (`opencode acp`) | Login do provedor ou chave de API, pelo CLI oficial |

O KeepOnGo não distribui esses agentes. Eles são baixados das fontes oficiais quando você decide
instalá-los e seguem as licenças e os termos de cada fornecedor. O KeepOnGo não é afiliado à
Anthropic, à OpenAI, ao Google nem ao projeto OpenCode.

## Funcionalidades principais

- **Execução em segundo plano:** serviço em primeiro plano com WakeLock/WifiLock mantém os agentes
  rodando com o app fechado ou a tela bloqueada.
- **Recuperação de sessões:** cada sessão tem registro local. Se o Android encerrar um agente, o
  KeepOnGo pode retomá-lo automaticamente (tentativas limitadas) com o mesmo modelo e esforço. É um
  melhor esforço, não uma garantia; veja as limitações.
- **Permissões na interface e nas notificações:** cartões Permitir / Sempre / Negar para agentes que
  oferecem aprovação interativa, e modos de permissão ao vivo.
- **Catálogos dinâmicos de modelo e esforço** lidos de cada agente; troca de modelo dentro da
  conversa sem perder o histórico.
- **Pastas e sessões:** projetos na área privada do app ou em qualquer pasta liberada; Git funciona
  nelas. Sessões organizadas em pastas, com arrastar e soltar.
- **Anexos:** arquivos copiados e referenciados para o agente; imagens enviadas nativamente quando o
  agente suporta.
- **Cotas:** informações de uso quando o fornecedor as expõe à sessão do próprio usuário.
- **Terminal integrado:** shell em PTY real com Ctrl+C, seleção/cópia; senhas nunca ficam no histórico.
- **Inventário de ferramentas:** componentes instalados com versão, origem e espaço; essenciais protegidos.
- **Ferramentas sob demanda (`pkg`, pelo terminal ou pelos agentes):** Git, Node.js, Python, C/clang, Rust, Go, Java, Kotlin,
  ferramentas de build Android e outras, do repositório Termux, verificadas com OpenPGP.
- **Interface adaptativa:** um ou dois painéis conforme o tamanho da janela (celular, tablet,
  multijanela).
- **10 idiomas de interface**, incluindo layouts da direita para a esquerda.

## Instalação e requisitos

- Android 10 (API 29) ou superior, **somente ARM 64 bits (arm64-v8a)**. Aparelhos 32 bits e x86 não
  são suportados.
- Baixe o `KeepOnGo.apk` na [página de releases](../../releases) e confira o SHA-256 publicado.
- **Armazenamento:** o APK tem cerca de **10 MB**. O runtime Linux baixado no primeiro uso ocupa
  cerca de **100 MB**, e cada agente ou conjunto de ferramentas acrescenta mais (ex.: Claude Code
  ≈ 330 MB; Rust ≈ 570 MB; Java ≈ 240 MB). Conte com centenas de MB a alguns GB, conforme o que
  instalar.
- Conexão de rede e conta em pelo menos um agente.

Primeiros passos:

1. Em **Agentes**, toque em **Instalar**, depois em **Entrar**, e conclua o login oficial.
2. Em **Configurações → Execução contínua**, libere a bateria sem restrições e as notificações. Alguns
   fabricantes exigem passos extras; o app mostra a orientação específica quando reconhece o fabricante.
3. Em **Tarefas**, escolha pasta, modelo, esforço e modo de permissões, descreva a tarefa e envie.

Atualizações instalam por cima e preservam dados e logins, desde que o APK tenha o mesmo certificado
(veja [Assinatura](#assinatura)).

## Compilação a partir do código-fonte

O KeepOnGo é compilado **no Android (aarch64)**, sem Gradle:
`cargo → kotlinc → d8 → aapt2 → zip alinhado → apksigner`.

```sh
# dentro do KeepOnGo (ou runtime Android aarch64 compatível)
pkg install rust c android python
export KOG_SDK="$HOME/.kogsdk"   # android.jar (API 36) e SUA chave, fora do repositório
sh tools/build-apk.sh            # -> build/KeepOnGo.apk
sh tools/run-tests.sh            # suítes Rust + JVM
```

A receita completa (versões, árvore Alpine/musl isolada, clone limpo e reprodutibilidade) está em
[docs/BUILD.md](docs/BUILD.md). O build nunca gera chave de assinatura silenciosamente. Compilar em
Linux desktop/x86_64 ainda não é suportado.

## Arquitetura

```
App Android (Kotlin, Views nativas, sem AndroidX)
  Interface · AgentService (serviço em primeiro plano) · sessões · logins · ferramentas
        │ JNI
Núcleo Rust (tokio)
  supervisor (processos, PTY, logs JSONL, proxy local) · protocolos:
  Claude stream-json · ACP (Antigravity, OpenCode) · Codex exec --json · instalador pkg
        │ hooks de exec
Runtime
  libkogexec (bionic/musl) · kogload (carregador ELF estático) · pacotes Termux relocados
```

Os pacotes Termux são relocados para o prefixo privado do app (caminhos de mesmo tamanho) e um hook
de exec contorna a restrição W^X do Android, sem root e sem outro app de terminal. Detalhes em
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) e [docs/DECISIONS.md](docs/DECISIONS.md).

## Idiomas

English, 简体中文, हिन्दी, Español, العربية, Français, বাংলা, Português (Brasil), Bahasa Indonesia e
اردو. Na primeira abertura, o app segue o idioma do sistema quando suportado; senão, inglês. Troque
em **Configurações → Idioma**. As traduções (exceto português) foram geradas por máquina e precisam
de revisão por falantes nativos — contribuições são bem-vindas. Os agentes respondem no idioma em que
você escreve; a opção muda só a interface.

## Limitações conhecidas

- **Cobertura de aparelhos:** validado em poucos aparelhos. Economia de bateria agressiva de alguns
  fabricantes, ou o *phantom process killer* do Android, pode interromper agentes. A retomada
  automática reduz o impacto, mas **não garante continuidade**; "Forçar parada" desativa o reinício
  automático.
- **Builds não oficiais de plataforma:** Claude Code e OpenCode rodam como builds `linux-musl`, sem
  suporte oficial dos fornecedores no Android. Atualizações deles podem quebrá-los.
- **Codex:** sem aprovações interativas no modo `exec` e com o sandbox próprio desativado (a fronteira
  é o sandbox de app do Android).
- **Antigravity** se atualiza sozinho; versões novas podem mudar o comportamento.
- **Traduções** geradas por máquina; RTL e textos longos não foram vistos em todos os tamanhos de tela.
- **Confiança de pacotes:** pacotes Termux verificados com OpenPGP; agentes via npm e o manifesto do
  Antigravity dependem de HTTPS e dos hashes publicados pela própria fonte.
- Só o usuário principal do Android (usuário 0) é suportado pela relocação de caminhos.

Lista completa: [docs/LIMITATIONS.md](docs/LIMITATIONS.md).

## Segurança e permissões

O KeepOnGo executa agentes de IA que podem **ler, gravar e executar** nas pastas que você lhes dá.
Escolha os modos de permissão com cuidado: em modos automáticos, e em comandos de shell aprovados, o
agente age com todo o acesso a arquivos do app. Os hooks e carregadores do KeepOnGo são **camadas de
compatibilidade, não um sandbox de segurança**; a fronteira efetiva é o sandbox por app do Android
mais o acesso ao armazenamento que você concede.

| Permissão | Motivo |
|---|---|
| `INTERNET`, estado de rede/Wi-Fi | Agentes, logins, download de pacotes |
| `FOREGROUND_SERVICE` (`specialUse`), `WAKE_LOCK` | Manter agentes rodando em segundo plano |
| `POST_NOTIFICATIONS` | Progresso, conclusão e pedidos de permissão |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Opcional: pedir isenção das restrições de bateria |
| `MANAGE_EXTERNAL_STORAGE` | Opcional: trabalhar em pastas fora do app ("acesso a todos os arquivos") |

As credenciais são criadas pelos CLIs oficiais e ficam no armazenamento privado do app
(`allowBackup=false`). Segredos são ocultados nos registros do próprio KeepOnGo. Cadeia de suprimentos:
[docs/PACKAGE_TRUST.md](docs/PACKAGE_TRUST.md). Vulnerabilidades: [SECURITY.md](SECURITY.md).
Dados: [PRIVACY.md](PRIVACY.md).

## Assinatura

Os APKs Beta são assinados com o certificado atual do projeto (SHA-256
`b65f42528ddaac0e3dfef729332f555a43b7d0b1fa607ecbd957131ac4669971`). Verifique com
`apksigner verify --print-certs KeepOnGo.apk`. Uma futura versão na Google Play seria assinada pelo
Play App Signing com outra chave, e não poderia atualizar por cima uma instalação feita por APK
(veja [docs/BUILD.md](docs/BUILD.md#8-signing)).

## Contribuições

Issues e pull requests são bem-vindos — principalmente relatos de aparelhos e revisões de tradução.
Leia o [CONTRIBUTING.md](CONTRIBUTING.md). Mudanças em [CHANGELOG.md](CHANGELOG.md).

## Licença

O código próprio do KeepOnGo está sob a [Apache License 2.0](LICENSE) (veja [NOTICE](NOTICE)). O APK
também contém componentes de terceiros sob suas próprias licenças — entre eles GNU Bash e GnuPG
`gpgv` (GPL-3.0-or-later) e bibliotecas LGPL —, que **não** são relicenciados. Veja
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) e [docs/LICENSING.md](docs/LICENSING.md); o
código-fonte correspondente é publicado com cada release. No app: **Configurações → Sobre → Licenças
de terceiros**.
