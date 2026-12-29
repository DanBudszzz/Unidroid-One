---
name: Unidroid
description: The title card of the story you left
colors:
  field: "#FFCB1F"
  on-field: "#1C1703"
  ink: "#14181D"
  on-ink: "#FFFFFF"
  ground: "#F4F6F8"
  surface: "#FFFFFF"
  tonal: "#E3E8ED"
  outline: "#CBD2DA"
  muted: "#555E69"
  ok: "#11703F"
  warn: "#8A5200"
  bad: "#B3261E"
  night-field: "#E3B20C"
  night-ground: "#14181D"
  night-surface: "#1E242B"
  night-tonal: "#2A323B"
  night-text: "#EDF1F5"
  night-muted: "#A5AFBA"
typography:
  card: { fontFamily: "system sans", fontSize: "28sp", fontWeight: 800, letterSpacing: "-0.01em" }
  headline: { fontFamily: "system sans", fontSize: "24sp", fontWeight: 800, letterSpacing: "-0.01em" }
  title: { fontFamily: "system sans", fontSize: "20sp", fontWeight: 700 }
  item: { fontFamily: "system sans", fontSize: "16sp", fontWeight: 500 }
  body: { fontFamily: "system sans", fontSize: "16sp", fontWeight: 400, lineHeight: 1.12 }
  support: { fontFamily: "system sans", fontSize: "14sp", fontWeight: 400, lineHeight: 1.12 }
rounded:
  picture: "14dp"
  notice: "18dp"
  sheet: "28dp"
  pill: "half its height"
spacing:
  edge: "20dp"
  row: "10dp"
  heading-above: "28dp"
  heading-below: "8dp"
components:
  button-play: { backgroundColor: "the card's text colour", textColor: "the card's field", rounded: "{rounded.pill}", height: "56dp" }
  button-main: { backgroundColor: "{colors.ink}", textColor: "{colors.on-ink}", rounded: "{rounded.pill}", height: "48dp" }
  button-soft: { backgroundColor: "{colors.tonal}", textColor: "{colors.ink}", rounded: "{rounded.pill}", height: "48dp" }
  button-add: { backgroundColor: "{colors.field}", textColor: "{colors.on-field}", rounded: "{rounded.pill}", height: "48dp" }
  switch-on: { backgroundColor: "{colors.ink}", textColor: "{colors.field}", width: "52dp", height: "32dp" }
---

# Design System: Unidroid

## Overview

**Creative North Star: "The Eyecatch"**, the flat title card an anime shows where it pauses and where it carries on.

The library opens on the card of the story someone left: its last scene, on a flat field of its own colour, its name in heavy type, one button. Everything else stands on plain ground below and keeps still. The game brings the picture and the colour; Unidroid brings order.

It is not a launcher: no dark list of equal boxes, no purple, no engine words on the way to a story.

Everything is built from `app/src/main/java/dev/unidroid/ui/Look.kt`; colours are in `res/values/colors.xml` and `res/values-night/colors.xml`.

## Colors

### Primary
- **The game's field** (worked out in `library/Field.kt`): the hue that covers most of its picture. By day light for yellow to cyan and deep for red, blue and violet; at night always deep. It fills the card, the loading card and the wipe, and nothing else.
- **Eyecatch yellow** (`field`): Unidroid's own field. Adding a game, the thumb of a switch that is on, the empty library, the app's icon.

### Neutral
- **Ink**, **ground**, **surface**, **tonal**, **muted**: a cool grey family, so that every game's colour looks right on it.

### Named Rules
**The Borrowed Colour Rule.** Colour at scale comes from a game. A screen that isn't about a game has none.
**The Readable Card Rule.** Title at least 6:1, small text at least 4.5:1 on every field a picture can produce. `LookTest` tries every hue.

## Typography

The phone's own typeface, because names of games come in every script and the reader has set its size. Weight does the work: 800 for a card and a page, 500 for a row, 400 for what explains it. Sizes are in sp and wrap at 160 %.

## Layout

20 dp to the edge. Portrait: the card, then the shelf in columns of at least 210 dp. Held sideways: card and list side by side, 44 to 56, and the picture gives up height so that the button is always there. Lists are no wider than 680 dp.

## Elevation & Depth

Flat. No shadows, no gradients, no glow. Sheets are told apart by a dimmed page behind them.

## Shapes

**The Slant.** The card's lower edge falls 26 dp from right to left. The same slant leads the wipe, cuts the picture on the loading card, and cuts the U of the icon. It appears nowhere else.
Pictures 14 dp, sheets 28 dp at the top, buttons fully round.

## Components

- **Card** (`Card.kt`): head, picture 16:9, name, when it was paused, the button. While a game is made ready a bar takes the button's place; if that fails, the reason in words and "Try again".
- **Row, switch row** (`Look.kt`): icon, title, one line that says what it does. The whole row is the target, 56 dp and more.
- **Sheet**: for choosing and for questions. Android's dialog only where something is typed.
- **Loading card** (`LoadingCard.kt`): picture left, words right; wipes off when the engine reports the first scene.
- **Menu over the game** (`GameMenu.kt` in a `SidePanel.kt`): always dark, on the right, never more than the game needs to give up. A page is a title, rows and, on the first one, "Back to the library" fixed at the foot with its question in the same place. "Carry on" is the one filled button. Pages lie on a stack; Back goes one down, then closes. It is part of the game's window, not a dialog: a dialog of Android's fades in over the middle and leaves the bars.
- **Its motion**: the slanted cut again. It uncovers the panel from the right edge (280 ms), the game dims with it; closing takes 180 ms. The panel's words stand still while the cut passes.
- **Buttons over the game** (`ControlOverlay.java`): dark with a thin light line, the name in one or two lines, arrows drawn. Held or locked: eyecatch yellow with dark words, so that a finger that covers the name still sees which one it is. They can be 32 to 320 dp; new ones are 68 x 48.
- **Arranging**: the game stays in sight, dimmed. A card in the middle lies behind the buttons, where hardly anybody wants one. Two slanted yellow lines mark the corner that resizes, thin lines show what a button is level with. One tap on a button opens its page on the side it is not on.
- **Keys**: a chip is 40 dp to see and 48 to touch. The ones this game listens to come first, under that heading; nothing claims a key works because it can be sent.
- **Intro** (`Intro.kt`, 2.9 s, once per start of the app; 1.3 s was too fast to read): one line draws the U (0.95 s), a slanted cut takes its end off, the name is wiped in, and the same cut splits the screen and opens onto the library, which is already there underneath. Ground `splash` (yellow by day, near-black at night), mark `on_splash`; Android's own start screen has the same ground and is taken away the moment it hands over; the drawing only begins then. The finished sign and name stand still for half a second. A tap skips to the opening. It doesn't play when a game has just stopped, when "Remove animations" is on, or with a screen reader.
- **Colours** (Settings, `Tone.kt`): like the phone, always yellow (light) or always black (dark), for the start and every screen. Each choice shows the sign the way the start will look; "like the phone" shows both, parted by the cut. Game screens and the controls editor stay dark.
- **What Unidroid noticed** (a game's page): one row in plain words, what was seen and what is different now, and the way back in the same tap. No warning colour: it is already dealt with.
- **Sheets with a choice** (low-end mode): what it does in one sentence, then the choices with a tick at the one in use, the reason under it when the app chose by itself, and when it counts.
- **Read again** (menu over a game): newest line first, the speaker small above it; a line opens large, with its own size slider, translate and copy.
- **Games found on the phone**: a quiet line in `tonal` above the shelf ("3 new games are on this phone"), never yellow: Continue stays the one filled button. The add sheet lists them first, then ZIP and folder; one that can't run says so there, before anything is unpacked.
- **Tested games** (Settings → Help): one line a game, name left, Unity version right, a note below only where there is something to know. Nothing in it can be tapped, so nothing looks as if it could.
- **Motion**: the wipe (420 ms in, 480 ms out, ease out) and the intro are the moments, and both are the same slanted cut. Switches 160 ms. Nothing moves when "Remove animations" is on.

## Do's and Don'ts

- Do say what happens to the reader: "Converting scene 3 of 12", "Paused 2 hours ago".
- Do keep one filled button per screen.
- Do put rare tools under the menu of a game or under "For tinkerers".
- Don't write engine, runner, bundle or package on a screen someone passes on the way to a story.
- Don't float anything over the shelf: it covers a name.
- Don't use a game's picture outside of that game's own card and tile.
