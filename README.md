<p align="center"><img src="docs/logo.png" width="112" alt=""></p>

# Unidroid One

**Read Unity visual novels for Windows on an Android phone.** Download the PC version, add it, press Play.

One Unity engine is built into the app and fits itself to games made with any Unity version from 5.5 to 6. There is no PC
emulation, no engine to pick and nothing else to install: the game's own C# code runs on a phone build of Unity.

<p align="center"><img src="docs/screens.webp" width="720" alt="The library with a story to continue, the low-end mode sheet, and the library in dark colours"></p>
<p align="center"><sub>The stories shown are made up.</sub></p>

## Using it

1. Add a game: Unidroid finds the ones on your phone by itself, as a folder or still in a **ZIP, RAR or 7z** file.
2. It is made ready once, by itself. Tap **Start**.
3. From then on the library opens on the story you left. **Continue** goes on.

| | |
|---|---|
| **Low-end mode** | On by itself where a phone needs it. Pictures are packed while they load, so games need a third to a half of the memory. [How](docs/LOW-END.md) |
| **Repairs itself** | A game that stops, hangs, stays black or comes out pink is run another way, around what went wrong. [How](docs/REPAIRS.md) |
| **Fixes without a new app** | Small signed repairs from this page, fetched by the app. [How](docs/REPAIRS.md#fixes-from-this-page) |
| **Saves** | Copied after each time you play, found again after a reinstall, and brought in from a PC. |
| **Reading** | Read lines again, larger, and hand a word to a dictionary or translator on your phone. |
| **Buttons** | Any key a PC game wants, where you want it. The app knows which keys a game listens to. |

## What runs

- ✅ Windows games whose code is .NET (**Mono**: there is a `Game_Data/Managed` folder with `Assembly-CSharp.dll`), Unity 5.5 to 6.
- ✅ The game's own shaders, translated from Direct3D to OpenGL ES on the phone.
- ✅ Live2D Cubism 3 to 5 and E-mote characters, Spine, Naninovel, Utage, Fungus, Yarn, Ink.
- ✅ Films in H.264, H.265, VP8 and VP9. Japanese, Chinese and Korean encodings and fonts.
- ✅ Sound made with FMOD Studio, Wwise or CRIWARE, played by Unidroid itself. Echo and other effects are left out.
- ⚠️ Films played with CRIWARE or AVPro Video are skipped.
- ⚠️ HDRP games may look dark or incomplete. Linux and Mac builds lack their shaders: take the Windows version.
- ❌ **IL2CPP** games (`GameAssembly.dll`): PC machine code, there is no C# left to run.
- ❌ Unity 5.4 and older, Unity Entities, copy protection, online logins.
- ❌ Not Unity at all: for Ren'Py, KiriKiri, RPG Maker, TyranoScript and NScripter the app says which player runs them.

Which games were tried, and how far: [docs/TESTED-GAMES.md](docs/TESTED-GAMES.md).

## Did your game run?

Both answers help, and [there is a form for each](../../issues/new/choose).

- **It works.** Say how far you got and on which phone. After a check it goes into the list above, marked as reported by a player.
  Phones with a Mali chip or from MediaTek are especially welcome: none has been tested here yet.
- **It doesn't.** Open the menu over the game and choose *Something is wrong*, or later *Report a problem* on the game's page. The form
  comes filled in, and the report with the log and a picture is in *Downloads › Unidroid reports*. Attach it. Nothing is ever sent by itself.
  Somebody reported the same already? Send yours too: another phone is another clue, and equal reports are linked to each other.

Issues are public. A report shows your phone's model, the folder the game is in and usually a picture of the last scene, and it may
name other games you opened in Unidroid. There are no game files and no saves in it.

## Building

The engine isn't in here: an APK with it contains Unity's player, which isn't ours to hand out. That is also why there is no
ready-made APK on this page. See [docs/BUILDING.md](docs/BUILDING.md).

```sh
./gradlew testDebugUnitTest   # the tests need no engine
./gradlew assembleRelease     # with an engine APK in app/src/main/assets/engine/
```

## What is where

```
app/       the Android app (Kotlin, no UI library)
  core/ io/ library/    finding, unpacking and remembering games; saves
  assets/ hybrid/       converting a game's data, settings and shaders for the engine
  player/               a running game: menu, buttons, low-end mode, what to do when it stops
  updates/              fixes from this page
native/    C and C++: shader translation, packed pictures, E-mote and Live2D characters, sound, machine code for slow loops
tools/compatibility-packs/engine-bridge/   C# loaded before the game: everything a game's Unity version has and the engine lacks
tools/hybrid-runner/                       the Unity project the engine is built from
fixes/     what "Get fixes" in the app fetches
docs/      how it all works
```

Start with [docs/HOW-IT-WORKS.md](docs/HOW-IT-WORKS.md). Changes are listed in [CHANGELOG.md](CHANGELOG.md).

## Made with

HybridCLR, Mono.Cecil, Mono's class libraries, HLSLcc, PurismCore, GeMote (MIT) · etcpak, libwebp, MoonSharp, Vorbis and Ogg (BSD 3-clause) ·
vgmstream, wwiser (ISC) · FModBankParser (Apache 2.0) ·
bcdec (MIT) · libarchive (BSD 2-clause) · XZ Utils, XZ for Java (0BSD) · Kotlin, AndroidX Annotation, libc++ (Apache 2.0).
Their licence texts are in [`app/src/main/assets/licenses`](app/src/main/assets/licenses) and in the app.

No licence has been chosen for Unidroid's own code yet; the parts named above keep theirs.

Unidroid is not connected with Unity Technologies or with the makers of any game. Only run games you own.
