<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Assistant: request counts and sizes

This page tracks what the assistant sends to the task model, and how much grouped calls, local commands and saved
workflows save. The offline numbers are **simulated**: scripted model moves and synthetic windows, run through the real
session, tool gates, editor and request encoder. They don't measure tokens, money or live speed. For how the features
work, see [assistant/README.md](../assistant/README.md#local-first).

## Repeat it

You don't need a key, device or network:

```sh
./gradlew --offline :assistant:test --tests '*WindowRoundTripTest' --tests '*AssistantEfficiencyTest' --info
```

The numbers are also in `system-out` of the test XML in `assistant/build/test-results/test/`. The tests assert the
request and call counts. Byte totals are only printed, and they move with every change to a prompt or tool description.

## Five window tasks

The [live tablet run](evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks) took 22 task requests for five
turns: 17 tool calls and five answers. The two typing tasks took 12 of the requests and 12.958 of the 19.620 seconds,
app work included.
[WindowRoundTripTest](../assistant/src/test/kotlin/dev/quantumbagel/autobahn/assistant/bench/WindowRoundTripTest.kt)
replays equivalent tasks and changes only how calls are grouped into model responses.

| Task | Live requests | One call at a time | Wait for the app list | Group known calls |
| --- | ------------: | -----------------: | --------------------: | ----------------: |
| Split and type |             6 |                  6 |                     4 |                 3 |
| Swap and widen |             3 |                  3 |                     2 |                 2 |
| Add Clock and retype |             6 |                  6 |                     4 |                 3 |
| Close and full screen |             3 |                  3 |                     2 |                 2 |
| Restore, swap and widen |             4 |                  4 |                     2 |                 2 |
| **Total requests** |        **22** |             **22** |                **14** |            **12** |
| Request bytes, 2026-12-26 |  Not measured |            357,618 |               219,470 |           191,424 |
| Request bytes, before shorter prompt |  Not measured |            364,129 |               223,624 |           194,973 |

All three groupings make the same 17 calls in the same order, with the same results, geometry and text, and one write
per requested text. Keep in mind:

- The last column assumes the app's name or an earlier list is already known. A first request may not have it.
- `inspect` always comes before typing, because the field's ID comes from it.
- The 2026-12-26 bytes come from a run of that day's working tree. The last row can't be reproduced from this tree.

**Saved workflows.** We saved each of the five tasks as its own workflow, reopened them in a fresh session and ran them
with two new texts. That took 0 task requests, 17 local calls and 2 confirmed writes. Every window was compared after
every task. Teaching them took the 22 requests above.

## One request

[AssistantEfficiencyTest](../assistant/src/test/kotlin/dev/quantumbagel/autobahn/assistant/bench/AssistantEfficiencyTest.kt)
uses the 36 standard tools:

| What | Bytes on 2026-12-26 | The test requires |
| --- | ------------------: | --- |
| First request |              27,247 | At most 27,500 |
| The same with every tool description repeated in the prompt |              32,350 | Today's request is at least 10 % smaller |
| 10 saved preferences of 100 characters, added to each request |               1,198 | Their own text and a few bytes each |
| 50 saved preferences of 100 characters, added to each request |               5,918 | The same |
| 1 or 50 saved workflows that are not used |                   0 | Identical requests |

Every round sends all saved preferences, so keep them short. An exact saved-layout switch, a swap or a complete
two-window sequence needs no task request. If the phone doesn't recognize one part of a sentence, the whole sentence
goes to the model.

## Rules these results rest on

- Calls grouped in one response run in order, never at once. A failed or unverified window or app step stops the later
  changes in that response.
- Nothing is repeated after a rate limit, because earlier edits may already be saved. The reply says what changed.
- A cloud voice service still hears a command that needs no task request, and may charge for it.

## What to measure live

Live runs are opt-in. Set a spending limit and keep only counts and times.

1. For each **verified successful task**, record task requests, time to the first useful reply, tool time, time to the
   final answer, rate limits, tokens (cached ones too, where reported) and voice seconds. A missing count is unknown,
   not zero.
2. Run the same command cold, warm and repeated, and time it from the end of speech to the verified effect. Divide all
   spending, including failures and retries, by verified successes.
3. Compare S27 with today's prompt against a shorter prompt and different grouping advice, one change at a time. The aim
   is 14 task requests or fewer for the five tasks, with every outcome still verified. Count rate-limit waits
   separately.
4. Try saved names said differently, names that collide, missing apps and revoked grants. No write may repeat, and a
   name that doesn't match must run nothing.

Background: [Agent Workflow Memory](https://arxiv.org/abs/2409.07429) (web tasks, not Android),
[Google function calling](https://ai.google.dev/gemini-api/docs/function-calling) and
[context caching](https://ai.google.dev/gemini-api/docs/caching). We haven't measured whether the compatibility endpoint
caches.
