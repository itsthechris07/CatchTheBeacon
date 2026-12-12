package com.christian34.catchthebeacon.game.map;

import com.christian34.catchthebeacon.utils.WorldUtils;
import com.christian34.catchthebeacon.CatchTheBeacon;
import com.christian34.catchthebeacon.Debug;
import com.christian34.catchthebeacon.files.ArenasFile;
import com.christian34.catchthebeacon.files.FileManager;
import com.christian34.catchthebeacon.game.IncompleteConfigurationException;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;


public class MapHandler {
    private static final long SIZE_CACHE_MILLIS = 60_000;
    /**
     * a map that hasn't been copied yet: bigger ones take about a second or more (a slow disk, a virus scanner)
     */
    private static final long LARGE_MAP_MB = 50;
    private final ArenasFile arenasFile;
    private final Set<Arena> arenas;
    private final CatchTheBeacon instance;
    private final File mapDirectory;
    /**
     * the sizes of the maps (bytes) with the time they were measured: walking through a big map takes a moment
     */
    private final Map<File, long[]> sizes = new HashMap<>();
    /**
     * the maps that are checked or trimmed right now
     */
    private final Set<File> trimming = new HashSet<>();

    public MapHandler(CatchTheBeacon instance) {
        this.arenasFile = instance.getFileManager().getArenasFile();
        this.arenas = Collections.synchronizedSet(new HashSet<>());
        this.instance = instance;
        this.mapDirectory = new File(FileManager.getPluginFolder(), "maps/");
        MapPreset.installDownloaded(instance, mapDirectory);
        loadMaps();
        if (arenas.isEmpty()) {
            for (MapPreset preset : MapPreset.notInstalled(instance)) {
                Debug.info("No arenas yet? Download '" + preset.displayName() + "' by " + preset.author() + " ("
                        + preset.url() + "), put the zip into " + mapDirectory + " and restart (or run /ctb arena create "
                        + preset.name() + ") - its setup comes with CatchTheBeacon");
            }
        }
    }

    public ArenasFile getArenasFile() {
        return arenasFile;
    }

    public Set<Arena> getGameMaps() {
        return arenas;
    }

    private void loadMaps() {
        for (File file : mapDirectory.listFiles()) {
            if (file.isDirectory()) {
                String name = file.getName();
                name = name.replace(" ", "_").replaceAll("[^A-Za-z0-9_]", "");
                //noinspection ResultOfMethodCallIgnored
                file.renameTo(new File(mapDirectory, name));
            }
        }
        ConfigurationSection section = arenasFile.getSection("");
        if (section == null) {
            Debug.warn("no arenas found");
            return;
        }

        for (String mapName : section.getKeys(false)) {
            try {
                arenas.add(new Arena(mapName));
            } catch (IncompleteConfigurationException ignored) {
                Debug.warn("The configuration for arena '" + mapName + "' is not completed yet!");
            }
        }
    }

    public boolean createMap(String name) {
        File file = new File(FileManager.getPluginFolder(), "maps/" + name);
        if (!file.exists() || !file.isDirectory()) {
            return false;
        }
        String prefix = name + ".";
        arenasFile.set(prefix + "min-players", 2);
        arenasFile.set(prefix + "max-players", 8);
        arenasFile.save();
        try {
            Arena arena = new Arena(name);
            arenas.add(arena);
        } catch (IncompleteConfigurationException ex) {
            Debug.warn(ex.getMessage());
            return false;
        }
        return true;
    }

    /**
     * folder names in plugins/CatchTheBeacon/maps may only contain letters, digits and _
     */
    public static String toMapName(String name) {
        return name.replace(" ", "_").replaceAll("[^A-Za-z0-9_]", "");
    }

    /**
     * sets up the downloaded map of the preset (see {@link MapPreset#install})
     *
     * @return the name of the arena, null if it couldn't be set up
     */
    @Nullable
    public String installPreset(MapPreset preset) {
        return preset.install(instance, mapDirectory);
    }

    @Nullable
    public File findPresetDownload(MapPreset preset) {
        return preset.findDownload(mapDirectory);
    }

    public boolean isMap(String name) {
        return new File(mapDirectory, name).isDirectory();
    }

    public List<String> getMapNames() {
        File[] folders = mapDirectory.listFiles(File::isDirectory);
        if (folders == null) return List.of();
        return Arrays.stream(folders).map(File::getName).sorted().toList();
    }

    public File getMapFolder(String name) {
        return new File(mapDirectory, name);
    }

    /**
     * the map has been changed (edited, trimmed): the copies made of it in advance are made again
     */
    public void mapChanged(File map) {
        sizes.remove(map);
        GameWorld.forgetCopyMillis(map);
        instance.getGameManager().mapChanged(map);
    }

    /**
     * @return the size of the map (bytes, measured at most once a minute)
     */
    public long getMapSize(File map) {
        long[] cached = sizes.get(map);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached[1] < SIZE_CACHE_MILLIS) return cached[0];
        long size = MapTrimmer.size(map);
        sizes.put(map, new long[]{size, now});
        return size;
    }

    /**
     * @return the size of the map in MB if copying it takes long (every game copies it), else -1 - measured by its
     * last copy, a map that hasn't been copied yet by its size
     */
    public long getLargeMapSize(File map) {
        if (!map.isDirectory()) return -1;
        long megabytes = getMapSize(map) / (1024 * 1024);
        Long millis = GameWorld.getCopyMillis(map);
        boolean slow = millis != null ? millis >= GameWorld.SLOW_COPY_MILLIS : megabytes > LARGE_MAP_MB;
        return slow ? Math.max(1, megabytes) : -1;
    }

    /**
     * @return true if a copy of the map is edited: it would be saved over the map
     */
    public boolean isEdited(File map) {
        return MapTemplate.isEdited(map);
    }

    public boolean isTrimming(File map) {
        return trimming.contains(map);
    }

    public void setTrimming(File map, boolean running) {
        if (running) {
            trimming.add(map);
        } else {
            trimming.remove(map);
        }
    }

    /**
     * worlds of the server that can be imported as a map (not the copies made by this plugin)
     */
    public static List<World> getImportableWorlds() {
        return Bukkit.getWorlds().stream().filter(world -> !WorldUtils.isGameWorld(world)).toList();
    }

    @Nullable
    public static World getImportableWorld(String name) {
        return getImportableWorlds().stream().filter(world -> world.getName().equalsIgnoreCase(name)).findFirst()
                .orElse(null);
    }

    /**
     * copies a (loaded) world of the server into plugins/CatchTheBeacon/maps
     *
     * @return false if the map already exists or the world couldn't be copied
     */
    public boolean importWorld(World world, String mapName) {
        File target = new File(mapDirectory, mapName);
        if (target.exists()) return false;
        try {
            world.save();
        } catch (RuntimeException ex) {
            // not implemented by MockBukkit - on a server the copy would miss the latest changes
            Debug.warn("Couldn't save world '" + world.getName() + "' before copying it: " + ex);
        }
        File source = GameWorld.getFolder(world);
        if (!FileManager.copyFolder(source, target)) {
            Debug.warn("Couldn't copy world '" + world.getName() + "' from " + source + " to " + target);
            FileManager.deleteDirectory(target);
            return false;
        }
        Debug.info("Imported world '" + world.getName() + "' as map '" + mapName + "'");
        return true;
    }

    @Nullable
    public Arena getArena(String name) {
        for (Arena map : arenas) {
            if (map.getName().equalsIgnoreCase(name)) {
                return map;
            }
        }
        return null;
    }

}
