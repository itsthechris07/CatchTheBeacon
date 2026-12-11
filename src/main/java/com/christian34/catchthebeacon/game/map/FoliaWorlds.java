package com.christian34.catchthebeacon.game.map;

import com.christian34.catchthebeacon.lib.Scheduler;
import com.christian34.catchthebeacon.files.FileManager;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Comparator;
import java.util.Properties;
import java.util.logging.Logger;

/**
 * Folia can't load or unload worlds while the server runs (createWorld/unloadWorld throw). A Folia server therefore
 * hosts one round per server start (network.mode: game): before the worlds are loaded ({@code onLoad}), the map of
 * the arena and its lobby are copied into the save as dimensions {@code minecraft:ctb_folia} and
 * {@code minecraft:ctb_folia_lobby}, which a data pack of the plugin declares, so the server loads them with the
 * other worlds. After the round the server shuts down (a start script or the host restarts it), so every round
 * starts with fresh copies of the maps.
 */
public final class FoliaWorlds {
    public static final String ARENA_WORLD = GameWorld.PREFIX + "folia";
    public static final String LOBBY_WORLD = GameWorld.PREFIX + "folia_lobby";
    private static final String DATA_PACK = "catchthebeacon";
    /**
     * an overworld without terrain: the maps are void maps, chunks outside of them stay empty
     */
    private static final String DIMENSION = """
            {
              "type": "minecraft:overworld",
              "generator": {
                "type": "minecraft:flat",
                "settings": {"layers": [], "biome": "minecraft:the_void", "structure_overrides": []}
              }
            }
            """;

    /**
     * true if the data pack was just written: the server reads data packs before plugins are loaded, so the
     * worlds are there after the next start
     */
    private static boolean restartNeeded;

    private FoliaWorlds() {
    }

    /**
     * @return true if the server has to be restarted once to load the worlds (data pack written at this start)
     */
    public static boolean isRestartNeeded() {
        return restartNeeded;
    }

    /**
     * @return the name of the world of a game on Folia (the arena or its lobby)
     */
    public static String getWorldName(String gameWorldName) {
        return gameWorldName.endsWith("_lobby") ? LOBBY_WORLD : ARENA_WORLD;
    }

    /**
     * copies the maps of the arena of this game server into the save and writes the data pack declaring them
     *
     * @param pluginFolder the data folder of the plugin
     * @param serverFolder the folder of the server (server.properties)
     * @return the name of the arena, null if nothing was prepared (see the log)
     */
    @Nullable
    public static String prepare(File pluginFolder, File serverFolder, Logger logger) {
        YamlConfiguration config = YamlConfiguration.loadConfiguration(new File(pluginFolder, "config.yml"));
        String mode = config.getString("network.mode", "standalone");
        if (!"game".equalsIgnoreCase(mode.trim())) {
            logger.severe("Folia can't load worlds while the server runs: CatchTheBeacon needs a server for one "
                    + "arena there (network.mode: game in config.yml), see "
                    + "https://itsthechris07.github.io/CatchTheBeacon/folia/");
            return null;
        }
        YamlConfiguration arenas = YamlConfiguration.loadConfiguration(new File(pluginFolder, "arenas.yml"));
        ConfigurationSection arenaSection = arenas.getConfigurationSection("arenas");
        String arena = config.getString("network.arena", "");
        if (arena.isBlank() && arenaSection != null) {
            // like NetworkManager#getArena: the first arena (by name) with a map and a lobby
            arena = arenaSection.getKeys(false).stream()
                    .filter(name -> new File(pluginFolder, "maps/" + name).isDirectory())
                    .filter(name -> arenaSection.getString(name + ".lobby") != null)
                    .min(Comparator.naturalOrder())
                    .orElse("");
        }
        if (arena.isBlank() || arenaSection == null || !arenaSection.isConfigurationSection(arena)) {
            logger.severe("There is no arena to load (network.arena in config.yml)! Set the arena up on a Paper "
                    + "server and copy plugins/CatchTheBeacon (maps/ and arenas.yml) to this server.");
            return null;
        }
        String lobby = arenaSection.getString(arena + ".lobby");
        File arenaMap = new File(pluginFolder, "maps/" + arena);
        File lobbyMap = lobby == null ? null : new File(pluginFolder, "maps/" + lobby);
        if (!arenaMap.isDirectory() || lobbyMap == null || !lobbyMap.isDirectory()) {
            logger.severe("The map or the lobby of arena '" + arena + "' is missing in plugins/CatchTheBeacon/maps!");
            return null;
        }

        File save = new File(serverFolder, getLevelName(serverFolder));
        File dimensions = new File(save, "dimensions/minecraft");
        try {
            restartNeeded = writeDataPack(new File(save, "datapacks/" + DATA_PACK));
        } catch (IOException ex) {
            logger.severe("Couldn't write the data pack of the game worlds: " + ex);
            return null;
        }
        if (!copy(arenaMap, new File(dimensions, ARENA_WORLD)) || !copy(lobbyMap, new File(dimensions, LOBBY_WORLD))) {
            logger.severe("Couldn't copy the maps of arena '" + arena + "' into " + dimensions);
            return null;
        }
        logger.info("Prepared arena '" + arena + "' for this round (Folia)");
        return arena;
    }

    private static boolean copy(File map, File to) {
        FileManager.deleteDirectory(to);
        return GameWorld.copyMap(GameWorld.getMapData(map), to);
    }

    /**
     * @return true if the data pack has changed (it is read at the next start of the server)
     */
    private static boolean writeDataPack(File folder) throws IOException {
        File dimensionFolder = new File(folder, "data/minecraft/dimension");
        if (!dimensionFolder.mkdirs() && !dimensionFolder.isDirectory()) {
            throw new IOException("Couldn't create " + dimensionFolder);
        }
        // the pack format of 26.2 (min/max allow the next versions as long as the format of dimensions stays)
        boolean changed = write(new File(folder, "pack.mcmeta"), """
                {"pack": {"description": "CatchTheBeacon: the worlds of the game (Folia)",
                  "pack_format": 107, "min_format": 107, "max_format": 200}}
                """);
        for (String world : new String[]{ARENA_WORLD, LOBBY_WORLD}) {
            changed |= write(new File(dimensionFolder, world + ".json"), DIMENSION);
        }
        return changed;
    }

    /**
     * @return true if the file was written, false if it already had this content
     */
    private static boolean write(File file, String content) throws IOException {
        if (file.isFile() && Files.readString(file.toPath(), StandardCharsets.UTF_8).equals(content)) return false;
        Files.writeString(file.toPath(), content, StandardCharsets.UTF_8);
        return true;
    }

    private static String getLevelName(File serverFolder) {
        Properties properties = new Properties();
        try (Reader reader = new FileReader(new File(serverFolder, "server.properties"), StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (IOException ignored) {
            // default level name
        }
        String name = properties.getProperty("level-name", "").trim();
        return name.isEmpty() ? "world" : name;
    }
}
