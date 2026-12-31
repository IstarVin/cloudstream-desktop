#!/usr/bin/env python3
"""Records which code of the Android app a start and a walk through its screens run, for the APK's baseline profile.

Android compiles what the profile lists ahead, instead of interpreting it until it has watched the app for some days. For
an APK that doesn't come from a store that happens the next time the device is idle and charging after the first start. The
result is android/src/main/baseline-prof.txt, which the Android Gradle plugin puts in every release build. Run this again
after larger changes to the app; an old profile does no harm, it only helps less.

    python3 scripts/baseline_profile.py emulator-5554 [emulator-5556 ...]

Each emulator has to run Android 14 or newer. Give a phone and a TV one: they run different code, and the profile has what
either ran. The release app on them is REMOVED with its data, so physical devices are refused. The app talks to a small
made-up server in this script. ffmpeg makes the video.
"""

from __future__ import annotations

import argparse
import http.server
import json
import re
import struct
import subprocess
import sys
import tempfile
import threading
import time
import xml.etree.ElementTree as ET
import zlib
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

ROOT = Path(__file__).resolve().parent.parent
OUTPUT = ROOT / "android/src/main/baseline-prof.txt"
APK = ROOT / "android/build/outputs/apk/release/android-release.apk"
PACKAGE = "com.istarvin.cloudstream"
ACTIVITY = f"{PACKAGE}/.ui.MainActivity"
SOURCE = "Alpha"
FILM = "Film"

HEADER = """\
# What the app runs at its start and on its main screens, for Android to compile ahead.
# Made by scripts/baseline_profile.py; don't edit it by hand.
"""


# ---- the made-up server ------------------------------------------------------------------------------------------------


def png(width: int, height: int, seed: int) -> bytes:
    """A picture with some colour in it."""
    rows = bytearray()
    for y in range(height):
        rows.append(0)
        shade = 60 + 120 * y // height
        left = bytes(((40 * seed) % 200 + 40, shade, 200 - shade))
        right = bytes((shade, (70 * seed) % 200 + 30, 120))
        rows += left * (width // 2) + right * (width - width // 2)

    def chunk(kind: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))

    head = struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", head) + chunk(b"IDAT", zlib.compress(bytes(rows))) + chunk(b"IEND", b"")


def item(n: int) -> dict:
    return {"provider": SOURCE, "name": f"{FILM} {n}", "url": f"t{n}", "type": "TvSeries", "poster": f"/pic/p{n}.png", "quality": "HD", "year": 2000 + n % 25, "score": 7.5}


def details(url: str) -> dict:
    n = int(url[1:])
    episodes = [
        {
            "data": f"{url}-{season}-{e}", "name": f"Part {e}", "season": season, "episode": e, "poster": f"/pic/b{e}.png",
            "description": "Something happens, and then something else does. " * 3, "date": 1700000000000 + e * 604800000, "runtime": 42,
            "progress": {"position": 300.0, "duration": 2500.0, "watched": e < 3, "updated": 1} if season == 1 and e < 5 else None,
        }
        for season in (1, 2) for e in range(1, 13)
    ]
    return {
        "provider": SOURCE, "url": url, "name": f"{FILM} {n}", "type": "TvSeries", "kind": "series", "poster": f"/pic/p{n}.png",
        "background": f"/pic/b{n}.png", "logo": None, "plot": "A long story about people who want something and what stands in their way. " * 6,
        "year": 2020, "tags": ["Drama", "Mystery", "Comedy"], "score": 8.1, "duration": 42, "contentRating": "PG-13", "showStatus": "Ongoing",
        "actors": [{"name": f"Actor {i}", "image": f"/pic/p{i}.png", "role": f"Role {i}"} for i in range(1, 9)], "trailers": [],
        "recommendations": [item(i) for i in range(20, 30)],
        "seasons": [{"season": s, "name": None, "displaySeason": s} for s in (1, 2)], "episodes": episodes, "movieData": None, "nsfw": False,
    }


def answer(path: str, query: dict[str, str]) -> object | None:
    """What the server says to a GET, or None for what it doesn't have."""
    if path == "/api/auth/status":
        return {"authed": True, "loopback": False, "mode": "local", "passwordSet": True}
    if path == "/api/status":
        return {"building": False, "plugins": 1, "loaded": 1, "providers": 1, "mpvRunning": False, "authed": True, "loopback": False, "downloads": {"enabled": True, "builtIn": True}}
    if path == "/api/providers":
        return [{"name": SOURCE, "plugin": SOURCE, "mainUrl": "https://alpha.test", "lang": "en", "types": ["TvSeries", "Movie"], "nsfw": False, "hasMainPage": True, "iconUrl": None}]
    if path == f"/api/providers/{SOURCE}/home":
        return [{"index": i, "name": f"Shelf {i}", "horizontal": i % 3 == 2} for i in range(8)]
    if match := re.fullmatch(f"/api/providers/{SOURCE}/home/(\\d+)", path):
        first = int(match[1]) * 12 + 1
        return {"rows": [{"name": f"Shelf {match[1]}", "horizontal": int(match[1]) % 3 == 2, "items": [item(n) for n in range(first, first + 12)]}], "hasNext": False}
    if path == "/api/load":
        return details(query["url"])
    if path in ("/api/continue", "/api/history", "/api/bookmarks"):
        return [
            {
                "provider": SOURCE, "url": f"t{n}", "title": f"{FILM} {n}", "poster": f"/pic/p{n}.png", "background": f"/pic/b{n}.png", "type": "TvSeries",
                "episodeData": f"t{n}-1-3", "episodeLabel": "S1 E3", "position": 600.0, "duration": 2500.0, "updated": 1, "lastWatched": 1700000000000,
                "list": "watching", "added": 1,
            }
            for n in range(40, 46)
        ]
    if path == "/api/stream":
        return {"url": "/video.mp4", "type": "VIDEO", "proxied": True}
    if path == "/api/resume":
        return {"position": None}
    if path in ("/api/plugins", "/api/auth/device/pending", "/api/cast/devices", "/api/skips", "/api/downloads"):
        return []
    if path == "/api/plugins/source":
        return {"mode": "repo", "devPath": "", "devAvailable": False, "repoUrls": []}
    if path == "/api/settings":
        return {}
    if path == "/api/browser":
        return {"running": False, "mode": None, "configuredMode": "headless", "executable": None, "userAgent": None, "error": None, "checks": []}
    return None


def events(path: str, query: dict[str, str]) -> list[tuple[str, object]] | None:
    if path == "/api/links":
        link = {"id": "one", "source": SOURCE, "name": "Alpha 1080p", "quality": 1080, "qualityLabel": "1080p", "type": "VIDEO", "drm": False, "playable": True, "proxied": True, "host": "alpha.test"}
        lower = link | {"id": "two", "name": "Alpha 720p", "quality": 720, "qualityLabel": "720p", "order": 1}
        return [("link", link), ("link", lower), ("subtitle", {"id": "en", "lang": "English", "url": "/sub", "format": "vtt"}), ("done", {})]
    if path == "/api/search":
        return [("results", {"provider": SOURCE, "items": [item(n) for n in range(1, 31)]}), ("done", {})]
    return None


SUBTITLES = "WEBVTT\n\n" + "\n".join(f"00:00:{s:02}.000 --> 00:00:{s + 1:02}.500\nLine {s}\n" for s in range(0, 58, 2))


class Server(http.server.ThreadingHTTPServer):
    daemon_threads = True

    def __init__(self, video: bytes):
        self.video = video
        self.pictures: dict[str, bytes] = {}
        self.unknown: set[str] = set()
        super().__init__(("127.0.0.1", 0), Handler)


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server: Server

    def log_message(self, *args) -> None:
        pass

    def reply(self, body: bytes, kind: str = "application/json", status: int = 200, **headers: str) -> None:
        self.send_response(status)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(body)))
        for name, value in headers.items():
            self.send_header(name.replace("_", "-"), value)
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        url = urlsplit(self.path)
        query = {k: v[0] for k, v in parse_qs(url.query).items()}
        if url.path.startswith("/pic/"):
            return self.reply(self.picture(url.path), "image/png")
        if url.path == "/video.mp4":
            return self.piece(self.server.video)
        if url.path == "/api/subtitle":
            return self.reply(SUBTITLES.encode(), "text/vtt")
        if url.path == "/api/downloads/events":
            return self.stay()
        if (sent := events(url.path, query)) is not None:
            return self.reply("".join(f"event: {kind}\ndata: {json.dumps(data)}\n\n" for kind, data in sent).encode(), "text/event-stream")
        body = answer(url.path, query)
        if body is None:
            self.server.unknown.add(url.path)
            return self.reply(b"{}", status=404)
        self.reply(json.dumps(body).encode())

    def stay(self) -> None:
        """An event stream that says there are no downloads, and then stays open."""
        self.close_connection = True
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Connection", "close")
        self.end_headers()
        try:
            self.wfile.write(b"event: downloads\ndata: []\n\n")
            while True:
                time.sleep(5)
                self.wfile.write(b"event: ping\ndata: {}\n\n")
        except OSError:
            pass  # The app has gone.

    def do_POST(self) -> None:
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        path = urlsplit(self.path).path
        self.reply(json.dumps({"status": "approved", "token": "profile"} if path == "/api/auth/claim" else {}).encode())

    do_PUT = do_DELETE = do_POST

    def picture(self, path: str) -> bytes:
        if path not in self.server.pictures:
            seed = int(re.sub(r"\D", "", path) or 1)
            self.server.pictures[path] = png(1280, 720, seed) if path.startswith("/pic/b") else png(342, 507, seed)
        return self.server.pictures[path]

    def piece(self, data: bytes) -> None:
        match = re.fullmatch(r"bytes=(\d+)-(\d*)", self.headers.get("Range", ""))
        if not match:
            return self.reply(data, "video/mp4", Accept_Ranges="bytes")
        start, end = int(match[1]), min(int(match[2] or len(data) - 1), len(data) - 1)
        self.reply(data[start:end + 1], "video/mp4", 206, Accept_Ranges="bytes", Content_Range=f"bytes {start}-{end}/{len(data)}")


def make_video() -> bytes:
    with tempfile.TemporaryDirectory() as folder:
        file = Path(folder) / "video.mp4"
        subprocess.run(
            ["ffmpeg", "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=640x360:rate=24:duration=60", "-f", "lavfi", "-i", "sine=duration=60",
             "-c:v", "libx264", "-profile:v", "baseline", "-pix_fmt", "yuv420p", "-preset", "ultrafast", "-c:a", "aac", "-movflags", "+faststart", str(file)],
            check=True,
        )
        return file.read_bytes()


# ---- the emulator ------------------------------------------------------------------------------------------------------


class Device:
    def __init__(self, serial: str):
        self.serial = serial
        if not serial.startswith("emulator-") or self.shell("getprop ro.boot.qemu") != "1":
            sys.exit(f"{serial} is no emulator: the app and its data would be removed from it")
        if int(self.shell("getprop ro.build.version.sdk")) < 34:
            sys.exit(f"{serial} runs an Android before 14, which can't write its profiles as text")
        self.tv = self.shell("pm has-feature android.software.leanback") == "true"

    def adb(self, *args: str) -> str:
        done = subprocess.run(["adb", "-s", self.serial, *args], capture_output=True, text=True, timeout=120)
        if done.returncode != 0:
            sys.exit(f"adb {' '.join(args)}: {done.stderr or done.stdout}")
        return done.stdout.strip()

    def shell(self, command: str) -> str:
        return subprocess.run(["adb", "-s", self.serial, "shell", command], capture_output=True, text=True, timeout=120).stdout.strip()

    def key(self, *names: str, pause: float = 0.35) -> None:
        for name in names:
            self.shell(f"input keyevent KEYCODE_{name}")
            time.sleep(pause)

    def nodes(self) -> list[ET.Element]:
        """What is on the screen; nothing if it didn't hold still for long enough."""
        self.shell("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml")
        text = self.shell("cat /data/local/tmp/ui.xml")
        return list(ET.fromstring(text).iter("node")) if text.startswith("<?xml") else []

    def screen(self) -> list[tuple[str, tuple[int, int]]]:
        """The words on the screen and the middle of each."""
        found = []
        for node in self.nodes():
            x1, y1, x2, y2 = map(int, re.findall(r"-?\d+", node.get("bounds", "")))
            found += [(words, ((x1 + x2) // 2, (y1 + y2) // 2)) for words in (node.get("text"), node.get("content-desc")) if words]
        return found

    def find(self, pattern: str, seconds: float = 20) -> tuple[int, int]:
        until = time.monotonic() + seconds
        seen: list = []
        while time.monotonic() < until:
            seen = self.screen() or seen
            for words, middle in seen:
                if re.fullmatch(pattern, words):
                    return middle
            time.sleep(0.3)
        sys.exit(f"{self.serial}: no \"{pattern}\" on the screen, only {[words for words, _ in seen]}")

    def steer(self, key: str, pattern: str, most: int = 10) -> None:
        """Presses [key] on the remote until what has the focus says [pattern]."""
        seen = []
        for _ in range(most + 1):
            for node in self.nodes():
                if node.get("focused") == "true":
                    words = [w for part in node.iter("node") for w in (part.get("text"), part.get("content-desc")) if w]
                    if any(re.fullmatch(pattern, w) for w in words):
                        return
                    seen.append(words)
            self.key(key)
        sys.exit(f"{self.serial}: {key} doesn't lead to \"{pattern}\", only to {seen}")

    def tap(self, pattern: str) -> None:
        x, y = self.find(pattern)
        self.shell(f"input tap {x} {y}")
        time.sleep(1)

    def scroll(self, times: int, down: bool = True) -> None:
        width, height = map(int, re.findall(r"\d+", self.shell("wm size").splitlines()[-1])[-2:])
        a, b = height * 7 // 10, height * 3 // 10
        for _ in range(times):
            self.shell(f"input swipe {width // 2} {a if down else b} {width // 2} {b if down else a} 200")
            time.sleep(0.6)

    # -- the app --

    def install(self, apk: Path) -> None:
        self.shell(f"pm uninstall {PACKAGE}")
        self.adb("install", str(apk))
        self.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS")
        # Not the profile already in the APK: what is recorded would then hold all of the last one as well.
        self.profile_installer("SKIP_FILE", "-e EXTRA_SKIP_FILE_OPERATION WRITE_SKIP_FILE")

    def start(self) -> None:
        self.shell(f"am force-stop {PACKAGE}; am start -W -n {ACTIVITY}")

    def save(self) -> None:
        """Has the app write down what it has run so far."""
        self.profile_installer("SAVE_PROFILE")
        time.sleep(1.5)

    def profile_installer(self, action: str, extra: str = "") -> None:
        """Asks AndroidX's ProfileInstaller, which is in the app, for something. It answers with a number above 0."""
        # The flag reaches an app that hasn't been started yet, too.
        out = self.shell(f"am broadcast -f 0x20 -a androidx.profileinstaller.action.{action} {extra} {PACKAGE}/androidx.profileinstaller.ProfileInstallReceiver")
        if not re.search(r"result=[1-9]", out):
            sys.exit(f"{self.serial}: {action} failed: {out}")

    def forget_profile(self) -> None:
        """Leaves signing in out of it."""
        self.shell(f"am force-stop {PACKAGE}; cmd package compile --reset {PACKAGE}")

    def sign_in(self, port: int) -> None:
        self.adb("reverse", f"tcp:{port}", f"tcp:{port}")
        self.start()
        self.tap("Server address")
        if self.tv:
            # On a TV the first press only takes the field, the second types in it.
            self.key("DPAD_CENTER", pause=1)
        self.shell(f"input text 'http://127.0.0.1:{port}/#claim={'a' * 64}'")
        self.key("ENTER", pause=1)
        self.tap("Sign in|Continue")
        self.find(f"Source: {SOURCE}.*")

    def walk(self) -> None:
        """A start, and each main screen the way people use it."""
        self.start()
        self.find(f"Source: {SOURCE}.*")
        time.sleep(3)
        self.walk_tv() if self.tv else self.walk_phone()
        self.save()

    def walk_phone(self) -> None:
        self.scroll(4)
        self.scroll(5, down=False)
        self.tap(f"{FILM} 1")
        self.find("Drama .*")
        self.scroll(3)
        self.scroll(4, down=False)
        self.play(lambda: self.tap("(Play|Resume|Continue).*"))
        self.key("BACK", pause=1.5)
        for tab in ("Search", "Library", "Downloads", "Settings"):
            self.tap(f"{tab}")
            time.sleep(1.5)
            if tab == "Search":
                self.shell("input text film")
                self.key("ENTER", pause=2)
                self.scroll(2)
            elif tab == "Settings":
                self.scroll(1)
        self.tap("Home")

    def walk_tv(self) -> None:
        self.key("DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT")
        self.steer("DPAD_UP", f"Source: {SOURCE}.*")
        # Through the featured titles, and into one.
        self.key("DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", pause=1)
        self.find("Drama .*")
        self.steer("DPAD_DOWN", "(Play|Resume|Continue).*")
        self.play(lambda: self.key("DPAD_CENTER"))
        self.key("DPAD_DOWN", "DPAD_DOWN", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_DOWN", "DPAD_DOWN")
        self.key("BACK", pause=1.5)
        self.find(f"Source: {SOURCE}.*")
        for tab in ("Search", "Library", "Downloads", "Settings"):
            # Back leads to the rail, on the tab that is open.
            self.key("BACK", pause=0.8)
            self.steer("DPAD_DOWN", tab)
            self.key("DPAD_CENTER", pause=2)
            self.key("DPAD_RIGHT", "DPAD_DOWN", "DPAD_DOWN")

    def play(self, press) -> None:
        press()
        until = time.monotonic() + 25
        while "state=PLAYING" not in self.shell("dumpsys media_session").replace("state=3", "state=PLAYING"):
            if time.monotonic() > until:
                sys.exit(f"{self.serial}: the video doesn't play")
            time.sleep(0.5)
        time.sleep(5)
        # The controls, a pause, a jump.
        if self.tv:
            self.key("DPAD_CENTER", "DPAD_RIGHT", "DPAD_RIGHT", "DPAD_CENTER", pause=1)
        else:
            width, height = map(int, re.findall(r"\d+", self.shell("dumpsys window displays | grep -m1 -o 'cur=[0-9x]*'"))[:2])
            for x in (width // 2, width // 2):
                self.shell(f"input tap {x} {height // 2}")
                time.sleep(1)
        time.sleep(1)
        self.key("BACK", pause=1)
        if "PlayerActivity" in self.shell("dumpsys activity activities | grep -m1 ResumedActivity"):
            self.key("BACK", pause=1)

    def profile(self) -> set[str]:
        self.shell(f"am force-stop {PACKAGE}")
        out = self.shell(f"cmd package dump-profiles --dump-classes-and-methods {PACKAGE}")
        text = self.shell(f"cat /data/misc/profman/{PACKAGE}-primary.prof.txt")
        lines = {line for line in text.splitlines() if re.match(r"[HSP]*L", line)}
        if not any("com/istarvin" in line for line in lines):
            sys.exit(f"{self.serial} has recorded nothing: {out}")
        return lines


# The app's own packages.
OWN = ("Lcom/istarvin/", "Ldesktop/")


def merged(profiles: list[set[str]]) -> list[str]:
    """One rule for each class and method: hot (H), at the start (S) or after it (P) if it was so on any device."""
    flags: dict[str, set[str]] = {}
    for line in set().union(*profiles):
        match = re.fullmatch(r"([HSP]*)(L.*)", line)
        if match:
            flags.setdefault(match[2], set()).update(match[1])
    for name, marks in list(flags.items()):
        if "->" not in name or "H" in marks:
            continue
        # Android compiles only what is hot. What a screen runs once as it opens isn't, and yet is what it opens slowly by.
        if name.startswith(OWN):
            marks.add("H")
        else:
            del flags[name]
    return ["".join(f for f in "HSP" if f in flags[name]) + name for name in sorted(flags)]


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("serials", nargs="+", metavar="emulator")
    parser.add_argument("--rounds", type=int, default=2, help="walks on each emulator (2)")
    parser.add_argument("--output", type=Path, default=OUTPUT)
    args = parser.parse_args()
    devices = [Device(serial) for serial in args.serials]
    # A version above any published one, or the app would offer an update in the middle of the walk.
    subprocess.run([str(ROOT / "gradlew"), "-q", ":android:assembleRelease", "-PandroidVersionName=999.0.0"], cwd=ROOT, check=True)
    server = Server(make_video())
    threading.Thread(target=server.serve_forever, daemon=True).start()

    def record(device: Device) -> set[str]:
        name = f"{device.serial} ({'TV' if device.tv else 'phone'})"
        device.install(APK)
        device.sign_in(server.server_port)
        device.forget_profile()
        for n in range(args.rounds):
            device.walk()
            print(f"{name}: walk {n + 1} of {args.rounds}", flush=True)
        rules = device.profile()
        device.shell(f"pm uninstall {PACKAGE}")
        return rules

    with ThreadPoolExecutor(len(devices)) as pool:
        profiles = list(pool.map(record, devices))
    if server.unknown:
        print("asked for, not answered:", ", ".join(sorted(server.unknown)))
    rules = merged(profiles)
    args.output.write_text(HEADER + "\n".join(rules) + "\n")
    print(f"{len(rules)} rules in {args.output}")


if __name__ == "__main__":
    main()
