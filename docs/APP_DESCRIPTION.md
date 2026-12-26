# de-doom: full app description

This is my Android app, **de-doom**. It is already built and working (version 0.6.1, build 71). Below is what it does, how each part is meant to behave, and how it is built. Please read all of it before suggesting changes, and keep to the rules and principles described here.

## 1. What the app is for

de-doom gets me **off my phone at night** and **out of bed in the morning**, and keeps me to a daily routine (college on time, workout, study). It is built for **two partners who keep each other accountable**. Each person runs the app on their own phone. The phones are linked, each sees the other's day, and when one of us breaks a rule, the *other* picks the penalty, but only from a list the rule-breaker agreed to in advance.

The tone is supportive, not punishing. There is a practice week, free sick days, appeals, emergency unlocks, and rewards for streaks.

Using the app alone works too. An **account is optional**: the first start shows a one-time intro, then I can sign in, create an account, or tap "Continue without account". Backup and restore need an account; the partner link doesn't. If the server can't be reached, the sign-in screen says so and offers to go on without an account.

## 2. The day, the night and the morning

- **A "night" belongs to the morning it ends on.** Tuesday's night starts at Monday's cutoff (when the **Night Lock** starts) and ends when Tuesday's wake check is done, or by itself in the morning.
- **The day turns over at 5:00 am.** Anything done before 5 am counts for the previous day (a 1 am workout counts as "yesterday").
- **Weekly plan:** the Night Lock has one start for Mon – Fri nights and one for Sat – Sun nights, the same every week (Protect › Night Lock; my partner can change them in Partner controls). A night goes by its evening, so Friday night is a weekday night. New start times must be between 9:00 pm and 9:00 am. Until a time is saved there, the older plan goes on: it starts at 12:30 am in week 1, 12:00 am in week 2, 11:30 pm in week 3 and then 11:00 pm, and the page says while it is still moving.
- **Tonight only:** before the Night Lock starts, I can move tonight's start once ("Save for tonight") without changing the weekly plan.
- **Lock ends at:** an optional end time from 4:00 am to 12:00 pm. Once set, the lock unlocks by then every morning, alarm or not; the wake check can still end it earlier. Without it, the lock ends by 12:00 pm on alarm days and at the no-alarm unlock time (default 9:00 am) on other days. A schedule change made after a night has begun counts from the next night.
- **Sleep** is recorded from phone use, as a record only (never a rule or a penalty). Only an unlock counts as use; the screen lighting up on the lock screen doesn't. From the Night Lock's start, each use pushes "fell asleep" later. After an hour without an unlock I count as asleep, and later uses show as "up at 3:00 am for 2 min" and are taken off the total. The first unlock at or after 4:00 am (or an earlier wake alarm) is when I woke, or the wake check or "Woke up early" if that came first. Home shows "Slept 7 h 28 m · 11:30 pm – 7:00 am", Activity logs it, and the weekly summary gives the average. My partner sees it only while Sleep is shared. The unlock times stay on the phone for 8 days and are never backed up. With Usage access, Android's own lock-screen record fills in any time the guard wasn't running.
- **Bedtime** ("I plan to sleep at") is separate and only for me: it shows how long I'm phone-free before sleep. It doesn't change the Night Lock, alarms or the morning check.
- **Morning defaults:** alarm at 6:20 am, a "leave now" reminder at 7:00 am, college starts at 8:00 am. Alarm days are Monday to Saturday.
- **The Alarms switch** (Protect › My alarms) is **off by default**. Only I can turn it on, on this phone; a backup, a restore or my partner never does. With it off, no wake alarm or leave-now reminder rings, but the wake check is still judged: a quiet "Wake check open" notification appears at the alarm time on alarm days.

### Night Lock (after the cutoff)
- The chosen apps and websites lock. Each app has one of three rules:
  - **Always open:** never locked by its own rule (a daily limit, a lock window or a penalty still can).
  - **Quick Peek allowed:** locked at night, but a 5-minute Quick Peek opens it.
  - **Locked at night:** closed all night; Quick Peek doesn't open it.
- **Lock all games** locks every game as a group (on by default). A game can also have its own rule.
- **Blocked websites** has two lists, "Locked at night" and "Quick Peek allowed". The app reads the browser's address bar; subdomains count too (youtube.com also locks m.youtube.com).
- Defaults: Instagram and Snapchat allow Quick Peek. YouTube, Netflix and 8 Ball Pool are locked at night. Sites: instagram.com and snapchat.com allow Quick Peek; youtube.com, youtu.be, netflix.com, primevideo.com and hotstar.com are locked at night.
- **Never locked, whatever the settings say:** phone and dialer, contacts, messages, WhatsApp, Maps, payment apps (Google Pay, PhonePe, Paytm, BHIM), camera, Settings, the home screen, emergency apps, and de-doom itself.
- **Quick Peek**: 5 minutes of access, then a 20-minute wait before the next one, at most 5 per night.

### Morning
- A **quiet alarm** (soft sound and vibration, one tap on "Stop alarm", rings for at most 10 minutes). The back button does nothing.
- Then the **wake check**: walk **60 steps within 3 minutes** of stopping the alarm (or of it giving up), counted by the step sensor. It can't be done before 4:00 am (or an earlier alarm), so I can't "pre-do" it at night. The steps stay when the phone turns or the check is opened again that morning. Done before the alarm, that morning's alarm doesn't ring; the finished screen says so.
- While the Night Lock is on, Home's first item on an alarm morning is the wake check with Start, also after it was missed.
- **"Woke up early":** on a morning without an alarm (also after an exam night), from 4:00 am while the Night Lock is on, one tap on Home records the wake time and ends the Night Lock at once, without the 60 steps. App limits, lock windows, study and penalties stay as they are.
- **A new wake time or new alarm days** never change a morning whose alarm has already passed: they count from the next one.
- **"I'm awake":** on alarm mornings, in the 4 hours before my scheduled wake time (from the Sleep schedule), Home shows a row to record when I got up. It is only a record; the wake check after the alarm is unchanged.
- When the wake check is done, the apps come back.

## 3. The six rules

The app judges these on the phone itself:

1. **Wake check** done on time (late or missed means a broken rule).
2. **At college on time.** Arrival is checked when I tap "Check in". There is no tracking. The college spot is saved once, and one location fix is taken at the tap, which must be within 300 m. The check-in stays open 10 minutes after the start time. The moment of the tap counts, not when the location arrives, and changing the first lecture time later that day changes nothing. A check-in after that is **late** (a broken rule). No check-in at all counts as **unverified**, which is *not* a broken rule and never triggers a penalty by itself. "No college today" marks a holiday. Only "on time / late / unverified" is shared, never a location.
3. **Workout** done by that night's cutoff. Days left out of the Workout schedule are **rest days**: nothing is due and the streak goes on. With no days scheduled, every day counts. A change of days counts from the next day, so it never excuses or adds a workout today.
4. **Study** done by that night's cutoff (on alarm days). If the Night Lock's weekly plan is moved to a time already past, today's workout and study stay due at the old time.
5. **Night cutoff:** turning the lock guard off during the night breaks it.
6. **The app stays on.** Turning off the lock guard (the Accessibility service) during the day counts as "App turned off".

The day I install the app is not judged.

**No college today** (on Home) removes that day's college entries, the leave-now reminder and its live alerts. Undo stays on Home all day. The wake alarm and the wake check are not affected.

**Adjust today** (on Home's "Your day"): I can excuse today's routines (Workout, Sleep, School, Study) with a reason (Sick, Out or Other). An excused routine is not judged that day. There is no limit, but every excuse is logged with its reason, and my partner sees it in their Activity. A routine already counted as missed can't be excused, and one whose time has passed stays excused when I go back to normal. Between midnight and 5:00 am I choose the day: the coming morning (chosen first) or the day that ends at 5:00 am. Alarms, the Night Lock and app locks stay as they are, except that a day with School excused has no leave-now reminder.

### Workout (sensors only, no camera; works with the screen off)
- Push-ups: phone on the floor under my chest, counted by the proximity sensor.
- Squats: phone in a pocket, counted by the motion sensor.
- Jog: a minute with 140+ steps counts as one jogging minute.
- Rope skipping: steps, each jump is one skip.
- Plank: seconds with my face over the phone.
- **Counted all day, no session:** steps, and jog minutes (any minute with 140+ steps) outside a session, from the step sensor while the lock guard runs (needs Physical activity). A **Steps** item with my own daily goal can be added to the plan. Push-ups, squats, plank and rope skipping still need a session.
- **Default plan ("Any one a day"):** push-ups 20 → 30, jog 15 → 30 min, or rope 2,000 → 5,000 skips. Each item has a weekly **minimum** (a penalty if missed) and a **stretch goal** with no penalty.
- Second preset ("All of these every day"): 5 push-ups plus squats that grow from 5 to 20 over the weeks.
- A **monthly fitness test** records max push-ups, squats and jog.

### Study
- Goal: 60 minutes a day on alarm days (30 min to 6 h in seven steps), or **2 pomodoros** of 25 minutes. Sessions start as "Focus" or "Pomodoro".
- While a session runs, **every restricted app and game is locked, with no quick passes**. Each attempt to open one adds 2 minutes to the session.
- The app can't see real studying. My partner sees the minutes, not the work.
- **Break:** 5 minutes from the droplet (press and hold). Study's lock lifts; the Night Lock, lock windows and limits still apply. Afterwards the session stays paused until I resume it, also past the Night Lock start; if I never do, it ends at 5:00 am with the minutes done.

### Schedule and routines
- **Schedule** (Settings › Schedule) sets the days and times of four routines: Workout, Sleep, School and Study, plus a Week preview. It doesn't change the Night Lock, alarms or the college check-in. For Workout, the days left out are rest days. For Study it only plans the time: study is still due on alarm days. Times with no days are outlined, and Save waits until they get days or are removed.
- Each routine can be **shared with my partner**: they see its days and times and whether it's done, missed, excused or upcoming. Never private tasks or app use. An excuse shows with its reason in Activity.
- **Routines** (Settings › Routines) holds the goals (workout plan, study, monthly fitness test) and college (first lecture time, the leave-now reminder, saving the college spot). Alarms are in Protect › My alarms; the lock end on days without a wake alarm is in Protect › Night Lock.

## 4. Breaks, penalties and appeals

- A broken rule becomes a **break**. I get a notification and can **appeal** once with a reason, until a penalty for it has started.
- **Practice week:** the first 7 days after my partner's first update arrives on my first link; until then it hasn't started. Breaks are recorded but carry no penalty.
- **Penalty list:** each person makes their own list in advance (Partner › Partner link › My penalty list). The partner may only pick from that list; nothing is ever picked automatically or made up. Penalty types:
  - Calls with a contact blocked
  - No calls to partner
  - App limited per day
  - App locked
  - All games locked
  - Earlier bedtime (one night: the Night Lock starts earlier, for example by 1 hour, on the next night whose earlier start is still ahead)
  - Double workout (one day: the next workout day; never today's)
- **How many:** a normal break means the partner picks **2**. A denied appeal means **3**. They can also choose **No penalty this time**: it is settled without a penalty, but the streak stays lost.
- A picked penalty starts when I accept it, or **by itself 1 hour** after it reaches my phone, and lasts **24 hours**. The partner can end it early.
- Locking an app also locks its website (YouTube, Instagram, Snapchat, Netflix, Facebook, X).
- **Call penalties** affect only normal phone calls, never WhatsApp or Snapchat. **Calling twice within 3 minutes always goes through** (an emergency), and the partner is told; incoming and outgoing calls count separately.

### App limits and lock windows
- **Daily app limits:** my own (Protect › App limits & lock windows), set by my partner through partner controls, or a penalty. Time is counted only for limited apps, and the count resets at 5:00 am. When a limit is used up, I get a **5-minute peek every 20 minutes** without asking anyone. I can also **ask my partner for more time** (15 or 30 minutes). The app stays locked until they approve, and a "no" carries no penalty. A request nobody answered expires at 5:00 am; a later yes opens nothing.
- **Lock windows:** times of day when chosen apps are locked.
- Emergency unlock still works over both.

### Ways out (so it never becomes cruel)
- **Emergency unlock:** available from the app and from every lock screen. It needs a typed reason, lasts 15, 30 or 60 minutes, and **opens everything immediately**, penalties and calls included. The partner judges it later. If they say it wasn't an emergency, I lose my streak and they may pick **at most 1** penalty from my list (none if my list is empty).
- **Sick days:** 3 free a month, which cancel that day's breaks and any penalty picked for them that hasn't started. After that, the partner decides; until then those penalties wait. Between midnight and 5:00 am I choose the day, with the coming morning chosen first.
- **Exam night:** asked for in advance (Partner › Requests › Exam night). The Night Lock starts at the time my partner picked. If the lock is already on when they approve, it opens at once and comes back by itself at that time; app limits, lock windows, study locks and penalties stay. An approval that arrives after that time opens nothing. There are no quick passes that night, and no alarm or college check the next morning.
- **Extra time:** the partner can give me N minutes. My night and study locks open, but penalties stay. New minutes and bonus hours come after an unlock that is still running.
- **Partner report:** the partner can report a break the app couldn't see (for example, the app was off or uninstalled). I can appeal it. A routine counts only if it was scheduled that day, was due and wasn't done or excused; my phone checks this itself, and Activity says on both phones why a report wasn't counted. A report about something already recorded only adds its note.

### Rewards
- **Streak:** days in a row with no broken rule. Sick days pause the streak but don't break it.
- Every 7 clean days earns **+1 bonus hour** (an hour of any app with night locks off; penalties stay).
- Every 14 clean days earns **+1 skip pass** (cancels one broken rule before my partner has picked penalties for it).
- When **both** partners reach a 7-day streak: "Plan something together this week."

## 5. The partner link

- Everything about the partner lives behind the **Partner pill** at the top right of every screen.
- **The Partner page** starts with my partner's phone at a glance: name, battery level, last sync, today's screen time, the last phone unlock and how long ago it was, and four glass controls: Next alarm, Emergency unlock, Night Lock and Bedtime. A tap opens a control as a card; holding it shows the card only while I hold, and that never presses anything in it; dragging only stretches the glass. A tap outside or Back closes the card. The Night Lock card also answers an exam night request, with its start time. What isn't shared says "Not shared", what hasn't arrived "Waiting for sync". Bedtime needs my partner to share Sleep or allow Bedtime & wake, and last night's sleep (an estimate) needs Sleep shared; the next alarm needs Alarms allowed. It is the earliest of their wake alarm and their other alarms.
- Under it are four sections: **Manage my partner's phone** (their settings I may change, in groups that open one at a time, and the changes I sent), **Requests** (what needs my answer, new requests, my requests, penalties and appeals, report a break), **their activity** (only to read) and **Partner link** (the link, what I share, both sides' access, my rules and my penalty list).
- Linking uses one shared **16-character pairing code** (no 0/O or 1/I, so it can't be misread). From that code, both phones work out the same mailbox name and the same encryption key (AES-GCM). **For the partner link the server only ever sees a random mailbox name and encrypted data.** With an account it also keeps the username, the phone model, sign-in times and a shortened network address.
- Each phone sends its whole state when something changes, and at least every 30 minutes (every 5 while it shares app time).
- **The partner sees:** whether the Night Lock is on, quick passes used, whether I'm studying, workout and study status, wake and college status, my streak, my last 14 days, whether my guard is on, my breaks, requests and penalties, my penalty list, my fitness tests, my phone's battery level at the last sync, and tonight's Night Lock. Linked phones also share their **Activity and Logs** for the last 7 days (sleep and wake times only while Sleep is shared; a limit peek without the app's name). Shared routines and app time only if I turn them on. Never a location, and never my private tasks.
- **The partner can:** pick penalties, judge appeals, approve or deny sick days, exam nights and more-time requests, judge emergency unlocks, end penalties early, give extra time, and report breaks.
- **Partner controls:** linking is enough for my partner to change my settings directly, every change with a reason. Per area I can choose Direct, Ask first, or Off (Partner › Partner link › Permissions). The areas are Night Lock, Bedtime & wake, Alarms (my wake alarm is sent with them, to see and never to change), Workout plans, Study & school, App limits, Exceptions, and Emergency Unlock. Changes go phone to phone over the same encrypted link; the server is not involved. A change that arrives after I changed the same setting myself is refused. A paused routine resumes when we unlink.
- **App time and app locks:** "Share my app time" is one switch for every app, new ones included. My partner sees each day's total and the time per app, from the moment I turn it on (never earlier), and the days are kept with no end date. A day that hasn't arrived is shown as missing, not as zero. Turning sharing off, or unlinking, hides the history; it comes back when sharing is on again with the same partner, without the time in between. While both phones are signed in, each proves its account inside the encrypted state, so the same partner is known again under a new code; without accounts only the same code brings it back. A new partner, or another account, starts empty. "Allow app locks" is a separate choice: sharing app time never lets my partner change a lock. While it is off, my partner can't change any app rule (Night Lock rules, limits, lock windows) by any route, partner controls included. Each phone opts in on its own.
- **Phone unlocks:** I can choose to share the time of my last phone unlock (Partner › Partner link › Share my phone unlocks). It is off until I confirm it on my own phone, starts from that moment, sends only the newest time and never which app, and ends when I turn it off or unlink.
- **Names:** I can set my own name (shown to my partner) and a nickname for my partner. The Partner page and its sections, Partner activity, partner controls, Partner link and "Set by …" lines show the nickname, else the name my partner chose, else "Your partner". Home, lock screens, notifications and partner reviews always say "Your partner".
- Unlinking is possible, but the partner isn't told. The app warns: "Agree on this together first."

## 6. Other features

- **My Tasks** on Home: a private to-do list (add, complete, swipe through), only on this phone. Its title opens the whole list: Upcoming, Overdue, or any day I pick, where tasks can be edited, completed and undone. It is never synced, logged, backed up or exported.
- **My alarms** (Protect › Night › My alarms) is the one list of alarms. At the top: the next alarm with a countdown ("rings in 7 h 12 m"), then the Alarms switch. The wake alarm is one entry in the list, marked "👣 60 steps after": its days are the alarm days, and only one alarm has the wake check. Any other alarm can take it over ("Save as wake alarm"); the old wake time then stays in the list, turned off. The other alarms (mine, or set by my partner) just ring. Every alarm rings only while the Alarms switch is on. Setting or turning on an alarm shows "Rings in …".
- **Live alerts:** ongoing notifications with a running clock or a count. Timed ones, most urgent first: an emergency unlock, a running study session with its progress (a pomodoro day as 2 parts), the quick pass or peek time left, an app limit with 10 minutes or less left (only while that app is open), a bonus hour or the partner's extra time, a 5-minute break after a pomodoro when another is still needed, a lock window from 15 minutes before it starts, the Night Lock from 30 minutes before (the wind-down reminder), and on college days "Leave by" from 15 minutes before the leave time, then "College at" until the first lecture or the check-in. At most 2 show at once (1 while a workout or the wake check is counting). The workout shows today's count against its goal, and the wake check its steps of 60 with the on-time deadline. Android 16 shows them as Live Updates (status bar chip, lock screen, Samsung's Now Bar where the phone allows it); older Android shows ongoing notifications. Discreet mode keeps neutral words.
- **Weekly summary:** on Sunday evening, one notification for both partners with the week's wins (one for each routine done on a day), the broken rules that still stand, excuses and emergency unlocks, plus the partner's counts when linked and their phone was heard within the last day.
- **Notifications** (Settings › Notifications): whether notifications are on (with Sound and pop-ups in Android settings), a **Show live alerts** switch (on by default), whether Android 16 allows them as Live Updates, and the **Now Bar** on Samsung phones. When something isn't on, the Settings row shows a "Set up live alerts" button ("Set up live alerts & Now Bar" on Samsung) that takes the one missing step: Android's notification prompt, the switch, the Live countdowns category, or Android's Live Updates page.
- **Discreet mode** (Settings › Privacy & discreet mode): the app shows on the home screen as "Daily Planner" with a plain icon, and an optional PIN guards it: asked at the start and after more than 30 seconds away, then the same page is open again. Known bug: an open sheet can come back hidden behind Home, with only its keyboard showing, if the PIN's number pad is still up when the app opens; Back twice clears it. The recent apps view shows no picture of the app while a PIN is set. Every notification then shows "Daily Planner" with neutral text.
- **Export my data** (Privacy): settings, routines, logs, requests, penalties and app time counts as one JSON file I save where I like. It includes the contacts on my penalty list and my college place, and the file is not encrypted. Not included: my partner's data, private tasks, the saved daily app-time history, the PIN, the link code and the account sign-in.
- **Account & backup (optional):** username and password only (no email or phone number), and a printable 20-character recovery code; there is no email reset. The backup is encrypted on the phone, so the server can't read it. It can back up automatically once a day when I open the app. The server keeps the latest backup and up to 3 older ones. Restoring never deletes anything on the phone. Restored routines are held until I tap "Turn on", so nothing starts alarms or locks by itself. The password is never stored; the session is sealed with the Android Keystore. I can see signed-in phones, sign out the others, and delete the account. When the daily backup stops (signed out by the server, a newer backup from another phone, or 3 days of failures) or a backup waits to be restored, "Needs you" and the Settings row say so.
- **Android backup is off:** Android copies nothing of de-doom's, neither to the cloud nor to a new phone. A new phone gets data back only through de-doom's own encrypted backup.
- **App updates** (Settings › Updates): from my de-doom server, checked when the app opens and in the background (at most every 6 hours). Only an APK signed with the app's key, with the listed size and checksum, is accepted, and it goes through Android's own installer.
  - **Auto-update** is on by default and stays off if I turn it off. While on, a verified update installs by itself when de-doom isn't in use and nothing time-sensitive is running (not during study, a workout, a call, or the 30 minutes before the morning alarm). On Android 12+ Android can do this without asking; otherwise Android asks me to confirm.
  - **The update screen** ("Update required") covers the whole app until the newer version is installed: at once when auto-update is off, and with auto-update on when an update has been stuck for a week or Android needs my confirmation. If the update check fails, the app works normally.
- **Activity | Logs** (Activity tab): my own day, with a day picker. A day runs from 5:00 am to 5:00 am, for both phones. Activity shows the day's app time and my routines and protection events; a day whose entries were dropped from the full list says so. Logs shows updates, backups, sync problems and similar. A **Me | Partner** switch under the date shows the same for my partner; Partner › their activity › Activity & logs opens the partner's view too.
- **Guard gaps:** if the lock guard was off for a while and the phone was actually used in that gap, it goes in Logs, which my partner also sees. Log only, never a break.
- **Clock changes:** setting the clock by hand by 2 minutes or more (with automatic time off), or changing the time zone, goes in the log my partner sees.
- **Timers ignore the clock:** emergency unlocks, bonus and extra time, study sessions and quick passes run on time since the phone started, so changing the clock doesn't stretch them.
- **Alarm after a restart:** if the phone restarts in the night and isn't unlocked yet, the next morning alarm still rings.
- **Offline chip:** "Offline" shows next to the Partner pill while the phone can't reach the partner server.
- **Test tools** (Settings): "Test night lock for 3 minutes". There is no alarm test.

## 7. Screens

A bottom dock with **4 tabs: Home, Activity, Protect, Settings.** Everything else is a page that slides in on top. Every screen has the **Partner** pill at the top right; tapping it, or dragging it down, opens the Partner page: the pill's glass stretches left across the header, then unfolds down into the page, and the pill's place becomes the page's back arrow and title. Back, the edge swipe, a drag up on that header, or a tab in the dock sends it back into the pill; it can be caught and turned round halfway.

**The droplet** is a round button to the right of the dock, in the same refractive glass. It shows what is happening now and what comes next; Android's own notifications and live alerts cover the time de-doom is closed: each message is a notification of its own that opens its page or request, and one that waits for an answer goes by itself once it is answered, here or on the other phone, or is over. Sliding a finger along the dock moves a refracting lens inside the glass: it bends the page behind, the icons near it grow and lean, and each tab opens as it is crossed. Near Settings the droplet leans in, follows the finger up and down and joins the dock through a narrow bridge; it parts again on the way back or on release. The droplet's own glass stays plain and softly shaded throughout. The first unread notification grows the droplet out of the dock: the dock stretches, narrows and lifts, the droplet swells out of it, the neck pinches off and it bounces once. Later ones, a timer that starts, and any that arrive while a timer is on the droplet make it pulse; quick ones build on each other. With reduced motion there is no lens, bridge, growth or pulse. What it shows, first match wins: (1) while something runs (a workout, a study session or break, a quick pass or peek, an unlock, a lock window or the Night Lock soon, a college morning), or something comes up within the hour, a **ring** that drains around the minutes left (or the workout count); (2) with unread notifications, a **message icon**, and a tap opens the **list of notifications**; (3) the **next thing within 24 hours**, as its icon and time ("6:20"): alarms (only with the Alarms switch on), the Night Lock's start or end, lock windows, leaving for college, workouts and study planned in the Schedule, and penalties; (4) nothing ahead: the message icon alone. Tapping (1) or (3) swaps the two like liquid: the droplet flows out to a wide pill with the name, the clock (or "6:20 am · 7 h 12 m"), the messages button and, for study and workouts, a button to press and hold, while the dock draws in to a circle with the tab's icon. That circle brings the tabs back, and so do Back and 6 seconds without a touch. Tapping the open pill opens its page or tab, or, for something still ahead with more after it, **Now and next**. With several timers running, a sideways swipe moves between them; a timer that finishes says so for about two seconds and the next one takes its place. **Holding** the button of a study session starts a 5-minute break; holding it for a workout pauses or resumes it. A small **glass badge** counts only what waits for me (at most "99+", none at zero), and a tap on it opens the list, also while a timer runs. It works with "Show live alerts" off too. The app limit countdown is not shown here (it only counts while the limited app is open).

**The list of notifications.** A tap on the message icon, or an upward pull from any state of the droplet, turns the droplet itself into a rounded glass card above the dock, about 40% of the screen high, while the page dims; the finger can stop and go back at any point. The X, a tap outside, a downward pull on its header or Back turns it into the droplet again. At the top, **Needs you** holds everything that waits for me, and nothing else in the app shows it: setup steps left, restored routines that are off, a penalty picked from my list, broken rules, my partner's requests, their emergency unlocks to judge, their appeals, penalties to pick, and their changes to my phone that need my approval; then my own requests until they are answered. A tap opens the page, or a sheet to approve or decline. A row stays until it is dealt with. Broken rules, optional setup and my own requests are not in the badge. Below, **Received** keeps every notification de-doom sent this phone (partner news, missed rules, penalties, rewards, reminders, alarms that rang, Night Lock, finished study sessions, blocked calls, the weekly review, app updates), newest first, each with its icon, title, a one-line preview and its age: the last 100, up to 14 days, even if it was swiped away or notifications are off. Opening the list reads nothing: tapping a row unfolds it in place and marks it read, one row at a time. One that arrives while the list is open slides in at the top; while a row is unfolded or the list is scrolled, what is being read stays where it is. Closing keeps the unfolded row and the place in the list, unless something new came in the meantime: then it opens at the top. Alarms that rang and the nightly Night Lock note are not counted as unread. Live countdowns are not kept there, nor an alarm that rang before the first unlock after a restart. With reduced motion it opens and closes at once.

**Now and next** (at the end of that list, or from the open droplet) lists everything running and everything ahead within 24 hours, each with its time left; a tap opens its page.

- **Home:** the date, with a "Guard on / Guard off" chip, and the light/dark switch at the top left (on Home only). Then:
  - Quiet safety-net lines, only when they apply: practice week days left, free sick days left this month, and at night "Emergency unlock is always on the lock screen."
  - **Your day:** the next item (title, time, state, and one action such as "Check in" or "Do my wake check"), then "Later". On an empty day it says "Nothing planned" with a Schedule button. "Adjust today" sits at the top.
  - **My Tasks** (private).
- **Activity:** Activity | Logs by day, for Me or Partner (the switch under the date).
- **Protect:** what's on now (guard, Night Lock, any unlock or pass), then:
  - **Rules** card: the lock guard and "Lock all games".
  - **Night** card: Night Lock, Bedtime and My alarms.
  - The app list (search, and the apps with their own rule or limit), then Games, Always open, Blocked websites, App limits & lock windows, and a **Quick Peek** button that shows tonight's passes.
- **Settings:** Permissions & setup, Account & backup, App preferences (Notifications, Routines, Schedule, Privacy & discreet mode, Test tools), and Updates.
- **Partner page:** on top a dashboard of my partner's phone now: name, last sync, today's screen time, the last phone unlock, and two glass drops, the Night Lock moon and the Emergency Unlock bolt. An active drop glows and slowly pulses; an inactive one is grey. A tap only ripples a drop; pressing and holding it turns the drop itself into a card with the details (Night Lock: start, latest end and a request waiting for my answer; Emergency Unlock: a live countdown, when it locks again and the reason), and closing turns it back. What wasn't sent reads "Not shared", what hasn't arrived "Waiting for sync", and old data keeps its time. Below it four sections, with my partner's name: **Manage their phone** (Night Lock, app locks, limits, alarms, workout, study, exceptions, extra time, emergency unlock, and the changes I sent), **Requests** (what needs my answer, new requests, mine, penalties and appeals, report a break), **their activity** (read only: phone usage, last unlock, Night Lock history, daily progress, shared routines, logs, fitness) and **Partner link** (link details, what I share, what each of us may change, my rules and penalty list).
- **Setup steps:** lock guard (Accessibility), notifications, physical activity, show on top of other apps, full-screen alarm (Android 14+), exact alarms, battery unrestricted, and call penalties (optional).
- **Lock screen:** a full-screen overlay drawn by the lock guard (needed on OnePlus and Android 17, which block apps from opening screens in the background). It says why the app is locked and when the lock lifts, and offers whichever apply: Quick Peek, limit peek, ask for more time, emergency unlock, and on a locked website a new tab. It leaves by itself for a call, an alarm, the power button, Back or another app; the locked app locks again when opened. Loosening a rule during the Night Lock counts at once and is noted in Activity.

### Look and feel ("Smoked Ice")
- A live **Smoked Ice** wallpaper: soft frost that drifts over a dark base. A swipe wipes the frost clear along the finger (not one on the dock, the droplet or the Partner pill), and buttons and switches push the smoke around them. Dark look: graphite and slate-blue frost. Light look: pearl frost over cool slate. Older phones and reduced motion get a still picture of it.
- **Translucent liquid-glass cards** with a bright rim along the top, warm off-white text in the dark look and near-black in the light one. Green for on and done, amber for attention, rose for bad.
- **Light and dark:** a sun / moon switch on Home. Before the first choice it follows the phone.
- **Floating glass pill dock** at the bottom, in clear refractive glass, with the droplet beside it (above). A selection lens sits under the chosen tab. Pressing and dragging bends the glass; sliding along it opens each tab it crosses.
- **The lock screen** plays a muted, looping "Smoked Ice" video behind the words, with a still frame when motion is reduced. The alarm and wake-check screens use the still frost.
- **Copy is short and plain.** It never says more than it needs to.

## 8. Principles I care about

- **Privacy first:** the lock guard reads only which app is in front and the browser's address bar. Nothing else on screen is read, stored or sent. "View my app usage" reads Android's own usage records, only if I give Usage access. There is no location tracking (one fix at college check-in, never shared), and no camera. Partner data is end-to-end encrypted today: the server only relays encrypted state. A planned move of all data to the server would let it read most data; I'll say so plainly if that ships.
- **Fair, not cruel:** penalties come only from your own pre-agreed list, there is always an emergency way out, a practice week, sick days and appeals. "Unverified" is never treated as guilty. Excuses are allowed, but never hidden.
- **Nothing happens behind my back:** no auto-started routines or alarms after a restore, no auto-picked penalties, every partner-controls change carries a reason, and updates install by themselves only while Auto-update is on.
- **Works on real phones:** exact alarms, overlay lock screens, battery-optimization exemptions, restarts in the night, clock changes, and OnePlus/ColorOS quirks are all handled.

## 9. How it's built

- **Android app:** Kotlin, Jetpack Compose with Material 3, and kotlinx.serialization. There are almost no other dependencies. minSdk 29 (Android 10), target and compile SDK 36, Java 17. One module, all code in `app/src/main/java/com/dedoom/app/`, about 38,000 lines in some 140 files.
  - Key Android pieces: an AccessibilityService (`GuardService`, the lock guard), an overlay lock screen (`BlockOverlay`, background in `LockBackdrop`), AlarmManager alarm-clock entries (`Scheduler`), full-screen alarm and wake-check activities, a locked-boot alarm (`LockedBoot`), a foreground "health" service for workout counting (`WorkoutService`), call screening and redirection services for call penalties (`CallGuard`, `CallRedirect`), and Android's own installer for updates (`Updater`).
  - Data is kept locally in SharedPreferences, as JSON lists for breaks, requests and penalties. Private tasks sit in one file in the app's no-backup folder.
  - Pure logic (no Android) has JUnit tests in `app/src/test/java/com/dedoom/app/`: accounts, backup and restore, export, updates, alarms, night, schedule, day plan, sleep and steps, study breaks, rules and penalties, partner link, sharing, app-time history and controls, notifications and the droplet, the dock's motion and shapes, private tasks.
  - App ID: `com.dedoom.app.spaceqa`. Build with `./gradlew assembleDebug`. The server address goes in `local.properties` as `dedoom.server=https://…/dedoom`. Typing it in the app is possible only in debug builds or builds made without one.
- **Server:** Python, behind Caddy, with systemd services.
  - A small **relay** (`relay_deployed.py`; `relay.py` is a later version that was never deployed) passes the encrypted partner state between the phones. Partner sync still goes through it.
  - An **API** (FastAPI, PostgreSQL, `api.py` and `account_routes.py`). The app uses its account routes for sign-in and the encrypted backup. Its `/v1/*` routes (records, sync, change feed, partner links and actions, import, WebSocket) and the Firebase push pieces exist on the server, but the app doesn't call them yet.
  - Free text in the database is encrypted with AES-GCM using a server data key, with key rotation. Database backups run daily and are age-encrypted; `docs/RESTORE.md` is the restore guide.
  - **Planned:** `docs/2026-12-12-postgres-firebase-plan.md` moves all data to PostgreSQL (the phone keeps a cache, the relay goes away, Firebase push wakes phones). That would let the server read most data; only free text would stay sealed.

## 10. What I want you to help with

<!-- Write your request here: e.g. a new feature, a bug, a redesign, store listing text, etc. -->
