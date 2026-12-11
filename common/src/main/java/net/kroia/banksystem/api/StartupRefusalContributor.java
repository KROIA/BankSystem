package net.kroia.banksystem.api;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * BS-327: lets other mods add text to the message BankSystem shows when it refuses to load a world
 * because saved items would be removed ({@code CONFIRM_ITEMID_REMOVE_MISSING} is false).
 * <p>
 * Register at mod init with {@link #register(StartupRefusalContributor)}; no server is needed.
 * <p>
 * Called once per refusal, on the server thread, in registration order, while the world is still
 * loading: other mods' data is not loaded yet, so a contributor may only <b>read</b> files (for
 * example its own world data) and must never write or change anything. A contributor that throws
 * is skipped (a warning is logged). The returned text is shown as-is, below the item list, in the
 * server log and on the singleplayer refusal screen; {@code null} or blank adds nothing.
 */
@FunctionalInterface
public interface StartupRefusalContributor {

    /**
     * @param removedItems the items that would be removed (one description per item, immutable)
     * @return extra text, or null/blank for none
     */
    String contribute(List<String> removedItems);

    List<StartupRefusalContributor> CONTRIBUTORS = new CopyOnWriteArrayList<>();

    /** The world folder being loaded, set by BankSystem just before the contributors run (SM-469); null otherwise. */
    java.util.concurrent.atomic.AtomicReference<java.nio.file.Path> WORLD_DIR = new java.util.concurrent.atomic.AtomicReference<>();

    /**
     * @return the world folder whose load is being refused, for contributors that read their own files. Use this
     *         instead of the server object: it is not guaranteed to be set while the world loads.
     */
    static java.nio.file.Path worldDir() {
        return WORLD_DIR.get();
    }

    static void register(StartupRefusalContributor contributor) {
        CONTRIBUTORS.add(contributor);
    }

    /** Joins the non-blank texts of {@code contributors} with a blank line; "" when there are none. */
    static String collect(List<StartupRefusalContributor> contributors, List<String> removedItems, Consumer<String> warn) {
        List<String> items = List.copyOf(removedItems);
        List<String> texts = new ArrayList<>();
        for (StartupRefusalContributor c : contributors) {
            try {
                String text = c.contribute(items);
                if (text != null && !text.isBlank())
                    texts.add(text);
            } catch (Throwable t) {
                warn.accept("[StartupRefusalContributor] " + c.getClass().getName() + " failed and was skipped: " + t);
            }
        }
        return String.join("\n\n", texts);
    }
}
