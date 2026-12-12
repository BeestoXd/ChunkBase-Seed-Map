package net.seedbase.client;

import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the server's replies to {@code /seed} from the chat component itself rather than its rendered
 * text, so detection does not depend on the client language (issue #28).
 */
public final class SeedReplyParser {
    private static final String SEED_SUCCESS_KEY = "commands.seed.success";
    private static final String CONTEXT_HERE_KEY = "command.context.here";
    private static final Pattern NUMBER = Pattern.compile("-?\\d+");
    /** Servers that send the reply as plain text instead of the vanilla translation. */
    private static final Pattern LITERAL_SEED = Pattern.compile("Seed:\\s*\\[?(-?\\d+)\\]?", Pattern.CASE_INSENSITIVE);

    private SeedReplyParser() {
    }

    /** The seed carried by a vanilla {@code commands.seed.success} reply, or {@code null} for any other message. */
    public static Long findSeed(Component message) {
        TranslatableContents reply = findTranslatable(message, SEED_SUCCESS_KEY);
        if (reply != null) {
            if (reply.getArgs().length == 0) {
                return null;
            }
            Object arg = reply.getArgs()[0];
            String text = arg instanceof Component component ? literalText(component) : String.valueOf(arg);
            Matcher matcher = NUMBER.matcher(text);
            return matcher.find() ? parse(matcher.group()) : null;
        }
        if (containsTranslatable(message)) {
            return null;
        }
        Matcher matcher = LITERAL_SEED.matcher(message.getString());
        return matcher.find() ? parse(matcher.group(1)) : null;
    }

    private static Long parse(String digits) {
        try {
            return Long.parseLong(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static boolean containsTranslatable(Component component) {
        if (component.getContents() instanceof TranslatableContents) {
            return true;
        }
        for (Component sibling : component.getSiblings()) {
            if (containsTranslatable(sibling)) return true;
        }
        return false;
    }

    /**
     * True for the {@code seed<--[HERE]} line a vanilla server sends when it does not know {@code /seed} for this
     * player, which is how a missing permission shows up: the command node is filtered out of their tree.
     */
    public static boolean isSeedCommandRejected(Component message) {
        if (findTranslatable(message, CONTEXT_HERE_KEY) == null) {
            return false;
        }
        String input = literalText(message).trim();
        if (input.startsWith("/")) {
            input = input.substring(1);
        }
        return input.equalsIgnoreCase("seed");
    }

    private static TranslatableContents findTranslatable(Component component, String key) {
        if (component.getContents() instanceof TranslatableContents translatable) {
            if (key.equals(translatable.getKey())) {
                return translatable;
            }
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested) {
                    TranslatableContents found = findTranslatable(nested, key);
                    if (found != null) return found;
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            TranslatableContents found = findTranslatable(sibling, key);
            if (found != null) return found;
        }
        return null;
    }

    /** Literal text and translation arguments only; translated templates are skipped. */
    private static String literalText(Component component) {
        StringBuilder out = new StringBuilder();
        appendLiteral(component, out);
        return out.toString();
    }

    private static void appendLiteral(Component component, StringBuilder out) {
        if (component.getContents() instanceof PlainTextContents plain) {
            out.append(plain.text());
        } else if (component.getContents() instanceof TranslatableContents translatable) {
            for (Object arg : translatable.getArgs()) {
                if (arg instanceof Component nested) {
                    appendLiteral(nested, out);
                } else if (arg != null) {
                    out.append(arg);
                }
            }
        }
        for (Component sibling : component.getSiblings()) {
            appendLiteral(sibling, out);
        }
    }
}
