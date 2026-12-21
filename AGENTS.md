# AGENTS.md

Read `CLAUDE.md` first. It holds the board, the ship lane, the no-local-builds rule, the stack and the product rules for this repo.

- Never run Gradle, cargo, rustfmt or emulators on the VPS. GitHub Actions builds and tests everything.
- Zero code comments in `.kt`, `.kts` and `.rs` files: `node tools/check-no-comments.mjs --check`.
- Settled decisions: `.claude/reference/settled-decisions.json`.
- Verify a build with `.agents/skills/verify/SKILL.md`. Check the sync model with `.agents/skills/formal-verify/SKILL.md`.
