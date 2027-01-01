package qouteall.dimlib.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

// Plain JSON persistence: one flag, read at startup and written when the
// player opts out of the experimental warning.
public class DimLibConfig {
    public static boolean suppressExperimentalWarning = false;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static void init() {
        Path file = getFile();
        if (!Files.exists(file)) {
            return;
        }
        try {
            JsonObject json = GSON.fromJson(Files.readString(file), JsonObject.class);
            if (json != null && json.has("suppressExperimentalWarning")) {
                suppressExperimentalWarning = json.get("suppressExperimentalWarning").getAsBoolean();
            }
        }
        catch (IOException | RuntimeException e) {
            // invalid config file, keep the default
        }
    }

    public static void write() {
        JsonObject json = new JsonObject();
        json.addProperty("suppressExperimentalWarning", suppressExperimentalWarning);
        try {
            Path file = getFile();
            Files.createDirectories(file.getParent());
            Files.writeString(file, GSON.toJson(json));
        }
        catch (IOException e) {
            // config will not persist, not worth crashing over
        }
    }

    private static Path getFile() {
        return FabricLoader.getInstance().getConfigDir().resolve("dimlib.json");
    }
}
