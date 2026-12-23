#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
"""Monta o APK: copia o zip do aapt2 e adiciona arquivos, alinhando entradas não comprimidas
(resources.arsc em 4 bytes; .so em 16 KiB, exigência do Android 15+ para páginas de 16 KiB).
uso: apkzip.py base.apk out.apk origem=destino ..."""
import sys, zipfile, struct

def align_for(name):
    return 16384 if name.endswith(".so") else 4

def main():
    src, dst, extra = sys.argv[1], sys.argv[2], [a.split("=", 1) for a in sys.argv[3:]]
    entries = []
    with zipfile.ZipFile(src) as z:
        for i in z.infolist():
            entries.append((i.filename, z.read(i), i.compress_type))
    for path, name in extra:
        # .so sem compressão: o instalador pode mapear direto; resources.arsc também precisa
        entries.append((name, open(path, "rb").read(), zipfile.ZIP_STORED if name.endswith(".so") else zipfile.ZIP_DEFLATED))
    with open(dst, "wb") as f, zipfile.ZipFile(f, "w") as out:
        for name, data, ct in entries:
            zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = ct
            if ct == zipfile.ZIP_STORED:
                # cabeçalho local = 30 bytes + nome + extra; acolchoa o extra até alinhar os dados
                header_end = f.tell() + 30 + len(name.encode())
                pad = (-(header_end + 4)) % align_for(name)
                zi.extra = struct.pack("<HH", 0xD935, pad) + b"\0" * pad
            out.writestr(zi, data)

main()
