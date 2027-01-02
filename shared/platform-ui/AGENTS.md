# Shared code: both apps use this

This module is part of the platform (`shared/platform.md`): the TV app (`tv/`) and the Music app
(`music/`) are both built on it. A change here changes both apps, even when you were asked about only
one of them.

- Change it only when the task needs it, and say in your answer that you changed shared code.
- Read `shared/platform.md` first; keep its notes for this module current in the same commit.
- Before committing, build both apps:
  `./gradlew :tv:assembleRelease :music:assembleRelease`
- Name the commit "Platform: ...".
