<h1 align="center">Where Water Falls</h1>

<p align="center">
  Rare waterfalls carved into the Overworld: hillside springs, glacier outlets, cavern falls, and a colossal horseshoe inspired by Niagara.
</p>

<p align="center">
  <a href="https://github.com/DafiO999/where-water-falls/actions/workflows/build.yml"><img alt="Build" src="https://github.com/DafiO999/where-water-falls/actions/workflows/build.yml/badge.svg"></a>
  <a href="https://www.curseforge.com/minecraft/mc-mods/waterfalls"><img alt="CurseForge" src="https://img.shields.io/badge/CurseForge-download-F16436?logo=curseforge&logoColor=white"></a>
  <img alt="Minecraft 1.20.1 – 26.4" src="https://img.shields.io/badge/Minecraft-1.20.1%20%E2%80%93%2026.4-62B47A">
  <img alt="Fabric, Forge and NeoForge" src="https://img.shields.io/badge/loader-Fabric%20%7C%20Forge%20%7C%20NeoForge-E68C37">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue"></a>
</p>

<p align="center">
  <img src="images/screenshots/cherry-grove-horseshoe.jpg" alt="A colossal horseshoe waterfall spilling from a lake with wooded islands into a deep basin, with cherry trees along the rim" width="100%">
</p>

Follow a spring down a wooded hillside, find meltwater cutting through a glacier, or discover a lake spilling into a gorge. Each waterfall takes its shape and its rock from the terrain it finds, and suitable sites are spaced far apart, so a fall is a landmark worth following.

Waterfalls add no new blocks. They are built from flowing water and the rock, sand and soil around them, and the larger ones throw up spray and can be heard near their base.

<table>
  <tr>
    <td><img src="images/screenshots/glacier-meltwater.jpg" alt="Meltwater falling from a blue ice shelf into a snowy mountain valley"></td>
    <td><img src="images/screenshots/limestone-cavern.jpg" alt="A tall waterfall pouring through a dark limestone cavern lit by glow lichen"></td>
  </tr>
  <tr>
    <td colspan="2"><img src="images/screenshots/foothill-cascade.jpg" alt="A small cascade stepping down a forested foothill into a clear pool"></td>
  </tr>
</table>

## Features

### Waterfalls

- **Hillside springs and cliff falls** emerge from rock faces or collect in ponds and grottoes before flowing downhill.
- **Giant horseshoes, fans and curtains** join rivers, lakes and the sea. Look for rock ribs that split the falling water, ledges you can walk along behind the curtain, and rounded pools below.
- **Biome-shaped cascades** run through alpine tarns, badlands slot canyons, jungle slopes, basalt amphitheaters, glacier shelves, coastal headlands, limestone caverns and savanna terraces.
- **Ponds and caves come alive.** Pools get lily pads, seagrass, sugar cane and mossy margins. Cave pools become dripstone grottoes or lush cave lakes.

### Nine colossal designs

Colossal waterfalls span up to about 150 blocks and are rare: sites are hundreds of blocks apart.

| Design | Where to look |
|---|---|
| **Colossal falls** | A Niagara-style horseshoe and a side curtain, divided by a wooded island, dropping from an upland lake into a basin and gorge |
| **Alpine cascade** | Mountains |
| **Sandstone slot canyon** | Badlands |
| **Cloud forest veil** | Jungles |
| **Basalt amphitheater** | Rocky mountain slopes and windswept hills |
| **Glacier meltwater** | Frozen peaks, snowy slopes and groves |
| **Coastal cliff** | High coasts beside the sea |
| **Limestone cavern** | Underground, below plains, forests and other lowlands |
| **Savanna terraces** | Badlands and savannas |

## Download

Download from [CurseForge](https://www.curseforge.com/minecraft/mc-mods/waterfalls) or the [GitHub releases](https://github.com/DafiO999/where-water-falls/releases). Pick the file for your Minecraft version and loader; the 1.21 and 26 files each work on both Fabric and NeoForge.

| Minecraft | Loaders | File | Java |
|---|---|---|---|
| 1.20.1 | Forge | `where-water-falls-<version>+mc1.20.1-forge.jar` | 17 |
| 1.21 – 1.21.11 | Fabric, NeoForge | `where-water-falls-<version>+mc1.21-1.21.11.jar` | 21 |
| 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4 | Fabric, NeoForge | `where-water-falls-<version>+mc26.1-26.4.jar` | 25 |

On Fabric, also install [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api) for your Minecraft version. Forge and NeoForge need nothing else. Install the mod on the client and the server.

Waterfalls appear in newly generated chunks. Existing worlds keep the terrain they already have.

## Usage

Waterfalls generate on their own. Explore rivers, coasts, foothills and mountains to find them. With commands enabled, you can find the nearest colossal site of each design:

```mcfunction
/locate structure where_water_falls:colossal_falls
/locate structure where_water_falls:colossal_alpine_cascade
```

The other colossal designs are `colossal_sandstone_canyon`, `colossal_cloud_forest_veil`, `colossal_basalt_amphitheater`, `colossal_glacier_meltwater`, `colossal_coastal_cliff`, `colossal_limestone_cavern` and `colossal_savanna_terraces`.

To place a smaller fall where you stand, if the terrain suits it:

```mcfunction
/place feature where_water_falls:giant_horseshoe_falls
```

The other features include `horseshoe_falls`, `fan_falls`, `curtain_falls`, `giant_fan_falls`, `giant_curtain_falls`, `large_waterfall`, `hillside_spring`, `alpine_cascade`, `glacier_meltwater`, `sandstone_canyon`, `cloud_forest_veil`, `basalt_amphitheater`, `coastal_cliff`, `limestone_cavern` and `savanna_terraces`.

### Modpacks and datapacks

The designs choose their biomes and ground through tags, so a datapack can extend them:

- `where_water_falls:mountains`, `rocky_slopes`, `foothills`, `glaciers`, `jungles`, `badlands`, `savannas` and `modded_lowlands` decide which biomes each design uses.
- `where_water_falls:has_structure/<design>` decides where each colossal design may appear.
- `where_water_falls:barren_badlands` and `floating_islands` keep biomes free of falls.
- `where_water_falls:natural_rock` and `natural_soil` list the ground falls may build on.

You may include this mod in any modpack, public or private, without asking. Crediting the mod or linking to this page is appreciated but not required.

## Compatibility

- **Terralith, Biomes O' Plenty and Oh The Biomes We've Gone:** their biomes get matching falls, with their own stones, sandstones and soils along the banks.
- **Tectonic:** its taller mountains add more alpine cascades and hillside falls. Use Tectonic 3.0.32; Tectonic 3.1.0 beta 2 doesn't start with the latest Lithostitched.
- **Other biome mods** are recognized when they mark their biomes with the shared `c:` tags for mountains, jungles, badlands, savannas or plains.
- Floating islands, such as Terralith's skylands, and barren wastelands get no falls. Colossal coastal cliffs are rare with Terralith, because its coasts seldom rise high right beside the sea.
- On NeoForge 1.21.1, Terralith and Oh The Biomes We've Gone can't create a world together, with or without this mod.

## Building from source

You need Java 25 and Python 3. The release build also needs Java 21, which Gradle downloads when it is missing. The Gradle wrapper is included.

```bash
./gradlew build
```

```bash
./gradlew -p release releaseJars
```

`build` makes the Fabric 26.3 development version in `build/libs/`. `releaseJars` builds the two Fabric and NeoForge release jars in `build/releases/`: it compiles the mod for every Minecraft version on both loaders, so it takes a while the first time. To build one family, run `./gradlew -p release -Pseries=121 release121` or `./gradlew -p release -Pseries=26 release26`.

To try the development version in the game, launch it on a private display, so it doesn't take over your desktop:

```bash
./tools/hidden-client
```

The Forge 1.20.1 version builds separately and needs Java 17, which Gradle also downloads when it is missing:

```bash
./gradlew -p release/forge-1.20.1 releaseJar
```

It writes `where-water-falls-<version>+mc1.20.1-forge.jar` to `build/releases/`. To try it in the game on a private display, run `./tools/hidden-client -p release/forge-1.20.1`.

### Project layout

- `src/main/` is the mod: the waterfall features, colossal structures, biome and block tags, and the Fabric 26.3 entry point.
- `release/` builds the release jars. `release/gradle/minecraft.properties` lists every Minecraft version with its Fabric API and NeoForge versions. `release/gradle/prepare_sources.py` adapts the shared sources to each version, `release/neoforge/` and `release/legacy/` hold the NeoForge and 1.21.x code, and the `release/bundle/` classes pick the right build at startup.
- `release/forge-1.20.1/` builds the Forge 1.20.1 jar from the same shared sources. It holds the Forge entry point, the Forge version of the platform code (with a small mixin that keeps waterfall data on chunks), and the Forge metadata.
- `tools/hidden-client` starts the development client on its own Xvfb display with silent audio.

### Testing

- CI runs on every push to `main` and every pull request: the release script tests, the Fabric 26.3 development build, both family jars and the Forge jar, each in its own job. For `v*` tags it then publishes them on GitHub Releases and uploads them to CurseForge.
- For anything visible, generate a new world and check the waterfalls in the game on at least one 1.21.x and one 26.x version. `/locate` and `/place feature` take you straight to a site.

### Adding a Minecraft version

1. Add the version to `release/gradle/minecraft.properties` with its Fabric API and NeoForge versions.
2. Build it with `./gradlew -p release releaseJars` and fix the differences in `prepare_sources.py`.
3. Load the family jar in the game on both loaders and generate a new world.
4. Add the version to the Download table and badges above.

## Contributing

Bug reports and pull requests are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) before you start, and report security problems as described in [SECURITY.md](SECURITY.md).

## Changelog

See [CHANGELOG.md](CHANGELOG.md).

## AI disclosure

The mod is developed with the help of AI tools. Every screenshot on this page was taken in the game.

## License

[MIT](LICENSE). Made by BuildWithoutReason.
