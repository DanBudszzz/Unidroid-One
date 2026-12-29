# Helping

**A game works.** [Tell others](../../issues/new?template=game-works.yml): which one, how far, on which phone. After a check it goes into the
[list](docs/TESTED-GAMES.md), marked as reported by a player.

**A game doesn't work.** [Open an issue](../../issues/new?template=game.yml) with the report from *Downloads › Unidroid reports* and one sentence about what you saw. Issues
are public, and the report shows your phone's model, the game's folder and usually a picture of the last scene. Please don't attach the game or parts of it.

**Code.** Three rules:

1. *No fix for one game.* What helps one game has to be written so that it helps every game with the same trouble.
2. *Nothing that belongs to others:* no SDK files, no game files, no decompiled code. Libraries only with a licence that allows it, named in the app.
3. *Slow phones count.* Say what a change costs in memory and time. Tests on a PC prove little about a phone.

Run `./gradlew testDebugUnitTest` before you send something.
