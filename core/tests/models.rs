// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
// Saída real de `opencode models --verbose` capturada no aparelho (2026-12-21)
#[test]
fn opencode_variants_from_real_output() {
    let text = include_str!("opencode_models_verbose.txt");
    let m = keepongo_core::models::parse_variants(text);
    assert_eq!(m.get("opencode/deepseek-v4.1-flash-free").unwrap(), &vec!["low".to_string(), "high".into(), "max".into()]);
    assert!(m.get("opencode/big-pickle").unwrap().is_empty());
    assert_eq!(m.len(), 10);
}
