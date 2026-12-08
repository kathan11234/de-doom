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

## Stage 2: partner + rules + penalties
- Firebase backend, pairing two phones, discreet mode (neutral name/icon, no names in notifications, PIN).
- Workout minimum: push-ups via proximity sensor (phone under chest), run via continuous step cadence.
- Study minimum: 1 h focus or 2 Pomodoros, distractions locked, timer pauses on a blocked app.
- College check-in before the first lecture (partner sees only arrived/missed, never location).
- 6 rules; every break can be appealed (penalty on hold; approved = none, denied = 3 penalties).
- Penalty lists written by each person; partner picks up to 2; each lasts 24 h, partner can end early.
- Call blocking via CallScreeningService (not the system block list); 2 calls in 3 min always get through.
- Sick days (3/month free, streak paused; more need approval), emergency unlocks (2/week instant,
  3rd+ needs approval first; denied = 3 penalties), exam mode (partner sets the cutoff; next morning's
  rules skipped).
- Rewards: 7-day streak = +1 h of any app; both at 7 days = plan something together; 14 days = skip pass.
- Monthly fitness test (max push-ups, continuous jog / squats).

## Known gaps found in testing (OnePlus, Android 17)
- Force-stopping the app switches the lock guard off; Stage 2 must report this to the partner
  (and Device Owner mode can block it).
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
