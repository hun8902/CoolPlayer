#!/usr/bin/env python3
"""Run on synthetic files only. Pass a built .app to require its bundled FFmpeg tools."""
from pathlib import Path
import os, shutil, subprocess, sys, tempfile

project = Path(__file__).resolve().parents[1]
xcode = Path("/Applications/Xcode.app/Contents/Developer")
if xcode.is_dir():
    os.environ.setdefault("DEVELOPER_DIR", str(xcode))
    os.environ.pop("SDKROOT", None)
    os.environ["SDKROOT"] = subprocess.check_output(["xcrun", "--sdk", "macosx", "--show-sdk-path"], text=True).strip()
resources = Path(sys.argv[1]).resolve() / "Contents/Resources" if len(sys.argv) > 1 else None
with tempfile.TemporaryDirectory(prefix="coolplayer-tests-") as scratch:
    root = Path(scratch)
    for name in ("ffmpeg", "ffprobe"):
        binary = resources / name if resources else Path(shutil.which(name) or "/opt/homebrew/bin/" + name)
        if not binary.is_file():
            raise FileNotFoundError(binary)
        (root / name).symlink_to(binary)
    for name, source, duration in [
        ("audio-tests/verification.flac", "sine=frequency=220:sample_rate=96000", 2),
        ("demo/Blue-Hour.flac", "anullsrc=r=48000:cl=stereo", 60),
        ("demo/Short.flac", "anullsrc=r=44100:cl=stereo", 0.45),
    ]:
        target = root / name
        target.parent.mkdir(parents=True, exist_ok=True)
        subprocess.run([root/"ffmpeg", "-v", "error", "-f", "lavfi", "-i", source, "-t", str(duration), "-c:a", "flac", "-sample_fmt", "s32", target], check=True)
    movie = root / "QA - Concert.mp4"
    clip = project / "Tests/Fixtures/Chapters.mp4"
    shutil.copyfile(clip,root/"Signal.mp4")
    subprocess.run([root/"ffmpeg","-v","error","-i",clip,"-f","lavfi","-i","anullsrc=r=48000:cl=stereo","-t","12","-map","0:v:0","-map","1:a:0","-map_metadata","-1","-c:v","copy","-c:a","aac",movie],check=True)
    subprocess.run([root/"ffmpeg","-v","error","-f","lavfi","-i","sine=f=660:r=48000","-af","volume=enable='between(t,1,3)':volume=0","-t","5","-c:a","flac",root/"Gap.flac"],check=True)
    executable = root / "Checks"
    swift = sorted((project/"Sources/CoolPlayerApp").glob("*.swift")) + sorted((project/"Tests").glob("*.swift"))
    subprocess.run(["swiftc", "-D", "COOLPLAYER_TEST", "-parse-as-library", "-module-cache-path",
                    os.environ.get("COOLPLAYER_TEST_CACHE", str(root/"cache")), *swift, "-o", executable], check=True)
    subprocess.run([executable, root], check=True, timeout=150)
