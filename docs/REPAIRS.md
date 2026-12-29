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

## Reports

When one of these happens, a ZIP with the logs and a picture goes into *Downloads › Unidroid reports*: once for each kind of trouble,
never more than ten, and never sent anywhere. A switch turns it off.

## Fixes from this page

Most repairs are changes to one library, the engine bridge. The app can fetch a new one by itself:

- [`fixes/fixes.json`](../fixes/fixes.json) says what the newest fix repairs, for which versions of the app it is made, and the SHA-256 of its files.
- `fixes.json.sig` is an ECDSA P-256 signature of that file. The app has the public key and takes nothing else.
- It looks once a day, unless that is switched off, by fetching those files from GitHub. It sends nothing.
- "Take this fix back" returns to what the app brought along. A new version of the app replaces a fix.

`tools/make-fix.sh` builds and signs one.
