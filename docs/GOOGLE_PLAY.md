# Prontidão para Google Play: diagnóstico (KOG-014, v0.7.7)

Situação: **o KOG não está pronto para a Google Play.** Este documento não afirma conformidade. Ele registra
impedimentos concretos, evidências e alternativas. Nada foi enviado à Play Console.

## 1. Referência estudada: VSCodroid (`com.vscodroid`, publicado na Play)

Fontes: [listagem na Play](https://play.google.com/store/apps/details?id=com.vscodroid&hl=en),
[repositório](https://github.com/rmyndharis/VSCodroid), [site](https://rmyndharis.github.io/VSCodroid/).

| Aspecto | VSCodroid |
|---|---|
| Ferramentas nativas | Node.js, Python, Git, bash e PTY **pré-instalados no pacote**. Download base de cerca de 155 MB. |
| Sob demanda | Ruby, Java e C/C++ vêm como **asset packs da Play Asset Delivery** quando o app é instalado pela Play, e por download direto quando é instalado por sideload. |
| Extensões | Vêm do Open VSX. São JavaScript, ou seja, código interpretado. As que trazem binário Linux não funcionam. |
| Gerenciadores | npm e pip estão disponíveis ao usuário, como operação de desenvolvimento dele. |

Lição principal: todo código nativo essencial é entregue **pelo canal da Google**, seja no APK/AAB, seja em
asset packs. O que vem de fora da Play é instalado por pedido explícito do usuário, como em qualquer IDE.

## 2. Política relevante

[Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/16559646) diz:

- O app não pode baixar código executável (dex, JAR, .so) de fonte diferente da Google Play.
- Há uma exceção para código executado em VM ou interpretador com acesso indireto às APIs Android, mas esse código continua sujeito às políticas.

## 3. Impedimentos concretos no KOG atual

1. **Runtime baixado de fora da Play.** O `kogpkg` baixa pacotes Termux, que são ELFs nativos (bash, node, git,
   coreutils), a partir de espelhos externos e os executa. Isso conflita diretamente com a regra acima. **Bloqueante.**
2. **Execução via `linker64` e hooks `kogexec`/`kogload`** (ADR 9). Isso contorna o W^X do Android 10+. Um revisor pode
   tratar isso como evasão de restrição da plataforma. Não há evidência de que a Play aceite essa técnica com binários
   baixados. **Alto risco.**
3. **`MANAGE_EXTERNAL_STORAGE`.** Essa permissão exige declaração e aprovação. IDEs e gerenciadores de arquivos são
   categorias historicamente aceitas, mas a aprovação **não está garantida**. A alternativa é o SAF, ou restringir o
   acesso à pasta do app.
4. **`FOREGROUND_SERVICE_SPECIAL_USE`.** Exige justificativa na Console. Sessões longas de agente são um caso
   defensável, mas a aprovação ainda não foi obtida.
5. **Licenças dos agentes.** Claude Code e Antigravity são proprietários e **não podem ser empacotados** pelo KOG.
   Codex e OpenCode são de código aberto, mas teriam de ser revisados um a um (licença, atribuição, binários musl).
   Os agentes só podem ser instalados pelo usuário a partir das fontes oficiais.
6. **Formato.** A Play exige AAB. O pipeline sem Gradle gera só APK. Tecnicamente isso é viável: `aapt2 link
   --proto-format` seguido do `bundletool build-bundle`. O bundletool é Apache-2.0, mas ainda **não foi integrado nem
   testado**.
7. **Chave.** A Play App Signing assina com uma chave da Google. A chave atual (`b65f4252…`) passaria a ser a *upload
   key*, e o app da Play ficaria incompatível para atualização com os APKs do GitHub. Isso precisa de decisão da Direção.

## 4. Separação feita no v0.7.7, como base para uma eventual variante Play

- **Instalação gerenciada pelo app**, que é o caso controverso: base essencial e agentes.
- **Operações de desenvolvimento pedidas pelo usuário:**
  - o terminal integrado (`npm`, `pip`, `pkg` digitados pelo próprio usuário);
  - o inventário, que só lê o estado local e não acessa a rede.
- **Removido:** o catálogo de ferramentas opcionais instaláveis por um toque na interface.

## 5. Alternativas, sem descaracterizar o KOG

- **A. Variante Play com runtime embutido.** Os binários essenciais (bash, node, git, coreutils) iriam como `.so` em
  `jniLibs`, que o sistema extrai e permite executar sem `linker64`. Os extras iriam em asset packs da PAD, seguindo o
  modelo do VSCodroid. Custos:
  - aumento grande de tamanho;
  - recompilar ou renomear os binários;
  - reavaliar as obrigações GPL de distribuição de fontes.
- **B. Manter a distribuição fora da Play,** pelo GitHub Releases, F-Droid ou similar, com o modelo atual. Foi o caminho
  do Termux.
- **C. Híbrido.** Variante Play (A) com escopo reduzido e variante completa no GitHub, com applicationIds e chaves
  separados.

Recomendação técnica: **C**, começando por um protótipo de AAB com runtime em `jniLibs` para medir tamanho e
viabilidade. Não há data nem estimativa oficial. Qualquer envio à Play Console depende de autorização da Direção.
