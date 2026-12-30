<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Changelog

What changed in each version, for the people who install it. Versions are explained in
[CONTRIBUTING.md](CONTRIBUTING.md#versions).

## Unreleased

Nothing has been released yet. The first version will be 0.1.0.

- After an update of Autobahn, the assistant can use your apps right away again. Before, Android sometimes left its accessibility service on without
  connecting it, and the assistant said that you had to turn it on. If Autobahn can't mend it, it says to turn it off and on again.
- An app that asks for a permission you refused long ago, each time it starts, no longer counts as one that didn't appear.
- A new look and a new way around, the same in the car, on a tablet and on a phone. Your apps fill the screen. Beside them is one narrow
  edge with the time, the next turn, what's playing, the last set, Talk and Apps.
- **Sets.** Windows that stand together stay together. Go back and forth with one press, swipe along the edge, or see them all in Apps.
  Hold an app and drag it into any set.
- **Answers come sooner.** The assistant starts on your request while it still listens for more, and Talk shows at once that it got it. If you go on or correct yourself, it starts over.
- **Pull things out.** A message, the next turn or a song comes out of the edge as a window.
- **Lines.** Drag or throw the line between two windows, catch it and turn it round, or press it to see every size there is.
- **Undo** is on the edge for a few seconds after you open, close or move something.
- The time opens your notifications, with Exit for the car display below them. An app's icon shows there when it has something new.
- Pressing Reply on a message, or holding it for its options, no longer closes Autobahn.
- A phone call shows on the edge for as long as it lasts.
- **Timers.** "Timer for ten minutes." "Another one for the pasta, eight minutes." "How long left?" They count down on their card and ring on time,
  in the car or on your phone, also with the screen off. Stop one by voice, touch or knob, or give it two more minutes, and its card goes along. So does the card of your reminders.
- **Reminders.** "Remind me at five to call Sam." "Remind me to buy milk when I park." "Every weekday at eight." Answer with "done" or "later, in ten
  minutes". What your phone slept through while it was off, it tells you once afterwards.
- **Lists and notes.** "Add milk and eggs to the shopping list." "What's on it?" "Cross off milk." "Note: the garage code is under the mat." What you clear
  comes back with "undo".
- "Wake me at seven" sets an alarm in your phone's clock app, and says so if it can't.
- All of that works without a network in plain English. Settings, **Timers and lists** shows everything, removes it and shares a list as text.
- **Your calendar.** "What's next?" "What do I have on Friday?" "When is my dentist appointment?" "Am I free at three?" "Add lunch with Sam on Friday at noon,"
  then "move it to one" or "cancel it". It covers every calendar your phone shows. Autobahn asks before it changes anything, checks that the change is in your calendar
  before it says so, and can undo an event it just added. If others are invited, it always asks and says that they may be told. An event it adds has no reminder of its own.
- "Take me to my next meeting" goes to the event's place. If that isn't clearly an address, Autobahn tells you what it says and asks. For an online meeting
  it says that there is nowhere to drive. "Take me to my next meeting and get gas on the way" is one trip.
- **The phone by voice.** "Louder", "volume to half", "mute", "do not disturb", "flashlight" and, on the phone, "brighter". If Android or your car doesn't go along, Autobahn says so.
  It can't switch Bluetooth, Wi-Fi or the hotspot, because Android doesn't let apps.
- **Autobahn by voice.** "Mute Slack." "Show Slack's messages again." "Only calls for this drive." "Why did the car disconnect?" "Is my phone too warm?" "Bigger text."
  "Use miles." "Keep the screen on." "Exit" closes the car display after a question. On the phone, "open the layout settings" opens that page.
- Who sees, hears or may do something is still set by hand on your phone. The assistant tells you where.
- **Automations by voice** can do several things in one, can be changed ("make it 7:45"), and can be for one time only. They are on at once, and "undo" takes one back. **Only once** is in the editor too, under **How often**.
- "Play Chlorine in Tunes" finds the song and plays it in one step. If more than one thing could be meant, the assistant shows you which there are.
  It says that a song plays only when the app shows it, and tells you if the app plays something else.
- The assistant sends its AI service about half as much with each request, which makes it cheaper and leaves room for more abilities.
- **Messages by voice.** "Read my messages." "Anything new from Anna?" "Reply that I'm ten minutes late." "Text Anna that I'm outside." Works with any app that shows its messages as notifications, and also
  while your phone is locked in the car. You see and hear who gets it and the whole text first, and can change it.
- **Calls by voice.** "Call Mom." "Answer." "Hang up." "Call back who I missed." If two people have the name, Autobahn asks which one. Tell it once who Mom is. It doesn't call emergency numbers: it says so at once, and
  opens your dialer if you can see your phone.
- Turned off the question before sending or calling? Then Autobahn tells you who and what first, and gives you a few seconds to tap Cancel, or to press Talk and say "stop".
- **Apps by voice are much quicker.** "Open Reelhouse and play season 2, episode 2 of Skylark" is one go now: the assistant plans the whole way, and Autobahn goes it as fast as the app
  shows its pages. It starts from the page that is open, makes a window that is too small bigger, checks what really plays, and says so in one sentence.
- It doesn't go in circles in an app any more. If it gets no further, it stops soon and says how far it got.
- Using an app you name needs no question any more. Apps that hold money or passwords still ask the first time. Reading an app's screen is part of using it; **Apps**, in Settings, Assistant, has a switch for each app.
- Inside an app only what matters asks: sending, calling, buying, deleting, and changes to an account. In chats, shops, ride and money apps it also asks about buttons it doesn't know. It never presses anything twice that could order or send,
  and calls a message sent only once it sees it in the chat.
- **Games by voice.** "Open the season pass in Prism Run." The assistant can now use apps that draw their own buttons. For that, a picture of the app's window goes to your AI service,
  if **Share its screen with your provider** is on for that app. Not every AI model takes pictures. This has been tried with a drawn game only so far.
- "Open NASA's website in Chrome" opens it, in the browser you name, also when the page has scrolled the address bar away.
- "Play" by voice in a video app gets past an advertisement, suggestions and results that do nothing. "Search" no longer presses the button for voice search.
- Right after an update of Autobahn the assistant sees the apps in its windows again. If an app is asking you for a permission, it says so instead of waiting.
- The assistant no longer talks about parking when no car is connected.
- The assistant can now press buttons in apps made for televisions and in others that don't say that a button can be pressed, and search in them.
  It no longer stops with "you touched the app" when a browser changes its own address bar.
- When the assistant sends something inside an app, the question now shows whose chat it is and the text. If it can't see whose chat it is, it always asks.
- Messages, a ringing phone and a running route that were there before Autobahn started now show too.
- **Answer without pressing Talk again.** After the assistant has asked you something aloud, such as "Which one?" or "Yes or no?", the microphone opens once for your answer, with the usual
  sound. Say "never mind", or nothing, to leave it. Turn it off with **Listen after a question** in Settings, Assistant, Voice.
- **Ask about games, news and articles.** "Did the Gulls win?", "What's new with the tram?", "Sum up the second one", "Read me that page". The assistant looks for recent
  pages, reads them, names its source and says how old it is. The score, the article or the pages it used come up as a card. A score appears only if
  a page really says so. An article begins with its text, without its title again or a wiki's notices.
- **Search the web with the key you already have,** if it is from Anthropic or OpenRouter. One button sets it up and tests it, with the price beside it. For other services
  there is Tavily, free for 1,000 searches a month.
- On the phone, **Open** shows a page in a browser window. In the car the assistant reads it out, sums it up or shows its text.
- **Ready for the car.** One page in Settings, Assistant shows what Android still has to allow, what's missing first, with a button for each. Music, your route and messages share one, and you uncheck what you don't want. The assistant's setup and the car
  setup offer it at the end. In the car Autobahn no longer asks for the microphone on your phone. It tells you once where you can allow it later.
- **Nothing you press in the car opens on your phone any more.** An app that can't be shown in the car says so in its window, with Close, and Try again where that can help. A notification
  that can't be opened there stays in the list for later.
- **Your route.** "What's my next turn?", "When do we arrive?", "How far is it?" work at once, also without a network. "Stop at the pharmacy first" and "avoid tolls" send Google Maps the whole route again,
  and Autobahn tells you all of it. "Stop navigation" ends the route where the map app lets it. "Use Waze for routes" chooses your map app. In the car a route now always opens on the car display. "Undo that"
  brings back the route from before, if Autobahn started it, or ends the new one where the map app lets it. Not yet tried with real map apps.
- **Your places by voice.** "Home is 12 Example Street", "save this place as Work", "rename it", "forget that place", "what places have I saved?", "clear my recent places". Nothing you saved is replaced or forgotten without a question.
- **Weather.** "Will it rain in Columbus tonight?", "Do I need a jacket?", "Will it rain at my dentist appointment?", "Any warnings?" For now, today by the hour and a week, by Open-Meteo, without a key. Warnings are for the US only.
- **Places near you, without any setup.** "Find a gas station near me", "a pharmacy that's open", "coffee on the way", "the nearest Target", "a Mexican restaurant". You hear how far the first ones are and in which direction, and
  "take me to the first one" starts the route. The places come from OpenStreetMap. Opening hours are there only where people have added them, and Autobahn says when it doesn't know. Google Places with a key of your own is still there.
  If you had never chosen a places service, this one is on now. Settings, Assistant, Search turns it off. It needs your approximate location, which you can allow under Ready for the car.
- **"Where did I park?"** Turn on **Remember where I parked** in Settings, Car display. Only the last spot is kept, only on your phone.
- In the car, No, Change and Send are always in sight, also under a long message. On a phone held upright, Talk shows whole answers instead of three lines.
- With the knob, every button of the assistant has a ring, and what is lit can be read. The buttons for a timer, a reminder, a call and in **Ready for the car** look like buttons.
- **You choose which private data your AI service gets.** Settings, Assistant, Privacy has a switch for each kind and names the service. Turn one off, and
  Autobahn tells and shows you the answer itself. "Take me to the second one" still works. Today that is places and your route, where you are, and what plays.
- **Record what happens.** If the assistant gets something wrong, turn this on in Settings, Assistant, Privacy and try again. Autobahn then writes down each step on your phone, and you can share or delete it there. It is
  off by default, because it keeps what you say and see. It never keeps sound, your keys or a page to pay on.
- **Assistant settings are shorter, and each thing has one place:** Ready for the car has what Android allows, Privacy what goes where and the recordings, Apps what the assistant may do in which app. **When to ask** starts with
  three choices and shows the single ones only if you open them. The pages Private data, App permissions, Media access, Assisted control and Record what happens went into these. Ask for one by its old name, and the right page opens.
- Login codes in messages and on app screens are taken out before anything goes to your AI service.
- **What can I say?** Talk's empty page shows a few things to say that fit the moment, such as "How long until we arrive?" while a route runs. Press one or say it. On the phone, **What can I say?** has everything the assistant can do, by topic,
  with what isn't set up yet dimmed and one press away. "What can you do?" works too, also in the car. The first time you use Talk, the examples come up by themselves.
- Setting up the assistant explains itself: what a key is, how to get one from the provider you chose and what that takes. Then you can ask your first question right there.
- Setting up the assistant no longer picks a provider for you. Under each it says in one line what it costs and what happens to your data. If your key is for
  Google's Gemini, it says what Google does with it on its free tier.
- On a phone on its side, Talk keeps the room for the answer: the text field is a button beside the microphone. Lines such as "2 web results." are gone where you see the results.
- Ask for something that is off, such as web search, and the assistant tells you in your language where to turn it on.
- "Pause" with an app's name reaches more players, and the assistant says so if the music plays on.
- "Remember that as…" works after Talk has closed by itself.
- A route you ask for in the car stays in the car. If no map is open there, one opens. It went to the phone.
- "Take me to…" a well-known place starts the route without asking first. It asked, because the assistant had added a street address to what you said.
- If the assistant asks you something and your answer isn't recognized, it says so and asks again. It stayed silent, which some phones caused with a plain "no".
- "Keep playing my music" plays on without asking whether it may.
- A request that worked in the end no longer says "Partly done" because of a first look at an app that wasn't open yet.
- Talk in the car was reworked, because it could end without your words. You can pause for a second in the middle of a request. If your phone's
  own recognizer lacks your language, its speech service takes over. Needs Android 13. Not yet tried in a car.
- Talk never listens without an end. If it took too long, it says so, and nothing is done.
- In the car, a reply starts after its first sentence is ready, not after all of it.
- While the assistant works on something you said, you hear a quiet sound, and after a while a short word. Turn it off with **Talk sounds** in
  Settings, Assistant, Voice.
- Talk shows your words while you speak, on the phone and in the car.
- Talk listens for the names of your open apps, saved layouts and places. If it isn't sure what it heard, it takes the guess that is one of
  them. Only a recognizer on your phone gets that list.
- Choose the language you speak in Settings, Assistant, Voice, if it isn't your phone's.
- Interrupt a reply, and the assistant knows how far you heard it. "Go on" goes on from there.
- **Allow a car while your phone is locked,** as with CarPlay. Autobahn asks once for each car. After a yes, the dashboard, the assistant, messages and calls work there as soon
  as you connect, without unlocking. Anyone in the car can use them, too. A new car shows nothing until you unlock your phone once. Each car has its switch in
  Settings, Car display, and one to unlock your phone each time you connect.
- **Apps stay open there only if you turn that on,** with one more switch on the same page (Android 15 or later). It's off at first because it can jam Android's lock screen: you see two
  clocks and can't swipe up to enter your PIN. That became rare in our tests, but we couldn't rule it out. If it happens, restart your phone.
- Android's own interface no longer crashes now and then when a car is unplugged while the phone is locked, and windows in the car no longer
  stay black when the phone goes dark soon after you unlocked it.
- "Take me home" opens a map in the car by itself then, if none is open. No route starts unseen on a locked phone any more.
- With the phone locked, the assistant answers at once and says what to do: it places the window and tells you to unlock your phone to see the
  app. It starts no route and uses no app until then, and says that too.
- The assistant's token counts in Settings include what Gemini uses to think.
- Without a network, simple commands such as "open Maps" run at once.
- On a phone with many apps, the assistant sends its AI service at most 40 of them at a time. It still finds any app by name.
- The assistant no longer offers range, battery level or ignition, which Autobahn can't read from cars yet.
- Saved layouts open as a set, in Settings.
- App windows starts by itself when you open Autobahn, once you've turned it on and while Shizuku is running. Turn off still means off. Its
  page is one step and one button, with the rest under **What is this?**
- Settings, Notifications starts with its switches. How it all works is one step away.
- Setting up a car leads with importing a certificate, and says before you make one that production cars will probably refuse it.
- Touch two apps at the same time, and both get it.
- After you move a line, apps are ready to use in about a third of a second.
- Windows no longer flash black when you come back to the dashboard, open a saved layout, wake or unlock the phone, or disconnect the car.
  Each shows its app's last picture, or its icon, until the app itself is there.
- Android's Back goes to the app you touched last in the set on screen. When it leaves Autobahn, your apps keep running.
- An app that asks for permission before it starts says so in its window right away, with a button on the phone to answer it there.
- The assistant suggests current models from Anthropic, OpenAI, Google and OpenRouter. If the one you saved shuts down, Settings, Assistant
  says so and offers another with one press. It never switches by itself.
- Gone: the rail and its pinned apps, Control Center, Overview, edit mode, temporary windows, notification banners and background pictures.
  A new installation starts empty.
- Gone too: Autobahn's own widgets (Navigation, Trip, Vehicle, Tire pressure, Clock, Media and Counter). Every window is an app now. Where a
  layout had one, the apps beside it fill its room. A layout that had nothing else is gone.
- Gone too: Gemini Live and the experimental duplex Talk. Talk has one way to listen now: your phone's speech recognition, in the car and out of it, with
  the AI service you chose. If you used one of the two, Settings says so once. Their keys are deleted from your phone, whether you used them or not; your provider's key stays.
- Gone too: the "Where to?" page. Your saved places are still there. Ask Talk to go to one, to correct it or to forget it, or let an automation go there. You can also
  save one by sharing it from your map app. A route opens in the map window you have open, else in the map app that is already guiding, else in the one you chose by asking Talk, else in Android's default app.
- **Sets by voice.** "Make a new set with Maps and Spotify", "go back to the last set", "the one with the calendar", "close this set", "what do
  I have open?" Closing an app works wherever it is open.
- Ask for an app, and it gets a window you can use it in. If there's too little room beside the others, it gets a set of its own and they stay as they are. If it's
  open in a small window, it takes the large one's place. If it's open in another set, you go there. "Beside Maps" and "on the right" do just that. The answer
  says what happened, and the edge offers Undo.
- "Bigger" and "smaller" now make a difference you can see. If a window can't get any bigger beside the others, the assistant says so.
- The assistant no longer says that nothing moved when it did.
- "Bigger" and "smaller" go to the places where a line rests. New: "make them even", "as big as it goes", "put Maps away", "bring it back".
- "Go back in Spotify" and "try again" work by voice without Android's accessibility service.
- "Last set", "next set", "new set with Maps", "put Maps away", "bring it back" and "make them even" are done on the phone, also without a
  network.
- Asked to close one app, the assistant closes only that one, also if it heard the words wrong.
- "Undo that" after going to another set goes straight back. Before, an older change could flash up on the way.
- The assistant no longer pins apps, since nothing shows a pin. An app you had pinned is sorted like the others in Apps.
- Saving a layout by voice under a name you already use now asks before it replaces the old one. A new name saves at once.
- "Close everything" and "start over" work by voice. "Undo that" brings all of it back.
- **The assistant asks only about what does harm:** before it sends, calls, deletes, replaces or forgets something, changes your calendar, closes the car display, spends money, or uses an app for the first time.
  Everything else just happens, also while your phone is locked, and it says what it did: routes, music, automations, remembering, steps inside apps. "Undo that" now also takes back a new or changed automation or something it
  remembered. If it has read a web page, a message or an app's screen, it still asks about things you didn't ask for. Under **When to ask,** in Settings, Assistant, you can have it ask about everything or
  nothing, or choose for each kind of action. What you chose there before stays.
- Allow the apps the assistant may use before you drive, in Settings, Assistant, **Apps**. Then it doesn't ask about them on the way.
- A new route by voice takes the place of the one you're on, and the assistant says so. It asked before.
- A question from the assistant no longer gets lost when you close Talk, turn the phone or switch apps. It waits up to a minute and is there
  again when you open Talk, on the phone or in the car. If nobody answers, or the phone is locked or the car disconnects first, Talk says
  that nothing was done. Two questions at once are asked one after the other.
- Talk's results say where they come from and when that was, in the car too. Names and buttons are no longer cut off with large text.
- With the knob, you can read long answers in Talk to the end.
- The assistant asks before it forgets something you had it remember, and says when something new would replace it. It also asks before it
  types over text you have already written in an app.
- If one part of what you ask is refused or turned off, the assistant still tells you the rest. "What's on my screen, and search the web
  for…" without web search answers the first and says that search isn't set up.
- After reading a web page or an app's screen, the assistant asks before a search repeats something private from an app or from what it
  remembers about you. It doesn't ask if you said the words or asked it to look that up. **When to ask** has a switch for it.
- What you have the assistant remember, such as "always use metric", now counts as your wish. It was sent as text to ignore.
- A yes to deleting an automation deletes the one named in the question, even if your automations changed in the meantime.
- When an app doesn't appear in its window, telling the assistant to try again now starts it again, on the phone and in the car.
