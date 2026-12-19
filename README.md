<p align="center">
  <img src="docs/screenshots/eclipse-water.jpg" alt="Photonics NH" width="100%"/>
</p>

<h1 align="center">Photonics NH</h1>

<p align="center">
  <b>Traced lamp light and reflections for GT New Horizons shaders.</b>
</p>

<p align="center">
  <sup><b><a href="https://github.com/Summxx/PhotonicsNH/releases">Releases</a> · <a href="https://github.com/Summxx/ChromaPatch">Chroma Patch</a> · <a href="https://discord.gg/ZgXeQqePy3">Discord</a> · <a href="LICENSE">License</a></b></sup>
</p>

Photonics NH is a port of [Photonics](https://modrinth.com/mod/photonics) to GTNH (Forge 1.7.10, Angelica). It keeps a voxel copy of the blocks around you on the graphics card, and shaders that support it trace lamp light, indirect light and reflections in it.

> **No Photonics file is included.** The mod reads the shaders from the official Photonics jar you download yourself, and never runs it. Unofficial port, published under LGPL-3.0 with the agreement of the Photonics authors.

It's an alpha: expect lower fps in big bases, and report bugs on [Discord](https://discord.gg/ZgXeQqePy3).

---

## What's in it

* Lamp light traced in the world, with shadows, in each lamp's colour
* Indirect light from the sky and from lamps
* Reflections of what's off screen, behind you or behind objects
* Modded blocks as they look in game: GregTech machines and cables, microblocks, ArchitectureCraft shapes, Chisel and CTM blocks
* Modded lamps light even when the shader doesn't list them, neon rows count as one light
* Glowing textures give light by how much of the face glows (rule by Tipers)
* Light goes through tinted glass, dark glass included
* Up to 16000 lamps at once, made for big neon bases
* Looks saved on disk, so entering a world again is fast
* A line in F3 with the mod's state and the time of each pass

<img src="docs/screenshots/photon-hall.jpg" alt="Neon hall with Photon GTNH" width="100%"/>

---

## Installation

1. Play **GT New Horizons 2.9** (Angelica 2.2.43 or newer).
2. Put the Photonics NH jar in `mods/`.
3. Download **Photonics 0.3.4** from its [page](https://modrinth.com/mod/photonics) and put it in `photonics/` in the game folder, named `Photonics-0.3.4.jar`. Not in `mods/`.
4. Install [Chroma Patch](https://github.com/Summxx/ChromaPatch) with one of the shaders below, and pick a **+ Photonics** preset (or turn Photonics on in the shader's Photonics settings).

| Shader | With Chroma Patch |
| --- | --- |
| Eclipse | `Eclipse-Shader KuraEdit [OBS07-Chroma Patch]` |
| Photon v1.4 | `Photon [OBS07-Chroma Patch]`, presets **+ Photonics** |
| Complementary Unbound + Euphoria Patches | `Unbound GTNH [OBS07-Chroma Patch]`, presets **+ Photonics** |

The first load of a world builds the voxel copy around you, up to a minute in a big base. Shaders made for Photonics on newer Minecraft don't work as they are: they need GTNH block ids and fixes for Angelica.

---

## Requirements

* GT New Horizons 2.9, Angelica 2.2.43 or newer
* OpenGL 4.3, about 500 MB of free video memory
* The official `Photonics-0.3.4.jar` in `photonics/`

Client only, works on servers without anything on the server side. Below OpenGL 4.3 the mod turns itself off and the shader runs without it.

---

## Settings

Everything is in `photonics/photonics.properties`, written on first launch with a comment above each line. The defaults are the ones used in testing, `preset=photonics` gives the original Photonics values.

| Setting | Default | |
| --- | --- | --- |
| `lamps.max` | `16000` | most lamps traced at once |
| `lamp.intensity.per.level` | `3` | strength of lamps the shader doesn't define |
| `lamp.radius.per.level` | `0.8` | reach of those lamps |
| `emissive.lights` | `true` | glowing textures give light |
| `emissive.area.level` | `0` | stronger or weaker glowing faces, `-3` to `3` |
| `glass.floor.level` | `0.5` | how much light goes through dark glass, `0` to `1` |
| `lamp.rate` | `1` | lamps traced one frame out of N, `2` to `4` is cheaper but lamps react slower |
| `restir` | `true` | allow the ReSTIR lighting mode when the shader asks for it |

---

## Known issues

* Big bases cost fps: reflections and lamp light can take 10 ms or more a frame.
* In very big bases the palette fills up (8191 looks), far blocks then use the closest look in reflections.
* Glowing parts mods draw without an emission map (GregTech LEDs, AE2 lights) don't give light yet.
* ReSTIR can show noise and a colour cast in some scenes.

---

## Credits

| | |
| --- | --- |
| [Photonics](https://modrinth.com/mod/photonics) | Redi2Go and Essentuan |
| [Angelica](https://github.com/GTNewHorizons/Angelica) | the GTNH team |
| Tipers | glowing faces light by area |
| Nope | lamp light at a lower rate (`lamp.rate`) |
| OBS07 | the port |

---

## Screenshots

| | |
| --- | --- |
| <img src="docs/screenshots/eclipse-city.jpg" alt="Eclipse, city reflected" width="100%"/> | <img src="docs/screenshots/photon-neon.jpg" alt="Photon, neon" width="100%"/> |
| <img src="docs/screenshots/eclipse-ring.jpg" alt="Eclipse with Photonics NH" width="100%"/> | <img src="docs/screenshots/photon-lake.jpg" alt="Photon, lake" width="100%"/> |

---

<details>
<summary><b>Changelog</b></summary>

### Photonics NH 0.2.1
- Works with Angelica 2.2.54 and newer (crashed on start: the shader preprocessor got a new parameter)

### Photonics NH 0.2.0
- Works with Angelica 2.2.48+ again, vertex pulling no longer has to be turned off
- Faster loading: Cliffs of Greg 129 s → 56 s cold, pack reload 35 s → 12 s
- Looks kept across pack reloads and world entries
- Lamp light no longer changes from one load to the next
- Microblock lamps (Lapis Caelestis and others) show in reflections
- Dark glass no longer blocks all light behind it (`glass.floor`, `glass.floor.level`)
- No more line at every block edge in traced reflections
- NC panels and other tile entities no longer dropped during a fast load
- New defaults, `photonics.properties` written on first launch, `preset=photonics` for the original values
- New: `lamp.rate` and `lamp.split`, off by default
- Turns itself off cleanly below OpenGL 4.3
- The look cache is rebuilt once after updating

### Photonics NH 0.1.0 (alpha)
- First release for GT New Horizons 2.9 and Angelica
- Traced lamp light, indirect light and reflections for Eclipse and Photon
- Glowing faces give light by how much of the face glows
- Basic and ReSTIR lighting modes
- Shared palette and closest look for big bases
- Look cache on disk, lamp light cache
- 16000 lamps, soft shadows for every lamp, neon rows as one light
- Extra lamps from `photonics/lights.json`

</details>

<details>
<summary><b>Building</b></summary>

The mod compiles against the jars of a GTNH 2.9 install. Put these in `libs/` (not in git):
- `angelica-2.2.43.jar` and `gtnhlib-0.11.54.jar` from the `mods/` folder of a GTNH 2.9 instance
- `lwjgl-3.4.3.jar` and `lwjgl-opengl-3.4.3.jar`, the LWJGL 3 libraries lwjgl3ify runs the game with

Then build with Java 25: `./gradlew build`. The jar is in `build/libs/`. Tests that need the official Photonics jar are skipped unless it's in `refs/photonics-0.3.4/`.

</details>

---

LGPL-3.0, see [LICENSE](LICENSE) and [COPYING](COPYING). Photonics by Redi2Go and Essentuan, ported with their agreement.

AI tools were used in this project.
