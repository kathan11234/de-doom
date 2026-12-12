#!/usr/bin/env python3
"""Write de-doom-update.json, the update list the app reads from <server>/download/.

    python tools/update_manifest.py de-doom-update.json path/to/de-doom-0.2.1.apk [more.apk ...]

tools/publish_apk.sh runs this and uploads the JSON next to the APK (same file name, same folder).
Each APK's package, versionCode and versionName come from aapt2 and its signing certificate from
apksigner (Android SDK build-tools), so the list can't drift from the files. The app offers an APK only
to an installed app with the same package, a lower versionCode and the same signing certificate, and
checks the download's size and SHA-256 against this list.
"""
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path


def build_tools() -> Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or (
        str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk") if os.name == "nt"
        else str(Path.home() / "Library" / "Android" / "sdk"))
    bt = Path(sdk) / "build-tools"
    versions = sorted(bt.iterdir(), key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)]) if bt.is_dir() else []
    if not versions:
        sys.exit("Android SDK build-tools not found (set ANDROID_HOME)")
    return versions[-1]


def java_env() -> dict:
    """apksigner needs Java: when none is set up, use the one that comes with Android Studio."""
    env = dict(os.environ)
    if env.get("JAVA_HOME"):
        return env
    for jbr in (Path(r"C:\Program Files\Android\Android Studio\jbr"),
                Path("/Applications/Android Studio.app/Contents/jbr/Contents/Home")):
        if (jbr / "bin").is_dir():
            env["JAVA_HOME"] = str(jbr)
            env["PATH"] = str(jbr / "bin") + os.pathsep + env.get("PATH", "")
            break
    return env


def run(tool: Path, *args: str) -> str:
    exe = [str(tool)]
    if tool.suffix == ".bat":
        exe = ["cmd", "/c", str(tool)]
    return subprocess.run(exe + list(args), check=True, capture_output=True, text=True, env=java_env()).stdout


def entry(apk: Path, bt: Path) -> dict:
    aapt2 = bt / ("aapt2.exe" if os.name == "nt" else "aapt2")
    apksigner = bt / ("apksigner.bat" if os.name == "nt" else "apksigner")
    badging = run(aapt2, "dump", "badging", str(apk))
    m = re.search(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']*)'", badging)
    if not m:
        sys.exit(f"{apk}: couldn't read package/version")
    if "application-debuggable" in badging:
        sys.exit(f"{apk}: debuggable APKs are not offered as updates")
    certs = run(apksigner, "verify", "--print-certs", str(apk))
    # "Signer #1 certificate SHA-256 digest: …" (older build-tools) or "V2 Signer: certificate SHA-256 digest: …"
    signers = sorted(set(re.findall(r"Signer(?: #\d+|:) certificate SHA-256 digest: ([0-9a-f]{64})", certs)))
    if len(signers) != 1:
        sys.exit(f"{apk}: expected exactly one signer, found {len(signers)}")
    data = apk.read_bytes()
    return {
        "package": m.group(1),
        "versionCode": int(m.group(2)),
        "versionName": m.group(3),
        "file": apk.name,
        "size": len(data),
        "sha256": hashlib.sha256(data).hexdigest(),
        "signer": signers[0],
    }


def main() -> None:
    if len(sys.argv) < 3:
        sys.exit(__doc__)
    out, apks = Path(sys.argv[1]), [Path(a) for a in sys.argv[2:]]
    bt = build_tools()
    entries = [entry(a, bt) for a in apks]
    if len({e["package"] for e in entries}) != len(entries):
        sys.exit("one APK per package")
    out.write_text(json.dumps({"format": 1, "apks": entries}, indent=2) + "\n", encoding="utf-8")
    print(out.read_text(encoding="utf-8"))


if __name__ == "__main__":
    main()
