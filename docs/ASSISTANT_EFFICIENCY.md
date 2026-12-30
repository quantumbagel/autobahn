<!-- SPDX-License-Identifier: GPL-3.0-or-later -->

# Assistant: request counts and sizes

This page tracks what the assistant sends to the task model, and how much grouped calls, local commands and saved
workflows save. The offline numbers were measured in 2026-12 with a scripted model and synthetic windows, run through
the real session, tool gates, editor and request encoder. They don't measure tokens, money or live speed, and byte
totals move with every change to a prompt or tool description. For how the features work, see
[assistant/README.md](../assistant/README.md#local-first).

## Five window tasks

The [live tablet run](evidence/assistant-tablet-2026-12-25.md#live-app-windows-tasks) took 22 task requests for five
turns: 17 tool calls and five answers. The two typing tasks took 12 of the requests and 12.958 of the 19.620 seconds,
app work included. The other columns are equivalent tasks with the scripted model, where only the grouping of calls into
model responses changes.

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

**Saved workflows.** We saved each of the five tasks as its own workflow, reopened them in a fresh session and ran them
with two new texts. That took 0 task requests, 17 local calls and 2 confirmed writes. Teaching them took the 22 requests
above.

## Fewer tools at once

Since 2026-12-30 a request declares the tools that most requests need, plus the
[groups](../assistant/README.md#which-tools-a-request-declares) the conversation is about. Before, it declared all 36. Later that day 18 tools
for windows, layouts and look became 11, although sets and the window buttons were added. That leaves 26 tools, 13 of them
in every request.

Measured that day: the requests of the same 45 live tasks in every wording, with scripted moves, counted with OpenAI's `o200k` tokenizer. Other
models count differently. No model was asked, so this shows size and not whether a model chooses better.

| Input tokens | All 36 tools | Groups | Groups, and 11 window tools |
| --- | ---: | ---: | ---: |
| Tools declared | 36 | 16 to 21 | 14 to 17 |
| Tool declarations, smallest | 5,333 | 2,699 | 2,482 |
| Tool declarations, largest | 5,333 | 3,358 | 3,141 |
| Instructions | 620 | 446 | 493 |
| First request, median | 6,125 | 3,318 | 3,133 |
| Any request, median | 6,310 | 3,528 | 3,328 |
| Whole task, median | 12,471 | 7,035 | 6,603 |

With the ten tasks added since, 55 in all, the medians are 3,137, 3,322 and 6,549. For a while each of these tools could also name the other display.
That took about 90 tokens in every request, and went with the choice.

| Task | All 36 tools: requests, tokens | Groups | Groups, and 11 window tools |
| --- | ---: | ---: | ---: |
| "Why do leaves turn red in autumn?" | 1, 6,111 | 1, 3,303 | 1, 3,087 |
| "Take me to work." | 2, 12,386 | 2, 6,770 | 2, 6,416 |
| "I'm off to work, give me the Commute arrangement." | 2, 12,459 | 2, 7,785 | 2, 6,895 |
| "Open PodCatch whenever I park." | 2, 12,509 | 2, 8,211 | 2, 7,857 |
| "Play Chlorine in Tunes." | 3, 19,110 | 2, 6,801 | 2, 6,447 |
| Find a garden, then go to the one that closes later | 5, 34,905 | 5, 21,853 | 5, 20,944 |
| "I want Waymark Maps and Tunes together, in a set of their own." | not possible | not possible | 2, 6,556 |

"Play Chlorine" also saves a request, because `media_control` takes a name and searches by itself.

**With 60 tools** (ours, and copies of them under other names in groups of five):

| Request | All tools | Groups | Tools declared |
| --- | ---: | ---: | ---: |
| "Pause the music" | 9,895 | 3,182 | 14 |
| After a second topic | about the same | 3,852 | 19 |
| After five topics or more | about the same | up to 5,672 | 29 |

It levels off there, because a group leaves once there would be more than 30 tools.

- In the plain and the reworded tasks the person's words brought every tool that was needed. `LiveBenchmarkTest.theWordsOfATaskBringTheToolsItTakes`
  keeps it so.
- A group that no word brings costs one request more, about 3,500 tokens, once in a conversation. That is what people pay whose language isn't in
  the word lists.
- A group that comes changes the tool list, so a service that caches the start of a request reads that request again in full. After that the list
  stays the same.
- `base_revision` isn't declared any more. Only what the phone understood by itself names the revision it was meant for.

## One request

With the 36 standard tools, all declared, as it was then:

| What | Bytes on 2026-12-26 |
| --- | ---: |
| First request | 27,247 |
| The same with every tool description repeated in the prompt | 32,350 |
| 10 saved preferences of 100 characters, added to each request | 1,198 |
| 50 saved preferences of 100 characters, added to each request | 5,918 |
| 1 or 50 saved workflows that are not used | 0 |

Every round sends all saved preferences, each with about 20 bytes around its text, so keep them short. Since 2026-12-30 they are in a
block of their own, which adds about 240 bytes once (by calculation). An exact
saved-layout switch, a swap or a complete two-window sequence needs no task request. If the phone doesn't recognize one
part of a sentence, the whole sentence goes to the model.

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
