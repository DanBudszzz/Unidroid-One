# Building

## The app

JDK 17, the Android SDK (compileSdk 35) and the NDK with CMake 3.22.

1. Put an engine APK into `app/src/main/assets/engine/`. Without one the app builds, its tests run, and it says "No engine inside".
2. `./gradlew assembleRelease`

Set `UNIDROID_KEYSTORE` to sign with your own key (alias `androiddebugkey`, password `android`), otherwise Android's debug key is used.
Android installs an update only over an app signed with the same key.

Without a PC, `tools/build-on-phone.sh` does the same in Termux; its first lines say what it needs.

## The engine

`tools/hybrid-runner` is the Unity project (2021.3.29f1, ARM64, IL2CPP with HybridCLR). You need your own Unity licence and editor. See its README.

## The engine bridge

```sh
cd tools/compatibility-packs/engine-bridge
dotnet build EngineBridge.csproj -c Release -p:Engine=<folder with the DLLs from the engine APK>
```

The result goes to `app/src/main/assets/engine-bridge/`. `test/` compiles every method of a game against the engine before and after the bridge.
