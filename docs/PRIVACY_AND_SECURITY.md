<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Privacy and security

Autobahn has no account, no ads, no analytics and no crash reporting. Until you connect a car or turn on the
assistant, nothing leaves your phone, with one exception: if you answer a message by voice, Android's speech
recognition may send the sound to its own servers.

Two parts of Autobahn need your trust, and you should know about them before you start. [App
windows](#app-windows-mode-trust-model-and-how-to-turn-it-off) runs a helper that can do more than a normal app. And
if you use the assistant, [your AI provider](#your-ai-provider) sees what your requests are about.

The first part of this page is for everyone. The [second part](#the-details) lists permissions, files and how keys are
stored.

**For everyone:** [What leaves your phone](#what-leaves-your-phone) · [When the assistant
asks](#when-the-assistant-asks) · [App windows](#app-windows-mode-trust-model-and-how-to-turn-it-off) · [Locked
phone](#apps-in-the-car-while-your-phone-is-locked) · [Notifications](#notifications) ·
[Recordings](#recordings-of-the-assistant) · [New phone](#moving-to-a-new-phone) · [Driving](#driving) · [Turning
things off](#how-to-turn-things-off)

## What leaves your phone

### Over the internet

| Who gets something | What | When |
| --- | --- | --- |
| Your AI provider | [Your words as text, and what a request needs](#your-ai-provider) | You ask the assistant something, or test the connection |
| Android's speech recognition | The sound of your voice. It stays on the phone if the phone can recognize your language itself. Otherwise the speech service on your phone gets it, and may use its own servers | You talk to the assistant or dictate a reply |
| Android's speech engine | The text of an answer, if you chose a voice that works over the internet | The assistant answers aloud |
| A search service and websites | [The search, or the page to read](#searching-the-web) | The assistant looks something up |
| Weather services | [Roughly which place](#weather) | You ask about the weather |
| Your other apps | A route or search goes to your map app, a reply to the messaging app, a timer to your clock app, and an event to your calendar, which syncs it as always. Texts and calls go through your carrier | You ask for it |

Autobahn itself never sends sound to the internet.

### Your car

While it's connected, by cable or its own Wi-Fi, your car gets the picture of the dashboard, the sound of your apps and
what the assistant says. If the car has its own place for it, such as the display behind the wheel, it also gets the
song with its cover, your next turn and arrival, and who's calling. A car that may not be used yet, because the phone is
locked, gets none of those three. Your car sends back touches, its microphone, and readings such as speed, gear, fuel and temperature. Autobahn can't
check [who the car really is](#the-car-isnt-verified).

The phone companion shows the last car's layout with app icons. If you choose a photo, Autobahn keeps a smaller
copy without the original metadata. The name and photo you choose stay on this phone. Forgetting the car removes
both. Cars that give no identifying details and have the same display profile can share a layout and its picture.

### Your AI provider

You choose the provider and enter your own key. Autobahn comes with none and never switches by itself. What your
provider keeps, and for how long, is up to its terms.

With every request it gets:

- what you said or typed, and the conversation so far
- what you asked the assistant to remember
- the date, your time zone and language, and which apps are open

If a request needs it, it also gets installed apps by name, car readings, search results, the screen of an app that
the assistant uses for you, and private data. You decide about private data under Settings → Assistant → **Privacy**.
Every switch is on until you turn it off.

| Switch | What your provider gets while it's on |
| --- | --- |
| Messages | Who wrote, when, in which app and what, for the messages you ask about |
| Calls and contacts | Contacts that fit the name you said, at most five, with their numbers. Who called |
| Calendar | The events you ask about, with time and place. Notes and guests only if you ask about them |
| Places and route | Saved places you ask about, your route, the next turn and when you arrive |
| Where you are | The weather around you. Never your coordinates |
| What plays | Titles and artists, and what it finds in your music apps |

If you turn one off, the phone answers by itself. Your provider only learns that it did and whether it worked. It
doesn't take back what was sent before, and your own words always go there, also when they name a person or place.

We don't hide or leave out anything because of what it says. If you ask about a message with a login code in it, the
code goes along. The same goes for a payment page or a password in an app that the assistant uses, though Android
shows most passwords as dots.

In Settings → Apps, choose separately whether the assistant may control an app and whether your
provider may see its screen. A shared screen can include text and pictures. Asking for a song can
use that player once. It leaves both switches alone. If you turn off **What plays**, results from
steps inside apps stay on the phone too, since they can include a title or artist.

Older versions could turn on both switches for a music request. We can't tell those grants apart
from choices you made yourself. After updating, you'll need to allow access again. You can say no
to sharing and still let the assistant work with controls on the phone. Changing your provider’s
address also clears screen sharing for all apps.

Talk waits for the recognizer’s final words before sending a request to your AI provider. The speech
recognizer itself may use a network service.

If you use Gemini, Google [says](https://aistudio.google.com/docs/pricing) it uses what you send with a free Gemini
key to improve its products, and doesn't with a paid one. Autobahn can't see which one you have.

### Searching the web

A search contains your search words, the date and your language, and nothing else from your conversation. With a key
from Anthropic or OpenRouter, that service does the search; with OpenRouter, a company called Exa gets it too. You can
use your own SearXNG server or Tavily instead, or turn search off under Settings → Assistant → **Search**. Tavily's
[terms](https://www.tavily.com/terms) let it keep your searches and train AI with them.

Your phone opens web pages itself. The website sees your IP address, as with any browser. It gets no cookies, no name
of the app or phone, and its scripts don't run. The text of the page goes to your AI provider. If the phone can't read
a page and you use Tavily, Tavily opens it.

### Weather

[Open-Meteo](https://open-meteo.com/en/terms) gets a position rounded to about a kilometer, or the name of a town.
It's where you are, a saved place or where your route goes. For places in the US, the [National Weather
Service](https://www.weather.gov/documentation/services-web-api) gets the same position for its warnings. Both see
your IP address and that Autobahn is asking. They get no name or account. Open-Meteo says its logs can hold
coordinates for 90 days.

Autobahn looks up your position when you ask for the weather or save the place you're at, and only while it's on your
screen or a car is connected. It never follows you and keeps nothing, unless you save the place.

## When the assistant asks

It asks before it sends, calls, deletes or replaces something, changes your calendar, closes the car display, or uses
an app that you didn't name. Everything else just happens, and it tells you. Under Settings → Assistant → **When to
ask** you can change that for eleven topics, or for all of them at once.

It asks before pressing a payment button it recognizes. Android’s permission questions are left to you.

If it has just read a web page, a message or an app, somebody else's text could be behind what it wants to do. So it
also asks before it starts a route, plays something, makes an automation or remembers something that you didn't ask
for. And it asks before it sends words that you didn't say. This works by comparing words. It catches a lot, but not
everything.

Some things you should know:

- It doesn't recognize voices. Anyone in the car can ask for anything, also while your phone is locked, and everyone
  hears the answer.
- An app can give a button a misleading name. If the assistant can only see a picture, you make the tap.
- If you turn off questions for messages or calls, the five seconds to stop an action start after the
  warning finishes playing. If the warning fails, the identity is uncertain, or the message doesn't
  match the full request, the assistant waits for your approval.
- Changing displays clears the current conversation. A confirmation from the phone can't be answered
  in the car.

The microphone opens when you press Talk. It opens once more by itself if the assistant has asked you something aloud,
and closes after 8 seconds of silence.

## App windows mode: trust model, and how to turn it off

Android doesn't let a normal app show other apps in its own windows. Autobahn needs a helper for that, a second
process from the same APK that runs as the **adb shell user**. That's the user a computer gets with USB debugging. It
can start apps on displays it made, touch them, and move or close them. No normal app can do that, and Autobahn can't
be used without it.

You can allow Autobahn in Shizuku or start the helper from a computer. It runs until you turn it off or the phone restarts.

What we do to keep it small:

- It only answers Autobahn. It checks the caller every time, and it ends itself when Autobahn is updated or removed.
- It only acts on windows that Autobahn made, and has no way to run other commands.
- It grants no permissions. While a car is connected it passes the sound of your apps on to Autobahn, for the car. Calls
  and alarms aren't part of that, and none of it is saved.
- It decides by itself what it opens. Settings, permission questions, installers and other system screens are refused,
  even if Autobahn asks for them.
- It changes two settings. While your apps' sound goes to the car, it turns off **Audio** for that car in Android's
  Bluetooth settings, because cars pause music that arrives twice. It turns it on again afterwards. If the phone restarts
  in between, that happens the next time the helper starts. And if Android loses the connection to Autobahn's accessibility service after an update, the
  helper turns the service off and on again. It never does that if you've turned it off.

What's left:

- If somebody finds a hole in the helper, they get the rights of the shell user.
- For a moment, another app on your phone can open something in one of its windows. The helper removes it, and on an
  emulator that took 131 ms. We haven't tested other apps that draw over a window.
- The ways to start it are open to others too. With USB debugging on, a computer that you've allowed can do anything
  that `adb` can. An app that you allow in Shizuku gets the same rights as the helper.

If Shizuku is running and you've granted access, Autobahn starts the helper automatically when setup is on the
phone or car display. It never does that in the background or after you've turned it off.

**To turn it off,** go to Settings → Setup → App windows and tap **Turn off**. Restarting the phone or running
`adb shell pkill autobahn-appwin` also ends it, but then Autobahn may start it again through Shizuku.

**To make sure that nobody starts it again,** turn off USB debugging, and stop Shizuku or remove Autobahn there.

If this is more than you want to allow, please don't use Autobahn.

## Apps in the car while your phone is locked

The first time a car connects, unlock your phone once. Autobahn then asks: **Allow this car while your phone is
locked?** You can change your answer on the car's page in Settings → Car.

If you allow it, the assistant, messages and calls work in that car right after you connect, without your PIN. Anyone
in the car can use them. So can somebody who takes both your car and your phone. Your apps stop while the phone is
locked.

If you don't, the car offers Exit and asks you to unlock your phone once per connection.
Until then it can't play your app audio or use the playback keys. On first connection only phone
windows already in view can appear in the car. A set that won’t fit stays on the phone.

**While a car shows Autobahn, your phone stays on and unlocked,** so that your apps keep running. Whoever holds the
phone can use it. Turn off its screen to lock it, or turn off **Keep the screen on** in Settings → Display.

A phone thief with their own car display gets nowhere, because an unknown car shows nothing until the phone is
unlocked. If you want to close every car at once, choose **Lockdown** in Android's power menu. Restarting the phone or
locking it remotely does the same. This needs the helper to be running.

Autobahn never unlocks your phone or weakens its lock.

## Notifications

Autobahn can show new messages, calls and your next turn, and the assistant can read and answer messages. That's one
switch, and it's off at first. Android's permission for it is broad: it lets Autobahn read all your notifications.

**How much a message shows** is up to you, in Settings → Apps: **Only the app**, which is the default, **Who wrote**,
or **All of it**. Passengers can see it. While the phone is locked, a car that you didn't allow shows only the app.

If a player leaves the cover out of the song details, Autobahn can use the picture in that player's media
notification. It checks that the notification belongs to the same playback session.

Notifications stay in memory and are never written to a file. Turn off **Show its alerts** on an app's
page to hide its messages. The assistant won't read them then either. **Show calls and directions**
controls that app's ongoing calls and turns separately. Apps muted before this choice was added keep
both off. **Show notifications** stops these alerts. If you separately gave Android permission for
music controls, you can review that access from Settings → Apps. A reply or reading stops when
permission changes or the conversation disappears.

**Hear it** reads a message aloud with a voice on the phone, and no AI provider gets it. A reply you dictate there
isn't sent until you've seen it and tapped **Send**.

## Recordings of the assistant

If something goes wrong, you can turn on **Record what happens** under Settings → Assistant → Privacy. It's off by
default.

A recording has everything the assistant heard, said and did, what your provider got and answered, and the words on
the screens of apps it used. That includes login codes, card numbers, passwords that you said, and what you otherwise
keep from your provider. It has no sound, no pictures and none of Autobahn's keys.

Stop recording and read the preview before sharing. If the file changes, review it again. You can still
read and delete recordings after removing your key. While it's recording, Autobahn deletes what's
older than 14 days, and the oldest when it gets larger than 100 MB. **Delete recordings** removes them all.

## Moving to a new phone

There's no backup, and nothing goes to a cloud. If you set up a new phone from your old one, Android can copy your
windows and sets, your saved places, and how you set up the display, your apps and your map app. One of those places
may be your home address.

Everything else stays behind: keys, the certificate, permissions, allowed cars, automations, recordings, and the
assistant's settings and memory.

## Driving

Autobahn doesn't block apps, video, typing or the assistant while you drive, and there's no setting for it. You're
responsible for using it safely and legally. Many places forbid video or typing in the driver's view.

It does work out whether you're parked, from the car's speed, gear, parking brake and driving status. Automations and
the Car page use that, and nothing else does.

## How to turn things off

| If you don't want this | Do this |
| --- | --- |
| The assistant | Settings → Assistant, turn off **Use the assistant**. To delete your key, tap **Remove key** under **Provider and key** |
| A kind of private data at your provider | Settings → Assistant → **Privacy** |
| The assistant in one app | Settings → Apps → the app, turn off **May use this app** |
| What it remembers | Settings → Assistant → **Memory** → **Forget everything** |
| Web search | Settings → Assistant → **Search** → **Off** |
| Notifications | Settings → Apps, turn off **Show notifications** |
| A car | Settings → Car → the car → **Forget this car** |
| The helper | Settings → Setup → App windows → **Turn off** |
| A permission | Android's App info for Autobahn |
| Everything | Uninstall Autobahn. That deletes all it stored |

Turning something off doesn't delete what a provider already has.

---

# The details

## Permissions

There's no permission for background location, storage, the camera, the call log or reading text messages.

| Permission | What it's for |
| --- | --- |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_NETWORK_STATE` | The assistant's requests, and the car's Wi-Fi |
| `RECORD_AUDIO` | Talking to the assistant and dictating replies. In the car, the car's microphone is used |
| `READ_CONTACTS` | Finding the person you name. Read for that request and not kept |
| `CALL_PHONE`, `ANSWER_PHONE_CALLS`, `SEND_SMS` | Calls and text messages you ask for. Never an emergency call |
| `READ_CALENDAR`, `WRITE_CALENDAR` | Events and reminders. Autobahn never invites anyone |
| `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION` | The weather, and the exact one only for saving the place you're at |
| `BLUETOOTH_CONNECT`, `NEARBY_WIFI_DEVICES`, `ACCESS_LOCAL_NETWORK` | Connecting to a car wirelessly |
| `FOREGROUND_SERVICE`, with `_CONNECTED_DEVICE` and `_LOCATION`, `WAKE_LOCK` | Keeping a car session running, and looking up where you are in the car while the phone is locked |
| `POST_NOTIFICATIONS` | The notification that lets you stop the car display |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Opening Android's question about battery use from Setup |
| `com.android.alarm.permission.SET_ALARM` | Handing a timer or alarm to your clock app |
| `moe.shizuku.manager.permission.API_V23` | Starting the helper through Shizuku |
| `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Added by AndroidX, to keep other apps out |

Notification access, media access and the accessibility service are switches in Android's settings. Their services are
disabled until you open that switch from Autobahn, or turn on the assistant.

## What other apps can reach

These parts of the release can be started from outside. [The release check](RELEASE.md#what-the-script-checks) fails
if there's another one.

| Part | Who can use it |
| --- | --- |
| The app itself, also as the home app if you turn that on | Anyone |
| The USB entry for cars | Android starts it when you plug in a car. It only acts on a device that Android lists |
| The accessibility service and the media listener | Only Android |
| The helper's entry (`CompanionProvider`) | Needs `INJECT_EVENTS`. Android's shell user has that, and installed apps can't get it |
| Shizuku's entry (`ShizukuProvider`) | Needs `INTERACT_ACROSS_USERS_FULL`, which installed apps can't get either |
| AndroidX's profile installer | Needs `DUMP`, for Android's own tools |

Shizuku's library also looks once for Sui, a version for rooted phones, each time Autobahn starts. If Shizuku runs as
root, Autobahn doesn't use it.

## What's stored

All of it is private to Autobahn. If a file can't be read, it's set aside and not deleted.

| What | Where |
| --- | --- |
| Windows, sets and up to 20 steps of Undo, for the phone and each car | `files/screens/` |
| Saved places | `files/places/places.json` |
| The car names and photos you choose | `no_backup/car-profiles/` |
| Your certificate and its key, encrypted | `no_backup/car-identity/` |
| Keys for AI and search services, encrypted | `no_backup/assistant/` |
| What the assistant remembers, what you call people, how often you wrote to or called them with it, and ways through apps that worked | `no_backup/assistant/` |
| Recordings, if you turned them on | `no_backup/assistant-journal/` |
| Automations, and when they ran | `no_backup/automations/` |
| How each car reports its gear | `no_backup/vehicle/` |
| The last 50 connections to a car, without names or addresses | `no_backup/car-history/` |
| The last 20 crashes, with code lines and no messages | `no_backup/health/` |
| Settings, your answers for each car, the last eight wireless cars with their Bluetooth address, picture corrections, and the apps you chose for maps and music | Android's shared preferences |

A way through an app is a list of steps such as "play … season … in …". Only words from a fixed list can be in it,
never yours. Conversations and messages aren't stored unless you record them. Pictures of apps never are, and neither
is your position, apart from a place you save.

## Keys and certificates

Autobahn doesn't contain or download a certificate for cars. You import one that you may use, or create one on the
phone. The one you create has a fixed name that says nothing about you, and its key can't be taken out of the app.

The certificate and every API key are encrypted with AES-256-GCM. Each has its own key in Android Keystore that can't
be exported. They can be used while the phone is locked, because a car session has to start then. So code running
inside Autobahn could use them.

When you remove the certificate, Autobahn overwrites and deletes its file, deletes the key, and checks that both are
gone. If it can't confirm that, it tells you and stops using what's left. Only if it couldn't change either of them can
a restart bring the certificate back.

An API key goes only to the address you entered it for, over HTTPS. Settings show at most its last four characters. If
you remove a key, Autobahn checks that it's gone and tells you if it couldn't. The address isn't encrypted, so don't
put a key into it. While you type the password of a certificate file, parts of it can stay in memory until Android
clears it.

Keys are encrypted without tying each one to its file name. Somebody who can already write Autobahn's private files
could swap two of them. We want to close that gap.

## The helper, more exactly

At its start, the helper notes the user ID and signature of the installed Autobahn. It refuses to start from an older
APK, and every second it checks that the app is still the same. It refuses and logs every call from another user ID.

It opens only an app's launcher entry, or an exported activity that needs no permission Autobahn lacks. It can hand
that app a map link or up to 200 characters to search for. It presses Tab, the arrows, Enter, Back, and Ctrl+L for a
browser's address bar, and no other keys. The list of refused system screens is made on your phone when it starts.
Autobahn can't change it.

Windows need public displays, because the keyboard won't open on private ones. That's why other apps can reach them
for a moment. To notice an app that protects its screen, Autobahn looks at 32 × 32 pixels of its own window every 3
seconds and keeps none of it. The helper's log names apps, and never their screens, links or searches. [The code's
README](../windows/README.md) has more.

## The car isn't verified

Your phone shows the car its certificate, but it accepts whatever certificate the car shows
(`PeerCertificatePolicy.ACCEPT_ANY`). Trust what a car reports as much as you trust the cable or the wireless device
you chose. Everything it sends is treated as hostile and [limited in
size](../link/README.md#what-an-untrusted-peer-can-make-the-session-hold). Only tests and the simulated car have put
that to the test.

To recognize a car that you've allowed, Autobahn compares the key its head unit proves to have, its make, model, year
and head unit, and its Bluetooth address. Over wireless, the paired device counts too. Everything has to match. It
stores a number computed from these, and not the certificate or the address. A car without a certificate needs an
unlock for every connection.

Names and addresses are easy to fake. The key isn't, but a maker may have put the same one into many cars, and we
can't see that. Don't allow a receiver that runs published software, because its key may be public. If the helper
isn't running, Autobahn doesn't notice Lockdown, and an allowed car keeps the assistant and messages.

For wireless, the car sends its Wi-Fi password over Bluetooth. Autobahn uses it for that connection and doesn't save
it. Newer cars want to know which phone is calling, so Autobahn sends a random number that it made up once. Every car
you connect to wirelessly gets the same one. Your phone's own serial number stays private. **Pair a new car** makes your phone visible as `Autobahn Wireless` to nearby Bluetooth devices for up to two
minutes.

## What's in a problem report

**Report a problem**, in Settings → About and on the page that starts App windows, makes a text that you can read,
change and share. Nothing is sent by itself. It names your phone, the Android and Autobahn versions, the make, model,
year and head unit of your cars, the last connections, and recent crashes. If App windows didn't start, it also says
at which step.

For each connection that failed, it has the first and last day of your certificate, how often you touched the car's
screen, whether the car opened its microphone, and the sizes and times of messages. If another app may have taken the
cable, it names the apps that could have.

It has no names, messages, places, addresses, keys, or IDs of a car. What you add yourself is up to you.

## Found a problem?

Please [report it privately](../SECURITY.md).
