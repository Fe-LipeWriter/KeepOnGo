# Cadeia de confiança dos repositórios de pacotes (KOG-A3)

Data da investigação: 2026-12-23. **Estado: investigado e documentado; a verificação de assinatura
dos metadados ainda não está implementada no APK.** A verificação SHA-256 de `.deb` introduzida na
KOG-A2 permanece ativa e não foi desativada.

## 1. Situação atual (o que existe e o que falta)

| Etapa | Hoje | Lacuna |
|---|---|---|
| Transporte | HTTPS para `packages.termux.dev` e `registry.npmjs.org` | TLS protege o canal, não autentica metadados após o cache/CDN |
| Índice Termux (`Packages`) | Baixado por HTTPS e usado para obter `Filename`/`SHA256` | O índice em si **não é verificado contra `InRelease` assinada** |
| Pacote `.deb` Termux | `SHA256` conferido contra o índice (`Bootstrap.kt`, `toolbox.rs`) | Só prova correspondência com o índice não autenticado |
| Manifesto do Antigravity | HTTPS + `sha512` do `.tgz` informado pelo próprio manifesto | O manifesto não tem assinatura independente; mesma origem TLS |
| Agentes npm | HTTPS + `integrity` do próprio npm | Metadados do registry não têm assinatura verificada pelo app; `--force` instala builds musl |

A KOG-A2 deixou essa lacuna registrada em `docs/LIMITATIONS.md`. Nenhuma verificação foi removida ou
afrouxada nesta etapa.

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
