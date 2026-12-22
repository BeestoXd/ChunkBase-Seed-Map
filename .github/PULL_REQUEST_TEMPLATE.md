## Summary

<!-- Describe what this Pull Request changes and why. Please review CONTRIBUTING.md before submitting. Note: PR titles must follow Conventional Commits (feat:, fix:, perf:, refactor:, docs:, build:, ci:, test:, style:, chore:). -->

## Related Issues

<!-- Link any related issues here, e.g. Closes #12 -->

## Changes Made

- 

## Affected Areas

- [ ] Structure / Feature Locators (`net.seedbase.core`)
- [ ] Biome & Terrain Tile Rendering (`BiomeMapProvider`, `BiomeTileManager`)
- [ ] Disk Cache & Scanned Seeds (`StructureDiskCache`, `ScannedSeedsScreen`)
- [ ] Seed Map GUI (`SeedMapScreen`, `StructureIconRenderer`)
- [ ] Minimap / 3D Waypoint HUD (`MinimapHudRenderer`, `WaypointHudRenderer`)
- [ ] Client Commands / Config (`SeedBaseCommand`, `SeedConfigManager`)
- [ ] Build / CI Workflows (`build.gradle`, `gradle/`, `.github/`)

## Verification Checklist

- [ ] `./gradlew clean build --no-daemon` compiles and packages cleanly on JDK 25
- [ ] Verified in Singleplayer and/or Multiplayer client environment
- [ ] Structure coordinates and variants verified against vanilla Minecraft `26.4.1` world generation (if locator code changed)
- [ ] Bumped `StructureDiskCache.getLocatorVersion` for any modified locator output format or coordinates
- [ ] Attached screenshots or test output for visual / locator changes

## Screenshots / Test Output

<!-- Paste verification logs or before/after screenshots if applicable. -->
