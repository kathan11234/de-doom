# Plan: automatic sleep, automatic workout, alarms in one place (2026-12-24)

Status: **sections 1–3 built on branch `feature/auto-routines` (0.5.3, build 67), not released.** Section 4 is **parked**: on 2026-12-24 the user said to treat the alarm as working and to come back if it fails again. Release only once approved.

## Why

Both partners have stopped using the routine features. Only the Night Lock helps, because it is the one part that works without anyone doing anything. Everything else waits for a tap (college check-in, starting a workout session, starting a study session, typing a bedtime). So the routines should record themselves, or not ask at all.

Out of scope for now: **study** (left as it is) and **college/home arrival** (check-in stays manual).

## 1. Sleep, recorded from phone use

A **record only, never a rule**: no break, no penalty, no streak effect.

### What counts as using the phone
- Only an **unlock** counts. The screen lighting up on the lock screen (a notification, checking the time) does not.
- A use runs from the unlock until the screen goes off.

### The rule
- The night starts when the Night Lock starts.
- **Fell asleep:** the end of the last use before the first stretch of **60 minutes** without an unlock. Until then, every use pushes "fell asleep" later.
- After that, a use is a **night wake-up** ("Up at 3:00 am for 2 min"). It doesn't restart the count; its minutes are taken off the total.
- **Woke up:** the first unlock at or after **4:00 am** (the same earliest time as the wake check).

Example: the Night Lock starts at 10:00 pm. The phone is used (apps not on the lock list) until 11:30 pm, then left alone. A 2-minute check at 3:00 am, then the first unlock at 7:00 am.
Result: **slept 11:30 pm – 7:00 am, 7 h 28 min, up once at 3:00 am (2 min).**

### Where the times come from
- The lock guard (`GuardService`, always running) listens for unlock (`USER_PRESENT`) and screen off, and keeps those times on the phone for 7 days.
- If Usage access is granted, Android's own lock-screen events (`KEYGUARD_SHOWN` / `KEYGUARD_HIDDEN`, already read in `AppUsage.kt`) fill in any time the guard was off.
- The logic goes in a new pure `SleepCore` with JUnit tests (the 60-minute threshold, night wake-ups, a reboot during the night, a night with no unlock, the guard off).

### Where it shows
- **Home**, in the morning: "Slept 11:30 pm – 7:00 am · 7 h 28 m".
- **Activity tab:** a sleep entry for each day.
- **Partner:** only if the Sleep routine is shared (the existing switch).
- **Weekly summary:** the week's average.
- The manual **"I'm awake"** row stays, as a backup for when the automatic record didn't work.

### Known limits (say so in the app's help text)
- If face unlock skips the lock screen, picking up the phone to check the time counts as a use.
- On a phone without a screen lock, every time the screen turns on counts as a use.

## 2. Workout that counts itself

### Counted all day, with no session
- **Steps:** a new plan item with a daily step goal. Each partner sets their own goal; there is no fixed default to agree on.
- **Jog minutes:** any minute with 140+ steps, at any time of day (the same rule as a jog session today).
- Both count toward the existing plan and its weekly minimum and stretch goal. The day turns over at 5:00 am as usual.

### Still a session
- **Push-ups, squats and plank:** these need the phone placed for the exercise.
- **Rope skipping:** the step sensor can't tell skips from walking.

### Risk, and the first step
- Android limits sensor access for apps that aren't open. The plan is to read the step sensor (`TYPE_STEP_COUNTER`, batched, with each step's time) from the lock guard, so steps with the screen off are still counted per minute.
- **First step before building:** a short test on the Motorola, with the user's OK at the time. It checks that steps arrive while the app isn't open.
- **If the test fails:** the fallback is reading steps from Health Connect (built into Android 14 and later). That adds a dependency, so it needs a separate decision.
- The step counter starts again from zero when the phone restarts; handle that.

## 3. One alarm list: Protect › My alarms

Why: the user set an alarm in My alarms and expected it to replace the morning alarm. Instead the Routines alarm stayed on at its own time, so both would ring. Two separate alarm places confuse people. There will be **one list**.

### The change
- **Remove the Morning group from Settings › Routines**: the Alarms switch, the wake alarm time and alarm days.
- **My alarms becomes the only alarm list.** The morning wake alarm is just one alarm in it, marked **"👣 60 steps after"** (the wake check).
- To change the wake-up time, you edit that alarm. There is no second time anywhere else.
- **"No-alarm days: lock ends at"** moves to **Protect › Night Lock**, next to "Lock ends at".
- **The leave-now reminder stays in Routines**, with College.

```
My alarms
  Next: 6:20 am, rings in 7 h 12 m
  Alarms                                   [on]
  6:20 am   Mon–Sat   👣 60 steps after    [on]
  9:00 am   Sun                            [on]
  + Add alarm
```

### Rules
- **"60 steps after"** is a switch on each alarm, and **at most one alarm** can have it. Turning it on for one alarm turns it off on the other, after asking: "Move the wake check to 7:00 am?"
- **Alarm days** are the days of the alarm with "60 steps after". Everything that uses alarm days keeps working from them: when the Night Lock ends without an end time, the study goal on alarm days, the college check-in and the leave-now reminder.
- **Moving existing data:** on update, the current wake alarm (its time and alarm days) becomes an entry in the list with "60 steps after". Existing My alarms stay as they are. The switch keeps its current on or off state.
- **Every alarm gets the wake alarm's reliability:** the restart backup (`LockedBoot`), ringing even when Android delivers it late, and a line in Logs.
- **The Alarms switch** stays: off by default, and only the owner turns it on, on this phone.
- **Partner controls (Alarms area):** the partner can add and edit alarms as today, including moving "60 steps after", every change with a reason. The partner still can't turn the Alarms switch on.

### Decisions taken while building (2026-12-24, build 67)
- **The wake alarm is always in the list** and can't be deleted, only edited or have its wake check moved. With no alarm days there's no wake alarm and no wake check, as before.
- **Backups:** unchanged. My alarms were already backed up (`user_alarms`), and so were the wake time and alarm days.
- **The list limit:** the wake alarm doesn't count toward `UserAlarmCore.MAX`.
- **Not built yet:** the restart backup and the late-ring rule for the other alarms. They belong with section 4.

### Countdown: when the next alarm rings
**In the app only, not a live alert.**
- **My alarms page:** "Next: 6:20 am, rings in 7 h 12 m". It updates every minute and covers whichever alarm in the list rings first.
- **Protect › Night card:** the My alarms row shows "6:20 am · in 7 h 12 m".
- **Toast** when an alarm is set or turned on: "Rings in 7 h 12 m".
- **When there is no alarm:** "Alarms are off" with the switch off, or "No alarm tomorrow" (not an alarm day, or the morning after an exam night).

### Copy to update
Every place that says "Settings › Routines › Morning" or "Settings → Alarms": the toast in `MyAlarmsLimits.kt`, comments in `AlarmsCore.kt`, `NightEndCore.kt` and `Night.kt`, the partner controls Alarms page, `README.md` and `APP_DESCRIPTION.md`.

## 4. Alarm reliability (bug: the alarm didn't ring on Wed 23 Dec)

What we know: the user slept with Alarms on, didn't wake up, and saw no missed alarm. The cause isn't known yet; it was one of these two:
- **A. It rang, but too quietly, and then left no trace.** The wake alarm plays at 25% of the alarm volume (`setVolume(0.25f)` in `AlarmActivity.kt`). After 10 minutes (`Night.RING_MAX_MS`) it stops and deletes its notification, so nothing says it was missed.
- **B. It was never set to ring.** The switch was off, the day wasn't an alarm day, or Android had taken away the exact alarm permission.

The user confirmed on 2026-12-24 that the Alarms switch was on and Wednesday was ticked. That leaves:
- A, the quiet ring that leaves no trace (this fits "no missed alarm" best);
- the exact alarm permission having been taken away;
- the phone's battery saver force-stopping de-doom in the night (Android then deletes all its alarms);
- **C, the alarm screen not opening.** The "Morning alarm" notification channel has no sound or vibration (`Notif.kt`), so all the sound comes from `AlarmActivity`. If the phone blocks that screen from opening (full-screen permission, background start limits, battery saver), nothing makes a sound at all.

**The phone was the OnePlus.** OnePlus blocks apps from opening screens in the background; that is why the lock screen is an overlay drawn by the lock guard (`BlockOverlay`). The alarm screen still opens as a normal screen (`startActivity` or the full-screen intent). C is therefore the top suspect.

Test for the user: add a My alarm for 3 minutes from now, lock the phone, and see whether the alarm screen opens and is loud enough. My alarms uses the same `AlarmActivity` and the same sound.

### Fixes
- **Sound that doesn't depend on the screen:** play the alarm from a foreground service started by `AlarmReceiver` (as clock apps do), not from `AlarmActivity`, so it rings even if the screen never opens. The screen only shows "Stop alarm".
- **Alarm overlay as a fallback:** if the alarm screen hasn't opened within a few seconds, the lock guard draws "Stop alarm" as an overlay, the same way the lock screen already works on OnePlus.
- **A missed-alarm notice:** "Alarm rang at 6:20, no one stopped it". It stays until tapped.
- **A log of every alarm** (it rang, it was stopped, it gave up), in Activity and Logs. Right now nothing is logged, so a failure like this can't be traced.
- **Louder over time:** it starts soft and gets louder over the 10 minutes until it reaches full alarm volume.
- **A check before you sleep**, on the Next alarm card. It warns when:
  - the Alarms switch is off
  - exact alarms aren't allowed
  - the alarm volume is 0
  - full-screen alarms aren't allowed (Android 14 and later)
  - tomorrow isn't an alarm day

## Build order

1. Alarm reliability (section 4), because it's a bug.
2. One alarm list in My alarms, with the countdown (section 3).
3. Automatic sleep (section 1).
4. Step test on the Motorola, then the automatic workout (section 2).

Then `APP_DESCRIPTION.md` and `README.md` updated to match, and released once approved.
