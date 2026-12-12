package com.christian34.catchthebeacon.game.map;

import com.christian34.catchthebeacon.utils.WorldUtils;
import com.christian34.catchthebeacon.lib.Scheduler;
import com.christian34.catchthebeacon.CatchTheBeacon;
import com.christian34.catchthebeacon.Debug;
import com.christian34.catchthebeacon.files.FileJobs;
import com.christian34.catchthebeacon.files.FileManager;
import com.christian34.catchthebeacon.lib.lang.LangText;
import com.christian34.catchthebeacon.user.GamePlayer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;


public class MapTemplate {
    private static final Set<MapTemplate> templates = new HashSet<>();
    private final GameMap map;
    private final GameWorld gameWorld;
    private boolean loading;
    /**
     * the number of players waiting for the copy of the map
     */
    private int waiting;
    private boolean copied;

    private MapTemplate(GameMap map) {
        this.map = map;
        File sourceFile = new File(FileManager.getPluginFolder() + "/maps/" + map.getName());
        this.gameWorld = new GameWorld(sourceFile, sourceFile.getName() + "_temp");
    }

    public static Set<MapTemplate> getTemplates() {
        return templates;
    }

    @NotNull
    public static MapTemplate get(GameMap map) {
        for (MapTemplate template : templates) {
            if (template.getMap().equals(map)) {
                return template;
            }
        }
        Debug.info("Creating template for map '" + map.getName() + "'...");
        MapTemplate template = new MapTemplate(map);
        templates.add(template);
        return template;
    }

    public static boolean hasTemplate(GameMap map) {
        for (MapTemplate template : templates) {
            if (template.getMap().equals(map)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @return true if a copy of the map is edited right now (or made for it): saving it would overwrite the map
     */
    static boolean isEdited(File mapFolder) {
        return templates.stream().anyMatch(template -> template.getSourceFile().equals(mapFolder));
    }

    public File getSourceFile() {
        return gameWorld.getSourceFile();
    }

    /**
     * @return true if the world can be loaded without waiting for the copy of the map
     */
    public boolean isCopied() {
        return copied || gameWorld.getWorld() != null;
    }

    /**
     * copies the map in the background (a big one takes seconds), then runs the action on the server thread - right
     * away if there is nothing to copy, not at all if the player has left the server or is in a game then
     */
    public void whenCopied(GamePlayer gamePlayer, Runnable action) {
        if (isCopied()) {
            action.run();
            return;
        }
        waiting++;
        CompletableFuture<Void> copy = gameWorld.prepare();
        if (!copy.isDone()) gamePlayer.sendMessage(LangText.WORLD_LOADING);
        copy.whenComplete((done, failure) -> FileJobs.onServerThread(() -> {
            waiting--;
            // a failed copy is reported when the world is loaded
            copied = true;
            try {
                if (!gamePlayer.getPlayer().isOnline()) return;
                if (gamePlayer.getGame() != null) {
                    gamePlayer.sendMessage(LangText.SETUP_LEAVE_GAME);
                    return;
                }
                action.run();
            } finally {
                if (waiting == 0 && getWorld() == null) close();
            }
        }));
    }

    public World getWorld() {
        return gameWorld.getWorld();
    }

    public GameMap getMap() {
        return map;
    }

    /**
     * loads the editable copy of the map (if it isn't loaded yet)
     *
     * @throws RuntimeException if the world couldn't be loaded (the template is removed then)
     */
    @NotNull
    public World load() {
        if (loading) {
            // loading a world handles waiting packets, which may try to load it again
            throw new IllegalStateException("The world is still loading");
        }
        if (this.gameWorld.getWorld() == null) {
            loading = true;
            try {
                this.gameWorld.loadWorld();
            } catch (RuntimeException ex) {
                templates.remove(this);
                throw ex;
            } finally {
                loading = false;
            }
        }
        return getWorld();
    }

    /**
     * the lobby spawn (if it is a lobby and the spawn is set), otherwise the spawn of the world
     */
    @NotNull
    public Location getSpawn() {
        World world = load();
        if (map instanceof LobbyMap lobbyMap && lobbyMap.getSpawnLocation() != null) {
            Location spawn = lobbyMap.getSpawnLocation();
            spawn.setWorld(world);
            return spawn;
        }
        return GameWorld.getSpawn(world);
    }

    /**
     * teleports the player into the editable copy of the map (once it has been copied)
     *
     * @param joined runs when the player is there
     */
    public void join(GamePlayer gamePlayer, Runnable joined) {
        whenCopied(gamePlayer, () -> {
            join(gamePlayer);
            joined.run();
        });
    }

    private void join(GamePlayer gamePlayer) {
        try {
            load();
        } catch (RuntimeException ex) {
            gamePlayer.sendMessage(LangText.WORLD_LOAD_FAILED, ex.getMessage());
            throw ex;
        }

        gamePlayer.getUserStorage().store();
        gamePlayer.getUserStorage().cleanPlayer();
        gamePlayer.getPlayer().setGameMode(GameMode.CREATIVE);
        gamePlayer.getPlayer().setAllowFlight(true);
        Scheduler.teleport(gamePlayer.getPlayer(), getSpawn());
    }

    public void quit(GamePlayer gamePlayer) {
        gamePlayer.getUserStorage().restore();
        World playersWorld = gamePlayer.getPlayer().getLocation().getWorld();
        if (playersWorld == null) return;
        if (WorldUtils.isGameWorld(playersWorld)) {
            Scheduler.teleport(gamePlayer.getPlayer(), Bukkit.getWorlds().getFirst().getSpawnLocation());
        }
    }

    /**
     * saves the world to the map and unloads it (nothing is saved if it isn't loaded yet)
     */
    public void close() {
        if (getWorld() == null) {
            gameWorld.discardCopy();
            templates.remove(this);
            return;
        }
        for (GamePlayer gamePlayer : getPlayers()) {
            quit(gamePlayer);
        }
        try {
            gameWorld.close(true);
        } catch (Exception exception) {
            Debug.warn("Couldn't close the template world", exception);
        }
        MapTemplate.getTemplates().remove(this);
        CatchTheBeacon.getInstance().getMapHandler().mapChanged(getSourceFile());
    }

    public Set<GamePlayer> getPlayers() {
        Set<GamePlayer> players = new HashSet<>();
        for (Player player : getWorld().getPlayers()) {
            GamePlayer gamePlayer = CatchTheBeacon.getInstance().getUser(player);
            players.add(gamePlayer);
        }
        return players;
    }

}
