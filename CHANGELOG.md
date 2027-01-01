<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Changelog

What's in each version, for the people who install it. The [README](README.md) tells you how to get started.

## Unreleased

- Autobahn has its own look now. The letters come from road signs, the green is the one from the logo, and each screen
  has one clear button for what comes next.
- A road line shows how things are going: from your phone to your car while it connects, through the steps of a setup,
  from what starts an automation to what it does, and word by word while you talk. When you call somebody, it runs from
  your phone to them.
- Settings start with your car and say what each page is set to. Setup shows how much is done.
- In Display you see what you choose: a small picture of each theme, text size and button position.
- Tap the line between two windows, and you can move them around: take one and drop it on any side of another, or on the
  edge to put it away. The page with all the sizes is gone. Drag the line for those.
- An app you put away stays in its set now, and the line at the edge brings back the one from this set, where it was.
- You can take an app out of any set: tap Apps, then the cross on its window.
- The keyboard no longer starts over when you tap around in an app on a Samsung tablet with Android 17.
- You can ask for more at once. "Open 15 apps" used to stop at 11.
- Answers are shorter. What worked isn't listed again below them, and notes meant for the AI don't show up anymore.
- Notifications and the assistant only take the room they need now. They open as a small card beside the button you
  pressed, and your windows stay in sight around it.
- Each notification is one short row, with Hear it and Reply as icons at its end.
- The assistant's text field has no second microphone anymore. The one on the edge is right beside it.
- Back from "Report a problem" takes you to the page you came from.
- After you open an app with the car's knob, the next turn moves on from there. It used to get stuck.
- When your phone runs out of memory, Autobahn closes the apps you can't see and keeps the ones you can. A phone with
  3 GB never runs hidden ones, except for what guides you or plays. They load again when you go back to them.
- If Autobahn can't confirm that your car certificate was removed, it no longer uses what's left of it.
- Interrupting a spoken answer in the car no longer risks ending the connection.
- If your car switches off its touch while you're holding something, that touch ends instead of getting stuck.
- After a reconnect, your phone no longer says it's waiting for the car while your apps are already on its display.
- When a window gets smaller, its app no longer shows with black above and below it for a moment.
- In a small window, the buttons under "Couldn't start this app" stay in sight.
- When you turn the phone, each app shows its last picture or its icon until it has its new size. No more black beside it.
- An app in a window doesn't start over anymore when the phone was asleep for just a moment.
- An app that's slow to take its new size gets another chance each time, and the phone's lock doesn't count against it.
- When App windows stops, the car's screen says so and keeps Exit.
- With the buttons on the right, your apps no longer lie over your sets.
- When Android interrupts you while you drag an app, a window or a line, everything stays where it was.
- If your phone's language runs from right to left, a press under Apps opens the app you see there.
- In high contrast you can see where each window of a set is, also without a picture of its app.
- In large text, the distance to your next turn is no longer cut off.
- The notifications make way when you open an app, your sets or Apps from the edge. They used to stay on top.
- A long message that's cut in the list now ends in "…".
- In split screen, Apps has room for its tabs, New set and your apps' names.
- If you replace a route and the new one can't start, Autobahn says so.
- Apps no longer lists the few apps that Android won't let Autobahn open.
- You can close a message that offers Undo, so it doesn't stay over what you want to press.
- After you pick an app for an automation, the page stays where you can see it. Beside the settings, the list shows the page you're on.
- If something the assistant does takes too long, it doesn't try the same again, because the first try may have worked.
- When you say no to something, the assistant takes that for the whole request and doesn't ask the same again.
- If a request takes too long and is stopped, you hear what was already changed.
- If the microphone fails while you answer a question and you tap Yes instead, you hear the answer again. And after you
  typed something instead of answering, the next thing you say is no longer lost.
- Talk no longer stays on "speaking" when the phone's voice stops in the middle of a sentence.
- When two apps have the same name and the assistant asks which one you mean, each choice shows its package name, and the
  one you tap opens.
- Closing Talk right after you opened it can no longer leave the microphone on. That could happen where the phone's own
  speech recognition lacks your language.
- A reply isn't cut off anymore when it follows right after one you stopped.
- If you pause, change or delete an automation while it runs, or the car leaves, it stops after the step it's on.
- In cars that won't lower their own sound for a spoken answer, the assistant asks them to pause it instead. Until now you
  heard nothing there.
- When a call or the car cuts off a spoken question, the microphone no longer opens for its answer.

## 0.1.0-rc1 (2026-12-31)

This is the first version you can download. It's pre-alpha: it has run on one tablet with a simulated car,
and nobody has tried it on a phone or in a real car. Expect things to break, and please [tell
us](https://github.com/quantumbagel/autobahn/issues/new/choose) when they do.

### What you can do

You can put your own apps side by side. Open your map next to your music and drag the line between them. Apps that
stand together are a set, and you can switch between sets with a tap or a swipe. The edge beside your windows shows
the time, your next turn and what's playing. If you change your mind, there's Undo.

The same apps work on your car's display, over a cable or wirelessly. You can touch the screen or use the car's knob.
Calls and messages come up there too, and you choose how much of a message passengers can read. Once you've allowed
your car, you can leave the phone locked and still use the assistant, messages and calls. You need a certificate that
the car accepts.

If you want an assistant, choose an AI provider, paste your key and press Talk. Then try "Put Music next to Maps",
"Take me home", "Read my messages", "What's next today?" or "Who won the game last night?" It can use your apps for
you too: "Open a series and play season 2, episode 2." It asks before it sends, calls, buys or deletes something, and
you decide which private data your provider gets.

Automations do things by themselves. They can open your music whenever you park, or a map when fuel is low, but only
after six.

If something goes wrong, Settings → About → **Report a problem** writes a report that you can read and change. It goes
nowhere until you share it.

### What you need

Android 13 or later, and [Shizuku](https://shizuku.rikka.app) or a computer to start App windows. Most AI providers
charge for the assistant.

### Known problems

- App windows stops when the phone restarts or Autobahn is updated, and you have to start it again.
- Your apps in the car stop when the phone locks. Autobahn keeps the phone's screen on and unlocked while the car
  shows it, so whoever holds the phone can use it. You can turn off **Keep the screen on** in Settings → Display.
- Inside other apps, the assistant doesn't ask before it presses a button it doesn't know.
- What you let your AI provider have goes there unchanged, including a login code in a message or a payment page in an
  app.
- Timers and alarms go to your clock app, and that usually doesn't work from the car. Reminders go into your calendar
  and work in both places.
- Opening a window can, very rarely, make Android's screen restart. Start App windows again afterwards.
- The assistant can't call emergency numbers. Dial them yourself.
- Without a network, only simple commands in English work.
- Official weather warnings cover the US only.
- There's no backup. Android can copy your sets and saved places to a new phone, and you set up the rest again.

Autobahn doesn't block apps, video or typing while you drive. Using it safely and legally is up to you.
