package yousef.hudshare;

import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.geysermc.geyser.GeyserImpl;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * /turnall off switches every HUD off at once, for weak devices. /turnall on brings back the ones the player had. It
 * presses the same switches as each HUD's own command, so those keep working in between.
 */
public final class TurnAll {
    private static final Logger LOG = LoggerFactory.getLogger("Bedrock HUD Share");

    private record Switch(Predicate<UUID> isOn, BiConsumer<UUID, Boolean> set) {}

    private static final Map<String, Switch> SWITCHES = new TreeMap<>();
    /** What each player had on before turning everything off. */
    private final Map<UUID, List<String>> before = new HashMap<>();
    private Path file;

    /** Adds a HUD. The name is a single word that is saved, and both functions run on the server thread. */
    public static void add(String name, Predicate<UUID> isOn, BiConsumer<UUID, Boolean> set) {
        SWITCHES.put(name, new Switch(isOn, set));
    }

    void register() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registries, environment) -> dispatcher.register(
            Commands.literal("turnall")
                .executes(context -> run(context, SWITCHES.values().stream().noneMatch(s -> s.isOn.test(player(context).getUUID()))))
                .then(Commands.literal("on").executes(context -> run(context, true)))
                .then(Commands.literal("off").executes(context -> run(context, false)))));
        ServerLifecycleEvents.SERVER_STARTING.register(server -> load(server.getWorldPath(LevelResource.ROOT).resolve("bedrock-turnall.txt")));
    }

    private static ServerPlayer player(CommandContext<CommandSourceStack> context) {
        return context.getSource().getPlayer();
    }

    private int run(CommandContext<CommandSourceStack> context, boolean on) throws CommandSyntaxException {
        UUID id = context.getSource().getPlayerOrException().getUUID();
        GeyserImpl geyser = GeyserImpl.getInstance();
        if (geyser == null || geyser.connectionByUuid(id) == null) {
            context.getSource().sendFailure(Component.literal("This is for Bedrock players."));
            return 0;
        }
        String words = on ? on(id) : off(id);
        context.getSource().sendSuccess(() -> Component.literal(words), false);
        return 1;
    }

    String off(UUID id) {
        List<String> were = SWITCHES.entrySet().stream().filter(e -> e.getValue().isOn.test(id)).map(Map.Entry::getKey).toList();
        if (were.isEmpty()) {
            return "Everything is already off. /turnall on brings it back.";
        }
        before.put(id, were);
        were.forEach(name -> SWITCHES.get(name).set.accept(id, false));
        save();
        return "HUDs off. /turnall on brings them back. AppleSkin has its own: /appleskin off.";
    }

    String on(UUID id) {
        List<String> were = new ArrayList<>(before.getOrDefault(id, List.of()));
        were.retainAll(SWITCHES.keySet());
        if (were.isEmpty()) {
            were.addAll(SWITCHES.keySet());
        }
        were.stream().map(SWITCHES::get).filter(s -> !s.isOn.test(id)).forEach(s -> s.set.accept(id, true));
        if (before.remove(id) != null) {
            save();
        }
        return "HUDs back on. /turnall off hides them again.";
    }

    void load(Path from) {
        file = from;
        before.clear();
        if (!Files.exists(file)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(file)) {
                String[] parts = line.trim().split(" ");
                try {
                    if (parts.length == 2) {
                        before.put(UUID.fromString(parts[0]), List.of(parts[1].split(",")));
                    }
                } catch (IllegalArgumentException e) {
                    LOG.warn("Skipping a line I can't read: {}", line);
                }
            }
        } catch (IOException e) {
            LOG.error("Could not read {}", file, e);
        }
    }

    private void save() {
        try {
            Path temp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.write(temp, before.entrySet().stream().map(e -> e.getKey() + " " + String.join(",", e.getValue())).sorted().toList());
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOG.error("Could not save {}", file, e);
        }
    }
}
