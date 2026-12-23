#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
#
# Validação ponta a ponta da cadeia de confiança de pacotes (InRelease/gpgv -> Packages -> .deb)
# em um prefixo ISOLADO e descartável. Usa o `pkg` real (libkogtool.so) do app instalado, o repositório
# oficial do Termux e um `curl` substituto que adultera respostas quando KOG_TAMPER pede.
# Não usa credenciais; não toca no prefixo real do app.
#
# uso (dentro do KeepOnGo): sh tools/trust-e2e.sh            [PKG=pacote pequeno, padrão libnpth]
set -u
REAL=${KOG_PREFIX:-${PREFIX:?defina PREFIX}}
BASE=$(dirname "$REAL")
T=${KOG_TRUST_PREFIX:-$BASE/kgt}      # 31 bytes no app (mesmo comprimento do prefixo Termux)
TH=${KOG_TRUST_HOME:-$BASE/kgth}      # 32 bytes
PKGBIN=${PKGBIN:-$REAL/bin/pkg}
P=${PKG:-libnpth}
[ ${#T} -eq 31 ] && [ ${#TH} -eq 32 ] || { echo "prefixo/home de teste precisam de 31/32 bytes: $T $TH" >&2; exit 2; }

rm -rf "$T" "$TH"; mkdir -p "$T/bin" "$T/lib" "$T/tmp" "$TH"
ln -s "$(readlink -f "$REAL/bin/gpgv")" "$T/bin/gpgv"
cp -r "$REAL/lib/kog-gpg" "$T/lib/kog-gpg"
cat > "$T/bin/curl" <<EOF
#!/system/bin/sh
# curl real + adulteração controlada (simula espelho/CDN comprometido)
"$REAL/bin/curl" "\$@" || exit \$?
out=""; url=""; prev=""
for a in "\$@"; do [ "\$prev" = "-o" ] && out=\$a; prev=\$a; url=\$a; done
[ -n "\$out" ] || exit 0
case "\${KOG_TAMPER:-none}:\$url" in
  # altera 1 byte de conteúdo do texto assinado (espaços finais não servem: o OpenPGP os ignora)
  inrelease:*InRelease) printf 'Z' | dd of="\$out" bs=1 seek=300 conv=notrunc 2>/dev/null;;
  packages:*Packages)   printf '\nPackage: evil\nVersion: 1\nFilename: x\n' >> "\$out";;
  deb:*.deb)            printf 'X' | dd of="\$out" bs=1 seek=200 conv=notrunc 2>/dev/null;;
esac
exit 0
EOF
chmod 700 "$T/bin/curl"

run() { KOG_PREFIX="$T" PREFIX="$T" HOME="$TH" KOG_TAMPER="$1" "$PKGBIN" $2 >"$T/tmp/out.txt" 2>&1; echo $?; }
pass=0; fail=0
ok() { echo "ok    $1"; pass=$((pass+1)); }
bad() { echo "FALHA $1"; sed 's/^/      | /' "$T/tmp/out.txt" | tail -5; fail=$((fail+1)); }
installed() { grep -q "^$P=" "$T/var/lib/kogpkg/installed" 2>/dev/null; }

# 1. InRelease adulterado (assinatura deixa de conferir) -> recusa, sem índice gravado
rc=$(run inrelease update)
if [ "$rc" -ne 0 ] && [ ! -f "$T/var/lib/kogpkg/Packages" ]; then ok "InRelease adulterado recusado (gpgv)"; else bad "InRelease adulterado"; fi
# 2. Packages adulterado (hash/tamanho divergem do InRelease assinado) -> recusa
rc=$(run packages update)
if [ "$rc" -ne 0 ] && [ ! -f "$T/var/lib/kogpkg/Packages" ]; then ok "Packages adulterado recusado (SHA256/tamanho assinados)"; else bad "Packages adulterado"; fi
# 3. Instalação legítima
rc=$(run none update)
if [ "$rc" -eq 0 ] && [ -f "$T/var/lib/kogpkg/Packages" ]; then ok "índice legítimo autenticado"; else bad "índice legítimo"; fi
# 4. .deb adulterado -> recusa antes de instalar, nada registrado nem extraído
rc=$(run deb "install $P")
if [ "$rc" -ne 0 ] && ! installed && [ ! -f "$T/var/lib/kogpkg/files/$P.list" ]; then ok ".deb adulterado recusado (nada instalado)"; else bad ".deb adulterado"; fi
# 5. Instalação legítima do mesmo pacote
rc=$(run none "install $P")
if [ "$rc" -eq 0 ] && installed && [ -s "$T/var/lib/kogpkg/files/$P.list" ]; then ok "instalação legítima de $P"; else bad "instalação legítima"; fi
# 6. Chaveiro pinado substituído no disco -> restaurado a partir do binário (raiz não vem do disco/rede)
printf 'lixo' > "$T/var/lib/kogpkg/termux-autobuilds.gpg"
rc=$(run none update)
if [ "$rc" -eq 0 ] && [ "$(sha256sum "$T/var/lib/kogpkg/termux-autobuilds.gpg" | cut -c1-8)" = "21c385d5" ]; then ok "chaveiro adulterado restaurado do binário"; else bad "chaveiro pinado"; fi
# 7. Índice em cache adulterado após verificação -> não é aceito (reverificado e baixado de novo)
printf '\nPackage: evil\n' >> "$T/var/lib/kogpkg/Packages"
rc=$(run none "search evil")
if ! grep -q "^evil " "$T/tmp/out.txt"; then ok "cache adulterado reverificado (pacote injetado ignorado)"; else bad "cache adulterado"; fi

echo "resultado: $pass ok, $fail falha(s)"
rm -rf "$T" "$TH"
[ "$fail" -eq 0 ]
