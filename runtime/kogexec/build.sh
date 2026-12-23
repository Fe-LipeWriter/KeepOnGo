#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
# Compila as duas variantes do hook no próprio aparelho (clang via linker64):
#   libkogexec.so      — bionic (LD_PRELOAD em programas Android/Termux)
#   libkogexec-musl.so — musl  (--preload em programas musl, ex.: Claude Code)
# Requer runtime Android aarch64 com clang instalado (pkg install c).
# Para recompilar a variante musl: MUSL_ROOT=<rootfs Alpine com usr/include e lib/libc.musl-aarch64.so.1>.
set -e
cd "$(dirname "$0")"
APP_PREFIX=/data/data/dev.keepongo.app/usr
if [ -n "${CLANG_PREFIX:-}" ]; then U=$CLANG_PREFIX
elif [ -n "${KOG_PREFIX:-}" ]; then U=$KOG_PREFIX
elif [ -n "${PREFIX:-}" ]; then U=$PREFIX
elif [ "$(pwd)" = "$APP_PREFIX" ] || [ -d "$APP_PREFIX/bin" ]; then U=$APP_PREFIX
else
  echo "ERRO: defina KOG_PREFIX (prefixo do runtime Android) ou CLANG_PREFIX." >&2
  exit 1
fi
L=/system/bin/linker64
CLANG=${CLANG:-$U/bin/clang-21}
[ -x "$CLANG" ] || CLANG=$U/bin/clang
if [ ! -x "$CLANG" ]; then
  echo "ERRO: clang não encontrado em $U/bin (instale com: pkg install c)." >&2
  exit 1
fi
RES=$($L "$CLANG" -print-resource-dir 2>/dev/null || echo "$U/lib/clang/21")
MUSL=${MUSL_ROOT:-}
CC="$L $CLANG -resource-dir $RES -O2 -fPIC -Wall -Wno-unused-result"
$CC --target=aarch64-linux-android24 --sysroot=$U -isystem $U/include/aarch64-linux-android -c kogexec.c -o kogexec.o
$L $U/bin/ld.lld -shared -soname libkogexec.so kogexec.o /system/lib64/libc.so /system/lib64/libdl.so -o libkogexec.so
# kogload: executável PIE (no APK vai como libkogload.so, executável direto do nativeLibraryDir)
$CC --target=aarch64-linux-android24 --sysroot=$U -isystem $U/include/aarch64-linux-android -fPIE -c kogload.c -o kogload.o
$L $U/bin/ld.lld -pie --dynamic-linker=/system/bin/linker64 -z noexecstack $U/lib/crtbegin_dynamic.o kogload.o $U/lib/crtend_android.o /system/lib64/libc.so -o kogload
rm -f kogload.o
if [ -n "$MUSL" ] && [ -d "$MUSL" ]; then
  $CC --target=aarch64-linux-musl -nostdinc -isystem $RES/include -isystem $MUSL/usr/include -c kogexec.c -o kogexec-musl.o
  $L $U/bin/ld.lld -shared -soname libkogexec-musl.so kogexec-musl.o $MUSL/lib/libc.musl-aarch64.so.1 -o libkogexec-musl.so
else
  echo "aviso: MUSL_ROOT não definido/ausente; mantendo libkogexec-musl.so versionado (ver docs/BUILD.md)." >&2
fi
rm -f kogexec.o kogexec-musl.o; echo "ok: $(pwd)/libkogexec.so $( [ -f libkogexec-musl.so ] && echo libkogexec-musl.so)"
