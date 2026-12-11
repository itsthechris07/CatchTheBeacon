# Folia

CatchTheBeacon runs on [Folia](https://papermc.io/software/folia) too, with the same jar as on Paper. Folia can't load
or unload worlds while the server runs, so a Folia server hosts **one round per server start**.

## Setup

1. Set up the arena on a normal Paper server first (see [Arenas and maps](arenas.md)).
2. Copy `plugins/CatchTheBeacon` (`maps/`, `arenas.yml`, `config.yml`) to the Folia server.
3. Set the server up as a [game server](network.md#game-servers) in `config.yml`:

    ```yaml
    network:
      mode: game
      lobby-server: lobby
      arena: ""   # the arena of this server (empty: the first playable one)
    ```

4. Start the server. The first start only writes a data pack with the worlds of the game and shuts the server down
   once: **start it again**.

Without `network.mode: game` or without an arena, the plugin logs an error and no game can be played.

## How it works

- Before the worlds are loaded, the map of the arena and its lobby are copied into the save and declared by a data
  pack of the plugin (`datapacks/catchthebeacon`).
- After the round, players are sent to the lobby server and the server shuts down, so the next round starts with fresh
  copies of the maps. **Your start script or host has to restart the server** (a loop in the start script, or the
  restart option of your host).
- Use a [Velocity network](network.md) with a lobby server: players are sent back there after the round.

## Limits

- One arena per server, no setting up of arenas on Folia (use Paper for that).
- No scoreboard sidebar (Folia doesn't support scoreboards), a plugin like [TAB](integrations.md) can show one.
