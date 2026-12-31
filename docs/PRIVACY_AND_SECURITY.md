<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Privacy and security

What Autobahn can access, stores and sends, taken from the source, the merged release manifest and the module READMEs.
[What has been tested](TESTED.md) is tracked in one place. The app says the most important part under **Settings → About → What leaves this phone**.

With the assistant off (the default) and no car setup or session, nothing leaves the device, with one exception: if you
dictate a message reply, Android's speech recognition may send the audio to its own servers. There is no account, no
analytics and no crash reporting, and nothing goes into Android's cloud backup. When you set up a new phone from this one, Android
can copy [a few files](#moving-to-a-new-phone) to it.

[Permissions](#permissions-of-the-release-build) · [What is stored](#what-is-stored-on-the-device-and-where) · [New phone](#moving-to-a-new-phone) · [What can leave the device](#what-can-leave-the-device-to-whom-after-which-action) ·
[Credentials](#how-the-credentials-are-stored) · [App windows](#app-windows-mode-trust-model-and-how-to-turn-it-off) · [Locked phone](#apps-in-the-car-while-your-phone-is-locked) ·
[Car link](#the-car-link-an-unauthenticated-peer) · [Diagnostics](#what-diagnostics-contain) · [Driving](#driving-state-in-plain-language)

## Permissions of the release build

Compared with the merged release manifest of `:app` on 2026-12-26; the rows for contacts, calls, text messages, the calendar, Do Not Disturb and location came on 2026-12-30, from the source. There is no background
location, storage or camera permission, none to read text messages or the call log, and none to read the phone's state.

| Permission | From | What it is for, and when it is first used |
| --- | --- | --- |
| `INTERNET` | `:car`, `:assistant-android` | Local TCP to the car during wireless projection. Requests to the AI and search services you configured and to the [open ones for the weather and places](#weather-and-places-near-you), when the assistant is on or you test a connection, and to the site of a web page the assistant reads for you |
| `RECORD_AUDIO` | `:assistant-android` | Speech input. Android asks the first time you press Talk with the assistant on, answer a message by voice, or tap **Allow** in Settings → Setup or on **Ready for the car**. Never because of something you did in the car. While projecting, the car's microphone is used instead |
| `READ_CONTACTS` | `:assistant-android` | Finds who you name when you ask the assistant to call or write to somebody. Read for that request, compared on the phone and not kept |
| `CALL_PHONE`, `ANSWER_PHONE_CALLS` | `:assistant-android` | Places a call you asked for, and answers, declines or ends one where the call's notification has no button for it. Never an emergency number |
| `SEND_SMS` | `:assistant-android` | Sends a text message you asked for. Android keeps it in your messages app. It gives no access to messages you have. From Android 15, a copy from outside a store needs **Allow restricted settings** first |
| `READ_CALENDAR`, `WRITE_CALENDAR` | `:assistant-android` | Telling you what is next, going to an event, and adding, moving or deleting one. Android asks on **Ready for the car**, or the first time you ask about your calendar on the phone, never because of something you did in the car. Nothing is read until you ask |
| `ACCESS_NOTIFICATION_POLICY` | `:app` | Turning Do Not Disturb on and off by voice. It only puts Autobahn on Android's list of apps that may; you turn it on there |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | `:car` | Keeps projection running. Starts when you plug in a car, tap **Connect via USB** or select a paired wireless device |
| `CHANGE_NETWORK_STATE` | `:car` | Requests temporary car Wi-Fi. Android 14+ also requires it for the foreground service |
| `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | `:car`, `:assistant-android` | Whether there is a network, and whether Wi-Fi is on |
| `BLUETOOTH` (API ≤30), `BLUETOOTH_CONNECT` (API 31+) | `:car` | Lists paired devices and their cached services, publishes a pairing record if you ask for one, and connects to the device you select. The app does no discovery |
| `ACCESS_COARSE_LOCATION` | `:car` | Where you are, approximately, when you ask for the weather or something near you. See [where you are](#where-you-are) |
| `ACCESS_FINE_LOCATION` | `:car` | Only to remember where you parked, or to save the place you are at. Asked when you turn on **Remember where I parked** |
| Both, on API ≤32 | `:car` | Wireless setup needs precise location to join the car's Wi-Fi. Connecting doesn't read where you are. From Android 13 it asks for nearby devices instead, never for location |
| `FOREGROUND_SERVICE_LOCATION` | `:car` | Lets a car session look up where you are while the phone is locked, if you allowed location |
| `NEARBY_WIFI_DEVICES` (API 33+) | `:car` | Joins the car's Wi-Fi (`neverForLocation`) |
| `ACCESS_LOCAL_NETWORK` (API 37+) | `:car` | Connects to the car's local TCP endpoint |
| `WAKE_LOCK` | `:car` | Keeps the processor on during a car session |
| `POST_NOTIFICATIONS` | `:car` | Optional. If you deny it, stop projection from the Car page instead of the notification |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | `:app` | Lets Settings → Setup open Android's battery dialog when you tap **Allow** there. Nothing changes unless you accept |
| `USE_EXACT_ALARM` (API 33+), `SCHEDULE_EXACT_ALARM` (API 31 and 32) | `:app` | Timers, reminders and alarms ring on time with the screen off and Autobahn closed. The first comes with the installation and is meant for apps whose alarms people rely on, so there is nothing to ask. Used only once you set one |
| `RECEIVE_BOOT_COMPLETED` | `:app` | Android forgets alarms when the phone restarts. The receiver that sets them again is on only while a timer or a timed reminder waits |
| `FOREGROUND_SERVICE_SYSTEM_EXEMPTED` | `:app` | Lets a timer or an alarm ring on with Autobahn closed, for ten minutes at most |
| `com.android.alarm.permission.SET_ALARM` | `:app` | Asks your clock app for an alarm when you say "wake me at seven" |
| `dev.quantumbagel.autobahn.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | AndroidX | A signature-level permission so that Autobahn's dynamic receivers are not exported |
| `moe.shizuku.manager.permission.API_V23` | `:windows`, from Shizuku's library | Shizuku's permission for apps that use its API. Used only to start App windows, after you allow Autobahn in Shizuku's dialog. Starting it from a computer needs no Shizuku |

### Other manifest entries

- **The USB accessory attach activity** (`:car`, exported): Android starts it when you plug in a car and have chosen Autobahn. It shows nothing and starts the service.
- **The media listener and the accessibility service** (`:assistant-android`), both declared disabled. The listener reads the playback state of other apps' media sessions and can play or pause them; the accessibility service is for assisted
  control. A press on their card in Autobahn enables the component, so that Android lists it. Android's switch then turns it on, and off again.
- **The notifications listener** (`:app`, not exported), also declared disabled: see [notification access](#notification-access-alerts-calls-and-the-next-turn).
- **Autobahn as the home app** (`:app`): an activity alias, declared disabled. The switch in Settings → Display enables it and opens Android's own chooser; only Android can make Autobahn the home app.
- **The charging job** (`:app`, not exported): only while **Open Autobahn when charging starts** is on. It learns only that the device is charging.
- **Timers and reminders** (`:app`, none of it exported): `DayReceiver`, `ClockReceiver` (declared disabled) and `RingService`, which runs while something rings.
- **The place sharing activity** (`:app`, `PlaceShareActivity`, exported): another app can hand Autobahn text or a `geo:` place. It reads at most 2,000 characters, opens no file, follows no link and makes no network request. Nothing is kept or
  opened until you press Save or Go.
- **The sharing provider** (`:app`, AndroidX `FileProvider`, not exported): gives the app you choose access to the one assistant recording you share. It can reach only `cache/shared-recordings/`, which holds one file until the next share. **Delete recordings** removes the shared copy too.
- **The App windows provider** (`:windows`, exported): guarded by `INJECT_EVENTS`, a permission no installed app can hold.
- **The Shizuku provider** (from Shizuku's library, exported): the Shizuku service uses it to hand the app its binder. It is guarded by `INTERACT_ACROSS_USERS_FULL`, which ordinary apps cannot hold. Every time the app starts, whether or not you use
  Shizuku, Shizuku's library looks once for Sui (a root implementation of the same API). That runs none of Autobahn's code, sends nothing off the phone and starts nothing.
- **`<queries>`**: launcher activities, media browser, speech services, map links, USB accessory, and the Shizuku app. There is no `QUERY_ALL_PACKAGES`.
- **The profile installer receiver** (AndroidX, exported): lets Android's own tools install the app's compilation profile. Guarded by `DUMP`, which ordinary apps cannot hold.
- **Debug builds only:** `INTERNET` for the simulated head unit on 127.0.0.1, `FOREGROUND_SERVICE_MEDIA_PROJECTION` for a test, and an exported receiver for adb commands, guarded by `DUMP`.

### Notification access: alerts, calls and the next turn

**One yes covers five things:** which app has a message for you, who's calling on the car display, your next turn, reading and answering messages by the assistant, and seeing and controlling what plays. It is off by default. The sentence above the button in
Settings → Apps and in Setup names all of them. You also have to allow **Autobahn notifications** in Android's settings. That grant is broad: Android lets the listener read all your notifications.

- **Turning off Show notifications ends all five** and disables the listener. The Android grant stays until you revoke it, which Android offers only while the listener is on. What plays stays, if you allowed **Autobahn media** by itself: that listener reads no notifications.
- **To leave out one app,** turn off **Show its alerts** on its page in Settings → Apps. Then none of its alerts, calls or turns shows, and the assistant doesn't read its messages.

**Notifications**

- **When Android connects the listener,** Autobahn goes once through the notifications that are there, by the same rules, and lists them without a banner. After that it looks only at new ones.
- **What gets in.** While the device is awake and unlocked, Autobahn accepts new personal alerts for messages, email, social updates, events, reminders, alarms and missed calls. An alert that does not say what kind it is stays out until you
  let it in on that app's page. Secret notifications, work profiles, silent channels, suppressed alerts and your own replies are ignored.
- **What is shown.** **How much a message shows** is one choice for the phone and the car display: **Only the app** (the default) with the type of alert, **Who wrote** adds the sender or title, **All of it** a bounded excerpt, also of messages Android marks
  private. Passengers can see it. A login code in it is shown and read like everything else.
- **What is kept.** Up to 40 current items in memory, until lock (outside a car session), loss of the Android grant, trip end, Clear all or process exit. To tell a new message from a repeat, Autobahn also keeps, for up to 200 notifications, the time
  of the newest message and a number computed from its text, never the text. None of this is saved to disk or logged. Which apps you muted is stored in private preferences.
- **While the phone is locked** in a car session, a car you [allowed](#apps-in-the-car-while-your-phone-is-locked) goes on showing what you chose, so that text stays in memory, **passengers can read it**, and it can be answered there. Any other car shows
  only the app and the type of alert, and the text leaves memory. The phone shows nothing, and nothing can be opened until you unlock.
- **Opening one.** A tap checks interaction policy, access and lock state again, waits up to 30 seconds and runs only once. The intent must open an activity of the same app and user; Android 10 and 11 cannot tell, so nothing can be opened there.
  **There is no fallback:** if it fails, Autobahn does not start the app another way.
- **Dismissing one** clears it from both Autobahn displays, not from Android's notifications.

**Hear it and Reply** work without the assistant.

- **Hear it** reads up to 1,000 characters of the unread messages through the installed Android speech engine, using a voice marked offline, and sends them to no AI service. While a car display runs, the engine writes the speech to a file in the app's
  cache, which goes to the car and is deleted at once. People nearby may hear it.
- **Reply** requires Android 12+, **All of it** as your choice, and a single supported reply action. Saying one opens the microphone for one sentence, with the same visible sign as Talk: the car's while a car display runs, and never the
  phone's in its place. The audio goes to Android's speech recognition, on the phone where possible, otherwise to the installed recognition service, which may use its own servers. No AI service gets it.
- **Sending.** A reply made here is sent only when you have reviewed it and tap Send, and not if the notification has since moved to another conversation. The posting app handles delivery. Autobahn does not save drafts.

**Calls.** Autobahn reads only a notification that says a phone is ringing, and the phone app's own lasting one while Android's sound mode says that it rings or that a call goes on. It keeps the caller's name in memory until the call notification ends
and shows it on the car display, also while the phone is locked. Answer and Decline press that notification's own buttons, or go through Android's telecom service if you allowed **Calls**. Autobahn is not a phone app, needs no phone permission to show a
call and never touches the call's sound. Reading aloud, dictation and Talk stop when it rings.

**Next turn.** Autobahn reads the title, text and subtext of a known map app's ongoing notification. It keeps the distance, turn, road and arrival time in memory until the next update, for at most three minutes, and shows them on both displays, on the car
display also while the phone is locked. They are never stored or logged. **Places and route** under [Private data](#private-data-by-kind) decides whether your AI service gets them when you ask. It presses that notification's button for ending the route
only when you ask to end navigation, and only a button whose whole label says so, that belongs to the map app, opens no screen and needs no unlocking (Android 12+).

### Where you are

Autobahn has one place in its code that looks up a position (`:app`'s `places/Here.kt`).

- **When.** When you ask for the weather, for something near you or on your way, how far away you parked, or to save the place you are at. And if you turned on **Remember where I parked**, when the car says it's in Park or a session with it ends. It
  never follows you, and never looks in the background: only while Autobahn is on your phone's screen or a car is connected.
- **How.** It takes the last position your phone knew if that is fresh enough, else it asks once, for up to 8 seconds. It uses Android's own location service, not a library of Google's.
- **What is kept.** Nothing, except the last parking spot: its position, accuracy and time, on this phone, until the next one replaces it, you ask the assistant to forget it or turn the switch off.
- **Who gets it.** The [weather and places services](#weather-and-places-near-you), rounded to about a kilometer, or as squares of the map about 2 km wide. Your AI service never gets the coordinates. If you ask for places near you, it gets how far and in
  which direction they are, which tells it about where you are. Turn off **Where you are** to keep that on your phone.

### Media

- **Artwork.** The edge can show the cover of what plays, also on the car display: a thumbnail of at most 256 × 256 pixels, in memory only. Autobahn does not fetch artwork URLs or send covers to the assistant.
- **Resuming music.** Autobahn remembers the package name of the app that played last, never what it played. Resume asks that app's media library service to play, or sends one media play key through Android. **Resume music when the car connects** (off by
  default) does this once per connection, after checking whether anything plays and whether there is a call, and stores none of that.

## What is stored on the device, and where

Everything is private to the app. An unreadable file is moved aside, never deleted.

| What | Where | Notes |
| --- | --- | --- |
| Screens: layout, edge, theme, named screens, up to 50 earlier versions for Undo | `files/screens/screens.json`, with `.bak`, `.tmp` and `.corrupt-<time>` | |
| Your first-launch choice | Preferences `autobahn-prefs` | One value |
| Per car: its current layout and Undo history | `screens/cars/<digest>/` | Keyed by what the car calls itself (make, model, year) or, if it says nothing, by picture size. Autobahn does not log it. **Forget this car** on its row in Settings → Car removes what this row and the next five keep about it |
| Cars that connected over wireless (at most 8): Bluetooth address, name, when last used | Preferences `autobahn-known-cars` | For connecting with one tap. **Forget** removes it, under **Other wireless options** or with the car. Never exported, logged or shared |
| Your answer for each car, whether it may be used while your phone is locked (at most 24) | Preferences `autobahn-cars-while-locked` | The car's name, when it last connected, and numbers computed from its certificate, names and Bluetooth addresses. Never exported, logged or shared |
| Per car: picture size, position and touch correction | Preferences `autobahn-car-pictures` | **Forget this car** removes it. Never exported, logged or shared |
| Per car: the size of its display and what it calls itself | Preferences `autobahn-car-displays` | See and forget them in Settings → Car |
| Per car: how it reports its gear, and how long Park is kept without movement data | `noBackupFilesDir/vehicle/gear-delivery.json` | Verdict, a small amount of evidence and the reason for each change |
| The last 20 attempts to connect to a car: times, codes, message ids and sizes, steps taken for heat or memory, what kinds of services the car listed, and its make, model, year and head unit | `noBackupFilesDir/car-history/attempts.bin` | No names, addresses, serials, network data or contents. **Clear this list** deletes it. Part of the [report](#the-report) |
| A counter for car session ids | Preferences `autobahn-car-sessions` | Doesn't identify the car |
| Whether Autobahn opens when charging starts | Preferences `autobahn-mounted` | |
| Saved places, and the last eight you went to without saving | `files/places/places.json` | Address or position. Ask the assistant to correct, rename or forget one, or to clear the recent ones |
| Projection identity | `noBackupFilesDir/car-identity/` | Encrypted; its key is in Android Keystore. See [credentials](#how-the-credentials-are-stored) |
| AI provider key, search key and access | `noBackupFilesDir/assistant/vault-<name>.bin` | One encrypted file and one Keystore key per credential |
| Assistant settings, per-app grants, your choices in **When to ask** and **Privacy**, preferences you chose to keep | Preferences and `noBackupFilesDir` | Endpoint and model name are not secrets; keys and tokens are never stored here |
| What you call somebody, and how often you wrote to or called a contact with the assistant | `noBackupFilesDir/assistant/people.json` | A contact's name and Android's key for it. No number and no message. See and delete it in Settings → Assistant → Memory. Never exported, or sent to a provider |
| Ways through apps that worked, so that the next time needs no AI provider | `noBackupFilesDir/assistant/ways.json` | The app, its version, when it was last used, and a sentence and steps such as "play … season … in …". Only words from a fixed list in Autobahn can be in them, never yours or an app's. Which apps are listed shows what you ask for by voice. Kept without asking you. **Forget everything** in Settings → Assistant → Memory deletes them. Never exported, or sent to a provider |
| Only if you turn on **Record what happens**: each step of the assistant | `noBackupFilesDir/assistant-journal/` | Private words. See [below](#recordings-of-the-assistant) |
| Which calendar new events go to, if you had to choose | Preferences `assistant_calendar` | One number. Events themselves are never copied or kept |
| Your approved automations and a record of when each ran | `noBackupFilesDir/automations/rules.json`, `ledger.json` | Rules and times; no conversation text |
| Your timers and reminders | `files/day/time.json` | What you called them and when they are due. A reminder that comes once goes a day after it was told |
| Your lists and notes | `files/day/lists.json` | Settings → Reminders and lists shows and removes all of it, and shares a list as text with an app you choose |
| The last 20 failures of Autobahn itself: time, version, the exceptions' class names, and up to 12 stack frames each of Autobahn's own code and of the libraries in it | `noBackupFilesDir/health/crashes` | Never an exception's message or another app's frames. Part of the [report](#the-report) |
| Failed starts in a row, and the running start's process id and time | `noBackupFilesDir/health/starts` | Used to decide on a safe start |
| Where you parked last, and whether to remember it | Preferences `parking` | One spot. Turning **Remember where I parked** off deletes it |
| The map app you chose for routes; the app that played music last, and whether to resume it | Preferences `map-app`, `music` | Package names and a switch |
| App windows | Nothing | The companion keeps no data and records nothing |

Autobahn writes outside app-private storage only when you save the certificate made on this phone, without its key, to a file. A recording leaves the app only when you share it. Uninstalling deletes everything Autobahn stored.

### Moving to a new phone

When you set up a new phone from this one, Android can copy apps with their data from phone to phone. From Android 12 on it may take these files of Autobahn
([the rules](../app/src/main/res/xml/data_extraction_rules.xml), pinned by `BackupRulesTest`), and from Android 10 and 11 none:

- `files/screens/` and `autobahn-car-displays`: your layouts, sets, edge and theme, and for each car its own, with what the car calls itself and the size of its display
- `files/places/places.json`: saved places and the last eight you went to. A saved place can be your home address
- `files/day/`: timers, reminders, lists and notes. They ring on the new phone once you have opened Autobahn there
- `display` and `map-app`: units, keeping the screen on, each app's text size and alerts, and your map app

**Everything else stays here:** the certificate and every key, the assistant's settings and memory, app permissions, what you chose in **When to ask** and **Privacy**, notification access, which cars may be used while the phone is locked, wireless cars,
the parking spot, recordings, and automations, because their approval is in the same file. You set these up again on the new phone. Nothing goes to a cloud.

## What can leave the device, to whom, after which action

### To the car

**Over USB or the Wi-Fi connection you selected,** the car gets the dashboard picture and assistant replies as audio. It sends back touches, keys, its microphone, and its speed, gear, parking brake, driving-restriction, night, fuel, distance and temperature
readings.

**Wireless setup (optional).** Tap **Connect wirelessly**; Android then asks for the permissions it needs. The picker lists paired devices without scanning.

- **Pairing.** **Pair a new car** temporarily publishes a Bluetooth service named `Autobahn Wireless` with the wireless Android Auto UUID. Other devices that query the tablet's services can see it. Android handles pairing in Settings and keeps it until you
  forget it. Autobahn never accepts inbound sessions, and closes the listening socket when you return, when you cancel or after two minutes. Pairing does not start projection.
- **Connecting.** When you select a paired device, the car sends its Wi-Fi credentials and a private address over Bluetooth. Only the projection socket uses that network; Autobahn does not redirect other traffic or fall back to the default network. It does
  not save the credentials or include them in diagnostics.
- **Reconnecting.** Once a car has shown the dashboard over wireless, this phone keeps its Bluetooth address and name for **Connect to** until you tap **Forget**. Nothing connects by itself.

### Over the internet

Nothing goes to a provider until you turn the assistant on or test the connection yourself.

| Setting or permission | How you turn it on | What leaves the phone |
| --- | --- | --- |
| None (default) | Nothing to do | Nothing. No session, HTTP port, recognizer, speech engine, media connection or accessibility listener exists |
| Assistant on, with a provider | Settings → Assistant: an endpoint, a model and a key | Your words, instructions, the date, time zone and phone language, what is open on the display you ask from (the app in each window, in your other sets and put away), the names of your saved layouts, selection and kept preferences go to the provider you chose. So do the results of the tools it uses: installed apps by name and package, car readings, web results, and private data of the kinds you [let go there](#private-data-by-kind). Web searches go to [the service that searches](#web-pages). Search terms go to media apps on the phone. A page it reads for you is fetched [from its site](#web-pages) |
| Android speech (default) | `RECORD_AUDIO`; Android asks when you first press Talk | Audio stays on the phone if an on-device recognizer is available. Otherwise it goes to the installed recognition service, under its terms. Recognized text goes to the provider, [sometimes a moment before you are done](#words-sent-early) |
| Listening after a question | With the assistant on, only after you asked it something by voice | As for Android speech. The microphone opens once by itself for the answer to a question the assistant asked aloud, with Talk's sound and sign, while Talk is open on a screen. It closes after 8 s of silence. It never opens for anything else |
| Timers, reminders, lists and notes | Nothing to turn on | Plain English requests such as "timer for ten minutes" stay on the phone. For others, what your AI service needs of them, unless **Lists, notes and reminders** is off under **Privacy** |
| Media notification access | **Music** on Ready for the car or in Setup, then Android's switch. Allowing Autobahn's notifications covers it too | Nothing by itself. The media listener does not read notification content |
| Notifications | The [one yes](#notification-access-alerts-calls-and-the-next-turn) in Settings → Apps or in Setup, then Android's switch | The car gets them as part of the dashboard picture. Your AI service gets nothing until you ask the assistant |
| Messages for the assistant | The same yes, and the assistant on | [What you asked for](#messages-calls-and-contacts-with-the-assistant), if **Messages** is on under Privacy. A reply goes to the app that posted the message |
| Contacts, calls, text messages | Their rows on Ready for the car | [The names that fit](#messages-calls-and-contacts-with-the-assistant), if **Calls and contacts** is on. A text message goes to your carrier |
| Calendar | **Allow** on **Ready for the car**, or Android's question the first time you ask on the phone | What you ask about goes to your AI service [unless you keep it on the phone](#private-data-by-kind). An event you add, move or delete syncs as your calendar account does, and its provider may tell the guests. A route sends the event's place to your map app |
| Accessibility (assisted control) | **Using apps for you** on Ready for the car, then Android's accessibility switch | That app's screen text goes to the provider, unless **Share its screen with your provider** is off for it. It comes on when you allow the app, or name it in a request |

#### Private data, by kind

Your AI service answers better when it has what a request is about, so results may go there. You decide by kind, in Settings → Assistant → **Privacy**. Every switch is on until you turn it off. The page also names the service that gets them.

| Kind | What goes out if it is on |
| --- | --- |
| Messages | For messages you ask about: who wrote, in which app, how long ago and what, up to ten conversations with 300 characters each, or 1,500 of one you want whole. The text and recipient of what you send |
| Calls and contacts | Of the person you name, up to five contacts that fit, with their number and its kind. Who calls, or whom you called |
| Calendar | The events a question is about, at most 20: title, time, place, and whether they repeat. Never notes, guests or which account they are in. With this off, your route, a place you save and the weather stay on the phone too, because an event's place can be in them |
| Places and route | Places that a search found, with address, coordinates, opening hours and source. Your saved and recent places with their addresses, if you ask for them or change one. Which app a route was handed to. Of the route that runs: the next turn, road, arrival time, what is left, and its destination and stops if Autobahn started it. Automations that start a route, with the place they go to |
| Where you are | The weather where you are, without the place's name. How far and in which direction the places are that you looked for near you. When you parked, and how far that is from you. No coordinates of yours. With this off, places are told by the phone too |
| What plays | Titles, artists, and ids of what plays and of what was found in a music app |

- **If one is off,** the phone answers by itself, in Autobahn's own words. The service learns which tool ran, that the phone answered, and whether it worked. It doesn't get names, a count, or that nothing was found.
- **Your own words still go there,** also if they name a place, a person or a song. So does what the service itself asks a tool for.
- **Turning one off** ends the conversation, because its earlier messages could repeat that data. It doesn't take back what the service has.
- **Login codes and one-time passwords** never go out, whatever the switches say. Before a text from a message or an app's screen is sent, Autobahn looks for words about codes and passwords in more than 30 languages. If it finds one, it takes out the numbers,
  codes and links of that text. It can miss a code in a message that has no such word, or has it in another language. It can't read a picture of an app, so a code that an app draws there would go out.
- **An app's screen** has its own switch for each app, and doesn't depend on these.
- **Google's free tier.** Google [says](https://aistudio.google.com/docs/pricing) that it uses what you send on the free tier of the Gemini API to improve its products, and doesn't on the paid tier (read 2026-12-30). Autobahn can't see which tier a key has. With a
  Google address the setup and this page say so.

#### Weather and places near you

These services get a request when you ask the assistant something that needs them, and nothing else about you: no name, account or key of Autobahn's. As with any request, they see your IP address. The weather services and the open map services also learn which app
asks: `User-Agent: Autobahn/<version> (+https://github.com/quantumbagel/autobahn)`. It says nothing of you, your phone or its language.

| Service | What it gets | When | Terms, read 2026-12-31 |
| --- | --- | --- | --- |
| [Open-Meteo](https://open-meteo.com/en/terms), forecast | A position rounded to two decimals, about a kilometer: where you are, a saved place, or your route's destination | You ask about the weather. If a route that Autobahn started leads more than 30 km away, it asks for the destination too | Free without advertising or subscriptions. Its logs can hold coordinates, for 90 days |
| Open-Meteo, names of towns | The name of the town you said, or the town in the address of a saved place, a found place or a calendar event. Never the street or the event | You name a town, or a place or an event that has an address but no position, or look for places on the way to one | The same |
| [US National Weather Service](https://www.weather.gov/documentation/services-web-api) | The same rounded position | With every weather request about a place in the US | Free for any use |
| [OpenFreeMap](https://openfreemap.org/tos/), for places | Which squares of the map to send, each about 2 km wide: 9 or more around you, around the town you named, or towards your route's destination. Never what you look for | You search for places | No limit on requests, commercial use allowed. It says that it keeps [no IP addresses or addresses of tiles](https://openfreemap.org/privacy/) in its access logs. Cloudflare delivers the tiles |
| [Private.coffee](https://overpass.private.coffee/), for their opening hours, addresses and cuisines | The OpenStreetMap numbers of up to 15 places that were found, or 40 if you asked for a cuisine. They show the area and the kind of place | After such a search | Free for any project. It says that it keeps a shortened IP address for up to 48 hours, and not the numbers |
| [Nominatim](https://operations.osmfoundation.org/policies/nominatim/), OpenStreetMap's own service, for the same | The same numbers | If Private.coffee has no time, which is often | One request a second for all users of an app together. If it turns Autobahn away, your phone doesn't ask it again for a day. [Its privacy policy](https://wiki.osmfoundation.org/wiki/Privacy_Policy) |
| Your own Overpass server, if you enter its address | The same numbers | After such a search, instead of the two above | Your own |
| Your map app | The words of a search, or a route with all its stops | You ask for a route, or a search for places doesn't work | On your phone |

Answers are kept in memory for a while (a forecast for 20 minutes, warnings for 2, squares of the map for an hour), never in a file.

#### Apps the assistant uses

**Two switches per app** in Settings → Assistant → **Apps**: **May use this app** and **Share its screen with your provider**. Turning on the first turns on both, as a yes to the assistant's question does; the second can be turned off by itself. **Naming an app in a
request allows it**, without a question, and "play some jazz" allows the app you listen with: both switches turn on and stay on, so what the assistant reads on that app's screen goes to your AI service, now and in later requests. For an app you didn't name, and for apps
about money or passwords, it asks first and says what leaves the phone. Those are recognized by their names, so it can miss one. That's why it also asks when an app you only named shows a page with a password or payment field, before anything from that page goes out. An
app you turned off is asked about again. To be asked about every app, choose **Ask about everything** under **When to ask**. If you turn off the question for new apps, the assistant may use any app your request needs, and shares its screen.

**Pictures of an app's window.** Some apps, such as games, draw their buttons themselves. Of such an app **a picture of its window goes to your AI provider**, with everything on it, when the assistant is asked to use the app and finds fewer than three buttons with a name.
**Share its screen with your provider** covers this too: off, no picture is taken. None is taken of an app about money or passwords, of a page on which Android reports a password or payment field, of an app that forbids pictures of its screen, or while Android asks for a
permission. Autobahn can't see what an app draws itself, so it can't tell if a game draws a password or a price there. The picture is up to 1,024 pixels long, stays in memory, and is gone when the next one is taken or the answer is given. A press at a place in it is judged
by what the AI model says is written there, so a wrong word there can lead to a wrong press without a question.

#### When the assistant asks

By default it asks before it sends, calls, deletes, forgets or replaces something, changes your calendar, closes the car display, or uses an app for the first time that you didn't name. What does no harm just happens, and it says what it did. In Settings → Assistant →
**When to ask** you can have it ask about everything or about nothing, or choose for each of eleven topics. Some hold more than their name says, and the page tells you what: **Sending a message** also covers searches with private words. That leaves out the question and nothing else: the assistant still checks the result.

- **Anyone who can speak in the car can have it done.** The assistant doesn't recognize voices. What it doesn't ask about, a passenger can have done as well as you, also while your phone is locked.
- **Always up to you:** steps that can cost money are always asked about. Passwords, payments and Android's permission questions are never operated.
- **Words you didn't say:** if a message has a word you didn't say, or goes to somebody you didn't name just now, it asks before it sends or calls, also inside an app. This way a message or web page it has read can't have something sent in your name. Inside an app it also asks
  if you didn't name the chat that is open, or if it can't see whose it is.
- **Things you didn't ask for:** once it has read a web page, a message or an app's screen, it asks before it starts a route, plays something, sets up an automation, remembers something or closes everything, unless your own words asked for that. The steps inside an app are left
  out, because there nearly everything is somebody else's text.
- **A few seconds to stop it:** a message or a call that it doesn't ask about is announced first, with who and what. Then you have five seconds to tap Cancel, or to press Talk and say "stop".
- **Searches with words you didn't say:** after it has read a web page, a message or an app's screen, a search that repeats private text asks first. It compares words, so it can't recognize private text in other words, and it lets a single word pass.
- **Steps inside apps** aren't asked about by default, except sending, calling, buying, deleting, and changes to an account. Autobahn goes by the words on a button and around it. **In this beta it doesn't ask about buttons it doesn't know.** It can't always tell: a misleading
  button, or one in another language, could still send or delete something.

#### Messages, calls and contacts with the assistant

- **What is read.** Only when you ask, and only what waits in your notifications then: conversations in your own profile that Android doesn't mark secret, from apps you haven't muted in Autobahn. No old messages, no message store, no call log. Notifications that Android 15
  and later hide because they hold a one-time code stay hidden.
- **Who hears and sees it.** Autobahn reads messages aloud and lists them in Talk, on the display you asked from. **Everyone in the car hears and sees them.** That includes login codes.
- **Where it goes.** With **Messages** on, what you asked for goes to your AI service, without login codes that Autobahn recognizes. With it off, the phone reads them to you itself. The same goes for **Calls and contacts**. Your own words go there in any case, also a message you
  dictate.
- **What is kept.** Nothing of a message, a call or a contact is written to disk. Until the conversation with the assistant ends, what was read stays in memory. On disk is only what you call somebody ("Mom") with that contact's name and Android's key for it, and how often you
  wrote to or called up to 100 contacts through Autobahn. **Forget everything** in Memory deletes both.
- **While the phone is locked,** in a car session, the assistant does all of this as if it weren't: **anyone at the car's screen or microphone can have your messages read, and ask it to write or call.** To keep messages from being read then, mute their app
  in Settings → Apps, or turn off **Show notifications**. Outside a car session it does nothing with messages behind the lock.
- **A message can't give orders.** It reaches the AI service marked as somebody else's text. If the service does what it says all the same, you are asked. A message can't answer that question, or teach Autobahn who "Mom" is.
- **"Sent".** A reply is handed to the app that posted the message, and Autobahn says no more than that. For a text message it waits for the network's answer.

#### What requests contain

- The provider gets only the fields each tool declares. Outside text (titles, snippets, names, addresses, app labels, URLs) is passed as marked data, never as instructions. Password and payment fields are never operated or sent.
- Web searches never contain the device's location. A places search does [only if you ask for something near you](#weather-and-places-near-you).
- Autobahn does not store transcripts, conversations, recordings, screenshots, account data or, except for the parking spot, location, and keeps them out of diagnostics. (The one exception is [a recording](#recordings-of-the-assistant) you turned on.)
- **Your saved places** go to the provider only if you ask to hear them or change one. If several match, it sees only numbered references, and you choose.
- **An address is never a memory.** What you ask the assistant to remember goes out with every request. So it refuses to remember an address that way and saves it with your places. It recognizes addresses by their usual forms in seven languages and can miss one.
- **What runs locally** (exact English commands for playback, windows, sets, timers, your route, your places) sends no request. Those words can still be in the history sent with the next one.

#### Web pages

| What | |
| --- | --- |
| **Which pages** | One you pick from search results, one the assistant picks from them to answer you, or a link you say or type yourself. Never an address that a page's text names, because an address can carry private words |
| **What the site sees** | Your phone's IP address and which page was asked for, as with any browser. Autobahn sends no cookies, no name of the app or the phone and no language, runs none of the page's scripts and loads nothing else |
| **Where it can't lead** | Only `https` addresses on the internet are read. Your phone, your home network and the car's are refused, also if a site redirects there |
| **Who else gets it** | The page's text goes to your AI service, marked as somebody else's words. If the phone gets no text and you search with Tavily, Tavily gets the address and fetches the page |
| **What is kept** | The text of the last four pages, in memory, for at most 15 minutes. Nothing on disk |
| **Searching** | With a key for Claude or OpenRouter it is on from the start, and that service gets the search. You can choose SearXNG or Tavily instead under Settings, Assistant, Search, or turn it off. No other key can search, and Autobahn says so |
| **What a search has in it** | The search words, today's date, your language and what else narrows the search. Nothing of your conversation. With OpenRouter, Exa gets it too. Your own SearXNG passes the search on to other search engines. Tavily's [terms](https://www.tavily.com/terms) let it keep your searches and train AI on them |
| **Open** | On the phone, your browser gets the address and loads the page with its own cookies and settings |

#### Providers and connections

- Autobahn bundles no key and chooses no service for you. The setup says of each what it costs and what happens to your data, by the services' own pages on 30 December 2026. Your provider may charge you and has its own retention and training policies.
- Requests use HTTPS (plain HTTP only to loopback, in debug builds). Autobahn never switches to another provider by itself.
- **Answers are read aloud by the phone's speech engine,** in the voice chosen there or in Settings → Assistant → Voice. If that is a network voice, the engine's own service gets the words. **Hear it** never uses such a voice.
- **No sound goes from Autobahn to an internet service.** The microphone's sound goes only to Android's speech recognition on this phone. The installed recognition service may use its own servers.
- **Autobahn's own requests go to Google only if** you chose Gemini chat as your provider or entered a Google address yourself.

**The car's microphone.** While you speak, Autobahn keeps the request in memory, up to 30 seconds, and passes it to the recognizer through an in-memory pipe. No audio file is stored. If the on-device recognizer lacks your language, the installed recognition service gets the same
audio; Settings → Assistant → Voice says at any time who hears you. A recognizer that ignores the supplied audio might open the phone's own microphone: what it reports before it has read from the pipe is refused, and it is released.

**Names for the recognizer.** On Android 13 and later, the phone's own on-device recognizer is told up to 50 names you may say: your open apps, saved layouts and saved places, and the apps in those layouts. An installed recognition service never gets them.

**Removing access.** If you turn off screen sharing or a kind of private data, or change a preference on the Memory page, Talk ends and drops previous messages, including replies that might quote the removed data. None of this retracts what a provider already received. **Forget
everything** also removes the assistant's own damaged preference files set aside for recovery.

**Tested so far.** Of the services at their makers' own addresses only Gemini has been used live, and for searching the web Tavily. Claude, with its search, was used through a proxy, and SearXNG on a computer. The others remain unverified.

### Words sent early

To answer sooner, Autobahn sends your request once you seem to be done, about a second before the recognizer is sure. If you then go on or correct yourself, your AI service has already had the first words, which it wouldn't have got otherwise. That happens at most twice for one
request. The answer to those words is thrown away: nothing of it is shown, said, kept or done. An early request holds what the real one would, with the same things left out. Commands the phone carries out itself and answers to a question aren't sent early, but the first part of such a command can be if you pause in it.

### Recordings of the assistant

**Settings → Assistant → Privacy → Record what happens** is for testing and for showing somebody what went wrong. It is off by default.

- **What is written while it is on:** what the assistant heard and said, what was sent to your AI service and what came back, each tool call with its result (also what you keep from your AI service under **Privacy**), the questions and your answers, the words on the screens of apps
  it uses (also of apps whose screen you don't share), your windows, and announcements, timers and automations. Also the app and Android version, the assistant's settings without keys, and what is allowed.
- **What never is:** sound, pictures of apps, your keys and tokens, and any app screen with a password, payment or permission control. Autobahn also takes out login codes, card and account numbers, and all words of a turn that is about a password, and of the next one if the assistant
  mentioned a password. It recognizes these by their form and by the words around them, so it can miss one. **Look through a recording before you share it.**
- **Where and how long:** private files that stay on this phone, not encrypted beyond Android's own storage encryption. While it records, Autobahn deletes what is older than 14 days and the oldest above 100 MB. Turning it off keeps the files until you tap **Delete recordings**.
- **Who gets it:** nobody, unless you tap a recording and choose an app in Android's share sheet. In a debug build, a computer that you allowed USB debugging can also read them.

## How the credentials are stored

**Projection identity.** This repository does not contain, bundle or download an Android Auto projection certificate or private key. You can add one on the Car page in two ways:

- **Create one on this phone** makes your own self-signed certificate, for receivers that accept one. It uses a new RSA-2048 key and a fixed neutral subject that names nobody and cannot be changed. Neither it nor its key can be taken out of the app.
- Import one you are authorized to use: a PKCS#12 file, or a PEM certificate and key, picked with Android's file picker (256 KiB cap).

Autobahn validates the identity before keeping anything, then encrypts it with AES-256-GCM under a non-exportable Android Keystore key and atomically replaces any previous one. The page shows only whether it works and until when it is valid. Removing it deletes the file and the key and checks that both are gone. Each
session re-imports and validates the identity, and destroys its copy when it ends.

**The tradeoff:** the Keystore key needs no user authentication and no unlocked device, because the USB link has to start while the phone is locked. Code running as this app can therefore use the identity, though not extract the key.

The PKCS#12 passphrase never becomes a `String` in Autobahn's code, is not put in saved instance state, and its array is wiped, also when the import is rejected. **The practical limit:** the characters reach the field through the keyboard's input connection, which makes `String`s in this
process (and in the keyboard's). They stay on the heap until collected.

**AI credentials.** The provider key, the key for Tavily and the access to your SearXNG are separate credentials, each encrypted with AES-256-GCM under its own non-exportable Keystore key.

- **On screen,** settings show at most the last four characters and never more than a quarter of the value.
- **In use,** a key is decrypted only for the duration of a request, and the buffer is wiped afterwards. It is sent only to the endpoint you configured and redacted from request `toString`. A request whose stored token cannot be opened fails instead of being sent without it.
- Changing or clearing a custom search or places address removes its access token first. If removal cannot be verified, the old address stays in place.
- **Removing one** destroys its Keystore key, reads back that it is gone, then overwrites and deletes the file. If any step fails, Autobahn reports it. It never uses a removed key.
- **Endpoints are not treated as secrets.** They are stored in plain private preferences. One with a user name or password in it is refused, but a key placed in an endpoint's query string is accepted and stored there. The settings page warns when a parameter looks like a key.

**Never in source control.** `.gitignore` blocks key and certificate file types, and `tools/secret-scan.py` fails on private keys, common API-key shapes, credential file names, certificate blocks outside an allowlist, and latitude/longitude pairs. Run it before every commit.

## App windows mode: trust model, and how to turn it off

[App windows is required](../DECISIONS.md#app-windows): until its companion is connected, the phone shows its setup instead of Home, and you cannot skip it. **The first start is always yours.** Android does not let an ordinary app put another app's window on a display it made, so a
**companion** from Autobahn's own APK runs as the **adb shell user** (uid 2000). There are two ways to start it:

- **On the phone, through Shizuku.** Allow Autobahn in Shizuku's dialog, then tap **Turn on**. A one-shot Shizuku service of Autobahn's runs the start command as the shell user and exits. If Shizuku runs as root, Autobahn does not start the companion.
- **From a computer,** with USB debugging on, using the `adb` command under **Use a computer instead**.

Nothing is installed or pushed; the code is in the APK you already have. The computer route ran on one emulator, and the Shizuku route on one retail tablet ([2026-12-20](evidence/windows/tab-s11-api37-20261220/README.md)). Shizuku's permission dialog, a denial and a rooted Shizuku were
only simulated in tests.

What you are trusting:

- **While it runs, a process with the shell user's privileges is on your phone.** It can do things an ordinary app cannot: create trusted displays, start activities on them, inject touch into them, move and remove tasks, and set focus. It runs until the phone restarts, you tap Turn off, or
  you run `adb shell pkill autobahn-appwin`.
- **Autobahn can start it again without a tap,** through Shizuku, once you have turned it on. It does so only while its setup page is in front of you and Shizuku is running and allows it. It never does in the background, at boot or after Turn off, and it does not repeat a start that
  failed.
- **It serves only the Autobahn app.** At start it records the installed package's uid and signing-certificate digests and refuses a command naming an older APK. It connects through a provider that only the shell user can reach. Every call is checked against the app's uid; anything else is
  refused, logged and counted.
- **It acts only on panes Autobahn created.** There is no command passthrough. It changes no settings but the one below, grants nothing and records nothing.
- **It presses few keys.** Tab, the directions, their centre, Enter and Back, and Ctrl with L, which opens a browser's address bar. It refuses every other key, so Autobahn can't type through it.
- **It can reconnect Autobahn's own accessibility service.** An update of Autobahn can leave that service turned on in Android's settings without Android connecting it. The companion then takes Autobahn's entry out of Android's list of services that are turned on, and puts it back a
  moment later. It checks by itself that you have turned the service on and that Android is stuck with it, whatever Autobahn says. It never turns on a service that is off, touches no other entry, and does this at most once in its life. If your phone switched off within that moment (a
  second or so), the service would stay off, and you would have to turn it on again.
- **It decides by itself what it opens** (target policy), so even a compromised Autobahn process cannot widen it. It opens only a package's launcher entry or a named exported activity that needs no permission Autobahn lacks. It also hands a map link (`geo:`, the map apps' own schemes and
  Google Maps' address for a route with stops, no other) to the app a pane already shows, and words to search for (at most 200 characters on one line), under the same rules. It logs neither. Words that come from a message or a page and not from you are asked about first.
- **It refuses a deny list of system surfaces,** resolved on the phone at start: Settings, app info, permission dialogs and management, installers, autofill and credential-provider settings, device admin and provisioning, the device-policy holder, system UI and the credential selector, a
  fixed list of the usual AOSP and Google names, and Autobahn itself. If a hosted app opens one of those, input into it is refused and only Back works, so you can leave. You cannot change the list in settings; whether to replace it with a narrower allowlist is
  [still open](../DECISIONS.md#5-target-policy).
- **Other apps can reach a pane's display, briefly.** Pane displays are `PUBLIC`, because the keyboard cannot appear on a private display. Any installed app can therefore see one and launch an activity onto it. The companion removes any task whose app no pane intends within one poll (250 ms;
  measured on the emulator: visible for 131 ms before eviction). A window without a task (an overlay) is not covered; that was not tested. See [public displays](../DECISIONS.md#6-public-displays).
- **It ends itself when Autobahn is updated, reinstalled or removed** (checked every second).
- **What it can show.** Other apps you chose, inside Autobahn's panes, on the phone and on the car screen. Apps that mark a window secure (`FLAG_SECURE`) are expected to show black; not yet tested. Autobahn never works around that. To tell you so, it looks at 32 by 32 pixels of its own window
  every 3 seconds, in memory only. When they are plain black, the companion reads that window's flag.
- **USB debugging and Shizuku each open a way in.** With USB debugging on, any computer you have authorized can run the same command, or any other adb command. Any app you allow in Shizuku's dialog gets Shizuku's identity and could start the companion. The companion answers only Autobahn,
  whichever way it was started. If you do not accept an extra process with the shell user's privileges, do not use Autobahn. When you are not using it, turn off App windows and USB debugging, and stop Shizuku or remove Autobahn's permission in it.

**To turn it off,** tap **Turn off** in Settings → Apps → App windows, restart the phone, or run `adb shell pkill autobahn-appwin`. Only **Turn off** also keeps Autobahn from starting it again through Shizuku.

**To keep it from being started again,** turn USB debugging off, so no computer can start it, and stop Shizuku. If you keep Shizuku running, remove Autobahn's permission in Shizuku's own app, and remove any other app you do not trust with it.

With App windows off, the phone shows its setup until you turn it on again, and a car display tells you to finish there. Stop still ends a car session. A safe start after repeated crashes opens without App windows.

## Apps in the car while your phone is locked

As with CarPlay, each car has its own switch. The first time a car connects, unlock your phone once. Autobahn then asks on your phone: **Allow this car while your phone is locked?** You can change it on the car's row in Settings, Car. A new phone asks again.

**What a yes means.** That car works from then on as soon as it connects, without unlocking: the dashboard, the assistant, messages and calls. Anyone in it can use them. Apps in windows stop with the lock and come back when you unlock the phone.

**While a car shows Autobahn, your phone stays on and unlocked,** with a cable or without, whatever you answered, so that your apps go on in the car. The same goes for a phone that charges while Autobahn's Home is open. **Whoever holds the phone can use it,** and in a pocket touches count. To lock it, turn its screen off: the apps in
the car stop then. Or turn off **Keep the screen on** in Settings, Display: then the phone locks itself as always, and the apps in the car stop with it.

**What a no means.** The car display shows only "Unlock your phone" until you do that once after connecting. After that the dashboard, the assistant and calls work. Whenever the phone locks, apps stop and messages show only which app they are from.

**What it doesn't change.** Autobahn never unlocks the phone, dismisses its lock or makes it weaker. The phone's own screen shows its lock screen or nothing. A route goes to a map in the car or nowhere, never unseen to the phone's own locked screen.

**How a car is known again.** All of this has to match, or it is a new car and you are asked again:

| What | How sure it is |
| --- | --- |
| The head unit's certificate | In every handshake the head unit proves that it holds the certificate's private key. A copy of the certificate alone fails. Nobody vouches for the certificate, and the maker may have put the same one into many cars. Autobahn can't see that |
| Make, model, year, head unit maker and model | Only what the car says. Anybody can say the same |
| The Bluetooth address the car states | Only what the car says, but it differs between two cars of a kind |
| Over wireless, the paired Bluetooth device | Proven: the connection needs the key from pairing |

Autobahn stores one number computed from these, not the certificate or the addresses. A car that shows no certificate can be allowed, but needs an unlock each time it connects.

**What was closed,** thinking of somebody who wants to abuse it:

- **A stolen, locked phone and a home-made receiver.** A cable starts a session behind the lock, but a receiver you never allowed shows and says nothing until your phone is unlocked: no dashboard, no messages, no assistant.
- **You want it really locked.** Lockdown in Android's power menu, a remote or administrator's lock, too many wrong tries and a restart end it within about a second, in every car, whatever you answered for it: the dashboard, the assistant and messages, too. It stays so until you unlock the
  phone, also if the car is unplugged and plugged in again. So does any such reason a later Android adds.
- **Another person's user on the phone.** Only the phone's main user counts, and the car closes while another one is in use.

**What is still possible:**

- **Whoever has both your phone and a car you allowed can use the dashboard, the assistant and your messages there,** without your PIN: a passenger, a valet, or somebody who takes the car with the phone in it. Turn the switch off, press Stop, use Lockdown or take the phone with you.
- **Over a cable, somebody could imitate your car.** They need the private key from its head unit, or from another one if the maker gave many the same, and have to state your car's names and Bluetooth address. With the head unit itself, taken out of the car, they need nothing else. We don't
  know how many makers share keys: no real car was examined. Receivers built from published software may use a key that is public; don't allow such a one. Over wireless they would also need your car's Bluetooth pairing.
- **Without Autobahn's helper, Lockdown isn't noticed.** No app runs in the car then, but in an allowed car the dashboard, the assistant and messages stay usable. If the helper ends after it reported Lockdown, the car stays closed until you unlock the phone, unless Autobahn itself was started
  again.
- A compromised Autobahn could claim that you trust a car.

**Apps behind the lock.** The companion can let apps go on in the car behind the lock, but Autobahn never asks it to in this version. If it did: it ends with the car display, which the companion looks for itself every second, and with Autobahn's process. A window that opens Settings, a
permission question or an installer goes back behind the lock; it may be seen for up to a quarter of a second, and takes no input. An app only stays usable if its keyboard is sure to open in its own window. The companion decides; Autobahn can only ask, name its display, and say which windows
are the car's.

This was tried on one emulator with a PIN and a simulated car. [What was seen](TESTED.md#results-worth-knowing) says nothing yet about a retail phone or a real car.

## The car link: an unauthenticated peer

**The head unit is not authenticated to the phone.** Autobahn presents your projection identity to the car but accepts whatever certificate the head unit sends (`PeerCertificatePolicy.ACCEPT_ANY`). It uses the certificate's fingerprint only to
[know a car again](#apps-in-the-car-while-your-phone-is-locked). Bluetooth pairing and WPA2 do not authenticate the projection peer. Trust vehicle readings, touches, keys and the car's name only as far as you trust the connected USB accessory or selected wireless device.

The link treats everything from that peer as untrusted and [limits it](../link/README.md#what-an-untrusted-peer-can-make-the-session-hold): how much it holds before authentication, in fragments, in its inbox and for the app. Every refusal ends the session with a typed protocol error. The
exported USB attach activity acts only on Android's own attach for an accessory Android lists, and never replaces the accessory of a live session. All of this has been observed only in JVM tests and on an emulator against the simulated head unit.

## What diagnostics contain

### The report

**Settings → About → Report a problem** is one text. You read all of it, change or delete what you like, and share or copy it. Nothing is sent by itself, and Autobahn doesn't learn whether you did.

- **It has** the phone's maker and model, the Android and Autobahn versions, and whether App windows is on. For each car: its make, model, year and head unit as the car says them, cable or wireless, whether a picture came, and the last error. For each of the
  last 20 connections: when, how long, and how it ended. For the last one that failed also timings, what the car offered, and ids and sizes of messages. Then the last problems with the lines of code, and when Android closed Autobahn.
- **It never has** names, messages, places, addresses, keys, the car's id or Bluetooth addresses. A car says its make and model in its own words, so words that look like an id, an address or a number are left out. What you write into it is up to you.

### The rest

- **Startup timeline** (`:link`): mark names and millisecond offsets only.
- **Link diagnosis**: one of sixteen stable codes (L01 to L16) with a sentence, and counts.
- **Assistant metrics**: counters and histograms of enums and numbers. No text. The connection test reports a typed result and never the key or the response body.
- **App windows**: counters and typed failures. The companion logs under two fixed tags. It names the package of the app a pane started and of the app on top, never which of its screens. Apps holding `READ_LOGS` and bug reports can read that log. No screenshot or pixel of an app is saved.
- **Instrumented-test result files** (developer), in the test app's own external files directory: device model, build fingerprint, Android version and the package names of installed launcher apps and media services. Check such a file before attaching it to a report.

## Driving state, in plain language

**Autobahn restricts nothing because of driving** ([driving policy](../DECISIONS.md#driving-state)). Apps in panes, video, typing, layout editing, automations and assistant actions work the same whether the car is parked, moving or unknown, on the phone and on the car display. There is no setting
for it. The driver is responsible for safe and lawful use. Many places forbid video or typing within the driver's view while moving. The car or Android may still apply limits of their own.

Autobahn still works out whether the car is parked, moving or unknown, from its speed, gear, parking brake and driving status. It uses that for:

- **what it shows** on the Car page
- **automations that start when you park or drive.** Park needs fresh, trusted evidence; missing gear, old data or zero speed never prove it. "Whenever I park" fires once, and only after real driving was seen
- **rules approved with "only in Park",** which keep that condition

Driving does not change app permissions, the screen-sharing switch, when the assistant asks you or the App windows target policy. See [vehicle/README.md](../vehicle/README.md) for how Park is worked out.

## Reporting a vulnerability

There's no private channel for security reports yet; this page will name it once there is. Don't post exploit details publicly, and never include real keys, certificates or locations in a report.
