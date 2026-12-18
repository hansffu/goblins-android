# Shared terminals

The Human approved this design on 18 December 2026. It adds the Goblin's shared terminals (`goblin terminal`, created by the Goblin or by the Human) next to the main Terminal described in [terminal-design-proposal.md](terminal-design-proposal.md) and [terminal-space-proposal.md](terminal-space-proposal.md). The [private design canvas](https://claude.ai/artifact/86RUTRwfB1VewGyCMSn2Pu) has it on the page "Shared terminals". The screenshots below are rendered from that page.

*Decided* marks the Human's decisions. *Default (designer, 18 Dec)* marks details settled from the design, to revisit in the task. Throk checked feasibility against Goblins master df2aacf (API 1); section 7 has his notes.

## 1. Where shared terminals live

![Goblin screen with the Terminals section](screenshots/shared-terminal-goblin.png)

- *Decided:* the Goblin screen lists the shared terminals in a TERMINALS · N section after OPEN conversations and before RESOLVED. This is the only list. To switch terminals, go back to the Goblin screen and pick another. The Human chose this over a switcher sheet from the terminal's title and over tabs under the top bar; both stay on the canvas as "Not chosen".
- The **Terminal** button still opens Main. Main is not listed in the section.
- The section header has a **+ New** text button (section 5).
- *Default (designer, 18 Dec):* with no shared terminals, show the header with + New and no list. Hide the section when the Goblin isn't running.
- The list follows the Server's state snapshots: terminals appear and disappear as they start and end.

## 2. Telling terminals apart

Each row shows:

- The label (`name`, else the program's basename, else "shell") in monospace, with the terminal ID (`t2`) beside it in muted monospace. Names and "shell" can repeat; the ID matches the Emacs sidebar.
- Who started it: **BY YOU** for origin `host` (phone or Emacs), **BY SNIKK** (the Goblin's name) for origin `agent`.
- How long it has run, from `started_at` (`38 min`).
- *Default (designer, 18 Dec):* a one-line preview: the last non-empty line from `terminals.read {source: "recent", lines: 2}`, fetched when the Goblin screen opens. Show the rows at once and fill previews as they arrive; skip IDs that vanished. Leave the line empty if the read fails.
- **OPEN ELSEWHERE** (amber) when `attached` is true and the phone isn't the attached client.

## 3. A shared terminal, live

![Shared terminal, live](screenshots/shared-terminal-live.png) ![Menu](screenshots/shared-terminal-menu.png)

- Same Terminal screen as Main: keyboard resize, full screen, key row, rotation and font size all work the same.
- Top bar: the label as title, `snikk · t2 · by snikk` as subtitle, Live chip, full screen, menu. The title is plain text with no switcher.
- Opening a terminal that is open elsewhere asks first, as Main does: "tests is open somewhere else. Detach it there and open it here? It keeps running either way." with **Cancel** and **Detach and open**. Never take over without asking.

![Open elsewhere](screenshots/shared-terminal-open-elsewhere.png)

## 4. Detach vs close

![Close confirm](screenshots/shared-terminal-close.png)

- Back always detaches and the program keeps running, as with Main today. No dialog, no snackbar.
- Menu, in this order: **Detach** with "server keeps running" under it, **Copy screen text**, **Font size**, a divider, then **Close terminal…** in the error colour with "Ends its program" under it.
- *Decided:* the Human can close terminals the Goblin started too, not only their own.
- Close terminal always asks: "Close server? This ends the program in server (t2) and everything it started." For an agent-origin terminal add: "snikk started this terminal and may still be using it. To leave it running, use Back or Detach instead." Buttons **Cancel** and **Close terminal** (error colour).
- No swipe-to-close and no close action in the Goblin screen list.
- Main never gets Close. Stopping the Goblin stays in the Goblin screen menu.

## 5. New terminal

![New terminal](screenshots/shared-terminal-new.png)

- From + New in the TERMINALS header. Dialog "New terminal" with one optional field, **Name**: lowercase letters, digits, `-` and `_`, starting with a letter, not of the form `t1`. Empty gives "shell".
- Under it, an amber note: "Starts a shell in snikk's sandbox. snikk can read this terminal and type in it, so don't type passwords here."
- **Create** starts the default shell (no argv, cwd or env from the phone) and opens the new terminal straight away.
- *Default (designer, 18 Dec):* at 16 terminals, + New is disabled and a tap explains "snikk has 16 terminals. Close one first."

## 6. Ended, restarts and lost connections

![Ended](screenshots/shared-terminal-ended.png)

- When the program exits (EOF, then a fresh list without the terminal), the chip changes from Live to **Ended** and the last screen stays, dimmed.
- *Decided:* a card "tests ended" with **Back** replaces the key row and the Keyboard and Paste buttons. It takes exactly their height, so the grid keeps its size.
- *Decided:* after the end, the grid never changes size: no resize is sent and the grid doesn't reflow, even when the keyboard closes or the phone rotates.
- The card says "Its program exited (code N)." only when the code is known from `terminals.wait {exit: true}`; otherwise "Its program exited." *Default (designer, 18 Dec):* skip the wait call if it adds work; the card is fine without the code.
- A lost connection alone never means ended: use the existing "Connection lost" state and reconnect. Only a successful fresh list without the terminal means it ended. If it is listed and free, reattach with a fresh emulator. If it is attached elsewhere, show the open-elsewhere state.
- *Decided (via zuggit):* a Server restart stops all Goblins and terminals. On a new daemon instance, drop every stale selection and list only what the Server reports. Never save, restore or recreate sessions or terminals on the phone.
- When the Goblin stops, its terminals end with it and the section goes away.

## 7. Notes from Throk (feasibility, Goblins df2aacf)

- List: `terminals.list {session}` or `session.terminals` in `state.changed` snapshots. Records hold `id`, nullable `name`, `label`, `origin` (`host`/`agent`), `started_at` (ms), `rows`, `cols`, `attached`. No argv, cwd, activity, exit history or client identities.
- Attach over SSH exec without a PTY: `goblins terminal attach SESSION_ID TERMINAL_ID --snapshot --size ROWSxCOLS`. Same 4-byte length plus libghostty-vt snapshot as Main, then raw bytes. Keep stderr separate. Always pass the exact session ID and terminal ID, never names. This subcommand has no `--instance`; a different daemon instance rejects the old session ID, so invalidate selections on an instance change.
- One frontend per terminal, independent of Main. A second attach gets -32009; there is no automatic takeover. The Goblin can read and type at the same time.
- `terminals.resize {session, terminal, rows, cols}` (not `sessions.resize`). `terminals.detach` kicks the current frontend asynchronously. Leave by closing your own stream. `terminals.close` ends the process group for either origin when called by the Host.
- `terminals.create {session}` starts the sandbox shell in its working directory; it needs a running Goblin that allows exec. 16 per Goblin, then -32010.
- Exit: final output, then EOF; the record disappears. No status on the stream. Exit code and final text come only from `terminals.wait {session, terminal, exit: true}` started while the terminal is live, on a separate connection.
- Previews can show secrets typed in the terminal; they stay on the phone.

## 8. Acceptance checks

1. A Goblin with three shared terminals lists them on its Goblin screen with label, ID, origin, age and a preview. Two unnamed shells are told apart by their IDs.
2. Opening a free terminal attaches it; Back detaches and it keeps running (still listed, preview still updating).
3. Opening one attached in Emacs asks before taking over; Cancel leaves Emacs attached.
4. Close terminal on an agent-origin terminal shows the warning; Cancel keeps it; Close ends it and it leaves the list.
5. + New with an empty name creates "shell" and opens it; the amber note is shown.
6. Typing `exit` in a shared terminal shows Ended with the card. The grid's rows and columns stay the same through keyboard close and rotation, and no resize is sent.
7. Turning Wi-Fi off and on while attached shows Connection lost, then reattaches; it never shows Ended.
8. Restarting the Server drops the old terminals from the phone; nothing comes back after reconnect.
