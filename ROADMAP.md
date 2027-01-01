<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Roadmap

This is what we want to do next, roughly in this order. There are no dates, and plans change. [Status](STATUS.md) has
what works today.

## 0.1.0: the first release

Your own apps side by side on your phone, tablet and car display, with an assistant that can use them. We aren't
adding features before it's out. It still has to get smaller and simpler, and it has to run in a real car.

## 0.2.0: easier to set up

We want you to turn on App windows with the phone alone, without a computer or a second app, and with one tap after a
restart. Some phone makers hide the setting that this needs, so the setup should tell you where it is on yours.

We'd also like to hear whether it worked. You'd get a short text that you can read, change and send yourself. Autobahn
won't send one on its own.

## 0.3.0: better in the car

Your apps should keep running in the car while the phone is locked in your pocket. Android's lock screen can [get
stuck](DECISIONS.md#4-locked-phones) the way we do it now, so we need another way first.

When a car refuses to connect, Autobahn should tell you why and what you can do. And there should be a list of cars
and phones that people have tried, so you can look yours up before you start.

## 0.4.0: connect your own things

You'll be able to add an MCP server with its address and a key, and the assistant can use what it offers: open the
garage through Home Assistant, add to your to-do list, run a script of your own. It'll work with any AI provider,
since your phone talks to the server itself. The assistant will look up a server's tools when it needs them, so they
don't slow down everything else.

Something that nobody has checked will ask first until you allow it. That goes for the tools of a server and for
unknown buttons inside apps.

## 0.5.0: for more people

- More languages, also for the commands that work without a network
- Screen readers and large text, tested from start to finish
- A free AI model, or one on your own server, if we find one that's good enough to recommend
- Maybe a real conversation, where the assistant keeps listening and talking while it works, if a good and affordable
  voice model exists by then

## 1.0.0: something you can rely on

No new features. We'll call it 1.0.0 when you can set it up without a computer or help, when you can find out
beforehand whether your car works, when it passes [every release test](docs/DEVICE_CHECKS.md#before-a-release) on
several phones and in real cars, and when somebody from outside has checked its security.

## What we won't do

- Ship or download a certificate that belongs to somebody else. You can create your own on the phone, and some cars
  may accept it.
- Show ads, track you or ask for an account.
- Let App windows give itself permissions, or answer Android's questions for you.

Is something missing? Tell us in an [issue](https://github.com/quantumbagel/autobahn/issues/new/choose).
