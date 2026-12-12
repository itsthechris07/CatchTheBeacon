package com.christian34.catchthebeacon.game.map;

import com.christian34.catchthebeacon.files.FileJobs;
import com.christian34.catchthebeacon.files.FileManager;
import com.christian34.catchthebeacon.game.Game;
import com.christian34.catchthebeacon.game.GameTestBase;
import com.christian34.catchthebeacon.game.states.GameState;
import org.bukkit.util.BlockVector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The maps: copied in the background, the warning about big ones and /ctb map trim.
 *
 * @author Christian34
 */
class MapsTest extends GameTestBase {
    @TempDir
    File temp;
    private PlayerMock admin;
    /**
     * the file jobs that haven't been run yet (after {@link #holdJobs()})
     */
    private final List<Runnable> jobs = new ArrayList<>();

    @BeforeEach
    void setUpAdmin() {
        admin = addAdmin("Admin2");
    }

    private void holdJobs() {
        FileJobs.setExecutor(jobs::add);
    }

    private void runJobs() {
        while (!jobs.isEmpty()) {
            jobs.removeFirst().run();
        }
    }

    private File map(String name) {
        return plugin.getMapHandler().getMapFolder(name);
    }

    private Game onlyGame() {
        assertEquals(1, plugin.getGameManager().getGames().size());
        return plugin.getGameManager().getGames().iterator().next();
    }

    /**
     * @return the folders of the copies of maps
     */
    private static List<String> copies() {
        String[] folders = GameWorld.getDimensionsFolder().list((dir, name) -> name.startsWith(GameWorld.PREFIX));
        return folders == null ? List.of() : List.of(folders);
    }

    // ---------------------------------------------------------------- region files

    private static byte[] nbt(Map<String, Object> root) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.write(2);
        try (DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            writeCompound(out, root);
        }
        return bytes.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private static void writeCompound(DataOutputStream out, Map<String, Object> compound) throws IOException {
        for (Map.Entry<String, Object> entry : compound.entrySet()) {
            Object value = entry.getValue();
            if (value instanceof String text) {
                out.writeByte(8);
                out.writeUTF(entry.getKey());
                out.writeUTF(text);
            } else if (value instanceof Integer number) {
                out.writeByte(3);
                out.writeUTF(entry.getKey());
                out.writeInt(number);
            } else if (value instanceof long[] array) {
                out.writeByte(12);
                out.writeUTF(entry.getKey());
                out.writeInt(array.length);
                for (long element : array) {
                    out.writeLong(element);
                }
            } else if (value instanceof Map<?, ?> map) {
                out.writeByte(10);
                out.writeUTF(entry.getKey());
                writeCompound(out, (Map<String, Object>) map);
            } else if (value instanceof List<?> list) {
                out.writeByte(9);
                out.writeUTF(entry.getKey());
                out.writeByte(list.isEmpty() ? 0 : 10);
                out.writeInt(list.size());
                for (Object element : list) {
                    writeCompound(out, (Map<String, Object>) element);
                }
            }
        }
        out.writeByte(0);
    }

    /**
     * a chunk with one section of these blocks
     */
    private static RegionFile.Chunk chunk(String... blocks) throws IOException {
        return withStatus("minecraft:full", blocks);
    }

    private static RegionFile.Chunk withStatus(String status, String... blocks) throws IOException {
        List<Object> palette = new ArrayList<>();
        for (String block : blocks) {
            palette.add(Map.of("Name", block));
        }
        Map<String, Object> states = new HashMap<>();
        states.put("palette", palette);
        if (blocks.length > 1) states.put("data", new long[256]);
        Map<String, Object> root = new HashMap<>();
        root.put("DataVersion", 4000);
        root.put("Status", status);
        root.put("sections", List.of(Map.of("block_states", states), Map.of("biomes", Map.of())));
        root.put("block_entities", List.of());
        return new RegionFile.Chunk(nbt(root), 1);
    }

    private static RegionFile.Chunk entities(int count) throws IOException {
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(Map.of("id", "minecraft:armor_stand"));
        }
        return new RegionFile.Chunk(nbt(Map.of("Entities", list)), 1);
    }

    private static File region(File map, String folder, int x, int z) {
        return new File(map, folder + "/r." + x + "." + z + ".mca");
    }

    private static void write(File file, Map<Integer, RegionFile.Chunk> chunks) throws IOException {
        assertTrue(file.getParentFile().mkdirs() || file.getParentFile().isDirectory());
        RegionFile.write(file, chunks);
    }

    @Test
    void readsAndWritesRegionFiles() throws IOException {
        File file = region(temp, "region", 0, 0);
        RegionFile.Chunk stone = chunk("minecraft:stone", "minecraft:air");
        write(file, Map.of(0, stone, 1023, chunk("minecraft:air")));
        Map<Integer, RegionFile.Chunk> read = RegionFile.read(file);
        assertEquals(Set.of(0, 1023), read.keySet());
        assertArrayEquals(stone.payload(), read.get(0).payload());
        Map<String, Object> nbt = RegionFile.readNbt(read.get(0));
        assertNotNull(nbt);
        assertEquals("minecraft:full", nbt.get("Status"));
        // an empty region is deleted
        write(file, Map.of());
        assertFalse(file.exists());
    }

    @Test
    void emptyChunks() throws IOException {
        assertTrue(MapTrimmer.isEmpty(chunk("minecraft:air"), null));
        assertTrue(MapTrimmer.isEmpty(chunk("minecraft:air"), entities(0)));
        assertFalse(MapTrimmer.isEmpty(chunk("minecraft:air", "minecraft:stone"), null));
        // an armor stand, a hologram, an NPC
        assertFalse(MapTrimmer.isEmpty(chunk("minecraft:air"), entities(1)));
        // something it can't read
        assertFalse(MapTrimmer.isEmpty(new RegionFile.Chunk(new byte[]{4, 1, 2, 3}, 1), null));
        // generation has only begun: never sent to the players, the server finishes it again
        assertEquals(MapTrimmer.Kind.UNFINISHED,
                MapTrimmer.classify(withStatus("minecraft:features", "minecraft:stone", "minecraft:air"), null));
        assertEquals(MapTrimmer.Kind.KEEP, MapTrimmer.classify(withStatus("minecraft:features", "minecraft:air"),
                entities(1)));
    }

    @Test
    void trimRemovesEmptyChunks() throws IOException {
        File map = new File(temp, "void");
        write(region(map, "region", 0, 0), Map.of(0, chunk("minecraft:air"), 1,
                chunk("minecraft:stone", "minecraft:air"), 2, chunk("minecraft:air")));
        write(region(map, "entities", 0, 0), Map.of(2, entities(1)));
        write(region(map, "region", 1, 0), Map.of(5, chunk("minecraft:air")));

        MapTrimmer.Result result = MapTrimmer.analyse(map);
        assertEquals(4, result.chunks());
        assertEquals(2, result.empty());
        assertTrue(result.voided());
        assertTrue(result.removed() > 0);
        // nothing has changed
        assertEquals(3, RegionFile.read(region(map, "region", 0, 0)).size());
        assertFalse(MapTrimmer.isVoid(map));

        File backup = new File(temp, "backups/void.zip");
        MapTrimmer.trim(map, backup);
        assertEquals(Set.of(1, 2), RegionFile.read(region(map, "region", 0, 0)).keySet());
        assertFalse(region(map, "region", 1, 0).exists());
        assertTrue(backup.isFile());
        // the removed chunks stay empty in the copies
        assertTrue(MapTrimmer.isVoid(map));
        assertEquals(0, MapTrimmer.analyse(map).empty());
    }

    @Test
    void unfinishedChunksDontMakeAVoidMap() throws IOException {
        File map = new File(temp, "valley");
        write(region(map, "region", 0, 0), Map.of(0, chunk("minecraft:stone", "minecraft:air"),
                1, withStatus("minecraft:structure_starts", "minecraft:air"),
                2, withStatus("minecraft:noise", "minecraft:stone", "minecraft:air")));
        MapTrimmer.Result result = MapTrimmer.trim(map, new File(temp, "valley.zip"));
        assertEquals(2, result.empty());
        assertFalse(result.voided());
        assertEquals(Set.of(0), RegionFile.read(region(map, "region", 0, 0)).keySet());
        // the terrain next to the map is generated as before
        assertFalse(MapTrimmer.isVoid(map));
    }

    // ---------------------------------------------------------------- the copies

    @Test
    void theGameIsCreatedOnceItsLobbyIsCopied() {
        execute(admin, "ctb arena castle removegame");
        messages(admin);
        holdJobs();
        execute(admin, "ctb arena castle creategame");
        assertContains(messages(admin), "The lobby of arena 'castle' is being copied");
        assertTrue(plugin.getGameManager().getGames().isEmpty());

        runJobs();
        assertNotNull(onlyGame().getLobbyWorld().getWorld());
        assertContains(messages(admin), "with arena 'castle' has been created");
    }

    @Test
    void theArenaIsLoadedOnceItsMapIsCopied() {
        execute(admin, "ctb arena castle removegame");
        FileJobs.setExecutor(Runnable::run);
        execute(admin, "ctb arena castle creategame");
        game = onlyGame();
        // the map has changed: it is copied again
        holdJobs();
        plugin.getMapHandler().mapChanged(map("castle"));
        execute(red, "ctb join");
        execute(blue, "ctb join");
        assertEquals(2, game.getGamePlayers().size());
        assertNull(game.getGameWorld().getWorld());

        runJobs();
        assertNotNull(game.getGameWorld().getWorld());
        startGame();
        assertEquals(gameWorld(), red.getWorld());
    }

    @Test
    void theLobbyOfTheNextRoundIsCopiedDuringTheRound() {
        startGame();
        List<String> lobbies = copies().stream().filter(name -> name.endsWith("_lobby")).toList();
        assertEquals(2, lobbies.size(), lobbies.toString());

        // the next round doesn't need another copy of the lobby
        holdJobs();
        execute(admin, "ctb game " + game.getUniqueId() + " stop");
        Game next = onlyGame();
        assertNotSame(game, next);
        assertEquals(GameState.PENDING, next.getGameState());
        assertTrue(lobbies.contains(next.getLobbyWorld().getWorldName()));
        runJobs();
        // the worlds of the old round are gone: the lobby and the arena of the new one
        assertEquals(2, copies().size(), copies().toString());
    }

    @Test
    void withoutAGameNoCopiesAreLeft() {
        startGame();
        execute(admin, "ctb arena castle removegame");
        assertEquals(List.of(), copies());
    }

    @Test
    void aFailedCopyIsReported() throws IOException {
        execute(admin, "ctb arena castle removegame");
        messages(admin);
        FileManager.deleteDirectory(map("lobby"));
        // not a folder anymore
        Files.writeString(map("lobby").toPath(), "");
        execute(admin, "ctb arena castle creategame --force");
        assertTrue(plugin.getGameManager().getGames().isEmpty());
        assertEquals(List.of(), copies());
    }

    @Test
    void editingWaitsForTheCopy() {
        holdJobs();
        execute(admin, "ctb arena castle edit");
        List<String> messages = messages(admin);
        assertContains(messages, "The world is loading");
        assertNotContains(messages, "The world is ready");
        execute(admin, "ctb map trim castle");
        assertContains(messages(admin), "is being edited right now");

        runJobs();
        assertContains(messages(admin), "The world is ready");
        assertEquals("ctb_castle_temp", admin.getWorld().getName());
        execute(admin, "ctb arena castle save");
        runJobs();
        assertNotEquals("ctb_castle_temp", admin.getWorld().getName());
        assertFalse(copies().contains("ctb_castle_temp"));
    }

    @Test
    void aPlayerWhoLeavesDoesntEditTheMap() {
        holdJobs();
        execute(admin, "ctb arena castle edit");
        admin.disconnect();
        runJobs();
        assertFalse(MapTemplate.isEdited(map("castle")));
        assertFalse(copies().contains("ctb_castle_temp"));
    }

    @Test
    void theSetupWaitsForTheCopies() {
        execute(admin, "ctb arena castle removegame");
        messages(admin);
        holdJobs();
        execute(admin, "ctb arena castle setup");
        assertContains(messages(admin), "The world is loading");
        assertNull(plugin.getSetupManager().getSession(admin));

        runJobs();
        assertNotNull(plugin.getSetupManager().getSession(admin));
        assertEquals("ctb_castle_temp", admin.getWorld().getName());
        execute(admin, "ctb arena castle setup exit");
        runJobs();
        assertTrue(MapTemplate.getTemplates().isEmpty());
    }

    @Test
    void readsTheSpawnOfTheMap() throws IOException {
        File map = new File(temp, "old");
        assertNull(GameWorld.readSpawn(map));
        assertTrue(map.mkdirs());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(new GZIPOutputStream(bytes))) {
            out.writeByte(10);
            out.writeUTF("");
            writeCompound(out, Map.of("Data", Map.of("SpawnX", 10, "SpawnY", 70, "SpawnZ", -5)));
        }
        Files.write(new File(map, "level.dat").toPath(), bytes.toByteArray());
        assertEquals(new BlockVector(10, 70, -5), GameWorld.readSpawn(map));
    }

    @Test
    void theGeneratorOfATrimmedMapIsEmpty() {
        assertTrue(new MapGenerator(null, false).shouldGenerateNoise());
        MapGenerator empty = new MapGenerator(null, true);
        assertFalse(empty.shouldGenerateNoise() || empty.shouldGenerateSurface() || empty.shouldGenerateCaves()
                || empty.shouldGenerateDecorations() || empty.shouldGenerateMobs() || empty.shouldGenerateStructures());
    }

    // ---------------------------------------------------------------- the commands

    @Test
    void trimCommand() throws IOException {
        write(region(map("castle"), "region", 0, 0), Map.of(0, chunk("minecraft:stone", "minecraft:air"),
                1, chunk("minecraft:air")));
        execute(admin, "ctb map list");
        List<String> list = messages(admin);
        assertContains(list, "castle 0 MB, arena castle [Trim]");
        assertContains(list, "lobby 0 MB, lobby of castle [Trim]");

        execute(admin, "ctb map trim castle");
        List<String> messages = messages(admin);
        assertContains(messages, "Removable: 1 empty or unfinished chunks");
        assertContains(messages, "[Trim]");
        assertEquals(2, RegionFile.read(region(map("castle"), "region", 0, 0)).size());

        execute(admin, "ctb map trim castle --confirm");
        assertContains(messages(admin), "The map 'castle' has been trimmed: 1 chunks removed");
        assertEquals(Set.of(0), RegionFile.read(region(map("castle"), "region", 0, 0)).keySet());
        File[] backups = new File(FileManager.getPluginFolder(), "backups/maps").listFiles();
        assertEquals(1, Objects.requireNonNull(backups).length);
        // the copies of the games: empty where the map has no chunks
        assertTrue(MapTrimmer.isVoid(map("castle")));

        execute(admin, "ctb map trim castle");
        assertContains(messages(admin), "has nothing to remove");
        execute(admin, "ctb map trim nope");
        assertContains(messages(admin), "Couldn't find the map 'nope'");
        execute(admin, "ctb map trim ..");
        assertContains(messages(admin), "Couldn't find the map '..'");
    }

    @Test
    void aMapIsntEditedWhileItIsTrimmed() {
        holdJobs();
        execute(admin, "ctb map trim castle");
        execute(admin, "ctb map trim castle");
        assertContains(messages(admin), "is being checked or trimmed right now");
        execute(admin, "ctb arena castle edit");
        assertContains(messages(admin), "is being checked or trimmed right now");
        runJobs();
        assertContains(messages(admin), "has nothing to remove");
        assertFalse(plugin.getMapHandler().isTrimming(map("castle")));
    }

    @Test
    void warnsAboutBigMaps() throws IOException {
        execute(admin, "ctb arena castle check");
        assertNotContains(messages(admin), "every game copies it");
        try (RandomAccessFile file = new RandomAccessFile(new File(map("castle"), "region.mca"), "rw")) {
            file.setLength(60L * 1024 * 1024);
        }
        // the copies of the running games aren't made now: their time would count instead of the size
        holdJobs();
        plugin.getMapHandler().mapChanged(map("castle"));
        execute(admin, "ctb arena castle check");
        assertContains(messages(admin), "The map 'castle' has 60 MB - every game copies it");
    }

}
