<p align="center">
  <img src="images/main.png" alt="ChunkBase Seed Map" width="760">
</p>

# ChunkBase Seed Map

**ChunkBase Seed Map** (`SeedBase`) is a client-side Fabric mod for **Minecraft 26.4** that brings an interactive ChunkBase-style biome and structure map directly inside the game. Browse biomes, slime chunks, and 35 structure and terrain features across the Overworld, Nether, and The End, track targets in 3D space with an on-screen waypoint HUD, and view nearby terrain on a live corner minimap.

---

## Features

- Runs entirely on the client (`environment: client`), working in Singleplayer and on vanilla or modded Multiplayer servers when you know the world seed.
- Renders full-color biome maps and 35 toggleable features across all three dimensions:
  - Overworld: Village (biome variants and abandoned Zombie Villages), Abandoned Camp, Trial Chamber, Trail Ruins, Stronghold, Ancient City, Slime Chunk, Pillager Outpost, Woodland Mansion, Dungeon (Zombie, Skeleton, and Spider spawners), Buried Treasure, Ruined Portal, Desert Temple, Cave, Mineshaft, Ocean Monument, Lava Pool, Iron Vein, Copper Vein, Amethyst Geode, Ravine, Jungle Temple, Fossil, Shipwreck, Witch Hut, Ocean Ruin, Igloo, Enchanted Golden Apple chests, and Desert Well.
  - Nether: Nether Fortress, Bastion Remnant, Ruined Portal, and Nether Fossil.
  - The End: End City (`with ship` and `without ship` distinct icons) and outer-island End Gateway.
- Finds biomes on the map: the Features drawer has a Structures dropdown and a Biomes dropdown listing every biome of the dimension on screen (57 in the Overworld, 5 in the Nether, 5 in The End, Ice Caves included). Each biome you pick gets a pin on every patch of it in view (up to a 14 km wide view). Each pin sits on the deepest part of its patch, on a block that shows that biome on the map and in F3, on the ground in the Overworld and The End (cave biomes at the depth they were found). Pins don't move as you walk, and any of them can be tracked with the waypoint HUD.
- Previews a world before it exists: the Create New World screen gets a **Preview** tab next to Game, World and More. **Open Map Preview** shows the same map (biomes, structure and biome pins, Features drawer) for the seed in the World tab, with the world spawn marked; an empty seed box is filled with a random seed so the world you create is the one you looked at. **Random Seed** rolls a new seed.
- Finds seeds for a new world with the **Seed Finder** (Preview tab): list up to five conditions, each a structure within 100 to 2,000 blocks of spawn or a biome at spawn or within that distance, picked from a searchable list with icons where structures with kinds open like a dropdown (Village biome kinds and Zombie Village; Zombie, Skeleton and Spider Dungeon; Igloo with or without basement; large, small, clustered, warm and cold Ocean Ruins; Diamond and Coal Fossil; Underground Lava Lake and Surface Lava Pool; small, medium+ and large Iron and Copper Veins), and random seeds are checked in the background (dozens per second for most conditions) with a live count of seeds checked, speed and matches. Conditions can ask for several of a structure ("3+ Villages"), measure from 0,0 instead of spawn, look for Nether Fortresses, Bastions and other Nether structures around the Nether point below spawn, or require spawn to be on an island. **Presets...** fills in ready-made searches with icons: Island Settlement, Village Cluster, Speedrun, Mushroom Origin, Sulfur Breach and Strange New World. Each match shows how far every condition is from spawn and can be previewed on the map or used for the new world. Spawn is the vanilla spawn chunk. Dungeons, ore veins, caves, ravines, lava pools and geodes are marked slow (about half a second to several seconds per seed, dungeons longer); golden apples are left out. The finder never writes its seeds to the disk cache.
- Places 3D in-world waypoint markers with real-time distance readouts and a top-left live Minimap HUD showing cardinal directions, coordinates, current biome, and tracked targets.
- Pinpoints End Cities down to specific piece blocks: `End City (with ship)` targets the Elytra item frame inside the End Ship (`end_city/ship`), while `End City (without ship)` targets the top center of the highest `end_city/tower_top`.
- Saves scanned regions to disk in `64x64`-chunk sector files (`config/seedbase/cache/`) so reopening the map, switching dimensions, or restarting Minecraft loads previously scanned structures without rescanning, and lists cached worlds in the `Scanned Seeds` browser.
- Tracks visited structures per seed with toggleable green checkmarks (`Done: ON/OFF`) and remembers seeds automatically per multiplayer server address.

---

## Video Showcase

Watch the full in-game demonstration on YouTube: [https://www.youtube.com/watch?v=vv46a1hJiRg](https://www.youtube.com/watch?v=vv46a1hJiRg)

[![ChunkBase Seed Map Video Showcase](https://i.ytimg.com/vi/vv46a1hJiRg/maxresdefault.jpg)](https://www.youtube.com/watch?v=vv46a1hJiRg)

---

## Screenshots

### Interactive Biome & Structure Map
![Overworld interactive biome and structure map](images/1.png)
*Full-screen Overworld map displaying biomes, dungeons by spawner type, mineshafts, iron and copper veins, ruined portals, villages, and completed checkmarks.*

### Feature Filter Drawer
![Visible Features drawer across dimensions](images/2.png)
*ChunkBase-style `Visible Features` drawer with quick `All ON`, `All OFF`, and `Done: ON` controls grouped across Overworld, Nether, and The End.*

### In-World 3D Waypoint & Live Minimap (Ruined Portal)
![3D HUD waypoint tracking a Ruined Portal](images/3.png)
*3D HUD marker guiding you straight to a tracked Ruined Portal alongside the corner minimap with live coordinates and biome readout.*

### Village Waypoint Tracking
![3D HUD waypoint tracking a Plains Village](images/4.png)
*Tracking a Plains Village directly in-game after selecting its icon on the seed map.*

### Exact End City (With Ship) Tracking
![Exact End City with ship waypoint on Elytra item frame](images/5.png)
*`End City (with ship)` waypoint locked directly onto the Elytra item frame inside the End Ship.*

---

## Requirements & Installation

<!-- requirements:start -->
1. Install **Minecraft 26.4** with **Fabric Loader** `0.16.0` or newer (tested against `0.20.1`) and **Java 25** or newer.
2. Download and place **Fabric API** (`0.169.4+26.4` or newer for Minecraft `26.4`) into your `.minecraft/mods` folder.
3. Download `seedbase-1.0.1.0.jar` from the [Releases page](https://github.com/BeestoXd/ChunkBase-Seed-Map/releases) and drop it into `.minecraft/mods`.
4. Launch Minecraft, join a world, and press **`B`** to open the Seed Map.
<!-- requirements:end -->

---

## Controls & Commands

| Key / Command | Action |
| :--- | :--- |
| **`B` Key** | Opens the SeedBase Map screen in-game (rebindable in `Options -> Controls -> Key Binds -> SeedBase`). |
| **`N` Key** | Toggles the top-left live Minimap HUD on or off (rebindable in Controls). |
| **Left-Click Drag / Scroll** | Pans across the map and zooms between `1px = 128m` and `4.0x`. |
| **Click Structure Icon** | Opens the structure details popup to track a 3D waypoint, mark as done, or copy/paste `/tp` coordinates. |
| **Click Numbered Icon** | Zooms in on a spot where several structure icons overlap, until they split apart. |
| `/seedbase` or `/seedmap` | Opens the SeedBase Map screen. |
| `/seedbase scan` | Reads and applies the world seed automatically from the integrated server (Singleplayer only). |
| `/seedbase seed` | Prints the currently active world seed in chat. |
| `/seedbase seed <value>` | Sets and saves the world seed for the current world or multiplayer server (accepts numeric seeds or text strings). |
| `/seedbase seed clear` or `/seedbase clear` | Clears the active and saved seed for the current world or server. |
| `/seedbase locate <structure>` | Finds the nearest structure of that type within 8,000 blocks, prints clickable `/tp` coordinates, and sets a 3D waypoint. |
| `/seedbase minimap [on\|off]` | Toggles or explicitly enables/disables the corner Minimap HUD. |
| `/seedbase waypoint clear` or `/seedbase wp clear` | Removes the active 3D in-world waypoint marker. |

---

## Frequently Asked Questions (FAQ)

### Does this mod work on multiplayer servers?
Yes. ChunkBase Seed Map is a client-only mod, so the server does not need to install it and you can join vanilla, Fabric, Paper, or Purpur servers normally. Because multiplayer servers do not send the world seed to clients, click **`Set Seed`** in the top-right corner of the map (or run `/seedbase seed <value>`) and enter the seed. The mod remembers that seed automatically for that server IP on future logins.

### Can this mod find or crack unknown seeds on multiplayer servers?
No. Automatic seed detection (`Get seed` in the GUI or `/seedbase scan`) only reads the seed from your own local Singleplayer world. On multiplayer servers where `/seed` is restricted and the seed is private, the mod will not guess or crack the seed for you.

### Which Minecraft version, mod loader, and Java version are supported?
<!-- faq-versions:start -->
This release targets **Minecraft 26.4** running on **Fabric Loader** (`>=0.16.0`, tested against `0.20.1`) with **Fabric API** (`0.169.4+26.4`) and **Java 25+**. Forge, NeoForge, and Quilt are not directly supported.
<!-- faq-versions:end -->

### Why do some structures stay hidden until I zoom in?
Most structures in every dimension (Villages, Outposts, Temples, Monuments, Ancient Cities, Trial Chambers, Ruined Portals, Fortresses, Bastions, End Cities, End Gateways, and more) stay on the map up to a view about 57 km wide, so you can plan routes across a whole region like on ChunkBase. High-density features such as Dungeons, Iron and Copper Veins, Caves, Ravines, Lava Pools, Fossils, Amethyst Geodes, and Slime Chunks can have hundreds or thousands of markers in a single zoomed-out view, and a few structures (Mineshafts, Desert Wells) are either very numerous or slow to compute. To keep the map responsive, those unlock across zoom area tiers (`2,500` chunks for micro features, `40,000` chunks for dense underground features, `786,432` chunks for Mineshafts and Desert Wells, and `6,291,456` chunks for everything else, including Shipwrecks and Ocean Ruins). Scroll the mouse wheel to zoom in, or click the zoom hint banner at the top of the map to jump straight to the required zoom level. When icons would overlap, they merge into one icon with a number showing how many structures are there; click it to zoom in on that spot.

### Why doesn't the map rescan from scratch every time I reopen it?
Every scanned area across Overworld, Nether, and The End is written to a persistent sector cache on disk (`64x64` chunks per sector file). Closing and reopening the map, switching dimensions, or restarting the game reloads cached structures directly from disk. You can also click **`Scanned Seeds`** in the map screen to inspect cached structure counts per dimension and switch back to any previously scanned seed.

### How does End City tracking distinguish cities with an End Ship from cities without one?
The End City locator runs full piece-generation layout checks for every valid End City start:
- Cities that generate an `end_city/ship` piece use the winged **`End City (with ship)`** icon, and 3D tracking points directly to the **Elytra item frame** inside the ship cabin (snapping to the live `ItemFrame` entity once the chunk loads).
- Cities without a ship use the standard **`End City (without ship)`** icon, and 3D tracking points to the top center of the highest **`end_city/tower_top`** piece.

### Why does a structure on my server not match the map?
Three things commonly cause differences between predicted coordinates and a multiplayer world:
1. The entered seed is wrong, or the server uses separate seeds per dimension (a common option on Paper and Purpur servers, where Nether or End has its own seed).
2. The chunk was generated in an earlier Minecraft version before the world was upgraded to `26.4`.
3. The world runs server-side terrain or structure datapacks/mods (such as Terralith, Tectonic, or custom structure spacing configs) that change biome layouts or placement salts.

### How do I mark a structure as visited or remove a 3D waypoint?
Click any structure icon on the map to open its popup card. From there you can toggle its completed state (which places a green checkmark over the icon on the map) or start/stop 3D tracking. Completed checkmarks are saved per seed and can be hidden globally with the **`Done: ON/OFF`** button inside the `Features` drawer. To clear an active 3D waypoint at any time, click **`Untrack`** on the map screen or run `/seedbase wp clear`.

### How do I turn off the corner minimap or change keybinds?
Press **`N`** in-game or run `/seedbase minimap off` to hide the minimap HUD. To change either **`B`** (`Open Seed Map`) or **`N`** (`Toggle Minimap`), open `Options -> Controls -> Key Binds` and scroll to the **SeedBase** category.

### Where are configuration files and cached structure data saved?
Everything is stored locally inside your Minecraft profile under `config/seedbase/`:
- `config/seedbase/seeds.json` stores saved server seeds, active feature toggles, minimap visibility, and last map zoom.
- `config/seedbase/completed.json` stores per-seed completed structure checkmarks.
- `config/seedbase/cache/<dimension>/<seed>/` stores binary `s.<sx>.<sz>.bin` sector cache files. Deleting this `cache` folder safely resets cached scans without losing your saved seeds or checkmarks.

### Is it safe to use on public servers?
ChunkBase Seed Map runs purely client-side and sends no custom network packets to the server. Even so, many survival SMP and competitive servers prohibit seed maps or structure locators in their rules. Always check your server's allowed-mods list before using it on multiplayer.

---

## What if I find a bug?

If you run into a crash, visual glitch, FPS drop, or an inaccurate biome or structure location, please report it on the [GitHub Issue Tracker](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new/choose).

Before opening a new ticket:
1. Search [existing issues](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues) to check whether the problem has already been reported.
2. Check the [Releases page](https://github.com/BeestoXd/ChunkBase-Seed-Map/releases) to verify it still happens on the latest release or `v*-pre` nightly build.

When submitting a report, open the matching form and include the details below so the problem can be reproduced quickly:
- Open a [Bug Report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=bug_report.yml) for crashes, UI glitches, or broken keybinds/HUD, and attach your Minecraft version (`26.4`), Fabric Loader & Fabric API versions, SeedBase version, list of installed mods, steps to reproduce, and `.minecraft/logs/latest.log` (plus the crash report from `.minecraft/crash-reports/` if the game crashed).
- Open a [Structure / Biome Inaccuracy report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=structure_inaccuracy.yml) for wrong coordinates, missing structures, or mismatched ship/spawner variants, and include the exact numeric world seed, dimension (`Overworld`, `Nether`, or `The End`), block coordinates (`X, Y, Z`), confirmation that the world was generated in vanilla `26.4` without worldgen datapacks, and a screenshot comparing the map against `/locate` or the in-game world.
- Open a [Performance / Lag Issue report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=performance_issue.yml) for stutters, slow scanning, or high memory usage, and include your zoom level, enabled features in the `Features` drawer, dimension, allocated JVM RAM, and system specs.

---

## Building from Source

<!-- build-source:start -->
Requires **JDK 25** or newer:

```bash
./gradlew build
```

On Windows PowerShell or Command Prompt:

```powershell
.\gradlew.bat build
```

The compiled mod JAR is output to `build/libs/seedbase-1.0.1.0.jar`.
<!-- build-source:end -->

---

## Contributing

Contributions, bug reports, and locator accuracy fixes are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) for local JDK 25 + Fabric Loom setup, package architecture, disk-cache versioning rules, Conventional Commit requirements, and the Pull Request checklist.

---

## License

Released under the [MIT License](LICENSE).
