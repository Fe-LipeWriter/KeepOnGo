# Cadeia de confiança dos repositórios de pacotes (KOG-A3 / KOG-A3-R)

Data da atualização: 2026-12-23. **Estado: IMPLEMENTADO na v0.7.6r5** (Alternativa A: `gpgv 2.5.25` oficial + bibliotecas + chaveiro pinado `core/src/termux-autobuilds.gpg`).

## 1. Situação atual (implementada na v0.7.6r5)

| Etapa | Mecanismo na v0.7.6r5 | Autenticação |
|---|---|---|
| Chave raiz Termux | `termux-autobuilds.gpg` pinada no binário Rust (`SHA-256 21c385d5…235420`, fingerprint `CC72CF8BA7DBFA0182877D045A897D96E57CF20C`) | Raiz pinada (nunca baixada em tempo de execução) |
| Metadado `InRelease` | Verificado com `gpgv 2.5.25` (`--status-fd 1`), exigindo `GOODSIG` + `VALIDSIG` e validade temporal (`Date:` ≤ 30d, `Valid-Until:`) | **Autenticado criptograficamente (OpenPGP)** |
| Índice Termux (`Packages`) | `SHA256` e tamanho exato conferidos contra o bloco assinado do `InRelease` (com 1 retentativa `Cache-Control: no-cache` se houver skew de CDN) | **Autenticado criptograficamente** |
| Pacote `.deb` Termux | `Size` e `SHA256` conferidos contra o `Packages` autenticado antes de `install_deb` (`Bootstrap.kt` e `toolbox.rs`) | **Autenticado criptograficamente** |
| Manifesto do Antigravity | HTTPS + `sha512` do `.tgz` informado pelo próprio manifesto | TLS + domínio oficial (sem assinatura OpenPGP separada) |
| Agentes npm | HTTPS + `integrity` (SHA-512 SRI) do `npm`; `--force` apenas para seleção de plataforma | TLS + `registry.npmjs.org` (sem assinatura OpenPGP) |

Falhas de assinatura, chave revogada (`REVKEYSIG`), chave expirada (`EXPKEYSIG`), assinatura expirada (`EXPSIG`), `InRelease` expirado, tamanho ou hash divergente **falham fechado** sem fallback para índice antigo ou não autenticado.

### Rotação e revogação de chaves
- Chaves revogadas ou expiradas são rejeitadas automaticamente pelo `gpgv` (`REVKEYSIG`/`EXPKEYSIG`).
- Em caso de rotação legítima da chave do Termux, a nova `termux-autobuilds.gpg` deve ser verificada em fonte independente e incluída em uma nova versão assinada do KeepOnGo.

## 2. Evidência oficial obtida (Termux)

- Repositório: `https://packages.termux.dev/apt/termux-main/`, suíte `stable`, componente `main`,
  arquitetura `aarch64`.
- Metadado assinado: `dists/stable/InRelease` (14.016 bytes na amostra de 2026-12-23), com bloco
  `-----BEGIN PGP SIGNED MESSAGE-----` e `SHA256` de `main/binary-aarch64/Packages`.
- Chave pública oficial de builds automáticos, obtida da árvore oficial do Termux
  (`termux/termux-packages`, `packages/termux-keyring/termux-autobuilds.gpg`), independente do
  domínio `packages.termux.dev`:
  - SHA-256 do arquivo da chave: `21c385d5a30107453bd60582d64e2f6e5f5ce11e340ac05e57f943f9c0235420`
  - Impressão digital (fingerprint): `CC72CF8BA7DBFA0182877D045A897D96E57CF20C`
  - Key ID: `5A897D96E57CF20C`
  - UID: `Termux Releases (Termux automatic builds) <contact@termux.dev>`
- Verificação pontual feita no aparelho com `gpgv 2.5.25` (instalado temporariamente via `pkg` só
  para a investigação) sobre o `InRelease` atual:
  - `GOODSIG 5A897D96E57CF20C Termux Releases (Termux automatic builds)`
  - `VALIDSIG CC72CF8BA7DBFA0182877D045A897D96E57CF20C ...`
- O `Packages` baixado em seguida correspondeu ao `SHA256` e tamanho assinados no `InRelease`
  (`ae9342d8…872b2d10`, 1.910.598 bytes na amostra; valores mudam a cada atualização do repositório).
- Observação operacional: numa primeira consulta, o CDN entregou `InRelease` e `Packages` de
  instantes diferentes (cache `max-age=60`); a verificação deve rejeitar essa combinação e repetir a
  obtenção, nunca aceitar um índice que não corresponda ao metadado assinado.

### Cadeia correta a implementar

1. **Raiz de confiança pinada no repositório/APK:** chave pública oficial do Termux (fingerprint
   `CC72CF8BA7DBFA0182877D045A897D96E57CF20C`), nunca baixada em tempo de execução do mesmo canal.
2. Baixar `InRelease`; verificar com `gpgv` (ou biblioteca OpenPGP consolidada) usando a chave pinada;
   exigir `VALIDSIG` com o fingerprint exato e conferir a data/idade máxima aceitável.
3. Extrair do texto assinado o `SHA256` e o tamanho de `main/binary-aarch64/Packages`; baixar o
   índice e conferir ambos antes de interpretá-lo.
4. Para cada `.deb`, conferir `SHA256` do índice autenticado antes de `install_deb`; manter o cache
   de índice por no máximo o TTL definido e rejeitar índice expirado/ausente.
5. Falha de assinatura, chave ausente, `InRelease` inválido ou hash divergente devem **falhar
   fechado** com mensagem clara; não cair para o índice antigo silenciosamente nem desativar a
   verificação para manter compatibilidade.

## 3. Alternativas e impactos (decisão pendente da Direção)

| Alternativa | Prós | Contras/custos | Avaliação |
|---|---|---|---|
| **A. Embutir `gpgv` + bibliotecas no APK** (GnuPG 2.5.25 e libs Termux) com chave pinada | Usa implementação oficial; funciona já no primeiro bootstrap; sem criptografia própria | Aumenta o APK (gpgv ~0,5 MB + libs ~3 MB instaladas; compactado a medir), adiciona componentes GPL/LGPL e obrigações de aviso/fonte; superfície de atualização | Tecnicamente mais direto; exige decisão de licença/tamanho |
| **B. Baixar `gpgv` em etapa pinada** (hashes SHA-256 fixos no código + chave pinada) e então verificar todo o resto | APK pequeno; mantém GnuPG oficial | Bootstrap com hashes fixos precisa ser atualizado quando o Termux atualizar o pacote; ainda assim é um salto de confiança explícito e auditável; mais complexo | Viável, mas exige manutenção de pinos |
| **C. Biblioteca OpenPGP em Rust no núcleo** (ex.: crate consolidado, sem criptografia própria), compartilhada entre `Bootstrap` (JNI) e `toolbox` | Uma implementação para as duas rotas; sem processo extra; permite verificar antes de qualquer download | Aumenta dependências Rust, tamanho/tempo de build e superfície de auditoria; exige avaliar licença (ex.: LGPL/Apache) e atualizar `Cargo.lock`/inventário; ainda precisa de chave pinada | Bom candidato arquitetural, mas é mudança relevante a planejar |
| **D. Manter só HTTPS + SHA-256** | Custo zero | Não autentica o índice; qualquer comprometimento do CDN/índice pode trocar pacotes e hashes juntos | **Não resolve a lacuna; rejeitada como solução final** |

Nenhuma das alternativas A–C foi implementada nesta etapa para não introduzir dependências
criptográficas/arquiteturais sem autorização. A recomendação é **A** se o tamanho e as obrigações
GPL/LGPL forem aceitáveis, ou **C** se a Direção preferir manter o APK enxuto e centralizar a
verificação no núcleo Rust. Em qualquer caso, a chave deve ser pinada e a falha deve ser fechada.

## 4. Outros canais

- **npm (agentes):** o npm usa HTTPS e o campo `integrity` dos metadados do registry; o app também
  usa `--force` para builds musl não oficiais no Android. Não há verificação independente de
  assinatura do registry. Mitigação futura: instalar versões pinadas com `integrity`/lockfile e
  registrar hashes no projeto; não há mudança nesta etapa.
- **Antigravity:** o instalador oficial consulta um manifesto HTTPS (`…run.app/manifests/android_arm64.json`)
  e confere o `sha512` do `.tgz` publicado nele. O manifesto não tem assinatura separada; a confiança
  é TLS + domínio oficial. Mitigação futura: pinar versão/hash do manifesto ou usar canal oficial
  com metadados assinados, se disponível.

## 6. Validação ponta a ponta em ambiente isolado (KOG-A5)

`tools/trust-e2e.sh` cria um prefixo descartável (mesmo comprimento do prefixo do app), usa o `pkg`
real do APK instalado (`libkogtool.so`), o `gpgv` embutido e o repositório oficial do Termux, e
substitui o `curl` por um wrapper que adultera respostas sob demanda. Nenhuma credencial é usada e o
prefixo real do app não é tocado. Resultado em 2026-12-23: **7/7**.

| Caso | Esperado | Resultado |
|---|---|---|
| `InRelease` com 1 byte de conteúdo alterado | recusado pelo `gpgv`, nenhum índice gravado | ✅ |
| `Packages` com pacote injetado | recusado (tamanho/SHA-256 ≠ assinados) | ✅ |
| Índice legítimo | autenticado e gravado | ✅ |
| `.deb` com 1 byte alterado | recusado antes de extrair; nada registrado | ✅ |
| Instalação legítima (`libnpth`) | instalado e registrado | ✅ |
| Chaveiro pinado substituído no disco | restaurado do binário (`21c385d5…`) e verificação segue | ✅ |
| `Packages` em cache adulterado após a verificação | reverificado; pacote injetado não aparece | ✅ |

Observação do teste: acrescentar apenas espaços no fim de linhas do `InRelease` **não** invalida a
assinatura — o formato de texto assinado do OpenPGP os ignora por definição (RFC 4880 §7.1). Isso não
permite alterar nenhum hash ou campo; o teste usa alteração real de conteúdo.
