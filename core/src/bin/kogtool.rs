// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Ferramenta embutida no APK (libkogtool.so), exposta no PATH do app:
//!   pkg …                  → gerenciador de ferramentas sob demanda (toolbox.rs)
//!   kogtool providers      → provedores do OpenCode em JSON (para o login nativo)
fn main() {
    let mut args: Vec<String> = std::env::args().collect();
    let argv0 = args.remove(0);
    let name = std::path::Path::new(&argv0).file_name().and_then(|s| s.to_str()).unwrap_or("").to_string();
    // Chamado como "pkg" (symlink/script) ou "kogtool pkg …"
    let (cmd, rest) = if name == "pkg" { ("pkg".to_string(), args) } else if args.is_empty() { (String::new(), args) } else { (args[0].clone(), args[1..].to_vec()) };
    let code = match cmd.as_str() {
        "pkg" => keepongo_core::toolbox::cli(&rest).unwrap_or_else(|e| { eprintln!("pkg: {e:#}"); 1 }),
        "providers" => match keepongo_core::models::opencode_providers(&std::env::var("HOME").unwrap_or_default()) {
            Ok(j) => { println!("{j}"); 0 }
            Err(e) => { eprintln!("{e:#}"); 1 }
        },
        _ => { eprintln!("uso: kogtool pkg … | kogtool providers"); 2 }
    };
    std::process::exit(code);
}
