package net.seedbase.core;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the server the player is on does not allow. A server says so with codes in a system message, spelled in
 * formatting codes ({@code §a§b§c}) that the game does not show. That works from any server software, without a mod or
 * plugin of ours. The codes that Xaero's maps document for the same purpose count too, so a server that already uses
 * them needs nothing new.
 *
 * <p>The rules last until the player leaves the server.
 */
public final class ServerRules {
    public enum Feature {
        RADAR("entity radar"),
        /** Everything that shows what is underground in loaded chunks. */
        CAVES("cave maps"),
        /** Everything that is worked out from the seed: biomes, structures, slime chunks and chunks nobody has visited. */
        SEED_MAP("seed map"),
        MINIMAP("minimap");

        private final String label;

        Feature(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    private static final Pattern HIDDEN = Pattern.compile("(?:§.)+", Pattern.DOTALL);
    private static final Pattern CODE = Pattern.compile(
            "seedbasereset|seedbasenoradar|seedbasenocaves|seedbasenoseedmap"
                    + "|xaerommnetherisfair|xaerowmnetherisfair|resetxaero|fairxaero|nominimap"
    );

    private static final Set<Feature> OWN = EnumSet.noneOf(Feature.class);
    private static final Set<Feature> XAERO = EnumSet.noneOf(Feature.class);
    private static boolean netherCaves;
    private static volatile Set<Feature> off = Set.of();
    private static volatile boolean netherCavesAllowed;

    private ServerRules() {}

    public static boolean allows(Feature feature) {
        return !off.contains(feature);
    }

    /** Whether caves may be shown. A server can allow them in the Nether alone, where there is no surface to show instead. */
    public static boolean allowsCaves(boolean dimensionHasCeiling) {
        return allows(Feature.CAVES) || dimensionHasCeiling && netherCavesAllowed;
    }

    /** What is turned off now. */
    public static Set<Feature> turnedOff() {
        return off;
    }

    /** Reads the codes in a system message, in the order they appear. Returns whether there were any. */
    public static synchronized boolean read(String message) {
        boolean found = false;
        Matcher hidden = HIDDEN.matcher(message);
        while (hidden.find()) {
            Matcher code = CODE.matcher(hidden.group().replace("§", "").toLowerCase(java.util.Locale.ROOT));
            while (code.find()) {
                found = true;
                apply(code.group());
            }
        }
        if (found) publish();
        return found;
    }

    private static void apply(String code) {
        switch (code) {
            case "seedbasereset" -> clear();
            case "seedbasenoradar" -> OWN.add(Feature.RADAR);
            case "seedbasenocaves" -> OWN.add(Feature.CAVES);
            case "seedbasenoseedmap" -> OWN.add(Feature.SEED_MAP);
            case "fairxaero" -> Collections.addAll(XAERO, Feature.RADAR, Feature.CAVES);
            case "nominimap" -> XAERO.add(Feature.MINIMAP);
            case "xaerommnetherisfair", "xaerowmnetherisfair" -> netherCaves = true;
            case "resetxaero" -> {
                XAERO.clear();
                netherCaves = false;
            }
            default -> throw new IllegalArgumentException(code);
        }
    }

    /** Forgets the rules, for the next server. */
    public static synchronized void reset() {
        clear();
        publish();
    }

    private static void clear() {
        OWN.clear();
        XAERO.clear();
        netherCaves = false;
    }

    private static void publish() {
        Set<Feature> all = EnumSet.copyOf(OWN);
        all.addAll(XAERO);
        off = Collections.unmodifiableSet(all);
        // Our own code for caves means all of them.
        netherCavesAllowed = netherCaves && !OWN.contains(Feature.CAVES);
    }
}
