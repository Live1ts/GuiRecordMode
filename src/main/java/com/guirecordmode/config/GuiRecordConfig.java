package com.guirecordmode.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for GuiRecordMode, persisted as JSON at config/guirecordmode.json.
 */
public final class GuiRecordConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public boolean enabled = true;
    public String outputFolder = "GuiRecordMode";
    public int fps = 60;
    public int qualityCrf = 18;
    public String encoderPreference = "auto";
    public boolean recordCursor = true;
    public double cursorScale = 1.0;
    public boolean onlyInWorld = true;
    public boolean excludeChat = true;
    public boolean excludeLoadingScreens = true;
    public List<String> excludedScreenClasses = new ArrayList<>();
    public boolean autoDownloadFfmpeg = true;
    public String ffmpegPath = "";
    public int maxQueueFrames = 24;
    public int gpuBufferPoolSize = 4;
    public int idlePoolTimeoutSeconds = 30;

    public void normalize() {
        if (outputFolder == null || outputFolder.isBlank()) {
            outputFolder = "GuiRecordMode";
        }
        if (fps < 10) {
            fps = 10;
        } else if (fps > 240) {
            fps = 240;
        }
        if (qualityCrf < 10) {
            qualityCrf = 10;
        } else if (qualityCrf > 40) {
            qualityCrf = 40;
        }
        if (encoderPreference == null || encoderPreference.isBlank()) {
            encoderPreference = "auto";
        } else {
            encoderPreference = encoderPreference.trim().toLowerCase();
        }
        if (!Double.isFinite(cursorScale) || cursorScale < 0.25) {
            cursorScale = 0.25;
        } else if (cursorScale > 4.0) {
            cursorScale = 4.0;
        }
        if (excludedScreenClasses == null) {
            excludedScreenClasses = new ArrayList<>();
        }
        if (ffmpegPath == null) {
            ffmpegPath = "";
        }
        if (maxQueueFrames < 4) {
            maxQueueFrames = 4;
        } else if (maxQueueFrames > 64) {
            maxQueueFrames = 64;
        }
        if (gpuBufferPoolSize < 2) {
            gpuBufferPoolSize = 2;
        } else if (gpuBufferPoolSize > 8) {
            gpuBufferPoolSize = 8;
        }
        if (idlePoolTimeoutSeconds < 5) {
            idlePoolTimeoutSeconds = 5;
        } else if (idlePoolTimeoutSeconds > 600) {
            idlePoolTimeoutSeconds = 600;
        }
    }

    public Path resolveOutputDirectory(Path gameDirectory) {
        Path configured = Path.of(outputFolder);
        if (configured.isAbsolute()) {
            return configured;
        }
        return gameDirectory.resolve(configured);
    }

    public static GuiRecordConfig loadOrCreate(Path configFile) {
        GuiRecordConfig config = null;
        if (Files.isRegularFile(configFile)) {
            try (Reader reader = Files.newBufferedReader(configFile, StandardCharsets.UTF_8)) {
                config = GSON.fromJson(reader, GuiRecordConfig.class);
            } catch (Exception e) {
                LOGGER.warn("Failed to read GuiRecordMode config at {}, regenerating defaults", configFile, e);
            }
        }
        if (config == null) {
            config = new GuiRecordConfig();
        }
        config.normalize();
        save(configFile, config);
        return config;
    }

    public static void save(Path configFile, GuiRecordConfig config) {
        try {
            Path parent = configFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (Writer writer = Files.newBufferedWriter(configFile, StandardCharsets.UTF_8)) {
                GSON.toJson(config, writer);
            }
        } catch (IOException e) {
            LOGGER.warn("Failed to save GuiRecordMode config at {}", configFile, e);
        }
    }
}
