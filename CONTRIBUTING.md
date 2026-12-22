# Contributing to ChunkBase Seed Map

Thank you for your interest in contributing to **ChunkBase Seed Map** (`SeedBase`). This guide covers reporting bugs, setting up a local development environment, understanding the mod's internal architecture, adding or fixing structure locators, and submitting Pull Requests that pass automated CI checks.

---

## Ways to Contribute

- Report crashes, UI bugs, performance regressions, or inaccurate biome and structure coordinates with reproducible seeds.
- Fix or refine vanilla worldgen structure and feature locators in `net.seedbase.core`.
- Improve map rendering, zoom scaling, HUD readability, keyboard navigation, or disk-cache efficiency.
- Add unit tests for seed math, locator coordinates, and cache serialization.
- Improve documentation and usage examples.

---

## Reporting Bugs & Requesting Features

Use the structured forms on the [GitHub Issue Tracker](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new/choose) so maintainers have everything needed to reproduce your report:

1. Search [open and closed issues](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues) first to avoid duplicates.
2. Test against the latest release or `v*-pre` nightly build on the [Releases page](https://github.com/BeestoXd/ChunkBase-Seed-Map/releases).
3. Choose the matching template:
   - [Bug Report](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=bug_report.yml) for crashes, broken keybinds, rendering glitches, or config errors. Attach `.minecraft/logs/latest.log` and any crash report from `.minecraft/crash-reports/`.
   - [Structure / Biome Inaccuracy](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=structure_inaccuracy.yml) for missing structures, offset coordinates, or wrong spawner/End Ship variants. Always provide the exact 64-bit numeric world seed, dimension (`Overworld`, `Nether`, or `The End`), block coordinates (`X, Y, Z`), and confirmation that the world was generated in vanilla Minecraft without worldgen datapacks.
   - [Performance / Lag Issue](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=performance_issue.yml) for frame drops, slow scanning, or high memory usage. Include your zoom level, the structures turned on in the structure list, allocated JVM RAM, and hardware specs.
   - [Feature Request](https://github.com/BeestoXd/ChunkBase-Seed-Map/issues/new?template=feature_request.yml) for proposing new map tools, HUD options, or vanilla worldgen features.

---

## Development Setup

### Prerequisites

<!-- contributing-prereqs:start -->
- **JDK 25** or newer (Eclipse Temurin 25 is used in CI).
- **Git** for cloning and branching.
- Target stack configured via Gradle Wrapper: **Minecraft 26.4.1**, **Fabric Loader** `0.20.1` (minimum `>=0.16.0`), and **Fabric API** `0.170.0+26.4.1`.
<!-- contributing-prereqs:end -->

### Clone & Build

1. Fork the repository on GitHub and clone your fork locally:

   ```bash
   git clone https://github.com/<your-username>/ChunkBase-Seed-Map.git
   cd ChunkBase-Seed-Map
   ```

2. Build and package the mod JAR using the included Gradle Wrapper (no separate Gradle installation required):

   ```bash
   # Linux / macOS
   ./gradlew clean build --no-daemon

   # Windows PowerShell / CMD
   .\gradlew.bat clean build --no-daemon
   ```

   On Windows, you can also run `.\build.bat`. Compiled artifacts are written to `build/libs/`.

3. Launch a development Minecraft client directly from Gradle:

   ```bash
   # Linux / macOS
   ./gradlew runClient

   # Windows PowerShell / CMD
   .\gradlew.bat runClient
   ```

4. For IDE setup (IntelliJ IDEA or VS Code with Java + Gradle extensions), open `build.gradle` as a Gradle project and set the Gradle JVM to **JDK 25**. Run `./gradlew genSources` if you want navigable Minecraft `26.4.1` sources attached in your IDE.

---

## Project Architecture

All Java sources live under `src/main/java/net/seedbase/`:

- `net.seedbase` (`SeedBaseMod`) and `net.seedbase.client` (`SeedBaseClient`) register client entrypoints, keybindings (`B` to open the map, `N` to toggle the minimap), HUD layers, and join/disconnect cache lifecycle hooks.
- `net.seedbase.command` (`SeedBaseCommand`) registers `/seedbase` and `/seedmap` client-side Brigadier commands (`scan`, `seed`, `clear`, `locate`, `minimap`, `waypoint clear` / `wp clear`).
- `net.seedbase.config` (`SeedConfigManager`, `CompletedManager`) manages atomic JSON persistence under `config/seedbase/seeds.json` and `config/seedbase/completed.json`.
- `net.seedbase.core` contains seed state (`SeedManager`), biome generation and `/locate biome` pins (`BiomeMapProvider`, `BiomeColorHelper`, `WorldTerrainProvider`, `BiomeLocator`), dispatcher and filtering logic (`StructureType`, `StructureCalculator`), the threads every search runs on (`SearchPool`), what a server has turned off (`ServerRules`), persistent binary sector storage (`StructureDiskCache`), slime chunk math (`SlimeChunkCalculator`), the new-world seed finder (`SeedFinder`), and individual vanilla structure/feature locators (`AncientCityLocator`, `BuriedTreasureLocator`, `CarverLocator`, `DesertTempleLocator`, `DungeonLocator`, `EndCityLocator`, `EndGatewayLocator`, `GoldenAppleLocator`, `IceCaveLocator`, `JigsawStructureLocator`, `JunglePyramidLocator`, `MineshaftLocator`, `NetherStructureLocator`, `OceanMonumentLocator`, `OreVeinLocator`, `PillagerOutpostLocator`, `RuinedPortalLocator`, `StrongholdLocator`, `SurfaceAndOceanLocators`, `VanillaJigsawLocators`, `VillageLocator`, `WitchHutLocator`, `WoodlandMansionLocator`, `WorldFeatureLocator`).
- `net.seedbase.gui` (`SeedMapScreen`, `ScannedSeedsScreen`, `SeedFinderScreen`, `SeedFinderPickScreen`, `BiomeTileManager`, `MinimapHudRenderer`, `MinimapLayout`, `SurfaceMapManager`, `SurfaceShading`, `BlockColorTable`, `EntityRadar`, `PlayerArrow`, `StructureIconRenderer`, `DirectionPointerRenderer`) implements the interactive map screen, scanned-seeds browser, seed finder, tile renderer, and corner minimap HUD. `SurfaceMapManager` reads loaded chunks into the block map that the minimap and the world map share, with colors from `BlockColorTable` and light from `SurfaceShading`.
- `net.seedbase.gui.map` (`MapIcon`, `MapButton`, `MapMenu`, `MapStyle`, `FeatureSidebar`, `MapSettingsScreen`) holds the controls of the world map. Its icons are drawn in code, pixel by pixel.
- `net.seedbase.gui.preview` (`SeedPreviewTab`, `PreviewMap`) is the Preview tab of the Create New World screen. It works without a world, so nothing in it may use the player or the level.
- `net.seedbase.gui.scene` (`MapScene`, `MapCamera`, `SceneBlocks`, `SceneMesher`, `GroundTiles`) draws the 3D view. Worker threads turn chunks into meshes with Minecraft's block and fluid renderers; chunks that are not loaded come from `SeedWorldBuilder` in `net.seedbase.core`, which runs the vanilla generation passes on the seed.
- `net.seedbase.waypoint` (`WaypointManager`, `WaypointHudRenderer`) handles 3D in-world tracking markers, distance calculation, and live entity snapping (such as End Ship Elytra item frames).
- `net.seedbase.mixin` holds the client-side network listener hooks (`ClientPacketListenerMixin`) and adds the Preview tab (`CreateWorldScreenMixin`, `CreateWorldSeedFieldMixin`). The last two are optional (`require = 0`), so the game still starts if another mod changes that screen.
- `src/main/resources/assets/seedbase/textures/icons/` holds all PNG icons rendered on the map, structure list, minimap, and 3D waypoints.

---

## Technical Guidelines

### 1. Keep Everything Strictly Client-Side

ChunkBase Seed Map declares `"environment": "client"` in `fabric.mod.json` so players can use it in Singleplayer and on unmodified Multiplayer servers:
- Never register server-side networking packets, server commands, or server-only mixins.
- Anything that shows entities, caves, or something worked out from the seed has to ask `ServerRules` first. `SeedManager.getActiveSeed()` already returns 0 where the seed map is turned off.
- Always guard `client.getSingleplayerServer()` checks so Multiplayer connections (`null` integrated server) work cleanly without throwing `NullPointerException` or class-loading errors.

### 2. Thread Safety & Cancellation in Locators

Structure scanning (`SeedBase-StructureWorker` and `SeedBase-WideStructureWorker`) and biome tile generation run on background worker threads:
- Locators in `net.seedbase.core` must not touch `Minecraft.getInstance().level` or non-thread-safe client rendering classes.
- Avoid shared mutable static state across threads; allocate RNG and piece-layout state per call or per thread.
- Run every search through `SearchPool`, never on the common pool. It has at most four low-priority threads, so a long search takes longer instead of taking the CPU away from the game. Parallel streams started inside a search stay on those threads.
- Mark a type whose search has to rebuild chunks in `StructureType.isSlowToFind()`. Slow types are searched after all others, carry `(slow)` in the list, and are left out by the button that shows the whole list and by the Preview tab.
- Check `BooleanSupplier cancelled` inside long loops so panning, zooming, or switching dimensions cancels stale scans promptly.

### 3. Bump `StructureDiskCache.getLocatorVersion` When Locator Output Changes

Scanned structures are persisted in `64x64`-chunk binary sector files under `config/seedbase/cache/<dimension>/<seed>/s.<sx>.<sz>.bin` (`FILE_VERSION = 2` in `StructureDiskCache.java`). Each `StructureType` bucket inside a sector file stores a locator version integer checked by `StructureDiskCache.getLocatorVersion(StructureType)`:
- Whenever your PR changes a locator's coordinates (`blockX`, `blockY`, `blockZ`), variant `displayName` (for example `End City (with ship)` vs `End City (without ship)`), or inclusion rules, increment that type's version in `StructureDiskCache.getLocatorVersion(StructureType)`.
- Bumping the per-type locator version invalidates only stale buckets for that feature while keeping every other cached structure intact on disk.
- If you modify Desert Temple Golden Apple auxiliary caching, bump `GOLDEN_APPLE`'s version in `getLocatorVersion`.

### 4. Adding a New Structure or World Feature

When introducing a new toggleable feature:
1. Add the enum constant in `StructureType.java` with its display name, category, dimension, spacing/separation/salt (if grid-based), default `Y`, color, ID, and icon filename, plus any ID aliases in `StructureType.fromId`.
2. Place a crisp PNG icon under `src/main/resources/assets/seedbase/textures/icons/`.
3. Implement the locator in `net.seedbase.core` and wire it into `StructureCalculator` (both viewport batch calculation and `findNearest` for `/seedbase locate`).
4. Set an appropriate zoom chunk-area cap in `SeedMapScreen.maxAllowedChunks(StructureType)` (`MICRO_FEATURE_MAX_CHUNKS`, `DENSE_FEATURE_MAX_CHUNKS`, `REGIONAL_FEATURE_MAX_CHUNKS`, `WIDE_FEATURE_MAX_CHUNKS`, or `Long.MAX_VALUE` for rare landmarks) so wide zoom levels stay smooth. Grid structures that cost well under a second per million chunks belong in the wide tier; measure a cold `StructureCalculator.findStructuresInRegion` run before picking one.
5. Check that the feature shows up in the structure list, which follows its category in `StructureType`, and verify disk caching in `StructureDiskCache`.

### 5. UI, HUD, and Accessibility

- Keep text contrast at or above WCAG AA (`4.5:1` for normal text, `3:1` for large labels) against dark map panels and HUD backdrops.
- Ensure screens, lists, and menus work cleanly with keyboard controls (`Escape` closes an open menu, panel, or list before closing the screen) and across different Minecraft GUI scale settings.
- Draw entities at `getPosition(partialTick)`. `getX(double)`, `getY(double)`, and `getZ(double)` add a share of the entity's size instead and make markers shake; `SmoothPositionTest` rejects them.
- Use atomic temporary-file writes (`Files.move` with `REPLACE_EXISTING` and `ATOMIC_MOVE` fallback) whenever persisting files under `config/seedbase/`.

### 6. Automated Version Synchronization

Version numbers in `README.md` (`<!-- requirements:start -->`, `<!-- faq-versions:start -->`, `<!-- build-source:start -->`) and `CONTRIBUTING.md` (`<!-- contributing-prereqs:start -->`) are synchronized automatically by the `syncReadmeVersions` Gradle task during `processResources` / `build`. To bump a version, edit `gradle/libs.versions.toml` or `gradle.properties` and run `./gradlew syncReadmeVersions` (or `./gradlew build`) rather than editing those generated blocks by hand.

---

## Code Style & Commit Conventions

- Target **Java 25** with UTF-8 source encoding and 4-space indentation (no tabs).
- Keep comments focused on *why* non-obvious math, PRNG salt/step order, or cache binary layout exists rather than restating what a line of code already says.
- Write commit messages and Pull Request titles using **Conventional Commits**:

  ```text
  <type>(<optional-scope>): <concise summary>
  ```

  Allowed `<type>` prefixes enforced by CI (`pr-checks.yml`):
  - `feat` for new features or locators
  - `fix` for bug or coordinate accuracy fixes
  - `perf` for scan, cache, or rendering optimizations
  - `refactor` for internal code restructuring without behavior changes
  - `docs` for `README.md`, `CONTRIBUTING.md`, or comment updates
  - `test` for adding or updating unit tests
  - `build` for Gradle, Loom, or dependency updates
  - `ci` for GitHub Actions workflow or template changes
  - `style` for formatting-only changes
  - `chore` for repository maintenance

  Examples:
  - `fix(end-city): target exact elytra item frame block on ship pieces`
  - `perf(cache): partition structure disk cache into 64x64-chunk sectors`
  - `feat(map): add scanned seeds browser screen`

---

## Submitting a Pull Request

1. Create a descriptive branch from `26.4.1` (for example `fix/ruined-portal-nether-y` or `feat/igloo-basement-variant`).
2. Verify your changes before opening the PR:
   - Run `./gradlew clean test --no-daemon` and `./gradlew build --no-daemon` on JDK 25 with zero errors.
   - For locator changes, verify coordinates across multiple seeds and negative/positive quadrants in a fresh vanilla Minecraft `26.4.1` world (using `/locate` or visiting the coordinates in-game).
   - For GUI or HUD changes, test both Singleplayer and Multiplayer states and attach screenshots.
3. Open a Pull Request targeting `26.4.1` and complete all sections of [`.github/PULL_REQUEST_TEMPLATE.md`](.github/PULL_REQUEST_TEMPLATE.md).
4. Ensure all four automated jobs in **Pull Request Verification** (`pr-checks.yml`) pass:
   - `Validate PR Title` verifies your PR title follows Conventional Commits.
   - `Validate PR Description` verifies the PR body explains the change clearly (minimum length check).
   - `Build & Test (JDK 25)` runs unit tests, compiles and packages the mod JAR, and uploads a preview build artifact.
   - `Dependency Review Scan` checks any Gradle or GitHub Actions dependency changes for known security advisories.

---

## License

By contributing to ChunkBase Seed Map, you agree that your contributions will be licensed under the project's [MIT License](LICENSE).
