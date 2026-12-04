package net.seedbase;

import net.fabricmc.api.ModInitializer;
import net.seedbase.config.SeedConfigManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SeedBaseMod implements ModInitializer {
    public static final String MOD_ID = "seedbase";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        LOGGER.info("[SeedBase] Initializing SeedBase (Fabric)...");
        SeedConfigManager.load();
    }
}
