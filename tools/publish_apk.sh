#!/bin/sh
# Publishes a built APK on the server, in two steps, so the file phones download is the file that was
# tested. The server re-signs it with the de-doom release key (kept only there, see server/apk-signing/),
# so it doesn't matter which key the build on this computer used. Every installed app checks the update
# list each time it is opened and in the background. With auto-update on (the default) it installs a higher
# versionCode by itself while the app isn't in use; with it off, the update screen covers the app until the
# user installs it. Android installs it over the app that is already there. Standard: app-standard.md. Publishing reaches every phone at once. Files on the server:
#   https://<host>/dedoom/download/de-doom-update.json    the update list the apps read
#   https://<host>/dedoom/download/de-doom-<version>.apk  the APK it lists (the one it replaced stays
#                                                          24 hours, then goes at a later publish)
#   https://<host>/dedoom/download/de-doom.apk            always the newest (the link to share by hand)
#   https://<host>/dedoom/download/de-doom.apk.sha256     checksum of the newest
#
# 1. STAGE=1 sh tools/publish_apk.sh [path/to.apk]   (default: the release build)
#       The server checks the APK (package, versionCode, not debuggable), signs it with the release key
#       into a private staging folder (/var/lib/dedoom-stage, root only), and the signed APK comes back
#       as app/build/outputs/apk/release/de-doom-<version>-signed.apk with its SHA-256. Nothing is
#       published. Install that file on a test phone (adb install -r updates the app in place).
# 2. PUBLISH_STAGED=<sha256> sh tools/publish_apk.sh
#       Publishes the staged APK and its update list exactly as signed, only if its SHA-256 is the one
#       given (the tested file's), and only if its versionCode is higher than the published one.
# DRY_RUN=1 with either: checks and prints what it would do; uploads nothing, changes nothing.
# There is no one-step publish. Raise versionCode in app/build.gradle.kts before each build: the server
# refuses a versionCode that isn't higher than the one already published (phones would never be told).
# SSH host from $DEDOOM_SSH (default oci2); needs sudo there. Caddy route: see README "Download".
set -eu
APK=${1:-app/build/outputs/apk/release/app-release.apk}
HOST=${DEDOOM_SSH:-oci2}

usage() {
    echo "usage: STAGE=1 sh tools/publish_apk.sh [path/to.apk]     sign on the server, download, test on a phone"
    echo "       PUBLISH_STAGED=<sha256> sh tools/publish_apk.sh   publish exactly the tested, staged APK"
    echo "       (DRY_RUN=1 with either checks only.) There is no one-step publish: see docs/RELEASING.md."
    exit 2
}
if [ -n "${STAGE:-}" ] && [ -n "${PUBLISH_STAGED:-}" ]; then usage; fi
if [ -z "${STAGE:-}" ] && [ -z "${PUBLISH_STAGED:-}" ]; then usage; fi

if [ -n "${PUBLISH_STAGED:-}" ]; then
    case "$PUBLISH_STAGED" in *[!0-9a-f]*|'') echo "PUBLISH_STAGED must be the staged APK's sha256"; exit 1 ;; esac
    [ ${#PUBLISH_STAGED} -eq 64 ] || { echo "PUBLISH_STAGED must be a 64-character sha256"; exit 1; }
    if [ -n "${DRY_RUN:-}" ]; then
        echo "would publish the APK staged on $HOST if its sha256 is $PUBLISH_STAGED and its versionCode is higher"
        exit 0
    fi
    ssh "$HOST" sh -s "$PUBLISH_STAGED" <<'EOF'
set -eu
D=/var/www/dedoom
S=/var/lib/dedoom-stage
sudo test -f "$S/meta" || { echo "nothing staged: run STAGE=1 first. Nothing changed."; exit 1; }
set -- "$1" $(sudo cat "$S/meta")   # sha, versionName, versionCode
f="$S/de-doom-$2.apk"
j="$S/de-doom-update.json"
s=$(sudo sha256sum "$f" | cut -d' ' -f1)
[ "$s" = "$1" ] || { echo "staged APK is $s, not the tested $1. Nothing changed."; exit 1; }
sudo grep -q "\"sha256\": \"$1\"" "$j" || { echo "staged update list doesn't name this APK. Nothing changed."; exit 1; }
prev=
if [ -f "$D/de-doom-update.json" ]; then
    old=$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' "$D/de-doom-update.json" | head -1)
    if [ -n "$old" ] && [ "$3" -le "$old" ]; then
        echo "versionCode $3 isn't higher than the published $old. Nothing changed."
        exit 1
    fi
    prev=$(sed -n 's/.*"file": *"\([^"]*\)".*/\1/p' "$D/de-doom-update.json" | head -1)
fi
case "$prev" in de-doom-*.apk) case "$prev" in */*) prev= ;; esac ;; *) prev= ;; esac
sudo install -d -m 755 "$D"
sudo install -m 644 "$f" "$D/de-doom-$2.apk"
sudo install -m 644 "$f" "$D/.de-doom.apk.part"
sudo mv "$D/.de-doom.apk.part" "$D/de-doom.apk"   # the shared link never serves half a file
echo "$s  de-doom.apk" | sudo tee "$D/de-doom.apk.sha256" > /dev/null
# The update list goes last, so phones are only told once the APK it names is in place.
sudo install -m 644 "$j" "$D/.de-doom-update.json.part"
sudo mv "$D/.de-doom-update.json.part" "$D/de-doom-update.json"
# The APK the old list named stays 24 hours (a phone may be downloading it right now): it is marked as
# replaced now, and versioned APKs the new list doesn't name go once they were replaced over 24 hours ago.
if [ -n "$prev" ] && [ "$prev" != "de-doom-$2.apk" ] && [ -f "$D/$prev" ]; then sudo touch "$D/$prev"; fi
sudo find "$D" -maxdepth 1 -type f -name 'de-doom-*.apk' ! -name "de-doom-$2.apk" -mmin +1440 -exec rm -f {} +
sudo rm -rf "$S"
echo "published $2 (versionCode $3, sha256 $s), the staged APK as tested"
EOF
    echo "phones install it by themselves (auto-update) or show the update screen when opened; confirm it on one phone"
    exit 0
fi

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
# The one ID phones have installed: a build with another one would be published and offered to nobody.
[ "$PKG" = com.dedoom.app.spaceqa ] || { echo "package is $PKG, not com.dedoom.app.spaceqa: build without -Pdedoom.appIdSuffix. Nothing staged."; exit 1; }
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
    echo "would stage $PKG $VER (versionCode $VC) on $HOST, signed there with the release key; nothing published"
    exit 0
fi

if [ -n "${STAGE:-}" ]; then
    OUT=$(dirname "$APK")/de-doom-$VER-signed.apk
    scp -q "$WORK/$NAME" "$HOST:/tmp/de-doom-upload.apk"
    STAGED=$(ssh "$HOST" sh -s "$VER" "$VC" "$SUM" "$PKG" <<'EOF'
set -eu
D=/var/www/dedoom
S=/var/lib/dedoom-stage
up=/tmp/de-doom-upload.apk
[ "$(sha256sum "$up" | cut -d' ' -f1)" = "$3" ] || { echo "upload damaged, nothing staged" >&2; rm -f "$up"; exit 1; }
if [ -f "$D/de-doom-update.json" ]; then
    old=$(sed -n 's/.*"versionCode": *\([0-9]*\).*/\1/p' "$D/de-doom-update.json" | head -1)
    if [ -n "$old" ] && [ "$2" -le "$old" ]; then
        echo "versionCode $2 isn't higher than the published $old: raise it in app/build.gradle.kts. Nothing staged." >&2
        rm -f "$up"; exit 1
    fi
fi
if [ -f "$D/de-doom-$1.apk" ]; then
    echo "version $1 is already published: raise versionName in app/build.gradle.kts. Nothing staged." >&2
    rm -f "$up"; exit 1
fi
sudo rm -rf "$S"
sudo install -d -m 700 "$S"
sudo /usr/local/sbin/dedoom-sign-apk "$up" "$S/de-doom-$1.apk" "$S/de-doom-update.json" "$4" "$2" "$1" "de-doom-$1.apk" >&2 \
    || { echo "signing failed, nothing staged" >&2; rm -f "$up"; sudo rm -rf "$S"; exit 1; }
echo "$1 $2" | sudo tee "$S/meta" > /dev/null
rm -f "$up"
sudo install -m 644 -o "$(id -un)" "$S/de-doom-$1.apk" /tmp/de-doom-staged.apk
sha256sum /tmp/de-doom-staged.apk | cut -d' ' -f1
EOF
)
    scp -q "$HOST:/tmp/de-doom-staged.apk" "$OUT"
    ssh "$HOST" rm -f /tmp/de-doom-staged.apk
    [ "$(sha "$OUT")" = "$STAGED" ] || { echo "download of the staged APK is damaged; stage again"; exit 1; }
    echo "staged $VER (versionCode $VC), signed with the release key, not published"
    echo "  signed APK: $OUT"
    echo "  sha256:     $STAGED"
    echo "test it, then: PUBLISH_STAGED=$STAGED DEDOOM_SSH=$HOST sh tools/publish_apk.sh"
    exit 0
fi
