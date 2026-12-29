# How Unidroid repairs games

Nothing here knows a game by name. Rules look at what went wrong, and what they decide is remembered for that game alone. Its
page in the app says what is different, and one tap takes it back.

## A game that stops or hangs

`native/src/watch.cpp` writes down what the game was doing: the library, the loop, the game's own functions. `player/Rescue.kt` takes
exactly that away and starts it again: a loop goes back to the interpreter, a function that stops the game is left out, a crash in the
graphics driver takes plain effects, too little memory turns on the stronger low-end mode. After 12 ways it is a case for a report.

## A game that runs but looks wrong

A tiny copy of the screen (240 × 135) is looked at ten times a second.

| Seen | Done |
|---|---|
| Pink | The phone refused one of the game's effects. Each effect in use is swapped for a plain one until the pink is gone; that takes a moment, and only that one stays swapped (`PcLow.cs`). |
| Black or white from the start | After 30 seconds the app asks; after 75 without a touch it starts the game another way. |
| Black or white later | The app asks once: it may be the story. |
| Too slow for half a minute | The next start draws a smaller picture. If that isn't faster, it is taken back. |

What it can't see: a character who should be there and isn't, or a wrong colour. For those there is "The picture looks wrong" in the
menu, and the report.

## The log of a run

Every start of a game gets a folder of its own, `Unidroid/native/<game>/runs/<when>`. Nobody has to switch anything on, and the last
five are kept.

- `run.txt` begins with what was true for that run: the versions of Unidroid and the engine, phone, chip, memory, settings, low-end mode and why.
- Every ten seconds comes a line with figures. From the app: pictures a second, how long the slow ones take, memory used and free, heat,
  the media volume. From the engine: the longest wait, how loud it was, how many sounds played, textures, errors so far.
- Everything that happens gets a line with its time: the first picture, a new scene, leaving the screen, Android asking for memory,
  something Unidroid noticed, and how it ended. If the game broke down, Android is asked for the reason afterwards.
- `engine.log` is what the engine and the game wrote, `android.log` what Android did, with the calls that led to a crash.

"Something is wrong" in the menu over the game adds a line with what the player chose, and a picture of that moment.

## Reports

When one of these happens, a ZIP with the logs and a picture goes into *Downloads › Unidroid reports*: once for each kind of trouble,
never more than ten, and never sent anywhere. A switch turns it off. It holds the last run and the two before, to compare; asked for
twice, it is the same file.

*Report it on GitHub* opens the form with everything filled in that is needed to see what it is about. Folders on the phone are left out
of it, except for the end of a path. The title has a code, such as `U-K3F9QA`, made of the game, what is wrong and, for a game that stops,
the place in the code. The same trouble has the same code on every phone, and a small [workflow](../.github/workflows/same.yml) links
such reports. They all stay open: which phones have it and which don't is often what leads to the cause.

## Fixes from this page

Most repairs are changes to one library, the engine bridge. The app can fetch a new one by itself:

- [`fixes/fixes.json`](../fixes/fixes.json) says what the newest fix repairs, for which versions of the app it is made, and the SHA-256 of its files.
- `fixes.json.sig` is an ECDSA P-256 signature of that file. The app has the public key and takes nothing else.
- It looks once a day, unless that is switched off, by fetching those files from GitHub. It sends nothing.
- "Take this fix back" returns to what the app brought along. A new version of the app replaces a fix.

`tools/make-fix.sh` builds and signs one.
