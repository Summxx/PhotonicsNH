<p align="center">
  <img src="docs/screenshots/eclipse-water.jpg" alt="Photonics NH preview" width="100%"/>
</p>

<h1 align="center">Photonics NH</h1>

<p align="center">
  <a href="https://github.com/Summxx/PhotonicsNH/releases">Latest release</a> |
  <a href="LICENSE">License</a> |
  <a href="#beyond-the-port">Beyond the port</a> |
  <a href="#installation">Installation</a> |
  <a href="#roadmap">Roadmap</a> |
  <a href="https://discord.gg/ZgXeQqePy3">Discord</a>
</p>

<div align="center">
  <a href="https://github.com/Summxx/PhotonicsNH/releases">
    <img src="https://img.shields.io/github/v/release/Summxx/PhotonicsNH?include_prereleases&style=flat-square&color=blue" alt="Latest Release" />
  </a>
  <img src="https://img.shields.io/static/v1?label=Minecraft&message=1.7.10%20(GTNH)&style=flat-square&color=2ea44f" alt="Minecraft version" />
  <img src="https://img.shields.io/static/v1?label=Shader%20mod&message=Angelica&style=flat-square&color=orange" alt="Angelica" />
  <img src="https://img.shields.io/static/v1?label=Status&message=alpha&style=flat-square&color=red" alt="Alpha" />
  <img src="https://img.shields.io/static/v1?label=License&message=LGPL--3.0&style=flat-square&color=lightgrey" alt="LGPL-3.0" />
  <a href="https://discord.gg/ZgXeQqePy3">
    <img src="https://img.shields.io/static/v1?label=Discord&message=Join&style=flat-square&logo=discord&logoColor=white&color=5865F2" alt="Discord" />
  </a>
</div>

---

# About

Photonics NH brings **Photonics** to **GT New Horizons**: Forge 1.7.10 with Angelica. Shader packs that support Photonics get a voxel copy of the world on the graphics card and trace light and reflections in it.

The mod builds and updates that voxel world from the blocks around the player, and runs the Photonics passes inside Angelica's pipeline. The shader pack decides what to do with them.

> [!NOTE]
> Photonics NH is an **alpha**. Expect lower frame rates in large bases and visual bugs, and report them on [Discord](https://discord.gg/ZgXeQqePy3).
>
> It is an unofficial port, not made by the Photonics authors. **No file of Photonics is included**: the mod reads the shaders from the official Photonics jar that you download yourself.

### Credits

- **[Photonics](https://modrinth.com/mod/photonics)** by Redi2Go and Essentuan. The port is published under LGPL-3.0 with their agreement.
- **[Angelica](https://github.com/GTNewHorizons/Angelica)** by the GTNH team, the shader mod it runs in.
- **Tipers** for the glowing faces rule (light by how much of a face glows).
- **OBS07** for the port.

---

# Features

### Traced lamp light

Lamps light the world in their own colour, with shadows and soft edges, from the light list of the shader pack. Modded lamps, microblocks and ArchitectureCraft shapes are supported.

<img src="docs/screenshots/photon-hall.jpg" alt="Hall lit by traced neon light" width="100%"/>

### Reflections beyond the screen

Reflections continue in the voxel world where screen space reflections find nothing: behind the camera, outside the screen, behind objects. On opaque blocks, water and glass, depending on the pack.

<img src="docs/screenshots/eclipse-water.jpg" alt="Water reflecting the city with Photonics NH" width="100%"/>

<img src="docs/screenshots/eclipse-city.jpg" alt="Buildings reflected by Eclipse with Photonics NH" width="100%"/>

### Indirect light

Light from the sky and from lamps also reaches surfaces indirectly, so rooms are lit by their windows and their lamps, not only by a flat ambient.

### Glowing faces give light

Textures with a labPBR emission map light their surroundings by how much of the face glows: a small LED barely lights, a full glowing panel lights the room (rule by Tipers). Blocks the game already treats as lamps keep a minimum light.

### Lighting modes

- **Basic** (default): fast, every lamp is checked against its neighbourhood.
- **ReSTIR** (optional): samples lamps from the whole list, for scenes with very many lights. Heavier, and needs about 400 MiB more video memory. It turns itself off if the graphics card does not have enough.

### Built for large bases

Blocks far from the camera share the palette with near ones, and a block without a free slot takes the closest existing look instead of a plain cube. A line in F3 shows the mod's state and the time of each pass.

---

# Beyond the port

Photonics is written for modern Minecraft. Making it work, and look good, in a GTNH base needed much more than a straight port. Everything below is added by Photonics NH, the original Photonics behaviour is kept as a setting where it differs.

### Every modded block, as it looks
- Blocks are captured from their own 1.7.10 renderers: GregTech machines, cables and pipes, microblocks, ArchitectureCraft shapes, Chisel and CTM blocks look like they do in the game, not like plain cubes.
- Blocks drawn by a tile entity renderer, and plants that need their neighbours (double plants, vines, glow lichen), are captured in place in the world.
- One model per look: thousands of identical blocks share one entry, plants are no longer shifted by their position.
- Working GregTech machines that switch on and off no longer make the area capture again and again.
- Blocks that appear while the world loads are captured again once their neighbours are there.

### Caches
- **Look cache on disk**: the captured looks are saved, so entering the world again is fast and does not rebuild every block. Its cells no longer get lost a little more at each session.
- **Lamp light cache**: the lamp light of surfaces is kept by place in the world (16 MiB) and given back to what comes into view, instead of starting from black (`lamp.cache`, `lamp.cache.cell`).
- **History kept while moving**: a pixel keeps its light history by the surface it lies on, and a moved pixel takes it from where it was, so the light no longer starts again at every turn of the camera (`lamp.steady`, `lamp.carry`, `lamp.share`).
- The cache is checked against the world in the background, about 1 ms per frame (`recheck.ms`).

### A palette for large bases
- Palette of 8191 looks for every pack, instead of 4095.
- Blocks far from the camera borrow free slots from the near ones, near blocks take them back (`palette.lend`).
- A block without a free slot takes the closest existing look instead of a plain cube or nothing (`palette.approx`). Glowing looks only stand for blocks of the same kind.

### Lamp light made for neon bases
- **16000 lamps** traced at once instead of the pack's 1000 (`lamps.max`), and more lamps per place of the light grid (`lamp.places`).
- **Modded lamps** the pack does not list get a reach and strength from their light level (`lamp.radius.per.level`, `lamp.intensity.per.level`).
- **Coloured lamps count**: blue and red lamps are no longer ranked far behind white ones (`lamp.colour.weight`).
- **Soft shadows for every lamp**, in turn, instead of only the three strongest, and wider penumbras so lights blend instead of stopping at a sharp edge (`lamp.blend.rays`, `lamp.blend.rounds`, `lamp.size`).
- **No hard borders**: each lamp fades out where it stops being listed, and lamps are weighed from corner to corner of the light grid, so no light ends at a grid border (`lamp.fade`, `lamp.smooth`, `lamp.grid.cutoff`).
- **Neon tubes**: a row of equal lamps becomes one light as strong as all of them (`lamp.row`).
- **No dotted shadows** on slopes and round shapes (`slope.bias`).
- **Glowing textures** with a labPBR emission map give light in the colour of their glowing texels, by how much of the face glows, rule by Tipers (`emissive.lights`, `emissive.by.area`, `emissive.area.level`).
- **Machines** that light up when they work give light only while they work.
- **Extra lamps** can be added or replaced with `photonics/lights.json`, without touching the pack.
- Optional: part of a lamp's light also reaches the indirect light, so surfaces it does not see get some of its colour (`lamp.bounce`).

### Faster lighting
- The lighting pass can run on one pixel out of four, about a quarter of the cost, and an edge-aware filter takes it back to full resolution without bleeding across edges (`lamp.scale`, `lamp.filter`, `lamp.young`).
- Calm first frame after loading, without a flash of grain.

### ReSTIR on Angelica
- The ReSTIR lighting mode runs on Angelica, with its own denoiser.
- It turns itself off and falls back to Basic when the graphics card does not have enough memory.

### Experimental
- Lamp shadows traced by the graphics card's ray tracing hardware (Vulkan ray queries beside OpenGL), off by default (`lamp.rt`).

### Compatibility and safety
- Shader sources are fixed for Angelica's GLSL parser, so packs that include the Photonics files do not freeze the game while loading.
- Works with Eclipse and Photon through Chroma Patch. Client only, on servers and in multiplayer.
- No file of Photonics is shipped: the shaders are read from the official jar, after a checksum check, and it is never run.

### Tools
- A line in F3 with the state of the voxel world, the palette, the lamps and the time of each pass.
- A view of the light grid to see where lamps are cut (`lamp.debug`).
- A detailed log when a block has no model, when the palette is full, or when a setting or a light is not understood.
- Every setting is in `photonics/photonics.properties`, with a comment above each line.

---

# Installation

1. Play **GT New Horizons 2.9** with **Angelica 2.2.43** (included in GTNH 2.9).
2. Put the **Photonics NH** jar in `mods/`.
3. Download **Photonics 0.3.4** from its [official page](https://modrinth.com/mod/photonics) and put the jar in `photonics/` in the game folder, named `Photonics-0.3.4.jar`. Do not put it in `mods/`. The mod checks the file and reads its shaders, it never runs it.
4. Pick a shader pack that supports Photonics on GTNH (see [Shader packs](#shader-packs)) and turn Photonics on in its Photonics settings.

The first time a world is loaded, the voxel world is built around the player, which takes up to a minute in a large base.

### Shader packs

| Pack | How |
| --- | --- |
| **Eclipse** | With [Chroma Patch](https://github.com/Summxx/ChromaPatch) 1.1.0 (GTNH patch). Presets OBS07, Photonics screen with Reflection Mode. |
| **Photon v1.4** | With [Chroma Patch](https://github.com/Summxx/ChromaPatch) 1.1.0 (GTNH patch). Presets **Low** to **Ultra + Photonics**. |

Packs made for Photonics on newer Minecraft versions need GTNH block ids and fixes for Angelica, so they do not work as they are.

| Eclipse | Photon |
| --- | --- |
| <img src="docs/screenshots/eclipse-ring.jpg" alt="Eclipse with Photonics NH" width="100%"/> | <img src="docs/screenshots/photon-lake.jpg" alt="Photon with Photonics NH" width="100%"/> |

---

# Requirements

| | |
| --- | --- |
| Minecraft | 1.7.10, GT New Horizons 2.9 |
| Shader mod | Angelica 2.2.43 (tested version) |
| Libraries | GTNHLib, lwjgl3ify, UniMixins (all in GTNH) |
| Graphics | OpenGL 4.6 with compute shaders, about 500 MiB of free video memory (900 MiB with ReSTIR) |
| Photonics | The official `Photonics-0.3.4.jar` in `photonics/` |

Client only. It works on servers and in multiplayer without anything on the server.

---

# Settings

`photonics/photonics.properties` in the game folder, created on first launch with a comment above each line. The most useful ones:

| Setting | Default | What it does |
| --- | --- | --- |
| `emissive.lights` | `true` | Glowing textures give light |
| `emissive.by.area` | `true` | Light by how much of the face glows. `false` = one threshold for the whole block |
| `emissive.area.level` | `0` | Stronger or weaker glowing faces, `-3` to `3` |
| `lamp.intensity.per.level` | `3` | Strength of lamps |
| `lamp.radius.per.level` | `0.8` | Reach of lamps |
| `lamps.max` | `16000` | Most lamps kept at once |
| `restir` | `true` | Allow ReSTIR when a pack asks for it |

The lighting mode (Basic or ReSTIR) and the reflection options are in the Photonics screen of the shader pack.

---

# Roadmap

### Glowing overlays
Light from glowing parts that mods draw on top of a block without an emission map: GregTech machine LEDs, AE2 lights, screens.

### Nuclear Control panels
Panels light their surroundings in the colour of their text.

### Performance
Frame rate in large bases, especially the reflection passes, and ReSTIR.

### More packs
Complementary with Euphoria Patches on GTNH, in testing.

---

# Known Issues

* Large bases cost frame rate: reflections and lamp light can take 10 ms or more per frame.
* In very large worlds the light cache can fill up, new lamps then appear late.
* Glowing parts drawn by mods without an emission map (GregTech LEDs, AE2 controller lights) give no light yet.
* ReSTIR can show a colour cast and noise in some scenes. Basic is the default for that reason.

---

# Changelog

### Photonics NH 0.1.0 (alpha)
- First release for GT New Horizons 2.9 and Angelica
- Traced lamp light, indirect light and reflections for Eclipse and Photon (with Chroma Patch 1.1.0)
- Glowing faces give light by how much of the face glows (rule by Tipers)
- Basic and ReSTIR lighting modes
- Shared palette and closest look for large bases
- Look cache on disk, lamp light cache and light history kept while the camera moves
- 16000 lamps, soft shadows for every lamp, no hard borders between lamps, neon tubes as one light, no dotted shadows on slopes
- Lighting at a quarter of the pixels with an edge-aware filter
- Extra lamps from photonics/lights.json
- F3 line with the mod's state and the time of each pass

---

# Building

The mod compiles against the jars of a GTNH 2.9 install. Put these files in `libs/` (not in git):
- `angelica-2.2.43.jar` and `gtnhlib-0.11.54.jar` from the `mods/` folder of a GTNH 2.9 instance
- `lwjgl-3.4.3.jar` and `lwjgl-opengl-3.4.3.jar`, the LWJGL 3 libraries lwjgl3ify runs the game with

Then build with Java 25:

```sh
./gradlew build
```

The jar is in `build/libs/`. Tests that need the official Photonics jar are skipped unless it is placed in `refs/photonics-0.3.4/`.

---

# License

LGPL-3.0, see [LICENSE](LICENSE) and [COPYING](COPYING) (GPL-3.0, which the LGPL builds on). Photonics by Redi2Go and Essentuan, ported with their agreement. This repository contains none of the Photonics files.

---

AI tools were used in this project.
