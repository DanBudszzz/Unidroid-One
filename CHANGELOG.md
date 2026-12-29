# Changes

## Alpha 46 (2026-12-29)

**A log of every start**
- Each start of a game has its own log: versions, phone and settings as they were for that run, a line with speed, memory, heat and sound every ten seconds, and everything that happened in between. The last five starts are kept. [What is in it](docs/REPAIRS.md#the-log-of-a-run)
- "Something is wrong" in the game's menu notes the moment with a picture. The game's page offers to report it later.

**Better reports**
- A report begins with what matters: what was wrong, how the run went, the errors and where they came from. Android's own log is in it too, so a game that breaks down says where.
- There is one ZIP for each run. Asking again gives the same file, not another copy.
- "Report it on GitHub" asks what was wrong and fills in the whole form. The same trouble with the same game has the same code in the title, and this page links such reports to each other.

**Repaired**
- A report named the version of Unidroid and the low-end mode of today, not those of the run it is about.

## Alpha 45 (2026-12-29)

**Sound made with FMOD Studio, Wwise and CRIWARE**
- Until now these games were silent. Unidroid plays their sound itself: music, voices and effects, loops, music that changes with the story, sound that comes from a place, volume sliders in the game's settings.
- Tried with real games: three with FMOD, one with Wwise, one with CRIWARE. Others can need more; a report helps.
- Left out for now: echo and other effects, FMOD's snapshots and programmer sounds, Wwise's rooms, MIDI and Opus files, CRIWARE's films (`.usm`) and packages (`.cpk`).

**Did it work?**
- After some minutes of play Unidroid asks once whether a game worked. "It works" opens the form on this page with the game, the phone and the versions filled in. Nothing is sent by the app.
- "Report it on GitHub" on the report page does the same for problems.

**Repaired**
- Games from Unity 5.5 drew parts with their own shaders in the wrong place or not at all.
- Fixes from this page can also bring the newest list of tested games.

## Alpha 44 (2026-12-29)

**For phones with little memory**
- Low-end mode, on by itself where it helps: pictures are packed while they load (a third to a half of the memory), surfaces are made when needed, the picture is 720p, tidying waits for quiet moments. [How it works](docs/LOW-END.md)
- Save battery: a still scene runs at 15 steps a second until something moves.

**Notices trouble by itself**
- Pink parts are repaired while the game runs. An empty or slow picture is noticed, and the next start tries another way. [How it works](docs/REPAIRS.md)
- A report with a picture is written when something goes wrong. It stays on the phone.
- "Get fixes" brings small signed repairs from this page without a new version of the app.

**Repaired**
- Games with one of Unity's newer render pipelines sometimes came up with parts missing, about one start in ten of the game where it was found. The cause was a table of the engine's that mixed up objects.
- Games with certain text fonts could not be made ready on Android 14 and older.
- A game that was updated in its folder to another Unity version is simply made ready again.

**Around the game**
- Games are added from RAR and 7z files too, also in several parts.
- Saves are copied after each time you play, can be put back, and can be brought in from a PC.
- Read lines again, larger, and look words up in another app. Not in games that draw their letters themselves, like CatSystem's.
- Quick save and quick load buttons, in games that have such a function.
- "About this game" no longer says that E-mote and Live2D characters are missing: they have been there since Alpha 37.

## Alpha 43
- New menu over a running game; a key editor that knows which keys a game listens to; every key arrives, also in games with the new Input System.

## Alpha 42
- The intro can be read. A game's title card can have any colour.

## Alpha 41
- Games nobody has tried: when one stops, Unidroid notes in what, runs it around that and remembers it. New library, new intro, light and dark.

## Alpha 40
- Films in games with linear colours are no longer pale; WebP; drag and menus in CatSystem games.

## Alpha 39
- Missing sound in games from Unity 2023.2 on; name fields; menus laid out for larger monitors.

## Alpha 38
- Repairs Alpha 37, whose games had white boxes and no characters on installed phones.

## Alpha 37
- E-mote characters, with a player of its own. Slow loops become machine code. Converted games take much less room.

## Alpha 36
- One engine for every Mono Unity game, with shaders translated on the phone. No runners to pick any more.
