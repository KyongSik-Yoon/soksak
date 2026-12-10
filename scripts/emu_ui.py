#!/usr/bin/env python3
"""Drive the emulator to look at a screen: emu_ui.py <cmd> [args]; chain commands with '--'.

Only ever talks to an emulator (adb -e), never to a phone. A chain stops at the first tap whose
text is not on screen. Screenshots go to $SHOTS (default /tmp/soksak-shots).

shot NAME        screenshot to $SHOTS/NAME.png
texts            visible text / content-desc nodes with bounds
tap TEXT [N]     tap the Nth (default 0) node whose text or desc contains TEXT
tapx TEXT [N]    same, exact match
xy X Y           tap coordinates
long X Y [MS]    long press
back | home      keys
up | down [N]    scroll (swipe) N times
sleep S
"""
import os, re, subprocess, sys, time
import xml.etree.ElementTree as ET

ADB = os.environ.get("ADB") or os.path.expanduser("~/Android/Sdk/platform-tools/adb")
SHOTS = os.environ.get("SHOTS", "/tmp/soksak-shots")
os.makedirs(SHOTS, exist_ok=True)


def adb(*a):
    return subprocess.run([ADB, "-e", *a], capture_output=True)


def dump():
    for _ in range(4):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        x = adb("shell", "cat", "/sdcard/ui.xml").stdout.decode("utf-8", "replace")
        if x.strip().startswith("<?xml"):
            return ET.fromstring(x)
        time.sleep(0.4)
    raise SystemExit("uiautomator dump failed")


def nodes():
    out = []
    for n in dump().iter("node"):
        b = tuple(map(int, re.findall(r"-?\d+", n.get("bounds", ""))))
        if len(b) != 4:
            continue
        label = n.get("text") or n.get("content-desc") or ""
        out.append((label, b, n))
    return out


def find(text, idx, exact):
    hits = [(l, b) for l, b, _ in nodes() if (l == text if exact else text in l)]
    if len(hits) <= idx:
        raise SystemExit(f"no node #{idx} for {text!r} (found {len(hits)})")
    return hits[idx]


def tap(x, y):
    adb("shell", "input", "tap", str(x), str(y))


def run(args):
    c = args[0]
    if c == "shot":
        p = os.path.join(SHOTS, args[1] + ".png")
        with open(p, "wb") as f:
            f.write(adb("exec-out", "screencap", "-p").stdout)
        print("shot", p)
    elif c == "texts":
        for l, b, n in nodes():
            if l.strip():
                flags = ("C" if n.get("clickable") == "true" else "-") + ("S" if n.get("selected") == "true" else "-") + ("K" if n.get("checked") == "true" else "-")
                print(f"{b[0]:4d},{b[1]:4d}-{b[2]:4d},{b[3]:4d} {flags} {l[:140]!r}")
    elif c in ("tap", "tapx"):
        l, b = find(args[1], int(args[2]) if len(args) > 2 else 0, c == "tapx")
        tap((b[0] + b[2]) // 2, (b[1] + b[3]) // 2)
        print("tap", repr(l[:60]), b)
        time.sleep(0.7)
    elif c == "xy":
        tap(args[1], args[2])
        time.sleep(0.6)
    elif c == "long":
        ms = args[3] if len(args) > 3 else "900"
        adb("shell", "input", "swipe", args[1], args[2], args[1], args[2], ms)
        time.sleep(0.5)
    elif c == "back":
        adb("shell", "input", "keyevent", "4")
        time.sleep(0.6)
    elif c == "home":
        adb("shell", "input", "keyevent", "3")
        time.sleep(0.6)
    elif c in ("up", "down"):
        for _ in range(int(args[1]) if len(args) > 1 else 1):
            if c == "down":
                adb("shell", "input", "swipe", "540", "1700", "540", "700", "350")
            else:
                adb("shell", "input", "swipe", "540", "700", "540", "1700", "350")
            time.sleep(0.6)
    elif c == "sleep":
        time.sleep(float(args[1]))
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    chain, cur = [], []
    for a in sys.argv[1:]:
        if a == "--":
            chain.append(cur)
            cur = []
        else:
            cur.append(a)
    if cur:
        chain.append(cur)
    for cmd in chain:
        run(cmd)
