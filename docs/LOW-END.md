# Low-end mode

A PC novel is drawn from large pictures: a 1920 × 1080 background is 8 MB, a character with her faces easily 60. A PC keeps them
packed on its graphics card. The packed formats PCs use don't exist on Mali and PowerVR chips, and most novels don't even use them, so
on a phone everything lies in memory unpacked. Reading those pictures again for every frame is also what a weak chip is busiest with.

## What it does

**Pictures are packed on their way to the graphics chip** (`native/src/pictures.cpp`). Unidroid stands between the engine and the
driver. A picture the engine hands over is packed as ETC2, which every phone with OpenGL ES 3.0 has to read, by up to four processor
cores at once. That takes about as long as sending it unpacked would, and needs a quarter of the memory, an eighth without
transparency.

- The packer is etcpak. It weighs mostly brightness and leaves coloured specks in soft gradients, which novels are full of; for those
  blocks Unidroid has a planar mode of its own (39 → 47 dB on a gradient).
- Not every picture can be packed well. Every 16th block is unpacked again and compared; if it doesn't hold up, the picture stays as it was.
- Small pictures, letters and pictures that change all the time aren't touched. Neither are those in a PC format the chip can read: they are packed already.

**Drawing surfaces are made when something is drawn on them.** Many games ask for hundreds at the start and use a few.

**A smaller picture.** 1280 × 720 instead of 1920 × 1080 is less than half the pixels, and exactly what most phones that need this show anyway.

Menus that a game lays out in fixed pixels get smaller by as much (`PcMonitor.cs`), unless the game's own code reads the screen's size and sets its letters by it.

**Tidying in quiet moments.** What a game no longer uses is thrown away while nothing moves, not in the middle of a scene.

## What it brings

Memory for pictures on the graphics chip, in the story, with the PC formats hidden as on a Mali chip:

| Game | Off | On |
|---|---|---|
| A (E-mote characters) | 556 MB | 238 MB |
| B (sprites, 1080p) | 355 MB | 94 MB |
| C (Unity 2019, many large sprites) | 693 MB | 243 MB |
| D (E-mote characters) | 756 MB | 384 MB |

Measured on an Adreno phone with the engine on it. It has not been measured on a Mali phone yet.

## When it is on

By itself when the phone has less than about 6 GB of memory or a chip from the list in `LowEnd.kt`, after a run in which pictures took
longer than 50 ms, and after Android closed a game to free memory; then large pictures are halved too. If a smaller picture turns
out not to make a slow game faster, the next start has the full size again. Settings, or a game's page, switch it on or off for good.

**Save battery** is separate and on for every phone: when nothing on the screen has moved for a moment and nobody touches it, the
game runs at 15 steps a second until something happens.
