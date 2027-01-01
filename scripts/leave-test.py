#!/usr/bin/env python3
"""在真的 Android（模擬器）上測「沒在用的時候把 App 收掉」（core/LeaveWatch.kt）。

重點是不該收的時候絕對不能收：即時字幕、螢幕翻譯、翻譯檔案都是在背景做事，App 本來就不在前景。
（模擬器跑不動語音辨識：字幕照樣收音，但由偵錯版的 FakeListening 每 10 秒當作聽到一句。）
再來是該收的時候真的有收（Android 會把背景的 App 凍結，自己的計時器不會走），收掉之後回來看得到原本的內容。

用法：leave-test.py <debug APK> <輸出資料夾> <idle|live|file>
CI 手動執行「Build Android APK」並勾選 leave_test 時會跑，三組分開跑。翻譯用這支程式開的假雲端服務。
需要能 adb root 的映像檔（google_apis）。任何一項不對就以錯誤結束；截圖拼成一張，用 base64 印在記錄最後。
"""
import base64, http.server, io, json, re, subprocess, sys, threading, time
import xml.etree.ElementTree as ET
from PIL import Image, ImageDraw

APK, OUT, PART = sys.argv[1:4]
PKG = "tw.jptranslator.beta"
ACT = f"{PKG}/tw.jptranslator.ui.HomeActivity"
PREFS = f"/data/data/{PKG}/shared_prefs/settings.xml"
LEFT = f"/data/data/{PKG}/files/left.json"
TOKEN = "leave-test"
# 設定是 1 分鐘；系統的鬧鐘不準，再加收掉前的確認
GONE_IN = 170
shots, failures = [], []
slow = 0.3


class Cloud(http.server.BaseHTTPRequestHandler):
    """假的雲端翻譯和語音辨識：翻譯是把原文前面加「譯」。"""

    def reply(self, obj):
        data = json.dumps(obj).encode()
        self.send_response(200)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.reply({"data": [{"id": "test"}]})

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        time.sleep(slow)
        if "transcriptions" in self.path:
            return self.reply({"text": "電車が来ます"})
        last = json.loads(body)["messages"][-1]["content"]
        text = last if isinstance(last, str) else "圖"
        tagged = re.findall(r"<text>(.*?)</text>", text, re.S)
        Cloud.lines += "番線" in text
        out = "\n".join("譯" + l for l in (tagged[-1] if tagged else text).strip().splitlines())
        self.reply({"choices": [{"message": {"role": "assistant", "content": out}, "finish_reason": "stop"}]})

    lines = 0

    def log_message(self, *a):
        pass


def adb(*args, check=True, binary=False, timeout=240, data=None):
    r = subprocess.run(["adb", *args], capture_output=True, timeout=timeout, input=data)
    if check and r.returncode:
        raise RuntimeError(f"adb {' '.join(args)}：{r.stdout.decode()[-400:]} {r.stderr.decode()[-400:]}")
    return r.stdout if binary else r.stdout.decode("utf8", "replace")


def sh(cmd, check=False):
    return adb("shell", cmd, check=check)


def ok(name, good, detail=""):
    print(f"{'通過' if good else '失敗'}｜{name}{'｜' + str(detail) if detail != '' else ''}", flush=True)
    if not good:
        failures.append(name)
        shot(f"FAIL {len(failures)}")
        for l in sh("logcat -d -b events -t 600").splitlines():
            if PKG in l and re.search("am_kill|am_proc_died|am_crash|am_anr|am_freeze|am_unfreeze|foreground_service|wm_task_removed", l):
                print("   ", l[:200])
        for l in sh("logcat -d -b crash -t 60").splitlines():
            if re.search("backtrace|#0|#1[0-4]|signal|Exception|Caused|Error|at tw", l):
                print("      crash", l[31:260])
        sh("logcat -b crash -c")
        print("    exit-info", " ".join(sh(f"dumpsys activity exit-info {PKG}").split())[:700])


def shot(name):
    try:
        img = Image.open(io.BytesIO(adb("exec-out", "screencap", "-p", binary=True))).convert("RGB")
        img.thumbnail((270, 600))
        shots.append((name, img))
    except Exception as e:
        print("    截圖失敗", e)


def nodes():
    for _ in range(6):
        sh("uiautomator dump /sdcard/ui.xml")
        text = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        if text.startswith("<?xml"):
            return list(ET.fromstring(text).iter("node"))
        time.sleep(1)
    return []


def texts():
    return [v for n in nodes() for v in (n.get("text"), n.get("content-desc")) if v]


def find(text, part=False):
    for n in nodes():
        for v in (n.get("text"), n.get("content-desc")):
            if v and (v == text or part and text in v):
                return n
    return None


def tap(text, tries=8, part=False, scroll=True):
    for i in range(tries):
        n = find(text, part)
        if n is not None:
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
            sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")
            time.sleep(1.5)
            return True
        if scroll and i >= 2:
            sh(f"input swipe {W // 2} {H * 6 // 10} {W // 2} {H * 4 // 10} 200")
        time.sleep(1)
    return False


def wait_for(text, seconds=20, part=True):
    end = time.time() + seconds
    while time.time() < end:
        if find(text, part) is not None:
            return True
        time.sleep(1)
    return False


def pid():
    return sh(f"pidof {PKG}").strip()


def home():
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)


def launch(extra=""):
    """和桌面、快速設定方塊一樣的打開方式。"""
    component = sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER {PKG}").split()[-1]
    if extra:
        sh(f"am start -W -n {ACT} {extra}")
    else:
        sh(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10200000 -n '{component}'")
    time.sleep(4)


def foreground(service):
    out = sh(f"dumpsys activity services {PKG}")
    return any(service in b and "isForeground=true" in b for b in out.split("* ServiceRecord"))


def frozen():
    """系統有沒有把它凍結（有的話才測得到「自己的計時器停住」的情況）。"""
    return sh("logcat -d -b events").count(f",{PKG}") and any("am_freeze" in l and PKG in l for l in sh("logcat -d -b events").splitlines())


def stays(name, seconds, service=None):
    """這段時間都是同一個行程（沒被收掉、也沒有重開）。"""
    p = pid()
    end = time.time() + seconds
    while time.time() < end:
        time.sleep(10)
        if pid() != p or service and not foreground(service):
            return ok(name, False, f"{seconds - (end - time.time()):.0f} 秒時 pid {p} → {pid()}，服務 {service and foreground(service)}")
    ok(name, bool(p), f"{seconds} 秒")


def leaves(name, seconds=GONE_IN):
    """自己收掉：不是被系統因為記憶體不足關掉，也不是當掉。"""
    start = time.time()
    sh("logcat -b events -c")
    while time.time() - start < seconds and pid():
        time.sleep(3)
    took = time.time() - start
    last = sh(f"dumpsys activity exit-info {PKG}").split("ApplicationExitInfo #0")[-1].split("ApplicationExitInfo #1")[0]
    reason = " ".join(re.findall(r"(?:reason|status)=\S+(?: \([^)]*\))?", last))
    ok(name, not pid() and "reason=2 " in reason + " ", f"{took:.0f} 秒，{reason or last[:200]}")


def clear_recents():
    """最近使用的 App 全部清除（和一個一個往上滑掉一樣）。按鈕在最左邊，看不到就往右拉。"""
    for _ in range(6):
        if tap("Clear all", tries=1, scroll=False):
            return
        sh(f"input swipe {W // 4} {H // 2} {W * 9 // 10} {H // 2} 200")
        time.sleep(1)
    print("    沒找到「Clear all」", texts()[:20])


def settings(**values):
    """App 沒在跑的時候改設定檔。"""
    sh(f"am force-stop {PKG}")
    time.sleep(1)
    root = ET.fromstring(adb("exec-out", "cat", PREFS, binary=True))
    for key, v in values.items():
        for old in [e for e in root if e.get("name") == key]:
            root.remove(old)
        e = ET.SubElement(root, "boolean" if isinstance(v, bool) else "string", name=key)
        if isinstance(v, bool):
            e.set("value", str(v).lower())
        else:
            e.text = v
    # 寫進原本的檔案：擁有者和權限不變
    adb("shell", f"cat > {PREFS}", data=ET.tostring(root, encoding="utf-8", xml_declaration=True))


def stop(service, action):
    sh(f"am startservice -n {PKG}/tw.jptranslator.service.{service} -a {action}")
    time.sleep(3)


def heard():
    """假雲端翻過幾句字幕。"""
    return Cloud.lines


def setup():
    global W, H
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
    sh("wm dismiss-keyguard; settings put global hide_error_dialogs 1; svc power stayon true")
    sh("settings put global cached_apps_freezer enabled")
    W, H = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    adb("install", "-r", "-g", APK)
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow; appops set {PKG} PROJECT_MEDIA allow")
    launch()
    time.sleep(8)
    data = f"/data/data/{PKG}"
    sh(f"touch {data}/files/fake-listening && chown $(stat -c %u:%g {data}) {data}/files/fake-listening && restorecon {data}/files/fake-listening")
    settings(
        onboardingDone=True, whatsNewSeen=True, launchToken=TOKEN, engineMode="CLOUD_ONLY", cloudProvider="CUSTOM",
        cloudCustomBaseUrl="http://10.0.2.2:8901/v1", cloudModel_CUSTOM="test",
        cloudAsrEnabled=True, cloudAsrBaseUrl="http://10.0.2.2:8901/v1", cloudAsrModel="test", subtitleUseMic=True,
    )


def idle():
    launch(f"-a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT 'おはようございます'")
    for t in ("知道了", "開始使用"):
        tap(t, tries=1, scroll=False)
    ok("分享進來的文字翻好了", wait_for("譯おはよう", 40), texts()[:30])
    shot("card")
    # 很快就回來：一直在用，不收
    home()
    time.sleep(25)
    launch()
    stays("離開 25 秒就回來，繼續用：不收", 100)
    home()
    leaves("離開後 1 分多鐘：收掉")
    print("紀錄｜有沒有被系統凍結過｜", frozen(), flush=True)
    ok("留下內容的檔案寫好了", "おはよう" in sh(f"cat {LEFT}"))
    launch()
    ok("回來：翻譯頁的卡片還在", wait_for("譯おはよう", 20), texts()[:30])
    shot("card back")
    ok("讀回來之後檔案刪掉了", "No such file" in sh(f"ls {LEFT} 2>&1"))
    ok("沒有跳出當機紀錄", find("意外關閉", part=True) is None)
    ok("設定 → 效能", tap("更多") and tap("設定") and tap("效能", part=False))
    ok("看得到「離開 App 後」", tap("離開 App 後", tries=12))
    shot("setting")
    home()
    leaves("在設定裡離開：收掉")
    launch()
    ok("回來：還在效能那一頁", wait_for("效能", 20) and find("翻譯", part=False) is None, texts()[:12])
    shot("setting back")
    # 從最近使用的 App 滑掉
    sh("input keyevent KEYCODE_APP_SWITCH")
    time.sleep(3)
    shot("recents")
    clear_recents()
    time.sleep(3)
    start = time.time()
    while pid() and time.time() - start < 120:
        time.sleep(3)
    ok("從最近使用的 App 滑掉：結束", not pid(), f"{time.time() - start:.0f} 秒")
    settings(leaveMode="SYSTEM")
    launch()
    home()
    stays("選「交給系統」：不收", 150)


def live():
    for name, key, service, action in (
        ("螢幕翻譯", "screen", "ScreenTranslateService", "tw.jptranslator.screen.STOP"),
        ("即時字幕", "subtitles", "SubtitleService", "tw.jptranslator.subtitles.STOP"),
    ):
        launch(f"--es start {key} --es token {TOKEN}")
        for t in ("Start now", "Start", "Next", "Share entire screen"):
            tap(t, tries=1, scroll=False)
        time.sleep(4)
        ok(f"{name}：開始了", foreground(service), texts()[:20])
        home()
        sh("am start -W -a android.settings.SETTINGS")
        time.sleep(3)
        shot(key)
        stays(f"{name}：在別的 App 上面用 4 分鐘，不收", 240, service)
        # 螢幕關掉再打開也一樣
        if key == "subtitles":
            sh("input keyevent KEYCODE_SLEEP")
            stays(f"{name}：螢幕關掉 100 秒，不收", 100, service)
            sh("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")
            time.sleep(2)
            # 從最近使用的 App 滑掉：字幕照樣開著
            launch()
            sh("input keyevent KEYCODE_APP_SWITCH")
            time.sleep(3)
            clear_recents()
            time.sleep(2)
            shot("swiped")
            stays(f"{name}：從最近使用的 App 滑掉，還開著", 100, service)
        if key == "subtitles":
            ok("即時字幕：背景裡一直有在翻", heard() >= 30, f"翻了 {heard()} 句")
        stop(service, action)
        ok(f"{name}：停了", not foreground(service))
        leaves(f"{name}：停止之後收掉")
    ok("字幕寫進留下的檔案", "番線" in sh(f"cat {LEFT}"))
    launch("--es tab subtitles")
    ok("回來：字幕還在", tap("全部", tries=12, part=True), texts()[:30])
    # 清單在畫面下面，往下捲才看得到
    for _ in range(4):
        if find("番線に電車", part=True) is not None:
            break
        sh(f"input swipe {W // 2} {H * 6 // 10} {W // 2} {H * 3 // 10} 300")
        time.sleep(1)
    ok("回來：看得到那幾句", find("番線に電車", part=True) is not None, texts()[:30])
    shot("lines back")
    ok("沒有跳出當機紀錄", find("意外關閉", part=True) is None)
    safe_mode()


def safe_mode():
    """一打開就閃退，下次是安全模式（沒有建立任何元件）：按留在通知列的按鈕不能再當一次。"""
    sh(f"kill -SEGV {pid()}")
    time.sleep(4)
    data = f"/data/data/{PKG}"
    marker = f"{data}/files/crash/starting"
    sh(f"date +%s000 > {marker}; chown $(stat -c %u:%g {data}) {marker}; restorecon {marker}")
    launch()
    ok("安全模式：打開了", wait_for("上次打開時閃退了", 10), texts()[:10])
    shot("safe mode")
    sh("logcat -b crash -c")
    p = pid()
    for service, action, how in (
        ("SubtitleService", "tw.jptranslator.subtitles.STOP", "startservice"),
        ("ScreenTranslateService", "tw.jptranslator.screen.STOP", "startservice"),
        ("VideoSubtitleService", "tw.jptranslator.video.CANCEL", "startservice"),
        ("VideoSubtitleService", "tw.jptranslator.video.RESUME", "start-foreground-service"),
    ):
        sh("logcat -b events -c")
        said = sh(f"am {how} -n {PKG}/tw.jptranslator.service.{service} -a {action} 2>&1")
        time.sleep(8)
        created = any("am_create_service" in l and service in l for l in sh("logcat -d -b events").splitlines())
        crash = [l for l in sh("logcat -d -b crash").splitlines() if "Exception" in l or "FATAL" in l]
        ok(f"安全模式：按通知上的 {action.split('.', 2)[2]}，不會當掉", created and pid() == p and not crash, f"建立 {created}，{said.strip()[-120:]} {crash[:3]}")


def file():
    global slow
    slow = 4
    lines = [f"{i}\n00:{i // 60:02d}:{i % 60:02d},000 --> 00:{i // 60:02d}:{i % 60:02d},900\n{i}番線に電車が来ます\n" for i in range(1, 61)]
    adb("shell", "cat > /sdcard/Download/test.srt", data="\n".join(lines).encode())
    sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/test.srt")
    launch()
    ok("打開字幕檔翻譯", tap("更多") and tap("字幕檔翻譯", part=True))
    for t in ("知道了",):
        tap(t, tries=1, scroll=False)
    ok("打開檔案選擇器", tap("選擇字幕檔", scroll=False))
    time.sleep(3)
    shot("picker")
    ok("現在是檔案選擇器", "documentsui" in sh("dumpsys activity activities | grep -i resumedactivity"))
    stays("檔案選擇器開著 2 分多鐘：不收", 140)
    if find("test.srt", part=True) is None:
        tap("Show roots", tries=2, scroll=False)
        tap("Downloads", tries=3, scroll=False)
    ok("選了檔案", tap("test.srt", part=True, tries=4, scroll=False))
    time.sleep(3)
    shot("picked")
    for t in ("開始", "開始翻譯", "加入"):
        if foreground("VideoSubtitleService") or tap(t, tries=1, part=True, scroll=False):
            break
    time.sleep(4)
    ok("開始翻譯", foreground("VideoSubtitleService"), texts()[:30])
    home()
    shot("job")
    began = time.time()
    while foreground("VideoSubtitleService") and time.time() - began < 600:
        time.sleep(5)
        if not pid():
            break
    took = time.time() - began
    ok("翻譯檔案在背景一路做完", bool(pid()) and took > 150 and not foreground("VideoSubtitleService"), f"{took:.0f} 秒")
    ok("字幕檔做出來了", ".srt" in sh("ls -R /sdcard/Download | grep -v '^test.srt$'"), sh("ls -R /sdcard/Download").split())
    leaves("做完之後收掉")
    launch()
    ok("回來：工作還在清單裡", wait_for("test.srt", 20) or wait_for("test", 5), texts()[:30])
    shot("job back")


def main():
    server = http.server.ThreadingHTTPServer(("0.0.0.0", 8901), Cloud)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    try:
        setup()
        {"idle": idle, "live": live, "file": file}[PART]()
    except Exception as e:
        ok("測試程式沒有中斷", False, repr(e))
    print("App 的記錄：")
    for l in sh("logcat -d -v time").splitlines():
        if "收掉" in l or "FATAL" in l or "離開一陣子" in l:
            print("   ", l[:220])
    sheet = Image.new("RGB", (280 * max(1, len(shots)), 630), "white")
    for i, (name, img) in enumerate(shots):
        sheet.paste(img, (280 * i, 25))
        ImageDraw.Draw(sheet).text((280 * i + 4, 5), name, fill="black")
    sheet.save(f"{OUT}/leave-{PART}.png")
    buf = io.BytesIO()
    sheet.save(buf, "JPEG", quality=45)
    print("SHEET " + base64.b64encode(buf.getvalue()).decode())
    print("LEAVE " + ("FAILED：" + "、".join(failures) if failures else "OK"))
    sys.exit(bool(failures))


main()
