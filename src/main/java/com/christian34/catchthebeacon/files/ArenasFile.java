package com.christian34.catchthebeacon.files;

import java.io.File;

public class ArenasFile extends PluginFile {

    protected ArenasFile() {
        super(new File(FileManager.getPluginFolder(), "arenas.yml"), "arenas");
    }

}
