# de-doom: full app description

This is my Android app, **de-doom**. It is already built and working (version 0.2.0). Below is what it does, how each part is meant to behave, and how it is built. Please read all of it before suggesting changes, and keep to the rules and principles described here.

## 1. What the app is for

de-doom gets me **off my phone at night** and **out of bed in the morning**, and keeps me to a daily routine (college on time, workout, study). It is built for **two partners who keep each other accountable**. Each person runs the app on their own phone. The phones are linked, each sees the other's day, and when one of us breaks a rule, the *other* picks the penalty, but only from a list the rule-breaker agreed to in advance.

The tone is supportive, not punishing. There is a practice week, free sick days, appeals, emergency unlocks, and rewards for streaks.

## 2. The day, the night and the morning

- **A "night" belongs to the morning it ends on.** Tuesday's night starts at Monday's bedtime (the "cutoff") and ends when Tuesday's wake check is done.
- **The day turns over at 5:00 am.** Anything done before 5 am counts for the previous day (a 1 am workout counts as "yesterday").
- **Cutoff ramp:** bedtime gets earlier week by week, so the change is gradual. The default is week 1 at 12:30 am, week 2 at 12:00 am, week 3 at 11:30 pm, then 11:00 pm forever. It can be edited, and "Restart plan from today" restarts the ramp.
- **Defaults:** alarm at 6:20 am, a "leave now" reminder at 7:00 am, college starts at 8:00 am. Alarm days are Monday to Saturday. On days without an alarm (Sunday), the night lock ends by itself at 9:00 am.

### Night mode (after the cutoff)
- The chosen apps and websites lock, and the **screen turns black & white** (Android's grayscale colour correction).
- Each app has one of three modes:
  - **Off:** never locked.
  - **Soft:** opens with a quick pass.
  - **Hard:** never opens at night.
- **All games** can be locked as a group (on by default).
- **Websites** lock too. The app reads the browser's address bar, so blocking YouTube the app also blocks youtube.com.
- Defaults: Instagram and Snapchat are soft. YouTube, Netflix and 8 Ball Pool are hard. Sites: instagram.com and snapchat.com are soft; youtube.com, netflix.com, primevideo.com and hotstar.com are hard.
- **Never locked, whatever the settings say:** phone and dialer, messages, WhatsApp, Maps, payment apps (Google Pay, PhonePe, Paytm, BHIM), camera, Settings, the home screen, emergency apps, and de-doom itself.
- **Quick passes** (soft apps only): 5 minutes of access, then a 20-minute wait before the next one, at most 5 per night.
- If I use the phone after the cutoff, night mode switches on by itself.

### Morning
- A **quiet alarm** (soft sound and vibration, one tap to stop, rings for at most 10 minutes). The back button does nothing.
- Then the **wake check**: walk **60 steps within 3 minutes**, counted by the step sensor. It can't be done before 4:00 am, so I can't "pre-do" it at night.
- When the wake check is done, colour and apps come back. If it never happens, the night ends by itself at noon (or, on days without an alarm, at the no-alarm unlock time).
- **Lock ends at** (Protect › Night Lock, build 62): an optional end time from 4:00 am to 12:00 pm. Once set, the lock unlocks by then every morning, alarm or not, and the no-alarm unlock is no longer used; the wake check can still end it earlier. It must come after every start time. A schedule change made after a night has begun counts from the next night. A linked partner can also set or remove it from Partner controls › Night Lock (build 63), with a reason; the phone checks it the same way and shows "Set by your partner" with the reason.

## 3. The six rules

The app judges these on the phone itself:

1. **Wake check** done on time (late or missed means a broken rule).
2. **At college on time.** Arrival is checked when I tap "Check in". There is no tracking. The college spot is saved once, and one location fix is taken at the tap, which must be within 300 m. The check-in stays open 10 minutes after the start time. A check-in after that is **late** (a broken rule). No check-in at all counts as **unverified**, which is *not* a broken rule and never triggers a penalty by itself. Holidays can be marked. Only "on time / late / unverified" is shared, never a location.
3. **Workout** done by bedtime.
4. **Study** done by bedtime (on alarm days).
5. **No locked apps after the cutoff.**
6. **The app stays on.** Turning off the lock guard (the Accessibility service) counts as a broken rule.

The day I install the app is not judged.

### Workout (sensors only, no camera; works with the screen off)
- Push-ups: phone on the floor under my chest, counted by the proximity sensor.
- Squats: phone in a pocket, counted by the motion sensor.
- Jog: a minute with 140+ steps counts as one jogging minute.
- Rope skipping: steps, each jump is one skip.
- Plank: seconds with my face over the phone.
- **Default plan ("any one a day"):** push-ups 20 → 30, jog 15 → 30 min, or rope 2,000 → 5,000 skips. Each item has a weekly **minimum** (a penalty if missed) and a **stretch goal** with no penalty.
- Second preset ("all of these a day"): 5 push-ups plus squats that grow from 5 to 20 over the weeks.
- A **monthly fitness test** records max push-ups, squats and jog.

### Study
- Goal: 60 minutes a day on alarm days (adjustable from 15 to 600), or **2 pomodoros** of 25 minutes.
- While a session runs, **every restricted app and game is locked, with no quick passes**. Each attempt to open one adds 2 minutes to the session.
- The app can't see real studying. My partner sees the minutes, not the work.

## 4. Breaks, penalties and appeals

- A broken rule becomes a **break**. I get a notification and can **appeal** with a reason.
- **Practice week:** the first 7 days after linking with my partner. Breaks are recorded but carry no penalty.
- **Penalty list:** each person makes their own list in advance. The partner may only pick from that list; nothing is ever picked automatically or made up. Penalty types:
  - Calls with a specific contact blocked
  - No normal calls to my partner
  - An app limited to N minutes a day
  - An app locked
  - All games locked
  - Bedtime moved earlier (for example by 1 hour)
  - Double workout
- **How many:** a normal break means the partner picks **2**. A denied appeal means **3**.
- A picked penalty starts when I accept it, or **by itself after 1 hour**, and lasts **24 hours**. The partner can end it early.
- Locking an app also locks its website (YouTube, Instagram, Snapchat, Netflix, Facebook, X).
- **Daily app limits:** time on screen is counted only for limited apps, and the count resets at 5:00 am. When the limit is used up, I get a **5-minute peek every 20 minutes** without asking anyone. I can also **ask my partner for more time** (5 to 120 minutes). The app stays locked until they approve, and a "no" carries no penalty.
- **Call penalties** affect only normal phone calls, never WhatsApp or Snapchat. **Calling twice within 3 minutes always goes through** (an emergency), and the partner is told.

### Ways out (so it never becomes cruel)
- **Emergency unlock:** available from the app and from every lock screen. It needs a typed reason and **opens everything immediately**, penalties and calls included. The partner judges it later. If they say it wasn't an emergency, I lose my streak and they may pick **at most 1** penalty from my list (none if my list is empty).
- **Sick days:** 3 free a month, which cancel that day's breaks. After that, the partner decides.
- **Exam night:** asked for in advance. The partner chooses how late I can study. There are no quick passes that night, and no alarm or college check the next morning.
- **Extra time:** the partner can give me N minutes. My night and study locks open, but penalties stay.
- **Partner report:** the partner can report a break the app couldn't see (for example, the app was off or uninstalled).

### Rewards
- **Streak:** days in a row with no broken rule. Sick days pause the streak but don't break it.
- Every 7 clean days earns **+1 bonus hour** (an hour of any app with night locks off; penalties stay).
- Every 14 clean days earns **+1 skip pass** (cancels one open break).
- When **both** partners reach a 7-day streak: "Plan something together this week."

## 5. The partner link

- Linking uses one shared **16-character pairing code** (no 0/O or 1/I, so it can't be misread). From that code, both phones work out the same mailbox name and the same encryption key. **The server only ever sees a random mailbox name and encrypted data.**
- Each phone sends its whole state when something changes, and at least every 30 minutes.
- **The partner sees:** whether night mode is on, passes used, whether I'm studying, workout and study status, wake and college status, my streak, my days, whether my guard is on, and my penalties.
- **The partner can:** pick penalties, judge appeals, approve or deny sick days, exam nights and more-time requests, judge emergency unlocks, end penalties early, give extra time, and report breaks.
- **No one's name is ever shown** on Today, lock screens, notifications or partner reviews. It always says "Your partner".
- Unlinking is possible, but the partner isn't told. The app warns: "Agree on this together first."

## 6. Other features

- **Discreet mode:** the app shows on the home screen as "Daily Planner" with a plain icon, and an optional PIN guards it.
- **Account & backup (optional):** username and password, a printable recovery code, and an encrypted backup of the app's data. The server keeps 3 older backups. Restoring never deletes anything on the phone. Restored routines are held until I tap "Turn on", so nothing starts alarms or locks by itself. The password is never stored; the session is sealed with the Android Keystore. The account can be deleted.
- **App updates:** from my de-doom server (the same address as the partner link), checked in the background a few times a day (at most every 6 hours). A new version shows a notification once. Only an APK signed with the same key as the installed app is offered, and its size and checksum are verified. Updates install only through Android's normal installer, which always asks me to confirm. Nothing is installed silently.
- **Log tab:** a history of nights, mornings, passes, breaks and penalties.
- **Test tools in Settings (App preferences):** non-alarm checks only: "Test night lock for 3 minutes". There is no alarm test in Settings.

## 7. Screens

A bottom dock with **4 tabs: Today, Apps, Log, Settings.** Everything else is a sub-page.

- **Today:** leads with the next real commitment (title, due time, state, and one action such as "Check in" or "Do my wake check"). Below that: one row of app time left, then the later commitments. It also shows streak and partner info, plus anything that needs attention (setup steps, partner decisions, penalties, broken rules), but only when it needs something.
- **Apps:** a searchable list of apps, each set to Off, Soft or Hard; restricted apps first.
- **Log:** history.
- **Settings:** schedule, alarm days, cutoff ramp, college, study, workout, sites, partner link, penalty list, privacy and discreet mode, account and backup, app updates, Setup.
- **Sub-pages:** Setup, Partner, My rules, Partner link, My penalty list, Workout, Study, Fitness test, Privacy, Account & backup.
- **Setup steps** (each must be done once): lock guard (Accessibility), notifications, physical activity, show on top of other apps, full-screen alarm, exact alarms, battery unrestricted, call penalties, and black & white. Black & white needs one command over USB: `adb shell pm grant <app id> android.permission.WRITE_SECURE_SETTINGS`. It can be skipped on phones that can't do it.
- **Lock screen:** a full-screen overlay drawn by the lock guard (needed on OnePlus and Android 17, which block apps from opening screens in the background). It says why the app is locked and when the lock lifts, and offers whichever apply: quick pass, peek, ask for more time, emergency unlock.

### Look and feel ("Space Glass")
- A space wallpaper with **navy translucent glass cards**, thin icy edges and light text (#F1F5FB, dim #B5C2D3).
- **Mint** primary buttons (#7EF2C8), cyan accent (#7FD8E6), green for done, amber for attention, soft red for bad.
- A **floating glass pill dock** at the bottom (85% of the width, 60 dp tall) with a soft light that follows your finger as you drag along it.
- Big, clear time display for tonight's cutoff.
- **Copy is short and plain.** It never names people, and never says more than it needs to.

## 8. Principles I care about

- **Privacy first:** the lock guard reads only which app is in front and the browser's address bar. Nothing else on screen is read, stored or sent. There is no location tracking, no camera, and partner data is end-to-end encrypted.
- **Fair, not cruel:** penalties come only from your own pre-agreed list, there is always an emergency way out, a practice week, sick days and appeals. "Unverified" is never treated as guilty.
- **Nothing happens silently:** no silent installs, no auto-started routines after a restore, and no auto-picked penalties.
- **Works on real phones:** exact alarms, overlay lock screens, battery-optimization exemptions, and OnePlus/ColorOS quirks are all handled.

## 9. How it's built

- **Android app:** Kotlin, Jetpack Compose with Material 3, and kotlinx.serialization. There are almost no other dependencies. minSdk 29 (Android 10), target and compile SDK 36, Java 17. One module, all code in `app/src/main/java/com/dedoom/app/`, about 14,600 lines.
  - Key Android pieces: an AccessibilityService (`GuardService`, the lock guard), an overlay lock screen (`BlockOverlay`), AlarmManager alarm-clock entries (`Scheduler`), full-screen alarm and wake-check activities, a foreground "health" service for workout counting (`WorkoutService`), and call screening and redirection services for call penalties (`CallGuard`, `CallRedirect`).
  - Data is kept locally in SharedPreferences, as JSON lists for breaks, requests and penalties. Pure logic (no Android) lives in `Commitments.kt`, `EmergencyPenalty.kt`, `PillSim.kt`, `AccountCore.kt`, `BackupCore.kt` and `UpdateCore.kt`, and has JUnit tests.
  - App ID: `com.dedoom.app.spaceqa`. Build with `./gradlew assembleDebug`. The server address goes in `local.properties` as `dedoom.server=https://…/dedoom`, or can be typed in the app.
- **Server:** Python 3.12.
  - A small **relay** (SQLite, being retired) that passes encrypted partner state between the phones.
  - An **API** (FastAPI, PostgreSQL) for accounts and app data, partner links with time-boxed views, server-side partner actions, a change feed with WebSocket nudges, and a one-time import of old partners.
  - Free text in the database is encrypted with AES-GCM using a server data key, with key rotation. Backups are age-encrypted and copied off the server.
  - Runs behind Caddy, with systemd services.

## 10. What I want you to help with

<!-- Write your request here: e.g. a new feature, a bug, a redesign, store listing text, etc. -->
