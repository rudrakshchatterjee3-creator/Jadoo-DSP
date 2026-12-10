# HARD RULES

These are not preferences. They apply to every session, every agent and every
tool on this repo. If a rule seems to get in the way of a task, stop and ask the
user; do not work around it. They exist because each one was broken once and it
cost the user something.

## 1. Git: stage only what you changed

1. **Never run `git add -u`, `git add -A`, `git add .` or `git commit -a`.** Stage
   files by explicit path, one at a time.
2. Before every commit run `git status` and `git diff --cached --stat`. Every
   staged file must be one you changed in this task. Another process may also be
   editing this working tree: a modified file you did not touch is **not yours**.
3. If there are modified files you did not touch, **list them to the user and
   ask**. Do not commit, "clean up", revert or overwrite them.
4. Never touch `.gitignore`, `README.md`, `PRIVACY.md`, manifests, build config or
   `fastlane/` unless the task is about them. An unexpected diff there is a
   question for the user, not a commit.
5. Never stage or commit: keystores, `keystore.properties`, `local.properties`,
   `.env`, `.apk`, `.aab`, WhatsApp or other personal media, build output, tokens.
   If `.gitignore` stops ignoring one of these, say so; do not fix it silently.

## 2. Publishing: only on an explicit ask, in that turn

1. **Never commit, push, tag or release unless the user asks for that action in
   the current turn.** Approval for one does not cover the next.
2. **Never push to `master`, force-push, rewrite history, delete a tag, delete a
   release or replace a release asset** without a direct instruction naming that
   action. These are public and hard to undo; confirm the scope first.
3. On `master`, branch before committing.
4. Release rules: GitHub release, title `JadOO DSP vX.Y.Z`, asset
   `JadOO-DSP-release.apk`, body ends with `versionCode: N`. Signer SHA-256 must
   be `ddb8508b58375f4553ae593ba759a9edd960198cc0299abc0d686022540c36e7`; check it
   before publishing. Never publish a build that was not tested after its last
   code change.
5. **Hotfix tags use `-rN`** (`v1.6.9-r1`), with `versionName` equal to the tag.
   The updater reads `-hotfix` as the base version and never offers it.
6. If `gh` has to switch accounts to publish, switch back afterwards and say so.

## 3. The phone

1. Never send taps or swipes unless JadOO is confirmed in the foreground. Start
   it with `am start`, never `monkey`.
2. **Never uninstall, clear data, wipe or downgrade the app without the user
   saying so in that turn.** A downgrade needs a full uninstall and deletes the
   user's settings; ask, and confirm they have a backup.
3. Install only the build you just made and tested. Finish a sound or UI change by
   installing it and reading logcat for crashes.

## 4. Sound

1. Read `CLAUDE.md` engine rules and `docs/DSP_SOP.md` before changing anything
   that affects sound.
2. A voicing change needs the user's ears. Say what to A/B. Never claim "sounds
   better" untested. Never add gain after the limiter.
3. Text (help sheets, subtitles, README, `fastlane/`) must match what the DSP does.

## 5. Honesty

1. Report what was run and what was not. If a test, build or install did not
   happen, say so. Do not call something done that was not verified.
2. Own mistakes plainly and say exactly what went out and where.
3. Do not invent facts about audio, licenses or device behavior. Say "not checked".
