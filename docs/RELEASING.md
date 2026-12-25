# Releasing a de-doom update

For whoever (person or AI assistant) ships the next version. Following these steps updates the app that
is already on the phone, in place, with its data kept. Nothing here needs the signing key.

## Steps

1. Make the change in `app/`. Run the unit tests: `./gradlew :app:testDebugUnitTest`.
2. In `app/build.gradle.kts`, raise `versionCode` by 1 and set a new `versionName` (e.g. 24/"0.2.5" -> 25/"0.2.6").
   The server refuses a `versionCode` that isn't higher than the published one, and staging refuses a
   `versionName` that is already published.
3. Build: `./gradlew assembleRelease` (on Windows set `JAVA_HOME` to Android Studio's `jbr` folder).
   `local.properties` must contain `dedoom.server=https://<server>/dedoom` (ask the owner): it is built
   into the app, and the update check reads it. The release build stops if it is missing.
4. Check: `DRY_RUN=1 STAGE=1 sh tools/publish_apk.sh`. Uploads nothing. It stops if the app's ID isn't
   `com.dedoom.app.spaceqa`: such a build would reach no phone.
5. Stage: `STAGE=1 DEDOOM_SSH=<user@server> sh tools/publish_apk.sh` (needs SSH access to the server with
   sudo). The server checks the APK (package `com.dedoom.app.spaceqa`, the versionCode, not debuggable),
   signs it with the release key into a private staging folder and sends the signed APK back
   (`app/build/outputs/apk/release/de-doom-<version>-signed.apk`) with its SHA-256. Nothing is published.
6. Test that exact file on one phone: `adb install -r <signed apk>` updates the installed app in place
   (same package, same key lineage, data kept). Check `apksigner verify --print-certs` shows the release
   key below, and that the app starts and works.
7. Publish: `PUBLISH_STAGED=<sha256> DEDOOM_SSH=<user@server> sh tools/publish_apk.sh` publishes the staged
   APK and its update list unchanged, only if its SHA-256 matches the tested one. The APK it replaces stays
   downloadable for 24 hours.
8. Phones with auto-update on (the default) download the update and install it by themselves while de-doom
   isn't in use; the update screen covers the app only if Android wants a confirmation or the update has been
   stuck for a week. With auto-update off, the update screen covers the app the next time it is opened, and
   the user taps Update. Confirm on another phone that the update installs.

There is no one-step publish: `tools/publish_apk.sh` without `STAGE=1` or `PUBLISH_STAGED=` only prints
its usage. Publishing reaches every phone at once, mostly without a tap: a build that doesn't start breaks every phone, which is why the file phones get is the file
tested in step 6. The whole procedure follows `app-standard.md` in the repository root.

## Never change (each one makes the phone treat the build as a different app, or refuse it)

- The package: `com.dedoom.app.spaceqa` (`applicationId` + `appIdSuffix` in `app/build.gradle.kts`).
  A different package installs as a second "de-doom" next to the real one.
- Signing: don't add a `signingConfigs` block, a new keystore or a new key. The local build may be signed
  with any key; the server replaces it. Never generate a key "to sign the release".
- The update check in `UpdateCore.kt` / `Updater.kt` and the update list format, unless that is the task.
- Never tell the user to uninstall the app to fix an install problem: that erases its data.

## The key, for reference (no secrets here)

- Release key: `CN=de-doom release, O=de-doom`, alias `de-doom`, RSA 4096, valid until 2059.
  Certificate SHA-256 `3cf190b1a14b8e0f5cc128aea1f67b2268191770247b600ff562ff90b87edb4f`.
- It replaced the old debug key (SHA-256 `81662b87ca9e0d7a781635831f401bd285988c932f4c273e0c79fabf34271941`)
  through Android key rotation: every APK carries the proof (`lineage.bin`), so phones on an older
  debug-signed build move to the release key with their next update.
- Kept on the server only, root-readable, in `/etc/dedoom-signing`; signed by
  `/usr/local/sbin/dedoom-sign-apk` (source: `server/apk-signing/dedoom-sign-apk`). The owner keeps a
  backup copy off the server.
- Check a published APK: `apksigner verify --print-certs de-doom-X.apk` must show the release key's
  SHA-256 above.
