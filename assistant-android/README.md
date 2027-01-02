<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant-android`: the assistant on a phone

[`:assistant`](../assistant/README.md) knows how a conversation goes, but not what a microphone is. This module gives
it ears, a voice, a network, your contacts and calendar, and other apps to work with. It also has Talk and the
assistant's settings pages.

If you want to change *what* the assistant does, start in `:assistant`. This module never depends on `:app`, `:car` or
`:link`. What it needs from them comes in through `AssistantDeps`.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/assistant/android/):

- `AssistantRuntime.kt` builds the session and everything around it when the assistant is on, and takes it apart when
  it's off. `AssistantDeps` in the same file is the list of what the app passes in.
- `AssistantAndroid.kt` creates the real Android pieces. Tests put fakes in their place.
- `ui/TalkController.kt` is between the session and the screen. `TalkSurface.kt` draws it, `TalkCards.kt` draws the
  cards.
- `audio/` has the microphone, the recognizer and the voice, for the phone and for the car.
- `ports/` has one file per thing: apps, media, maps, people, calendar, weather, web.
- `control/AppControl.kt` works other apps through Android's accessibility service.
- `provider/` has the keys and the connection to the AI service.

While the assistant is off, as it is at first, nothing here listens or connects, unless you test your key.

You press Talk. `TalkController` asks the session's `Microphone` to open, and the audio port sends back the words it
hears. The session takes a turn with the provider and the tools. What comes out is shown by `TalkSurface` and read out
sentence by sentence.

## Setting it up

In **Settings → Assistant**, pick a service and paste its key. **Save, test and turn on** sends one small request with
a tool in it. That way a model that can't use tools fails right there. Only a good test, or a first answer, counts as set up
(`isSetUp`). `settings/ModelChoices.kt` has the models we
suggest. You can review sharing before the test. Talk stays off during a provider change and after
a failed test. You can still review privacy choices and delete recordings without a key.

Keys are encrypted with Android's Keystore (`provider/CredentialVault.kt`) and opened only for the moment of a
request. A key belongs to the address it was entered for, and it's removed if that changes. Plain `http` works only in
debug builds and only to the phone itself.

Whatever Android has to allow has a row on the **Setup** page, because in the car nobody can answer a permission
dialog. If your feature needs one, add a `CarNeed` in `settings/CarNeeds.kt`.

## Voice

On the phone we use Android's own speech recognition, on the device if it can, and Android's voice to answer. Only the
on-device recognizer is told which names to listen for, such as open apps and saved places, since another one might
send them to a server.

In the car the sound comes from the car's microphone and goes to the same recognizer through a pipe. We find out
ourselves when you've finished speaking (`SpeechDetector`). Its numbers haven't been tried in a real car. We never
fall back to the phone's microphone.

The microphone only opens while Talk is on screen, and every way of closing Talk releases it. Closing also stops
speech. A pending question can wait for you on the same display. Switching between phone and car
clears the conversation and its pending actions before showing Talk on the new display.

## Using other apps

`AssistedAppControl` reads the buttons and texts of an app and presses them. It does that only for apps the user has
allowed, and never while Android asks for a permission. A touch of yours in the same app ends it.

Some apps show a button but don't offer a click. In one of our windows we then tap it like a finger would. An app that
draws everything itself can be shared as a picture with separate permission. The person makes that tap.
Older grants didn’t record how they were obtained, so the first use after upgrading needs a fresh choice.

## Searching the web

The user picks one service in the settings, and we ask that one and no other.

By default that's the AI service, with the key that's there already. It works with Claude and OpenRouter. A small
model of theirs searches, and we throw away what it writes. We keep only the pages and their own words, so a score or
a number can be checked.

SearXNG is for people who run their own server. It has to allow JSON, which it doesn't by default:

```yaml
search:
  formats: [html, json]
```

Tavily needs a key of its own. Its terms let it keep the searches, and the settings page says so. They also forbid
publishing how well it does, so please don't write that here.

OpenAI's search isn't there because it returns the model's words and not those of the pages. It also wants links you
can press, and the car has none. Google's terms want its results shown unchanged, with its own suggestions. So with a
key from either, the assistant can't search until you pick one of the other two. Before you give a build to others,
check the prices and terms yourself.

To read a page, `HttpsPageFetcher` makes one plain request, without cookies and without running scripts. It only goes
to public addresses, and checks that again after connecting, so a page can't lead it into your home network.

## Ports supplied by the app, and the rest

Messages, calls, the player, saved places, the route and the phone's volume come from `:app`, through `AssistantDeps`.
That way the assistant does exactly what a tap does.

The rest is here. The calendar (`AndroidCalendar`) has only been tried on an emulator. Places are searched in the
user's own map app (`IntentNavigation`), so we don't know what it found. `MapLinks` knows which app takes which kind
of link. That's from their documentation, mostly untried. Weather is from Open-Meteo, which has a daily limit, so talk
to them before you publish an app with many users. Warnings are from the US National Weather Service. For other
countries the tool says that it has no source, and never that there are no warnings.

## Recordings

**Record what happens** writes a file per conversation, to find out why something went wrong. It's off by default. The
files have everything that was said and shown, except Autobahn's own keys, and stay on the phone until somebody shares
them. Stop recording and review a file before sharing. If even one byte changes, the review needs
to start again. The files go after 14 days or 100 MB. [tools/assistant_log.py](../tools/README.md#reading-a-recording) turns one into
a readable timeline.

## Test it

```sh
./gradlew :assistant-android:testDebugUnitTest
```

Real recognition needs a device, see [androidTest](src/androidTest/). To say a whole list of sentences to a debug
build without opening your mouth, use [tools/voice.py](../tools/README.md#requests-by-voice).

## Things that cost us hours

About speech:

- Each sentence gets a new `SpeechRecognizer`. Destroying it is the only sure way to let go of the microphone.
- `SpeechRecognizer` and `TextToSpeech` only work on the main thread. The session runs elsewhere, and `OwnerThread.kt`
  is the bridge.
- Keep the reading end of the pipe open until the recognizer is done. Closing it after `startListening` is too early.
- Ask for a *segmented* session when you supply the sound yourself. Without it, the recognizer on our tablet listened
  to everything and returned nothing. Don't push the sound in all at once either, or it drops what comes after a
  pause.
- During a call Android takes the sound from every other app. Talk can then still listen, for "hang up", but not
  speak.

About other apps:

- Never disable our accessibility service to fix it. Android then takes away the user's permission. An update can
  leave the service on but not connected, and the [companion](../windows/README.md) can connect it again.
- Android 13 and 14 don't notice when we enable that service, so `AssistedControlService.offer` gives them a nudge.
- Don't add `MATCH_DEFAULT_ONLY` when you list apps. It hides most of them.
- Some music players ignore `transportControls`, so play and pause go out as media keys first.
- A link to a map app replaces the whole route that's running. To add a stop you need the destination too.

About everything else:

- Call `AssistantRuntime` from any thread. But the `editorScope` you give it must be the one `:core`'s editor runs on.
- From Android 15, somebody who installed the APK from a file must first tap **Allow restricted settings** before
  Android lets them allow text messages. Accessibility has the same catch.
- A settings page that moves keeps its old name in `OwnPage.also`, or the assistant can't find it any more.
