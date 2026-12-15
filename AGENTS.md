Unless a role or user instruction says otherwise, the raid owner delegates Android emulator work to one dedicated goblin per raid.
That goblin keeps one emulator running and gives each testing session exclusive access until it finishes.

Keep one Claude Opus goblin at medium effort named `design-ux` in the designer role across tasks. Consult it on design and UX before implementing each step. Send it the emulator screenshots for the current build through Goblins messaging using shared file paths. After visual changes, send updated screenshots for another review. The raid owner checks for explicit design approval before accepting each UI task, alongside the fresh code review.
