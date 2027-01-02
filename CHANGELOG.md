<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Changelog

What's in each version, for the people who install it. The [README](README.md) tells you how to get started.

## Unreleased

- **Apps → Open** returns to an app’s set. Tap **+** beside it to add it to this one. You can reopen an
  app left in the background after the last window closes. Closing a shared app shows which sets
  will change. Undo works after a resize and stays available if you look at another set after a close.
- Apps and Open have more room on narrow screens. The picker stops accepting taps as it slides away.
  Use Enter to navigate a window from a phone keyboard and Esc to return to the dashboard.
- Hold the player to choose between active players. Pause cancels a delayed Play. Hold a turn for
  larger directions. The arrow follows the first instruction when the map gives two at once.
- A new car only inherits visible windows that fit. You can exit from the lock screen. Playback
  controls and app audio wait for the car to be allowed. Setup distinguishes a saved certificate
  from a successful connection.
- An interrupted reply stops listening. Talk checks the conversation and the full message, and
  waits for approval if it can’t finish a spoken warning. Switching displays clears the conversation.
- **After updating**, choose app control and screen sharing again. An older version could enable
  both when you asked for music. You can review privacy choices and delete recordings without a key.
- Editing a paused automation leaves it paused. If an old route action only saved a name, pick its
  destination again. A missing place can no longer turn into a map search.

- Apps open from the icon you pressed. Autobahn asks Android to skip the second slide inside the window.
- A paused app can finish its opening animation behind its preview when you return. Switching between
  a narrow and a wide window reuses a preview of the right size when one is available.
- **Last set** goes straight to the set you left. Reversing a swipe or cancelling a drag no longer
  lets a late picture move the dashboard again.
- Closing notifications keeps your place in the list until the panel is gone. Going back from
  Settings no longer makes the old panel slide away again.
- While holding an app over a set, close the set view to zoom in. Keep dragging to choose its
  place. Let go to save, or press Back again to cancel.
- When the same app has a different size in the next set, its preview stays in place while it redraws.
  This avoids a flash of the app icon when a picture is available.

## 0.1.0-rc3 (2027-01-02)

### Windows and sets

- Drag an app between two set previews or past the last one to start a set there. You can also tap
  **New set**, choose a **+** between previews and pick an app. A single app fills its preview.
- Taps, voice requests, notifications and pulls from the edge open windows the same way. If there's
  no room, the app gets its own set. Switch sets and come back to the same windows.
- Push a window away to remove it from the set. It stays under **Apps → Open**. Put the same apps
  together again and Autobahn remembers the split.
- Tap **×** on a preview to close an app. Drag a preview into Apps to remove a set or close the last
  window. The drop target tells you which will happen. You can undo either action.
- Closing the last window takes you to the same place as closing the set.
- Choose which apps pause under **Settings → Apps → Pause when hidden**. Only games pause by default.
  For an exception, pick an app and open **When hidden**. Choose **Use default** to follow its category again.
- Pin apps in Settings → Apps. The rest stay in alphabetical order.
- Choose the left, right or bottom edge in Settings → Display. A connected car has its own choice.
- Tap a divider again to finish arranging. In a grid of four windows, the other dividers stay centred
  as you drag one across or up and down.
- Windows can open in place without sliding across their neighbours. Windows that keep their size
  let go of the old picture sooner.

### Music, directions and messages

- Pull the player out of the edge even with no apps open. A background player can show cover art
  from its media notification.
- Asking for a route brings a hidden map back into view. The edge shows an arrow for turns it
  recognises, with the distance and unit together.
- The player and next turn stay on the edge. Undo has its own spot. The clock always opens notifications.
- Muting an app's messages leaves calls and directions alone. Older mute choices stay in effect.
- Talk waits longer before speaking up during an app command. You can interrupt it as soon as it starts talking.

### On your phone and in the car

- Once you've allowed Autobahn in Shizuku, App windows starts automatically when either display needs it.
  **Turn off** still keeps it off.
- After setup, the phone opens on the companion. Tap **Open on this phone** for your dashboard.
  To get back, tap the grid and choose the car button. **Start in dashboard** in Settings → Display skips this step.
- See the last car's layout on your phone or choose a name and photo for it. When you switch to the phone
  during a car session, Autobahn asks before it disconnects.
- On some Samsung tablets, games could stay at 60 Hz after you left Autobahn. The helper now asks
  Android to lift that limit when it turns off a display.
- You can import a certificate file that has no password. Leave the password empty.
- Wireless setup now answers cars that ask which phone is calling, including the 2026 Honda Accord.
  If your car asks about your phone, say yes.
- Your apps can play through the car connection by cable or wirelessly. Autobahn turns off Bluetooth
  music for that car while you're connected and restores it afterwards. Music plays quietly while you
  talk to the assistant. Sound catches up with the picture after a hiccup.
- If your car has a display for it, you can see the song, your next turn and who's calling there.
  Back shows which app it goes to.
- There's a surprise under Units in Settings → Display.

## 0.1.0-rc2 (2027-01-01)

- Autobahn has its own look now. The letters come from road signs, the green is the one from the logo, and each screen
  has one clear button for what comes next.
- A road line shows how things are going: from your phone to your car while it connects, through the steps of a setup,
  from what starts an automation to what it does, and word by word while you talk. When you call somebody, it runs from
  your phone to them.
- The first page takes you to App windows in three steps, and explains how to pair Shizuku. After a restart of the
  phone, it only shows what's left. If you use a computer, you can share the command with it.
- If App windows doesn't start, you see why, and you can report it from the same page.
- You can finish Setup without a car.
- When an app needs the whole screen, for example to ask for a permission, its window offers Open full screen. Come back,
  and the app is tried again by itself. You can also close it right there.
- Settings start with your car and say what each page is set to. Setup shows how much is done.
- In Display you see what you choose: a small picture of each theme, text size and button position.
- Tap the line between two windows, and you can move them around: take one and drop it on any side of another, or on the
  edge to put it away. The page with all the sizes is gone. Drag the line for those.
- An app you put away stays in its set now, and the line at the edge brings back the one from this set, where it was.
- You can take an app out of any set: tap Apps, then the cross on its window.
- With one app open, a dashed place under Apps shows where the next one goes.
- The keyboard no longer starts over when you tap around in an app on a Samsung tablet with Android 17.
- You can ask for more at once. "Open 15 apps" used to stop at 11.
- Answers are shorter. What worked isn't listed again below them, and notes meant for the AI don't show up anymore.
- Notifications and the assistant only take the room they need now. They open as a small card beside the button you
  pressed, and your windows stay in sight around it.
- Each notification is one short row, with Hear it, Reply and a cross to dismiss it as icons at its end. On a narrow
  phone, press and hold the row for Hear it.
- The assistant's text field has no second microphone anymore. The one on the edge is right beside it.
- Back from "Report a problem" takes you to the page you came from.
- After you open an app with the car's knob, the next turn moves on from there. It used to get stuck.
- When a car connection fails, the line on the Car page stays green up to the step that stopped it. It says what worked
  and what to do next, also when the car just hangs up or its screen stays black.
- Report a problem has the details of every failed connection now. Autobahn remembers the last 50.
- When an automation runs, a line tells you why and what it did: "You parked. Opened Music." You can undo it right there,
  and if something didn't work, it says so.
- An automation has one Save now, and that turns it on. Its switch is in the list. If it needs access to your music, you
  can allow that right where it says so.
- When your phone runs out of memory, Autobahn closes the apps you can't see and keeps the ones you can. A phone with
  3 GB never runs hidden ones, except for what guides you or plays. They load again when you go back to them.

### Fixed in your windows

- No more black around an app while its window gets smaller or you turn the phone. You see its last picture or its icon.
- An app no longer starts over when the phone was asleep for just a moment, or when it's slow to take a new size.
- In a small window, the buttons under "Couldn't start this app" stay in sight.
- An app that was still starting no longer opens over Autobahn after you went to another set.
- With the buttons on the right, your apps no longer lie over your sets.
- When Android interrupts you while you drag something, everything stays where it was.
- Two windows of different sizes trade places again when you press one handle after the other.
- The notifications make way when you open an app, your sets or Apps from the edge.
- Apps has room for everything in split screen, works in languages that run from right to left, and shows each window's
  outline in high contrast. It no longer lists the few apps that Android won't let Autobahn open.
- You can close a message that offers Undo.
- On an upright phone, panels stay in place when you use a keyboard or a knob. Part of them used to slide out of view.
- In large text, the distance to your next turn is no longer cut off.

### Fixed in the assistant

- If your AI key is refused, Talk stays where it is and leads you back to the setup. Setup only calls the assistant done
  once it has worked.
- If there's no credit on your AI account, Autobahn says so.
- When you say no, that counts for the whole request. It doesn't ask the same again.
- If something takes too long, it doesn't try again, because the first try may have worked. It tells you what was
  already changed.
- When two apps have the same name, each choice shows which one it is.
- Closing Talk right after you opened it can no longer leave the microphone on. Talk also no longer gets stuck when the
  phone's voice stops in the middle of a sentence, or when you answer a question by tapping or typing.
- When the assistant saves something for you, such as a place, an automation or what you told it to remember, a card shows
  what was really stored. Undo is right on it.
- While Talk waits for your answer, the edge shows a speech bubble with a question mark. Three dots mean it's working.
- When only part of what you asked for worked, Talk stays and says what's missing. It used to close.
- "Try again" asks the same again, so you don't have to say it twice. It isn't there when that could do something a
  second time.
- Talk stops listening when the sound from your car or phone breaks off. It once went on for half a minute.
- If you pause, change or delete an automation while it runs, or the car leaves, it stops after the step it's on.
- If you replace a route and the new one can't start, it says so.

### Fixed in your automations

- Automations from another version of Autobahn no longer make all of yours disappear. One that this version can't use
  keeps its place in the list, and the others go on.

### Fixed in the car

- Autobahn no longer turns away a car that asks for a newer version of the connection. It offers the one it knows.
- If your car says that your certificate has expired, Autobahn tells you so.
- You now hear answers in cars that pause their own sound but won't lower it.
- Interrupting an answer no longer risks ending the connection, and the next answer isn't cut off.
- If your car switches off its touch while you're holding something, that touch ends instead of getting stuck.
- When App windows stops, the car's screen says so and keeps Exit.
- After a reconnect, your phone no longer says it's waiting for the car while your apps are already on its display.
- If Autobahn can't confirm that your car certificate was removed, it no longer uses what's left of it.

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
