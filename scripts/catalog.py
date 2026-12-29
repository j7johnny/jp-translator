#!/usr/bin/env python3
"""線上模型清單（site/models.json）的維護工具。說明見 site/README.md。

  scripts/catalog.py fill  [--base 舊的.json]   補上檔案大小、sha256、固定的版本；內容有改就把 revision、updated 往後推
  scripts/catalog.py check [--base 舊的.json] [--online]   檢查寫得對不對；--online 會連到每一個下載點確認檔案還在

只用 Python 內建的東西。有錯時離開碼是 1。
"""
import argparse, concurrent.futures as cf, datetime, hashlib, json, os, re, sys, urllib.error, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PATH = os.path.join(ROOT, "site", "models.json")
MODELS = os.path.join(ROOT, "app/src/main/java/tw/jptranslator/models")
USES = {"CONVERSATION": ["LLM", "ASR_JA", "ASR_ZH"], "CAMERA": ["LLM", "OCR"], "SCREEN": ["LLM", "OCR"],
        "LIVE_SUBTITLE": ["LLM", "ASR_JA", "ASR_ZH"], "VIDEO_SUBTITLE": ["LLM", "ASR_JA", "ASR_ZH"]}
PACKS = ["LIGHT", "STANDARD", "MANGA"]
KIND = {"LLM": "LLM", "ASR_JA": "ASR", "ASR_ZH": "ASR", "OCR": "OCR", "LLM_REVERSE": "LLM"}
ONE_WAY = {"GALTRANSL", "SAKURA"}  # 只會日翻中的提示格式
UA = {"User-Agent": "catalog-check"}


def kotlin(name):
    with open(os.path.join(MODELS, name), encoding="utf8") as f:
        return f.read()


def enum(text, name):
    body = re.search(r"enum class %s\b[^{]*\{(.*?)\n\}" % name, text, re.S).group(1)
    body = re.sub(r"/\*.*?\*/|//[^\n]*", "", body, flags=re.S)
    return set(re.findall(r"(?:^|[\s,])([A-Z][A-Z0-9_]+)(?=\s*[,(;]|\s*$)", re.sub(r"\([^()]*\)", "(", body)))


def app_facts():
    """App 認得什麼，直接從程式碼讀，才不會兩邊寫的不一樣。"""
    cat, doc = kotlin("ModelCatalog.kt"), kotlin("CatalogDoc.kt")
    hosts = set(re.findall(r'"([^"]+)"', re.search(r"HOSTS = setOf\((.*?)\)", doc).group(1)))
    built = {re.search(r'const val %s = "([^"]+)"' % n, cat).group(1): k for n, k in
             (("ASR_SYSTEM", "ASR"), ("ASR_MLKIT", "ASR"), ("OCR_BUILT_IN", "OCR"))}
    return enum(cat, "AsrArch") - {"SYSTEM", "MLKIT"}, enum(cat, "PromptStyle"), hosts, built


def load(path):
    with open(path, encoding="utf8") as f:
        return json.load(f)


def without_version(d):
    return {k: v for k, v in d.items() if k not in ("revision", "updated")}


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, *a):
        return None


def head(url, follow=True):
    opener = urllib.request.build_opener() if follow else urllib.request.build_opener(NoRedirect)
    req = urllib.request.Request(url, method="HEAD", headers=UA)
    try:
        with opener.open(req, timeout=30) as r:
            return r.status, r.headers
    except urllib.error.HTTPError as e:
        return e.code, e.headers


def get(url):
    with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60) as r:
        return r.read()


def fill_file(f):
    """補一個檔案。Hugging Face：固定在現在的版本，大小和 sha256 由網站提供（小的文字檔下載來算）。"""
    hf = re.match(r"https://huggingface\.co/([^/]+/[^/]+)/resolve/([^/]+)/(.+)", f["url"])
    if f.get("size") and f.get("sha256") and (not hf or re.fullmatch(r"[0-9a-f]{40}", hf.group(2))):
        return
    if hf:
        code, h = head(f["url"], follow=False)
        if code not in (200, 301, 302, 307, 308):
            raise RuntimeError(f"HTTP {code}")
        commit = h.get("X-Repo-Commit")
        if not commit:
            raise RuntimeError("這個網址不是 Hugging Face 上的檔案")
        f["url"] = f"https://huggingface.co/{hf.group(1)}/resolve/{commit}/{hf.group(3)}"
        etag = (h.get("X-Linked-Etag") or "").strip('"')
        if re.fullmatch(r"[0-9a-f]{64}", etag):
            size, sha = int(h["X-Linked-Size"]), etag
        else:
            data = get(f["url"])
            size, sha = len(data), hashlib.sha256(data).hexdigest()
    else:
        code, h = head(f["url"])
        if code != 200:
            raise RuntimeError(f"HTTP {code}")
        if int(h.get("Content-Length") or 0) > 300_000_000:
            raise RuntimeError("檔案太大，這裡不下載來算；請自己填 size 和 sha256")
        data = get(f["url"])
        size, sha = len(data), hashlib.sha256(data).hexdigest()
    for key, now in (("size", size), ("sha256", sha)):
        if f.get(key) and f[key] != now:
            raise RuntimeError(f"寫的 {key} 是 {f[key]}，網站上是 {now}")
        f[key] = now


def fill(d, base):
    errors = []
    files = [(m["id"], f) for m in d["models"] for f in m["files"]]
    with cf.ThreadPoolExecutor(8) as pool:
        jobs = {pool.submit(fill_file, f): (i, f) for i, f in files}
        for j in cf.as_completed(jobs):
            if j.exception():
                errors.append(f"{jobs[j][0]} {jobs[j][1]['path']}：{j.exception()}")
    if base and without_version(d) != without_version(base) and d["revision"] <= base["revision"]:
        today = datetime.datetime.now(datetime.timezone(datetime.timedelta(hours=8))).date()
        d["revision"] = max(int(today.strftime("%Y%m%d")) * 100 + 1, base["revision"] + 1)
        d["updated"] = today.isoformat()
    return errors


def check(d, base):
    asr, prompts, hosts, built = app_facts()
    errors, seen = [], {}
    err = errors.append
    if d.get("format") != 1:
        err("format 要是 1")
    if not (isinstance(d.get("revision"), int) and 2020010100 < d["revision"] < 2100010100):
        err("revision 要像 2026122901")
    for m in d["models"]:
        i = m.get("id", "?")
        if i in seen:
            err(f"{i}：重複")
        seen[i] = m
        if not re.fullmatch(r"[a-z0-9][a-z0-9._-]{1,63}", i) or i.startswith("custom-") or i in built:
            err(f"{i}：id 不能用")
        if not m.get("name"):
            err(f"{i}：沒有名稱")
        kind = m.get("kind")
        if kind == "ASR" and m.get("asr") not in asr:
            err(f"{i}：App 不認得語音架構 {m.get('asr')}（可以用：{', '.join(sorted(asr))}）")
        elif kind == "LLM" and m.get("prompt") not in prompts:
            err(f"{i}：App 不認得提示格式 {m.get('prompt')}（可以用：{', '.join(sorted(prompts))}）")
        elif kind not in ("ASR", "LLM", "OCR"):
            err(f"{i}：kind 要是 LLM、ASR 或 OCR")
        if not set(m.get("languages", ["JA", "ZH"])) & {"JA", "ZH"}:
            err(f"{i}：languages 要有 JA 或 ZH")
        if set(m.get("phone", {})) - {"CPU", "NPU", "GPU"}:
            err(f"{i}：phone 只能寫 CPU、NPU、GPU")
        paths = [f.get("path", "") for f in m.get("files", [])]
        if not paths or len(set(paths)) != len(paths):
            err(f"{i}：沒有檔案，或檔名重複")
        elif kind == "LLM" and not paths[0].endswith(".gguf"):
            err(f"{i}：翻譯模型要是 .gguf")
        elif kind == "OCR" and not ({"det.onnx", "rec.onnx"} <= set(paths) and {"rec.yml", "keys.txt"} & set(paths)):
            err(f"{i}：文字辨識要有 det.onnx、rec.onnx，和 rec.yml 或 keys.txt")
        for f in m.get("files", []):
            p = f.get("path", "")
            if len(p) > 120 or not all(re.fullmatch(r"[A-Za-z0-9_][A-Za-z0-9._-]*", s) for s in p.split("/")):
                err(f"{i}：檔名 {p} 不能用")
            u = re.fullmatch(r"https://([^/:@?#]+)/.+", f.get("url", ""))
            if not u or u.group(1).lower() not in hosts:
                err(f"{i} {p}：只能從這些網站下載：{', '.join(sorted(hosts))}")
            if not (isinstance(f.get("size"), int) and f["size"] > 0) or not re.fullmatch(r"[0-9a-f]{64}", f.get("sha256", "")):
                err(f"{i} {p}：少了 size 或 sha256（執行 scripts/catalog.py fill 會自動補）")

    def fits(i, slot):
        if i in built:
            return built[i] == KIND[slot]
        m = seen.get(i)
        return bool(m) and not m.get("retired") and m["kind"] == KIND[slot] and \
            (slot[:4] != "ASR_" or slot[4:] in m.get("languages", ["JA", "ZH"]))

    for pack in PACKS:
        by = d.get("packs", {}).get(pack, {})
        for u, slots in USES.items():
            at = lambda s: by.get(u, {}).get(s) or by.get("default", {}).get(s)
            for s in slots:
                if not fits(at(s), s):
                    err(f"packs {pack} {u} {s}：{at(s) or '沒有寫'} 不能用")
            if seen.get(at("LLM"), {}).get("prompt") in ONE_WAY:
                back = at("LLM_REVERSE")
                if not fits(back, "LLM_REVERSE") or seen[back]["prompt"] in ONE_WAY:
                    err(f"packs {pack} {u}：{at('LLM')} 只會日翻中，LLM_REVERSE 要寫一個中翻日用的")
    for slot, by in d.get("order", {}).items():
        for u, ids in by.items():
            if slot not in KIND or (u != "default" and u not in USES):
                err(f"order {slot} {u}：不認得")
            for i in ids:
                if i not in seen and i not in built:
                    err(f"order {slot} {u}：沒有 {i} 這個模型")
    if base:
        if without_version(d) != without_version(base) and d["revision"] <= base["revision"]:
            err(f"內容改了，revision 要比 {base['revision']} 大")
        old = {m["id"]: m for m in base["models"]}
        for i, m in seen.items():
            sig = lambda x: sorted((f["path"], f.get("size"), f.get("sha256")) for f in x["files"])
            if i in old and sig(m) != sig(old[i]):
                err(f"{i}：檔案換了。已經下載的人手機裡是舊的檔案，新的版本要用新的 id（例如 {i}-r2）")
    return errors


def online(d):
    errors = []

    def one(i, f):
        code, h = head(f["url"])
        size = int(h.get("X-Linked-Size") or h.get("Content-Length") or 0)
        if code != 200:
            return f"{i} {f['path']}：HTTP {code}"
        if size and size != f["size"]:
            return f"{i} {f['path']}：網站上是 {size} 位元組，清單寫 {f['size']}"

    with cf.ThreadPoolExecutor(8) as pool:
        jobs = {pool.submit(one, m["id"], f): (m["id"], f["path"]) for m in d["models"] if not m.get("retired") for f in m["files"]}
        for j in cf.as_completed(jobs):
            why = f"{jobs[j]}：{j.exception()}" if j.exception() else j.result()
            if why:
                errors.append(why)
    return errors


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("what", choices=["fill", "check"])
    ap.add_argument("--file", default=PATH)
    ap.add_argument("--base")
    ap.add_argument("--online", action="store_true")
    a = ap.parse_args()
    d = load(a.file)
    base = load(a.base) if a.base and os.path.exists(a.base) and os.path.getsize(a.base) else None
    if a.what == "fill":
        before = json.dumps(d)
        errors = fill(d, base)
        if json.dumps(d) != before:
            with open(a.file, "w", encoding="utf8") as f:
                json.dump(d, f, ensure_ascii=False, indent=2)
                f.write("\n")
            print(f"已更新 {os.path.relpath(a.file)}（revision {d['revision']}）")
    else:
        errors = check(d, base)
        if a.online and not errors:
            errors = online(d)
    for e in errors:
        print("✗ " + e)
    if errors:
        sys.exit(1)
    print(f"✓ {len(d['models'])} 個模型，revision {d['revision']}")


if __name__ == "__main__":
    main()
