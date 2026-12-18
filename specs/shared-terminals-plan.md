# Shared terminals implementation plan

**Implementation authorized on 18 December 2026.** The Human approved [Bogsnout’s design](shared-terminals-proposal.md) on 18 December 2026. Its screenshots and acceptance checks guide this work on the Galaxy S26 Ultra.

## Scope

The Goblin screen is the only place to choose a shared terminal. The existing Terminal button opens Main. Back and Detach leave the program running. The Human can end a shared terminal of either origin after confirmation. Main never offers Close.

The backend owns all session and terminal state. Keep the current selection, previews and final frame in memory only while needed. A new server instance invalidates the old selection, pending dialogs and operations. Show fresh backend state. Never persist, restore or recreate a terminal on the phone.

## Recommended defaults for review

- Keep the header and **+ New** at zero for running Goblins. Hide the section when the Goblin stops.
- At 16, disable creation and show “Close one first” beside the limit. A disabled button cannot explain the limit when tapped. Also handle a server refusal if the list changed.
- Load rows immediately. On screen entry or return, fetch the last two recent lines once per terminal and display the last nonempty line. Do the same for newly appearing IDs. Skip failed or stale results. Avoid polling, logging or storing previews because they may contain secrets.
- Use “Its program exited.” Skip the separate live wait connection for exit codes.

## Development and review

The raid owner starts one fresh Codex Goblin with `model=gpt-6.3-astra` and `effort=medium`. This Goblin owns all four phases on one feature branch, including tests, documentation and any fixes after review or verification.

Give the implementer the starting commit, AGENTS.md, this plan, the approved proposal and its screenshots. The implementer reports the full commit range, checks and outstanding issues to the owner through Goblins and stays available for fixes.

Once the feature is ready for review, the owner starts one fresh Claude Goblin with `model=opus` and `effort=medium` for an independent review. The existing emulator Goblin handles device verification.

## Work sequence

### 1. Server state and terminal operations

Use the generated Host protocol to expose session terminal records through ConnectionManager and the running Goblin model. Define the shared target by server entry, instance, exact session ID and terminal ID. Implement list, preview, create, resize, explicit detach and close using the shared terminal RPCs. Recheck the connection and target before writes and discard late results from superseded connections. Never resolve by name or silently fall back to Main.

Extend the fake server for independent terminals, termination and restart. Cover duplicate IDs across hosts and sessions, stale actions and isolation between siblings in JVM tests.

### 2. SSH attachment and live session

Carry the target through TerminalPage, TerminalTarget, TerminalSession and the SSH transport. Keep Main’s existing path intact. Reuse SSH exec without a PTY, separate diagnostics and the snapshot decoder. Shared attach uses `goblins terminal attach SESSION_ID TERMINAL_ID --snapshot --size ROWSxCOLS`. Only Main passes `--instance`. Respect the shared grid limit of 500 per dimension.

Expose busy status and require explicit confirmation for takeover. Request detach only once and allow the old stream to release. If another client wins, report busy. On leaving, release only the phone’s stream. Test command construction, routing, takeover races and stream release.

### 3. Goblin screen and live terminal controls

In GoblinScreen, place TERMINALS · N between Open and Resolved. Show label, ID, origin, age, preview and OPEN ELSEWHERE. Use the approved optional-name rules and amber warning about the Goblin’s access. Create the default shell once and open the exact returned ID. If the response is lost, refresh the list before offering any new action. Never retry creation automatically.

Reuse TerminalScreen and TerminalSession for the shared title, subtitle, keyboard, grid and controls. A busy terminal requires explicit **Detach and open**. Cancel leaves the other client connected. Use the takeover flow from phase 2. On Back, Detach or backgrounding, release only the phone’s stream.

Put **Close terminal…** last in the shared menu, in red. Confirm the label and ID, adding the warning for Goblin-created terminals. Cancel leaves the program running. A successful close request can precede disappearance, so wait for backend confirmation. Keep the list free of destructive actions.

Add focused UI tests for proposal checks 1–5 and Main’s unchanged controls.

### 4. Exit, reconnection and the frozen grid

Drain final output on stream end, stop input and resizing, and check the exact target against a fresh backend list. Keep the following outcomes separate.

| Evidence | Phone behaviour |
| --- | --- |
| Network loss or failed refresh | Show Connection lost. Recheck when connected. |
| Same instance, terminal present and free after interruption | Reattach with a fresh emulator. Never replay input. |
| Terminal attached elsewhere | Show the busy state. Require confirmation before takeover. |
| Fresh list confirms the program is gone | Show Ended with the dimmed final frame and Back card. |
| Goblin stopped or server instance changed | Remove stale targets and return to current backend state. |

The Ended card replaces the key row and Keyboard/Paste controls at exactly their combined height. Freeze the last grid dimensions before dismissing the keyboard. Rotation and keyboard changes must neither reflow the frame nor send a resize. Retain the frame only until leaving the screen.

Add tests for proposal checks 6–8, including resize call counts. Update the affected user documentation and spec 04’s named-terminal exclusion.

## Acceptance

Opus reviews the full commit range in one pass, including both UI phases. The owner checks the findings before accepting either UI phase and routes any fixes to the same Astra implementer. Use the raid’s dedicated emulator for one focused verification against [the eight design checks](shared-terminals-proposal.md#8-acceptance-checks). Include a Main regression check and verify that closing or resizing one terminal leaves its siblings untouched. Assert unchanged grid dimensions and zero resize calls after exit.

Use a disposable shared shell on a test Host for the real SSH snapshot and Emacs takeover check when available. Simulate restart in the fake server to avoid stopping live Goblins. Record any unverified transport behaviour explicitly. Recheck only affected flows after fixes, with at most three review rounds.
