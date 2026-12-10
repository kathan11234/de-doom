#!/usr/bin/env python3
"""Write de-doom-update.json, the update list the app reads from a GitHub release.

    python tools/update_manifest.py de-doom-update.json path/to/de-doom-today-update.apk [more.apk ...]

Upload the JSON and every listed APK, under the same file names, to the same release. Each APK's
package, versionCode and versionName come from aapt2 and its signing certificate from apksigner
(Android SDK build-tools), so the list can't drift from the files. The app offers an APK only to an
installed app with the same package, a lower versionCode and the same signing certificate, and checks
the download's size and SHA-256 against this list (and against GitHub's own asset digest).
"""
import hashlib
import json
import os
import re
import subprocess
import sys
from pathlib import Path


def build_tools() -> Path:
    sdk = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or \
        str(Path(os.environ.get("LOCALAPPDATA", "")) / "Android" / "Sdk")
    versions = sorted((Path(sdk) / "build-tools").iterdir(), key=lambda p: [int(x) for x in re.findall(r"\d+", p.name)])
    if not versions:
        sys.exit("Android SDK build-tools not found (set ANDROID_HOME)")
    return versions[-1]


def run(tool: Path, *args: str) -> str:
    exe = [str(tool)]
    if tool.suffix == ".bat":
        exe = ["cmd", "/c", str(tool)]
    return subprocess.run(exe + list(args), check=True, capture_output=True, text=True).stdout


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
    signers = re.findall(r"Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})", certs)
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
