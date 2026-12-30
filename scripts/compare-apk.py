#!/usr/bin/env python3
"""比對兩個 APK 的「內容」是不是一樣（不管怎麼壓縮、怎麼分 dex），縮小 APK 之後用來確認沒有動到別的東西。

用法：compare-apk.py <舊.apk> <新.apk>

  - dex：每一個類別拆開來比（父類別、欄位、方法、逐條指令、例外處理、註解、常數），索引換成實際的名稱再比；
  - 其他檔案：解壓縮後逐位元組比。
  - 新 APK 的 dex 裡，有沒有引用到被拿掉的類別。
只允許少掉 ALLOWED 裡的東西；有其他差異就列出來，結束代碼 1。簽章（META-INF/*.SF 等）不比。
"""
import hashlib, re, struct, sys, zipfile
from multiprocessing import Pool

# 沒用到的圖示；extended/R 是打包工具替圖示庫產生的空類別（沒有欄位，也沒有人引用）
ALLOWED_CLASSES = re.compile(r"Landroidx/compose/material/icons/((automirrored/)?(filled|outlined|rounded|sharp|twotone)/\w+Kt|extended/R);$")
ALLOWED_FILES = re.compile(r"org/bouncycastle/pqc/crypto/(picnic|sike)/[^/]*\.properties$")
# 內容跟著 dex 走的（基準設定檔記的是 dex 的索引和校驗碼）、簽章
DERIVED = re.compile(r"assets/dexopt/|META-INF/([^/]*\.(SF|RSA|DSA|EC|MF)|com/android/build/gradle/app-metadata\.properties|version-control-info\.textproto)")

LEN = [1] * 256
for ops, n in (("02 05 08 13 15 16 19 1a 1c 1f 20 22 23 29 fe ff", 2), ("03 06 09 14 17 1b 24 25 26 2a 2b 2c fc fd", 3), ("18", 5), ("fa fb", 4)):
    for o in ops.split():
        LEN[int(o, 16)] = n
for a, z, n in ((0x2d, 0x3d, 2), (0x44, 0x6d, 2), (0x6e, 0x72, 3), (0x74, 0x78, 3), (0x90, 0xaf, 2), (0xd0, 0xe2, 2)):
    for o in range(a, z + 1):
        LEN[o] = n
KIND = {0x1a: "s", 0x1b: "s", 0xff: "p"}
KIND.update({o: "t" for o in (0x1c, 0x1f, 0x20, 0x22, 0x23, 0x24, 0x25)})
KIND.update({o: "f" for o in range(0x52, 0x6e)})
KIND.update({o: "m" for o in (*range(0x6e, 0x73), *range(0x74, 0x79), 0xfa, 0xfb)})


class Dex:
    def __init__(self, b):
        self.b = b
        self.n = {}
        for k, off in (("s", 0x38), ("t", 0x40), ("p", 0x48), ("f", 0x50), ("m", 0x58), ("c", 0x60)):
            self.n[k] = struct.unpack_from("<II", b, off)
        self.cache = {k: {} for k in "stpfm"}

    def u4(self, o):
        return struct.unpack_from("<I", self.b, o)[0]

    def u2(self, o):
        return struct.unpack_from("<H", self.b, o)[0]

    def uleb(self, p):
        r = s = 0
        while True:
            c = self.b[p]
            p += 1
            r |= (c & 127) << s
            s += 7
            if c < 128:
                return r, p

    def sleb(self, p):
        q = p
        while self.b[q] >= 128:
            q += 1
        v, _ = self.uleb(p)
        bits = 7 * (q + 1 - p)
        return (v - (1 << bits) if v >> (bits - 1) & 1 else v), q + 1

    def name(self, k, i):
        c = self.cache[k]
        if i not in c:
            c[i] = self.resolve(k, i)
        return c[i]

    def resolve(self, k, i):
        o = self.n[k][1]
        if k == "s":
            _, p = self.uleb(self.u4(o + 4 * i))
            return self.b[p:self.b.index(0, p)].decode("latin-1")  # Modified UTF-8，只拿來比對，不用真的解碼
        if k == "t":
            return self.name("s", self.u4(o + 4 * i))
        if k == "p":
            _, ret, params = struct.unpack_from("<III", self.b, o + 12 * i)
            return "(" + "".join(self.types(params)) + ")" + self.name("t", ret)
        cls, t, nm = struct.unpack_from("<HHI", self.b, o + 8 * i)
        return f"{self.name('t', cls)}->{self.name('s', nm)}:{self.name('t' if k == 'f' else 'p', t)}"

    def types(self, off):
        return [self.name("t", self.u2(off + 4 + 2 * i)) for i in range(self.u4(off))] if off else []

    def value(self, p):
        h = self.b[p]
        p += 1
        kind, arg = h & 31, h >> 5
        if kind == 0x1c:
            return self.array(p)
        if kind == 0x1d:
            return self.annotation(p)
        if kind in (0x1e, 0x1f):
            return (kind, arg), p
        raw = self.b[p:p + arg + 1]
        p += arg + 1
        k = {0x15: "p", 0x17: "s", 0x18: "t", 0x19: "f", 0x1a: "m", 0x1b: "f"}.get(kind)
        return (kind, self.name(k, int.from_bytes(raw, "little")) if k else (arg, raw)), p

    def array(self, p):
        n, p = self.uleb(p)
        out = []
        for _ in range(n):
            v, p = self.value(p)
            out.append(v)
        return out, p

    def annotation(self, p):
        t, p = self.uleb(p)
        n, p = self.uleb(p)
        out = [self.name("t", t)]
        for _ in range(n):
            k, p = self.uleb(p)
            v, p = self.value(p)
            out.append((self.name("s", k), v))
        return out, p

    def annset(self, off):
        """一組註解；順序跟著型別索引走，所以排序後再比。"""
        if not off:
            return []
        return sorted(repr((self.b[o], self.annotation(o + 1)[0])) for o in (self.u4(off + 4 + 4 * i) for i in range(self.u4(off))))

    def annotations(self, off):
        if not off:
            return []
        cls, nf, nm, np = struct.unpack_from("<IIII", self.b, off)
        out = [self.annset(cls)]
        p = off + 16
        for k, n in (("f", nf), ("m", nm), ("m", np)):
            group = []
            for i in range(n):
                idx, o = struct.unpack_from("<II", self.b, p)
                p += 8
                v = self.annset(o) if len(out) < 3 else [self.annset(self.u4(o + 4 + 4 * j)) for j in range(self.u4(o))]
                group.append((self.name(k, idx), v))
            out.append(sorted(group))
        return out

    def code(self, off, refs):
        if not off:
            return None
        regs, ins, outs, tries, _, n = struct.unpack_from("<HHHHII", self.b, off)
        u = struct.unpack_from(f"<{n}H", self.b, off + 16)
        at, order, owner, i, k = [], {}, {}, 0, 0
        while i < n:
            op, size = u[i] & 255, None
            order[i] = k
            if u[i] == 0x0100:
                size = 4 + 2 * u[i + 1]
            elif u[i] == 0x0200:
                size = 2 + 4 * u[i + 1]
            elif u[i] == 0x0300:
                size = 4 + (u[i + 1] * (u[i + 2] | u[i + 3] << 16) + 1) // 2
            if u[i] != 0:  # nop 只是對齊用的，不算
                at.append((i, size))
                k += 1
            if size is None and op in (0x2b, 0x2c):
                owner[i + self.s4(u, i + 1)] = i
            i += size or LEN[op]
        order[n] = k
        out = []
        for i, size in at:
            op, hi = u[i] & 255, u[i] >> 8
            if size is not None:
                if u[i] == 0x0300:
                    out.append((u[i], u[i + 1:i + size]))
                else:
                    c = u[i + 1]
                    base = i + (4 if u[i] == 0x0100 else 2 + 2 * c)
                    out.append((u[i], c, u[i + 2:base], [order[owner[i] + self.s4(u, base + 2 * j)] for j in range(c)]))
            elif op in (0x28, 0x29, 0x2a):
                d = (hi ^ 128) - 128 if op == 0x28 else self.s2(u[i + 1]) if op == 0x29 else self.s4(u, i + 1)
                out.append((0x28, order[i + d]))
            elif op in (0x26, 0x2b, 0x2c):
                out.append((op, hi, order[i + self.s4(u, i + 1)]))
            elif 0x32 <= op <= 0x3d:
                out.append((op, hi, order[i + self.s2(u[i + 1])]))
            elif op in KIND:
                x = u[i + 1] | (u[i + 2] << 16 if op == 0x1b else 0)
                name = self.name(KIND[op], x)
                if KIND[op] == "t":
                    refs.add(name.lstrip("["))
                elif KIND[op] in "fm":
                    refs.add(name.split("->")[0].lstrip("["))
                rest = () if op == 0x1b else u[i + 2:i + LEN[op]]
                if op in (0xfa, 0xfb):
                    rest = (u[i + 2], self.name("p", u[i + 3]))
                out.append((0x1a if op == 0x1b else op, hi, name, rest))
            elif op in (0xfc, 0xfd, 0xfe):
                raise SystemExit("不支援 invoke-custom／const-method-handle，無法比對")
            else:
                out.append(u[i:i + LEN[op]])
        handlers = []
        if tries:
            t = off + 16 + 2 * n + (2 if n & 1 else 0)
            base = t + 8 * tries
            for j in range(tries):
                start, count, h = struct.unpack_from("<IHH", self.b, t + 8 * j)
                cnt, p = self.sleb(base + h)
                hs = []
                for _ in range(abs(cnt)):
                    ty, p = self.uleb(p)
                    a, p = self.uleb(p)
                    hs.append((self.name("t", ty), order[a]))
                if cnt <= 0:
                    a, p = self.uleb(p)
                    hs.append(("*", order[a]))
                handlers.append((order[start], order[start + count], hs))
        return regs, ins, outs, out, handlers

    @staticmethod
    def s2(v):
        return (v ^ 0x8000) - 0x8000

    @staticmethod
    def s4(u, i):
        v = u[i] | u[i + 1] << 16
        return (v ^ 0x80000000) - 0x80000000

    def klass(self, i):
        cls, flags, sup, itf, src, ann, data, static = struct.unpack_from("<8I", self.b, self.n["c"][1] + 32 * i)
        none = 0xffffffff
        refs = set(self.types(itf))
        if sup != none:
            refs.add(self.name("t", sup))
        out = [flags, sup != none and self.name("t", sup), self.types(itf), src != none and self.name("s", src),
               self.annotations(ann), self.array(static)[0] if static else []]
        if data:
            p, counts = data, []
            for _ in range(4):
                v, p = self.uleb(p)
                counts.append(v)
            for g, n in enumerate(counts):
                idx, group = 0, []
                for _ in range(n):
                    d, p = self.uleb(p)
                    idx += d
                    fl, p = self.uleb(p)
                    if g < 2:
                        group.append((self.name("f", idx), fl))
                    else:
                        c, p = self.uleb(p)
                        group.append((self.name("m", idx), fl, self.code(c, refs)))
                out.append(group)
        return self.name("t", cls), hashlib.sha256(repr(out).encode()).digest(), refs


def job(a):
    apk, name, start, step = a
    d = Dex(zipfile.ZipFile(apk).read(name))
    classes, refs = {}, {}
    for i in range(start, d.n["c"][0], step):
        n, h, r = d.klass(i)
        classes[n] = h
        for x in r:
            refs.setdefault(x, n)
    return classes, refs


def load(pool, apk):
    z = zipfile.ZipFile(apk)
    dex = [n for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
    classes, refs = {}, {}
    for c, r in pool.imap_unordered(job, [(apk, n, i, 3) for n in dex for i in range(3)]):
        classes.update(c)
        refs.update(r)
    files = {n: hashlib.sha256(z.read(n)).digest() for n in z.namelist() if n not in dex and not DERIVED.match(n) and not n.endswith("/")}
    raw = sum(z.getinfo(n).file_size for n in dex)
    packed = sum(z.getinfo(n).compress_size for n in dex)
    return classes, refs, files, raw, packed


def main(old, new):
    import os
    with Pool() as pool:
        (c0, _, f0, raw0, pk0), (c1, refs, f1, raw1, pk1) = load(pool, old), load(pool, new)
    bad = []
    for what, a, b, ok in (("類別", c0, c1, ALLOWED_CLASSES), ("檔案", f0, f1, ALLOWED_FILES)):
        gone = a.keys() - b.keys()
        diff = sorted(k for k in a.keys() & b.keys() if a[k] != b[k])
        odd = sorted(k for k in gone if not ok.match(k))
        extra = sorted(b.keys() - a.keys())
        print(f"{what}：舊 {len(a)}、新 {len(b)}；內容相同 {len(a.keys() & b.keys()) - len(diff)}、不同 {len(diff)}、"
              f"預期拿掉 {len(gone) - len(odd)}、不該少的 {len(odd)}、多出來 {len(extra)}")
        bad += [f"{what}不同：{k}" for k in diff] + [f"{what}少了：{k}" for k in odd] + [f"{what}多了：{k}" for k in extra]
    dangling = sorted((k, refs[k]) for k in refs.keys() & (c0.keys() - c1.keys()))
    print(f"引用到被拿掉的類別：{len(dangling)}")
    bad += [f"{who} 還在用 {k}" for k, who in dangling]
    mb = lambda n: f"{n / 1e6:.1f} MB"
    s0, s1 = os.path.getsize(old), os.path.getsize(new)
    print(f"APK：{mb(s0)} → {mb(s1)}（少 {(s0 - s1) / s0:.1%}）；dex 解開 {mb(raw0)} → {mb(raw1)}，在 APK 裡 {mb(pk0)} → {mb(pk1)}")
    for x in bad[:60]:
        print("✗", x)
    print("✗ 有不該有的差異" if bad else "✓ 除了預期拿掉的，內容完全相同")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:3]))
