<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Roadmap

What comes next, in order. There are no dates, and plans can change. What works today is in [STATUS.md](STATUS.md).

## 0.1.0: the first beta

Your own apps side by side on your phone, tablet and car display, and an assistant that works in them. No new features until it's out: it's getting smaller, faster and simpler, and it has to run in a real car.

## 0.2.0: connect your own things

**MCP servers instead of plugins.** Paste a server's address and key, and the assistant can use what it offers: "Open the garage" through Home Assistant, your notes, your own scripts.

- **It doesn't slow everything else down.** The assistant searches a server's tools when it needs one, instead of carrying all of them in every request.
- **It works with any AI provider,** because your phone talks to the server itself.
- **A tool nobody has checked asks first,** until you allow it. What a server sends back is never taken as your order.

## After that

- **A conversation instead of commands:** a voice that listens and answers while the assistant works in the background. Probably, after trying several voice models.
- **Apps that keep running in the car while your phone is locked,** as with CarPlay. Android's lock screen can get stuck that way, so it needs a different approach first.
- **Asking before unknown buttons:** inside apps, the beta presses buttons it doesn't know without a question. A later version will ask.
