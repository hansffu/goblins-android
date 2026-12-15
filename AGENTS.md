Unless a role or user instruction says otherwise, the raid owner delegates Android emulator work to one dedicated goblin per raid.
That goblin keeps one emulator running and gives each testing session exclusive access until it finishes.

Build for one person using a Galaxy S26 Ultra. Choose the simplest implementation that supports everyday use. Skip speculative edge cases. Prioritize broken workflows, data loss and actions affecting the wrong target.

The raid owner sets the scope before implementation. Aim for one consolidated review and one focused verification. Recheck only affected flows and screens. After three rounds, stop the review loop. The raid owner decides whether to drop unnecessary work or clarify a gap in the spec before proceeding.

Keep one Claude Opus goblin at medium effort named `design-ux` in the designer role across tasks. Consult it on design and UX before implementing each step. Send it the emulator screenshots for the current build through Goblins messaging using shared file paths. After visual changes, send updated screenshots for another review. The raid owner checks for explicit design approval before accepting each UI task, alongside the fresh code review.
