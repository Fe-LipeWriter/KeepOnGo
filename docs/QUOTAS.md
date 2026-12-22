# Investigação: widget de consumo de cotas (KOG-011-R)

Data: 2026-12-22 · Aparelho de desenvolvimento, dentro do KeepOnGo 0.7.4 · **Somente investigação: nada foi implementado.**

**Cota não é consumo de tokens.** "Cota" aqui é o limite da assinatura: percentual usado ou restante, janela de tempo e horário de renovação, *informado pelo provedor*. Contagens de tokens e custos estimados localmente **não** são cota e não devem ser exibidas como se fossem.

Regras seguidas: só fontes oficiais (saída dos CLIs, documentação pública); nenhuma engenharia reversa de autenticação; nenhuma credencial exibida ou registrada.

## Resumo

| Agente | Dado oficial de cota | Como | Verificado aqui | Custo | Confiabilidade |
|---|---|---|---|---|---|
| **Claude Code** | Utilização (0–1) das janelas de **5 h** e **7 dias**, `resetsAt`, estado, uso de excedente | Evento `rate_limit_event` no stream-json que o KeepOnGo **já lê** em cada execução | ✅ em 6 logs reais | **Zero** (chega junto com a tarefa) | Média: campo emitido pelo CLI oficial, mas sem documentação pública de formato; pode mudar entre versões |
| **Antigravity** | **Restante** (fração) por grupo de modelos ("Gemini Models", "Claude and GPT models"), janelas **semanal** e **5 h**, `reset_time` | Comando oficial `antigravity usage --json` | ✅ com conta real | ~4,3 s, 1 chamada de rede, processo curto | Alta: comando documentado no `--help`, saída JSON estruturada |
| **OpenCode (Go)** | Percentual e `resetsAt` das janelas **rolling (5 h)**, **weekly**, **monthly** | Endpoint documentado `GET https://opencode.ai/inference/go/v1/usage` com a chave da assinatura | ✅ HTTP 200 em 0,5 s | 1 requisição HTTPS pequena | Alta: endpoint publicado na documentação do OpenCode Go |
| **OpenCode (outros provedores)** | Nenhum dado de cota | `opencode stats` só soma **tokens/custo locais** | ✅ (não é cota) | — | Não serve para cota |
| **Codex** | Provável (janelas primária/secundária com percentual e renovação) | A confirmar: o CLI mostra limites em `/status` (interativo); verificar se `codex exec --json` e o `codex app-server` expõem o mesmo dado | ❌ binário ausente neste aparelho; login com problemas | — | **Não verificado: não implementar antes de confirmar com o CLI real** |

## Detalhes por agente

### Claude Code
- **Evidência:** linhas `{"type":"rate_limit_event","rate_limit_info":{…}}` nos logs `files/sessions/claude-*.jsonl` (hoje caem como evento `raw`). Exemplo (valores reais):
  `"unifiedWindows":{"five_hour":{"utilization":0.15,"resetsAt":1797850800,"status":"allowed"},"seven_day":{"utilization":0.36,"resetsAt":1797868800,"status":"allowed"}}`, além de `overageStatus` e `isUsingOverage`.
- **Obtenção:** reconhecer o evento no adaptador `claude.rs` e guardar o último valor com data e hora. Não há consulta sob demanda sem executar um turno: o comando `/usage` é interativo. Disparar um turno só para medir gastaria a própria cota e **não é recomendado**.
- **Autenticação:** nenhuma adicional (a do CLI).
- **Limitações:** o dado fica velho entre execuções, então o widget deve mostrar "atualizado há X". O formato não tem documentação pública, por isso o parser precisa ser tolerante e, na dúvida, ocultar o dado. Contas do Console (API) não têm essas janelas.

### Antigravity
- **Evidência:** `antigravity usage --json` → `command.data.groups[].buckets[]` com `window` (`weekly`/`5h`), `remaining_fraction` e `reset_time`, além de uma descrição oficial: a cota é consumida proporcionalmente ao custo dos tokens; o limite de 5 h distribui capacidade e o semanal depende do plano.
- **Obtenção:** executar o comando sob demanda pelo supervisor (mesmo ambiente dos agentes) e ler o JSON. Há campos de texto (`response`) que **não** devem ser lidos por análise de texto.
- **Custo:** cerca de 4 s e uma chamada de rede; aceitável sob demanda, não em sondagem constante.
- **Limitações:** o agente se atualiza sozinho, então o formato pode mudar; tratar campos ausentes. O Antigravity também imprime ruído de log no stderr, que deve ser ignorado.

### OpenCode / OpenCode Go
- **Evidência:** documentação oficial (opencode.ai/docs/go): limites de 5 h (20% do mensal), semanal (50%, renova segunda 00:00 UTC) e mensal; endpoint `GET /inference/go/v1/usage` com resposta `{"usage":{"rolling":{status,percent,resetsAt},"weekly":{…},"monthly":{…}}}`; 401 sem chave e 403 para chaves fora do Go. Verificado com a credencial existente no aparelho (HTTP 200).
- **Obtenção:** usar a chave que o próprio OpenCode guarda (`~/.local/share/opencode/auth.json`, entrada `opencode-go`), lida pelo app sem exibir, registrar ou enviar a terceiros. Ela só vai ao endpoint do próprio provedor.
- **Limitações:** só vale para assinaturas OpenCode Go. Outros provedores configurados no OpenCode (chaves da OpenAI, Anthropic etc.) não têm cota por esse caminho. `opencode stats` é **custo/tokens local estimado** e não deve ser apresentado como cota.

### Codex
- **Situação:** não foi possível verificar. O pacote npm está instalado, mas o binário nativo não, e o login do Codex segue com problemas (ver LIMITATIONS).
- **Próximo passo:** com o Codex instalado e autenticado, verificar se os eventos `exec --json` e o `app-server` (que o KeepOnGo já usa para listar modelos) trazem os limites. Até lá, o widget deve mostrar "indisponível", **sem estimativas**.

## Arquitetura proposta (futura, leve)

```
QuotaProvider (por agente)       fonte                         gatilho
  ClaudeQuota      ← rate_limit_event (passivo)          cada execução (custo zero)
  AntigravityQuota ← `antigravity usage --json`           sob demanda
  OpenCodeGoQuota  ← GET /inference/go/v1/usage           sob demanda
  CodexQuota       ← (a confirmar)                        —
        │
        ▼
QuotaCache (SharedPreferences): {agente, janelas[{nome, usado|restante %, resetsAt}], fonte, obtidoEm}
        │
        ▼
Widget na tela Agentes / cabeçalho: barras por janela + "renova às HH:mm" + "atualizado há X"
```

- **Modelo de dados único:** cada janela guarda nome, percentual usado (o Antigravity informa o restante, que é convertido), `resetsAt`, estado e origem. Os campos ausentes ficam vazios: nunca preenchidos com estimativas.
- **Atualização sob demanda:** ao abrir a tela Agentes ou tocar em "atualizar", com cache mínimo de 5 min para as fontes de rede. A fonte do Claude é passiva e não custa nada.
- **Sem sondagem em segundo plano** e sem acordar o aparelho; a leitura respeita o modo econômico.
- **Execução:** dentro do núcleo (supervisor/`kogtool`), que já tem o ambiente e o proxy DNS; o resultado em JSON vai para a interface por JNI, como o catálogo de modelos.
- **Privacidade:** credenciais nunca passam pela interface nem pelos logs; nenhuma telemetria.
- **Rótulos honestos:** "Cota oficial" só para essas fontes; o custo local do OpenCode, se exibido, aparece como "custo estimado (não é cota)".

## Restrições
- Os formatos do Claude (sem documentação pública) e do Antigravity (atualização automática) podem mudar sem aviso; o parser deve degradar para "indisponível".
- Consultar cota não deve consumir cota: nunca disparar turnos de modelo só para medir.
- Termos dos provedores: as fontes acima são saídas oficiais dos próprios CLIs ou endpoints documentados. Nenhum mecanismo privado foi investigado ou usado.
