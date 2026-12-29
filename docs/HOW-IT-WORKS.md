# One engine for every Mono Unity game

Unidroid ships one Unity engine (2021.3.29f1, ARM64, IL2CPP player with the HybridCLR interpreter) and runs any
Windows game whose code is .NET (Mono) on it, whatever Unity version it was made with. Nothing is specific to a game,
and there is no runner to pick. There is no PC emulation: the game's own C# code runs on a phone build of Unity.

## How a game of another version gets to run

**Data.** Prepare writes every data file into an Android asset bundle *with type trees* (`TypeTreeGen`, `EngineTrees`):
Unity's own classes from the layouts of the game's version, script classes computed from the game's DLLs. With type
trees the engine converts older and newer data by itself. Audio mixers can't be converted that way and are rewritten
(`DataUpgrade`).

**Settings.** Tags, layers, input axes, physics, quality and player settings are taken from the game and written into a
small `player.apk` that stands in for the engine's own settings (`GameSettings`).

**Code.** The engine bridge (`tools/compatibility-packs/engine-bridge`) is loaded before the game's code. Where the game
names an engine class or function this engine doesn't have, the bridge copies it from the game's own `UnityEngine*.dll`,
with everything it needs. What can't be copied (native engine code) logs once and returns a default value.
Every changed DLL is written through `Bridge.Save`. A short jump reaches 127 bytes and Cecil doesn't notice when inserted
code makes the way longer; the jump then lands in the middle of another instruction and the interpreter overwrites memory.
Longer functions therefore get the long form of all their jumps.

The classes the bridge copies go into a library of their own (`U1__`), which is loaded before the game's. HybridCLR asks
for the types of all fields, parameters and results at that moment, so `ComeFirst` replaces the game's own classes there
by `object` and its enums by numbers. Code is only read when it runs and stays as it is.

Fields that engine classes got after 2021.3 are kept in a table beside the objects (`Side`). It isn't a `ConditionalWeakTable`: the
engine's sometimes keeps the entry of an object that is gone, and a new object at the same address then gets memory that has
long been somebody else's. It showed as one failed start in ten, with "Dictionary can't be cast to Dictionary".

Two smaller differences between the versions and platforms: until 2022 many engine functions belonged to an object that
now take its address (`AddressOf`), and `Assembly.GetReferencedAssemblies` fails on the phone when one of the libraries
is missing, which stopped the Input System (`PcNames.GetReferencedAssemblies` reads the file instead).

**Shaders.** A Windows build has Direct3D 11 programs only. `ShaderTranslator` rewrites each Shader object in the engine's
own layout with OpenGL ES programs. The translation itself is Unity's HLSLcc (`native/hlslcc`, MIT) with the glue in
`native/src/shader.cpp`. Three things cost the most time to find:

- The converter needs a name table that Unity strips from builds; it is rebuilt from the parameter lists.
- Direct3D counts depth the other way round. The camera matrices are turned into Direct3D's when a vertex program starts
  and the result back into OpenGL's when it ends, so that fog and screen positions mean what they meant on the PC.
- Every texture must say `UNITY_LOCATION(n)`, with the same n in both halves and in the parameter list. The engine uses a
  texture's *position in the program* as its slot. Left open, the driver picks numbers like 181, the engine logs
  `OpenGL Error: Invalid texture unit!` and skips the object.

**Render pipelines.** URP and LWRP are C# code inside the game. Prepare lists the pipeline assets as bundle entries
(`unidroid/pipeline`, `unidroid/pipeline/<quality level>`) and the bridge sets them before the game starts
(`GameStart.cs`). A pipeline that fails 60 frames in a row is switched off and the engine's stand-in shaders take over.

Preparing translates up to six programs at once; the results are put away in the same order every time, so the outcome
doesn't depend on the phone. Android's allocator serves two threads side by side unless told otherwise, which made six
threads slower than one (`guard::ready` in `shader.cpp`).

**Compute programs** aren't translated, so games are told the phone has none (`PcDevice`). Unity's packages then take
their other way; with a yes they fail in the middle, and URP 6000.7 takes the whole picture down with them.

**Shader.Find.** On a PC every shader answers to its name. Each translated shader is a bundle entry
(`unidroid/shader/<name>`), loaded when the game first asks for it.

Games of the engine's own version get their shaders and pipeline the same way, unless a compatibility pack made for that
very game is switched on. Then the bridge stays out and the pack works as it was tested.

## What visual novels need

- **Names and files.** Windows ignores capital letters and accepts `\\`; every path a game opens goes through one helper
  (`PcFiles`): the exact path, then an index of the game's files, then a search of the folder.
- **Old text.** Shift-JIS, GB2312, Big5, EUC-KR and Windows-1252 are there from the start (`PcEncodings`). Unmarked text
  is read as strict UTF-8 first and in the PC's code page only if that fails.
- **Fonts.** MS Gothic, Meiryo, Yu Gothic, SimSun, Arial and so on lead to the phone's own fonts (`PcFonts`).
- **Videos.** H.264, H.265, VP8 and VP9 play. Any other counts as finished at once, so an intro never blocks the title
  (`PcVideo`). The engine was built for "Gamma" colours, and its film shader leaves out a conversion that games with "Linear"
  colours need: films looked pale. Such a game gets the shader with that conversion (`GameSettings.linearFilms`).
- **Sound set in the editor.** Since Unity 2023.2 a sound source keeps its sound in `m_Resource`; `m_audioClip`, which the
  engine reads, is still there but empty. Prepare copies the link over (`DataUpgrade.SOUND`). A field that stays under its old
  name but is no longer used shows up neither in a comparison of names nor in the log: the music was simply missing.
- **Live2D** (Cubism 3 to 5, `.moc3`) runs on PurismCore (`native/purismcore`, MIT), which answers the same calls as
  `Live2DCubismCore.dll`. Cubism 2 (`.moc`) is another interface and isn't covered.
- **E-mote** (`.psb`, `EmotePlayer*.dll`) is Unidroid's own player, `native/src/emote.cpp`. The game's C# part stays as it is:
  each frame it asks for a list of commands (mesh, picture, blend mode, mask) and makes Unity meshes of it. The file format
  is known from GeMote (MIT); nothing comes from M2's library. Hair, bust and clothes swing by formulas for which the resting
  state saved in each file stands still. The number `scale` in a file only counts after `SetAsOriginalScale(true)`. Not
  there: pictures shifted for 3D screens and recorded call lists. Neighbouring parts with the same picture and blend mode
  go out as one mesh, because the game handles each mesh in interpreted code.
- **WebP** (`libwebp.dll`) is Google's own library, built for the phone (`native/libwebp`, BSD). The way there is general:
  `PcNative` names the twin of a PC library, and `unidroid_call` passes on any function that takes and gives only numbers and
  addresses, up to 16 whole ones and 8 fractions.
- **"You are in front."** On a PC every object of the first scene hears `OnApplicationFocus(true)`. Here the engine had the
  focus long before the game was loaded, so it is said again (`FirstWords`). CatSystem's games read no mouse without it.
- **Mouse or touch.** A game that knows both gets only a mouse, like on the PC it was made for.
- **.NET functions inherited from a base class** are looked for in the class itself by the interpreter; `PcInherited` names
  the one they are really in (protobuf-net asks "of TypeInfo" what belongs to `Type`).
- **Other native add-ons** answer every call with zero, so what they do is missing but the game goes on (`PcNative`).
- **Spine, DOTween, Ink, Yarn, Utage, Naninovel, Fungus** are C# in the game's own folder and need nothing from here.
- **Finger as mouse** and the game's own picture shape are settings of each game (`FingerMouse`, `GameFrame`).
- **Typing.** "Done" on the phone's keyboard counts as the Enter key and as "Submit" for one frame (`PcKeys`), because
  many name fields wait for Enter. Up to Unity 2019 every `Graphic` brought its `CanvasRenderer` along; the engine's
  doesn't any more, and TextMeshPro's name field broke without it. The bridge gives it back (`Drawn`).
- **Touch on menus.** A scene whose input module is missing (VR kits, parts only a PC has) gets the standard one
  (`GameStart.Fingers`). A menu laid out in fixed pixels for a larger monitor is scaled down when no button of it can be
  reached (`PcMonitor`).
- **Downloads.** A game can be added as the ZIP, RAR or 7z file it came in, also in several parts. File names in Japanese and
  Chinese ZIPs are read in the code page they were written in (`GameZip`). RAR and 7z go through libarchive
  (`native/src/archive.c`, `GameArchive`); a password is the one thing that has to be taken off on a PC.
- **Reading again.** `PcRead` in the bridge watches the game's text objects (UI Text, TextMesh Pro) and picks out the one that
  tells the story: long, changing, shown a while. Its lines go to the app, with the name beside them. A game that draws its
  letters itself, like CatSystem's, has no such object, and then the page stays empty.
- **Quick save and load.** `PcQuick` looks for a function of the game that is called so and needs nothing. Where there is one the
  menu has the button; the game does the saving, with its own rules about when it is allowed.

- **.NET-named libraries of a game** (`Microsoft.Maps.Unity`): the engine takes such a name for its own and skips the DLL, so the
  bridge loads it, under the stand-in name that the game's scenes and other DLLs ask for (`Defaults.Named`).
- **The built-in font** is called `LegacyRuntime.ttf` from Unity 2022.2 on; the engine here knows it as `Arial.ttf` (`PcResources`).

## Phones with little memory

See [LOW-END.md](LOW-END.md): pictures are packed on their way to the graphics chip.

## Speed on slow phones

The engine reads a game's C# instruction by instruction, some fifty times slower than machine code. What stops
a novel for seconds is almost always a loop over every byte of a file: unpacking, decoding, checking.

- **Machine code for loops.** While a game is patched, `PcLoops` in the bridge picks out the functions that are only
  arithmetic in a loop, with all they call, and writes them down; `native/src/loops.cpp` makes ARM64 code of each the first
  time it is called. This is about the shape of a function, not about its name or game. The original stays beside it. If a
  game can't be patched with loops, it is patched again without them (`EngineBridgeModule.Settle`).
- **Smaller bundles.** Converted bundles are packed with LZ4 in blocks of 128 KB (`Lz4.kt`, `UnityWriter.kt`): less to
  read from slow storage, and a fraction of the room. Films stay unpacked, the player needs them in one piece.
- **Nothing copied that needn't be.** A picture, sound or film that lies unpacked in one of the game's bundles stays there;
  the converted bundle names the file and the place in it (`InPlace.kt`). This needs a bundle whose blocks aren't packed and
  a format phones can read. Prepare writes down size and date of every file it used; if one is
  different at the next start (an update, a translation), the game is converted again by itself (`GameFiles.kt`).
- **Room.** A second, older conversion is only kept if it could still be played and 8 GB are free (`PreparedStore`).
- **Measuring.** Two things mislead: a run on fast cores, and averages. Pin the engine to the slowest cores, hide the
  texture formats only some GPUs have, and count the stops above 0.1 s. That stands in for a slow phone but isn't one.

## When a game nobody has tried stops

[REPAIRS.md](REPAIRS.md) has the overview; these are the parts for a game that stops or hangs.

- **What happened is written down.** `native/src/watch.cpp` notes a crash with the library, the machine-coded loop and the
  game's own functions it was in (`stopped.txt`). If no picture comes for a while, the same is noted a few times in a row:
  what is there each time is what the game hangs in (`stuck.txt`). Android's own record covers what a program can't note
  about itself (killed for memory).
- **What to do is decided by rules, not by the name of the game** (`player/Rescue.kt`): a loop goes back to the interpreter;
  the function that stops the game is left out and gives nothing back; a crash in the graphics driver takes plain effects, then
  the simple way of drawing; too little memory leaves out loading ahead and turns on the stronger low-end mode. During the start a crash would come back each time, so
  the change is made and the game starts again at once. Later on it may have been chance: a part of the game is only left out once it has
  stopped there twice. After 12 ways it is a case for a report.
- **The choice stays with the game** (`ways.txt`, read by `PcWays` while the game's DLLs are patched). The game's page says in
  words what is different and takes it back. A new version of Unidroid starts every game the normal way again.
- "Start it another way" on the loading screen asks for the same when the picture is wrong but nothing has stopped.

## Sound made with FMOD Studio, Wwise or CRIWARE

These games don't use Unity's own sound. They bring a library made for Windows, which can't run on a phone, and files only that library reads.
`libunidroidsound.so` (`native/src/sound`) takes its place:

- The bridge sends the game's calls to it (`PcLibraries` in `PcNative.cs`). FMOD's and CRIWARE's functions are found by name. Wwise's names differ
  between versions, so all values of a call are laid in one row and the function is found by its name and the kinds of its values.
- A function it doesn't have answers 0, and the game goes on.
- `bank.cpp` and `wwbank.cpp` read the files that say what an event does: which sounds, by chance or in turn, when to loop, how a value changes
  the volume, how one piece of music goes over into the next. `fmod.cpp`, `wwise.cpp` and `cri.cpp` play that.
- `mixer.cpp` decodes on a thread of its own and mixes everything into one stream for Android. A minute of music takes about a quarter of a
  second of work on the phone it was measured on.
- The decoders in `native/decoders` are the needed part of vgmstream, vorbis and ogg. Lists of games' keys are not in it: a game that
  scrambles its sound gives the key itself.

A test program can record what is heard: with `UNIDROID_SOUND=<file.wav>` set, the mix goes there and not to the speaker.

## What does not work

- Games built with IL2CPP: there is no C# left to run, only PC machine code.
- What native Windows plugins do (`.dll` files that aren't .NET), copy protection, anti-cheat, online logins.
- Of sound made with FMOD Studio, Wwise or CRIWARE: effects such as echo and filters, FMOD's snapshots and programmer sounds, encrypted FMOD banks,
  Wwise's rooms, MIDI and Opus files, CRIWARE's films (`.usm`) and packages (`.cpk`).
- Unity features added after 2021.3 whose native half is missing: the calls are skipped. Games built on Unity Entities.
- Compute programs. Games made with Unity 5.4 or older get a message: their files and shaders have another form.
- HDRP, and shader passes with geometry or tessellation programs. A few programs that use functions phones don't have.
- Drawing many copies in one go (GPU instancing variants), screen-space shadow collection and VR variants are left out.
- Realtime global illumination: the PC's data is of another kind than the phone's, so things lit by nothing else stay dark.

## Building

See [BUILDING.md](BUILDING.md).

## Tests

- App: the JVM tests (`ShaderTranslatorTest`, `GameSettingsTest`, `DataUpgradeTest`, `UniversalEngineTest`, ...).
- Bridge: `tools/compatibility-packs/engine-bridge/test` compiles every method of a game against the engine's DLLs before
  and after the bridge. Run it after every change of the bridge and read every line: one `InvalidProgramException` among 94
  games was a crash on the phone.
- Sound: pictures and logs don't show silence, so measure it. A test class in the bridge reads what the listener hears
  (`AudioListener.GetOutputData`). A muted engine always gives 0, so turn the volume down instead, to a hundredth; at a
  thousandth the engine switches quiet sounds off and a game that plays its music at 6 % looks silent. Play a tone of your
  own first: if that reads 0, the meter is wrong and not the game.
