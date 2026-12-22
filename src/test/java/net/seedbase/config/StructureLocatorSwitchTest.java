package net.seedbase.config;

import net.seedbase.core.StructureType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Structures are only searched for once the player asked for them. */
class StructureLocatorSwitchTest {
    @TempDir
    Path dir;

    private void load(String json) throws IOException {
        Path file = dir.resolve("seeds.json");
        Files.writeString(file, json);
        SeedConfigManager.loadFrom(file);
    }

    @AfterEach
    void reset() throws IOException {
        load("{\"enabledFeatures\": [\"biome\"], \"mapOptions\": {\"structureLocator\": false}}");
    }

    @Test
    void picksFromBeforeTheSwitchKeepShowing() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"village\", \"slime_chunk\"], \"mapOptions\": {\"structureIcons\": true}}");
        assertTrue(SeedConfigManager.isStructureLocatorOn());
        assertTrue(SeedConfigManager.getMinimapStructures().contains(StructureType.VILLAGE));
    }

    @Test
    void switchedOffLeavesOnlyTheMapLayers() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"village\", \"slime_chunk\"], \"mapOptions\": {\"structureLocator\": false}}");
        assertFalse(SeedConfigManager.isStructureLocatorOn());
        assertEquals(Set.of(StructureType.BIOME, StructureType.SLIME_CHUNK), SeedConfigManager.getMinimapStructures());
        assertTrue(SeedConfigManager.getEnabledStructures().contains(StructureType.VILLAGE), "the picks are remembered");
    }

    @Test
    void theMinimapCanLeaveStructuresOut() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"village\"], \"mapOptions\": {\"structureLocator\": true, \"minimapStructures\": false}}");
        assertTrue(SeedConfigManager.isStructureLocatorOn());
        assertEquals(Set.of(StructureType.BIOME), SeedConfigManager.getMinimapStructures());
    }

    @Test
    void theFirstPicksAreQuickToFind() {
        assertTrue(SeedConfigManager.MAIN_STRUCTURES.stream().noneMatch(StructureType::isSlowToFind));
        assertTrue(SeedConfigManager.MAIN_STRUCTURES.stream().noneMatch(StructureType::isMapLayer));
        for (StructureType.Dimension dimension : StructureType.Dimension.values()) {
            assertTrue(SeedConfigManager.MAIN_STRUCTURES.stream().anyMatch(t -> t.getDimension() == dimension), dimension + " has none");
        }
    }
}
