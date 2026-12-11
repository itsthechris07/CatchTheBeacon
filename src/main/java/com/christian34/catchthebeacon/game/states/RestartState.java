package com.christian34.catchthebeacon.game.states;

import com.christian34.catchthebeacon.CatchTheBeacon;
import com.christian34.catchthebeacon.game.Game;
import com.christian34.catchthebeacon.game.GameManager;
import com.christian34.catchthebeacon.lib.Scheduler;
import org.bukkit.Bukkit;


public class RestartState implements State {
    /**
     * Folia: the time players have to get to the lobby server before the server shuts down
     */
    private static final long SHUTDOWN_DELAY_TICKS = 100;
    private final Game game;

    public RestartState(Game game) {
        this.game = game;
    }

    @Override
    public void start() {

        stop();
    }

    @Override
    public void stop() {
        this.game.log("Game has been stopped!");
        GameManager gameManager = CatchTheBeacon.getInstance().getGameManager();
        if (Scheduler.FOLIA) {
            // Folia can't load the copies of the maps for the next round: the server is restarted (FoliaWorlds),
            // a few seconds later so the players are on the lobby server by then
            gameManager.getGames().remove(game);
            game.log("Shutting down the server for the next round (Folia)");
            Scheduler.globalLater(Bukkit::shutdown, SHUTDOWN_DELAY_TICKS);
            return;
        }
        // the next round of the arena (join signs and [Play again] need it)
        gameManager.getGames().remove(game);
        gameManager.createGame(game.getArena());
    }

    @Override
    public GameState getGameState() {
        return GameState.RESTART;
    }

}
