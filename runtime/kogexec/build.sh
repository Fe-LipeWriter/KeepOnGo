#!/system/bin/sh
# Compila as duas variantes do hook no próprio aparelho (clang via linker64):
#   libkogexec.so      — bionic (LD_PRELOAD em programas Android/Termux)
#   libkogexec-musl.so — musl  (--preload em programas musl, ex.: Claude Code)
set -e
cd "$(dirname "$0")"
# Dentro do KeepOnGo: clang do próprio prefixo (pkg install c); no VSCodroid: o clang dele
U=${CLANG_PREFIX:-$( [ "$KOG_PREFIX" = /data/data/dev.keepongo.app/usr ] && echo "$KOG_PREFIX" || echo /data/user/0/com.vscodroid/files/usr)}; L=/system/bin/linker64
MUSL=${MUSL_ROOT:-/data/data/com.vscodroid/kogsdk/alpine/root}  # ausente: mantém o libkogexec-musl.so já versionado
CC="$L $U/bin/clang-21 -resource-dir $U/lib/clang/21 -O2 -fPIC -Wall -Wno-unused-result"
$CC --target=aarch64-linux-android24 --sysroot=$U -isystem $U/include/aarch64-linux-android -c kogexec.c -o kogexec.o
$L $U/bin/ld.lld -shared -soname libkogexec.so kogexec.o /system/lib64/libc.so /system/lib64/libdl.so -o libkogexec.so
# kogload: executável PIE (no APK vai como libkogload.so, executável direto do nativeLibraryDir)
$CC --target=aarch64-linux-android24 --sysroot=$U -isystem $U/include/aarch64-linux-android -fPIE -c kogload.c -o kogload.o
$L $U/bin/ld.lld -pie --dynamic-linker=/system/bin/linker64 -z noexecstack $U/lib/crtbegin_dynamic.o kogload.o $U/lib/crtend_android.o /system/lib64/libc.so -o kogload
rm -f kogload.o
if [ -d "$MUSL" ]; then
  $CC --target=aarch64-linux-musl -nostdinc -isystem $U/lib/clang/21/include -isystem $MUSL/usr/include -c kogexec.c -o kogexec-musl.o
  $L $U/bin/ld.lld -shared -soname libkogexec-musl.so kogexec-musl.o $MUSL/lib/libc.musl-aarch64.so.1 -o libkogexec-musl.so
fi
rm -f kogexec.o kogexec-musl.o; echo "ok: $(pwd)/libkogexec.so $( [ -f libkogexec-musl.so ] && echo libkogexec-musl.so)"
