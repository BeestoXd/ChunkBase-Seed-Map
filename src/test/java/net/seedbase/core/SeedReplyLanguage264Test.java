package net.seedbase.core;

import net.minecraft.ChatFormatting;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.FormattedCharSequence;
import net.seedbase.client.SeedReplyParser;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The {@code /seed} reply and its "unknown command" rejection, in client languages other than English (issue #28). */
class SeedReplyLanguage264Test {

    @BeforeAll
    static void setUp() {
        Vanilla264TestHarness.ensureBootstrapped();
    }

    /** What {@code SeedCommand} sends. */
    private static Component seedReply(String seed) {
        return Component.translatable("commands.seed.success", ComponentUtils.copyOnClickText(seed));
    }

    /** The context line {@code Commands} sends after an unknown command, e.g. {@code seed<--[HERE]}. */
    private static Component contextLine(String input) {
        MutableComponent line = Component.empty().withStyle(ChatFormatting.GRAY);
        line.append(Component.literal(input).withStyle(ChatFormatting.RED, ChatFormatting.UNDERLINE));
        line.append(Component.translatable("command.context.here").withStyle(ChatFormatting.RED, ChatFormatting.ITALIC));
        return line;
    }

    private static void withLanguage(Map<String, String> entries, Runnable body) {
        Language previous = Language.getInstance();
        Language.inject(new Language() {
            @Override public String getOrDefault(String key, String fallback) { return entries.getOrDefault(key, fallback); }
            @Override public boolean has(String key) { return entries.containsKey(key); }
            @Override public boolean isDefaultRightToLeft() { return false; }
            @Override public FormattedCharSequence getVisualOrder(FormattedText text) { return FormattedCharSequence.EMPTY; }
        });
        try {
            body.run();
        } finally {
            Language.inject(previous);
        }
    }

    @Test
    void seedReplyIsReadInEveryLanguage() {
        // commands.seed.success in the 26.4 language files
        String[] templates = {"Seed: %s", "Benih: %s", "Der Startwert ist %s", "Graine : %s", "Semilla: %s"};
        for (String template : templates) {
            withLanguage(Map.of("commands.seed.success", template, "chat.square_brackets", "[%s]"), () -> {
                Component reply = seedReply("-1957703069225567757");
                assertEquals(-1957703069225567757L, SeedReplyParser.findSeed(reply), "rendered as \"" + reply.getString() + "\"");
                assertEquals(12345L, SeedReplyParser.findSeed(seedReply("12345")));
            });
        }
    }

    @Test
    void plainTextSeedReplyStillWorks() {
        assertEquals(42L, SeedReplyParser.findSeed(Component.literal("Seed: [42]")));
        assertNull(SeedReplyParser.findSeed(Component.literal("hello there")));
    }

    @Test
    void otherTranslatedMessagesAreIgnored() {
        withLanguage(Map.of("chat.type.text", "<%s> %s"), () ->
                assertNull(SeedReplyParser.findSeed(Component.translatable("chat.type.text", "Steve", "seed: 99"))));
    }

    @Test
    void restrictedSeedCommandIsRecognisedInEveryLanguage() {
        String[] here = {"<--[HERE]", "<--[DI SINI]", "<--[HIER]"};
        for (String marker : here) {
            withLanguage(Map.of("command.context.here", marker,
                    "command.unknown.command", "Perintah tidak dikenal atau tidak lengkap, lihat galat di bawah"), () -> {
                assertTrue(SeedReplyParser.isSeedCommandRejected(contextLine("seed")));
                assertFalse(SeedReplyParser.isSeedCommandRejected(contextLine("seedx")));
                assertFalse(SeedReplyParser.isSeedCommandRejected(contextLine("gamemode")));
                assertFalse(SeedReplyParser.isSeedCommandRejected(Component.translatable("command.unknown.command")));
                assertFalse(SeedReplyParser.isSeedCommandRejected(Component.literal("seed")));
            });
        }
    }
}
