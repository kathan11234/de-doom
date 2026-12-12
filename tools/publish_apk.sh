#!/bin/sh
# Publishes a built APK on the server. The server re-signs it with the de-doom release key (kept only
# there, see server/apk-signing/), so it doesn't matter which key the build on this computer used.
# Every installed app checks the update list each time it is opened (and in the background, with a
# notification). A higher versionCode covers the app with the update screen until the user installs it,
# and Android installs it over the app that is already there. Standard: app-standard.md.
# Publishing reaches every phone at once. Files on the server:
#   https://<host>/dedoom/download/de-doom-update.json    the update list the apps read
#   https://<host>/dedoom/download/de-doom-<version>.apk  the APK it lists (only the newest is kept)
#   https://<host>/dedoom/download/de-doom.apk            always the newest (the link to share by hand)
#   https://<host>/dedoom/download/de-doom.apk.sha256     checksum of the newest
# Usage: sh tools/publish_apk.sh [path/to.apk]   (default: the release build)
#   DRY_RUN=1 sh tools/publish_apk.sh   checks the APK and prints the update list, uploads nothing.
# Raise versionCode in app/build.gradle.kts before each build: the server refuses a versionCode that
# isn't higher than the one already published (phones would never be told about it).
# SSH host from $DEDOOM_SSH (default oci2); needs sudo there. Caddy route: see README "Download".
set -eu
APK=${1:-app/build/outputs/apk/release/app-release.apk}
HOST=${DEDOOM_SSH:-oci2}
[ -f "$APK" ] || { echo "no $APK: build it first (./gradlew assembleRelease)"; exit 1; }

if [ -n "${ANDROID_HOME:-}" ]; then SDK=$ANDROID_HOME
elif [ -n "${LOCALAPPDATA:-}" ]; then SDK=$(cygpath -u "$LOCALAPPDATA" 2>/dev/null || echo "$LOCALAPPDATA")/Android/Sdk
else SDK=$HOME/Library/Android/sdk; fi
BT=$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)
[ -n "$BT" ] || { echo "Android build-tools not found: set ANDROID_HOME"; exit 1; }
BADGING=$("$BT/aapt2" dump badging "$APK")
VER=$(echo "$BADGING" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p" | head -1)
VC=$(echo "$BADGING" | sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" | head -1)
PKG=$(echo "$BADGING" | sed -n "s/^package: name='\([^']*\)'.*/\1/p" | head -1)
case "$PKG" in ''|*[!A-Za-z0-9._]*) echo "bad package: '$PKG'"; exit 1 ;; esac
case "$VER" in ''|*[!A-Za-z0-9._-]*) echo "bad versionName: '$VER'"; exit 1 ;; esac
case "$VC" in ''|*[!0-9]*) echo "bad versionCode: '$VC'"; exit 1 ;; esac

if command -v python3 >/dev/null 2>&1 && python3 -c '' 2>/dev/null; then PY=python3; else PY=python; fi
if command -v sha256sum >/dev/null 2>&1; then sha() { sha256sum "$1" | cut -d' ' -f1; }
else sha() { shasum -a 256 "$1" | cut -d' ' -f1; }; fi

# The update list names the versioned file, so it never points at a file that changes later. This local
# list only checks the build (not debuggable, one signer); the server writes the real one after signing.
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT
NAME=de-doom-$VER.apk
cp "$APK" "$WORK/$NAME"
"$PY" "$(dirname "$0")/update_manifest.py" "$WORK/de-doom-update.json" "$WORK/$NAME" > /dev/null
SUM=$(sha "$WORK/$NAME")
if [ -n "${DRY_RUN:-}" ]; then
    cat "$WORK/de-doom-update.json"
    echo "would publish $PKG $VER (versionCode $VC) to $HOST, signed there with the release key"
    exit 0
fi

scp -q "$WORK/$NAME" "$HOST:/tmp/de-doom-upload.apk"
ssh "$HOST" sh -s "$VER" "$VC" "$SUM" "$PKG" <<'EOF'
set -eu
D=/var/www/dedoom
up=/tmp/de-doom-upload.apk
f=/tmp/de-doom-signed.apk
j=/tmp/de-doom-update.json
cleanup() { sudo rm -f "$up" "$f" "$j"; }
[ "$(sha256sum "$up" | cut -d' ' -f1)" = "$3" ] || { echo "upload damaged, nothing changed"; cleanup; exit 1; }
if [ -f "$D/de-doom-update.json" ]; then
    old=$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' "$D/de-doom-update.json" | head -1)
    if [ -n "$old" ] && [ "$2" -le "$old" ]; then
        echo "versionCode $2 isn't higher than the published $old: raise it in app/build.gradle.kts. Nothing changed."
        cleanup; exit 1
    fi
fi
sudo /usr/local/sbin/dedoom-sign-apk "$up" "$f" "$j" "$4" "$2" "$1" "de-doom-$1.apk" || { echo "signing failed, nothing changed"; cleanup; exit 1; }
s=$(sha256sum "$f" | cut -d' ' -f1)
sudo install -d -m 755 "$D"
sudo install -m 644 "$f" "$D/de-doom-$1.apk"
sudo install -m 644 "$f" "$D/.de-doom.apk.part"
sudo mv "$D/.de-doom.apk.part" "$D/de-doom.apk"   # the shared link never serves half a file
echo "$s  de-doom.apk" | sudo tee "$D/de-doom.apk.sha256" > /dev/null
# The update list goes last, so phones are only told once the APK it names is in place.
sudo install -m 644 "$j" "$D/.de-doom-update.json.part"
sudo mv "$D/.de-doom-update.json.part" "$D/de-doom-update.json"
cleanup
# The server keeps only the newest APK (app-standard.md, section 3): older versioned files go, once
# the update list no longer names them.
for old in "$D"/de-doom-*.apk; do [ "$old" = "$D/de-doom-$1.apk" ] || sudo rm -f "$old"; done
echo "published $1 (versionCode $2, sha256 $s), signed with the release key"
EOF
echo "phones show the update screen the next time the app is opened; confirm the update installs on one phone"
