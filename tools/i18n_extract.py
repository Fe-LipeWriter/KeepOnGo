#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
"""Extrai os textos-fonte (pt-BR) da interface: tr("…"), trn(n, "um", "vários"), mark("…").
Uso: python3 tools/i18n_extract.py [--check] → lista JSON {chaves, plurais} ou verifica os catálogos.
Sem dependências; usado pelo teste de completude (tools/tests/I18nTest.kt lê a mesma regra)."""
import re, os, sys, json
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "android/app/src/main/java")
LIT = r'"((?:[^"\\]|\\.)*)"'
def unq(s):  # escapes do Kotlin → texto
    return s.replace('\\"', '"').replace('\\n', '\n').replace('\\t', '\t').replace('\\$', '$').replace('\\\\', '\\')
def scan():
    keys, plurals, bad = {}, {}, []
    for d, _, fs in os.walk(SRC):
        for f in fs:
            if not f.endswith(".kt"): continue
            p = os.path.join(d, f); s = open(p, encoding="utf-8").read()
            rel = os.path.relpath(p, ROOT)
            for m in re.finditer(r'\b(?:tr|mark)\(\s*' + LIT, s):
                k = m.group(1)
                if re.search(r'(?<!\\)\$[{A-Za-z]', k): bad.append(f"{rel}: template em chave: {k}")
                keys.setdefault(unq(k), rel)
            for m in re.finditer(r'\btrn\([^,()]*(?:\([^()]*\))?[^,()]*,\s*' + LIT + r'\s*,\s*' + LIT, s):
                plurals.setdefault(unq(m.group(2)), (unq(m.group(1)), rel))
            for m in re.finditer(r'\btr\(\s*[^"\s)]', s):
                line = s[:m.start()].count("\n") + 1
                txt = s[m.start():m.start()+60].split("\n")[0]
                if not re.match(r'tr\(\s*(it|c\.body|c\.title|it\.title|k|src|spec\.tagline|GENERIC_SRC)\b', txt): bad.append(f"{rel}:{line}: tr() sem literal: {txt}")
    return keys, plurals, bad
if __name__ == "__main__":
    k, p, bad = scan()
    print(json.dumps({"keys": sorted(k), "plurals": {o: v[0] for o, v in sorted(p.items())}, "problems": bad}, ensure_ascii=False, indent=1))
