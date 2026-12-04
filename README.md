# SeedBase Mod (Fabric) — Minecraft 26.3

An in-game interactive seed map and seed cracking mod for **Fabric** on Minecraft **26.3**. Directly inspired by ChunkBase, SeedBase allows players to view a complete interactive map in-game with biomes, slime chunks, player position, all 34 structure locations, and an **embedded In-Game Seed Cracking Engine** to discover multiplayer world seeds without OP permissions.

---

## 🌟 Built-In Multiplayer Seed Cracking Engine

When playing on multiplayer servers where `/seed` is blocked (`Unknown or incomplete command`), SeedBase provides two mathematical seed reconstruction methods directly inside the mod:

### Method 1: Instant Dungeon Spawner Solver (Fastest — ~1 second)
1. Find any standard Monster Room / Dungeon (Zombie, Skeleton, or Spider spawner underground).
2. Stand inside the room near the spawner.
3. Run the command:
   ```text
   /seedbase crack dungeon
   ```
4. **How it works**: The mod analyzes the exact pattern of cobblestone vs mossy cobblestone on the dungeon floor (each block has a 25% mossy chance evaluated via Minecraft's PRNG). By reversing the LCG state and matching the player's current biome, the mod cracks the 64-bit world seed immediately!

### Method 2: Multi-Structure Position Solver
If you haven't found a dungeon yet, you can solve the seed using any 2 structures you visit in the world:
1. Walk to the center of your first structure (e.g., Village):
   ```text
   /seedbase crack add village
   ```
2. Walk to your second structure (e.g., Desert Temple, Witch Hut, Trial Chamber, Pillager Outpost):
   ```text
   /seedbase crack add desert_temple
   ```
3. Run the solver:
   ```text
   /seedbase crack start
   ```
   *(Or click the **Crack Seed** button in the Map GUI!)*
4. The mod runs a multi-threaded progressive search across structure chunk grid offsets, solves the 48-bit base seed, and verifies the 64-bit seed using biome sampling!

---

## 🗺️ Interactive Map GUI Features

* **Complete Feature Parity**: 34 toggleable features matching ChunkBase (Featured, New, Overworld, Nether and End).
* **Interactive Drawer**: Click **Features (X)** to open the ChunkBase-style selection drawer with clean pill badges.
* **Pan & Zoom**: Drag with left-click, scroll with mouse wheel (0.1x to 4.0x zoom).
* **Slime Chunks Overlay**: Translucent green overlay on valid slime chunks.
* **Structure Hover Tooltips**: Displays structure name, exact coordinates `[X, Y, Z]`, distance from player, and click-to-copy `/tp` command.
* **Crack Seed & Set Seed Buttons**: Easily trigger in-mod cracking or manually paste seeds in the top bar.

---

## ⌨️ Controls & Commands

| Key / Command | Action |
| :--- | :--- |
| **`B` Key** | Opens the SeedBase Map GUI directly in-game. |
| `/seedbase` or `/seedmap` | Opens the SeedBase Map GUI. |
| `/seedbase crack` | Displays current status and cracking instructions. |
| `/seedbase crack dungeon` | Scans the current monster room floor and cracks the seed instantly. |
| `/seedbase crack add <type>` | Records the current position as a structure (`village`, `desert_temple`, `witch_hut`, `trial_chamber`, etc.). |
| `/seedbase crack start` | Starts multi-threaded seed cracking from recorded structures. |
| `/seedbase crack clear` | Clears recorded structure points. |
| `/seedbase seed` | Displays the active world seed. |
| `/seedbase seed <value>` | Manually sets and saves the seed for this server. |
| `/seedbase scan` | Queries `/seed` from the server (with automatic error suppression if restricted). |
| `/seedbase locate <structure>` | Finds nearest structure candidate with clickable teleport coordinates. |

---

## 🔨 Building the Mod

To compile the mod into a production `.jar` file:

```cmd
.\build.bat
```

The resulting Fabric mod JAR is located in `build/libs/seedbase-1.0.0.jar`.
