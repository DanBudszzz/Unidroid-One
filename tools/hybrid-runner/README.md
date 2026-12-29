# Unidroid HybridCLR runner

Unity project for the 64-bit (arm64-v8a) native runner. How a game gets to run on it: `docs/HOW-IT-WORKS.md`.

- `Assets/Unidroid/Runtime/UnidroidBootstrapper.cs` – entry scene: AOT metadata → patched game DLLs → init methods → scene 0 from bundle.
- `Assets/Unidroid/Runtime/AssemblyPatcher.cs` – Mono.Cecil IL rewrite (paths, scenes, Resources, P/Invoke stubs).
- `Assets/Unidroid/Runtime/UnidroidShims.cs` – the redirect targets + shader fixer.
- `Assets/Unidroid/Editor/UnidroidHybridBuilder.cs` – batch build (`-executeMethod UnidroidHybridBuilder.Build`).

Needs `Assets/Plugins/Mono.Cecil.dll` (NuGet Mono.Cecil 0.11.x, `lib/net40`); the workflow downloads it.
