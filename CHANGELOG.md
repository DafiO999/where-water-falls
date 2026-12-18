# 0.7.1 — Basalt amphitheater fixes

## Fixes

- **No more floating rock at colossal basalt amphitheaters.** Basalt no longer sits on the falling water at the top of the falls, the bank beside the feeder lake no longer rises as a lone pillar, and no thin slab of rock hangs in the air in front of the curtain. Overhanging columns now always rest on the cliff beside them.
- **The plunge pool is fully enclosed.** Its edges no longer have open shafts or caves beside the water, so no walls of water stand in the air.
- **The river below the amphitheater keeps its water.** The edge of the structure no longer cuts dry gaps into the river at the outlet.

Amphitheaters in parts of a world that were generated before this update keep their old terrain. New ones generate clean.

# 0.7.0 — Forge 1.20.1, Minecraft 1.21 and 26.4

## Minecraft versions and loaders
- New: Minecraft 1.20.1 on Forge.
- New: Minecraft 1.21 and 26.4 on Fabric and NeoForge.
- Three files now: one for Minecraft 1.21–1.21.11 and one for 26.1–26.4, each working on both Fabric and NeoForge, and one for Forge 1.20.1. Pick the one that matches your game. Fabric still requires Fabric API.

Waterfalls generate the same way as in 0.6.0. Existing worlds keep their terrain.

# 0.6.0 — World generation mods

This update makes waterfalls generate properly in worlds made with popular world generation mods. Worlds without them get the same waterfall sites as before.

## World generation mods

- **Terralith, Biomes O' Plenty and Oh The Biomes We've Gone biomes now get waterfalls.** Alpine, glacier, jungle, badlands, savanna and lowland falls appear in the matching modded biomes. Examples include Terralith's Bryce Canyon and tropical jungle, Biomes O' Plenty's redwood forest and prairie, and Oh The Biomes We've Gone's sakura grove.
- **Other biome mods are recognized too** when their biomes are marked as mountains, jungles, badlands, savannas or plains in the shared biome tags that most biome mods use.
- **Waterfalls follow Tectonic's taller terrain.** Its high slopes add more alpine cascades and hillside falls, and colossal savanna terraces are easier to find.
- **Falls build on modded ground.** Banks and ledges use the stones, sandstones and soils of Biomes O' Plenty and Oh The Biomes We've Gone, such as white sandstone, red rock and dacite.
- **Shores match the sand.** A fall on red sand is lined with red sandstone, and one on black sand with black sandstone.
- **No falls on floating islands.** Terralith's skylands get no waterfalls, and colossal falls are no longer placed on top of hollow overhangs.
- **Wastelands stay barren.** Biomes O' Plenty's wastelands no longer get the terracotta canyon falls.
- **Hanging plants clear from falling water.** Modded vines and moss no longer block falls under the open sky. Hanging growth inside caves stays.

## Fixes

- Fixed alpine cascades reaching outside their area while clearing very large trees. With big modded trees this logged world generation errors in Minecraft 26.3.

## Known issues with other mods

- **Tectonic 3.1.0 beta 2** fails to start with the latest Lithostitched. Use Tectonic 3.0.32.
- **Terralith with Oh The Biomes We've Gone** cannot create a world on NeoForge 1.21.1, with or without Where Water Falls.
- **Colossal coastal cliffs are rare with Terralith**, because its coasts seldom rise high enough right beside the sea.

## Tested with

- Minecraft 26.3 on Fabric with Terralith 2.6.5, Tectonic 3.0.32 and Biomes O' Plenty 26.3.0.0.18, alone and together.
- Minecraft 1.21.1 on NeoForge with Terralith, Tectonic and Biomes O' Plenty together, and with Biomes O' Plenty and Oh The Biomes We've Gone 2.6.4 together.
- Minecraft 1.21.5 on Fabric with Terralith, and Minecraft 26.1.2 on NeoForge without other mods.

Existing worlds keep their generated terrain. The changes apply to newly generated chunks.

# 0.5.0 — First release

- For every Minecraft release from 1.21.1 to 1.21.11 and 26.1 to 26.3. One jar covers 1.21.1–1.21.11 and another 26.1–26.3, each for both Fabric and NeoForge. Fabric requires Fabric API.
- Rare waterfalls in the Overworld, built from flowing water and the rock, sand and soil around them. No new blocks.
- Hillside springs and tall cliff falls that emerge from rock faces or collect in ponds and grottoes.
- Giant horseshoe, fan and curtain falls that join rivers, lakes and the sea, with rock ribs, ledges behind the curtain and rounded plunge pools.
- Cascades shaped by their biome: alpine tarns, badlands slot canyons, jungle cloud forests, basalt amphitheaters, glacier shelves, coastal headlands, limestone caverns and savanna terraces.
- Nine colossal designs: larger versions of those eight landscapes and a Niagara-inspired horseshoe with a side curtain, a wooded island, a basin and a gorge. Find them with `/locate structure`.
- Ponds get lily pads, seagrass and sugar cane, and cave pools become dripstone grottoes or lush cave lakes. Large falls throw up spray and can be heard near their base.
