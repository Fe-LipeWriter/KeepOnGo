#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 KeepOnGo contributors
"""
kogpkg — instalador mínimo de pacotes Termux (.deb) em um prefixo arbitrário, sem root, sem dpkg.

Técnica: os binários do Termux têm '/data/data/com.termux/files/usr' (31 bytes) embutido.
Escolhemos um prefixo com exatamente 31 bytes e trocamos os bytes no lugar (ELF e texto),
o que preserva offsets e funciona tanto para strings C quanto para slices Rust.
A execução em si (W^X) é resolvida pelo hook kogexec (LD_PRELOAD + linker64).

uso: kogpkg.py install <pacote>... | list-deps <pacote>... | search <regex>
env: KOG_PREFIX (31 bytes), KOG_CACHE
"""
import io, os, re, sys, tarfile, lzma, urllib.request, json, stat

REPO = "https://packages.termux.dev/apt/termux-main/"
INDEX = REPO + "dists/stable/main/binary-aarch64/Packages"
OLD = b"/data/data/com.termux/files/usr"
OLD_HOME = b"/data/data/com.termux/files/home"
_prefix = os.environ.get("KOG_PREFIX") or os.environ.get("PREFIX")
if not _prefix:
    sys.exit("defina KOG_PREFIX (ou PREFIX) com um prefixo aarch64 de 31 bytes (ex.: /data/data/com.termux/files/usr)")
PREFIX = _prefix.encode()
HOME = (os.environ.get("KOG_HOME") or os.environ.get("HOME") or os.path.join(os.path.dirname(_prefix), "home")).encode()
CACHE = os.environ.get("KOG_CACHE", os.path.join(os.path.dirname(PREFIX.decode()), "kogcache"))
STATE = os.path.join(PREFIX.decode(), "var/lib/kogpkg/installed.json")

if len(PREFIX) != len(OLD) or len(HOME) != len(OLD_HOME):
    sys.exit(f"prefixo precisa ter {len(OLD)} bytes e home {len(OLD_HOME)} (tem {len(PREFIX)}/{len(HOME)})")


def fetch(url):
    with urllib.request.urlopen(url, timeout=120) as r:
        return r.read()


def index():
    os.makedirs(CACHE, exist_ok=True)
    p = os.path.join(CACHE, "Packages")
    if not os.path.exists(p):
        open(p, "wb").write(fetch(INDEX))
    pk = {}
    for block in open(p, encoding="utf-8").read().split("\n\n"):
        f = dict(re.findall(r"^([\w-]+): (.*)$", block, re.M))
        if "Package" in f:
            pk[f["Package"]] = f
            for prov in f.get("Provides", "").split(","):
                prov = re.sub(r"\(.*\)", "", prov).strip()
                if prov and prov not in pk:
                    pk.setdefault("__provides__" + prov, f)
    return pk


def deps(pk, names):
    seen, order = set(), []
    def visit(n):
        f = pk.get(n) or pk.get("__provides__" + n)
        if not f:
            print(f"  aviso: pacote ausente: {n}", file=sys.stderr); return
        n = f["Package"]
        if n in seen: return
        seen.add(n)
        for alt in f.get("Depends", "").split(","):
            alt = alt.strip()
            if not alt: continue
            choice = re.sub(r"\(.*?\)", "", alt.split("|")[0]).strip()
            visit(choice)
        order.append(n)
    for n in names: visit(n)
    return order


def patch(data: bytes) -> bytes:
    return data.replace(OLD, PREFIX).replace(OLD_HOME, HOME)


def ar_members(blob):
    assert blob[:8] == b"!<arch>\n"
    i = 8
    while i < len(blob):
        name = blob[i:i+16].decode().strip().rstrip("/")
        size = int(blob[i+48:i+58].decode().strip())
        yield name, blob[i+60:i+60+size]
        i += 60 + size + (size & 1)


def install_one(f):
    deb = os.path.join(CACHE, os.path.basename(f["Filename"]))
    if not os.path.exists(deb):
        print(f"  baixando {f['Package']} {f['Version']} ({int(f.get('Size',0))//1024} KiB)")
        open(deb + ".part", "wb").write(fetch(REPO + f["Filename"]))
        os.rename(deb + ".part", deb)
    for name, data in ar_members(open(deb, "rb").read()):
        if not name.startswith("data.tar"): continue
        mode = "r:xz" if name.endswith("xz") else "r:gz" if name.endswith("gz") else "r:"
        if name.endswith(".zst"):
            sys.exit("data.tar.zst não suportado")
        with tarfile.open(fileobj=io.BytesIO(data), mode=mode) as t:
            for m in t.getmembers():
                path = m.name.lstrip("./")
                old = OLD.decode().lstrip("/")
                if not path.startswith(old): continue
                dst = PREFIX.decode() + path[len(old):]
                if m.isdir():
                    os.makedirs(dst, exist_ok=True); continue
                os.makedirs(os.path.dirname(dst), exist_ok=True)
                if os.path.lexists(dst): os.remove(dst)
                if m.issym():
                    os.symlink(patch(m.linkname.encode()).decode(), dst)
                elif m.islnk():
                    src = PREFIX.decode() + m.linkname.lstrip("./")[len(old):]
                    os.link(src, dst)
                elif m.isfile():
                    open(dst, "wb").write(patch(t.extractfile(m).read()))
                    os.chmod(dst, stat.S_IMODE(m.mode) | stat.S_IRUSR | stat.S_IWUSR)


def main():
    if len(sys.argv) < 2: sys.exit(__doc__)
    cmd, args = sys.argv[1], sys.argv[2:]
    pk = index()
    if cmd == "search":
        for n, f in pk.items():
            if not n.startswith("__") and re.search(args[0], n + " " + f.get("Description", "")):
                print(n, f["Version"], "-", f.get("Description", ""))
        return
    order = deps(pk, args)
    if cmd == "list-deps":
        print("\n".join(order)); return
    os.makedirs(os.path.dirname(STATE), exist_ok=True)
    installed = json.load(open(STATE)) if os.path.exists(STATE) else {}
    for n in order:
        f = pk[n]
        if installed.get(n) == f["Version"]: continue
        install_one(f)
        installed[n] = f["Version"]
        json.dump(installed, open(STATE, "w"), indent=1)
    os.makedirs(HOME, exist_ok=True)
    print(f"ok: {len(order)} pacotes em {PREFIX.decode()}")


if __name__ == "__main__":
    main()
