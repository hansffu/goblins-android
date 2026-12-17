# Inbox and Terminal implementation plan

**Development authorized by the Human.** The shared branch and Goblins worktree are both named `inbox-terminal-ux`, based on `3b83a4d`. Target the Galaxy S26 Ultra.

## How to run the work

The raid owner assigns tasks 1–7 in order. Start a fresh Codex gpt-6.3-astra goblin at medium effort for each with `--worktree inbox-terminal-ux`. Give it the task number, accepted starting commit, this plan and any decisions made since. Read [AGENTS.md](../AGENTS.md) and the linked proposal sections including their screenshots. Work from the accepted tip. Use one writer at a time on this branch throughout, including fixes. No per-task branches or parallel implementation.

For each task, update affected tests and the specified docs alongside the change. Commit the scoped diff and report the commit range, checks and results, unresolved concerns and decisions to the owner via Goblins. Leave a clean worktree. **Stay alive and idle through final review** to answer questions about your commits. Do not edit again unless the owner explicitly returns the turn to you.

The owner records each implementor's name and commit range for the final reviewer. The Human requested one final code review only, overriding the per-task review in AGENTS.md. Use focused checks at each handoff. Consolidate feedback and verify only affected flows. One dedicated emulator goblin keeps a single emulator running and handles exclusive test sessions for the whole raid. Stop after three review rounds and let the owner narrow scope or clarify a gap. Start the next task only after acceptance.

The source paths below are relative to the app's `io.github.hansffu.goblins` package or the corresponding core package. Use the repo's [build instructions](../README.md), focused JVM tests and the named mock Android tests as relevant. Screenshots guide appearance. The written decisions take precedence. Exclude tablet layouts, search, new tabs and server changes.

## 1. Inbox data and counts

Read [Inbox §3](inbox-hub-design-proposal.md#3-inbox-hub). Start in core `domain/Overview.kt`, `Threads.kt` and `InboxTest.kt`.

- Derive the five filters from connected Hosts. Reuse the mixed oldest-first waiting list for Needs you and the badge. Add every other unresolved conversation once, latest activity first, including answered threads still marked blocking. Keep Host and instance identity intact.
- Count All as waiting plus other open threads, Conversations as all unresolved threads and Requests as pending requests. Count today's decisions by local date. History has no chip count. Show resolved threads and decided requests newest first. Existing `Overview.done` collects individual answers, so it cannot serve unchanged as History.
- Keep existing UI callers working until task 2. Verify mixed Hosts with matching remote IDs, answered → resolved, a resolved thread without an answer, counts, order and the day boundary in JVM tests. No screen edits.

## 2. Inbox list and filters

Read [Inbox §3](inbox-hub-design-proposal.md#3-inbox-hub). Use task 1 in `inbox/Inbox.kt` and `InboxGraph.kt`. Keep conversation and list separate.

- Add horizontally scrolling All (default), Needs you, Conversations, Requests and History chips. Match the section and ordering table, including Waiting for an answer and the Decided today link to History. Replace Answered and Done. Show unread dots, brighter unread text, latest previews and the “You:” prefix.
- Reuse current actions and preserve pending, loading, disconnected, failure and per-filter empty states. Keep filter and scroll restorable on return from a detail. Leave explicit tab resets to task 4. Update [spec 03](03-inbox.org) for the new list.
- Check `InboxStatesTest` with answers moving to Open conversations, correct filter counts, one row per item, History and opening the intended thread. Confirm the badge still counts only Needs you.

## 3. Identity and Host decisions

Read [Inbox §4](inbox-hub-design-proposal.md#4-every-item-shows-where-and-who) and [spec 05](05-host-request-approval.org). Work in Inbox rows, `InboxViewModel.kt` and `conversation/ConversationScreen.kt`.

- Show Raid › project or folder, project and “no raid”, bold Goblin and role when present. Preserve the location, truncate the name first and use two lines for requests. Include the conversation header and History.
- **Owner's proposed default pending Human confirmation** — retain spec 00's Host and branch on decision rows to distinguish targets before inline actions. The designer proposed hiding both except for Host on duplicate project names. Resolve this before changing that rule. Keep full context in review and conversation.
- Package and Port get inline Deny and Approve. Other kinds get Review. Tapping the request body opens review. Never present a new request automatically. Preserve the existing checks for stale targets, busy actions, retries and uncertain delivery. Update row criteria in specs 00 and 03.
- Check `RequestStatesTest`, affected Inbox and conversation tests. Use duplicate project names across Hosts, long labels and a request changed during review. Verify exactly one intended action and no decision on row tap.

## 4. Navigation, Back and notifications

Read [Inbox §§2, 5–6](inbox-hub-design-proposal.md). Start in `navigation/AppNavHost.kt`, `Tabs.kt`, `NotificationRouting.kt` and `ui/components/Components.kt`.

- Use the flush two-item Material 3 bar, Goblins first and initially selected. Preserve the badge. Show on deep screens including review, hide with the keyboard and keep Terminal's dedicated layout. Avoid double-counting system insets.
- Every tap, including reselection at root, opens the chosen overview at the top. Use All on explicit Inbox resets as a working default. Popping to Root alone can preserve old scroll state. System Back from a list detail restores the prior filter and position. Protect unsent drafts.
- Keep notification targets read-only. Open the thread or request review directly over Inbox All. Check both tab selection and the existing Profile insertion for thread notifications. Preserve unrelated routes. Update [spec 00](00-navigation-and-terminology.org) and [spec 06](06-notifications.org).
- Verify both tabs from depth and at root, Back from a scrolled filtered list, keyboard visibility, and warm and cold notification entry in `NotificationsTest` and affected Home/Inbox tests.

## 5. Terminal keyboard sizing

Read [Terminal §§2, 6](terminal-space-proposal.md). Inspect `TerminalScreen.kt`, `TerminalSession.kt`, `TerminalGrid.kt` and core `sync/Terminal.kt`.

- Measure actual grid space after app chrome and keyboard insets. Replace closed-window estimates. Account for task 4's inset handling once. Keep columns stable across keyboard changes. Resize rows on open and restore on close using the existing 300 ms debounce and serialized resize path.
- Below 12 fitting rows keep the current size and allow panning with the proposed hint. Show the new dimensions for about 1.5 seconds after resize. Update the superseded keyboard rule and check in [the original Terminal design](terminal-design-proposal.md).
- Verify checks 1–3 with focused sizing tests and `TerminalSessionTest` / `TerminalScrollTest`. Cover 11 vs 12 rows, one settled change each way, zero for a quick toggle, visible prompt and no overlapping requests. Recheck landscape fallback in task 6.

## 6. Full screen, keypad and rotation

Read [Terminal §§3–4, 6](terminal-space-proposal.md). Build on task 5 in Terminal screen and grid. Reuse existing input, paste, status and session handling.

- Add the top-bar action, immersive grid, transient system bars and 52 dp draggable button with Live state. Remember its snapped side and position, keeping it reachable above the keyboard and away from gestures. Keep notices visible. Restore system bars on leaving.
- Implement all listed keypad keys and tools, repeated presses, outside dismissal and grid tap. Back dismisses pad, keyboard, then manual full screen, then detaches on leaving Terminal. Reset manual full screen on a new visit.
- **Human decision** — follow system auto-rotate. Landscape always uses full screen. Preserve the attachment and prior portrait mode. Proposed landscape behavior while full screen is mandatory — hide the pad's Exit control and let Back leave Terminal once pad and keyboard are closed. Confirm this behavior with the owner before implementing it.
- Verify checks 3–6 with rotation locked and unlocked, one settled resize per rotation, no reattach, portrait restoration, button reachability, key dispatch, paste safeguards and Back order. Check the next screen has normal system bars.

## 7. Gboard on the Galaxy

Read [Terminal §§5–6](terminal-space-proposal.md). Limit changes to `TerminalGrid.onCreateInputConnection` and directly affected input handling.

- With non-sensitive sample text on the phone, try removing the no-personalized-learning flag while keeping visible-password, no suggestions and no extract UI. Check incognito appearance, suggestions and observable learning. A quiet suggestion strip alone cannot establish privacy.
- Try `TYPE_NULL` separately for toolbar space. Keep only demonstrated improvements that preserve typing, Backspace, paste, Enter and landscape input. Revert unsuccessful experiments. If the phone is unavailable, retain current flags and report the phone check as pending. Do not claim emulator results establish Gboard behavior.

## Final consolidated review

After task 7, assign a fresh read-only Claude Opus Goblin reviewer at medium effort the full branch diff from `3b83a4d`, both proposals, the owner’s decision record, implementor names, commit ranges and verification results. Keep all implementors available for direct questions through the owner or Goblins messaging. Review interactions across tasks, especially wrong-target approvals, draft loss, Back paths, keyboard insets, attachment continuity and input privacy.

Return one prioritized report with reproduction steps and affected commits. The owner assigns fixes serially on this branch, verifies only affected flows. Report remaining risks and unverified phone checks to the Human. Keep implementors alive until the owner closes the review.
