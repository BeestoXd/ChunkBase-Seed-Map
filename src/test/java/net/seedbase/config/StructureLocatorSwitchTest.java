package net.seedbase.config;

import net.seedbase.core.StructureType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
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
    void aDimensionWithNothingPickedGetsItsMainStructuresOnce() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"village\"], \"mapOptions\": {\"structureLocator\": true}}");
        assertTrue(SeedConfigManager.startDimension(StructureType.Dimension.NETHER));
        assertEquals(Set.of(StructureType.BIOME, StructureType.VILLAGE, StructureType.NETHER_FORTRESS, StructureType.BASTION),
                SeedConfigManager.getEnabledStructures());
        assertTrue(SeedConfigManager.startDimension(StructureType.Dimension.END));
        assertTrue(SeedConfigManager.getEnabledStructures().contains(StructureType.END_CITY));

        // Dropping them again lasts, also after a restart.
        SeedConfigManager.saveEnabledStructures(EnumSet.of(StructureType.BIOME, StructureType.VILLAGE));
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.NETHER));
        Path file = dir.resolve("again.json");
        SeedConfigManager.saveTo(file);
        SeedConfigManager.loadFrom(file);
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.NETHER));
        assertEquals(Set.of(StructureType.BIOME, StructureType.VILLAGE), SeedConfigManager.getEnabledStructures());
    }

    @Test
    void picksThatWereMadeAreLeftAlone() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"bastion\"], \"mapOptions\": {\"structureLocator\": true}}");
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.NETHER), "a Bastion is picked");
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.OVERWORLD), "the Overworld starts empty");
        assertEquals(Set.of(StructureType.BIOME, StructureType.BASTION), SeedConfigManager.getEnabledStructures());

        load("{\"enabledFeatures\": [\"biome\", \"village\"]}");
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.NETHER), "picked before there was a switch");
    }

    @Test
    void nothingIsPickedWhileTheLocatorIsOff() throws IOException {
        load("{\"enabledFeatures\": [\"biome\", \"village\"], \"mapOptions\": {\"structureLocator\": false}}");
        assertFalse(SeedConfigManager.startDimension(StructureType.Dimension.NETHER));
        SeedConfigManager.mapOptions().structureLocator = true;
        assertTrue(SeedConfigManager.startDimension(StructureType.Dimension.NETHER), "still open once it is on");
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
