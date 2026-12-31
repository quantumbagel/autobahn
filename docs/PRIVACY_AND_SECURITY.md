<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Privacy and security

What Autobahn can access, stores and sends, taken from the source, the merged release manifest and the module READMEs.
[What has been tested](TESTED.md) is tracked in one place. The app has a shorter version under **Settings → Privacy & security**.

With the assistant off (the default) and no car setup or session, nothing leaves the device, with one exception: if you
dictate a message reply, Android's speech recognition may send the audio to its own servers. There is no account, no
analytics and no crash reporting, and Android backup and device transfer are off for every file Autobahn writes.

## Permissions of the release build

This table was compared on 2026-12-26 with the merged release manifest of `:app` built that day
(`app/build/intermediates/merged_manifests/release/processReleaseManifest/AndroidManifest.xml`). The app itself declares
the permissions for the battery, for timers and alarms, and for Do Not Disturb; its libraries add the others. The rows for contacts, calls, text messages, the calendar, Do Not Disturb and location came on 2026-12-30, from the source. There is no
background location, storage or camera permission, none to read text messages or the call log, and none to read the phone's state.

| Permission | From | What it is for, and when it is first used |
| --- | --- | --- |
| `INTERNET` | `:car`, `:assistant-android` | Local TCP to the car during wireless projection. Separately, requests to the AI, voice, search and places services you configured and to the [open ones for the weather and places](#weather-and-places-near-you), when the assistant is on or you test a connection, and to the site of a web page the assistant reads for you. |
| `RECORD_AUDIO` | `:assistant-android` | Speech input. Android asks the first time you press Talk with the assistant on, answer a message by voice, or tap **Allow** in Settings → Setup or on **Ready for the car**. It never asks because of something you did in the car. If you deny it, typed conversation still works. While projecting, the car's microphone is used instead. |
| `READ_CONTACTS` | `:assistant-android` | Finds who you name when you ask the assistant to call or write to somebody. Contacts are read for that request, compared on the phone and not kept. |
| `CALL_PHONE`, `ANSWER_PHONE_CALLS` | `:assistant-android` | Places a call you asked for, and answers, declines or ends one where the call's notification has no button for it. Never an emergency number. |
| `SEND_SMS` | `:assistant-android` | Sends a text message you asked for. Android keeps it in your messages app. It gives no access to messages you have. From Android 15, a copy from outside a store needs **Allow restricted settings** first. |
| `READ_CALENDAR`, `WRITE_CALENDAR` | `:assistant-android` | Telling you what is next, going to an event, and adding, moving or deleting one. Android asks when you tap **Allow** on **Ready for the car**, or the first time you ask about your calendar on the phone. It never asks because of something you did in the car. Nothing is read until you ask about your calendar. |
| `ACCESS_NOTIFICATION_POLICY` | `:app` | Turning Do Not Disturb on and off by voice. It only puts Autobahn on Android's list of apps that may; you turn it on there. |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | `:car` | Keeps projection running. Starts when you plug in a car, tap **Connect via USB** or select a paired wireless device. |
| `CHANGE_NETWORK_STATE` | `:car` | Requests temporary car Wi-Fi. Android 14+ also requires it for the connected-device foreground service. |
| `ACCESS_NETWORK_STATE` | `:car`, `:assistant-android` | Network availability and loss during wireless projection. Whether there is a network at all when you ask the assistant something. |
| `ACCESS_WIFI_STATE` | `:car` | Checks only whether Wi-Fi is on, to tell you before and after a wireless attempt. |
| `BLUETOOTH` (API ≤30), `BLUETOOTH_CONNECT` (API 31+) | `:car` | Lists paired devices and their cached services, publishes a pairing record if you ask for one, and connects to the device you select. The app does no discovery. |
| `ACCESS_COARSE_LOCATION` | `:car` | Where you are, approximately, when you ask for the weather or something near you. Allowed under **Ready for the car**, or in place on the phone the first time you ask. See [where you are](#where-you-are). |
| `ACCESS_FINE_LOCATION` | `:car` | Only to remember where you parked, or to save the place you are at. Asked when you turn on **Remember where I parked** (Settings → Car display). |
| Both, on API ≤32 | `:car` | Wireless setup requests both to join the car's Wi-Fi, and you have to allow precise location. Connecting doesn't read where you are. From Android 13 on wireless setup asks for nearby devices instead, never for location. |
| `FOREGROUND_SERVICE_LOCATION` | `:car` | Lets a car session look up where you are while the phone is locked, if you allowed location. The session asks Android for this only then. |
| `NEARBY_WIFI_DEVICES` (API 33+) | `:car` | Joins the car's Wi-Fi (`neverForLocation`). |
| `ACCESS_LOCAL_NETWORK` (API 37+) | `:car` | Connects to the car's local TCP endpoint. |
| `WAKE_LOCK` | `:car` | A partial wake lock (processor only) during a car session, so the picture and touches do not stop. Released when the session ends. |
| `POST_NOTIFICATIONS` | `:car` | Optional. On Android 13+ the Car display page asks when you turn on the car display or look for a USB car. If you deny it, stop projection from that page instead of the notification. An automation's notice also needs it while no display shows the dashboard, and so does the offer to open Autobahn when charging starts. |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | `:app` | Lets Settings → Setup open Android's battery dialog when you tap **Allow** there. Nothing changes unless you accept, and you can undo it in Android's battery settings. |
| `USE_EXACT_ALARM` (API 33+), `SCHEDULE_EXACT_ALARM` (API 31 and 32) | `:app` | Timers, reminders and alarms ring on time with the screen off and Autobahn closed. The first comes with the installation and is meant for apps whose timers and alarms people rely on, so there is nothing to ask, least of all in the car. Android 12 has only the second, which is on until you turn it off in Android's settings. Used only once you set one. |
| `RECEIVE_BOOT_COMPLETED` | `:app` | Android forgets alarms when the phone restarts. The receiver that sets them again is turned off, and on only while a timer or a timed reminder waits. |
| `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | `:app` | Lets a timer or an alarm ring on with Autobahn closed: Android's own kind of service for apps with exact alarms. It runs only while something rings on the phone, for ten minutes at most. |
| `com.android.alarm.permission.SET_ALARM` | `:app` | Asks your clock app for an alarm when you say "wake me at seven". Your clock app sets it. |
| `dev.quantumbagel.autobahn.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX | A signature-level permission AndroidX generates so that Autobahn's dynamic receivers are not exported. Only Autobahn holds it. |
| `moe.shizuku.manager.permission.API_V23` | `:windows`, from Shizuku's library manifest | Shizuku's permission for apps that use its API. Nothing runs through Shizuku until it is installed and running and you allow Autobahn in Shizuku's dialog, which **Allow** on the App windows page opens. Used only to start App windows, which Autobahn requires. Starting it from a computer needs no Shizuku. |

### Other manifest entries

- **The USB accessory attach activity** (`:car`, exported): Android starts it when you plug in a car and have chosen
  Autobahn. It shows nothing and starts the service. USB needs no permission in advance; Android asks when you plug in.
- **The media listener and the accessibility service** (`:assistant-android`), both declared disabled: the listener
  reads the playback state of other apps' media sessions and can play or pause them; the accessibility service is for
  assisted control. Each needs two steps: Autobahn's own switch, which enables the component (**See and control what plays** or **Use apps for you** in
  Settings → Assistant → **Apps**), then **Autobahn media** or **Autobahn assisted control** in Android's
  settings. **Ready for the car** does both with one button. There, one card has what needs access to your notifications: music, your route, messages and who's calling. It turns on only what you leave
  checked. If that is more than music, it opens the broader [notifications listener](#notification-access-alerts-calls-and-the-next-turn), which is enough for music too. Nothing else needs these two.
- **The notifications listener** (`:app`, not exported), also declared disabled: see [notification
  access](#notification-access-alerts-calls-and-the-next-turn).
- **Autobahn as the home app** (`:app`): an activity alias, declared disabled. **Use Autobahn as the home app** in
  Settings → Dashboard enables it and then opens Android's own chooser; only Android can make Autobahn the home
  app. It adds no permission.
- **The charging job** (`:app`, not exported): scheduled only while **Open Autobahn when charging starts** is on. It
  learns only that the device is charging, then opens Autobahn (if it is the home app) or leaves a notification.
- **Timers and reminders** (`:app`, none of it exported): `DayReceiver` hears Android's alarm and the buttons of the notification,
  through Autobahn's own pending intents. `ClockReceiver` hears of a restart, an update, a changed clock or time zone, and is declared
  disabled (above). `RingService` runs while something rings.
- **The layout import activity** (`:app`, `LayoutImportActivity`, exported): another app can hand Autobahn one JSON file
  through Android's share sheet or Open with. It accepts only a `content` address, never a path or one of Autobahn's
  own, and reads at most 64 KB. It shows nothing itself, and nothing is added until you check the preview and tap Add.
- **The place sharing activity** (`:app`, `PlaceShareActivity`, exported): another app can hand Autobahn text or a
  `geo:` place. It reads at most 2,000 characters, opens no file, follows no link and makes no network request, so for a
  shortened map link it has only the words beside it. It shows what it found, and nothing is kept or opened until you
  press Save or Go. Saved places hold the address or position, in `files/places/places.json` and in any backup you make.
  The last eight places you went to without saving are in that file too, so that automations can use them, but never in a
  backup. Ask the assistant to correct, rename or forget a place, or to clear the recent ones.
- **The sharing provider** (`:app`, AndroidX `FileProvider`, not exported): gives the app you choose access to the one
  layout file or assistant recording you share. It can reach only `cache/shared-layouts/` and `cache/shared-recordings/`, which each hold one file until the next share.
  **Delete recordings** removes the shared copy too.
- **The App windows provider** (`:windows`, exported): guarded by `INJECT_EVENTS`, a permission no installed app can
  hold. See the [trust model](#app-windows-mode-trust-model-and-how-to-turn-it-off).
- **The Shizuku provider** (`rikka.shizuku.ShizukuProvider`, from Shizuku's library, authority
  `<applicationId>.shizuku`, exported): the Shizuku service uses it to hand the app its binder. It is guarded by
  `android.permission.INTERACT_ACROSS_USERS_FULL`, which ordinary apps cannot hold. Every time the app starts, whether
  or not you use Shizuku, its `onCreate` runs Shizuku's `Sui.init` probe: one binder lookup, inside Shizuku's library,
  for Sui (a root implementation of the same API). The probe runs none of Autobahn's code, sends nothing off the phone
  and starts nothing.
- **`<queries>`** visibility declarations: launcher activities, media browser, speech and text-to-speech services,
  `geo:` and navigation links, USB accessory, and the Shizuku app `moe.shizuku.privileged.api`, so the App windows page
  can tell "not installed" from "not running". There is no `QUERY_ALL_PACKAGES`.
- **The profile installer receiver** (AndroidX, exported): lets Android's own tools install the app's compilation
  profile. It is guarded by `DUMP`, which ordinary apps cannot hold.
- **Debug builds only:** the simulated head unit also uses `INTERNET` for loopback (127.0.0.1). Debug builds also declare
  `FOREGROUND_SERVICE_MEDIA_PROJECTION` for a playback capture test, and an exported receiver for adb commands, guarded by
  `DUMP`.

### Notification access: alerts, calls and the next turn

Four switches in **Settings → Notifications** share one listener: **Show notifications in Autobahn**, **Show calls on the car
display**, **Show the next turn** and **Let the assistant read and answer messages**, which is also **Messages** on the page **Ready for the car**, as **Who’s calling** there is the switch for calls. All are off by default, and turning one on does not turn on the others. You also
have to allow **Autobahn notifications** in Android's notification access settings. That grant is broad: Android lets the
listener read all your notifications. What Autobahn does with them depends on the switches.

Once **Autobahn notifications** is allowed, Now playing uses that access too and you do not need to allow **Autobahn
media** as well. Your media switch still decides whether Now playing uses it.

Turning notifications off resets the summary and car display choices. The listener is disabled when all four switches are
off, but the Android grant stays until you revoke it in Android's settings.

**Notifications**

- **When Android connects the listener,** as Autobahn starts or after you allow it, Autobahn goes once through the notifications that are there, by the same rules. Those are listed without a banner. After
  that it looks only at new ones.
- **What gets in.** While the device is awake and unlocked, Autobahn accepts new personal alerts for messages, email,
  social updates, events, reminders, alarms and missed calls. The edge shows the icon of the app that has something new; the page behind
  the time lists them. An app
  that does not say what kind of alert it sends is left out until you turn it on under **Other apps**. Its package name
  stays in that list until the listener ends; the apps you allow are saved in the `home_banners` preferences. Secret
  notifications, work profiles, silent channels, suppressed alerts and your own replies are ignored.
- **What is shown.** By default, the app and alert type. **Show sender and message** adds the sender or title and a
  bounded excerpt. **Include private messages** adds text that Android marks private, which can include
  sensitive codes. **On the car display** is a separate choice: same as your phone (the default), app only, sender, or
  sender and message. Passengers can see it.
- **What is kept.** The page keeps up to 40 current items in memory, with
  grouping keys, display text and action tokens. The list survives opening a settings page but not lock
  (outside a car session), loss of the Android grant, trip end, Clear all or process exit. To tell a new message from a repeat, Autobahn also keeps, in
  memory only and for up to 200 notifications, the time of the newest message and a number computed from its text, never
  the text. None of this is saved to disk or logged. The assistant doesn't use this list. It looks at the
  notifications themselves, with [a switch of its own](#messages-calls-and-contacts-with-the-assistant).
- **While the phone is locked** in a car session, the car display goes on showing what it may show of an alert, so that text stays in
  memory and **passengers can read it**. Turn off **Also show this while your phone is locked** to keep only the app and alert type; after you
  unlock, Autobahn then looks up the listed notifications by key and restores the content of those still in Android's shade. Either way
  the phone shows nothing. Actions are gone, and nothing can be opened or answered until you unlock, unless you
  [allowed this car](#apps-in-the-car-while-your-phone-is-locked) while your phone is locked. The pictures of apps in the set view are dropped where the apps stop.
- **Opening one.** A tap checks interaction policy, access and lock state again. The action can wait up to 30 seconds
  for handoff and runs only once. Autobahn sends the posting app's content intent to its confirmed pane or the phone. The intent must open an activity of the same app and user; Android 10 and 11 cannot tell, so
  nothing can be opened there. **There is no fallback:** if the intent is missing, canceled or refused, the open fails
  and Autobahn does not start the app another way. Android can still redirect a launch it accepted.
- **Dismissing one** clears it from both Autobahn displays, not from Android's notifications.
- **Per app,** Silent shows no icon on the edge and Muted skips the page too. These choices and the display profiles
  are stored in the `display` preferences and included in a [backup you
  make](#profile-export-what-is-in-it-and-what-is-not).

**Hear it and Reply** are buttons on an eligible preview. They work without the assistant.

- **Hear it** reads the newest message, or all the unread ones in that conversation, up to 1,000 characters kept in
  memory beside the preview. The text goes to the installed Android TTS engine, using a voice marked offline, in
  whatever language it is written, and to no AI service. While a car display runs, the engine writes the speech to
  a file in the app's cache, which goes to the car and is deleted at once. People nearby may hear it. Stop, Talk or
  another app taking the sound ends it.
- **Reply** requires Android 12+, a visible sender or message on that display and a single supported free-form reply action. You can
  say it, pick a short answer (the app's own, or three of Autobahn's) or type it on the phone.
- **Saying a reply** opens the microphone for one sentence, with the same visible sign as Talk. It is the microphone
  Talk would use: the car's while a car display runs, and never the phone's in its place. The audio goes to Android's
  speech recognition, on the phone where possible, otherwise to the installed recognition service, which may use its own
  servers. No AI service gets it, and the assistant does not need to be on.
- **Sending.** A reply made here is sent only when you have reviewed it and tap Send, and not if the notification has since moved
  to another conversation. Autobahn passes the draft to the posting app through Android RemoteInput; that app handles
  delivery. Autobahn does not save drafts.

**Calls.** Autobahn reads only a notification that says a phone is ringing (Android's incoming call style, or the call
category with a full-screen request), and the phone app's own lasting one while Android's sound mode says that it rings or that a call goes on. It keeps the caller's name in memory until the call notification ends and shows it
on the car display, also while the phone is locked. Answer and Decline press that notification's own call-style buttons. Where the
phone app's has none, Android's telecom service does it, if you allowed **Calls** on **Ready for the car**. Otherwise they are absent. Of a call that goes on it keeps who is on the line in the same way, and its own Hang up button for the assistant. Autobahn is not a phone app, needs no phone permission to show a call and never touches the call's
sound. Reading aloud, dictation and Talk stop when it rings. If you then press Talk, the microphone opens so that you can say "answer".

**Next turn.** Autobahn reads the title, text and subtext of a known map app's ongoing notification. It keeps the
distance, turn, road and arrival time in memory until the next update, for at most three minutes, and shows them on both
displays, on the car display also while the phone is locked. They are never stored or logged. If you ask the assistant about your route, it reads them;
**Places and route** under [Private data](#private-data-by-kind) decides whether your AI service gets them. It also keeps that notification's button for ending
the route, and presses it only when you ask to end navigation. It takes a button only if its whole label says so, it belongs to the map app, opens no screen and needs no
unlocking (Android 12+).
While a route is running, Autobahn asks before an automation or a shared place ends it. The assistant just starts the new one and says that it takes the place of the old one.

### Where you are

Autobahn has one place in its code that looks up a position (`:app`'s `places/Here.kt`).

- **When.** When you ask for the weather, for something near you or on your way, how far away you parked, or to save the place you are at. And if you turned on
  **Remember where I parked**, when the car says it's in Park or a session with it ends. It never follows you, and never looks in the background: only while Autobahn is on your phone's screen
  or a car is connected.
- **How.** It takes the last position your phone knew if that is fresh enough, else it asks once, for up to 8 seconds. It uses Android's own location service, not a library of Google's.
- **What is kept.** Nothing, except the last parking spot: its position, accuracy and time, on this phone, until the next one replaces it, you ask the assistant to forget it or turn the switch off.
  It isn't in any backup.
- **Who gets it.** The [weather and places services](#weather-and-places-near-you), rounded to about a kilometer, or as squares of the map about 2 km wide. Your AI service never gets the coordinates. If you ask for places near you,
  it gets how far and in which direction they are, which tells it about where you are. Turn off **Where you are** under [Private data](#private-data-by-kind) to keep that on your phone.

### Media

- **Media artwork.** With notification access, the edge can show the cover of what plays on
  the dashboard, including on the car display. It keeps a thumbnail of at most 256 × 256 pixels, in memory only.
  Autobahn does not fetch artwork URLs or send covers to the assistant.
- **Resuming music.** With media access, Autobahn remembers the package name of the app that played last, never what it
  played. Resume binds that app's media library service for up to half a minute and asks it to play, or sends one media
  play key through Android, which picks the player. **Resume music when the car connects** (off by default) does this
  once per connection. It checks the kinds of audio outputs in use, whether anything is playing and whether there is a
  call, and stores none of it. The assistant plays "some jazz" in that app, too.

## What is stored on the device, and where

| What | Where | Notes |
| --- | --- | --- |
| Screens: layout, rail, theme, named screens, up to 50 earlier versions for Undo | `files/screens/screens.json`, with `.bak`, `.tmp` and `.corrupt-<time>` | App-private. An unreadable file is moved aside, never deleted. Unsaved changes are never written. |
| Your first-launch choice | Private preferences `autobahn-prefs` | One value. |
| Per car: the saved screen and theme mode last used, keyed by what the car calls itself (make, model, year) or, if it says nothing, by picture size | Private preferences | The car's own text identifies the car; Autobahn does not log it. |
| Per car: its current layout, pins and Undo history, under the same key | `screens/cars/<digest>/`, private files | The key is stored inside that directory; its name is a digest of it. |
| Per car: the default screen it opens with | Private preferences | A screen name. |
| Cars that connected over wireless (at most 8): Bluetooth address, name, when last used | Private preferences `autobahn-known-cars` | For connecting with one tap. **Forget** removes it. Never exported, logged or shared. |
| Your answer for each car, whether it may be used while your phone is locked (at most 24) | Private preferences `autobahn-cars-while-locked` | The car's name, when it last connected, and numbers computed from its certificate, names and Bluetooth addresses. Never exported, logged or shared. |
| Per car: picture size, position and touch correction, under the same key or, for a car that says nothing, its screen | Private preferences `autobahn-car-pictures` | **Reset picture and touch** on the Car display page removes it. Never exported, logged or shared. |
| The last 20 attempts to connect to a car: times, codes, message ids and sizes, steps taken for heat or memory, what kinds of services the car listed, and its make, model and year | `noBackupFilesDir/car-history/attempts.bin` | No names, addresses, serials, network data or contents. **Clear this list** deletes it. Copy and Share show the exact text first; the car is left out unless you ask. |
| Per car: how it reports its gear (your setting, and what Autobahn learned), and how long Park is kept without speed or driving-status data (10 s unless you change it) | `noBackupFilesDir/vehicle/gear-delivery.json` | Verdict, a small amount of evidence and the reason for each change. |
| Per car: the size of its display and what it calls itself, so layouts keep fitting it | Private preferences `autobahn-car-displays` | You can see and remove them in Settings → Dashboard. Not in a backup. |
| The folder for automatic backups and what was written there | Private preferences `autobahn-automatic-backup` | Only while automatic backup is on. |
| Whether Autobahn opens when charging starts, and when it looks again | Private preferences `autobahn-mounted` | Two values. Only while it is or was on. |
| A counter for car session ids | Private preferences `autobahn-car-sessions` | One number; the id also has a random tag. Neither identifies the car. |
| The profile as it was before the last import | `files/profiles/before-import.json` | For undoing an import completely. Same contents as an export (below). |
| Projection identity | `noBackupFilesDir/car-identity/` | The encrypted file; its key is in Android Keystore. See [credentials](#how-the-credentials-are-stored). |
| What you call somebody, and how often you wrote to or called a contact with the assistant | `noBackupFilesDir/assistant/people.json` | A contact's name and Android's key for it. No number and no message. See and delete it in Settings → Assistant → Memory. Never exported, or sent to a provider. |
| Ways through apps that worked, so that the next time needs no AI provider | `noBackupFilesDir/assistant/ways.json` | The app, its version, when it was last used, and a sentence and steps such as "play … season … in …". Only words from a fixed list in Autobahn can be in them, never yours or an app's. Which apps are listed shows what you ask for by voice. Kept without asking you. See and forget them in Settings → Assistant → Memory. Also which apps, in which version, showed nothing when they were handed a search. Never exported, or sent to a provider. |
| AI provider key, search and places keys and tokens | `noBackupFilesDir/assistant/vault-<name>.bin` | One encrypted file and one Keystore key per credential. See [credentials](#how-the-credentials-are-stored). |
| Assistant settings, per-app grants, your choices in **When to ask** and **Privacy**, preferences you chose to keep | Private preferences and `noBackupFilesDir` | Endpoint and model name are not secrets; keys and tokens are never stored here. |
| Only if you turn on **Record what happens**: each step of the assistant | `noBackupFilesDir/assistant-journal/` | Private words. See [below](#recordings-of-the-assistant). |
| Which calendar new events go to, if you had to choose | Private preferences `assistant_calendar` | One number. Events themselves are never copied or kept. |
| Your approved automations and a record of when each ran | `noBackupFilesDir/automations/rules.json`, `ledger.json` | Rules and times; no conversation text. |
| Your timers and reminders | `noBackupFilesDir/day/time.json` | What you called them, when they are due and whether they were told. A reminder that comes once goes a day after it was told. An unreadable file is moved aside, never deleted. |
| Your lists and notes | `noBackupFilesDir/day/lists.json` | Your text, what is done, and whether you said it yourself. Settings → Timers and lists shows and removes all of it, and shares a list as text with an app you choose. Not in a backup, because notes hold whatever you say. |
| The last 20 failures of Autobahn itself: time, version, the exceptions' class names, and up to 12 of Autobahn's own stack frames | `noBackupFilesDir/health/crashes` | Never an exception's message or another app's frames. Nothing is sent automatically. Settings → Health builds one text from this list, what is held back now for heat or memory, how Android says Autobahn ended before, and the connections above, and shows all of it before you copy or share it. **Clear problems** there deletes the list. |
| Failed starts in a row, and the running start's process id and time | `noBackupFilesDir/health/starts` | Used to decide on a safe start. No content. |
| Where you parked last, and whether to remember it | Private preferences `parking` | One spot. Turning **Remember where I parked** off deletes it. Not in a backup. |
| The map app you chose for routes | Private preferences `map-app` | A package name. Not in a backup. |
| The app that played music last, and whether to resume it when the car connects | Private preferences `music` | A package name and one switch. Not in a backup. |
| App windows | Nothing | The companion keeps no data and records nothing. |

Autobahn writes outside app-private storage only when you export a **backup**, pick a folder for automatic backups or
**share a layout**. (Developer experiments, `:labs` and the instrumented tests, write result files to the test app's own
external files directory.) A recording leaves the app only when you share it. Uninstalling deletes everything Autobahn stored. Backup files you exported stay where you put
them.

### Profile export: what is in it and what is not

Settings → Backup & restore writes one JSON document (`autobahn-profile`, schema 2) with:

- the live screen (every arrangement, the rail with pinned shortcuts, the theme) and the saved screens
- for each car, the remembered and default screen and theme mode, keyed by what the car calls itself or its picture size
- the automations, the places you saved, how each app opens and its alerts, and the units
- the assistant's voice and verbosity

**The file is personal.** A saved place can be your home address, so keep the file where only you can read it.

**Never in it:** the projection identity, any AI key or credential, anything else from a vault, the provider, search and
places endpoints (omitted entirely, because a URL may carry a credential), per-app grants, your choices in **When to ask** and **Privacy**,
kept memory, timers, reminders, lists and notes, notification access and recent places. An automation's approval and run times are left out too, so an imported automation does
nothing until you approve it on this device. The format has no field for
gear-delivery settings or known car displays.

`ProfileTest` pins every field name that can be serialized. Schema 1 files can still be read; they have none of the
newer parts and change none of them. `:app`'s `ProfileCodec` refuses files over 256 KB or nested deeper than 32 levels
and says why. You see a preview before an import changes anything.

**Automatic backup** is off until you pick a folder in Android's folder picker. Autobahn then writes the same file there
about 30 seconds after something in it changes, one a day, and deletes its own files older than the last five days. It
keeps access to that one folder until you choose another or turn automatic backup off; the files stay. If another app
syncs or shares the folder, that app has them too.

### Sharing one layout: what is in it and what is not

**Share** on a saved layout writes one `autobahn-layout` file (schema 1): the layout's name, its windows (apps
by package and name), how they are arranged per display shape, and which of the apps
are for maps or music. Anyone who gets the file can see the layout's name and its apps.

**Never in it:** anything about a car, the rail and its pins, the theme or picture, other layouts, places, automations
or settings.

## What can leave the device, to whom, after which action

### To the car

**Over USB or the Wi-Fi connection you selected,** the car gets the dashboard picture and assistant replies as audio. It
sends back touches, keys, its microphone, and its speed, gear, parking brake, driving-restriction and night readings.

**Wireless setup (optional).** Tap **Connect wirelessly**; Android then asks for the permissions it needs. The
picker lists paired devices and cached service hints without scanning.

- **Pairing.** **Pair a new car** temporarily publishes a Bluetooth service named `Autobahn Wireless` with the
  wireless Android Auto UUID. Other devices that query the tablet's services can see it. Android handles discovery and
  pairing in Settings and keeps the pairing until you forget it. Autobahn never accepts inbound sessions, and closes the
  secure listening socket when you return, when you cancel or after two minutes. Pairing does not start projection.
- **Connecting.** When you select a paired device, the car sends its WPA2-Personal credentials and private IPv4 endpoint
  over Bluetooth RFCOMM (WPP). Android may ask you to approve a temporary local-only Wi-Fi connection. Only the
  projection TCP socket uses that network; Autobahn does not redirect other traffic or fall back to the default network.
  It does not save the credentials or include them in diagnostics. Stop releases the network request.
- **Reconnecting.** Once a car has shown the dashboard over wireless, this phone keeps its Bluetooth address and name
  for **Connect to** until you tap **Forget**. Nothing connects by itself.

### Over the internet

Nothing goes to a provider until you turn the assistant on or test the task connection yourself. For the Android
permission or switch behind each step, see [what each setting and permission
enables](../assistant-android/README.md#what-each-setting-and-permission-enables). This table lists what each one sends,
and to whom.

| Setting or permission | How you turn it on | What it enables | What leaves the phone |
| --- | --- | --- | --- |
| None (default) | Nothing to do | Home, screens, the car screen. No session, HTTP port, recognizer, speech engine, media connection or accessibility listener exists. | Nothing. |
| Assistant on, with a provider | Settings → Assistant: an endpoint, a model and a key | Typed conversation and the data tools | Your words, instructions, the date, time zone and phone language, what is open on the display you ask from (the app in each window, in your other sets and put away), the names of your saved layouts, selection and kept preferences go to the provider you chose. So do the results of the tools it uses: installed apps by name and package, car readings, web results, and private data of the kinds you [let go there](#private-data-by-kind). Queries go to the search and places endpoints you configured. Search terms go to media apps on the phone. A page it reads for you is fetched [from its site](#web-pages). |
| Android speech (default) | `RECORD_AUDIO`; Android asks when you first press Talk | Speech in, spoken replies | Audio stays on the phone if an on-device recognizer is available. Otherwise it goes to the installed recognition service, under its terms. Recognized text goes to the task provider, [sometimes a moment before you are done](#words-sent-early). |
| Listen after a question (on) | Voice → **Listen after a question**; turn it off there | After the assistant has asked you something aloud, the microphone opens once by itself for the answer, with Talk's sound and sign, while Talk is open on a screen | As for Android speech. It closes after 8 s of silence. It never opens for anything else, such as an announcement, or after a reconnect. |
| Timers, reminders, lists and notes | Nothing to turn on. "Remind me at five to call Sam" | They ring, are read out and are kept, also without a network and with the assistant off | Plain English requests such as "timer for ten minutes" stay on the phone. For others, what your AI service needs of them, unless **Lists, notes and reminders** is off under **Privacy**. What is due is said by a voice on the phone. |
| Media notification access | **See and control what plays** under Apps, or **Music** on Ready for the car, then **Autobahn media** in Android | Playback state and play/pause | Nothing by itself. The media listener does not read notification content. |
| Notifications | **Show notifications in Autobahn** in Settings → Notifications, then allow **Autobahn notifications** in Android | App identity, alert type and optional summaries | The car gets them as part of the dashboard picture. Your AI service gets nothing by this switch. |
| Messages for the assistant | **Let the assistant read and answer messages** in Settings → Notifications, or **Messages** on Ready for the car, then the same Android access | Reading, answering and marking messages, and calling back a missed call | [What you asked for](#messages-calls-and-contacts-with-the-assistant), if **Messages** is on under Privacy. A reply goes to the app that posted the message. |
| Contacts, calls, text messages | Their rows on Ready for the car | Finding who you name, calls, text messages | [The names that fit](#messages-calls-and-contacts-with-the-assistant), if **Calls and contacts** is on. A text message goes to your carrier. |
| Calendar | **Allow** on **Ready for the car**, or Android's question the first time you ask on the phone | Telling, adding, moving and deleting events, and going to one | Nothing by itself. What you ask about goes to your AI service [unless you keep it on the phone](#private-data-by-kind). An event you add, move or delete syncs as your calendar account does, and its provider may tell the guests. A route sends the event's place to your map app. |
| Do Not Disturb | Autobahn in Android's **Do Not Disturb access** list | Turning it on and off by voice | Nothing. |
| Accessibility (assisted control) | **Use apps for you** under Apps, or **Using apps for you** on Ready for the car, then Android's accessibility switch (on Android 13+ a sideloaded app also needs "Allow restricted settings") | Operating apps you allowed with **May use this app**, on the phone and in windows. In a window it can also tap, for apps whose buttons offer no click | That app's screen text goes to the provider, unless **Share its screen with your provider** is off for it. It comes on when you allow the app, or name it in a request. |

#### Private data, by kind

Your AI service answers better when it has what a request is about, so results may go there. You decide by kind, in Settings → Assistant →
**Privacy**. Every switch is on until you turn it off. The page has a switch only for kinds that some tool can bring in: today
**Messages**, **Calls and contacts**, **Calendar**, **Places and route**, **Where you are** and **What plays**. It also names the service that gets them.

| Kind | What goes out if it is on |
| --- | --- |
| Messages | For messages you ask about: who wrote, in which app, how long ago and what, up to ten conversations with 300 characters each, or 1,500 of one you want whole. The text and recipient of what you send |
| Calls and contacts | Of the person you name, up to five contacts that fit, with their number and its kind. Who calls, or whom you called |
| Calendar | The events a question is about, at most 20: title, time, place, and whether they repeat. Never notes, guests or which account they are in. With this off, your route, a place you save and the weather stay on the phone too, because an event's place can be in them |
| Places and route | Places that a search found, with address, coordinates, opening hours and source. Your saved and recent places with their addresses, if you ask for them or change one. Which app a route was handed to, and where it opened. Of the route that runs: the next turn, road, arrival time, what is left, and its destination and stops if Autobahn started it, also where that is an event's place. Automations that start a route, with the place they go to |
| Where you are | The weather where you are, without the place's name. How far and in which direction the places are that you looked for near you. When you parked, and how far that is from you. No coordinates of yours. With this off, places are told by the phone too |
| What plays | Titles, artists, and ids of what plays and of what was found in a music app |

- **If one is off,** the phone answers by itself. You see the card and hear the answer in Autobahn's own words. The service learns which tool ran, that the phone
  answered, and whether it worked. It doesn't get names, a count, or that nothing was found. You can go on with "that one" or "the second one"; the phone looks up
  what you mean. The service can't sum up or compare what it doesn't get.
- **Your own words still go there,** also if they name a place, a person or a song. So does what the service itself asks a tool for.
- **Turning one off** ends the conversation, because its earlier messages could repeat that data. It doesn't take back what the service has.
- **Login codes and one-time passwords** never go out, whatever the switches say. Before a text from a message or an app's screen is sent, Autobahn looks for words about
  codes and passwords in more than 30 languages. If it finds one, it takes out the numbers, codes and links of that text and leaves the rest. It can miss a code in a message that
  has no such word, or has it in another language. It can't read a [picture of an app](#over-the-internet), so a code that an app draws there would go out.
- **An app's screen** has [its own switch for each app](#over-the-internet), and doesn't depend on these.
- **Google's free tier.** Google [says](https://aistudio.google.com/docs/pricing) that it uses what you send on the free tier of the Gemini API to improve its products, and doesn't on the
  paid tier (read 2026-12-30). Autobahn can't see which tier a key has. With a Google address the setup and this page say so.

#### Weather and places near you

These services get a request when you ask the assistant something that needs them, and nothing else about you: no name, account or key of Autobahn's. As with any request, they see your IP address.

The weather services and the open map services also learn which app asks: `User-Agent: Autobahn/<version> (+https://github.com/quantumbagel/autobahn)`. The National Weather Service, OpenFreeMap and Private.coffee want that. It says nothing of you, your phone or its language. No other service gets it.

| Service | What it gets | When | Terms, read 2026-12-30 |
| --- | --- | --- | --- |
| [Open-Meteo](https://open-meteo.com/en/terms), forecast | A position rounded to two decimals, about a kilometer: where you are, a saved place, or your route's destination | You ask about the weather. If a route that Autobahn started leads more than 30 km away, it asks for the destination too | Free without advertising or subscriptions. Its logs can hold coordinates, for 90 days |
| Open-Meteo, names of towns | The name of the town you said, or the town in the address of a saved place, a found place or a calendar event. Never the street or the event | You name a town, or a place or an event that has an address but no position, or look for places on the way to one | The same |
| [US National Weather Service](https://www.weather.gov/documentation/services-web-api) | The same rounded position | With every weather request about a place in the US | Free for any use |
| [OpenFreeMap](https://openfreemap.org/tos/), for places if you chose no other service | Which squares of the map to send, each about 2 km wide: 9 or more around you, around the town you named, or towards your route's destination. Never what you look for | You search for places. **OpenStreetMap** under Settings, Assistant, Search is its switch | No limit on requests, commercial use allowed. It says that it keeps [no IP addresses or addresses of tiles](https://openfreemap.org/privacy/) in its access logs. Cloudflare delivers the tiles |
| [Private.coffee](https://overpass.private.coffee/), for their opening hours, addresses and cuisines | The OpenStreetMap numbers of up to 15 places that were found, or 40 if you asked for a cuisine. They show the area and the kind of place | After such a search. If it is too busy, the hours are unknown | Free for any project. It says that it keeps a shortened IP address for up to 48 hours, and not the numbers |
| Your places service, if you set one up | Search words, an area you named, and where you are, rounded the same way, only if you asked for something near you or on your way | You search for places | Your own agreement with it |
| Your map app | The words of a search, or a route with all its stops | You ask for a route, or a search for places doesn't work or is turned off | On your phone |

Answers are kept in memory for a while (a forecast for 20 minutes, warnings for 2, squares of the map for an hour), never in a file, so the same question isn't sent twice.

**App control and screen sharing.** Each app has two switches in Settings → Assistant → **Apps**, **May use this app** and **Share its screen with your
provider**, both off until the app is allowed. Turning on the first turns on both, as a yes to the assistant's question does; the second can be turned off by itself. **Naming an app in a request allows it**, without a question, and "play some jazz" allows the app you listen with: both switches turn on and stay
on, so what the assistant reads on that app's screen goes to your AI service, now and in later requests. For an app you didn't name, and for apps about money or
passwords, it asks first and says what leaves the phone. Those are recognized by their names, so it can miss one. That's why it also asks when an app you only named shows a page with a password or
payment field, before anything from that page goes out. If you say no, it does not ask again in that
conversation. An app you turned off is asked about again, also when you name it. To be asked about every app, choose **Everything** under **When to ask**.

**Pictures of an app's window.** Some apps, such as games, draw their buttons themselves, and Android can't tell the assistant what they are called. Of such an app **a picture of its window goes to your AI
provider**, with everything on it, when the assistant is asked to use the app and finds fewer than three buttons with a name. The switch **Share its screen with your provider** covers this too: off, no picture is taken. None is taken of
an app about money or passwords, of a page on which Android reports a password or payment field, of an app that forbids pictures of its screen, or while Android asks for a permission. Autobahn can't see what an
app draws itself, so it can't tell if a game draws a password or a price there. The picture is up to 1,024 pixels long, stays in memory, and is gone from the phone when the next one is taken or the answer is given. Your provider keeps what
it was sent by its own rules. A press at a place in such a picture is judged by what the AI model says is written there, so a wrong word there can lead to a wrong press without a question.

**When the assistant asks.** By default it asks before it sends, calls, deletes, forgets or replaces something, changes your calendar, closes the car display, or uses an app for the first time that you didn't name. What does no harm just happens, and it
says what it did: routes, music, new or changed automations, the volume and other settings, something new to remember, closing windows and steps inside apps. In Settings → Assistant → **When to ask** you can have it ask about
everything or about nothing, or choose for each kind of action. That leaves out the question and nothing else: the assistant still checks the result.

- **Anyone who can speak in the car can have it done.** The assistant doesn't recognize voices. What it doesn't ask about, a passenger can have done as well as you, also while your phone is locked. If you
  turn off the question before messages, that includes sending one. The phone's lock makes no difference to when it asks.
- **Always up to you:** steps that can cost money are always asked about. Passwords, payments and Android's permission
  questions are never operated. An imported automation waits for your approval.
- **Words you didn't say:** if a message has a word you didn't say, or goes to somebody you didn't name just now, it asks before it sends or calls, also inside an app. This way a message or web page it has read
  can't have something sent in your name. Inside an app it also asks if you didn't name the chat that is open, or if it can't see whose it is.
- **Things you didn't ask for:** once it has read a web page, a message or an app's screen, it asks before it starts a route, plays something, sets up an automation, remembers something or closes
  everything, unless your own words asked for that. Somebody else's text could be behind it. The steps inside an app are left out, because there nearly everything is somebody else's text.
- **A few seconds to stop it:** a message or a call that it doesn't ask about is announced first, with who and what. Then you have five seconds to tap Cancel, or to press Talk and say "stop".
- **Searches with words you didn't say:** after it has read a web page, a message or an app's screen, a search that repeats private text
  asks first. Private is what it read in an app, and what you had it remember. It doesn't ask if you said the words, or asked it to look
  that up. This stops a page or a message from sending your data out in a search. It compares words, so it can't recognize private text in
  other words, and it lets a single word pass.
- **Allow apps beforehand** in Settings → Assistant → **Apps**, so that it doesn't ask on the way. Turning one on there is the same yes: it also shares that app's screen with your provider.
- **New apps without a question:** the assistant may then use any app your request needs. **May use this app** and **Share its
  screen with your provider** are both turned on for it and stay on, so what it reads on that app's screen goes to your
  provider. An app you turn off again is asked about the next time.
- **Steps inside apps** aren't asked about by default, except the ones that matter: sending, calling, buying, deleting, and changes to an account. Autobahn goes by the words on a
  button and around it. In a chat it asks about every button it doesn't know to be harmless, and in apps for shopping, rides, messages and money about unknown buttons once per request. It can't always tell: a misleading
  button, or one in another language in any other app, could still send or delete something.

#### Messages, calls and contacts with the assistant

- **What is read.** Only when you ask, and only what waits in your notifications then: conversations in your own profile that Android doesn't mark secret, from apps you haven't muted in Autobahn. No old messages,
  no message store, no call log. Notifications that Android 15 and later hide because they hold a one-time code stay hidden.
- **Who hears and sees it.** Autobahn reads messages aloud and lists them in Talk, on the display you asked from. **Everyone in the car hears and sees them.** In place of a login code it recognizes, it says "only on your phone".
- **Where it goes.** With **Messages** on under [Private data](#private-data-by-kind), what you asked for goes to your AI service, without login codes that Autobahn recognizes. With it off, the phone reads them to you itself
  and the service learns only that it did. The same goes for **Calls and contacts**. Your own words go there in any case, also a message you dictate.
- **What is kept.** Nothing of a message, a call or a contact is written to disk. Until the conversation with the assistant ends, what was read stays in memory. On disk is only what you call somebody ("Mom") with that
  contact's name and Android's key for it, and how often you wrote to or called up to 100 contacts through Autobahn, which puts them first when there is a choice. See and delete the names in Settings → Assistant → Memory;
  **Forget everything** there deletes the counts too.
- **While the phone is locked,** in a car session, the assistant does all of this as if it weren't: **anyone at the car's screen or microphone can have your messages read, and ask it to write or call.** What Notifications shows on the car display
  while the phone is locked is a separate setting and doesn't change this. To keep messages from being read then, turn off **Let the assistant read and answer messages**. Outside a car session it does nothing with messages behind the lock.
- **A message can't give orders.** It reaches the AI service marked as somebody else's text. If the service does what it says all the same, you are asked: the text or the person isn't from your words. A message can't answer
  that question, or teach Autobahn who "Mom" is.
- **"Sent".** A reply is handed to the app that posted the message, and Autobahn says no more than that. For a text message it waits for the network's answer.

**What requests contain.**

- The provider gets only the fields each tool declares. Outside text (titles, snippets, names, addresses, app labels,
  URLs) is passed as marked data, never as instructions. Password and payment fields are never operated or sent.
- Web searches never contain the device's location. A places search does [only if you ask for something near you](#weather-and-places-near-you).
- What you say in a turn is part of that turn's request to your provider. Autobahn does not store transcripts,
  conversations, recordings, screenshots, account data or, except for the parking spot, location, and keeps them out of diagnostics. Voice transcripts
  and results shown in Talk are in memory only.

#### Web pages

| What | |
| --- | --- |
| **Which pages** | One you pick from search results, one the assistant picks from them to answer you, or a link you say or type yourself. Never an address that a page's text names, because an address can carry private words |
| **What the site sees** | Your phone's IP address and which page was asked for, as with any browser. Autobahn sends no cookies, no name of the app or the phone and no language, runs none of the page's scripts and loads nothing else |
| **Where it can't lead** | Only `https` addresses on the internet are read. Your phone, your home network and the car's are refused, also if a site redirects there |
| **Who else gets it** | The page's text goes to your AI service, marked as somebody else's words. If the phone gets no text and you search with Tavily, Tavily gets the address and fetches the page |
| **What is kept** | The text of the last four pages, in memory, for at most 15 minutes. Nothing on disk |
| **Searching with your AI service's key** | A request of its own to that service, with the search words, today's date, your language and what else narrows the search. Nothing of your conversation |
| **Open** | On the phone, your browser gets the address and loads the page with its own cookies and settings |

**Your saved places and your music.** Your provider gets your saved places only if you ask to hear them or change one. It can receive the name or address you say, type or explicitly select.
If several saved places match, their labels stay on the phone: for that question the task model sees only numbered
references. You see the names and choose; if the model chooses instead after it has read somebody else's text, you're asked with the actual name.
An old reference cannot select a new destination. If you ask to pause or skip without naming an app, the provider may get that app's name and whether it is
playing. This uses the same media access as the edge. If you turn off **Places and route** or **What plays**, it gets
[neither](#private-data-by-kind).

**Providers and connections.**

- Autobahn bundles no key and chooses no service for you. The setup says of each what it costs and what happens to your data, in one line, by
  the services' own pages on 30 December 2026. Nothing is sent to one until you save a key for it.
- Requests use HTTPS (plain HTTP only to loopback, in debug builds).
- **No sound goes from Autobahn to an internet service.** The microphone's sound goes only to Android's speech recognition on this phone. The installed
  recognition service may use its own servers.
- **Autobahn's own requests go to Google only if** you chose Gemini chat as your provider, entered a Google address yourself, or chose Google Places
  for places. Then it gets what this page says about a provider, or about a places search. Your phone's installed recognition service may be Google's too.
- Autobahn never switches to another provider by itself.
- Your provider may charge you and has its own retention and training policies.

**An address is never a memory.** What you ask the assistant to remember goes out with every request. So it refuses to remember an address that way and saves it with your places, which stay on
your phone. It recognizes addresses by their usual forms in seven languages and can miss one.

**What runs locally.** Exact English playback controls, undo, explicit named-layout switches,
going to a set, certain window edits, and the common questions about your route, your saved places and where you parked are done on the phone. Those words can still be in the history sent with the next
request. Session usage counts task requests, timing and reported tokens in memory. It does not record what you said, estimate a price or make a network request.

**Removing access.** If you turn off screen sharing or a kind of private data, or change a preference on the Memory page, Talk ends and drops
previous task messages, including replies that might quote the removed data. A successful `forget_preference` tool also
drops task history and is acknowledged locally. None of this retracts what a provider already received. **Forget
everything** also removes the assistant's own damaged preference files set aside for recovery, not just the entries you
can see.

**Workflows.**

- The last eligible task or an explicit multi-turn recording is kept as draft steps in memory. It is saved only when
  you say so, under the name you give it. You can have it ask first and show the numbered steps.
- Up to 50 workflows of 12 steps are stored in app-private `noBackupFilesDir/assistant/workflows.json` (not a credential
  vault). This can include app packages, saved layout names and action types. No entered text, search query, UI node ID,
  grant, confirmation or model output is saved as an action parameter.
- The turns you used for teaching can still be in ordinary provider history. The workflow library and recognized
  workflow commands are not added to the provider's history. A later task can still see the resulting layout.
- Replaying text entry or search requires **May use this app** to be on. It asks first if you want to be asked about steps inside apps, and always before it types over text you wrote. A submitted query goes
  to the target app, which may send it to its own service. The field and input are validated locally, also when screen
  sharing is off. Autobahn does not submit a workflow through an ambiguous search field.
- On the Memory page you can forget workflows or copy a readable Markdown version to the system clipboard. Markdown is
  never executed.

**The car's microphone.** While you speak, Autobahn keeps the request in memory, up to 30 seconds, and passes it to the
recognizer through an in-memory pipe. If the on-device recognizer lacks your language, the installed recognition service gets the
same audio from its beginning. On the phone, Talk says that your phone's speech service hears you until you have asked for something the first time, and
Settings → Assistant → Voice says at any time who does. No audio file is stored. A recognizer
that ignores the supplied audio might open the phone's own microphone: what it reports before it has read from the pipe is
refused, and it is released.

**Names for the recognizer.** On Android 13 and later, the phone's own on-device recognizer is told up to 50 names you may say: your open apps,
saved layouts and saved places, and the apps in those layouts. An installed recognition service never gets them, because it may use its own
servers. The words Talk shows while you speak are not stored, except in a [recording](#recordings-of-the-assistant) you turned on.

**Tested so far.** [Tablet checks](evidence/assistant-tablet-2026-12-25.md) used synthetic speech for Google requests.
Separate local microphone checks discarded all samples. Of the services at their makers' own addresses only Gemini has been used live,
and for searching the web Tavily, on a Mac. The others and the places endpoints remain unverified.

## How the credentials are stored

**Projection identity.** This repository does not contain, bundle or download an Android Auto projection certificate or
private key. You can add one on the Car display page in two ways:

- **Create one on this phone** makes your own self-signed certificate, for receivers that accept one. It uses a new
  RSA-2048 key and a fixed neutral subject that names nobody and cannot be changed. You can export only the certificate,
  without its key.
- Import one you are authorized to use: a PKCS#12 file, or a PEM certificate and key, picked with Android's file picker
  (256 KiB cap).

Autobahn validates the identity before keeping anything, then encrypts it with AES-256-GCM under a non-exportable
Android Keystore key and atomically replaces any previous one. Input buffers are wiped. The page shows only metadata:
subject, issuer, validity, a SHA-256 fingerprint and days left (a warning at 30 days). Removing it deletes the file and
the key and checks that both are gone. Each session re-imports and validates the identity, and destroys its copy when it
ends.

**The tradeoff:** the Keystore key needs no user authentication and no unlocked device, because the USB link has to
start while the phone is locked. Code running as this app can therefore use the identity, though not extract the key.

You type the PKCS#12 passphrase into a secure text field, which hands it to `:car` as a `CharArray`. `:car` wipes the
array, also when it rejects the import. The passphrase never becomes a `String` in Autobahn's code and is not put in
saved instance state. The field and its undo history are cleared after every attempt and when the page closes. **The
practical limit:** the characters reach the field through the keyboard's input connection, which makes `String`s in this
process (and in the keyboard's). Clearing drops those references but cannot zero them, so they stay on the heap until
collected.

**AI credentials.** The provider key and the search and places keys and tokens are separate credentials, each encrypted with AES-256-GCM under its own non-exportable Keystore key.

- **On screen,** settings show at most the last four characters and never more than a quarter of the value.
- **In use,** a key is decrypted only for the duration of a request, and the buffer is wiped afterwards. It is sent only
  to the endpoint you configured and redacted from request `toString`. A search or places request whose stored token
  cannot be opened fails instead of being sent without it.
- Changing or clearing a custom search or places address removes its access token first. If removal cannot be verified,
  the old address stays in place.
- **Removing one** destroys its Keystore key, reads back that it is gone, then overwrites and deletes the file. If any
  step fails, Autobahn reports a typed failure. It never uses a removed key.
- **Endpoints are not treated as secrets.** They are stored in plain private preferences. One with a user name or
  password in it is refused, but a key placed in an endpoint's query string is accepted and stored there. The settings
  page warns when a saved endpoint's query has a parameter that looks like a key (`key`, `api_key`, `token`, `sig`,
  ...). Put keys in the key field.
- **The keys of Gemini Live and duplex Talk,** which Autobahn no longer has, are removed the same way when the app starts after the update,
  without being opened. If that can't be verified, each later start tries again. Your provider key stays, also if it is the same key: each credential is
  stored by itself. To end a key for good, delete it on the service's own page.

**Never in source control.** `.gitignore` blocks key and certificate file types, and `tools/secret-scan.py` fails on
private keys, common API-key shapes, credential file names, certificate blocks outside an allowlist, and
latitude/longitude pairs. Run it before every commit.

## App windows mode: trust model, and how to turn it off

[App windows is required](../DECISIONS.md#app-windows): until its companion is connected, the phone shows its setup
instead of Home, and you cannot skip it. **The first start is always yours.** Android does not let an ordinary
app put another app's window on a display it made, so a **companion** from Autobahn's own APK runs as the **adb shell
user** (uid 2000). There are two ways to start it:

- **On the phone, through Shizuku.** Install and start Shizuku, allow Autobahn in Shizuku's dialog, then tap **Turn on**
  on the App windows page. A one-shot Shizuku service of Autobahn's runs the same `app_process` command as the shell
  user and exits. If Shizuku runs as root, Autobahn does not start the companion.
- **From a computer,** with USB debugging on, using the `adb` command under **Use a computer instead** on that page.

Nothing is installed or pushed; the code is in the APK you already have.

**Evidence.** The computer route ran on one emulator. The Shizuku route started the companion once on a retail tablet,
with Shizuku 13.6.0 already allowed and running as the shell user
([2026-12-20](evidence/windows/tab-s11-api37-20261220/README.md)). Shizuku's permission dialog, a denial and a rooted
Shizuku were only simulated in JVM tests.

What you are trusting:

- **While it runs, a process with the shell user's privileges is on your phone.** It can do things an ordinary app
  cannot: create trusted displays, start activities on them, inject touch into them, move and remove tasks, and set
  focus. It runs until the phone restarts, you tap Turn off, or you run `adb shell pkill autobahn-appwin`.
- **Autobahn can start it again without a tap,** through Shizuku, once you have turned it on. It does so only while its
  setup page is in front of you and Shizuku is running and allows it, for example after an update. It never does in the
  background, at boot or after Turn off, and it does not repeat a start that failed. The choice is kept on the phone and
  is not part of a backup.
- **It serves only the Autobahn app.** At start it records the installed package's uid and signing-certificate digests
  and refuses a command naming an older APK. It connects through a provider that only the shell user can reach (guarded
  by `INJECT_EVENTS`; no installed app can hold it) and checks package, uid and signer again. Every call is checked
  against the app's uid; anything else is refused, logged and counted.
- **It acts only on panes Autobahn created** (pane id and generation). There is no command passthrough. It changes no
  settings but the one below, grants nothing and records nothing.
- **It presses few keys.** Tab, the directions, their centre, Enter and Back, and Ctrl with L, which opens a browser's address bar. It refuses every other
  key, so Autobahn can't type through it. Autobahn sends Ctrl with L only to a browser's window, when the assistant needs an address bar that a page has
  scrolled away.
- **It can reconnect Autobahn's own accessibility service.** An update of Autobahn can leave that service turned on in Android's settings
  without Android connecting it. The companion then takes Autobahn's entry out of Android's list of services that are turned on, and puts it back a moment
  later. It checks by itself that you have turned the service on and that Android is stuck with it, whatever Autobahn says. It never turns on a
  service that is off, touches no other entry, reads the list again right before it writes it, and does this at most once in its life. If your phone
  switched off within that moment (a second or so), the service would stay off, and you would have to turn it on again.
- **It decides by itself what it opens** (target policy), so even a compromised Autobahn process cannot widen it. It
  opens only a package's launcher entry or a named exported activity that needs no permission Autobahn lacks, never a
  non-exported activity. It also hands a map link (`geo:` and the map apps' own schemes, no other) to the app a pane
  already shows, under the same rules, and does not log it.
- **It can hand an app words to search for.** When you ask the assistant to play something in an app, Autobahn may give the companion the title, and the
  companion asks the app that the pane already shows to search for it, as Android lets any app do. Autobahn hands over nothing but the words: at most 200
  characters on one line. The companion makes the request itself, only for a search that the app offers to all other apps, only on that pane's
  display and under the rules above. It doesn't log the words. Words that come from a message or a page and not from you are asked about first, as for typing.
- **It refuses a deny list of system surfaces,** resolved on the phone at start: Settings, app info, permission dialogs
  and management, installers, autofill and credential-provider settings, device admin and provisioning, the
  device-policy holder, system UI and the credential selector. It also refuses a fixed list of the usual AOSP and Google
  names, and Autobahn itself. If a hosted app opens one of those (Clock's banner opens Settings), input into it is
  refused and only Back works, so you can leave. You cannot change the list in settings; whether to replace it with a
  narrower allowlist is [still open](../DECISIONS.md#5-target-policy).
- **Other apps can reach a pane's display, briefly.** Pane displays are `PUBLIC`, because the keyboard cannot appear on
  a private display. Any installed app can therefore see one and launch an activity onto it. The companion removes any
  task whose app no pane intends within one poll (250 ms; measured on the emulator: visible for 131 ms before eviction).
  A window without a task (an overlay) is not covered; that was not tested. See [public
  displays](../DECISIONS.md#6-public-displays).
- **It ends itself when Autobahn is updated, reinstalled or removed** (checked every second), so an old companion does
  not stay resident.
- **The lock screen.** An app in a pane stops drawing and taking input while the phone is locked, on the phone and on the car
  display ([observed on the emulator](evidence/windows/emulator-api37-20261219-hardening/README.md)). You can change that for
  the car display alone: see [below](#apps-in-the-car-while-your-phone-is-locked).
- **What it can show.** Other apps you chose, inside Autobahn's panes, on the phone and on the car screen. An app can
  show anything there that it shows normally. Apps that mark a window secure (`FLAG_SECURE`) are expected to show black;
  not yet tested. Autobahn never works around that. To tell you so instead of showing a black window, it looks at 32 by
  32 pixels of its own window every 3 seconds, in memory only. When they are plain black, the companion reads that
  window's flag.
- **USB debugging and Shizuku each open a way in.**
  - With USB debugging on, any computer you have authorized can run the same command, or any other adb command.
  - Any app you allow in Shizuku's dialog gets Shizuku's identity (the shell user, when Shizuku was started with
    wireless debugging or adb) and could start the companion. Autobahn itself starts it through its one-shot starter
    service, which runs only the launcher from Autobahn's own installed APK.
  - The companion answers only Autobahn, whichever way it was started. It is still an extra process with the shell
    user's privileges that stays until reboot, and Autobahn cannot be used without it. If you do not accept that, do not
    use Autobahn.
  - When you are not using Autobahn, turn off App windows and USB debugging, and stop Shizuku or remove Autobahn's
    permission in it.

**To turn it off,** tap **Turn off** in Settings → Apps → App windows, restart the phone, or run `adb shell
pkill autobahn-appwin`. Only **Turn off** also keeps Autobahn from starting it again through Shizuku.

**To keep it from being started again,** turn USB debugging off, so no computer can start it, and stop Shizuku. If you
keep Shizuku running, remove Autobahn's permission in Shizuku's own app so that Autobahn cannot start it, and
remove any other app you do not trust with it.

With App windows off, the phone shows its setup until you turn it on again, and a car display tells you to finish there.
Stop still ends a car session. A safe start after repeated crashes opens without App windows. An automation that opens
an app fails and places no shortcut.

## Apps in the car while your phone is locked

As with CarPlay, each car has its own switch. The first time a car connects, unlock your phone once. Autobahn then asks on your phone:
**Allow this car while your phone is locked?** You can change it on the car's row in Settings, Car display. It isn't part of a backup.

**What a yes means.** That car works from then on as soon as it connects, without unlocking: the dashboard, the assistant, messages and calls. Anyone in it can use them.
Apps in windows still stop with the lock, unless you turn on **Keep apps open in the car while your phone is locked**. It's off at first, because it can jam Android's lock
screen until you restart the phone. With it, anyone in an allowed car can open and use any app: maps and music, but also email, photos and accounts that are signed in. Only an app that asks for a PIN, a fingerprint
or its own password keeps that protection. Android tells apps that the phone is locked, as it is. Keys that Android gives out only on an unlocked phone
stay unavailable. **Unlock your phone each time you connect** makes one car stricter.

**With a cable your phone stays on and unlocked** for the whole drive, whatever you answered, so that your apps go on in the car. **Whoever holds the phone can use it,** and in a pocket touches count. To lock it, turn its screen
off: the apps in the car stop then. Or choose **Off** under **Keep screen on** in Settings, Dashboard. Without a cable or a charger the phone locks itself as always.

**What a no means.** The car display shows only "Unlock your phone" until you do that once after connecting. After that the dashboard, the assistant
and calls work, and apps stop whenever the phone locks.

**What it doesn't change.** Autobahn never unlocks the phone, dismisses its lock or makes it weaker. The phone's own screen shows its lock
screen or nothing. A route goes to a map in the car or nowhere, never unseen to the phone's own locked screen.

**How a car is known again.** All of this has to match, or it is a new car and you are asked again:

| What | How sure it is |
| --- | --- |
| The head unit's certificate | In every handshake the head unit proves that it holds the certificate's private key. A copy of the certificate alone fails. Nobody vouches for the certificate, and the maker may have put the same one into many cars. Autobahn can't see that |
| Make, model, year, head unit maker and model | Only what the car says. Anybody can say the same |
| The Bluetooth address the car states | Only what the car says, but it differs between two cars of a kind |
| Over wireless, the paired Bluetooth device | Proven: the connection needs the key from pairing |

Autobahn stores one number computed from these, not the certificate or the addresses. A car that shows no certificate can be allowed, but needs an
unlock each time it connects.

**What was closed,** thinking of somebody who wants to abuse it:

- **A stolen, locked phone and a home-made receiver.** A cable starts a session behind the lock, but a receiver you never allowed shows and
  says nothing until your phone is unlocked: no dashboard, no messages, no assistant.
- **A session left open.** It ends with the car display. The companion looks for that display itself every second and doesn't rely on
  being told. It also ends if Autobahn's process does.
- **You want it really locked.** Lockdown in Android's power menu, a remote or administrator's lock, too many wrong tries and a restart end
  it within about a second, in every car, whatever you answered for it: the dashboard, the assistant and messages, too. It stays so until you unlock the phone, also if
  the car is unplugged and plugged in again. So does any such reason a later Android adds.
- **An app that opens Settings, a permission question or an installer.** That window goes back behind the lock, and says so. It may be seen
  for up to a quarter of a second; input into it is refused from the first moment.
- **Another person's user on the phone.** Only the phone's main user counts, and the car closes while another one is in use.
- **A keyboard on the locked phone.** An app only stays usable if its keyboard is sure to open in its own window.
- **A changed Autobahn.** The companion decides whether apps go on. Autobahn can only ask, name its display, and say which windows are the car's and
  that you trust it.

**What is still possible:**

- **Whoever has both your phone and a car you allowed can use your apps,** without your PIN: a passenger, a valet, or somebody who takes the car with
  the phone in it. Turn the switch off, press Stop, use Lockdown or take the phone with you.
- **Over a cable, somebody could imitate your car.** They need the private key from its head unit, or from another one if the maker gave many the same,
  and have to state your car's names and Bluetooth address. With the head unit itself, taken out of the car, they need nothing else. We don't know how many
  makers share keys: no real car was examined. Receivers built from published software may use a key that is public; don't allow such a one, or have it
  ask for an unlock each time.
- **Over wireless** they would also need your car's Bluetooth pairing.
- **Without Autobahn's helper, Lockdown isn't noticed.** No app runs in the car then, but in an allowed car the dashboard, the assistant and messages stay usable. If
  the helper ends after it reported Lockdown, the car stays closed until you unlock the phone, unless Autobahn itself was started again.
- The phone's keyboard shows in the car's windows what it always shows, such as suggestions and a copied text.
- An app you installed could show itself on a window's display for a moment, as it can with the phone open
  ([public displays](../DECISIONS.md#6-public-displays)).
- A compromised Autobahn could claim that you trust a car, and mark a window that isn't the car's as one. It would still need a car display.
- While the phone's screen is off, touches go through a virtual touchscreen that the companion makes for each window. It belongs to that
  window's display only, and goes with it.

This was tried on one emulator with a PIN and a simulated car. [What was seen](TESTED.md#results-worth-knowing) says nothing yet about a
retail phone or a real car.

## The car link: an unauthenticated peer

**The head unit is not authenticated to the phone.** Autobahn presents your projection identity to the car but accepts
whatever certificate the head unit sends (`PeerCertificatePolicy.ACCEPT_ANY`). It uses the certificate's fingerprint only to
[know a car again](#apps-in-the-car-while-your-phone-is-locked). Bluetooth pairing and WPA2 do not authenticate the projection peer. Trust vehicle readings, touches, keys
and the car's name only as far as you trust the connected USB accessory or selected wireless device and its endpoint.

The link treats everything from that peer as untrusted and limits it:

- a bounded inbox (64 messages; the reader stops when it is full)
- at most 64 messages and 256 KiB before authentication completes
- empty, out-of-order and excess fragments are refused, with caps on held fragments (2048) and declared bytes (2 MiB)
- an event backlog capped at 1024, and a 256-frame microphone queue

Every refusal ends the session with a typed protocol error. The exported USB attach activity acts only on Android's own
attach for an accessory Android lists, and never replaces the accessory of a live session. Sensor-channel loss and
car-data silence are reported and used when working out the [driving state](#driving-state-in-plain-language). All of
this has been observed only in JVM tests and on an emulator against the simulated head unit.

### Words sent early

To answer sooner, Autobahn sends your request once you seem to be done, about a second before the recognizer is sure. If you then go
on or correct yourself, your AI service has already had the first words, which it wouldn't have got otherwise. That happens at most twice for one
request. The answer to those words is thrown away: nothing of it is shown, said, kept or done. An early request holds what the real one would, with the same things
left out. Commands the phone carries out itself, workflow commands and answers to a question aren't sent early, but the first part of such a command
can be if you pause in it. Nothing is sent early for a minute after your service refused a request because of its limit.

### Recordings of the assistant

**Settings → Assistant → Privacy → Record what happens** is for testing and for showing somebody what went wrong. It is off by default.

- **What is written while it is on:** what the assistant heard and said, what was sent to your AI service and what came back, each tool call with its result (also what you keep from your AI
  service under **Privacy**), the questions and your answers, the words on the screens of apps it uses (also of apps whose screen you don't share), your windows, and
  announcements, timers and automations. Also the app and Android version, the assistant's settings without keys, and what is allowed.
- **What never is:** sound, pictures of apps, your keys and tokens, and any app screen with a password, payment or permission control. Autobahn also takes out login codes, card and account numbers, and all
  words of a turn that is about a password, and of the next one if the assistant mentioned a password. It recognizes these by their form and by the words around them, so it can miss one that looks like something else. **Look through a recording before you share it.**
- **Where and how long:** private files on this phone, in no backup, not encrypted beyond Android's own storage encryption. While it records, Autobahn deletes what is older than 14 days and the oldest
  above 100 MB. Turning it off keeps the files until you tap **Delete recordings**. Uninstalling deletes them too.
- **Who gets it:** nobody, unless you tap a recording and choose an app in Android's share sheet. In a debug build, a computer that you allowed USB debugging can also read them.

## What diagnostics contain

- **Startup timeline** (`:link`): mark names and millisecond offsets only. No names, places, content or identifiers.
- **Link diagnosis**: one of sixteen stable codes (L01 to L16) with a sentence, such as "Android never handed over the
  accessory". The `:car` state also carries counts and resource counters.
- **Assistant metrics**: counters and histograms of enums and numbers (turns, tool calls, gate blocks, cancellations,
  latencies). No text. The connection test reports a typed result and never the key or the response body.
- **App windows**: counters (refused calls, stale events, events dropped) and typed failures with a sentence. The
  companion logs under two fixed tags. It names the package of the app a pane started and of the app on top, never which
  of its screens. Apps holding `READ_LOGS` and bug reports can read that log. No screenshot or pixel of an app is saved.
- **`:labs` and instrumented-test result files** (developer): device model, build fingerprint, Android version and the
  package names of installed launcher apps and media services. Check such a file before attaching it to a report.

## Driving state, in plain language

**Autobahn restricts nothing because of driving** ([driving policy](../DECISIONS.md#driving-state)). Apps in panes,
video, typing, layout editing, automations and assistant actions work the same whether the car is parked, moving or
unknown, on the phone and on the car display. There is no setting for it.

The driver is responsible for safe and lawful use. Many places forbid video or typing within the driver's view while
moving. The car or Android may still apply limits of their own.

Autobahn still works out whether the car is parked, moving or unknown, from its speed, gear, parking brake and driving
status. It uses that for:

- **what it shows** on the Car display page
- **automations that start when you park or drive.** Park needs fresh, trusted evidence; missing gear, old data or zero
  speed never prove it. "Whenever I park" fires once, and only after real driving was seen
- **rules approved with "only in Park".** They keep that condition because you approved it. Rules proposed since this
  change do not have it

Driving does not change app permissions, the screen-sharing switch, when the assistant asks you or the App
windows target policy. See [vehicle/README.md](../vehicle/README.md) for how Park is worked out.

## Reporting a vulnerability

There's no private channel for security reports yet; this page will name it once there is. Don't post exploit details
publicly, and never include real keys, certificates or locations in a report.
