//! Google Antigravity CLI (sucessor do Gemini CLI para contas Google): servidor ACP oficial `antigravity acp`.
//! Modelo e esforço são aplicados pelo protocolo (session/set_config_option ou session/set_model)
//! e confirmados pelo eco do agente, como no OpenCode.
use super::*;
use crate::event::AgentEvent as E;

pub struct Antigravity;

impl Adapter for Antigravity {
    fn id(&self) -> &'static str { "antigravity" }

    fn command(&self, t: &TaskSpec) -> (String, Vec<String>) {
        // Permissões interativas via session/request_permission; "auto" aprova tudo (pasta confiável)
        let mut a: Vec<String> = vec!["acp".into(), "--disable-telemetry".into()];
        if t.mode() == "auto" { a.push("--dangerously-skip-permissions".into()); }
        a.extend(t.extra_args.iter().cloned());
        ("antigravity".into(), a)
    }

    fn protocol(&self, t: &TaskSpec) -> Box<dyn crate::protocol::Protocol> { Box::new(crate::protocol::Acp::new(t)) }

    fn parse_line(&self, _v: &Value) -> Vec<E> { vec![] }
}
