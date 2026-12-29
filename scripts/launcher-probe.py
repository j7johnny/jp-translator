#!/usr/bin/env python3
"""在真的 Android（模擬器）上測桌面入口：換個口味、重新啟動、版本升級、主題圖示。

用法：launcher-test.py <新的 APK> <舊正式版 APK> <輸出資料夾>
CI 手動執行「Build Android APK」並勾選模擬器測試時會跑。任何一項不對就以錯誤結束；截圖拼成一張，
另外用 base64 印在記錄裡（下載不到 artifact 時也看得到）。需要能 adb root 的映像檔（google_apis）。
"""
import base64, io, re, subprocess, sys, time
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw

NEW, OLD, OUT = sys.argv[1:4]
PKG = "tw.jptranslator.beta"
HOME = "tw.jptranslator.ui.HomeActivity"
PLUM = "tw.jptranslator.ui.MainActivity"
# 口味的名稱、入口、桌面名稱
FLAVORS = [
    ("櫻粉梅子", PLUM, "翻譯飯糰"),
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
    """桌面（不是全部應用程式）上這個 App 的圖示名稱。"""
    go_home()
    return [n.get("text") or n.get("content-desc") for n in nodes() if (n.get("text") or n.get("content-desc")) in LABELS]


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
    icons = [n for n in drawer_icons() if (n.get("text") or n.get("content-desc")) == label]
    if not icons:
        return False
    x, y = center(icons[0])
    sh(f"input draganddrop {x} {y} {W // 2} {H * 45 // 100} 3000")
    time.sleep(2)
    return label in home_labels()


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
    ok(f"換成{name}：App 沒有被關掉，還停在原本的畫面", picked and applied and in_app() and pid() == before, (picked, applied, resumed(), before, pid()))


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
note("系統", sh("getprop ro.build.version.sdk").strip())
adb("install", "-g", NEW, timeout=600)


def events(title, extra=""):
    print(f"--- {title}")
    for l in sh("logcat -d -b events -v time").splitlines():
        if PKG in l and re.search(r"wm_|am_proc|am_kill|am_crash|am_anr|am_finish" + extra, l):
            print("   ", l[:260])
    sh("logcat -b events -c")


def tasks():
    out = sh("dumpsys activity activities")
    for l in out.splitlines():
        if PKG in l and re.search(r"intent=|mActivityComponent|realActivity|baseIntent|Intent \{|origActivity", l):
            print("    T", l.strip()[:260])
    return


def trial(title, start, target):
    sh(f"am force-stop {PKG}")
    time.sleep(2)
    start()
    time.sleep(4)
    for t in ("知道了", "開始設定", "先不下載"):
        tap(t, tries=1, scroll=False)
    for _ in range(3):
        if find("更多") is not None:
            break
        sh("input keyevent KEYCODE_BACK")
        time.sleep(1)
    ok(title + " 到得了設定頁", tap("更多") and tap("設定") and tap("換個口味"))
    sh("logcat -b events -c")
    tasks()
    tap(target)
    tap("套用", scroll=False)
    time.sleep(6)
    print(title, "→", resumed(), entries())
    events(title)


def alias():
    launch(entries()[0])


def explicit():
    sh(f"am start -W -f 0x10000000 -n {PKG}/{HOME}")


def rebind():
    alias()
    time.sleep(3)
    sh(f"am start -W -f 0x30000000 -n {PKG}/{HOME}")


trial("A 從入口打開", alias, "夜藍鮭魚")
trial("B 直接打開 HomeActivity", explicit, "碗粿")
trial("C 從入口打開後，再用 HomeActivity 叫一次", rebind, "綠豆糕")
section("重新開機")
adb("reboot")
time.sleep(10)
wait_boot()
sh("logcat -b events -c")
alias()
time.sleep(1)
go_home()
time.sleep(25)
print("pid", pid())
events("重新開機後打開、回桌面、等 25 秒")
for l in sh("logcat -d -v time").splitlines():
    if PKG in l or "StartupGuard" in l or "lowmemorykiller" in l:
        print("   L", l[:240])
