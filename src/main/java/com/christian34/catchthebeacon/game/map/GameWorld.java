package com.christian34.catchthebeacon.game.map;

import com.christian34.catchthebeacon.Debug;
import com.christian34.catchthebeacon.files.FileJobs;
import com.christian34.catchthebeacon.files.FileManager;
import com.christian34.catchthebeacon.lib.Scheduler;
import com.christian34.catchthebeacon.utils.WorldUtils;
import com.google.common.base.Preconditions;
import org.bukkit.Bukkit;
import org.bukkit.GameRules;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.generator.WorldInfo;
import org.bukkit.util.BlockVector;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A temporary copy of a map in plugins/CatchTheBeacon/maps, loaded as its own world.
 * <p>
 * Since 26.1 Paper stores every world as a dimension of the main world ({@code world/dimensions/minecraft/<key>}),
 * a folder next to the main world is ignored (without level.dat) or moved there once (with level.dat). So the map
 * is copied directly into the dimension folder and loaded by its key.
 * <p>
 * The map is copied off the server thread ({@link #prepare()}, a big map takes seconds), only loading the copy happens
 * on it.
 */
public class GameWorld {
    public static final String PREFIX = "ctb_";
    /**
     * files and folders of a (pre 26.1) world save that don't belong into a dimension folder
     */
    private static final Set<String> SKIPPED_FILES = Set.of("level.dat", "level.dat_old", "uid.dat", "session.lock",
            "DIM-1", "DIM1", "dimensions", "playerdata", "players", "advancements", "stats", "datapacks",
            MapTrimmer.MARKER);
    /**
     * a copy that takes longer is reported in the console (with the hint to trim the map)
     */
    static final long SLOW_COPY_MILLIS = 2000;
    /**
     * how long the last copy of every map took (ms) - the disk and virus scanners decide that, not the size alone
     */
    private static final Map<File, Long> COPY_MILLIS = new ConcurrentHashMap<>();
    private static File dimensionsFolder;
    private static final String METADATA_FILE = "data/paper/metadata.dat";
    private final File sourceFile;
    private final String worldName;
    private WeakReference<World> world;
    /**
     * the copy of the map that is made off the server thread, null: not started (or the copy has been deleted)
     */
    @Nullable
    private CompletableFuture<Void> copy;

    public GameWorld(File sourceFile, String name) {
        this.sourceFile = sourceFile;
        if (sourceFile == null || !sourceFile.exists()) {
            throw new IllegalArgumentException("Map folder " + sourceFile + " does not exist!");
        }
        String worldName = (PREFIX + name).toLowerCase(Locale.ROOT);
        // Folia: the worlds loaded at the start of the server (FoliaWorlds)
        this.worldName = Scheduler.FOLIA ? FoliaWorlds.getWorldName(worldName) : worldName;
    }

    /**
     * the folder the worlds of the server are stored in (world/dimensions/minecraft)
     */
    public static File getDimensionsFolder() {
        if (dimensionsFolder != null) return dimensionsFolder;
        return Bukkit.getWorlds().getFirst().getWorldFolder().getParentFile();
    }

    /**
     * the folder of a loaded world: dimensions/namespace/key (like {@link World#getWorldFolder()}, which MockBukkit lacks)
     */
    public static File getFolder(World world) {
        NamespacedKey key = world.getKey();
        return new File(getDimensionsFolder().getParentFile(), key.getNamespace() + "/" + key.getKey());
    }

    /**
     * only for the tests: MockBukkit doesn't know where worlds are stored
     */
    public static void setDimensionsFolder(@Nullable File folder) {
        dimensionsFolder = folder;
    }

    /**
     * deletes all copies of maps that are left over (e.g. after a crash)
     */
    public static void deleteLeftovers() {
        // Folia: the worlds of the game are loaded with the server (FoliaWorlds) and can't be unloaded
        if (Scheduler.FOLIA) return;
        for (World world : Bukkit.getWorlds()) {
            if (world.getName().startsWith(PREFIX)) {
                Bukkit.unloadWorld(world, false);
            }
        }
        File[] folders = getDimensionsFolder().listFiles(file -> file.isDirectory() && file.getName().startsWith(PREFIX));
        if (folders == null) return;
        for (File folder : folders) {
            Debug.info("Deleting leftover world " + folder.getName());
            FileManager.deleteDirectory(folder);
        }
    }

    /**
     * the folder with the world data of the map: the map itself, or the overworld of a world saved with 26.1+
     */
    static File getMapData(File map) {
        File overworld = new File(map, "dimensions/minecraft/overworld");
        return overworld.isDirectory() ? overworld : map;
    }

    private File getMapData() {
        return getMapData(sourceFile);
    }

    private File getWorldFolder() {
        return new File(getDimensionsFolder(), worldName);
    }

    /**
     * @return the folder of the map this world is a copy of
     */
    public File getSourceFile() {
        return sourceFile;
    }

    /**
     * copies the map off the server thread, {@link #loadWorld()} waits for it (Folia: nothing to do, the copies are
     * made when the server starts)
     *
     * @return completes when the copy has been made (exceptionally if it failed)
     */
    public CompletableFuture<Void> prepare() {
        if (copy != null) return copy;
        if (Scheduler.FOLIA || world != null) return CompletableFuture.completedFuture(null);
        File to = getWorldFolder();
        this.copy = FileJobs.run(() -> {
            long started = System.currentTimeMillis();
            FileManager.deleteDirectory(to);
            if (!copyMap(getMapData(), to)) {
                FileManager.deleteDirectory(to);
                throw new IllegalStateException("Couldn't copy map " + sourceFile + " to " + to);
            }
            long millis = System.currentTimeMillis() - started;
            COPY_MILLIS.put(sourceFile, millis);
            if (millis >= SLOW_COPY_MILLIS) {
                Debug.warn("Copying map '" + sourceFile.getName() + "' (" + MapTrimmer.size(sourceFile) / (1024 * 1024)
                        + " MB) took " + millis / 100 / 10.0 + " s - /ctb map trim " + sourceFile.getName()
                        + " can make it smaller");
            }
        }, to, sourceFile);
        return copy;
    }

    /**
     * @return how long the last copy of the map took (ms), null: it hasn't been copied since the server started
     */
    @Nullable
    static Long getCopyMillis(File map) {
        return COPY_MILLIS.get(map);
    }

    /**
     * the map has changed (trimmed, edited): the time of its last copy doesn't say anything anymore
     */
    static void forgetCopyMillis(File map) {
        COPY_MILLIS.remove(map);
    }

    /**
     * deletes the copy that has been made (or is made right now) but isn't loaded
     */
    public void discardCopy() {
        if (copy == null || world != null) return;
        this.copy = null;
        deleteLater(getWorldFolder());
    }

    private static void deleteLater(File folder) {
        FileJobs.run(() -> FileManager.deleteDirectory(folder), folder);
    }

    /**
     * loads the copy of the map - waits for it if it is made right now
     */
    public void loadWorld() {
        if (getWorld() != null) return;

        if (Scheduler.FOLIA) {
            World world = Bukkit.getWorld(NamespacedKey.minecraft(worldName));
            if (world == null) {
                throw new IllegalStateException("Folia can't load worlds while the server runs, only the arena "
                        + "prepared at the start of the server can be played (network.mode: game)");
            }
            this.world = new WeakReference<>(world);
            setUp(world);
            return;
        }

        try {
            prepare().join();
        } catch (CompletionException ex) {
            // the next try makes a new copy
            this.copy = null;
            throw ex.getCause() instanceof RuntimeException cause ? cause : new IllegalStateException(ex.getCause());
        }

        World world = new WorldCreator(NamespacedKey.minecraft(worldName))
                .generator(new MapGenerator(readSpawn(sourceFile), MapTrimmer.isVoid(sourceFile))).createWorld();
        if (world == null) {
            discardCopy();
            throw new IllegalStateException("Couldn't load world " + worldName + " (see the log above)");
        }

        this.world = new WeakReference<>(world);
        setUp(world);
    }

    /**
     * @return the height of a spawn that isn't known yet (the copy of a map without level.dat): no map has its spawn at
     * the bottom of the world
     */
    static int unknownHeight(WorldInfo world) {
        return world.getMinHeight();
    }

    /**
     * the spawn of the world: without level.dat in the map its height is found now - only then its chunk is loaded
     */
    public static Location getSpawn(World world) {
        Location spawn = world.getSpawnLocation();
        if (spawn.getBlockY() > unknownHeight(world)) return spawn;
        int y = world.getHighestBlockYAt(spawn.getBlockX(), spawn.getBlockZ(), HeightMap.MOTION_BLOCKING_NO_LEAVES);
        // nothing there (a void map): the default of the server
        y = y <= unknownHeight(world) ? 64 : y + 1;
        world.setSpawnLocation(spawn.getBlockX(), y, spawn.getBlockZ());
        return world.getSpawnLocation();
    }

    /**
     * @return the spawn of the map from its level.dat (null if it has none)
     */
    @Nullable
    static BlockVector readSpawn(File map) {
        File file = new File(map, "level.dat");
        if (!file.isFile()) return null;
        try {
            Map<String, Object> root = RegionFile.readNbt(file);
            if (root == null || !(root.get("Data") instanceof Map<?, ?> data)) return null;
            // since 1.21.9: spawn.pos, before SpawnX/Y/Z
            if (data.get("spawn") instanceof Map<?, ?> spawn && spawn.get("pos") instanceof int[] pos && pos.length == 3) {
                return new BlockVector(pos[0], pos[1], pos[2]);
            }
            if (data.get("SpawnX") instanceof Integer x && data.get("SpawnY") instanceof Integer y
                    && data.get("SpawnZ") instanceof Integer z) {
                return new BlockVector(x, y, z);
            }
        } catch (IOException | RuntimeException ex) {
            Debug.info("Couldn't read the spawn of map " + map.getName() + ": " + ex);
        }
        return null;
    }

    private static void setUp(World world) {
        // Folia: the time and game rules may only be changed on the global thread
        if (Scheduler.FOLIA && !Bukkit.isGlobalTickThread()) {
            Scheduler.global(() -> setUp(world));
            return;
        }
        world.setAutoSave(false);
        world.setTime(2000);
        world.setGameRule(GameRules.ADVANCE_TIME, false);
        world.setGameRule(GameRules.SPAWN_MOBS, false);
        world.setGameRule(GameRules.MOB_DROPS, false);
        world.setGameRule(GameRules.KEEP_INVENTORY, true);
        world.setGameRule(GameRules.SHOW_DEATH_MESSAGES, false);
        world.setGameRule(GameRules.ADVANCE_WEATHER, false);
        world.setGameRule(GameRules.SPAWN_MONSTERS, false);
        world.setGameRule(GameRules.SHOW_ADVANCEMENT_MESSAGES, false);
        // Folia: entities may only be touched on the thread of their region, the listener removes them
        if (WorldUtils.isPlayWorld(world) && !Scheduler.FOLIA) {
            // mobs of chunks loaded later are removed by the WorldEventListener
            world.getEntitiesByClass(Mob.class).forEach(Entity::remove);
        }
    }

    static boolean copyMap(File from, File to) {
        if (!to.mkdirs() && !to.isDirectory()) return false;
        File[] files = from.listFiles();
        if (files == null) return false;
        for (File file : files) {
            if (SKIPPED_FILES.contains(file.getName())) continue;
            if (!FileManager.copyFolder(file, new File(to, file.getName()))) return false;
        }
        // holds the uuid of the world (like uid.dat before 26.1): Paper refuses to load a world with the uuid of an
        // already loaded one, e.g. if the map is a copy of a world of the server - without it Paper creates a new one
        new File(to, METADATA_FILE).delete();
        return true;
    }

    /**
     * unloads the world and deletes its folder
     *
     * @param save true to copy the world back into the map folder (after editing the map)
     */
    public void close(boolean save) throws Exception {
        World world = getWorld();
        if (world == null) {
            discardCopy();
            return;
        }

        if (Scheduler.FOLIA) {
            // can't be unloaded: the copy is replaced at the next start of the server
            this.world = null;
            return;
        }

        if (!world.getPlayers().isEmpty()) {
            throw new Exception("Can't close world '" + worldName + "'! There are still players in the world.");
        }

        if (!Bukkit.unloadWorld(world, save)) {
            throw new Exception("Couldn't unload world '" + worldName + "'!");
        }
        this.world = null;
        this.copy = null;
        File worldFolder = getWorldFolder();
        // no copy of the map is made while it is saved
        if (save) FileJobs.await(sourceFile);
        if (save && !copyMap(worldFolder, getMapData())) {
            Debug.warn("Couldn't save world '" + worldName + "' to " + getMapData() + " - the copy is kept in " + worldFolder);
            return;
        }
        // a big world takes a while to delete: the next copy under that name waits for it
        deleteLater(worldFolder);
    }

    public World getWorld() {
        if (this.world == null) {
            return null;
        }

        World world = this.world.get();
        Preconditions.checkArgument(world != null, "World unloaded");
        return world;
    }

    public String getWorldName() {
        return worldName;
    }

}
