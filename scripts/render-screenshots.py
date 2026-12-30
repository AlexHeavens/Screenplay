#!/usr/bin/env python3
"""Draws the README screenshots on a throwaway emulator: docs/img/shelf.png and docs/img/reader.png.

Boots its own emulator (the test emulator's image draws nothing), installs the debug build, adds sample books holding
public-domain text, photographs two screens and stops the emulator.
Build first: ./gradlew -Pabi=x86_64 assembleDebug. Needs ffmpeg and the SDK package system-images;android-34;google_apis;x86_64.
"""

import contextlib
import json
import os
import re
import subprocess
import tempfile
import time
from collections.abc import Iterator
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ANDROID_HOME = Path(os.environ.get("ANDROID_HOME", Path.home() / "Android/sdk"))
PACKAGE = "com.screenplay"
AVD = "screenplay-shots"
IMAGE = "system-images;android-34;google_apis;x86_64"
PORT = 5590

# Title, author and the opening paragraphs of public-domain books.
BOOKS = [
    ("Pride and Prejudice", "Jane Austen", [
        "Chapter 1",
        "It is a truth universally acknowledged, that a single man in possession of a good fortune, must be in want of a wife.",
        "However little known the feelings or views of such a man may be on his first entering a neighbourhood, "
        "this truth is so well fixed in the minds of the surrounding families, that he is considered as the rightful "
        "property of some one or other of their daughters.",
        "\"My dear Mr. Bennet,\" said his lady to him one day, \"have you heard that Netherfield Park is let at last?\"",
        "Mr. Bennet replied that he had not.",
        "\"But it is,\" returned she; \"for Mrs. Long has just been here, and she told me all about it.\"",
    ]),
    ("On the Origin of Species", "Charles Darwin", ["When we look to the individuals of the same variety."]),
    ("The Principles of Psychology", "William James", ["Psychology is the Science of Mental Life."]),
]


def adb(serial: str, *args: str, stdin: bytes | None = None) -> str:
    command = [str(ANDROID_HOME / "platform-tools/adb"), "-s", serial, *args]
    return subprocess.run(command, input=stdin, check=True, capture_output=True).stdout.decode(errors="replace")


def write(serial: str, path: str, data: bytes) -> None:
    """Writes a file into the app's private storage."""
    adb(serial, "shell", f"run-as {PACKAGE} sh -c 'cat > {path}'", stdin=data)


@contextlib.contextmanager
def emulator() -> Iterator[str]:
    """A freshly wiped emulator that draws to a real surface, stopped on the way out."""
    binary = ANDROID_HOME / "emulator/emulator"
    if AVD not in subprocess.run([str(binary), "-list-avds"], check=True, capture_output=True, text=True).stdout.split():
        subprocess.run([str(ANDROID_HOME / "cmdline-tools/latest/bin/avdmanager"), "create", "avd", "--name", AVD,
                        "--device", "pixel_6", "--package", IMAGE], input=b"no\n", check=True)
    process = subprocess.Popen(
        [str(binary), "-avd", AVD, "-port", str(PORT), "-no-window", "-no-audio", "-no-boot-anim", "-no-snapshot",
         "-wipe-data", "-gpu", "swiftshader_indirect"],
        stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    serial = f"emulator-{PORT}"
    try:
        adb(serial, "wait-for-device")
        while adb(serial, "shell", "getprop", "sys.boot_completed").strip() != "1":
            time.sleep(1)
        yield serial
    finally:
        process.terminate()
        process.wait()


def java_hash(text: str) -> int:
    """String.hashCode, which the app uses to find a highlighted paragraph again."""
    value = 0
    for char in text:
        value = (31 * value + ord(char)) & 0xFFFFFFFF
    return value - (1 << 32) if value >= 1 << 31 else value


def seed(serial: str, audio: bytes) -> None:
    adb(serial, "shell", "pm", "clear", PACKAGE)
    adb(serial, "shell", "pm", "grant", PACKAGE, "android.permission.POST_NOTIFICATIONS")
    for number, (title, author, paragraphs) in enumerate(BOOKS):
        folder = f"files/books/sample{number}"
        adb(serial, "shell", "run-as", PACKAGE, "mkdir", "-p", folder)
        segments = [{"start": i * 7000, "end": (i + 1) * 7000, "text": text} for i, text in enumerate(paragraphs)]
        meta = {"version": 1, "title": title, "author": author, "status": "READY", "duration": len(paragraphs) * 7000,
                "created": len(BOOKS) - number, "chapters": [{"index": 0, "title": paragraphs[0]}]}
        highlights = [{"index": 1, "hash": java_hash(paragraphs[1]), "color": "YELLOW"}] if len(paragraphs) > 1 else []
        for name, content in (("meta", meta), ("transcript", segments), ("notes", []), ("highlights", highlights)):
            write(serial, f"{folder}/{name}.json", json.dumps(content).encode())
        write(serial, f"{folder}/audio.m4a", audio)


def screen(serial: str) -> str:
    adb(serial, "shell", "uiautomator", "dump", "/sdcard/window.xml")
    return adb(serial, "shell", "cat", "/sdcard/window.xml")


def wait_for(serial: str, text: str) -> tuple[int, int]:
    """The centre of the node showing [text], once it is on screen."""
    for _ in range(30):
        found = re.search(rf'text="{re.escape(text)}"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', screen(serial))
        if found:
            left, top, right, bottom = map(int, found.groups())
            return (left + right) // 2, (top + bottom) // 2
        time.sleep(1)
    raise SystemExit(f"not on screen: {text}")


def shoot(serial: str, name: str) -> None:
    time.sleep(2)
    command = [str(ANDROID_HOME / "platform-tools/adb"), "-s", serial, "exec-out", "screencap", "-p"]
    png = subprocess.run(command, check=True, capture_output=True).stdout
    # Half size: enough for a README, a quarter of the bytes.
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", "-", "-vf", "scale=iw/2:-1",
                    str(ROOT / "docs/img" / name)], input=png, check=True)


def main() -> None:
    with tempfile.TemporaryDirectory() as scratch:
        silence = Path(scratch) / "audio.m4a"
        subprocess.run(["ffmpeg", "-loglevel", "error", "-f", "lavfi", "-i", "anullsrc=r=16000:cl=mono",
                        "-t", "42", "-c:a", "aac", str(silence)], check=True)
        audio = silence.read_bytes()
    with emulator() as serial:
        adb(serial, "install", "-r", "-t", str(ROOT / "app/build/outputs/apk/debug/app-debug.apk"))
        seed(serial, audio)
        adb(serial, "shell", "am", "start", "-W", "-n", f"{PACKAGE}/.MainActivity")
        position = wait_for(serial, BOOKS[0][0])
        shoot(serial, "shelf.png")
        adb(serial, "shell", "input", "tap", *map(str, position))
        wait_for(serial, "Mr. Bennet replied that he had not.")
        shoot(serial, "reader.png")


if __name__ == "__main__":
    main()
