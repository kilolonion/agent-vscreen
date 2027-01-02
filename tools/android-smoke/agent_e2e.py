"""End-to-end check on an emulator: an agent drives the background screen through the real HTTP API.

Usage (inside android-emulator-runner): python3 tools/android-smoke/agent_e2e.py test-apks/app-debug.apk [--root|--root-uid0]
Needs test-apks/shizuku.apk (Shizuku way in) or test-apks/avsu (root way in: the CI stand-in root manager built from
tools/android-smoke/avsu.c; --root-uid0 makes it refuse `su <uid>`, so the service runs as uid 0). Each check prints PASS/FAIL; the script exits non-zero if any check failed.
What it guards: the service comes up with Shizuku, `launch` builds a screen and opens an app there, the user's main
screen is not touched, `look` and `act` work on it, `release` closes it, and the app process never crashes or loses a
background thread on the way (status background_thread_deaths).
1.4.2-beta6 adds the session and control scenarios: `launch --keep` keeps the page, park / unpark, Stop and takeover
refuse the agent until the hand-back, a takeover outlives the agent's turn, and a long press the user stops midway is
cancelled (no tap reaches the app).
With the phone off (#158): the screen sleeps between turns, and opening an app wakes it without lighting the phone.
"""
import base64
import hashlib
import json
import os
import re
import ssl
import subprocess
import sys
import threading
import time
import urllib.request
import xml.etree.ElementTree as ET
from pathlib import Path

APP = "com.kilon.agentvscreen"
MANAGER = "moe.shizuku.privileged.api"
ARGS = [a for a in sys.argv[1:] if not a.startswith("--")]
ROOT = "--root" in sys.argv or "--root-uid0" in sys.argv
ROOT_UID0 = "--root-uid0" in sys.argv
APK = Path(ARGS[0] if ARGS else "test-apks/app-debug.apk")
AVSU = APK.parent / "avsu"
SU = "/data/local/tmp/avsu-bin/su"
SHIZUKU = APK.parent / "shizuku.apk"
FAILED = []


def run(*argv, timeout=90):
    return subprocess.check_output(argv, text=True, timeout=timeout, stderr=subprocess.STDOUT).strip()


def shell(*args, timeout=90):
    return run("adb", "shell", *args, timeout=timeout)


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (" :: " + detail if detail else ""), flush=True)
    if not ok:
        FAILED.append(name)
    return ok


def shizuku_state():
    states = re.findall(r"state=(\w+)", shell("logcat", "-d", "-s", "ShizukuManager:I"))
    return states[-1] if states else None


def wait_state(expected, secs=60):
    for _ in range(secs):
        if shizuku_state() == expected:
            return True
        time.sleep(1)
    return False


def tap_bounds(bounds):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", bounds))
    shell("input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))


def press_text(package, labels, tries=20):
    want = {x.casefold() for x in labels}
    seen = set()
    for _ in range(tries):
        if "dumped" in shell("uiautomator", "dump", "/data/local/tmp/w.xml").lower():
            anr_wait = None
            for node in ET.fromstring(shell("cat", "/data/local/tmp/w.xml")).iter("node"):
                a = node.attrib
                label = (a.get("text") or a.get("content-desc", "")).strip()
                if label:
                    seen.add(a.get("package", "?") + ":" + label)
                if a.get("package") == package and label.casefold() in want:
                    tap_bounds(a["bounds"])
                    print("tapped", package, label, flush=True)
                    return True
                if a.get("package") == "android" and label in ("Wait", "等待"):
                    anr_wait = a["bounds"]
            # A slow emulator often shows "<app> isn't responding" over everything; wait it out like a person would.
            if anr_wait:
                tap_bounds(anr_wait)
                print("dismissed a system 'not responding' dialog", flush=True)
                seen.clear()
        time.sleep(1)
    print("no", labels, "in", package, "; on screen:", sorted(seen)[:30], flush=True)
    return False


def priv_state():
    found = re.findall(r"via=(\w+) state=(\w+)", shell("logcat", "-d", "-s", "Privileged:I"))
    return found[-1] if found else None


def wait_priv(expected, secs=60):
    for _ in range(secs):
        if priv_state() == expected:
            return True
        time.sleep(1)
    return False


def root_pid():
    try:
        return shell("pidof", "agent-vscreen:root")
    except subprocess.CalledProcessError:
        return ""



def su_ready(secs=15):
    """The stand-in su daemon was started in the background just before; its socket may not be up yet (seen in CI:
    `su -c id` exit 1 right after `--daemon`). Ask again until it answers, then show who it runs as."""
    last = ""
    for _ in range(secs * 2):
        try:
            out = shell(SU, "-c", "id")
            if "uid=" in out:
                return out
            last = out
        except subprocess.CalledProcessError as e:
            last = (e.output or "").strip() or ("exit %d" % e.returncode)
        time.sleep(0.5)
    raise SystemExit("FAIL stand-in su never answered in %ds: %s" % (secs, last))


def setup_root():
    """The root way in, no Shizuku on the phone: a root manager stand-in, then the user taps "use root" in setup."""
    print("SDK", shell("getprop", "ro.build.version.sdk"), "ABIs", shell("getprop", "ro.product.cpu.abilist"), flush=True)
    run("adb", "root")
    run("adb", "wait-for-device")
    time.sleep(2)
    shell("setenforce", "0")
    shell("mkdir", "-p", "/data/local/tmp/avsu-bin")
    run("adb", "push", str(AVSU), SU)
    shell("chmod", "755", "/data/local/tmp/avsu-bin", SU)
    env = "AVSU_NO_UID=1 " if ROOT_UID0 else ""
    shell("sh", "-c", "'%s%s --daemon </dev/null >/dev/null 2>&1'" % (env, SU))
    shell("setprop", "debug.avs.su", SU)
    print("stand-in su:", su_ready(), flush=True)
    shell("logcat", "-c")
    try:
        run("adb", "install", "-r", "-g", str(APK), timeout=240)
    except subprocess.CalledProcessError as e:
        raise SystemExit("FAIL install: " + (e.output or "").strip())
    shell("settings", "put", "secure", "enabled_accessibility_services", APP + "/.host.VScreenAccessibilityService")
    shell("settings", "put", "secure", "accessibility_enabled", "1")
    shell("am", "start", "-W", "-n", APP + "/.ui.MainActivity", "--es", "page", "SETUP")
    check("app starts on Shizuku without Shizuku installed", wait_priv(("shizuku", "NOT_INSTALLED"), 45), str(priv_state()))
    # A slow emulator can swallow a tap (a "not responding" dialog came and went): tap again until the choice shows.
    for _ in range(3):
        press_text(APP, [
            "Use Root instead (no Shizuku needed)",
            "Root detected: use Root (no Shizuku needed)",
            "改用 Root（无需 Shizuku）",
            "检测到 Root：改用 Root（无需 Shizuku）",
            "Rooted? Use root instead",
            "手机已 root？改用 Root",
        ])
        if wait_priv(("root", "READY"), 20) or (priv_state() or ("",))[0] == "root":
            break
    check("root granted and service connected", wait_priv(("root", "READY"), 60), str(priv_state()))
    print(shell("logcat", "-d", "-s", "RootBackend:*", "Privileged:*")[-2500:], flush=True)
    rp = root_pid()
    who = shell("ps", "-o", "USER", "-p", rp).splitlines()[-1].strip() if rp else ""
    want = "root" if ROOT_UID0 else "shell"
    check("root service runs as " + want, who == want, "pid=%s user=%s" % (rp, who))
    shell("input", "keyevent", "KEYCODE_HOME")


def setup():
    if ROOT:
        return setup_root()
    print("SDK", shell("getprop", "ro.build.version.sdk"), "ABIs", shell("getprop", "ro.product.cpu.abilist"), flush=True)
    run("adb", "install", "-r", str(SHIZUKU))
    shell("monkey", "-p", MANAGER, "1")
    pkgdir = Path(shell("pm", "path", MANAGER).removeprefix("package:")).parent
    shell(shell("find", str(pkgdir / "lib"), "-name", "libshizuku.so").splitlines()[0])
    shell("input", "keyevent", "KEYCODE_HOME")
    shell("logcat", "-c")
    try:
        run("adb", "install", "-r", "-g", str(APK), timeout=240)
    except subprocess.CalledProcessError as e:
        raise SystemExit("FAIL install: " + (e.output or "").strip())
    # The element list comes from the app's accessibility service, which a user turns on in setup; do the same here.
    shell("settings", "put", "secure", "enabled_accessibility_services", APP + "/.host.VScreenAccessibilityService")
    shell("settings", "put", "secure", "accessibility_enabled", "1")
    shell("am", "start", "-W", "-n", APP + "/.ui.MainActivity", "--es", "page", "SETUP")
    if not wait_state("NEED_PERMISSION", 45) and shizuku_state() != "READY":
        raise SystemExit("FAIL app never saw Shizuku: " + str(shizuku_state()))
    for _ in range(3):
        if shizuku_state() == "READY":
            break
        press_text(APP, ["Grant Shizuku", "授权 Shizuku", "Grant", "授权"])
        press_text(MANAGER, ["Allow all the time", "始终允许", "Allow", "允许"])
        wait_state("READY", 10)
    check("shizuku granted", wait_state("READY", 45), str(shizuku_state()))
    shell("input", "keyevent", "KEYCODE_HOME")


def seed():
    shell("am", "broadcast", "-a", "com.kilon.agentvscreen.CI_SEED", "-p", APP)
    out = ""
    for _ in range(90):
        out = shell("run-as", APP, "cat", "files/ci.txt", "2>/dev/null", "||", "true")
        parts = out.split()
        if len(parts) == 2 and parts[1] != "0":
            run("adb", "forward", "tcp:18766", "tcp:" + parts[1])
            return parts[0]
        time.sleep(1)
    print("ci.txt:", repr(out[:8] + "..." if out else out))
    print(shell("dumpsys", "activity", "services", APP)[-1500:])
    print(shell("logcat", "-d", "-t", "200", "--pid=" + (pid() or "0"))[-4000:])
    raise SystemExit("FAIL service never reported its port")


TOKEN = None


def api(cmd, session="ci", timeout=180):
    try:
        return _api(cmd, session, timeout)
    except Exception as e:  # the step fails, the run goes on, and the app's own log says why
        print("call %r failed: %r" % (cmd, e), flush=True)
        print("pid now:", pid() or "(gone)", flush=True)
        try:
            print(shell("logcat", "-d", "-t", "300", "-v", "brief", "AndroidRuntime:E", "Crash:E", "VScreenRemoteDisplay:*", "BackgroundOperation:*", "ApiServer:*", "*:S")[-6000:], flush=True)
        except Exception as e2:
            print("logcat failed:", e2)
        return {"ok": False, "code": "CALL_FAILED:" + type(e).__name__}


def _api(cmd, session, timeout):
    body = json.dumps({"cmd": cmd, "session": session}).encode()
    req = urllib.request.Request("http://127.0.0.1:18766/v2/run", data=body, method="POST",
                                 headers={"Authorization": "Bearer " + TOKEN, "Content-Type": "application/json", "X-VScreen-Lang": "en"})
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return json.loads(r.read().decode())


def pid():
    try:
        return shell("pidof", APP)
    except subprocess.CalledProcessError:
        return ""


def main_display_top():
    """Package of the resumed activity on display 0 (the user's screen), or None if it cannot be read."""
    out = shell("dumpsys", "activity", "activities")
    block = out.split("Display #0", 1)[-1].split("Display #", 1)[0] if "Display #0" in out else ""
    m = re.search(r"(?:topResumedActivity|mResumedActivity|ResumedActivity)[:=]\s*ActivityRecord\{\S+ \S+ ([\w.]+)/", block)
    return m.group(1) if m else None


def root_extras():
    """The root service outlives the app (screens are adopted, no second su prompt loop) and stops when the user goes back to Shizuku."""
    global TOKEN
    rp = root_pid()
    shell("am", "force-stop", APP)
    time.sleep(2)
    check("root service survives the app being killed", rp != "" and root_pid() == rp, "%s -> %s" % (rp, root_pid()))
    # The log is read by the new process's pid, not cleared first: the system may bring the app back before we start it.
    shell("am", "start", "-W", "-n", APP + "/.ui.MainActivity")
    np = pid()
    def mine(tag):
        return shell("logcat", "-d", "--pid=" + (np or "0"), "-s", tag) if np else ""
    ok = False
    for _ in range(45):
        found = re.findall(r"via=(\w+) state=(\w+)", mine("Privileged:I"))
        if found and found[-1] == ("root", "READY"):
            ok = True
            break
        time.sleep(1)
    check("new app process adopts the running root service", ok, "pid %s: %s" % (np, mine("Privileged:I")[-300:]))
    check("adopted, not restarted", root_pid() == rp, "%s -> %s" % (rp, root_pid()))
    reused = mine("RootBackend:*")
    check("launcher said reused", "AVS reused" in reused, reused[-600:])
    shell("input", "keyevent", "KEYCODE_HOME")
    TOKEN = seed()
    r = api("launch com.android.settings", timeout=180)
    check("launch works after the app restarted", r.get("ok") is True, str(r.get("code")))
    r = api("release")
    check("release after restart", r.get("ok") is True, str(r.get("code")))
    shell("am", "broadcast", "-a", "com.kilon.agentvscreen.CI_SEED", "-p", APP, "--es", "via", "shizuku")
    gone = False
    for _ in range(20):
        if not root_pid():
            gone = True
            break
        time.sleep(1)
    check("switching back to Shizuku stops the root service", gone, root_pid())
    check("state follows the switch", wait_priv(("shizuku", "NOT_INSTALLED"), 20), str(priv_state()))


def control(what):
    """Do what the user's buttons do (CiHook): takeover, handback, stop, resume, quiet:<ms>."""
    shell("run-as", APP, "rm", "-f", "files/ci-control.txt")
    shell("am", "broadcast", "-a", "com.kilon.agentvscreen.CI_SEED", "-p", APP, "--es", "control", what)
    out = ""
    for _ in range(40):
        out = shell("run-as", APP, "cat", "files/ci-control.txt", "2>/dev/null", "||", "true")
        if out.startswith("done"):
            break
        time.sleep(0.5)
    print("control", what, "->", out, flush=True)
    return out


def why(r):
    """The code and the start of the message, so a failed step says what the app answered."""
    return "%s %s" % (r.get("code"), (r.get("error") or r.get("text") or "")[:240].replace("\n", " | "))


def activity(r):
    return (r.get("screen") or {}).get("activity")


def session_and_control(target, x=None, y=None):
    tap = 'act "tap %s"' % target.replace('"', "")

    # launch --keep goes back to the page as it was, without rebuilding the screen.
    r = api(tap)
    inner = activity(r)
    r = api("launch com.android.settings --keep")
    check("launch --keep keeps the page", r.get("ok") is True and (inner is None or activity(r) == inner),
          "%s %s -> %s" % (r.get("code"), inner, activity(r)))

    # park / unpark: a parked app is not operable (APP_PARKED) until it is brought back.
    # (No back key first: on the Settings home page it closes the app, and there is nothing left to park.)
    r = api("handoff park com.android.settings")
    check("park", r.get("ok") is True, why(r))
    r = api("act")
    check("look at a parked app says APP_PARKED", r.get("code") == "APP_PARKED", why(r))
    r = api("handoff unpark com.android.settings")
    check("unpark", r.get("ok") is True, why(r))

    # Stop refuses the agent until the user allows it again; Stop also clears parking.
    api("handoff park com.android.settings")
    control("stop")
    r = api(tap)
    check("Stop refuses the agent", r.get("code") == "USER_STOPPED", str(r.get("code")))
    control("resume")
    r = api("act")
    check("after Stop and resume the agent can look", r.get("ok") is True and r.get("code") != "APP_PARKED", str(r.get("code")))

    # A takeover refuses the agent, and the agent's turn ending (quiet window) does not drop it.
    control("quiet:3000")
    control("takeover")
    r = api(tap)
    check("takeover refuses the agent", r.get("code") == "USER_TAKEOVER", str(r.get("code")))
    time.sleep(8)
    out = control("quiet:180000")
    check("takeover outlives the agent's turn", "takeover=None" not in out, out)
    r = api(tap)
    check("still refused while the user holds it", r.get("code") == "USER_TAKEOVER", str(r.get("code")))
    control("handback")
    r = api("act")
    check("after the hand-back the agent can look", r.get("ok") is True, str(r.get("code")))
    r = api(tap)
    # Not refused is the point: the page may have moved on, so a target that is gone (NOT_FOUND) still counts.
    check("and act again", r.get("ok") is True or r.get("code") not in ("USER_TAKEOVER", "USER_STOPPED", "CONTROL_CHANGED", None), why(r))
    # No back key here: on the Settings home page it closes the app, and the press then waits in the system's input
    # queue for a window that never comes (the emulator run showed a 5 s wait, not a gesture that went on).
    before = activity(api("act"))

    # A long press the user stops midway ends with a cancel: the call comes back early and no tap reaches the app
    # (a lift after a long press opens the entry; a cancel does not).
    res = {}
    def press():
        t0 = time.time()
        # At its coordinates: no reading of the screen before the press, so the Stop lands while it is held.
        where = "%d %d" % (x, y) if x is not None and y is not None else target.replace('"', "")
        res["r"] = api('act "press %s 6s"' % where)
        res["s"] = time.time() - t0
    th = threading.Thread(target=press)
    th.start()
    time.sleep(2.5)
    control("stop")
    th.join(60)
    r = res.get("r") or {}
    check("a stopped long press comes back early", r.get("code") in ("USER_STOPPED", "CONTROL_CHANGED") and res.get("s", 99) < 5.5,
          "%s after %.1fs" % (r.get("code"), res.get("s", -1)))
    control("resume")
    r = api("act")
    check("the stopped long press tapped nothing", before is None or activity(r) == before, "%s -> %s" % (before, activity(r)))

    # 2.0.0-beta4 (4.6): user takeover midway through a closed-loop drag cancels the finger and returns USER_TAKEOVER.
    scr = r.get("screen") or {}
    sw = int(scr.get("width") or 1080)
    sh = int(scr.get("height") or 2400)
    dx1, dx2, dy = max(20, sw // 4), min(sw - 20, (sw * 3) // 4), max(40, sh // 2)
    drag_res = {}
    def run_drag():
        t0 = time.time()
        drag_res["r"] = api('act "drag %d %d %d %d 2s hold until color:10,10=#010203~0 6s"' % (dx1, dy, dx2, dy))
        drag_res["s"] = time.time() - t0
    dth = threading.Thread(target=run_drag)
    dth.start()
    time.sleep(1.2)
    control("takeover")
    dth.join(60)
    dr = drag_res.get("r") or {}
    check("mid-drag user takeover cancels finger and returns USER_TAKEOVER",
          dr.get("code") == "USER_TAKEOVER" and drag_res.get("s", 99) < 6.0,
          "%s after %.1fs" % (why(dr), drag_res.get("s", -1)))
    control("handback")
    r = api("act")
    check("after mid-drag takeover hand-back the agent can look", r.get("ok") is True, why(r))


def screen_off_state():
    """status.screen_off, wherever the reply carries it."""
    def find(o):
        if isinstance(o, dict):
            if isinstance(o.get("screen_off"), dict):
                return o["screen_off"]
            o = list(o.values())
        for v in o if isinstance(o, list) else []:
            hit = find(v)
            if hit:
                return hit
    return find(api("status")) or {}


def brief(what, s):
    print(what + ":", ", ".join("%s=%s" % (k, s.get(k)) for k in ("phone_screen_off", "display_state", "input", "input_via", "own_power_group", "wakes", "last_wake")),
          "lit=%s" % (s.get("keep_screen_on") or {}).get("woke"), flush=True)


def phone_asleep(name):
    """Between two turns, turn the phone off and wait until the system sleeps; what status says then."""
    api("done")
    shell("input", "keyevent", "KEYCODE_SLEEP")
    # The screen may read OFF as soon as it is paused to save power, and ON while nothing can touch it. What has to be woken
    # is its power group, which sleeps some 10 s after the phone: the system as a whole is asleep only when every group is.
    t0 = time.time()
    asleep = ""
    s = {}
    while time.time() - t0 < 90:
        time.sleep(2)
        asleep = (re.findall(r"^\s*mWakefulness=(\w+)", shell("dumpsys", "power"), re.M) or [""])[0]
        s = screen_off_state()
        # The app hears of it a moment later than the system says so.
        if asleep not in ("", "Awake") and s.get("phone_screen_off"):
            break
    brief("asleep", s)
    check(name + ": the system sleeps between turns", asleep not in ("", "Awake") and s.get("phone_screen_off") is True, "%s after %.0f s" % (asleep, time.time() - t0))
    return s


def open_settings(name):
    """Launch, and look: the app is there, on a picture taken now that shows more than one colour."""
    r = api("launch com.android.settings", timeout=180)
    els = (r.get("screen") or {}).get("elements") or []
    if not check(name + ": launch opens the app", r.get("ok") is True and len(els) > 0, "elements=%d %s, %s" % (len(els), [e.get("text") for e in els][:12], why(r))):
        # What the system did to the app meanwhile: resumed, paused, stopped, and the screen states.
        print("\n".join(l[:200] for l in shell("logcat", "-d", "-b", "events", "-t", "600").splitlines() if re.search(r"wm_|screen_|power_", l))[-6000:], flush=True)
    r = api("look")
    text = str(r.get("text"))
    pic = next(iter(r.get("images") or []), None)
    size = 0
    try:
        url = pic if isinstance(pic, str) else (pic or {}).get("full_url", "")
        req = urllib.request.Request(re.sub(r"^http://[^/]+", "http://127.0.0.1:18766", url), headers={"Authorization": "Bearer " + TOKEN})
        with urllib.request.urlopen(req, timeout=20) as f:
            size = len(f.read())
    except Exception as e:
        print("picture:", repr(e), str(pic)[:200], flush=True)
    # One flat colour (a black screen) of this size is a JPEG of 26.5 KB, a page of Settings 63 KB and more.
    check(name + ": the picture shows it now", r.get("ok") is True and "s old" not in text and size > 40_000, "%d bytes, %s" % (size, text[:160].replace("\n", " | ")))
    s = screen_off_state()
    brief("awake", s)
    return s


def sdk():
    return int(shell("getprop", "ro.build.version.sdk") or 0)


def phone_off_old():
    """Before Android 13 no display has a power group of its own: it draws on while the phone is off, but takes no touches
    (seen on 11), and the system does not say so. That is told; lighting the phone helps where the user allows it."""
    name = "phone off"
    before = phone_asleep(name)
    s = open_settings(name)
    lit = lambda s: (s.get("keep_screen_on") or {}).get("woke", 0)
    check(name + ": the phone stays dark", s.get("display_state") == "ON" and s.get("phone_screen_off") is True and lit(s) == lit(before),
          "%s, lit %s -> %s" % (s.get("display_state"), lit(before), lit(s)))
    page = lambda r: [e.get("text") for e in (r.get("screen") or {}).get("elements") or []]
    r = api("act", timeout=60)
    el = next((e for e in (r.get("screen") or {}).get("elements") or [] if str(e.get("text")).startswith("Connected devices")), {})
    was = page(r)
    touch = 'act "tap %s,%s; wait 2s"' % (el.get("x"), el.get("y"))
    r = api(touch)
    brief("touched", screen_off_state())
    check(name + ": a touch that was lost is not called done", r.get("code") == "INPUT_BLOCKED_SCREEN_OFF" or r.get("ok") is True and page(api("act")) != was, why(r))
    control("screen:wake_when_needed")
    r = api(touch)
    s = screen_off_state()
    brief("touched, phone lit", s)
    now = page(api("act"))
    check(name + ": with the phone lit it arrives", r.get("ok") is True and now and now != was and lit(s) > lit(before), "%s -> %s, lit %s -> %s, %s" % (was[:6], now[:6], lit(before), lit(s), why(r)))
    control("screen:allow_sleep")
    api("release")
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")


def phone_off():
    """#158: open an app with the phone's screen off, after the system went to sleep between two turns."""
    shell("settings", "put", "global", "stay_on_while_plugged_in", "0")
    shell("settings", "put", "system", "screen_off_timeout", "15000")
    if sdk() < 33:
        return phone_off_old()
    lit = lambda s: (s.get("keep_screen_on") or {}).get("woke", 0)
    for name, saving in (("phone off", "on"), ("phone off, no power saving", "off")):
        control("saving:" + saving)
        before = phone_asleep(name)
        s = open_settings(name)
        check(name + ": only the background screen woke", s.get("display_state") == "ON" and s.get("input") != "blocked" and s.get("wakes", 0) > before.get("wakes", 0)
              and s.get("phone_screen_off") is True and lit(s) == lit(before), "wakes %s -> %s, %s" % (before.get("wakes"), s.get("wakes"), s.get("last_wake")))
        shell("input", "keyevent", "KEYCODE_WAKEUP")
        shell("wm", "dismiss-keyguard")
    # A display without a power group of its own, as a stricter system gives it: PUBLIC, OWN_CONTENT_ONLY, SUPPORTS_TOUCH,
    # ROTATES_WITH_CONTENT, DESTROY_CONTENT_ON_REMOVAL and TRUSTED.
    name = "phone off, no own group"
    api("release")
    control("flags:1481")
    control("screen:wake_when_needed")
    r = api("launch com.android.settings", timeout=180)
    check(name + ": the screen has none", screen_off_state().get("own_power_group") is False, why(r))
    before = phone_asleep(name)
    s = open_settings(name)
    # Such a display sleeps with the phone, whether it says so (Android 16) or goes on saying ON and shows black (14, 15).
    check(name + ": the phone is lit for it", s.get("display_state") == "ON" and lit(s) > lit(before),
          "%s, lit %s -> %s" % (before.get("display_state"), lit(before), lit(s)))
    api("done")
    control("screen:allow_sleep")
    control("flags:0")
    control("saving:on")
    api("release")
    shell("input", "keyevent", "KEYCODE_WAKEUP")
    shell("wm", "dismiss-keyguard")


TONE = "com.kilon.avstorture"


def tone(on):
    shell("am", "broadcast", "-W", "--include-stopped-packages", "-n", TONE + "/.PresetReceiver", "--ez", "tone", "true" if on else "false")
    time.sleep(1.5)


def sounds(what):
    """Whether the tone is heard, as `sound list` says and as the system's own list of players has it."""
    r = api("sound list")
    def find(o, key):
        if isinstance(o, dict):
            if key in o:
                return o[key]
            o = list(o.values())
        for v in o if isinstance(o, list) else []:
            hit = find(v, key)
            if hit is not None:
                return hit
    heard = [h.get("package") for h in find(r, "heard") or []]
    silent = {s.get("package"): s.get("by") for s in find(r, "silent") or []}
    uid = re.search(r"uid:(\d+)", shell("cmd", "package", "list", "packages", "-U", TONE))
    players = [l.strip() for l in shell("dumpsys", "audio").splitlines() if "AudioPlaybackConfiguration" in l and "u/pid:%s/" % (uid.group(1) if uid else "-") in l and "state:started" in l]
    print(what + ": heard=%s silent=%s\n  %s" % (heard, silent, "\n  ".join(p[:330] for p in players[:3]) or "no player"), flush=True)
    return TONE in heard, silent.get(TONE), len(players), why(r)


def muting():
    """#154: apps on the background screen are silent, also where the system keeps no PLAY_AUDIO app-op."""
    run("adb", "install", "-r", "-g", str(APK.parent / "torture-debug.apk"), timeout=240)
    # Before Android 13 the list of players does not say whether one is muted, and the shell may not route sound: there
    # the record of the app-op is what can be seen.
    old = sdk() < 33
    for way, by in (("app-op", "app_op"),) if old else (("app-op", "app_op"), ("route", "route")):
        name = "mute by " + way
        shell("setprop", "debug.vscreen.drop_ops", "1" if by == "route" else "0")
        shell("am", "force-stop", TONE)
        tone(True)
        heard, _, n, w = sounds(name + ", before")
        check(name + ": the tone is heard at first", (old or heard) and n > 0, w)
        r = api("launch " + TONE, timeout=180)
        check(name + ": launch", r.get("ok") is True, why(r))
        tone(True)  # launch may have started the app anew
        time.sleep(3)
        heard, how, n, w = sounds(name + ", on the background screen")
        check(name + ": silent on the background screen", not heard and how == by and n > 0, "heard=%s by=%s players=%d %s" % (heard, how, n, w))
        tone(True)
        heard, how, n, w = sounds(name + ", a new player")
        check(name + ": and so is a player it makes later", not heard and how == by and n > 0, "heard=%s by=%s players=%d" % (heard, how, n))
        api("release")
        time.sleep(4)
        tone(True)
        heard, how, n, w = sounds(name + ", released")
        check(name + ": heard again after release", (old or heard) and how is None, "heard=%s by=%s players=%d" % (heard, how, n))
        r = api("sound mute " + TONE)
        time.sleep(1)
        heard, how, n, w = sounds(name + ", muted by hand")
        check(name + ": muted by hand", r.get("ok") is True and not heard and how == by, "heard=%s by=%s %s" % (heard, how, why(r)))
        if by == "route":
            tone(False)
            time.sleep(36)
            # The locks held now; further up the same dump tells of past ones.
            wl = [l.strip() for l in shell("dumpsys", "power").splitlines() if l.strip().startswith("PARTIAL_WAKE_LOCK") and "AudioIn" in l]
            check(name + ": nothing keeps the phone awake while the app is still", not wl, str(wl)[:200])
            tone(True)
            heard, how, n, w = sounds(name + ", playing again")
            check(name + ": still silent when it plays again", not heard and n > 0, "heard=%s by=%s players=%d" % (heard, how, n))
        r = api("sound unmute " + TONE)
        tone(True)
        heard, how, n, w = sounds(name + ", unmuted")
        check(name + ": heard again when unmuted", r.get("ok") is True and (old or heard) and how is None, "heard=%s by=%s %s" % (heard, how, why(r)))
        tone(False)
    shell("setprop", "debug.vscreen.drop_ops", "0")


def over_tls(ip, port, data):
    """One request to the phone's own address, sent by the shell on the phone: the reply, and the pin of the key it showed."""
    p = subprocess.Popen(["adb", "shell", "-T", "nc", ip, port], stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    limit = threading.Timer(30, p.kill)
    limit.start()
    came, goes = ssl.MemoryBIO(), ssl.MemoryBIO()
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
    s = ctx.wrap_bio(came, goes)

    def step(what):
        while True:
            try:
                done, got = True, what()
            except ssl.SSLWantReadError:
                done, got = False, None
            if goes.pending:
                p.stdin.write(goes.read())
                p.stdin.flush()
            if done:
                return got
            more = os.read(p.stdout.fileno(), 65536)
            came.write(more) if more else came.write_eof()

    reply, pin = b"", ""
    try:
        step(s.do_handshake)
        x509 = subprocess.run(["openssl", "x509", "-inform", "DER", "-noout", "-pubkey"], input=s.getpeercert(True), capture_output=True, check=True).stdout
        public = subprocess.run(["openssl", "pkey", "-pubin", "-outform", "DER"], input=x509, capture_output=True, check=True).stdout
        pin = "sha256//" + base64.b64encode(hashlib.sha256(public).digest()).decode()
        step(lambda: s.write(data))
        while True:
            part = step(lambda: s.read(65536))
            if not part:
                break
            reply += part
    except (ssl.SSLError, OSError) as e:
        print("tls: %s" % e, flush=True)
    finally:
        limit.cancel()
        p.kill()
        p.wait()
    return reply.decode("utf-8", "replace"), pin


def lan():
    """Another device in the phone's network: the address is served in TLS only, proves itself, takes signed calls only, and the
    question asked to the whole network is heard. The shell on the phone plays the other device."""
    control("lan:on")
    addr = None
    for _ in range(30):
        nets = re.findall(r'https:(?:\\*/){2}((?:10|172|192)\.[0-9.]+):(\d+)', json.dumps(api("status")))
        if nets:
            addr = nets[0]
            break
        time.sleep(1)
    if not check("local network served", addr is not None, shell("ip", "-o", "-4", "addr")[-600:]):
        return
    ip, port = addr
    kid, secret = TOKEN[4:].split("_", 1) if TOKEN.startswith("avs_") else ("main", TOKEN)
    k = hashlib.sha256(secret.encode()).hexdigest()

    def h(*parts):
        return hashlib.sha256("\n".join(parts).encode()).hexdigest()

    pins = set()

    def get(path, **headers):
        lines = ["GET %s HTTP/1.1" % path, "Host: %s:%s" % (ip, port), "Connection: close"] + ["%s: %s" % (n.replace("_", "-"), v) for n, v in headers.items()]
        reply, pin = over_tls(ip, port, ("\r\n".join(lines) + "\r\n\r\n").encode())
        pins.add(pin)
        return reply

    plain = shell("printf 'GET /v2/ping HTTP/1.1\\r\\nHost: %s:%s\\r\\n\\r\\n' | nc -w 5 %s %s || true" % (ip, port, ip, port), timeout=30)
    check("nothing is said without encryption", "HTTP/" not in plain and "agent-vscreen" not in plain, plain[-200:])
    n = "0123456789abcdef"
    check("the address proves itself", h(k, n, "here", ip, k) in get("/v2/ping?q=%s&n=%s" % (h(k, n, "ask", k), n)))
    check("a stranger learns nothing", "version" not in get("/v2/ping"))
    check("no bare token in a local network", "SIGNATURE_REQUIRED" in get("/v2/ready", Authorization="Bearer " + TOKEN))
    ts = shell("date", "+%s")
    nonce = "abcdef0123456789"
    sign = h(k, ts, nonce, "GET", "/v2/ways", hashlib.sha256(b"").hexdigest(), k)
    ways = get("/v2/ways", X_VScreen_Key=kid, X_VScreen_Time=ts, X_VScreen_Nonce=nonce, X_VScreen_Sign=sign)
    check("the phone names its addresses", "https://%s:%s lan" % (ip, port) in ways, ways[-300:])
    check("the key it shows is the one it names", len(pins) == 1 and min(pins) != "" and min(pins) in ways, str(pins))

    def answered():
        m = re.search(r'answered\\*"\s*:\s*(\d+)', json.dumps(api("status")))
        return int(m.group(1)) if m else -1

    was = answered()
    name = "avs1.%s.%s.%s" % (ts, nonce, h(k, ts, nonce, "find", k))
    said = ""
    for _ in range(5):
        # Android's nc never ends by itself after a datagram.
        said = shell("printf '\\000\\001%s\\000octet\\000' | timeout 2 nc -u 239.255.76.86 18766 2>&1 | tr -cd ' -~'; true" % name, timeout=30)
        if answered() > was:
            break
    finder = re.search(r'finder.{0,200}', json.dumps(api("status")))
    check("a question to the whole network is answered", answered() > was >= 0, "%s -> %s, nc: %s, %s" % (was, answered(), said[-200:], finder and finder.group(0)))
    control("lan:off")


def main():
    global TOKEN
    setup()
    TOKEN = seed()
    with urllib.request.urlopen("http://127.0.0.1:18766/v2/ping", timeout=10) as r:
        check("ping", r.status == 200)
    p0 = pid()
    before = main_display_top()

    st = api("status")
    check("status ok", st.get("ok") is True, st.get("code", ""))

    r = api("launch com.android.settings", timeout=180)
    app = (r.get("screen") or {}).get("app")
    # Element lists come back with every launch/act reply; look is only for pictures.
    els = (r.get("screen") or {}).get("elements") or []
    check("launch builds a screen and opens Settings there", r.get("ok") is True and app == "com.android.settings",
          "%s app=%s" % (r.get("code"), app))
    after = main_display_top()
    check("main screen untouched by launch", after is None or after != "com.android.settings" or before == "com.android.settings",
          "before=%s after=%s" % (before, after))

    check("launch reply lists elements", len(els) > 0, "elements=%d" % len(els))
    if not els:
        print(str(r.get("text"))[:3000], flush=True)
    r = api("look")
    check("look returns a picture", r.get("ok") is True and len(r.get("images") or []) > 0,
          "%s images=%d" % (r.get("code"), len(r.get("images") or [])))

    target = next((e.get("text") for e in els if e.get("tappable") and e.get("text")), None)
    if els and not target:
        print("no tappable text; elements:", [(e.get("text"), e.get("source"), e.get("tappable")) for e in els][:20], flush=True)
        target = next((e.get("text") for e in els if e.get("text")), None)
    if target:
        r = api('act "tap %s; key back"' % target.replace('"', ""))
        check("act tap + back", r.get("ok") is True or r.get("code") in ("NO_CHANGE",), "%s on %r" % (r.get("code"), target))
    else:
        check("act target found", False, "no clickable text in look")

    # A second session must be told the screen is busy, not get a second screen.
    r = api("launch com.android.settings", session="other")
    check("second session told BUSY", r.get("code") == "BUSY", str(r.get("code")))

    if target:
        # launch --keep needs a page that stays put while the test runs. The first tappable text on the Settings home
        # page is often the Google account picture, whose page belongs to Play services; on the emulator Play services
        # restarts itself after a module update a few minutes after boot, the page dies and Settings comes back.
        # Prefer a Settings page of Settings' own.
        own = ("Network", "Connected devices", "Apps", "Notifications", "Battery", "Storage", "Sound", "Display")
        keep_target = next((e.get("text") for e in els if e.get("tappable") and e.get("text")
                            and any(str(e.get("text")).startswith(o) for o in own)), target)
        el = next((e for e in els if e.get("text") == keep_target), {})
        session_and_control(keep_target, el.get("x"), el.get("y"))

    lan()
    r = api("release")
    check("release", r.get("ok") is True, str(r.get("code")))
    r = api("launch com.android.settings", timeout=180)
    phone_off()
    muting()

    st = api("status")
    text = json.dumps(st)
    m = re.search(r'"background_thread_deaths":\s*(\d+)', text)
    check("no background thread died", m is None or m.group(1) == "0", m.group(0) if m else "not in status")
    check("app process survived the run", p0 != "" and pid() == p0, "pid %s -> %s" % (p0, pid()))
    crashes = shell("logcat", "-d", "-b", "crash")
    check("no crash in logcat", APP not in crashes, crashes[-600:])
    if ROOT:
        root_extras()

    print("SUMMARY", "all passed" if not FAILED else "failed: " + ", ".join(FAILED), flush=True)
    sys.exit(1 if FAILED else 0)


if __name__ == "__main__":
    main()
