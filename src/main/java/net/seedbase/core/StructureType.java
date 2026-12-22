package net.seedbase.core;

import net.minecraft.resources.Identifier;

public enum StructureType {
    // Overworld
    BIOME("Biome", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 64, 0xFF3498DB, "biome", "biome-icon.png"),
    VILLAGE("Village", Category.OVERWORLD, Dimension.OVERWORLD, 34, 8, 10387312L, 68, 0xFFE67E22, "village", "village-plains-icon.png"),
    CAMP("Camp", Category.OVERWORLD, Dimension.OVERWORLD, 37, 8, 91231127L, 65, 0xFFE67E22, "camp", "abandoned-camp-icon.png"),
    TRIAL_CHAMBER("Trial Chamber", Category.OVERWORLD, Dimension.OVERWORLD, 34, 12, 94251327L, -20, 0xFFD35400, "trial_chamber", "trial-chamber-icon.png"),
    TRAIL_RUINS("Trail Ruins", Category.OVERWORLD, Dimension.OVERWORLD, 34, 8, 83469867L, 60, 0xFFBA8C63, "trail_ruins", "trail-ruin-icon.png"),
    STRONGHOLD("Stronghold", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 24, 0xFF2ECC71, "stronghold", "stronghold-icon.png"),
    ANCIENT_CITY("Ancient City", Category.OVERWORLD, Dimension.OVERWORLD, 24, 8, 20083232L, -51, 0xFF00D2D3, "ancient_city", "ancient-city-icon.png"),
    SLIME_CHUNK("Slime Chunk", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 40, 0xFF2ECC71, "slime_chunk", "slime-icon.png"),
    PILLAGER_OUTPOST("Pillager Outpost", Category.OVERWORLD, Dimension.OVERWORLD, 32, 8, 165745296L, 75, 0xFF7F8C8D, "pillager_outpost", "pillager-outpost2-icon.png"),
    MANSION("Mansion", Category.OVERWORLD, Dimension.OVERWORLD, 80, 20, 10387319L, 70, 0xFF5D4037, "mansion", "mansion3-icon.png"),
    DUNGEON("Dungeon", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 30, 0xFF34495E, "dungeon", "dungeon-icon.png"),
    BURIED_TREASURE("Buried Treasure", Category.OVERWORLD, Dimension.OVERWORLD, 1, 0, 10387320L, 60, 0xFFF39C12, "buried_treasure", "buried-treasure-icon.png"),
    RUINED_PORTAL("Ruined Portal", Category.OVERWORLD, Dimension.OVERWORLD, 40, 15, 34222645L, 64, 0xFF8E44AD, "ruined_portal", "ruined-portal-icon.png"),
    DESERT_TEMPLE("Desert Temple", Category.OVERWORLD, Dimension.OVERWORLD, 32, 8, 14357617L, 64, 0xFFF1C40F, "desert_temple", "desert-temple-icon.png"),
    CAVE("Cave", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 10, 0xFF2C3E50, "cave", "cave-icon.png"),
    MINESHAFT("Mineshaft", Category.OVERWORLD, Dimension.OVERWORLD, 1, 0, 12345678L, 20, 0xFF795548, "mineshaft", "mineshaft2-icon.png"),
    MONUMENT("Monument", Category.OVERWORLD, Dimension.OVERWORLD, 32, 5, 10387313L, 56, 0xFF1ABC9C, "monument", "ocean-monument2-icon.png"),
    LAVA_POOL("Lava Pool", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 60, 0xFFE67E22, "lava_pool", "lava-icon.png"),
    IRON_VEIN("Iron Vein", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, -30, 0xFFE0E0E0, "iron_vein", "iron-vein-icon.png"),
    COPPER_VEIN("Copper Vein", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 24, 0xFFE67E22, "copper_vein", "copper-vein-icon.png"),
    AMETHYST_GEODE("Amethyst Geode", Category.OVERWORLD, Dimension.OVERWORLD, 1, 0, 12345L, 0, 0xFF9B59B6, "amethyst_geode", "amethyst-icon.png"),
    RAVINE("Ravine", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 30, 0xFF95A5A6, "ravine", "ravine-icon.png"),
    JUNGLE_TEMPLE("Jungle Temple", Category.OVERWORLD, Dimension.OVERWORLD, 32, 8, 14357619L, 70, 0xFF27AE60, "jungle_temple", "jungle-temple-icon.png"),
    FOSSIL("Fossil", Category.OVERWORLD, Dimension.OVERWORLD, 1, 0, 14357621L, 45, 0xFFECEFF1, "fossil", "fossil-icon.png"),
    SHIPWRECK("Shipwreck", Category.OVERWORLD, Dimension.OVERWORLD, 24, 4, 165745295L, 50, 0xFF34495E, "shipwreck", "shipwreck2-icon.png"),
    WITCH_HUT("Witch Hut", Category.OVERWORLD, Dimension.OVERWORLD, 32, 8, 14357620L, 64, 0xFF4A148C, "witch_hut", "witch-hut2-icon.png"),
    OCEAN_RUIN("Ocean Ruin", Category.OVERWORLD, Dimension.OVERWORLD, 20, 8, 14357621L, 40, 0xFF009688, "ocean_ruin", "ocean-ruin-icon.png"),
    IGLOO("Igloo", Category.OVERWORLD, Dimension.OVERWORLD, 32, 8, 14357618L, 65, 0xFFE0F7FA, "igloo", "igloo2-icon.png"),
    GOLDEN_APPLE("Golden Apple", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, -51, 0xFFFFD700, "golden_apple", "golden-apple-icon.png"),
    DESERT_WELL("Desert Well", Category.OVERWORLD, Dimension.OVERWORLD, 0, 0, 0L, 65, 0xFFD7CCC8, "desert_well", "desert-well-icon.png"),

    // Nether
    NETHER_FORTRESS("Nether Fortress", Category.NETHER, Dimension.NETHER, 27, 4, 30084232L, 64, 0xFFC0392B, "nether_fortress", "nether-fortress2-icon.png"),
    BASTION("Bastion", Category.NETHER, Dimension.NETHER, 27, 4, 30084233L, 64, 0xFF3E2723, "bastion", "piglin-icon.png"),
    RUINED_PORTAL_NETHER("Ruined Portal", Category.NETHER, Dimension.NETHER, 25, 10, 34222645L, 50, 0xFF6A1B9A, "ruined_portal_nether", "ruined-portal-icon.png"),
    NETHER_FOSSIL("Fossil", Category.NETHER, Dimension.NETHER, 2, 1, 14357921L, 50, 0xFFCFD8DC, "nether_fossil", "fossil-icon.png"),

    // The End
    END_CITY("End City", Category.END, Dimension.END, 20, 11, 10387313L, 60, 0xFFBA68C8, "end_city", "end-city-icon.png"),
    END_GATEWAY("End Gateway", Category.END, Dimension.END, 0, 0, 0L, 75, 0xFF004D40, "end_gateway", "end-gateway-icon.png");

    public enum Category {
        OVERWORLD("Overworld"),
        NETHER("Nether"),
        END("The End");

        private final String title;

        Category(String title) {
            this.title = title;
        }

        public String getTitle() {
            return title;
        }
    }

    public enum Dimension {
        OVERWORLD("Overworld"),
        NETHER("Nether"),
        END("The End");

        private final String displayName;

        Dimension(String displayName) {
            this.displayName = displayName;
        }

        public String getDisplayName() {
            return displayName;
        }
    }

    private final String displayName;
    private final Category category;
    private final Dimension dimension;
    private final int spacing;
    private final int separation;
    private final long salt;
    private final int defaultY;
    private final int color;
    private final String id;
    private final Identifier iconTexture;

    StructureType(String displayName, Category category, Dimension dimension, int spacing, int separation, long salt, int defaultY, int color, String id, String iconFileName) {
        this.displayName = displayName;
        this.category = category;
        this.dimension = dimension;
        this.spacing = spacing;
        this.separation = separation;
        this.salt = salt;
        this.defaultY = defaultY;
        this.color = color;
        this.id = id;
        this.iconTexture = Identifier.fromNamespaceAndPath("seedbase", "textures/icons/" + iconFileName);
    }

    public String getDisplayName() {
        return displayName;
    }

    public Category getCategory() {
        return category;
    }

    /** Layers of the map itself, which cost next to nothing and do not depend on the structure locator. */
    public boolean isMapLayer() {
        return this == BIOME || this == SLIME_CHUNK;
    }

    /**
     * Finding these means generating the terrain around every candidate, which takes a hundred times as long as for
     * any other structure. They are only searched for when picked one by one.
     */
    public boolean isSlowToFind() {
        return this == DUNGEON || this == GOLDEN_APPLE;
    }

    public Dimension getDimension() {
        return dimension;
    }

    public int getSpacing() {
        return spacing;
    }

    public int getSeparation() {
        return separation;
    }

    public long getSalt() {
        return salt;
    }

    public int getDefaultY() {
        return defaultY;
    }

    public int getColor() {
        return color;
    }

    public String getId() {
        return id;
    }

    public Identifier getIconTexture() {
        return iconTexture;
    }

    public int getU() {
        return 0;
    }

    public int getV() {
        return 0;
    }

    public static StructureType fromId(String id) {
        if ("ore_vein".equalsIgnoreCase(id) || "ore-vein".equalsIgnoreCase(id)) {
            return IRON_VEIN;
        }
        if ("woodland_mansion".equalsIgnoreCase(id)) {
            return MANSION;
        }
        if ("ocean_monument".equalsIgnoreCase(id)) {
            return MONUMENT;
        }
        if ("jungle_pyramid".equalsIgnoreCase(id)) {
            return JUNGLE_TEMPLE;
        }
        if ("desert_pyramid".equalsIgnoreCase(id)) {
            return DESERT_TEMPLE;
        }
        if ("swamp_hut".equalsIgnoreCase(id)) {
            return WITCH_HUT;
        }
        if ("treasure".equalsIgnoreCase(id)) {
            return BURIED_TREASURE;
        }
        if ("abandoned_camp".equalsIgnoreCase(id)) {
            return CAMP;
        }
        if ("trial_chambers".equalsIgnoreCase(id)) {
            return TRIAL_CHAMBER;
        }
        if ("bastion_remnant".equalsIgnoreCase(id)) {
            return BASTION;
        }
        if ("fortress".equalsIgnoreCase(id)) {
            return NETHER_FORTRESS;
        }
        if (id != null && (id.toLowerCase().startsWith("dungeon") || id.equalsIgnoreCase("monster_room"))) {
            return DUNGEON;
        }
        for (StructureType type : values()) {
            if (type.id.equalsIgnoreCase(id) || type.name().equalsIgnoreCase(id)) {
                return type;
            }
        }
        return null;
    }
}
