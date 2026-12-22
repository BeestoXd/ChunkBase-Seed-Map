<p align="center">
  <img src="images/main.png" alt="ChunkBase Seed Map" width="760">
</p>

# ChunkBase Seed Map

A seed map inside Minecraft. **ChunkBase Seed Map** (`SeedBase`) is a client-side Fabric mod for **Minecraft 26.4.1** that shows every biome and 35 kinds of structures and terrain features of your world, in the Overworld, the Nether, and The End. Zoom in and the map turns into 3D, including places you have never been to. Pick a structure, and a marker in the world leads you to it.

![A village below a snowy mountain and cherry trees, seen on the 3D map](images/2.png)
*Zoomed in, the map is 3D. This is a Plains Village under a frozen peak, with its Ruined Portal marked.*

---

## Screenshots

Every screenshot here was taken in one world. Its seed is `-859570617296934873`, so you can type it into the Preview tab and look around yourself.

### World map
![World map with biomes, structures, and the real blocks around the player](images/1.png)
*Biomes and structures around the player. The area in the middle is drawn from the real blocks of the chunks that are loaded.*

### 3D map
![An End City and its ship on the 3D map](images/3.png)
*An End City with its ship at X 710, Z 1946. No player had been there yet: the mod builds these chunks from the seed. Press `F` to fly around.*

### The same End City in the world
![Waypoint on the elytra inside the End Ship](images/7.png)
*The waypoint of an `End City (with ship)` points at the Elytra in its item frame.*

### Preview a seed before you create the world
![Preview tab on the Create New World screen](images/4.png)
*The Preview tab on the Create New World screen, with the spawn point, structures, and all three dimensions. The Seed Finder next to it searches for a seed that has what you want near spawn.*

### Choose what to look for
![Structure list with some structures turned on](images/5.png)
*The structure list. Bright entries are on, gray ones are off.*

### Waypoint and minimap
![Waypoint on a Plains Village with the minimap in the corner](images/6.png)
*A tracked Plains Village. The minimap shows real blocks and turns with you, and dots mark mobs and dropped items.*

---

## Features

- Runs entirely on the client (`environment: client`), working in Singleplayer and on vanilla or modded Multiplayer servers when you know the world seed.
- Renders full-color biome maps and 35 toggleable features across all three dimensions:
  - Overworld: Village (biome variants and abandoned Zombie Villages), Abandoned Camp, Trial Chamber, Trail Ruins, Stronghold, Ancient City, Slime Chunk, Pillager Outpost, Woodland Mansion, Dungeon (Zombie, Skeleton, and Spider spawners), Buried Treasure, Ruined Portal, Desert Temple, Cave, Mineshaft, Ocean Monument, Lava Pool, Iron Vein, Copper Vein, Amethyst Geode, Ravine, Jungle Temple, Fossil, Shipwreck, Witch Hut, Ocean Ruin, Igloo, Enchanted Golden Apple chests, and Desert Well.
  - Nether: Nether Fortress, Bastion Remnant, Ruined Portal, and Nether Fossil.
  - The End: End City (`with ship` and `without ship` distinct icons) and outer-island End Gateway.
- Keeps the structure locator off until you ask for it. Pick what you want from the structure list on the map, or switch everything you picked on and off with the eye button. The map and minimap show biomes and real blocks either way.
- Adds a **Preview** tab to the Create New World screen: a map of the world your seed would create, with the spawn point, structures, and all three dimensions. Roll random seeds until you like one, or open it in the full map with the 3D view, then create the world.
- Finds seeds for a new world with the **Seed Finder** (a button on the Preview tab): list up to five conditions, each a structure within 100 to 2,000 blocks of spawn or a biome at spawn or within that distance, picked from a searchable list with icons where structures with kinds open like a dropdown (Village biome kinds and Zombie Village; Zombie, Skeleton and Spider Dungeon; Igloo with or without basement; large, small, clustered, warm and cold Ocean Ruins; Diamond and Coal Fossil; Underground Lava Lake and Surface Lava Pool; small, medium+ and large Iron and Copper Veins), and random seeds are checked in the background (dozens per second for most conditions) with a live count of seeds checked, speed and matches. Conditions can ask for several of a structure ("3+ Villages"), measure from 0,0 instead of spawn, look for Nether Fortresses, Bastions and other Nether structures around the Nether point below spawn, or require spawn to be on an island. **Presets...** fills in ready-made searches with icons: Island Settlement, Village Cluster, Speedrun, Mushroom Origin, Sulfur Breach and Strange New World. Each match shows how far every condition is from spawn and can be previewed on the map or used for the new world. Spawn is the vanilla spawn chunk. Dungeons, ore veins, caves, ravines, lava pools and geodes are marked slow (about half a second to several seconds per seed, dungeons longer); golden apples are left out. The finder never writes its seeds to the disk cache.
- Finds biomes on the map: the structure list has a set for each dimension and a Biomes set listing every biome of the dimension on screen (57 in the Overworld, 5 in the Nether, 5 in The End, Ice Caves included). Each biome you pick gets a pin on every patch of it in view (up to a 14 km wide view). Each pin sits on the deepest part of its patch, on a block that shows that biome on the map and in F3, on the ground in the Overworld and The End (cave biomes at the depth they were found). Pins don't move as you walk, and any of them can be tracked with the waypoint HUD.
- Places 3D in-world waypoint markers with real-time distance readouts and a top-left live Minimap HUD that turns with you and shows cardinal directions, coordinates, current biome, and tracked targets.
- Draws the minimap from the real blocks of every chunk you have loaded, with relief, water depth, and day and night light. Chunks you have not loaded yet show the seed map. In caves and in the Nether it switches to an enlarged view of the layer around you.
- Fills the screen with the world map: icon buttons along the edges, coordinates and biome of the block under the mouse on top, and a menu on every right click. Loaded chunks show their real blocks here too.
- Turns the map into 3D when you zoom in. Chunks you have loaded show their real blocks, and all others are rebuilt from the seed with Minecraft's own world generation, including trees, ores, villages, Nether forests, and End Cities. Turn and tilt the view, or press `F` to fly through it.
- Shows mobs, dropped items, and other entities around you as dots on the minimap and the world map. Entities more than 20 blocks above or below you are left out, and the ones below you get darker with depth.
- Pinpoints End Cities down to specific piece blocks: `End City (with ship)` targets the Elytra item frame inside the End Ship (`end_city/ship`), while `End City (without ship)` targets the top center of the highest `end_city/tower_top`.
- Saves scanned regions to disk in `64x64`-chunk sector files (`config/seedbase/cache/`) so reopening the map, switching dimensions, or restarting Minecraft loads previously scanned structures without rescanning, and lists cached worlds in the `Scanned Seeds` browser.
- Tracks visited structures per seed with green checkmarks that you can hide and remembers seeds automatically per multiplayer server address.

---

## Video Showcase

Watch the full in-game demonstration on YouTube: [https://www.youtube.com/watch?v=vv46a1hJiRg](https://www.youtube.com/watch?v=vv46a1hJiRg)

[![ChunkBase Seed Map Video Showcase](https://i.ytimg.com/vi/vv46a1hJiRg/maxresdefault.jpg)](https://www.youtube.com/watch?v=vv46a1hJiRg)

---

## Requirements & Installation

<!-- requirements:start -->
1. Install **Minecraft 26.4.1** with **Fabric Loader** `0.16.0` or newer (tested against `0.20.1`) and **Java 25** or newer.
2. Download and place **Fabric API** (`0.170.0+26.4.1` or newer for Minecraft `26.4.1`) into your `.minecraft/mods` folder.
3. Download `seedbase-1.0.1.0.jar` from the [Releases page](https://github.com/BeestoXd/ChunkBase-Seed-Map/releases) and drop it into `.minecraft/mods`.
4. Launch Minecraft, join a world, and press **`B`** to open the Seed Map.
<!-- requirements:end -->

---

## Controls & Commands

| Key / Command | Action |
| :--- | :--- |
| **`B` Key** | Opens the SeedBase Map screen in-game (rebindable in `Options -> Controls -> Key Binds -> SeedBase`). |
| **`N` Key** | Toggles the top-left live Minimap HUD on or off (rebindable in Controls). |
| **Left-Click Drag / `W A S D` / Scroll** | Pans across the map and zooms up to `50x`. |
| **Right-Click Map** | Opens a menu to track, teleport to, or share that spot, export the map as a PNG, or open the settings. |
| **Click Structure Icon** | Opens a menu to track it with a 3D waypoint, teleport to it, copy the `/tp` command, or mark it as completed. |
| **Right-Click Drag** (3D view) | Turns and tilts the view. `N` faces north and looks straight down again. |
| **`F` Key** (3D view) | Starts and ends flying: `W A S D` to move, `Space` and `Shift` to go up and down, drag to look, scroll to change speed. |
| **`C` Key** (map) | Centers the map on you. |
| **Eye Button** (map) | Turns the structure locator on or off. |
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
Yes. ChunkBase Seed Map is a client-only mod, so the server does not need to install it and you can join vanilla, Fabric, Paper, or Purpur servers normally. Because multiplayer servers do not send the world seed to clients, open **Seed Options** with the lowest button on the left edge of the map (or run `/seedbase seed <value>`) and enter the seed. The mod remembers that seed automatically for that server IP on future logins.

### Can this mod find or crack unknown seeds on multiplayer servers?
No. Automatic seed detection (`Read Seed From World` in Seed Options or `/seedbase scan`) only reads the seed from your own local Singleplayer world. On multiplayer servers where `/seed` is restricted and the seed is private, the mod will not guess or crack the seed for you.

### Which Minecraft version, mod loader, and Java version are supported?
<!-- faq-versions:start -->
This release targets **Minecraft 26.4.1** running on **Fabric Loader** (`>=0.16.0`, tested against `0.20.1`) with **Fabric API** (`0.170.0+26.4.1`) and **Java 25+**. Forge, NeoForge, and Quilt are not directly supported.
<!-- faq-versions:end -->

### How do I turn structures on or off?
Structures are off when you first use the mod. Click the yellow hint on the map, or the lowest button on the right edge, and pick what you want to see from the list. The eye button above it switches everything you picked off and on again, and the gear opens the same switch as `Structure Locator`. `Structures On Minimap` in the settings leaves them on the map only. If you chose features in an older version of the mod, they stay as they were.

The first time you look at the Nether or The End with the locator on, their main structures (Nether Fortress, Bastion Remnant, and End City) are picked for you if you had none there. Turn them off in the list and they stay off. End Cities only generate on the outer islands, about 1,000 blocks from the center, so zoom out to see them.

While the locator is off, nothing is searched in the background. Entries marked `(slow)` in the list (Dungeon and Enchanted Golden Apple) are only found by rebuilding chunks from the seed, which takes far more time and memory than everything else together. The button that shows the whole list leaves them out, so pick them one by one and only while you need them.

### How do I look at a seed before creating the world?
Open `Singleplayer -> Create New World` and click the **Preview** tab. Drag to move, scroll to zoom, and point at an icon to see its name and coordinates. A seed typed in the `World` tab shows up here, and `Random Seed` fills in that field for you. `Seed Finder` searches for a seed with the structures and biomes you want near spawn. The preview always shows the `Default` world type and says so when you picked another one, such as Superflat or Large Biomes. Previewed seeds leave no files behind.

### Why does Minecraft use so much memory or CPU?
Most of it is the game itself. These settings make the biggest difference:
- **Maximum memory in your launcher.** Java takes as much as you allow before it cleans up, so a limit of 6 GB can show as 7 GB in Task Manager even when the game needs half of that. 3 to 4 GB is enough for this mod with a render distance up to 16.
- **Render distance and maximum framerate.** Both cost far more than the mod. Every step of render distance adds chunks to keep in memory, and an uncapped framerate keeps the CPU busy all the time.
- **Structures you don't need**, above all the `(slow)` ones. Searches run on at most four low-priority threads and stop when you close the map; after that only the area of the minimap is searched.

### Why do some structures stay hidden until I zoom in?
Most structures in every dimension (Villages, Outposts, Temples, Monuments, Ancient Cities, Trial Chambers, Ruined Portals, Fortresses, Bastions, End Cities, End Gateways, and more) stay on the map up to a view about 57 km wide, so you can plan routes across a whole region like on ChunkBase. High-density features such as Dungeons, Iron and Copper Veins, Caves, Ravines, Lava Pools, Fossils, Amethyst Geodes, and Slime Chunks can have hundreds or thousands of markers in a single zoomed-out view, and a few structures (Mineshafts, Desert Wells) are either very numerous or slow to compute. To keep the map responsive, those unlock across zoom area tiers (`2,500` chunks for micro features, `40,000` chunks for dense underground features, `786,432` chunks for Mineshafts and Desert Wells, and `6,291,456` chunks for everything else, including Shipwrecks and Ocean Ruins). Scroll the mouse wheel to zoom in, or click the yellow hint at the top of the map to jump straight to the required zoom level. When icons would overlap, they merge into one icon with a number showing how many structures are there; click it to zoom in on that spot.

### Why doesn't the map rescan from scratch every time I reopen it?
Every scanned area of the worlds you play, across Overworld, Nether, and The End, is written to a persistent sector cache on disk (`64x64` chunks per sector file). Closing and reopening the map, switching dimensions, or restarting the game reloads cached structures directly from disk. You can also click **`Scanned`** in Seed Options to inspect cached structure counts per dimension and switch back to any previously scanned seed.

### How does End City tracking distinguish cities with an End Ship from cities without one?
The End City locator runs full piece-generation layout checks for every valid End City start:
- Cities that generate an `end_city/ship` piece use the winged **`End City (with ship)`** icon, and 3D tracking points directly to the **Elytra item frame** inside the ship cabin (snapping to the live `ItemFrame` entity once the chunk loads).
- Cities without a ship use the standard **`End City (without ship)`** icon, and 3D tracking points to the top center of the highest **`end_city/tower_top`** piece.

### Why does a structure on my server not match the map?
Three things commonly cause differences between predicted coordinates and a multiplayer world:
1. The entered seed is wrong, or the server uses separate seeds per dimension (a common option on Paper and Purpur servers, where Nether or End has its own seed).
2. The chunk was generated in an earlier Minecraft version before the world was upgraded to `26.4.1`.
3. The world runs server-side terrain or structure datapacks/mods (such as Terralith, Tectonic, or custom structure spacing configs) that change biome layouts or placement salts.

### How do I mark a structure as visited or remove a 3D waypoint?
Click any structure icon on the map to open its menu. From there you can mark it as completed (which places a green checkmark over the icon on the map) or start and stop 3D tracking. Completed structures are saved per seed and can be hidden with the checkmark button on the right edge of the map. To clear an active 3D waypoint at any time, right-click the map and choose **`Stop Tracking`**, or run `/seedbase wp clear`.

### Why does a chunk look slightly different in 3D than in my world?
Chunks you have not loaded are rebuilt from the seed. Terrain, structures, and ores match the real world almost block for block, but where the features of two neighboring chunks meet, Minecraft's result depends on which chunk was visited first, so a tree or a plant can differ. Buildings, mined blocks, and terrain from data packs or older versions only show in chunks you have loaded.

### How do I turn off the 3D view or the entity dots?
Click the cube button on the left edge of the map to keep it flat, or the face button on the right edge to hide the dots. Both are also in the settings behind the gear.

### How do I turn off the corner minimap or change keybinds?
Press **`N`** in-game or run `/seedbase minimap off` to hide the minimap HUD. To change either **`B`** (`Open Seed Map`) or **`N`** (`Toggle Minimap`), open `Options -> Controls -> Key Binds` and scroll to the **SeedBase** category.

### Where are configuration files and cached structure data saved?
Everything is stored locally inside your Minecraft profile under `config/seedbase/`:
- `config/seedbase/seeds.json` stores saved server seeds, active feature toggles, minimap visibility, map settings, and last map zoom.
- `config/seedbase/completed.json` stores per-seed completed structure checkmarks.
- `config/seedbase/cache/<dimension>/<seed>/` stores binary `s.<sx>.<sz>.bin` sector cache files. Deleting this `cache` folder safely resets cached scans without losing your saved seeds or checkmarks.

### Is it safe to use on public servers?
ChunkBase Seed Map runs purely client-side and sends no custom network packets to the server. Even so, many survival SMP and competitive servers prohibit seed maps, structure locators, or entity radars in their rules. Always check your server's allowed-mods list before using it on multiplayer. Servers can also turn off the radar, cave maps, and the seed map; the mod tells you when one does.

---

## For Server Owners

You can turn parts of this mod off for everyone on your server, without installing anything. Put one or more of these codes in a system message that players get when they join. The game does not show them.

| Code | Turns off |
| :--- | :--- |
| `§s§e§e§d§b§a§s§e§n§o§r§a§d§a§r` | The dots for mobs, players, and items |
| `§s§e§e§d§b§a§s§e§n§o§c§a§v§e§s` | Cave maps and the fixed cave height, also in the Nether |
| `§s§e§e§d§b§a§s§e§n§o§s§e§e§d§m§a§p` | Everything that comes from the seed: biomes, structures, slime chunks, and chunks nobody has visited |
| `§n§o§m§i§n§i§m§a§p` | The minimap in the corner |
| `§s§e§e§d§b§a§s§e§r§e§s§e§t` | Nothing: allows everything again |

The codes that Xaero's Minimap and World Map document for servers work here as well, so `§f§a§i§r§x§a§e§r§o` turns off the radar and cave maps in both mods. If you already send it, you don't need to change anything.

The rules last until the player leaves. They have to arrive as plain text with the section signs in it, so a plugin that turns `§` into colors first will lose them. In a data pack, `tellraw @a "..."` works.

On servers the 3D view never shows ores that only the cave height cuts open. They are drawn as plain rock.

---

## What if I find a bug?

If you run into a crash, visual glitch, FPS drop, or an inaccurate biome or structure location, please report it on the [GitHub Issue Tracker](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new/choose).

Before opening a new ticket:
1. Search [existing issues](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues) to check whether the problem has already been reported.
2. Check the [Releases page](https://github.com/BeestoXd/ChunkBase-Seed-Map/releases) to verify it still happens on the latest release or `v*-pre` nightly build.

When submitting a report, open the matching form and include the details below so the problem can be reproduced quickly:
- Open a [Bug Report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=bug_report.yml) for crashes, UI glitches, or broken keybinds/HUD, and attach your Minecraft version (`26.4.1`), Fabric Loader & Fabric API versions, SeedBase version, list of installed mods, steps to reproduce, and `.minecraft/logs/latest.log` (plus the crash report from `.minecraft/crash-reports/` if the game crashed).
- Open a [Structure / Biome Inaccuracy report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=structure_inaccuracy.yml) for wrong coordinates, missing structures, or mismatched ship/spawner variants, and include the exact numeric world seed, dimension (`Overworld`, `Nether`, or `The End`), block coordinates (`X, Y, Z`), confirmation that the world was generated in vanilla `26.4.1` without worldgen datapacks, and a screenshot comparing the map against `/locate` or the in-game world.
- Open a [Performance / Lag Issue report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=performance_issue.yml) for stutters, slow scanning, or high memory usage, and include your zoom level, the structures turned on in the structure list, dimension, allocated JVM RAM, and system specs.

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
