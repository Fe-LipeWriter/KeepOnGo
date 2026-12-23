#!/system/bin/sh
# Build completo do KeepOnGo NO PRÓPRIO ANDROID, sem Gradle e sem computador:
#   cargo (núcleo Rust) → kotlinc → d8 → aapt2 → zip alinhado → apksigner.
# Requer a toolchain instalada por: python3 tools/kogpkg.py install rust openjdk-21 kotlin d8 aapt2 apksigner
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOG="$ROOT/tools/kog"
OUT="$ROOT/build"; APP="$ROOT/android/app/src/main"
# Caminhos: padrão = ambiente de desenvolvimento no VSCodroid; dentro do KeepOnGo, o próprio prefixo/APK.
INAPP=0; [ "$KOG_PREFIX" = /data/data/dev.keepongo.app/usr ] && INAPP=1
K=${KOG_PREFIX:-/data/data/com.vscodroid/kogusr}
SDK=${KOG_SDK:-$( [ $INAPP = 1 ] && echo "$HOME/.kogsdk" || echo /data/data/com.vscodroid/kogsdk)}
NATIVE=$(dirname "${KOG_MUSL_LDSO:-/nenhum/libldmusl.so}")
PKG=dev.keepongo.app; VERSION_CODE=${VERSION_CODE:-$(date +%s | cut -c1-9)}; VERSION_NAME=0.7.6r3
mkdir -p "$OUT"; rm -rf "$OUT/classes" "$OUT/dex" "$OUT/lib"; mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/lib/arm64-v8a"

echo "== 1/6 runtime nativo (hooks, loaders, bash)"
sh "$ROOT/runtime/kogexec/build.sh" >/dev/null
L="$OUT/lib/arm64-v8a"
cp "$ROOT/runtime/kogexec/libkogexec.so" "$ROOT/runtime/kogexec/libkogexec-musl.so" "$L/"
cp "$ROOT/runtime/kogexec/kogload" "$L/libkogload.so"
MUSL=$SDK/alpine
if [ -d "$MUSL" ]; then
  cp "$MUSL/root/lib/ld-musl-aarch64.so.1" "$L/libldmusl.so"
  cp -L "$MUSL/ext/usr/lib/libstdc++.so.6" "$L/libmuslstdcxx.so"
  cp -L "$MUSL/ext/usr/lib/libgcc_s.so.1" "$L/libmuslgcc.so"
else
  # Dentro do KeepOnGo: reaproveita as bibliotecas musl do APK instalado
  cp "$NATIVE/libldmusl.so" "$NATIVE/libmuslstdcxx.so" "$NATIVE/libmuslgcc.so" "$L/"
fi
# bash do Termux relocado do prefixo de desenvolvimento para o do app (31/32 bytes, troca no lugar)
python3 - "$L/libbash.so" "$K/bin/bash" <<'PY'
import sys
d = open(sys.argv[2], "rb").read()
d = d.replace(b"/data/data/com.vscodroid/kogusr", b"/data/data/dev.keepongo.app/usr")
d = d.replace(b"/data/data/com.vscodroid/koghome", b"/data/data/dev.keepongo.app/home")
open(sys.argv[1], "wb").write(d)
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
sh "$KOG" kotlinc -nowarn -jvm-target 17 -no-reflect -no-jdk -classpath "$SDK/android.jar" \
  -d "$OUT/classes" $(find "$APP/java" -name '*.kt')

if [ "${USE_R8:-0}" = 1 ]; then
  # Opcional e EXPERIMENTAL: na v0.3.0 o app fechava ao abrir; o R8 foi a principal suspeita e saiu do padrão.
  echo "== 4/6 R8 (opt-in: USE_R8=1)"
  CLASSJAR="$OUT/app-classes.jar"; rm -f "$CLASSJAR"
  (cd "$OUT/classes" && python3 -c "import zipfile,os,sys;z=zipfile.ZipFile(sys.argv[1],'w')
[z.write(os.path.join(r,f),os.path.relpath(os.path.join(r,f),'.')) for r,_,fs in os.walk('.') for f in fs]" "$CLASSJAR")
  sh "$KOG" java -Xmx768m -cp "$K/share/java/d8.jar" com.android.tools.r8.R8 --release --min-api 29 \
    --lib "$SDK/android.jar" --pg-conf "$ROOT/tools/r8-rules.pro" --output "$OUT/dex" "$CLASSJAR" "$KLIB/kotlin-stdlib.jar" > "$OUT/r8.log" 2>&1
else
  # Padrão: d8, o mesmo pipeline da v0.2 (que abria normalmente)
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
KS=$SDK/debug.keystore
# Nunca gera chave nova em silêncio: outra assinatura impede instalar por cima (perde a atualização no lugar)
if [ ! -f "$KS" ] && [ "${KOG_NEW_KEY:-0}" != 1 ]; then echo "ERRO: $KS não encontrada. Copie a chave original (ou use KOG_NEW_KEY=1 para criar outra, sem compatibilidade)."; exit 1; fi
[ -f "$KS" ] || sh "$KOG" keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias kog \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=KeepOnGo Debug" >/dev/null
sh "$KOG" apksigner sign --ks "$KS" --ks-pass pass:android --ks-key-alias kog --out "$OUT/KeepOnGo.apk" "$OUT/unsigned.apk"
sh "$KOG" apksigner verify "$OUT/KeepOnGo.apk"
ls -la "$OUT/KeepOnGo.apk"
