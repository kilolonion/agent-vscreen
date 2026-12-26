#!/bin/sh
# Native libraries look their Java classes up by name, which the shrinker cannot see: one it drops kills the process when
# the library loads (2.1.1 test builds: org.jni_zero, a part of WebRTC). Every class of these packages, with all its
# methods and fields, has to be in the release APK as it is in the unshrunk one.
# Usage: check_native_classes.sh <app-debug.apk | dexed library.jar> <app-release.apk>
set -e
[ "$#" -eq 2 ] || { echo "Usage: $0 <app-debug.apk> <app-release.apk>" >&2; exit 2; }
python3 - "$1" "$2" <<'PY'
import struct
import sys
import zipfile

PACKAGES = ("Lorg/webrtc/", "Lorg/jni_zero/")


def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]; o += 1
        r |= (x & 0x7F) << s
        if x < 0x80:
            return r, o
        s += 7


def members(d):
    """class -> names of its fields and methods, for every class a dex file defines"""
    u32 = lambda o: struct.unpack_from("<I", d, o)[0]
    strings, types, fields, methods = u32(0x3C), u32(0x44), u32(0x54), u32(0x5C)

    def string(i):
        _, p = uleb(d, u32(strings + 4 * i))
        return d[p:d.index(b"\0", p)].decode("utf-8", "replace")

    out = {}
    for i in range(u32(0x60)):
        c = u32(0x64) + 32 * i
        name = string(u32(types + 4 * u32(c)))
        if not name.startswith(PACKAGES):
            continue
        has, o = set(), u32(c + 24)
        if o:
            counts = []
            for _ in range(4):
                n, o = uleb(d, o)
                counts.append(n)
            for kind, n in enumerate(counts):
                at = 0
                for _ in range(n):
                    step, o = uleb(d, o); at += step
                    _, o = uleb(d, o)
                    if kind > 1:
                        _, o = uleb(d, o)
                        # The compiler's own helpers are named by it, differently each time.
                        has.add(string(u32(methods + 8 * at + 4)) + "()")
                    else:
                        has.add(string(u32(fields + 8 * at + 4)))
        # Nor can native code ask for a static initializer; one that only sets the assertion switch is folded away.
        out[name] = {m for m in has if m != "<clinit>()" and not m.startswith(("access$", "lambda$", "$r8$", "-$$"))}
    return out


def scan(path):
    out = {}
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if n.endswith(".dex"):
                out.update(members(z.read(n)))
    return {k: v for k, v in out.items() if "$$" not in k and not k.endswith("-IA;")}  # those two are the compiler's own


want, have = scan(sys.argv[1]), scan(sys.argv[2])
bad = [f"class {c}" for c in want if c not in have] + [f"{c} {m}" for c in want if c in have for m in sorted(want[c] - have[c])]
for p in PACKAGES:
    if not any(c.startswith(p) for c in want):
        bad.append(f"nothing of {p} in {sys.argv[1]}: this check would pass without looking")
for b in bad[:40]:
    print(f"::error::release APK lacks what native code looks up: {b}", file=sys.stderr)
if not bad:
    print(f"OK native classes: {len(want)} classes, {sum(map(len, want.values()))} members, all in {sys.argv[2]}")
sys.exit(1 if bad else 0)
PY
