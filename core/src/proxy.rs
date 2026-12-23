// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 KeepOnGo contributors
//! Proxy HTTP local (CONNECT + encaminhamento de URI absoluta) que resolve nomes pelo bionic.
//!
//! Binários musl (ex.: Claude Code linux-arm64-musl) leem /etc/resolv.conf, que não existe
//! no Android: o DNS falha com EAI_AGAIN. Exportando HTTPS_PROXY=http://kog:<token>@127.0.0.1:<porta>,
//! o agente só disca um IP literal e a resolução acontece aqui (getaddrinfo do bionic → netd).
//! O loopback é compartilhado entre apps, então exigimos um token (Proxy-Authorization).
use anyhow::Result;
use std::sync::Arc;
use tokio::io::{AsyncBufReadExt, AsyncReadExt, AsyncWriteExt, BufReader};
use tokio::net::{TcpListener, TcpStream};

pub struct Proxy {
    pub port: u16,
    pub token: String,
}

impl Proxy {
    /// URL para HTTPS_PROXY/HTTP_PROXY.
    pub fn url(&self) -> String {
        format!("http://kog:{}@127.0.0.1:{}", self.token, self.port)
    }
}

fn random_token() -> String {
    let mut b = [0u8; 16];
    if let Ok(mut f) = std::fs::File::open("/dev/urandom") {
        use std::io::Read;
        let _ = f.read_exact(&mut b);
    }
    b.iter().map(|x| format!("{x:02x}")).collect()
}

fn b64(s: &str) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let d = s.as_bytes();
    let mut o = String::new();
    for c in d.chunks(3) {
        let n = (c[0] as u32) << 16 | (*c.get(1).unwrap_or(&0) as u32) << 8 | *c.get(2).unwrap_or(&0) as u32;
        for i in 0..4 {
            if i <= c.len() { o.push(T[(n >> (18 - 6 * i) & 63) as usize] as char) } else { o.push('=') }
        }
    }
    o
}

/// Inicia o proxy no runtime atual; devolve porta e token.
pub async fn start() -> Result<Proxy> {
    let listener = TcpListener::bind("127.0.0.1:0").await?;
    let port = listener.local_addr()?.port();
    let token = random_token();
    let expected: Arc<str> = format!("basic {}", b64(&format!("kog:{token}"))).to_lowercase().into();
    tokio::spawn(async move {
        loop {
            let Ok((sock, _)) = listener.accept().await else { continue };
            let expected = expected.clone();
            tokio::spawn(async move {
                let _ = handle(sock, &expected).await;
            });
        }
    });
    Ok(Proxy { port, token })
}

async fn handle(sock: TcpStream, expected: &str) -> Result<()> {
    let mut rd = BufReader::new(sock);
    let mut head = String::new();
    // Lê cabeçalhos da requisição ao proxy
    let mut lines = vec![];
    loop {
        let mut l = String::new();
        if rd.read_line(&mut l).await? == 0 { return Ok(()); }
        if l == "\r\n" || l == "\n" { break; }
        head.push_str(&l);
        lines.push(l);
        if head.len() > 64 * 1024 { return Ok(()); }
    }
    let Some(first) = lines.first() else { return Ok(()) };
    let mut parts = first.split_whitespace();
    let (method, target) = (parts.next().unwrap_or(""), parts.next().unwrap_or("").to_string());
    let authorized = lines.iter().any(|l| {
        let l = l.to_lowercase();
        l.starts_with("proxy-authorization:") && l["proxy-authorization:".len()..].trim() == expected
    });
    if !authorized {
        rd.get_mut().write_all(b"HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"kog\"\r\nContent-Length: 0\r\n\r\n").await?;
        return Ok(());
    }
    if method.eq_ignore_ascii_case("CONNECT") {
        let upstream = match TcpStream::connect(&target).await {
            Ok(s) => s,
            Err(_) => {
                rd.get_mut().write_all(b"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\n\r\n").await?;
                return Ok(());
            }
        };
        let _ = upstream.set_nodelay(true);
        rd.get_mut().write_all(b"HTTP/1.1 200 Connection Established\r\n\r\n").await?;
        let buffered = rd.buffer().to_vec();
        let mut client = rd.into_inner();
        let mut upstream = upstream;
        if !buffered.is_empty() { upstream.write_all(&buffered).await?; }
        tokio::io::copy_bidirectional(&mut client, &mut upstream).await?;
        return Ok(());
    }
    // Encaminhamento HTTP simples: "GET http://host[:porta]/caminho HTTP/1.1"
    let Some(rest) = target.strip_prefix("http://") else {
        rd.get_mut().write_all(b"HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\n\r\n").await?;
        return Ok(());
    };
    let (hostport, path) = rest.split_once('/').map(|(h, p)| (h.to_string(), format!("/{p}"))).unwrap_or((rest.to_string(), "/".into()));
    let addr = if hostport.contains(':') { hostport.clone() } else { format!("{hostport}:80") };
    let mut upstream = TcpStream::connect(&addr).await?;
    let version = first.split_whitespace().nth(2).unwrap_or("HTTP/1.1");
    let mut req = format!("{method} {path} {version}\r\n");
    for l in &lines[1..] {
        if !l.to_lowercase().starts_with("proxy-") { req.push_str(l); }
    }
    req.push_str("\r\n");
    upstream.write_all(req.as_bytes()).await?;
    let buffered = rd.buffer().to_vec();
    let mut client = rd.into_inner();
    if !buffered.is_empty() { upstream.write_all(&buffered).await?; }
    tokio::io::copy_bidirectional(&mut client, &mut upstream).await?;
    let _ = client.read(&mut [0u8; 0]).await;
    Ok(())
}

#[cfg(test)]
mod tests {
    #[test]
    fn base64() {
        assert_eq!(super::b64("kog:abc"), "a29nOmFiYw==");
        assert_eq!(super::b64("ab"), "YWI=");
    }
}
