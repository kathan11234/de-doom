#!/bin/sh
# Puts a built APK on the server as the shareable download:
#   https://<host>/dedoom/download/de-doom.apk            always the newest (the link to share)
#   https://<host>/dedoom/download/de-doom-<version>.apk  each upload, newest 5 kept
#   https://<host>/dedoom/download/de-doom.apk.sha256     checksum of the newest
# Usage: sh tools/publish_apk.sh [path/to.apk]   (default: the release build)
# SSH host from $DEDOOM_SSH (default oci2); needs sudo there. Caddy route: see README "Download".
set -eu
APK=${1:-app/build/outputs/apk/release/app-release.apk}
HOST=${DEDOOM_SSH:-oci2}
[ -f "$APK" ] || { echo "no $APK: build it first (./gradlew assembleRelease)"; exit 1; }
BT=$(ls -d "${ANDROID_HOME:-$HOME/Library/Android/sdk}"/build-tools/* | sort -V | tail -1)
VER=$("$BT/aapt2" dump badging "$APK" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
case "$VER" in ''|*[!A-Za-z0-9._-]*) echo "bad versionName: '$VER'"; exit 1 ;; esac
SUM=$(shasum -a 256 "$APK" | cut -d' ' -f1)
[ -n "${DRY_RUN:-}" ] && { echo "would publish $VER sha256 $SUM to $HOST"; exit 0; }

scp -q "$APK" "$HOST:/tmp/de-doom-upload.apk"
ssh "$HOST" sh -s "$VER" "$SUM" <<'EOF'
set -eu
D=/var/www/dedoom
f=/tmp/de-doom-upload.apk
[ "$(sha256sum "$f" | cut -d' ' -f1)" = "$2" ] || { echo "upload damaged, nothing changed"; rm -f "$f"; exit 1; }
sudo install -d -m 755 "$D"
sudo install -m 644 "$f" "$D/de-doom-$1.apk"
sudo install -m 644 "$f" "$D/.de-doom.apk.part"
sudo mv "$D/.de-doom.apk.part" "$D/de-doom.apk"   # the shared link never serves half a file
echo "$2  de-doom.apk" | sudo tee "$D/de-doom.apk.sha256" > /dev/null
rm -f "$f"
ls -1t "$D"/de-doom-*.apk | tail -n +6 | sudo xargs -r rm -f
EOF
echo "published $VER (sha256 $SUM)"
