# Standard: Android release signing and in-app updates

This is the standard for shipping an Android app outside the Play Store, so that installed phones update themselves.
It is already working in a shipped app. Follow it as written for any new Android app.

## 1. Release signing key

1. Each app has its own release signing key (keystore). Create it once, before the first release.
2. Sign every release of the app with that same key, forever. Never create a new key for an existing app.
3. Never ship an APK signed with the debug key. If the build tool signs with the debug key by default, re-sign the APK with the release key before publishing it.
4. Store the key's password in a password manager or the system keychain. Never put it in code, config files or git.
5. Never commit the key file to git.
6. Back up the key file and its password outside the build computer.

Why: Android installs a new version over the old one only when both are signed with the same key. With a different or lost key, every phone must uninstall the app, which deletes its data, and install it again.

## 2. Version number

1. The app has one whole-number build number, built into the app.
2. Raise it by one for every release that phones must install.

## 3. Server

1. The server keeps two things: the newest APK file and its build number.
2. It offers two endpoints that need no login:
   - Version: returns the newest build number and the download link.
   - Download: serves the APK file.
3. No login is needed because a phone must be able to update before it logs in. The APK is useless without an account, so serving it openly is safe.

## 4. App

1. Ask for the "install other apps" permission (request install packages) in the app's manifest.
2. Check the version endpoint every time the app opens or comes back to the front.
3. If the server's build number is higher than the app's own, cover the whole app with an update screen. The user cannot use the app until they update.
4. The update screen has one "Update" button. It downloads the APK inside the app and opens Android's installer.
5. If the in-app download or installer fails, open the download link in the browser instead.
6. If the version check fails (no internet, server down), let the user use the app normally.
7. Show the update screen on Android only. iPhones cannot install APKs.

## 5. Release steps

1. Raise the build number.
2. Build the release APK.
3. Sign it with the app's release key and check the signature.
4. Upload the APK to the server.
5. Set the server's build number to the new number, after the new APK is in place.
6. Open the app on one phone and confirm the update installs.

Publishing reaches every user's phone at once. Get the owner's approval before step 4.

## 6. Watch out

- If the server's number is higher than the build inside the APK it serves, phones show the update screen forever. Always build after raising the number, and upload the APK and the number together.
- On the first update, each phone asks once to allow "install unknown apps" for this app. Tell users to allow it.
- Android refuses an update with a lower version code than the installed app. Never go backwards.
