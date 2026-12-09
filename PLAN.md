# de-doom: plan and build stages

Android app (Kotlin + Compose) for two partners who keep each other accountable:
sleep on time, get up, work out, study. Plus a Windows companion for the laptop.

## Stage 1 (built): night + morning, one phone, no partner yet
- Night cutoff with a weekly ramp: 12:30 am, 12:00, 11:30 pm, then 11:00 pm forever.
- From cutoff until the morning wake check: chosen apps locked, websites blocked in browsers,
  screen black & white.
- Soft apps (Instagram, Snapchat) open during a quick pass. Hard apps (YouTube, Netflix,
  games) never open at night.
- Quick pass: 5 min, then a 20 min wait, max 5 a night.
- Quiet alarm with one-tap stop, then walk 60 steps within 3 min (on time / late / missed).
- Leave-now reminder. Days without alarm (Sunday): lock ends by itself at 9:00 am.
- Never locked: calls, WhatsApp, SMS, Maps, UPI apps, camera, settings.
- Log of every night, morning and pass.

## Stage 2 (built): partner + rules + penalties
- **Link:** one pairing code per couple. Each phone derives the same mailbox name and AES-256-GCM key
  from it, so the relay server (`server/relay.py`, stdlib Python behind Caddy) only stores encrypted
  blobs. Each phone sends its whole state on every change and at least every 30 min; a long-poll
  loop receives the partner's state within seconds.
- **The 6 rules**, judged on the phone: wake check · college check-in by the first lecture ·
  workout by bedtime · study by bedtime (alarm days) · no locked apps after the cutoff · lock guard
  stays on. Activity before 5 am counts for the day before. The partner can also report a break the
  app can't see (app off / uninstalled).
- **Practice week:** the first 7 days after linking record breaks without penalties.
- **Appeals:** every break, with a typed reason. Accepted = no penalty; denied = partner picks 3.
- **Penalties:** each person writes their own list; the partner picks up to 2 (3 after a denied
  appeal). Accept it, or it starts by itself after 1 hour; it lasts 24 h; the partner can end it
  early, never extend it. Types: app locked, app limited (min/day), all games locked, bedtime earlier,
  double workout, no normal calls with the partner / with a chosen number.
- **Calls:** CallScreeningService (incoming) + CallRedirectionService (outgoing), only while a call
  penalty is on, only normal calls. Calling twice within 3 min always gets through; the partner is told.
- **Workout** (no camera): push-ups by proximity sensor, squats by motion sensor (phone in pocket),
  jog minutes by step cadence (140+/min), rope skips by steps, plank by proximity. "Any one" or
  "all of these" plans with a weekly ramp, plus a no-penalty goal back to the old routine.
- **Study:** focus blocks or pomodoros; restricted apps and games locked; each try adds 2 min.
- **College:** spot saved once; check-in within 300 m; partner sees only arrived / late / missed.
- **Sick days** (3/month free, streak paused; then partner decides, penalties on hold meanwhile),
  **emergency unlocks** (always instant, also from any lock screen; lifts every lock and call block; judged later, denied = 3 penalties),
  **exam nights** (partner approves and picks the bedtime; no passes; next morning has no alarm and
  no college check; workout still counts; studying until the exam bedtime counts).
- **Rewards:** every 7 days clean = +1 bonus hour of any app; every 14 = a skip pass; both at 7 =
  "plan something together".
- **Discreet mode:** "Daily Planner" name and icon, partner news shows only "1 new update", optional PIN.
- Monthly fitness test, shared with the partner.

## Known gaps found in testing (OnePlus, Android 17)
- Force-stopping the app switches the lock guard off. Stage 2: the partner sees "guard off" (or
  no updates) and the next app open records a broken rule; Device Owner mode could block it fully.
- The squat counter is a motion heuristic: test it and adjust if it miscounts.
- Black & white needs WRITE_SECURE_SETTINGS; OnePlus on Android 17 has no "Disable permission
  monitoring" switch, so the adb grant is refused there.

## Stage 3: laptop (Windows)
- At cutoff: YouTube blocked. 30 min later: full-screen lock overlay, nothing closed, laptop stays
  awake so overnight Claude tasks keep running. Grayscale via Windows colour filter.
- Same quick passes and exam mode, synced with the phone.

## Later, if needed
- Device Owner mode (can't uninstall, no factory reset from settings, hide apps, kiosk study mode),
  with a rescue code kept by the partner.
- Ideas from the review: fight-pause (24 h penalty pause after a real fight), rule changes only on the
  monthly review call, exit rule (either can quit, all locks lift), daily app budget.
