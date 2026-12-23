// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
package dev.keepongo.core

/**
 * Redação de tokens, chaves de API e segredos em relatórios de falha e logs técnicos (KOG-A2).
 * Sem dependências do Android: testável na JVM em tools/tests/SecurityTest.kt.
 */
object Redact {
    private val ENV_PATTERNS = listOf(
        Regex("""\b(ANTHROPIC_API_KEY|CLAUDE_CODE_OAUTH_TOKEN|OPENAI_API_KEY|CODEX_API_KEY|GEMINI_API_KEY|OPENROUTER_API_KEY)=([^\s"']+)"""),
        Regex("""(?i)(Authorization:\s*Bearer\s+|Bearer\s+)([A-Za-z0-9._+/=-]{12,})"""),
    )
    private val TOKEN_PATTERN = Regex("""(?<![A-Za-z0-9])(sk-ant-|sk-proj-|sk-live-|sk-test-|sk-|AIza|ghp_|gho_|ghu_|ghs_|xoxb-|xoxp-)[A-Za-z0-9._-]{8,}""")

    fun text(input: String): String {
        var out = input
        for (re in ENV_PATTERNS) {
            out = re.replace(out) { m -> "${m.groupValues[1]}=[REDACTED]" }
        }
        out = TOKEN_PATTERN.replace(out, "[REDACTED]")
        return out
    }
}
