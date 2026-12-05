package com.christian34.catchthebeacon.files;

import java.io.File;

public class LobbyFile extends PluginFile {

    public LobbyFile() {
        super(new File(FileManager.getPluginFolder(), "lobby.yml"), null);
    }

}
