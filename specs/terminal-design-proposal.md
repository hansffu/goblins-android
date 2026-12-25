# Android Terminal

Design agreed on 17 December 2026 for the main Terminal of a running Goblin.
The [private design canvas](https://claude.ai/artifact/86RUTRwfB1VewGyCMSn2Pu)
shows eight screens at 390 × 844. This document describes the intended
behavior. The first implementation at `c72aac7` predates the changes to
entry, takeover, exit and background behavior.

## 1. Goblin screen

Show the Goblin’s status in a badge. For a waiting Goblin, use **waiting
for input**. Remove the amber Terminal notice and its separate action.
Keep two buttons side by side under the Goblin details.

| Status | Terminal · green outline | New conversation · filled |
| --- | --- | --- |
| Running, including waiting for input | Enabled even when open elsewhere | Enabled |
| Stopped · neutral badge | Visible and disabled | Visible and disabled |

This replaces the waiting notice in [spec 04](04-goblin-and-conversations.org)
for this design. When implementing it, update that acceptance criterion,
`GoblinScreen` and the notice assertion in `ConversationStatesTest` together.

## 2. Opening the Terminal

If the Terminal is free, tap **Terminal** to attach. If another client
holds it, keep the Goblin screen visible and ask for confirmation. Use the
selected Goblin’s name throughout. The canvas uses snikk on laptop.

> **Terminal is open somewhere else**
>
> Detach snikk's Terminal there and open it here? It opens as soon as it's free.
>
> **Cancel** · **Detach and open**

**Cancel** dismisses the dialog and leaves the other client connected.
**Detach and open** authorizes one detach request for this Goblin. Open
the Terminal screen immediately. Show **Connecting**, a spinner,
“Detaching it somewhere else…” and “Opens here as soon as it's free.”
Disable input and show a full-width **Cancel** button.

- Once free, attach automatically and switch to **Live** after restoring
  the screen. No second tap is needed.
- **Cancel** or Back stops the pending attach and returns to the Goblin
  screen. Discard late results and close any channel opened by that attempt.
  A detach already accepted by the Server may still release the other client.
- If another client wins the race during an explicit open or takeover,
  show the same dialog again. Never repeat a detach without fresh confirmation.
- If the Server or Goblin changes while the dialog is open, dismiss it.
  No confirmation transfers to a different target.

## 3. Live screen

The app draws a trusted top bar with Back, **snikk**, **laptop · waiting
for input**, a **Live** pill, a **Full screen** button and an overflow menu. The menu offers
**Detach**, **Copy screen text** and **Font size**. Derive identity and
activity from the Host record. Confine terminal output to a near-black
grid with a fixed palette and a 1 dp outline.

| Keyboard closed | Keyboard open |
| --- | --- |
| Top bar | Top bar |
| Terminal grid with scrollback | Grid resized to fit above the key row |
| Esc · Tab · ⇧Tab · Ctrl · ↑ ↓ ← → · Enter | Same key row above the keyboard |
| Keyboard and Paste | System keyboard |

Tap **Keyboard** or the grid to type. With the keypad closed, Back hides the keyboard first.
Opening or closing it resizes the remote rows to fit the measured grid,
keeping columns stable. Below 12 fitting rows, keep the previous row count
(12 on a fresh attach). Zoom and rotation still update the columns. While
panning is needed, show “Too short to resize · drag down for the top rows”. After a resize,
show columns × rows at top right for 1.5 seconds. See the
[keyboard sizing decision](terminal-space-proposal.md#2-keyboard-open-resize-the-terminal).
Arrows and Enter also work with the keyboard closed.

Only **Live** accepts input. Drop input outside that state and never
replay it. Confirm multiline paste with “Paste N lines?” and honor
bracketed paste mode. Use the terminal’s cursor-key mode for arrows.

### Full screen and rotation

Full screen removes the app controls and grid outline. Swipe from an edge
to reveal the system bars briefly. Connection and error notices remain visible.
Drag the 52 dp round button to either side. Its green dot indicates Live.
The button remembers its side and relative height and stays above the keyboard.
Tap it to toggle the keypad. The keypad stays open for repeated keys.
Tap outside to dismiss it. Keyboard and Paste use the usual input safeguards.

Follow Android auto-rotate. Landscape always opens full screen and omits
**Exit** from the keypad. Rotating preserves the attachment and restores the
previous portrait mode on return. Back closes the keypad, hides the keyboard,
exits manual full screen in portrait, then leaves Terminal, one step per press.
Leaving restores the system bars. A new portrait visit starts with controls.
See [full screen and rotation checks](terminal-space-proposal.md#6-acceptance-checks).

## 4. Leaving, backgrounding and returning

Leaving the Terminal screen always releases the phone’s own attachment.
Return directly to the Goblin screen without a release message or a
handoff screen. Keep the Goblin running. Use “somewhere else” in the UI
without naming a particular client.

| Event | Behavior |
| --- | --- |
| App goes into the background with a live Terminal | Immediately close the phone’s attachment. Stay on the Terminal screen and keep the last frame. |
| App returns and the Terminal is free | Dim the last frame. Show **Connecting** and a “Reattaching…” spinner. Keep input disabled until a fresh attach goes Live automatically. |
| Another client holds it on return or wins the return race | Return to the Goblin screen. Show “snikk's Terminal was opened somewhere else while you were away.” No takeover dialog or reattach action. |
| Connection drops while in use | Dim the grid. Show “Connection lost. Check the last input before retrying.” Offer **Reattach**. |

Automatic return applies to a previously live Terminal released by
backgrounding. It must never take over another client, restart a cancelled
request or repeat a pending detach. Rotation keeps the current attachment.

## 5. Other states

| State | Display and behavior |
| --- | --- |
| Connecting | Empty grid, spinner and “Attaching to snikk…” on first open. |
| Starting | Show “Starting…” while the Goblin starts or waits for variables. |
| Stopped | Keep the last grid read-only. Show “snikk stopped” with the exit code when available. |
| Unsupported | Release the channel and show “Cannot restore this terminal here.” |
| Server restarted | Return to current records before opening again. Never follow a reused name. |
| Command error | Show up to 300 characters of plain stderr in a Material 3 card headed “From goblins on laptop”, separate from the grid. |

## 6. Designer defaults to revisit

- Pin arrows and Enter on the right. Allow Esc, Tab, ⇧Tab and Ctrl to
  scroll on the left when space is tight. Ctrl modifies the next key only.
  Omit a dedicated Ctrl-C key.
- Use a plain snackbar without actions for the message on return.
- If another client takes the Terminal while the phone is displaying it,
  return to the Goblin screen and show “snikk's Terminal was opened
  somewhere else.” Keep unexpected network loss distinct from a takeover.
- Use “Cannot restore this terminal here.” for an incompatible snapshot.

## 7. Implementation notes

Use the existing Host CLI and RPC. Bind each operation to the saved Host
entry, current connection, Server instance and exact session ID. Display
names are labels only.

- Open a second JSch exec channel without an SSH PTY. Run
  `goblins attach SESSION_ID --instance INSTANCE --snapshot --size ROWSxCOLS`.
  Keep stderr separate. Read a four-byte big-endian length and exactly
  that many snapshot bytes. Zero means no saved screen for an onAttach
  client. Restore before resizing locally and feed remaining bytes as VT.
- Reserve `sessions.detach` for an explicit **Detach and open**. It
  targets the current consumer by session ID. Check current state before
  dispatch, wait for release and handle an attach refusal as a race.
  The API provides no per-client identity to lock the confirmation to.
  Ordinary exit closes only the phone’s exec channel and leaves RPC up.
- Confine libghostty-vt to one worker. Draw render-state copies on
  Android Canvas. Send query replies and encoded input on channel stdin.
  Use UTF-8 for typed text and DEL for Backspace. Send text as it is typed
  and apply autocorrections as Backspaces plus the new text.
  Ignore program-controlled titles, clipboard writes, links, notifications
  and bell. Copy only on a user action.
- Drag or fling through history. Preserve the scroll position as output
  arrives. Typing or tapping **Live** returns to the bottom. On the
  alternate screen, pan hidden rows first, then forward wheel events at
  the touched cell if the program requests mouse tracking. Keep taps local.
  Include PgUp and PgDn on the scrolling key strip.
- Start at 11 sp with a 9–16 sp range. For keyboard, rotation or font changes,
  debounce 300 ms and allow one `sessions.resize` at a time after restore.
  Resize locally on acceptance. Cancel queued resizes on release.
- A stalled connection may delay remote release. An onAttach Goblin
  starts a fresh client on each attach and can run onDetach on release.

## 8. Acceptance checks for the revised design

1. A waiting Goblin shows the badge and both buttons without the amber
   notice. A stopped Goblin shows both buttons disabled.
2. With another client attached, cancel the dialog and verify the other
   client stays connected. Confirm once and verify automatic attachment.
3. Cancel while detaching, then let the Terminal become free. The phone
   stays off it. A competing attach during a new explicit open prompts again.
4. Answer a menu with Down and Enter. Open the keyboard and verify the
   prompt fits above the keys. Press Back. Expect one resize each way with
   unchanged columns and none for a quick toggle. Below 12 fitting rows,
   check the hint and pan to the top without resizing. Zoom or rotate while
   still below the floor and verify one settled resize to the new column
   count with the previous row count.
5. Leave the screen. Verify another client can attach, the Goblin still
   runs and no release message appears.
6. Background the app briefly. Verify immediate release and automatic
   return from a dimmed frame with input disabled until Live.
7. Attach elsewhere during that interval. Return to the phone and verify
   the plain message on the Goblin screen. The other client stays connected.
8. Lose SSH while typing. Verify manual recovery and no duplicated input.
   Stop the Goblin while attached and verify the read-only final screen.
9. Check snapshot restoration, both cursor-key modes, multiline paste
   confirmation and isolation of program-supplied titles and clipboard data.
