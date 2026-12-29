package dev.unidroid.controls;

import android.os.Environment;
import java.io.File;

public final class ControlFiles {
    private ControlFiles() { }
    public static File forGame(String gameId) {
        if (gameId == null || !gameId.matches("[a-zA-Z0-9_-]{1,80}")) throw new IllegalArgumentException("Invalid game id for controls");
        return new File(Environment.getExternalStorageDirectory(), "Unidroid/native/" + gameId + "/controls.json");
    }
}
