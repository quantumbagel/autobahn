<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Roadmap

What comes next, in order. There are no dates, and plans can change. What works today is in [STATUS.md](STATUS.md).

## 0.1.0: the first beta

Your own apps side by side on your phone, tablet and car display, and an assistant that works in them. No new features until it's out: it's getting smaller, faster and simpler, and it has to run in a real car.

## 0.2.0: easy to set up

**Set up on the phone alone.** Autobahn starts App windows itself: no computer and no second app to install. After a restart, one tap brings them back.

- **It knows your phone.** Some makers block this in a setting of their own. Setup names the setting and where it is.
- **Tell us whether it worked.** A short text you can read and change before you send it yourself. Autobahn never sends one on its own.

## 0.3.0: at home in the car

**The phone stays in your pocket.**

- **Apps keep running in the car while your phone is locked.** Android's lock screen can [get stuck](DECISIONS.md#4-locked-phones) that way, so it needs a different approach first.
- **A list of cars, screens and phones** that people have tried, so you know before you start whether yours works.
- **A plain answer when a car refuses:** what happened, and what works instead.

## 0.4.0: connect your own things

**MCP servers instead of plugins.** Paste a server's address and key, and the assistant can use what it offers: "Open the garage" through Home Assistant, your to-do lists and notes, your own scripts.

- **It doesn't slow everything else down.** The assistant searches a server's tools when it needs one, instead of carrying all of them in every request.
- **It works with any AI provider,** because your phone talks to the server itself.
- **It asks before what nobody has checked,** until you allow it. That goes for a server's tools and for buttons inside apps, which the beta presses without a question. What a server sends back is never taken as your order.

## 0.5.0: for more people

- **More languages,** also for the commands that work without a network.
- **Screen readers and large letters,** tried from start to finish.
- **An assistant without a bill:** testing whether a free AI model, or one on your own server, is good enough to recommend.
- **A conversation instead of commands:** a voice that listens and answers while the assistant works in the background. Only if a voice model turns out to be good and cheap enough.

## 1.0.0: something you can rely on

No new features. It's done when:

- You can set it up without a computer and without help.
- It's clear before you start which cars and screens it works with.
- It passes every [acceptance test](STATUS.md#acceptance-tests) on several phones and in real cars.
- Somebody from outside the project has checked its security.

## Not planned

- **A certificate for your car.** Autobahn won't include or download one that belongs to somebody else. You can make your own on the phone, and some cars may accept it.
- **Ads, tracking or an account.**
- **App windows that grant themselves permissions** or answer Android's questions for you.

Is something missing, or does it work in your car? Say so in an [issue](https://github.com/quantumbagel/autobahn/issues).
