#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
# Build completo do KeepOnGo no próprio Android (aarch64), sem Gradle e sem computador:
#   cargo (núcleo Rust) → kotlinc → d8 → aapt2 → zip alinhado → apksigner.
# Requisitos e receita completa: docs/BUILD.md
# Variáveis: KOG_PREFIX (runtime; ou PREFIX), KOG_SDK (android.jar + keystore), KOG_ALPINE (opcional),
#            KOG_KEYSTORE/KOG_KEY_ALIAS/KOG_KS_PASS/KOG_KEY_PASS (assinatura independente).
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOG="$ROOT/tools/kog"
OUT="$ROOT/build"; APP="$ROOT/android/app/src/main"
APP_PREFIX=/data/data/dev.keepongo.app/usr
APP_HOME=/data/data/dev.keepongo.app/home
if [ -n "${KOG_PREFIX:-}" ]; then K=$KOG_PREFIX
elif [ -n "${PREFIX:-}" ]; then K=$PREFIX
elif [ -d "$APP_PREFIX" ]; then K=$APP_PREFIX
else echo "ERRO: defina KOG_PREFIX (prefixo do runtime Android aarch64; ex.: \$PREFIX do Termux)." >&2; exit 1; fi
INAPP=0; [ "$K" = "$APP_PREFIX" ] && INAPP=1
SDK=${KOG_SDK:-$HOME/.kogsdk}
[ -f "$SDK/android.jar" ] || { echo "ERRO: android.jar não encontrado em $SDK (defina KOG_SDK; ver docs/BUILD.md)." >&2; exit 1; }
MUSL=${KOG_ALPINE:-$SDK/alpine}
NATIVE=$(dirname "${KOG_MUSL_LDSO:-/nenhum/libldmusl.so}")
# versionCode fixo e monotonicamente crescente no repositório (independente do relógio; incrementar a cada release).
PKG=dev.keepongo.app; VERSION_CODE=${VERSION_CODE:-179801006}; VERSION_NAME=0.7.6r6
mkdir -p "$OUT"; rm -rf "$OUT/classes" "$OUT/dex" "$OUT/lib"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/lib/arm64-v8a"

echo "== 1/6 runtime nativo (hooks, loaders, bash)"
sh "$ROOT/runtime/kogexec/build.sh" >/dev/null
L="$OUT/lib/arm64-v8a"
cp "$ROOT/runtime/kogexec/libkogexec.so" "$ROOT/runtime/kogexec/libkogexec-musl.so" "$L/"
cp "$ROOT/runtime/kogexec/kogload" "$L/libkogload.so"
if [ -d "$MUSL" ]; then
  [ -f "$MUSL/root/lib/ld-musl-aarch64.so.1" ] || { echo "ERRO: $MUSL/root/lib/ld-musl-aarch64.so.1 ausente." >&2; exit 1; }
  cp "$MUSL/root/lib/ld-musl-aarch64.so.1" "$L/libldmusl.so"
  cp -L "$MUSL/ext/usr/lib/libstdc++.so.6" "$L/libmuslstdcxx.so"
  cp -L "$MUSL/ext/usr/lib/libgcc_s.so.1" "$L/libmuslgcc.so"
elif [ "$INAPP" = 1 ] && [ -f "$NATIVE/libldmusl.so" ]; then
  # Dentro do KeepOnGo: reaproveita as bibliotecas musl do APK instalado (KOG_MUSL_LDSO)
  cp "$NATIVE/libldmusl.so" "$NATIVE/libmuslstdcxx.so" "$NATIVE/libmuslgcc.so" "$L/"
else
  echo "ERRO: forneça $SDK/alpine (ver docs/BUILD.md) ou compile dentro do app com KOG_MUSL_LDSO definido." >&2; exit 1
fi
GPGV_SRC=$( [ -d "$SDK/gpgv" ] && echo "$SDK/gpgv" || echo "$NATIVE" )
for g in libgpgv.so libgcrypt.so libgpg-error.so libassuan.so libnpth.so libgpgbz2.so libgpgz.so; do
  [ -f "$GPGV_SRC/$g" ] || { echo "ERRO: $g ausente em $GPGV_SRC (ver docs/PACKAGE_TRUST.md)" >&2; exit 1; }
  cp "$GPGV_SRC/$g" "$L/"
done
# bash do prefixo do host relocado para o prefixo do app (31/32 bytes, troca no lugar)
HOST_PREFIX=${KOG_HOST_PREFIX:-$K}
HOST_HOME=${KOG_HOST_HOME:-${KOG_HOME:-$HOME}}
python3 - "$L/libbash.so" "$K/bin/bash" "$HOST_PREFIX" "$HOST_HOME" "$APP_PREFIX" "$APP_HOME" <<'PY'
import sys
out, src, hp, hh, ap, ah = sys.argv[1:7]
if len(hp) != len(ap) or len(hh) != len(ah):
    sys.exit(f"ERRO: prefixo/home do host precisam ter {len(ap)}/{len(ah)} bytes (atual {len(hp)}/{len(hh)}); use KOG_HOST_PREFIX/KOG_HOST_HOME.")
d = open(src, "rb").read().replace(hp.encode(), ap.encode()).replace(hh.encode(), ah.encode())
open(out, "wb").write(d)
PY

echo "== 2/6 núcleo Rust"
TARGET_DIR="${CARGO_TARGET_DIR:-$( [ $INAPP = 1 ] && echo "$HOME/tmp/kog-target" || echo "$ROOT/core/target" )}"
(cd "$ROOT/core" && CARGO_TARGET_DIR="$TARGET_DIR" sh "$KOG" cargo build --release --lib --bin kogtool)
cp "$TARGET_DIR/release/libkeepongo_core.so" "$OUT/lib/arm64-v8a/"
cp "$TARGET_DIR/release/kogtool" "$OUT/lib/arm64-v8a/libkogtool.so"
sh "$KOG" llvm-strip "$OUT/lib/arm64-v8a/libkeepongo_core.so" 2>/dev/null || true

echo "== 3/6 Kotlin"
KLIB=$K/opt/kotlin/lib
[ -d "$KLIB" ] || KLIB=$(dirname "$(find "$K" -name kotlin-stdlib.jar | head -1)")
[ -f "$KLIB/kotlin-stdlib.jar" ] || { echo "ERRO: kotlin-stdlib.jar não encontrado no runtime $K (pkg install kotlin)." >&2; exit 1; }
sh "$KOG" kotlinc -nowarn -jvm-target 17 -no-reflect -no-jdk -classpath "$SDK/android.jar" \
  -d "$OUT/classes" $(find "$APP/java" -name '*.kt')

if [ "${USE_R8:-0}" = 1 ]; then
  echo "== 4/6 R8 (opt-in: USE_R8=1)"
  CLASSJAR="$OUT/app-classes.jar"; rm -f "$CLASSJAR"
  (cd "$OUT/classes" && python3 -c "import zipfile,os,sys;z=zipfile.ZipFile(sys.argv[1],'w')
[z.write(os.path.join(r,f),os.path.relpath(os.path.join(r,f),'.')) for r,_,fs in os.walk('.') for f in fs]" "$CLASSJAR")
  sh "$KOG" java -Xmx768m -cp "$K/share/java/d8.jar" com.android.tools.r8.R8 --release --min-api 29 \
    --lib "$SDK/android.jar" --pg-conf "$ROOT/tools/r8-rules.pro" --output "$OUT/dex" "$CLASSJAR" "$KLIB/kotlin-stdlib.jar" > "$OUT/r8.log" 2>&1
else
  echo "== 4/6 d8"
  sh "$KOG" d8 --release --min-api 29 --lib "$SDK/android.jar" --output "$OUT/dex" \
    $(find "$OUT/classes" -name '*.class') "$KLIB/kotlin-stdlib.jar" > "$OUT/d8.log" 2>&1
fi
[ -f "$OUT/dex/classes.dex" ] || { echo "ERRO: classes.dex não gerado"; exit 1; }

echo "== 5/6 aapt2"
sed "s#<manifest #<manifest package=\"$PKG\" #" "$APP/AndroidManifest.xml" > "$OUT/AndroidManifest.xml"
rm -rf "$OUT/res.zip"; sh "$KOG" aapt2 compile --dir "$APP/res" -o "$OUT/res.zip"
sh "$KOG" aapt2 link -o "$OUT/base.apk" -I "$SDK/android.jar" --manifest "$OUT/AndroidManifest.xml" -R "$OUT/res.zip" --auto-add-overlay -A "$APP/assets" \
  --min-sdk-version 29 --target-sdk-version 35 --version-code "$VERSION_CODE" --version-name "$VERSION_NAME"
python3 "$ROOT/tools/apkzip.py" "$OUT/base.apk" "$OUT/unsigned.apk" "$OUT/dex/classes.dex=classes.dex" \
  $(for f in "$OUT"/lib/arm64-v8a/*.so; do printf '%s=lib/arm64-v8a/%s ' "$f" "$(basename "$f")"; done)

echo "== 6/6 assinatura"
KS=${KOG_KEYSTORE:-$SDK/debug.keystore}
KS_ALIAS=${KOG_KEY_ALIAS:-kog}
KS_PASS=${KOG_KS_PASS:-android}
KEY_PASS=${KOG_KEY_PASS:-$KS_PASS}
if [ ! -f "$KS" ] && [ "${KOG_NEW_KEY:-0}" != 1 ]; then
  echo "ERRO: keystore não encontrada em $KS. Configure KOG_KEYSTORE (sua chave) ou use KOG_NEW_KEY=1 para uma chave de desenvolvimento (incompatível com atualização da chave oficial)." >&2
  exit 1
fi
if [ ! -f "$KS" ]; then
  mkdir -p "$(dirname "$KS")"
  sh "$KOG" keytool -genkeypair -keystore "$KS" -storepass "$KS_PASS" -keypass "$KEY_PASS" -alias "$KS_ALIAS" \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=KeepOnGo Debug" >/dev/null
fi
sh "$KOG" apksigner sign --ks "$KS" --ks-pass "pass:$KS_PASS" --ks-key-alias "$KS_ALIAS" --key-pass "pass:$KEY_PASS" \
  --out "$OUT/KeepOnGo.apk" "$OUT/unsigned.apk"
sh "$KOG" apksigner verify "$OUT/KeepOnGo.apk"
ls -la "$OUT/KeepOnGo.apk"
