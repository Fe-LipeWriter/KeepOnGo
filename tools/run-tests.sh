#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
# Executa todas as suítes do repositório (Rust + testes JVM Kotlin).
# Requisitos: runtime com cargo/kotlinc/java (docs/BUILD.md) e json.jar (org.json 20240303) em
# ${KOG_SDK:-$HOME/.kogsdk}/json.jar (ou defina KOG_JSON_JAR).
set -e
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
KOG="$ROOT/tools/kog"
C="$ROOT/android/app/src/main/java/dev/keepongo/core"
JSON_JAR=${KOG_JSON_JAR:-${KOG_SDK:-$HOME/.kogsdk}/json.jar}
[ -f "$JSON_JAR" ] || { echo "ERRO: json.jar não encontrado em $JSON_JAR (org.json 20240303; ver docs/BUILD.md)." >&2; exit 1; }
TMP=${TMPDIR:-$HOME/tmp}/keepongo-tests-$$
mkdir -p "$TMP"
trap 'rm -rf "$TMP"' EXIT

run_jvm() {
  name=$1; shift
  echo "=== $name ==="
  sh "$KOG" kotlinc "$ROOT/tools/tests/$name.kt" "$@" -classpath "$JSON_JAR" -include-runtime -d "$TMP/$name.jar" >"$TMP/$name.compile.log" 2>&1 || { cat "$TMP/$name.compile.log"; exit 1; }
  sh "$KOG" java -cp "$TMP/$name.jar:$JSON_JAR" "${name}Kt" || { echo "FALHOU: $name"; exit 1; }
}

echo "=== cargo test --release ==="
APP_PREFIX=/data/data/dev.keepongo.app/usr
if [ -z "${CARGO_TARGET_DIR:-}" ]; then
  if [ "${KOG_PREFIX:-}" = "$APP_PREFIX" ]; then CARGO_TARGET_DIR="$HOME/tmp/kog-target"; else CARGO_TARGET_DIR="$ROOT/core/target"; fi
fi
export CARGO_TARGET_DIR
export KOG_EXTRA_ENV="CARGO_TARGET_DIR=$CARGO_TARGET_DIR ${KOG_EXTRA_ENV:-}"
sh "$KOG" sh -c "cd '$ROOT/core' && cargo test --release"

run_jvm AdaptiveTest "$C/Adaptive.kt" "$C/Model.kt" "$C/Attachments.kt" "$C/I18n.kt"
run_jvm AdaptiveTransitionTest "$C/Adaptive.kt" "$C/Model.kt" "$C/Attachments.kt" "$C/I18n.kt"
run_jvm AttachmentsTest "$C/Attachments.kt" "$C/I18n.kt"
run_jvm FoldersTest "$C/Folders.kt"
run_jvm I18nTest "$C/I18n.kt" "$C/RowGeometry.kt" "$C/Adaptive.kt" "$C/Model.kt" "$C/Attachments.kt" "$C/QuotaModel.kt"
run_jvm LayoutTest "$C/RowGeometry.kt" "$C/Lists.kt"
run_jvm ModelSelectionTest "$C/ModelSelection.kt"
run_jvm QuotasTest "$C/QuotaModel.kt" "$C/I18n.kt"
run_jvm RecoveryTest "$C/Recovery.kt"
run_jvm RepliesTest "$C/Replies.kt"
run_jvm SecurityTest "$C/Redact.kt"
(cd "$ROOT" && run_jvm LicensingTest)
(cd "$ROOT" && run_jvm TerminalTest "$C/TermBuffer.kt")
(cd "$ROOT" && run_jvm InventoryTest "$C/Inventory.kt" "$C/I18n.kt")
echo "TODAS AS SUÍTES OK"
