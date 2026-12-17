# Inbox hub and navigation

The Human agreed this design on 17 December 2026. It changes the bottom navigation and turns the Inbox tab into the hub for conversations and Host requests. The [private design canvas](https://claude.ai/artifact/JPbwmDe3gTQb4CyrQqXBZn) shows the chosen screens in the row "Option 2 · Inbox hub". It also keeps the rejected options for comparison. Only the Human can open the canvas; the screenshots below are rendered from it.

This document describes the intended behaviour. It changes parts of [spec 00](00-navigation-and-terminology.org), [spec 03](03-inbox.org) and [spec 06](06-notifications.org); section 6 lists the changes. *Decided* marks the Human's decisions. *Default (designer, 17 Dec)* marks details settled from the design, to revisit in the task.

## 1. What the Human asked for

1. The bottom menu always takes the Human back to the Inbox or Goblins overview.
2. The Inbox contains all open conversations, not just blocking ones. It is the hub for conversations.
3. Host requests are easier to decide. Nothing pops up by itself. The Human decides and gets back to where they were.
4. A look at alternatives to the bottom bar.

The Human looked at several alternatives: a floating pill, a three-item bar with Requests as its own place, drawers, and a switch in the header. They chose this option because it stays within Material 3. *Decided:* stay within Material guidance.

## 2. Bottom navigation

![Goblins overview with the bar](screenshots/inbox-hub-goblins.png)

- Use the standard Material 3 navigation bar with two items, Goblins and Inbox. It runs full width, sits flush with the bottom edge and has square corners. *Decided:* no rounded corners, and no extra height.
- Use the bar's usual height: 64 dp plus the system gesture inset. Selected item: a filled pill indicator behind the icon, with the label below.
- The Inbox item carries the needs-you count as a badge. The count is unchanged from spec 03: blocking conversations plus pending Host requests. Open conversations don't count.
- Tapping Goblins or Inbox always opens that tab's overview, from any depth, with the list scrolled to the top. This applies to the current tab too. *Decided* (the Human's point 1). This replaces spec 00's criterion "Each tab keeps its own place".
- The bar stays visible on deeper screens: conversation, Goblin, Raid and Host request review. The overview is then always one tap away. *Default (designer, 17 Dec).*
- The bar hides while the keyboard is open, so the reply field sits on the keyboard. *Default (designer, 17 Dec).*
- Keep today's item order and start tab: Goblins first, and the app opens on Goblins. The canvas shows Inbox first, but that wasn't a deliberate choice. *Default (designer, 17 Dec).*
- Material asks for three to five items in a navigation bar. Two items is a small stretch, and the app already has two today. Top tabs, Material's usual choice for two places, are out of thumb reach on the phone.

Implementation hint: in `AppNavHost.kt` the tab tap is `Tabs(current, state) { tabs.inbox = it }`. `TabState.root(inbox)` already exists and resets the tab to Root, so the tap can call it. Material3 `NavigationBar` and `NavigationBarItem` are in the current BOM.

## 3. Inbox hub

![Inbox, All, top of the list](screenshots/inbox-hub-all.png) ![Inbox, All, scrolled to the open conversations](screenshots/inbox-hub-all-scrolled.png)

The Inbox lists everything that involves the Human across all connected Servers: blocking conversations, pending Host requests and every other open conversation. Filter chips scroll sideways under the title. Each chip shows its count, except History.

| Chip | Shows | Order |
| --- | --- | --- |
| **All** (default) | Section *Needs you*: blocking conversations and pending Host requests, mixed. Then section *Open conversations*: every other conversation that isn't resolved. | Needs you: longest wait first. Open conversations: latest activity first. |
| **Needs you** | Only the *Needs you* section. Its count equals the needs-you badge. | Longest wait first |
| **Conversations** | *Waiting for an answer* (blocking conversations), then *Open conversations*. No Host requests. | As in All |
| **Requests** | Pending Host requests, then a *Decided today · N* row that opens the History chip. | Oldest first |
| **History** | Decided Host requests and resolved conversations. Replaces today's *Done*. | Newest first |

![Requests chip](screenshots/inbox-hub-requests.png) ![History chip](screenshots/inbox-hub-history.png)

- A conversation that the Human has answered, but that isn't resolved, moves from *Needs you* to *Open conversations*. This replaces the separate *Answered* section in spec 03. The removal rule for the needs-you count is unchanged. *Default (designer, 17 Dec).*
- Unread conversations get a dot and brighter text. The latest message is the preview; when it's the Human's, the preview starts with "You:".
- Empty states stay as in spec 03, one per chip.
- The domain already has what this needs. `HostOverview.waiting` gives the Needs-you items. The live conversations with status other than `resolved` (as in `Threads.open`, but across all Goblins) give the rest.
- The search icon in the screenshots shows a possible later feature and isn't part of this change.

## 4. Every item shows where and who

*Decided* (the Human chose style A on the canvas): every question, Host request, open conversation and History row shows where the work happens and which Goblin is asking.

- **Where:** a Raid icon, then `raid › project`. For a Goblin outside a Raid: a folder icon, the project and "no raid". Show the project as its last path segment (`ItemId.projectName`, as on Home).
- **Who:** the Goblin's name in bold, then its Raid role as a small outlined tag. Only Raid members have a role; for others, show just the name.
- Where comes first and is never shortened. If the line is too narrow, the Goblin's name is cut short with an ellipsis.
- **Open conversation row:** conversation title and time of latest activity, then the preview, then the where-and-who line.
- **Question card:** conversation title and wait time in amber, then the question, then the where-and-who line, then the suggested answers. The rest of today's QueueCard behaviour is unchanged.
- **Host request row:** kind icon, then what is asked and the wait time (`Package pandoc · 9 min`). Where and who go on two lines here, because the buttons take the right side.
  - Package and Port forward: round Deny and Approve buttons in the row, as `HostRequest.quick` decides today.
  - Docker access, Dev shell refresh, Host command and Raid owner: a **Review ›** button that opens the existing Host request review (spec 05). Back returns to the list.
  - Tapping the row outside the buttons also opens the review.
- **Conversation header:** the title, with the same where-and-who line below it.

![Conversation with the bar](screenshots/inbox-hub-conversation.png)

**Default (designer, 17 Dec), to check with the Human.** Spec 00 requires `Host › project › branch` on every list row about a decision. This design leaves out the Host and branch to save space. Keep them on the Host request review and in the conversation. Show the Host in a row only when two connected Hosts have a project with the same name. Rows about decisions then identify the target by project, Raid and Goblin.

## 5. Getting back to where you were

- **Answering from the Inbox:** the Human taps a question card or a request's Review. System Back returns to the Inbox at the same scroll position and with the same chip selected.
- **Inside a conversation:** to decide a Host request, the Human taps Inbox, which opens the overview, and decides there. They then reopen the conversation. This is the trade-off of keeping requests inside the Inbox rather than giving them their own navigation item. The Human accepted it by choosing this option.
- **Notifications:** keep today's targets. A question opens its conversation; a Host request opens its review. Back from either goes to the Inbox overview with *All* selected. *Default (designer, 17 Dec).* The canvas note says a request notification opens the Inbox filtered to Requests; opening the review directly is one tap shorter.

## 6. Changes to existing specs

- **Spec 00:**
  - "Each tab keeps its own place" becomes: a tab tap always opens that tab's overview.
  - The context criteria for list rows change as described in section 4.
- **Spec 03:**
  - *Purpose:* the Inbox is the hub for all open conversations and pending Host requests. The needs-you count still covers only the Human's queue.
  - *Filters:* All, Needs you, Conversations, Requests, History. These replace Questions, Host requests and Done.
  - The *Answered* section goes away (section 3).
  - The cards change as described in section 4.
- **Spec 06:** only the Back target after a notification changes (section 5).

## 7. Tablet, later

Out of scope now. The Human may want a tablet layout later, so keep the Inbox list and the conversation as separate composables that a list-and-detail layout could place side by side. On a tablet the bar would become a navigation rail with the same items.
