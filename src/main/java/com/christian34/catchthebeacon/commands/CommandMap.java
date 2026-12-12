package com.christian34.catchthebeacon.commands;

import com.christian34.catchthebeacon.CatchTheBeacon;
import com.christian34.catchthebeacon.Debug;
import com.christian34.catchthebeacon.files.FileJobs;
import com.christian34.catchthebeacon.files.FileManager;
import com.christian34.catchthebeacon.game.map.Arena;
import com.christian34.catchthebeacon.game.map.MapHandler;
import com.christian34.catchthebeacon.game.map.MapTrimmer;
import com.christian34.catchthebeacon.lib.lang.I;
import com.christian34.catchthebeacon.lib.lang.LangText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import org.bukkit.command.CommandSender;
import org.incendo.cloud.annotations.Argument;
import org.incendo.cloud.annotations.Command;
import org.incendo.cloud.annotations.CommandDescription;
import org.incendo.cloud.annotations.Flag;
import org.incendo.cloud.annotations.Permission;
import org.incendo.cloud.annotations.suggestion.Suggestions;
import org.incendo.cloud.context.CommandContext;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static com.christian34.catchthebeacon.commands.CommandCatchTheBeacon.ADMIN;
import static com.christian34.catchthebeacon.commands.CommandCatchTheBeacon.ROOT;
import static com.christian34.catchthebeacon.lib.lang.I.i18n;

/**
 * /ctb map: the maps in maps/ - every game copies the map of its arena and its lobby, so a big map is made smaller with
 * /ctb map trim (in the background, after a backup of the region files that change).
 *
 * @author Christian34
 */
@Permission(ADMIN)
public class CommandMap {
    private static final String MAP = ROOT + " map";
    private static final DateTimeFormatter BACKUP_NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss");

    private static MapHandler mapHandler() {
        return CatchTheBeacon.getInstance().getMapHandler();
    }

    private static void send(CommandSender sender, LangText message, Object... arguments) {
        sender.sendMessage(I.prefixed(message, arguments));
    }

    private static long megabytes(long bytes) {
        return Math.round(bytes / (1024.0 * 1024.0));
    }

    /**
     * tells the sender if the map is so big that copying it takes a while
     */
    static void warnIfLarge(CommandSender sender, String map) {
        long size = mapHandler().getLargeMapSize(mapHandler().getMapFolder(map));
        if (size > 0) send(sender, LangText.MAP_LARGE, map, size);
    }

    /**
     * @param lobby true: the arenas with this lobby, false: the arena played on the map
     */
    private static String arenaNames(String map, boolean lobby) {
        return String.join(", ", mapHandler().getGameMaps().stream()
                .filter(arena -> map.equals(lobby ? arena.getLobbyMap().getName() : arena.getName()))
                .map(Arena::getName).sorted().toList());
    }

    @Suggestions("maps")
    public List<String> maps(CommandContext<CommandSender> context, String input) {
        return mapHandler().getMapNames();
    }

    @Command(MAP + " list")
    @CommandDescription("command_map_list")
    public void listCmd(CommandSender sender) {
        List<String> names = mapHandler().getMapNames();
        if (names.isEmpty()) {
            send(sender, LangText.MAP_LIST_EMPTY);
            return;
        }
        send(sender, LangText.MAP_LIST_TITLE, names.size());
        for (String name : names) {
            List<Component> usage = new ArrayList<>();
            String arenas = arenaNames(name, false);
            if (!arenas.isEmpty()) usage.add(i18n(LangText.MAP_USAGE_ARENA, arenas));
            String lobbies = arenaNames(name, true);
            if (!lobbies.isEmpty()) usage.add(i18n(LangText.MAP_USAGE_LOBBY, lobbies));
            if (usage.isEmpty()) usage.add(i18n(LangText.MAP_USAGE_NONE));
            long size = mapHandler().getMapSize(mapHandler().getMapFolder(name));
            sender.sendMessage(i18n(LangText.MAP_LIST_ENTRY, name, megabytes(size),
                    Component.join(JoinConfiguration.commas(true), usage)));
        }
    }

    @Command(MAP + " trim <map>")
    @CommandDescription("command_map_trim")
    public void trimCmd(CommandSender sender, @Argument(value = "map", suggestions = "maps") String name,
                        @Flag("confirm") boolean confirm) {
        // only the folders in maps/, not a path somewhere else
        if (!mapHandler().getMapNames().contains(name)) {
            send(sender, LangText.MAP_NOT_FOUND, name);
            return;
        }
        File map = mapHandler().getMapFolder(name);
        if (mapHandler().isEdited(map)) {
            send(sender, LangText.MAP_TRIM_EDITED, name);
            return;
        }
        if (mapHandler().isTrimming(map)) {
            send(sender, LangText.MAP_TRIM_BUSY, name);
            return;
        }
        File backup = confirm ? new File(FileManager.getPluginFolder(),
                "backups/maps/" + name + "_" + LocalDateTime.now().format(BACKUP_NAME) + ".zip") : null;
        send(sender, confirm ? LangText.MAP_TRIM_RUNNING : LangText.MAP_TRIM_CHECKING, name);
        AtomicReference<MapTrimmer.Result> result = new AtomicReference<>();
        mapHandler().setTrimming(map, true);
        // after the copies that read the map right now, the next ones wait for it
        FileJobs.run(() -> {
            try {
                result.set(backup == null ? MapTrimmer.analyse(map) : MapTrimmer.trim(map, backup));
            } catch (IOException ex) {
                throw new IllegalStateException(ex);
            }
        }, map).whenComplete((done, failure) -> FileJobs.onServerThread(() -> {
            mapHandler().setTrimming(map, false);
            if (failure != null) {
                Debug.warn("Couldn't trim map '" + name + "'", failure);
                send(sender, LangText.MAP_TRIM_FAILED, name, backup == null ? "-" : relative(backup));
                if (backup != null) mapHandler().mapChanged(map);
                return;
            }
            report(sender, name, result.get(), backup);
        }));
    }

    private static String relative(File backup) {
        return "plugins/" + FileManager.getPluginFolder().getName() + "/backups/maps/" + backup.getName();
    }

    private static void report(CommandSender sender, String name, MapTrimmer.Result result, @Nullable File backup) {
        if (result.empty() == 0) {
            send(sender, LangText.MAP_TRIM_NOTHING, name, megabytes(result.size()), result.chunks());
            return;
        }
        if (backup != null) {
            File map = mapHandler().getMapFolder(name);
            mapHandler().mapChanged(map);
            send(sender, LangText.MAP_TRIM_DONE, name, result.empty(), megabytes(result.size()),
                    megabytes(mapHandler().getMapSize(map)), relative(backup));
            return;
        }
        send(sender, LangText.MAP_TRIM_RESULT, name, megabytes(result.size()), result.chunks(), result.empty(),
                megabytes(result.removed()));
        if (result.voided()) send(sender, LangText.MAP_TRIM_VOID_NOTE);
        send(sender, LangText.MAP_TRIM_CONFIRM, name);
    }

}
