# de-doom

An Android app that pulls you out of late-night scrolling and gets you up in the morning.
Built for two partners who keep each other accountable (partner features come in Stage 2).

**Current version: Stage 1** — night cutoff, black & white screen, app and website locks,
quick passes, quiet alarm with a 60-step wake check. See [PLAN.md](PLAN.md) for everything planned.

## Install on your phone

1. On the phone, open the [latest release](../../releases/latest) and download the `.apk` file.
2. Open it. Android will ask to allow installing from your browser: allow it, then install.
3. Open **de-doom → Setup tab** and do every step until each one shows ✅.
   - **Lock guard:** if the switch is greyed out, go to *Settings → Apps → de-doom → ⋮ (top right) →
     Allow restricted settings*, then try again.
   - **Samsung:** *Settings → Battery → Background usage limits*: make sure de-doom is **not** in
     *Sleeping apps* or *Deep sleeping apps*.
   - **OnePlus:** *Settings → Apps → de-doom → Battery usage*: turn on *Allow background activity*
     and *Allow auto launch*.
   - Don't **Force stop** de-doom: on some phones that switches the lock guard off.
4. **Black & white** needs one command from a computer, once (USB debugging on, phone connected).
   On OnePlus / Oppo / Realme, first turn on *Developer options → Disable permission monitoring*
   (some newer OnePlus phones don't have this switch, and black & white can't be enabled there yet):

   ```
   adb shell pm grant com.dedoom.app android.permission.WRITE_SECURE_SETTINGS
   ```

5. Use **Settings → Test it** to try the alarm and the night lock straight away.

## Privacy

The lock guard only reads which app is open and the address bar of your browser. Nothing on your
screen is stored or sent anywhere. Stage 1 sends no data off the phone at all.

## Build it yourself

Android Studio, or: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`
