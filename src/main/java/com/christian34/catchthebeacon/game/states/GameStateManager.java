package com.christian34.catchthebeacon.game.states;

import com.christian34.catchthebeacon.lib.Scheduler;
import com.christian34.catchthebeacon.game.Game;
import org.bukkit.Bukkit;
import org.jetbrains.annotations.NotNull;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

public class GameStateManager {
    private final Game game;
    private final Map<GameState, State> states = new EnumMap<>(GameState.class);
    private State currentGameState;

    public GameStateManager(Game game) {
        this.game = game;
        for (State state : List.of(new PendingState(game), new LobbyState(game), new IngameState(game),
                new EndingState(game), new RestartState(game))) {
            states.put(state.getGameState(), state);
        }
        this.currentGameState = getGameState(GameState.PENDING);
    }

    public State getCurrentGameState() {
        return currentGameState;
    }

    public void setGameState(GameState newState) {
        // Folia: the game runs on the global thread (events of players come from the threads of their regions)
        if (Scheduler.FOLIA && !Bukkit.isGlobalTickThread()) {
            Scheduler.global(() -> setGameState(newState));
            return;
        }
        this.game.log("setting state to " + newState.name());
        if (currentGameState != null) {
            currentGameState.stop();
        }
        this.currentGameState = getGameState(newState);
        this.currentGameState.start();
    }

    /**
     * the game is stopped: the tasks of the current state (countdowns, ...) don't run any more
     */
    public void cancel() {
        if (currentGameState != null) currentGameState.cancel();
    }

    @NotNull
    private State getGameState(GameState gameState) {
        State state = states.get(gameState);
        if (state == null) throw new IllegalArgumentException("No state for " + gameState);
        return state;
    }

}
