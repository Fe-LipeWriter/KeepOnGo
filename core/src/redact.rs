// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Redação de tokens, chaves de API e segredos em logs técnicos e erros (KOG-A2).
//! Nunca aplicado a `AgentEvent::Message` ou `Thinking` para não alterar respostas dos agentes.

const PREFIXES: &[&str] = &[
    "sk-ant-", "sk-proj-", "sk-live-", "sk-test-", "sk-",
    "AIza", "ghp_", "gho_", "ghu_", "ghs_", "xoxb-", "xoxp-",
];

const ENV_KEYS: &[&str] = &[
    "ANTHROPIC_API_KEY=", "CLAUDE_CODE_OAUTH_TOKEN=", "OPENAI_API_KEY=",
    "CODEX_API_KEY=", "GEMINI_API_KEY=", "OPENROUTER_API_KEY=",
    "Bearer ", "bearer ",
];

fn is_tok_char(b: u8) -> bool {
    b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'.' | b'+' | b'/' | b'=')
}

/// Substitui segredos conhecidos por `[REDACTED]`.
pub fn redact(input: &str) -> String {
    let mut out = input.to_string();
    for &key in ENV_KEYS {
        let mut start = 0;
        while let Some(pos) = out[start..].find(key) {
            let vstart = start + pos + key.len();
            let vend = out.as_bytes()[vstart..].iter().position(|&b| !is_tok_char(b))
                .map(|i| vstart + i).unwrap_or(out.len());
            if vend > vstart {
                out.replace_range(vstart..vend, "[REDACTED]");
                start = vstart + "[REDACTED]".len();
            } else {
                start = vstart;
            }
        }
    }
    for &pfx in PREFIXES {
        let mut start = 0;
        while let Some(pos) = out[start..].find(pfx) {
            let abs = start + pos;
            // Evita falso positivo no meio de uma palavra/identificador.
            if abs > 0 && out.as_bytes()[abs - 1].is_ascii_alphanumeric() {
                start = abs + pfx.len();
                continue;
            }
            let vend = out.as_bytes()[abs..].iter().position(|&b| !is_tok_char(b))
                .map(|i| abs + i).unwrap_or(out.len());
            if vend - abs >= pfx.len() + 8 {
                out.replace_range(abs..vend, "[REDACTED]");
                start = abs + "[REDACTED]".len();
            } else {
                start = abs + pfx.len();
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::redact;

    #[test]
    fn redacts_api_keys_and_bearer_tokens() {
        let s = "err OPENAI_API_KEY=sk-proj-abc123456789xyz e Bearer eyJhbGciOiJIUzI1NiJ9.aaa.bbb";
        let r = redact(s);
        assert!(!r.contains("sk-proj-abc123456789xyz"));
        assert!(!r.contains("eyJhbGciOiJIUzI1NiJ9"));
        assert!(r.contains("[REDACTED]"));
    }

    #[test]
    fn preserves_normal_text() {
        let s = "Falha ao abrir /data/data/dev.keepongo.app/usr/bin/bash (codigo 2)";
        assert_eq!(redact(s), s);
    }
}
