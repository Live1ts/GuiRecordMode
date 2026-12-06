package com.guirecordmode.screen;

import com.guirecordmode.config.GuiRecordConfig;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.GenericWaitingScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractCommandBlockEditScreen;
import net.minecraft.client.gui.screens.inventory.AbstractFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen;
import net.minecraft.client.gui.screens.inventory.AbstractSignEditScreen;
import net.minecraft.client.gui.screens.inventory.AnvilScreen;
import net.minecraft.client.gui.screens.inventory.BeaconScreen;
import net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.client.gui.screens.inventory.BrewingStandScreen;
import net.minecraft.client.gui.screens.inventory.CartographyTableScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.CrafterScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.DispenserScreen;
import net.minecraft.client.gui.screens.inventory.EnchantmentScreen;
import net.minecraft.client.gui.screens.inventory.GrindstoneScreen;
import net.minecraft.client.gui.screens.inventory.HopperScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.LecternScreen;
import net.minecraft.client.gui.screens.inventory.LoomScreen;
import net.minecraft.client.gui.screens.inventory.MerchantScreen;
import net.minecraft.client.gui.screens.inventory.ShulkerBoxScreen;
import net.minecraft.client.gui.screens.inventory.SmithingScreen;
import net.minecraft.client.gui.screens.inventory.SmokerScreen;
import net.minecraft.client.gui.screens.inventory.StonecutterScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;

/**
 * Determines whether an opened Minecraft Screen should trigger GUI recording
 * and produces clean, production-safe filename tags for recorded MP4 clips.
 */
public final class ScreenFilter {
    private ScreenFilter() {
    }

    /**
     * Returns true if the given screen should be actively recorded.
     * Any screen (vanilla or modded) is recorded except chat screens (ChatScreen and subclasses
     * such as InBedChatScreen), optional system loading screens, and user-configured exclusions.
     */
    public static boolean shouldRecord(Screen screen, boolean inWorld, GuiRecordConfig config) {
        if (screen == null) {
            return false;
        }
        return shouldRecordClass(screen.getClass(), inWorld, config);
    }

    public static boolean shouldRecordClass(Class<?> screenClass, boolean inWorld, GuiRecordConfig config) {
        if (config == null || !config.enabled || screenClass == null) {
            return false;
        }
        if (config.onlyInWorld && !inWorld) {
            return false;
        }
        if (config.excludeChat && ChatScreen.class.isAssignableFrom(screenClass)) {
            return false;
        }
        if (config.excludeLoadingScreens && isSystemTransitionScreenClass(screenClass)) {
            return false;
        }
        return !isExplicitlyExcluded(screenClass, config);
    }

    public static boolean isSystemTransitionScreenClass(Class<?> screenClass) {
        return LevelLoadingScreen.class.isAssignableFrom(screenClass)
                || ProgressScreen.class.isAssignableFrom(screenClass)
                || GenericMessageScreen.class.isAssignableFrom(screenClass)
                || GenericWaitingScreen.class.isAssignableFrom(screenClass)
                || ConnectScreen.class.isAssignableFrom(screenClass)
                || DisconnectedScreen.class.isAssignableFrom(screenClass);
    }

    public static boolean isExplicitlyExcluded(Class<?> screenClass, GuiRecordConfig config) {
        if (screenClass == null || config == null || config.excludedScreenClasses == null || config.excludedScreenClasses.isEmpty()) {
            return false;
        }
        String fullName = screenClass.getName();
        String simpleName = screenClass.getSimpleName();
        for (String entry : config.excludedScreenClasses) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String trimmed = entry.trim();
            if (fullName.equalsIgnoreCase(trimmed)
                    || simpleName.equalsIgnoreCase(trimmed)
                    || fullName.endsWith("." + trimmed)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Produces a safe, readable ASCII tag for the output MP4 filename.
     * Uses explicit class checks for vanilla screens so production intermediary-obfuscated
     * JARs never produce cryptic "class_490" filenames, while preserving readable class names
     * for all third-party mod screens.
     */
    public static String buildScreenFileTag(Screen screen) {
        if (screen == null) {
            return "GUI";
        }
        String byClass = buildScreenFileTagForClass(screen.getClass());
        if (byClass != null) {
            return byClass;
        }
        if (screen.getTitle() != null) {
            String fromTitle = sanitizeClassName(screen.getTitle().getString());
            if (!fromTitle.equals("GUI")) {
                return fromTitle;
            }
        }
        return "GUI";
    }

    public static String buildScreenFileTagForClass(Class<?> screenClass) {
        if (screenClass == null) {
            return "GUI";
        }
        if (InventoryScreen.class.isAssignableFrom(screenClass)) return "Inventory";
        if (CreativeModeInventoryScreen.class.isAssignableFrom(screenClass)) return "CreativeInventory";
        if (CraftingScreen.class.isAssignableFrom(screenClass)) return "CraftingTable";
        if (CrafterScreen.class.isAssignableFrom(screenClass)) return "Crafter";
        if (BlastFurnaceScreen.class.isAssignableFrom(screenClass)) return "BlastFurnace";
        if (SmokerScreen.class.isAssignableFrom(screenClass)) return "Smoker";
        if (AbstractFurnaceScreen.class.isAssignableFrom(screenClass)) return "Furnace";
        if (ContainerScreen.class.isAssignableFrom(screenClass)) return "Container";
        if (ShulkerBoxScreen.class.isAssignableFrom(screenClass)) return "ShulkerBox";
        if (AnvilScreen.class.isAssignableFrom(screenClass)) return "Anvil";
        if (EnchantmentScreen.class.isAssignableFrom(screenClass)) return "EnchantingTable";
        if (BrewingStandScreen.class.isAssignableFrom(screenClass)) return "BrewingStand";
        if (SmithingScreen.class.isAssignableFrom(screenClass)) return "SmithingTable";
        if (StonecutterScreen.class.isAssignableFrom(screenClass)) return "Stonecutter";
        if (GrindstoneScreen.class.isAssignableFrom(screenClass)) return "Grindstone";
        if (LoomScreen.class.isAssignableFrom(screenClass)) return "Loom";
        if (CartographyTableScreen.class.isAssignableFrom(screenClass)) return "CartographyTable";
        if (BeaconScreen.class.isAssignableFrom(screenClass)) return "Beacon";
        if (HopperScreen.class.isAssignableFrom(screenClass)) return "Hopper";
        if (DispenserScreen.class.isAssignableFrom(screenClass)) return "Dispenser";
        if (MerchantScreen.class.isAssignableFrom(screenClass)) return "VillagerTrade";
        if (AbstractMountInventoryScreen.class.isAssignableFrom(screenClass)) return "MountInventory";
        if (BookEditScreen.class.isAssignableFrom(screenClass) || BookViewScreen.class.isAssignableFrom(screenClass)) return "Book";
        if (LecternScreen.class.isAssignableFrom(screenClass)) return "Lectern";
        if (AbstractSignEditScreen.class.isAssignableFrom(screenClass)) return "Sign";
        if (AbstractCommandBlockEditScreen.class.isAssignableFrom(screenClass)) return "CommandBlock";
        if (PauseScreen.class.isAssignableFrom(screenClass)) return "PauseMenu";
        if (OptionsScreen.class.isAssignableFrom(screenClass) || OptionsSubScreen.class.isAssignableFrom(screenClass)) return "Options";
        if (DeathScreen.class.isAssignableFrom(screenClass)) return "Death";

        String simple = screenClass.getSimpleName();
        if (simple.isEmpty() || simple.startsWith("class_")) {
            return null;
        }
        return sanitizeClassName(simple);
    }

    public static String sanitizeClassName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            return "GUI";
        }
        String cleaned = rawName.trim();
        if (cleaned.endsWith("Screen") && cleaned.length() > "Screen".length()) {
            cleaned = cleaned.substring(0, cleaned.length() - "Screen".length());
        }
        StringBuilder sb = new StringBuilder(cleaned.length());
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                sb.append(c);
            } else if (c == ' ') {
                sb.append('_');
            }
        }
        String result = sb.toString();
        if (result.isEmpty()) {
            return "GUI";
        }
        if (result.length() > 32) {
            result = result.substring(0, 32);
        }
        return result;
    }
}
