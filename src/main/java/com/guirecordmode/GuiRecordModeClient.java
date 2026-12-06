package com.guirecordmode;

import com.guirecordmode.recording.GuiRecordManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;

/**
 * Fabric client entrypoint for GuiRecordMode.
 * Completely standalone: requires only Fabric Loader and Minecraft 1.21.11.
 */
public final class GuiRecordModeClient implements ClientModInitializer {
    public static final String MOD_ID = "guirecordmode";
    public static final Logger LOGGER = LoggerFactory.getLogger("GuiRecordMode");

    @Override
    public void onInitializeClient() {
        FabricLoader loader = FabricLoader.getInstance();
        Path gameDir = loader.getGameDir();
        Path configDir = loader.getConfigDir();

        GuiRecordManager manager = GuiRecordManager.getInstance();
        manager.initialize(gameDir, configDir);

        Runtime.getRuntime().addShutdownHook(new Thread(manager::onShutdown, "GuiRecordMode-Shutdown"));
        LOGGER.info("[GuiRecordMode] Initialized standalone GUI recorder for Minecraft 1.21.11");
    }
}
