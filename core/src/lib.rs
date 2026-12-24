// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! keepongo-core: supervisor de agentes de IA para o KeepOnGo.
pub mod attach;
pub mod inventory;
pub mod adapters;
pub mod event;
pub mod models;
pub mod pkg;
pub mod protocol;
pub mod proxy;
pub mod pty;
pub mod quotas;
pub mod redact;
pub mod supervisor;
pub mod toolbox;
pub mod trust;

#[cfg(target_os = "android")]
mod jni_bridge;
