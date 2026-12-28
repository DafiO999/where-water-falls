<h1 align="center">Where Water Falls</h1>

<p align="center">
  Rivers, lakes, caves and waterfalls shaped by the land they run through, from small brooks to colossal falls.
</p>

<p align="center">
  <a href="https://github.com/DafiO999/where-water-falls/actions/workflows/build.yml"><img alt="Build" src="https://github.com/DafiO999/where-water-falls/actions/workflows/build.yml/badge.svg"></a>
  <a href="https://www.curseforge.com/minecraft/mc-mods/waterfalls"><img alt="CurseForge" src="https://img.shields.io/badge/CurseForge-download-F16436?logo=curseforge&logoColor=white"></a>
  <img alt="Minecraft 1.20.1 – 26.4" src="https://img.shields.io/badge/Minecraft-1.20.1%20%E2%80%93%2026.4-62B47A">
  <img alt="Fabric, Forge and NeoForge" src="https://img.shields.io/badge/loader-Fabric%20%7C%20Forge%20%7C%20NeoForge-E68C37">
  <a href="LICENSE"><img alt="License: MIT" src="https://img.shields.io/badge/license-MIT-blue"></a>
</p>

<p align="center">
  <img src="images/screenshots/colossal-falls.jpg" alt="A colossal waterfall dropping from a wooded cliff into a river gorge" width="100%">
</p>

Follow a brook up to its spring, or a long river down into the cave that swallows it. Water starts at a spring or lake, follows the land and ends in other water, and every waterfall on the way takes its shape and its rock from the ground it finds. No two are alike: nothing is a ready-made structure.

The mod adds no new blocks. Everything is built from water and the rock, sand, soil and plants around it, and the larger falls throw up spray and can be heard near their base.

<table>
  <tr>
    <td><img src="images/screenshots/cherry-brook.jpg" alt="A brook stepping down through a cherry grove, with a fallen trunk caught in the fall"></td>
    <td><img src="images/screenshots/jungle-falls.jpg" alt="A tall narrow waterfall in a jungle, with a fallen tree lying across it"></td>
  </tr>
  <tr>
    <td><img src="images/screenshots/crystal-hall.jpg" alt="Water falling into the lake of a cave hall covered in amethyst"></td>
    <td><img src="images/screenshots/lush-cave-pools.jpg" alt="Stepped pools in a mossy cave"></td>
  </tr>
</table>

## Features

- **Many kinds of falls:** horseshoes, tiered falls, full circles, rings, spirals, twin falls, slides, punchbowls, keyhole falls, weeping walls and rare colossal falls.
- **Rivers and lakes:** brooks, long rivers with lakes along the way, rivers that fork or vanish into the ground, highland seas, ponds and marshes.
- **Underground:** rivers through halls and galleries, falls in caves, hot springs, geysers and lava falls.
- **Shaped by the biome:** rock, banks, flowers and trees match the land, from jungle and desert to glacier and savanna.
- **Life:** fish of every kind in all the waters, with frogs, axolotls and glow squid at some of them.
- **Treasure:** quiet rooms behind side springs in caves, small finds at falls above ground, and a rich treasure at the end of every long river.

## Settings

<p align="center">
  <img src="images/screenshots/settings-menu.jpg" alt="The settings menu, with a picture, a switch and a slider for each kind of waterfall" width="100%">
</p>

Turn every kind of fall, river, lake and cave on or off, choose how common it is, and set lake sizes, plants, animals, treasure, sounds and mist. Or pick one of the ready-made choices.

- **A new world:** the settings show when you create it.
- **A world you already have:** open the pause menu and choose **Waterfalls…**. Only land nobody has visited yet will change.
- **All new worlds:** open the mod's settings from the mod list on Forge and NeoForge, or with [Mod Menu](https://modrinth.com/mod/modmenu) on Fabric.
- **Servers:** edit `config/where_water_falls.toml` and restart, or run `/wwf config reload`. Admins can also use the menu. Everyone can choose their own sounds and particles.

## Download

Download from [CurseForge](https://www.curseforge.com/minecraft/mc-mods/waterfalls) or the [GitHub releases](https://github.com/DafiO999/where-water-falls/releases). Pick the file for your Minecraft version and loader; the 1.21 and 26 files each work on both Fabric and NeoForge.

| Minecraft | Loaders | File | Java |
|---|---|---|---|
| 1.20.1 | Forge | `where-water-falls-<version>+mc1.20.1-forge.jar` | 17 |
| 1.21 – 1.21.11 | Fabric, NeoForge | `where-water-falls-<version>+mc1.21-1.21.11.jar` | 21 |
| 26.1, 26.1.1, 26.1.2, 26.2, 26.3, 26.4 | Fabric, NeoForge | `where-water-falls-<version>+mc26.1-26.4.jar` | 25 |

On Fabric, also install [Fabric API](https://www.curseforge.com/minecraft/mc-mods/fabric-api) for your Minecraft version. Forge and NeoForge need nothing else. Install the mod on the client and the server.

New waters appear only in newly generated land. Existing worlds keep the terrain they already have, so rivers may end abruptly where old and new land meet. Make a backup before you update.

## Usage

Everything generates on its own. With commands enabled, `/wwf locate` tells you where the nearest river or brook is.

### Modpacks and datapacks

For a modpack, put your own `config/where_water_falls.toml` in the pack: every new world starts from it. A datapack can also extend these tags:

- `where_water_falls:mountains`, `rocky_slopes`, `glaciers`, `jungles`, `badlands`, `savannas` and `deserts` decide how falls and banks look in a biome.
- `where_water_falls:barren_badlands` and `floating_islands` keep biomes free of falls.
- `where_water_falls:natural_rock` and `natural_soil` list the ground falls may build on.

You may include this mod in any modpack, public or private, without asking. Crediting the mod or linking to this page is appreciated but not required.

## Compatibility

- **World generation mods:** the rebuilt mod hasn't been tested much with Terralith, Tectonic, Biomes O' Plenty or Oh The Biomes We've Gone yet. Try it in a new world first, and please report what looks wrong.
- **Biomes of other mods** are recognized when they mark their biomes with the shared `c:` tags for mountains, jungles, badlands, savannas or plains.
- **Streams Reflowing** doesn't work well together with this mod yet.
- Floating islands and barren wastelands get no falls.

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

- `src/main/` is the mod: the planning and building of rivers, falls and caves, the settings and their menu, biome and block tags, and the Fabric 26.3 entry point.
- `release/` builds the release jars. `release/gradle/minecraft.properties` lists every Minecraft version with its Fabric API and NeoForge versions. `release/gradle/prepare_sources.py` adapts the shared sources to each version, `release/neoforge/` and `release/legacy/` hold the NeoForge code and the code for versions before 26.3, and the `release/bundle/` classes pick the right build at startup.
- `release/forge-1.20.1/` builds the Forge 1.20.1 jar from the same shared sources. It holds the Forge entry point, the Forge version of the platform code (with a small mixin that keeps waterfall data on chunks), and the Forge metadata.
- `tools/hidden-client` starts the development client on its own Xvfb display with silent audio.

### Testing

- CI runs on every push to `main` and every pull request: the release script tests, the Fabric 26.3 development build, both family jars and the Forge jar, each in its own job. For `v*` tags it then publishes them on GitHub Releases and uploads them to CurseForge.
- For anything visible, generate a new world and check the waterfalls in the game on at least one 1.21.x and one 26.x version. `/wwf locate` takes you to the nearest river.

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
