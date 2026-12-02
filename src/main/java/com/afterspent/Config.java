package com.afterspent;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Loads runtime configuration from a local .env file (or OS environment variables)
 * so database credentials are never hardcoded in source files.
 */
public final class Config {
    private final Map<String, String> values = new HashMap<>();

    private Config() {}

    public static Config load() {
        Config cfg = new Config();
        Path envPath = Path.of(".env");
        if (Files.exists(envPath)) {
            try {
                List<String> lines = Files.readAllLines(envPath);
                for (String raw : lines) {
                    String line = raw.trim();
                    if (line.isEmpty() || line.startsWith("#")) continue;
                    int eq = line.indexOf('=');
                    if (eq > 0) {
                        String key = line.substring(0, eq).trim();
                        String val = line.substring(eq + 1).trim();
                        if ((val.startsWith("\"") && val.endsWith("\"")) ||
                            (val.startsWith("'") && val.endsWith("'"))) {
                            val = val.substring(1, val.length() - 1);
                        }
                        cfg.values.put(key, val);
                    }
                }
            } catch (IOException e) {
                throw new RuntimeException("Failed to read .env file: " + e.getMessage(), e);
            }
        }
        return cfg;
    }

    public String getRequired(String key) {
        String envVal = System.getenv(key);
        if (envVal != null && !envVal.isBlank()) return envVal.trim();
        String fileVal = values.get(key);
        if (fileVal != null && !fileVal.isBlank()) return fileVal;
        throw new IllegalStateException(
            "Missing required configuration key: " + key + ". Copy .env.example to .env and configure it."
        );
    }

    public String getOrDefault(String key, String defaultValue) {
        String envVal = System.getenv(key);
        if (envVal != null && !envVal.isBlank()) return envVal.trim();
        String fileVal = values.get(key);
        if (fileVal != null && !fileVal.isBlank()) return fileVal;
        return defaultValue;
    }

    public int getIntOrDefault(String key, int defaultValue) {
        String val = getOrDefault(key, String.valueOf(defaultValue));
        return Integer.parseInt(val);
    }
}
