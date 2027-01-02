<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# `:assistant`: the conversation

This module takes what you said or typed, asks an AI model what to do, and does it with tools. It also decides when to
ask you first, and what the model never gets to see. It's plain Kotlin without Android or a network. Whatever needs
those is a port, an interface that [`:assistant-android`](../assistant-android/README.md) or `:app` implements. Every
port has a fake, so you can try a whole conversation in a test.

One idea is behind most of the code: **the model proposes, and code decides.** A model can misread, make things up or
repeat what a stranger wrote into a web page. So rules about safety and privacy are never just a sentence in the
prompt.

## Start here

In [the main package](src/main/kotlin/dev/quantumbagel/autobahn/assistant/):

- `session/AssistantSession.kt` runs the conversation, one turn at a time.
- `session/ToolRunner.kt` carries out one tool call, whoever asked for it.
- `tool/Tool.kt` is what a tool looks like, and `tools/StandardTools.kt` lists the ones there are.
- `gate/Gate.kt` is where a call is allowed, refused or turned into a question. `gate/Asking.kt` has the rule for when
  to ask.
- `prompt/Prompt.kt` writes the instructions and decides what a provider may see.

## What happens when you say something

If the phone understands the sentence for certain, such as "undo" or "pause", it does it without the model.
`LocalCommands` and its neighbors know these, in English only. Everything else goes to the model, with the tools that
work right now.

When the model calls a tool, `ToolRunner` goes through these steps:

1. Read the arguments. An unknown tool or broken JSON ends it here.
2. Find out what "that one" or "the second one" means. If it isn't clear, you get a question.
3. Skip a change that was already made for the same request, or that never answered and may have worked. Don't ask
   again about what somebody just said no to.
4. Ask the gate: does it work now, may we use that app, do you have to say yes?
5. Run it, with a time limit.
6. Drop the result if you've pressed Stop meanwhile.
7. Pass on to the model only what the tool has declared.

If anything was refused, code writes the reply, because models like to claim that it worked.

## When to ask

Harmless things just happen. What sends, calls, buys or deletes asks first, and the user can change that for each kind
of thing. The text of a question is always written in code, and what was shown is exactly what runs.

Some questions come whatever the user chose: spending money, an app they turned off again, or something that only a
stranger's text asked for. Where they don't want to be asked about a message or a call, they're told who and what, and
have five seconds to stop it after the complete warning plays. If the warning is interrupted or
the recipient or message is uncertain, the assistant waits for an explicit yes. The same applies to a
silent request. A reply handed to another app is reported as a handoff. Only that app knows delivery.

A `CONSEQUENTIAL` tool has to name its `Consequence`, or say why there is none, or the gate refuses it. If you add a
`ConsequenceKind`, put it into an `AskingTopic` and decide whether it's harmless.

A named music request can use a player for that request. Screen sharing has its own question.
Unknown actions follow the app-step policy. For a button visible only in a picture, you make the tap.
A touch in the app stops the rest of that request, including any planned retries.

## What leaves the phone

The provider gets the conversation, the tools, the names of your apps, and the fields of a result that its tool
declared. Text from outside goes into a marked block that the model is told not to obey. We don't filter by content,
so a code in a message you asked about goes out with it.

Users can keep kinds of data on the phone, such as messages or the calendar. The model then only learns that the phone
has answered, and the card and the spoken answer come from code. `OnPhone` takes care of it, as long as your tool says
what it `holds`.

## Adding a tool

Write a class that implements `Tool` and add it to the list in `StandardTools.registry`. You don't touch the session
or the prompt. [TripCostTool](src/test/kotlin/dev/quantumbagel/autobahn/assistant/examples/TripCostTool.kt) is a
small, complete one to copy. If it needs something from Android, give it a port in `port/`, a place in
`StandardPorts`, and pass the real one in `AssistantRuntime`.

Think about these:

- `ownFields` and `outsideFields`: what the model may see of your result. A field in neither stays on the phone.
  Anything that can hold words from outside Autobahn belongs in `outsideFields`, and that includes an app's name.
- `holds`: the kind of private data in your results.
- `wordsOut`: say so if an argument goes to a service. Nobody else can know.
- `plain` and `told`: what people hear if the model's words can't be used.
- `sayings`: whole sentences that work. They show up on the page **What can I say?**.
- `description`: keep it short, since it goes out with every request. Try it with a real model, because a few changed
  words can make it pick the wrong tool for something else entirely.

Read a change back before you say it's done, and set `verified = false` if you can't. Look things up in `prepare`, so
nobody is asked about something that can't work. Never press twice what could send or pay. To show something, return a
`Card`, which needs no drawing code. What you keep for later goes out with `saved(…)`: its card has what you read back,
with Undo on it if your tool `TakesBack`.

Then add a conversation to the [scenarios](src/test/kotlin/dev/quantumbagel/autobahn/assistant/scenario/). If the
results can hold somebody else's words, try them in `UntrustedContentTest` too.

## Opening apps

“Open Maps” uses the same planner as a tap. If the set is full, Maps gets a set of its own.
“Hide Maps” removes it from this set and leaves it open. “Close Maps” closes it across this display.
Give the window tool a position or a set only when someone asks for one. A verified change you can already see or hear can finish quietly. The reply stays in Talk.
Questions, failures and unverified handoffs still get a spoken answer.

## Using other apps

When Talk sounds are on, a voice request gets a quiet cue after 1.5 seconds. After another nine seconds the
assistant says it's still working. An app command follows the same timing as any other request.

`app_action` works an app the way you would, by the names of its buttons. The model sends the whole way at once ("tap
Search", "type Skylark", "tap Skylark"), because every extra request takes a second or two. `StepWalk` goes through
the steps, and each press is checked by itself, right before it happens. A touch of yours or Stop ends it.

If an app shows hardly any named buttons, the provider can help identify what to press in a picture
only if you share that screen. The phone can't check what a coordinate in a picture does.

`WayBook` remembers ways that worked, such as how to play an episode in an app, and takes them again without the
model. It only stores words from a fixed list, so nothing private ends up in it.

## Test it

```sh
./gradlew :assistant:test
./gradlew :assistant:benchmark        # scripted requests and answers, free
./gradlew :assistant:liveBenchmark    # a real model, costs money
```

In a test, `AssistantRig` gives you a session with fakes all around, and you write the model's answers yourself.

The scripted benchmark shows whether *our* code does what a model asks for. The live one shows how well a model does,
and it looks at what changed, whatever the model said. It does nothing without the first three variables. This is a
small trial, with the key in the macOS keychain:

```sh
AUTOBAHN_BENCH_KEY="$(security find-generic-password -w -s bench)" \
AUTOBAHN_BENCH_ENDPOINT=https://api.anthropic.com/v1/chat/completions \
AUTOBAHN_BENCH_MODEL=claude-haiku-5-5 \
AUTOBAHN_BENCH_RUNS=1 AUTOBAHN_BENCH_TASKS=W01,M02 \
./gradlew :assistant:liveBenchmark
```

It stops at one dollar unless you set `AUTOBAHN_BENCH_LIMIT_USD`. A full run leaves out the last two variables and
does each task three times. Results land in `assistant/build/reports/live-benchmark/`. The head of `live-v2.tasks`
explains how to add a task. Our fakes are kinder than real apps, so a good score isn't the whole story.

## Things that cost us hours

- We speak OpenAI-style Chat Completions, and every service has its quirks. Some refuse a field they don't know, which
  is why `reasoning_effort` only goes to models in `KnownModels.kt`. Gemini wants its `thought_signature` back with
  the tool call. Mistral refused a user message right after a tool's result.
- A model may say "I've opened Maps" and call the tool afterwards. So we speak only once no call can follow.
- Say in a result what changed, and also if nothing did. Models guess wrong otherwise.
- After something was changed, a lost connection must not lead to doing it again. `changedBeforeFailure` and
  `ToolContext.committed` are there for that.
- "I couldn't read the calendar" must never sound like "you're free".
- The clock app and some messaging apps never say whether it worked. Say "I passed it on", and no more.
- A sentence can start a request before it's final (`EarlyRequest`). Nothing of the answer is used until the final
  words turn out to be the same.
- All tools go out with every request, in a fixed order, so the service can cache them. That stops at 50. With more,
  the model gets them in groups, so give a new tool a `group`.
- The session isn't thread-safe. Keep it on one dispatcher.
- When somebody records what happens, `Journal` gets everything that was said and shown. Don't write any of it to
  Android's log.
