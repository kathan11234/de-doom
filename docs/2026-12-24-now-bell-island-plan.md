# Plan: the bell and the live island above the dock (2026-12-24)

Status: **released as 0.5.4 (build 68) on 2026-12-24**, in the look of the user's "Glass Dock" preview (video and source).

As released:
- One refractive surface for the dock, the neck and the droplet (`GlassDock.kt`: `DockSize`, `DockPose`, `DOCK_AGSL`; drawn as paths below Android 13 and on tablets). The gestures and bending are still `PillSim`, unchanged. `PillDock.kt` now draws only the tabs.
- The droplet grows out of the dock once per new Updates entry (`Inbox.shown`) and when a timer starts.
- Running: a draining ring with the minutes. A tap swaps the sizes of dock and droplet; it closes after 6 seconds.
- No app limit countdown (it only counts while the limited app is in front). Inbox entries each keep a "seen" mark.

**0.5.5 (build 69), in work:** the user's split of the two jobs. Android notifications and live alerts serve the closed app; in the app, Notification history keeps every notification, and the droplet shows what runs now and what comes up within 24 hours (`Coming.kt`: alarms, Night Lock, lock windows, college, planned workouts and study, penalties).

Also in 0.5.5: the approved **"Original refraction"** look (the user's second preview, mode `prism`). `DockMotion.kt` has its springs and lens profile, `GlassDock.kt` its shader; `PillSim` now only decides tabs. The first unread notification grows the droplet, later ones pulse it. The real shader, run on the PC with the motion classes' values, matched the video frame for frame in both themes.

Two earlier looks (a bell above the dock, then a plain round button beside it) were replaced the same day.

Sections 1 to 3 and 6 to 8 below are history; the inbox (4) and the timer source (5) are as built.

## Why

- **News gets lost.** Partner news, approvals, penalties, appeals, rewards and app updates only reach Android notifications. `Notif.partner` posts every one under the same id (`ID_PARTNER`), so each new one replaces the last. Swipe it away and it's gone. Nothing in the app keeps them.
- **Running timers are only outside the app.** Live alerts (0.5.1) show study, quick passes, unlocks and app limits in the status bar, lock screen and Now Bar. Inside de-doom there's no single place that says "this is running, this much is left".

One round glass button handles both: a **bell** with an unread dot that **stretches into a live island** while something is running.

Reference: the iOS 26 Liquid Glass tab bar, with its separate round glass button, plus the iPhone's Dynamic Island and Samsung's Now Bar for the stretch.

## 1. Where it sits (decided)

- **Always above the dock's right third**, on every phone and at every text size. Nothing ever sits beside the dock.
- **The dock doesn't change**: same place (centred), size, look, motion and touch. `PillDock.kt` and `PillSim.kt` are not touched (see [[no-ci-dock-unchanged]]: the dock's look stays fixed).
- Split the dock's resting width into thirds. The bell is centred on the right third's centre: `x = dockLeft + dockWidth × 5/6`. With large text the dock is wider, so the bell moves further right with it.
- The bell row sits 8 dp above the dock.

```
 │                         ╭────╮     │
 │                         │ 🔔•│     │
 │                         ╰────╯     │
 │    ╭────────┬────────┬────────╮    │
 │    │ Home Activity Protect  ⚙ │    │
 │    ╰────────┴────────┴────────╯    │
         1/3      2/3      3/3
```

## 2. States

| State | Looks like |
|---|---|
| Nothing new, nothing running | Bell circle, quiet |
| Unread update | Bell circle with a dot and a small glassy pulse when it arrives |
| Something running | Island: the circle **stretches to the left**, its right edge fixed: `⏱ Study 24:13` |
| Running, plus unread | Island with a dot at its left end: `•⏱ Study 24:13` |
| Two running at once | The most urgent one (`LiveNow` rank order), plus a small `+1` |
| Timer ends | The island shrinks back to the right into the bell |

```
 │             ╭──────────────────╮   │
 │             │•⏱ Study   24:13  │   │
 │             ╰──────────────────╯   │
 │    ╭────────┬────────┬────────╮    │
 │    │ Home Activity Protect  ⚙ │    │
 │    ╰────────┴────────┴────────╯    │
```

### Sizes
- Bell: **48 dp** circle, so it's a full touch target.
- Island: **48 dp** tall too, so the stretch is width only. Widest: the dock's width minus 16 dp. The right edge never moves, so the island grows left over the dock's middle and left thirds.
- The island's text auto-sizes down, then ellipsises the title. The time is never cut.

## 3. Taps

- **Bell:** opens a new **Updates** page (`Page.INBOX`) that grows out of the circle, the same morph as the Partner pill (`nav.pushMorph` with the bell's rect). Opening it marks everything read.
- **Island:** opens that timer's page (study → `Page.STUDY`, workout → `Page.WORKOUT`, unlock/pass/limit → the Protect tab, college → Home). A long press, or the dot, opens Updates.
- The dock's own touch handling isn't changed. The bell row sits outside the dock's bounds, so their touch areas never overlap.

## 4. The Updates page (the inbox)

- A list, newest first: emoji/icon, title, text, "2m" / "1h" / "Yesterday".
- **What goes in:** everything that today goes to the `CH_PARTNER` and `CH_UPDATE` channels: `Notif.partner(...)`, the `Rules.kt` posts on `CH_PARTNER` (missed rule, streak reward, appeal, penalty, extra time, sick day, emergency unlock) and `Notif.update(...)`.
- **One hook:** `Notif.show` adds an entry when the channel is `CH_PARTNER` or `CH_UPDATE`. It adds it **even when Android notifications are off**, because the inbox is the backup.
- **Partner sync batches** (`Sync.kt:541` joins `fresh` into one notification): add **one entry per line**, so each update keeps its own row.
- **Store:** a new `Inbox` object on `Db` (`StoredList`, like the other lists). It keeps the last **50 entries / 14 days** and a `seenAt` time. Unread = entries newer than `seenAt`.
- **Discreet mode:** the inbox is inside the app, so it shows the real words, just like the Partner page. The Android notification stays neutral as it is now.
- The empty state: "Nothing new. Partner news and updates will show here."
- Later, not in v1: tapping a row opens its page (an approval opens Request, and so on). v1 is a read-only list.

## 5. The island's source

- Add `LiveNow.top(c): Island?` that returns the first due item from the same ranked `timed` list (title, short label, `endsAt`, progress), plus how many others are due. It also covers the counting ones (the workout while `WorkoutService.type != null`; the wake check has its own full screen, so it's skipped).
- It's **independent of the "Show live alerts" switch**: that switch is about Android's status bar and lock screen. The in-app island always shows what's running.
- Countdown: a 1-second ticker, only while the island shows and the app is resumed. Only the text recomposes. The glass redraws only when the width changes.
- `LiveNow.refresh` already runs on the guard's minute beat and when something starts. The island also reads `top()` on resume and when its own countdown reaches zero.

## 6. Look and motion

- **Same glass as the dock:** the blurred and refracted backdrop (`Backdrop` + `LENS_LAYER_AGSL` from Android 13), veil (light / smoked), the rim from `drawLensEdges`, a soft shadow, and the wallpaper sampler fallback (`LensSampler`) where there's no blur (tablets, low-RAM phones, Android < 12). The dock's resting-state drawing is **reused, not changed**. The first build step decides between copying it into the new file and lifting it into a shared helper. A shared helper is only acceptable if the dock renders pixel-identical before and after (screenshot compare on the Motorola).
- **Stretch:** the width springs out to the left with a slight overshoot, the right edge pinned. In the first 80 ms the circle squashes a little vertically, so it reads as liquid, not a sliding box. The content fades in once the width passes 70%. Shrinking is the reverse.
- **Dot arrival:** one soft glow pulse (the dock's warm glow colour), no bounce.
- **Reduced motion:** no stretch, squash or pulse. A crossfade between the circle and the island.
- Dark and light looks follow `Look.dark` like the dock.

## 7. Page padding

`bottomPad` comes from `navHeightPx` ([AppShell.kt:110](../app/src/main/java/com/dedoom/app/AppShell.kt#L110)). Measure the **bell row + dock together** (one `Column` at `BottomCenter`), so every page automatically gets about 56 dp more bottom padding and nothing hides behind the bell or the island.

## 8. Accessibility

- Bell: a button. "Updates" or "Updates, 3 new".
- Island: a button. "Studying, 24 minutes left", or "…, and 1 more". It's read once when it appears (polite), not every second.
- Keyboard focus ring like the dock's tabs. The traversal order is dock first, then bell.
- Big text: the island text auto-sizes. Its height stays 48 dp, and the minimum is the label's line height + 12 dp.

## 9. Code touch points

| File | Change |
|---|---|
| `NowBell.kt` (new) | The bell / island composable: glass, stretch, dot, countdown, taps |
| `Inbox.kt` (new) | `Inbox` store + a pure `InboxCore` (add, prune, unread) |
| `InboxPage.kt` (new) | The Updates page |
| `Notif.kt` | `show` adds inbox entries for `CH_PARTNER` / `CH_UPDATE` |
| `Sync.kt` | One inbox entry per fresh line |
| `LiveNow.kt` | `top(c)`, read-only, shares the ranked list |
| `Nav.kt` / `AppShell.kt` | `Page.INBOX`; bell row + dock in one bottom `Column`; bell x from the dock's measured bounds |
| `PillDock.kt`, `PillSim.kt` | **No change** |

## 10. Tests

- JUnit `InboxCoreTest`: the 50 cap, the 14-day prune, unread vs `seenAt`, batch splitting, entries kept when the stored list has unreadable items.
- JUnit for the placement math: the bell centre at 5/6 of the dock, the island's max width, normal and 1.3× / 2× font scales on 360 and 412 dp.
- Device check, only when asked: the Motorola and the Samsung tablet ([[no-emulator]]). Never the OnePlus.

## Open (small; the defaults above stand unless the user changes them)

1. The island shows even with "Show live alerts" off (default: yes).
2. Tapping an inbox row opens its page (default: later, not v1).
