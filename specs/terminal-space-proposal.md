# Terminal: keyboard resize, full screen and rotation

The Human agreed this design on 17 December 2026. It follows up on [terminal-design-proposal.md](terminal-design-proposal.md) and changes three things there: what happens when the keyboard opens, a new full screen mode, and landscape. The [private design canvas](https://claude.ai/artifact/86RUTRwfB1VewGyCMSn2Pu) has it on the page "Keyboard, full screen and rotation". The screenshots below are rendered from that page.

*Decided* marks the Human's decisions. *Default (designer, 17 Dec)* marks details settled from the design, to revisit in the task.

## 1. Problems the Human reported

- The Terminal keeps its size when the keyboard opens, so the program's input line is sometimes visible and sometimes hidden behind the keyboard. The Human has to drag to find it.
- Sometimes they want more room for the Terminal.
- They want to use it in landscape.
- Gboard shows its incognito look in the Terminal, and its toolbar row takes space.

## 2. Keyboard open: resize the Terminal

![Keyboard open, grid resized](screenshots/terminal-keyboard-resized.png)

- *Decided:* when the keyboard opens, resize the remote Terminal to the rows that fit above the key row. When it closes, resize back. There is no toggle.
- Only the number of rows changes; columns stay the same.
- Send one resize after the keyboard finishes animating, using the existing 300 ms debounce and the rule of one `sessions.resize` at a time. A keyboard that opens and closes quickly sends nothing.
- The program then draws its own input line at the bottom, just above the key row.
- *Default (designer, 17 Dec):* the Human worried that some programs refuse a terminal that is too small. If fewer than 12 rows fit, keep the previous row count (12 on a fresh attach) and show "Too short to resize · drag down for the top rows". Zoom and rotation still update the columns. With unchanged columns, send no resize below the floor.
- *Default (designer, 17 Dec):* after each resize, show the new size (for example `54 × 27`) for about 1.5 s in a small chip in the grid's top-right corner. That makes a complaint from a program easy to explain.
- This replaces "Opening or closing it keeps the remote dimensions unchanged" in terminal-design-proposal.md section 3 (Live screen), and acceptance check 4's "Verify keyboard changes send no resize".

Today `TerminalScreen.kt` sizes the grid against the closed window (`currentWindowMetrics` minus the system bars), because `AppNavHost` consumes `safeDrawing`, including the IME. Size it against the space actually available instead, and resize when the IME inset settles.

## 3. Full screen

![Normal, with the full screen button](screenshots/terminal-normal.png) ![Full screen](screenshots/terminal-full-screen.png)

- *Decided:* add a full screen mode. Enter it with a new button in the top bar, between **Live** and the overflow menu.
- Full screen hides the status bar and the navigation bar using Android's immersive mode, where swiping from an edge shows the system bars for a moment. It also hides the app's top bar, the key row and the Keyboard and Paste buttons. The grid fills the screen, with a small margin and no outline.
- *Decided (the Human's suggestion):* the keys sit behind one round button over the grid:
  - 52 dp, semi-transparent, with a green outline, and a green dot while the Terminal is Live.
  - Drag it anywhere. It snaps to the nearest side edge, stays clear of the gesture areas, and remembers its position.
- Tapping the button opens a key pad next to it, on whichever side has room. The pad holds Esc, Tab, ⇧Tab, Ctrl, PgUp, PgDn, the arrows, Enter, and three tools: Keyboard, Paste and Exit (full screen). It stays open for repeated key presses. Tapping outside it or tapping the button closes it.
- Tapping the grid opens the keyboard, as today. With the keyboard open, the button stays above it, and the Terminal resizes as in section 2.
- Back, in this order: close the key pad, then the keyboard, then leave full screen, then leave the Terminal (which detaches, as today).
- State notices (connecting, connection lost, stopped, errors) still show over the grid.
- *Default (designer, 17 Dec):* full screen lasts until the Human exits, or until they leave the Terminal screen. It isn't remembered for the next visit.

![Key pad open](screenshots/terminal-full-screen-keys.png) ![Full screen, keyboard open](screenshots/terminal-full-screen-keyboard.png)

## 4. Rotation and landscape

![Landscape](screenshots/terminal-landscape.png)

![Landscape with keyboard](screenshots/terminal-landscape-keyboard.png)

- The app doesn't lock rotation today. The manifest sets no `screenOrientation`, so the app follows the phone's auto-rotate setting. With auto-rotate off, the Human never gets landscape unless they tap Android's rotate suggestion.
- *Decided by the Human, 17 Dec:* Terminal follows system auto-rotate, like the rest of the app. Leave orientation under Android control.
- Landscape always uses full screen, with the key button, because the top bar and key row would take too much of the height. That gives about 118 × 21 at 11 sp.
- In landscape, the keyboard leaves about 8 rows. That's below the 12-row floor, so the Terminal keeps its row count and pans, with the hint shown.
- After rotating, send one resize once the layout settles, as today. Rotation keeps the attachment and restores the prior portrait mode on return.
- In landscape, omit Exit from the keypad. Once the keypad and keyboard are closed, Back leaves Terminal and restores the system bars.

## 5. Gboard incognito and toolbar

- The incognito look comes from the app: `TerminalGrid.onCreateInputConnection` sets `IME_FLAG_NO_PERSONALIZED_LEARNING`.
- The input type is already `TYPE_TEXT_VARIATION_VISIBLE_PASSWORD | TYPE_TEXT_FLAG_NO_SUGGESTIONS`, which already stops suggestions and usually keeps Gboard from learning. So removing the incognito flag should bring back the normal look without Gboard learning commands.
- Test it on the phone: drop `IME_FLAG_NO_PERSONALIZED_LEARNING` and check whether Gboard still offers suggestions or learns.
- An app can't reliably hide Gboard's toolbar row. Worth one try on the phone: `TYPE_NULL`, which sends plain key events. Some keyboards then show a smaller strip. Keep it only if typing, Backspace and paste still work.
- Keep `IME_FLAG_NO_EXTRACT_UI`. It stops the keyboard from taking over the whole screen in landscape.

## 6. Acceptance checks

1. Open the keyboard at the Claude Code prompt. The input line shows directly above the key row, and the corner chip shows the new size. Close the keyboard: one resize back.
2. Open and close the keyboard quickly: no resize is sent.
3. In landscape, open the keyboard. With unchanged width, the size stays the same, the hint shows, and dragging shows the top rows. Zoom or rotate with the keyboard open. If fewer than 12 rows still fit, verify one settled resize to the new columns with the previous row count.
4. Enter full screen. The system bars, top bar and key row disappear. Drag the key button to the other side; it snaps there and stays after the pad opens and closes.
5. In full screen, press Back with the pad open, then with the keyboard open, then once more. Each press closes one thing in that order, and only the last one leaves full screen.
6. With auto-rotate off in portrait, turning the phone leaves Terminal in portrait. With auto-rotate on, rotate into landscape. Terminal enters full screen, keeps its attachment and sends one settled resize. Rotate back and verify portrait controls return if full screen was off before rotation.
7. Gboard no longer shows the incognito look and offers no suggestions.
