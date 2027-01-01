#!/usr/bin/env python3
"""在真的 Android（模擬器）上測桌面入口：換個口味、重新啟動、版本升級、主題圖示。

用法：launcher-test.py <新的 APK> <舊正式版 APK> <輸出資料夾>
CI 手動執行「Build Android APK」並勾選模擬器測試時會跑。任何一項不對就以錯誤結束；截圖拼成一張，
另外用 base64 印在記錄裡（下載不到 artifact 時也看得到）。需要能 adb root 的映像檔（google_apis）。
"""
import base64, io, os, re, subprocess, sys, time
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw

NEW, OLD, OUT = sys.argv[1:4]
PKG = "tw.jptranslator.beta"
HOME = "tw.jptranslator.ui.HomeActivity"
PLUM = "tw.jptranslator.ui.MainActivity"
# 測試版的預設圖示（櫻粉梅子）叫「翻譯飯糰 測試版」，是綠色的 β；其他口味和正式版一樣
DEFAULT = "翻譯飯糰 測試版" if "-beta-" in os.path.basename(NEW) else "翻譯飯糰"
# 口味的名稱、入口、桌面名稱
FLAVORS = [
    ("櫻粉梅子", PLUM, DEFAULT),
    ("夜藍鮭魚", f"{PKG}.launcher.Salmon", "翻譯飯糰"),
    ("原版朱紅", f"{PKG}.launcher.Classic", "翻譯飯糰"),
    ("墨綠醬烤", f"{PKG}.launcher.Grill", "翻譯飯糰"),
    ("綠豆糕", f"{PKG}.launcher.Cake", "翻譯綠豆糕"),
    ("小籠包", f"{PKG}.launcher.Bao", "翻譯小籠包"),
    ("碗粿", f"{PKG}.launcher.Wagui", "翻譯碗粿"),
]
LABELS = {"旅日翻譯", *(f[2] for f in FLAVORS)}
shots, failures = [], []


def adb(*args, check=True, binary=False, timeout=240):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    if check and r.returncode:
        raise RuntimeError(f"adb {' '.join(args)}：{r.stdout.decode()[-400:]} {r.stderr.decode()[-400:]}")
    return r.stdout if binary else r.stdout.decode("utf8", "replace")


def sh(cmd, check=False):
    return adb("shell", cmd, check=check)


def ok(name, good, detail=""):
    print(f"{'通過' if good else '失敗'}｜{name}{'｜' + str(detail) if detail and not good else ''}", flush=True)
    if not good:
        failures.append(name)
        shot(f"FAIL {len(failures)}")
        for l in sh("logcat -d -b events -t 400").splitlines():
            if PKG in l and re.search("wm_finish|wm_task_removed|wm_create|wm_new_intent|am_kill|am_crash|am_anr", l):
                print("   ", l[:240])


def note(name, value):
    print(f"紀錄｜{name}｜{value}", flush=True)


def shot(name):
    img = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
    img.thumbnail((270, 600))
    shots.append((name, img))


def nodes():
    for _ in range(6):
        sh("uiautomator dump /sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        if text.startswith("<?xml"):
            return list(ET.fromstring(text).iter("node"))
        time.sleep(1)
    return []


def center(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(text, prefix=False):
    for n in nodes():
        for v in (n.get("text"), n.get("content-desc")):
            if v == text or (prefix and v and v.startswith(text)):
                return n
    return None


def tap(text, tries=8, scroll=True):
    for i in range(tries):
        n = find(text)
        if n is not None:
            x, y = center(n)
            sh(f"input tap {x} {y}")
            time.sleep(1)
            return True
        if scroll and i >= 2:
            sh(f"input swipe {W // 2} {H * 6 // 10} {W // 2} {H * 4 // 10} 200")
        time.sleep(1)
    return False


def entries():
    """系統裡這個 App 的桌面入口。"""
    out = sh("cmd package query-activities --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    found = [l.strip().split("/")[1] for l in out.splitlines() if l.strip().startswith(PKG + "/")]
    return [PKG + f if f.startswith(".") else f for f in found]


def one_entry(name, component):
    got = entries()
    ok(f"{name}：桌面入口剛好一個", got == [component], got)


def resumed():
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[=:].*?(\S+/\S+)", sh("dumpsys activity activities"))
    return m.group(1).rstrip("}") if m else ""


def in_app():
    return resumed().startswith(PKG + "/")


def go_home():
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)


def launch(component):
    """和桌面一樣的打開方式。"""
    return sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n '{PKG}/{component}'")


def opens(name, component):
    out = launch(component)
    time.sleep(1)
    ok(f"{name}：從桌面入口打得開", "Error" not in out and in_app(), out + resumed())


def home_labels():
    """放在桌面上的這個 App 的圖示名稱。不算最下面那一排：那裡是桌面自動建議的 App。"""
    go_home()
    return [n.get("text") or n.get("content-desc") for n in nodes() if (n.get("text") or n.get("content-desc")) in LABELS and center(n)[1] < H * 3 // 4]


def drawer_icons():
    go_home()
    sh(f"input swipe {W // 2} {H * 85 // 100} {W // 2} {H // 10} 250")
    time.sleep(2)
    found = {}
    for _ in range(4):
        page = {n.get("bounds"): n for n in nodes() if (n.get("text") or n.get("content-desc")) in LABELS}
        found = page or found
        if page:
            break
        sh(f"input swipe {W // 2} {H * 7 // 10} {W // 2} {H * 4 // 10} 300")
        time.sleep(1)
    return list(found.values())


def pin(label):
    """從全部應用程式拉一個到桌面。"""
    for _ in range(3):
        icons = [n for n in drawer_icons() if (n.get("text") or n.get("content-desc")) == label]
        if icons:
            x, y = center(icons[0])
            sh(f"input draganddrop {x} {y} {W // 2} {H * 45 // 100} 3000")
            time.sleep(2)
            if label in home_labels():
                return True
    return False


def pid():
    return sh(f"pidof {PKG}").strip()


def wait_boot():
    adb("wait-for-device", timeout=300)
    for _ in range(150):
        if sh("getprop sys.boot_completed").strip() == "1" and "package:" in sh("pm path android"):
            break
        time.sleep(2)
    time.sleep(15)
    adb("root", check=False)
    adb("wait-for-device")
    for k in ("window_animation_scale", "transition_animation_scale", "animator_duration_scale"):
        sh(f"settings put global {k} 0")
    sh("wm dismiss-keyguard")
    # 模擬器很慢時系統會說「沒有回應」，擋住畫面
    sh("settings put global hide_error_dialogs 1")
    time.sleep(3)


def open_flavor_page(first=False):
    launch(entries()[0])
    time.sleep(3)
    if first:
        for t in ("知道了", "開始設定", "先不下載"):
            tap(t, tries=2, scroll=False)
    for _ in range(4):
        if find("更多") is not None:
            break
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    return tap("更多") and tap("設定") and tap("換個口味")


def switch(name, component):
    before = pid()
    picked = tap(name)
    applied = tap("套用", scroll=False)
    for _ in range(15):
        if entries() == [component]:
            break
        time.sleep(1)
    time.sleep(2)
    one_entry(f"換成{name}", component)
    shot(f"applied {component.split('.')[-1]}")
    ok(f"換成{name}：App 沒有被關掉，還停在這一頁", picked and applied and in_app() and pid() == before and find("換個口味") is not None, (picked, applied, resumed(), before, pid()))


def shortcuts(name, component):
    time.sleep(3)
    text = sh(f"dumpsys shortcut {PKG}")
    block = text[text.find(f"Package: {PKG}"):]
    items = re.findall(r"ShortcutInfo \{id=(\S+?),(.*?)(?=ShortcutInfo \{|$)", block, re.S)
    good = set()
    for i, body in items:
        activity, flags = re.search(r"activity=([^,\n]*)", body), re.search(r"flags=\S+ \[(.*?)\]", body)
        if activity and activity.group(1).rstrip("}").endswith(component.split(".")[-1]) and not (flags and "Dis" in flags.group(1)):
            good.add(i)
    ok(f"{name}：長按圖示的四個捷徑都在", len(good) == 4, block[:900])


def themed(on):
    for authority in ("com.google.android.apps.nexuslauncher.grid_control", "com.android.launcher3.grid_control"):
        out = sh(f"content update --uri content://{authority}/icon_themed --bind boolean_value:b:{str(on).lower()} 2>&1")
        if "Error" not in out and "Could not" not in out:
            got = sh(f"content query --uri content://{authority}/icon_themed 2>&1").strip()
            return got
    return out.strip()[:200]


def section(title):
    print(f"\n── {title}", flush=True)


wait_boot()
W, H = map(int, re.search(r"(\d+)x(\d+)", sh("wm size")).groups())
note("系統", f"Android {sh('getprop ro.build.version.release').strip()}（API {sh('getprop ro.build.version.sdk').strip()}）")
note("桌面程式", sh("cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME").splitlines()[-1])

section("從 1.9.2 升級")
adb("install", "-g", OLD, timeout=600)
one_entry("1.9.2", PLUM)
opens("1.9.2", PLUM)
time.sleep(3)
pinned = pin("旅日翻譯")
ok("1.9.2 的圖示放到桌面", pinned)
shot("1.9.2 home")
adb("install", "-r", "-g", NEW, timeout=600)
time.sleep(8)
one_entry("升級後", PLUM)
if pinned:
    labels = home_labels()
    ok("升級後：桌面上原本的圖示還在，換成新的名稱，沒有重複", labels == [DEFAULT], labels)
shot("upgraded home")
opens("升級後", PLUM)

section("七款輪流切換")
ok("找得到設定裡的「換個口味」", open_flavor_page(first=True))
shot("flavor page")
order = FLAVORS[1:] + FLAVORS[:1]
for name, component, label in order:
    launch(entries()[0])
    if find("套用") is None:
        open_flavor_page()
    if component == PLUM:
        before = pid()
        ok("一鍵恢復預設", tap("恢復櫻粉梅子", scroll=False))
        time.sleep(4)
        one_entry("恢復預設", PLUM)
        ok("恢復預設：App 沒有被關掉，還停在這一頁", pid() == before and in_app() and find("換個口味") is not None)
    else:
        switch(name, component)
    shortcuts(name, component)
    go_home()
    opens(name, component)
    ok(f"{name}：從新的入口打開，回到原本那一頁", find("換個口味") is not None)
    icons = [n.get("text") or n.get("content-desc") for n in drawer_icons()]
    ok(f"{name}：全部應用程式裡剛好一個「{label}」", icons == [label], icons)
    shot(f"drawer {component.split('.')[-1]}")
    # 桌面程式自己要花幾秒更新
    for _ in range(6):
        labels = home_labels()
        if labels == [label]:
            break
    ok(f"{name}：桌面上的圖示跟著換，剛好一個", labels == [label], labels)

section("保留選擇")
if find("套用") is None:
    open_flavor_page()
switch("小籠包", f"{PKG}.launcher.Bao")
BAO = f"{PKG}.launcher.Bao"
sh(f"am force-stop {PKG}")
one_entry("強制停止後", BAO)
opens("強制停止後", BAO)
adb("install", "-r", "-g", NEW, timeout=600)
time.sleep(5)
one_entry("覆蓋安裝（更新）後", BAO)
opens("覆蓋安裝（更新）後", BAO)
if not home_labels():
    note("把小籠包放到桌面", pin("翻譯小籠包"))
adb("reboot")
time.sleep(10)
wait_boot()
one_entry("重新開機後", BAO)
ok("重新開機後：桌面上剛好一個", home_labels() == ["翻譯小籠包"], home_labels())
opens("重新開機後", BAO)
time.sleep(3)
ok("重新開機後：正常打開，不是安全模式", find("更多") is not None)
shot("after reboot")

section("主題圖示")
go_home()
shot("home colour")
note("打開主題圖示", themed(True))
for name, component, label in FLAVORS:
    if entries() != [component]:
        launch(entries()[0])
        if find("套用") is None:
            open_flavor_page()
        switch(name, component)
    go_home()
    time.sleep(2)
    shot(f"themed {component.split('.')[-1]}")
themed(False)
LAST = FLAVORS[-1][1]

section("其他入口")
sh(f"am start -W -a android.intent.action.VIEW --es tab camera -n '{PKG}/{LAST}'")
time.sleep(2)
ok("1.x 釘在桌面的捷徑（指到舊入口的那種）打得開", in_app())
shot("old shortcut")
sh(f"am start -W -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 你好 -n {PKG}/{HOME}")
time.sleep(2)
ok("分享文字進來還能用", in_app() and find("你好") is not None)
shot("shared text")

section("全新安裝")
adb("uninstall", PKG)
adb("install", "-g", NEW, timeout=600)
time.sleep(3)
one_entry("全新安裝", PLUM)
opens("全新安裝", PLUM)
time.sleep(3)
shot("fresh install")
crashes = [l for l in sh("logcat -d -b crash").splitlines() if PKG in l]
ok("整個過程沒有閃退", not crashes, crashes[:5])

cols = 7
cell = (280, 625)
sheet = Image.new("RGB", (cols * cell[0], -(-len(shots) // cols) * cell[1]), "white")
for i, (name, img) in enumerate(shots):
    x, y = i % cols * cell[0], i // cols * cell[1]
    ImageDraw.Draw(sheet).text((x + 5, y + 3), name, fill="black")
    sheet.paste(img, (x + 5, y + 18))
sheet.save(f"{OUT}/launcher-test.jpg", quality=70)
data = base64.b64encode(open(f"{OUT}/launcher-test.jpg", "rb").read()).decode()
print("-----SHEET-----")
for i in range(0, len(data), 4000):
    print(data[i:i + 4000])
print("-----END-----")
print(f"\n{'全部通過' if not failures else f'{len(failures)} 項失敗：' + '、'.join(failures)}")
sys.exit(1 if failures else 0)
