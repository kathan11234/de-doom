# de-doom

An Android app that pulls you out of late-night scrolling and gets you up in the morning.
Built for two partners who keep each other accountable.

**Current version: Stage 2.** Night cutoff, app and website locks, quick passes and a quiet alarm
with a 60-step wake check, plus the partner link: workout and study tracking, college check-in,
broken rules, appeals, penalties picked by your partner, sick days, emergency unlocks, exam nights,
streaks and rewards. See [PLAN.md](PLAN.md).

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
6. **Link with your partner:** *Settings → Partner link*. One of you taps *Make a code* and sends it;
   the other types it in. Then each of you writes your own list in *Settings → My penalty list*.
   The first week is a practice week: broken rules are recorded but carry no penalty.
7. Optional: *Settings → College* (save the college spot once, while you're there),
   *Setup → Call penalties* (only if your list has a call penalty), *Settings → Privacy*
   (discreet mode: shows as "Daily Planner", with a PIN).

## Privacy

The lock guard only reads which app is open and the address bar of your browser. Nothing on your
screen is stored or sent.

What your partner sees: your goals, broken rules, appeals, requests, penalties, streak and fitness
tests. College check-in shares only arrived / late / missed, never a location. Updates are encrypted
on the phone with your pairing code (AES-256-GCM); the relay server only ever holds encrypted data
and can't read it. The server address is set at build time (`dedoom.server` in `local.properties`)
and can be changed in *Settings → Partner link*. The relay is in [`server/`](server/).

## Build it yourself

Android Studio, or: `./gradlew assembleDebug` → `app/build/outputs/apk/debug/app-debug.apk`.
Add `dedoom.server=https://your-server/dedoom` to `local.properties` first.
`tools/fake_partner.py` pretends to be the partner's phone, for testing the link.
