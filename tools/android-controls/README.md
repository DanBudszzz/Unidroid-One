# Current state: Alpha 43

# On-screen buttons for PC games

The Java part of the buttons that lie over a game: what they are (`ControlLayout`), which keys there are (`ControlKeys`), which
are held (`ControlInputState`), what Android would send for them (`ControlSender`) and the views (`ControlOverlay`). No menus and
no dialogs are in here: whoever shows the buttons passes a `ControlOverlay.Screens`. In Unidroid that is `GameMenu.kt`; the old
separate runner (`ControlsPlayerActivity`) passes none, and its handle only shows and hides the buttons.

The interaction design was informed by [BannerHub](https://github.com/The412Banner/bannerhub/tree/3b9ca26853b15d95902c42de4a953c2337961e01);
no BannerHub source was copied.

## How a press reaches the game

A button holds a binding (`key:113`, `key:113+47`, `click:right`, `aim:right`, `wheel:up`). `ControlInputState` counts who holds
which key, so that two buttons with Ctrl don't let go of it for each other. `ControlSender` makes the `KeyEvent` or mouse
`MotionEvent` a real keyboard or mouse would give and hands it to the engine. Unity's old Input reads that itself; for the new
Input System the engine bridge repeats keys, buttons and wheel (`pc-input/PcInput.cs`).

- A tap holds at least 100 ms, so that a game at 10 pictures a second sees it. The wheel turns again while it is held.
- A click or a turn of the wheel happens where the last finger was, also the second one while the first holds a button.
- Opening the menu, leaving the app and arranging let go of everything.

## Which keys a game listens to

Two small files lie beside `controls.json` in `Unidroid/native/<game id>/`:

- `keys.txt`, written by the bridge (`PcHeard`) while the game runs: every key, mouse button and wheel its code asked for, or that
  an enabled action of the Input System is bound to, in Unity's names. Code that goes through all keys in one picture is left out.
  A game's own menu module (not Unity's standard one) is listened to as well, since it asks through Unity's `BaseInput` (`PcMenuInput`).
- `buttons.txt`, written by the app from the game's own settings: button names such as `Skip` and the keys behind them. The bridge
  needs it to turn `Input.GetButton("Skip")` into Ctrl.

`ControlLayout.fitted` makes a set from that. The first time buttons are switched on, a game that is already known gets it instead
of the usual set, unless somebody has changed that one (`untouched`). Many games ask for some keys only later on, so such a set
takes in what is found since, until somebody moves, renames or removes a button in it (`grow`).

## Layouts

`controls.json` holds up to 12 sets of 48 buttons, at most 128 KiB. Positions are shares of the free way, sizes are dp. Files are
written whole or not at all; one that can't be read is kept before a new one is made. Files of older versions still work.

## Building

The app includes `src/main/java` through its Gradle source set:

```sh
ANDROID_HOME=<android-sdk> ./gradlew :app:assembleLiteRelease :app:testLiteDebugUnitTest --offline
```

An external Unity runner needs `runner/.../ControlsPlayerActivity.java` as well.
`repack.py` compiles the view kit and host into an additional DEX and changes the
manifest's launch activity to the subclass. Supply matching engine and activity
class JARs as compile-only references; some Unity exports split them into two JARs.

```sh
python3 tools/android-controls/repack.py \
  --input <existing-runner.apk> --input-sha256 <verified-sha256> \
  --output <controls-runner.apk> \
  --android-jar <android-sdk>/platforms/android-35/android.jar \
  --unity-classes <unity-classes.jar> --unity-classes <activity-classes.jar> \
  --build-tools <android-sdk>/build-tools/35.0.0 \
  --keystore <matching-debug.keystore>
```

The tool verifies signing identity, package metadata, DEX collisions, ZIP alignment
and byte-for-byte preservation of the original engine, assets and native libraries.
It writes a `.controls.json` provenance record and leaves the input APK intact.
The Unity JARs and signing key are not packaged. Private SDK/game payloads stay local.
This preserves the foundation's existing native compatibility; it does not make
unsupported engines or native ABIs compatible.

Update both the launcher and the external runner manually to use the editor in
that runner. Updating the launcher alone cannot add views inside an older runner
APK. Launch through the updated launcher once so it passes the game identity;
the runner remembers that identity for later direct launches.

The JVM tests cover sets, key names, what a game listens to, shared keys, the arrow pad and letting go. The app's own
`ControlSender` was tried on the engine off-screen in both input systems (39 bindings, short presses at 8 pictures a second, a
second finger, focus lost and back). Haptics and a keyboard's typing need a phone.

## Shared runtime and future builds

Restoration v16 uses the common controls/frame service under the foundation Runtime
directory. Other supported Unity 2021.3.29f1 games can use the standalone
[controls runtime pack](../compatibility-packs/controls-runtime/README.md). Do not
enable that pack with Unravel restoration. InputAction/custom API support remains
adapter-specific; ordinary Android key/touch events remain available.

Future per-game/version Gradle exports automatically stage this kit and its host
through UnidroidControlsBuild. Existing APKs still need a manual local repack/update;
a launcher update cannot change another installed APK. Keep both main and Claude
handoffs maintained after changes.
