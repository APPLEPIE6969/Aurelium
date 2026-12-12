package com.aureleconomy.utils;

import com.aureleconomy.AurelEconomy;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The player-facing texts live in their own file (F8).
 *
 * <p>messages.yml shipped with the plugin and was read by nothing, so an owner
 * who edited it saw no change. The file is now the source, the values an owner
 * had in config.yml are copied into it, and a key that is missing falls back
 * to the packaged default.
 */
class MessagesTest {

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private YamlConfiguration config;
    private File dataFolder;

    @BeforeEach
    void setUp() {
        dataFolder = tempDir.resolve("data").toFile();
        assertTrue(dataFolder.mkdirs());

        config = new YamlConfiguration();

        plugin = mock(AurelEconomy.class);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
    }

    @Test
    @DisplayName("the file is written on the first start and its texts are served")
    void theFileIsWrittenAndServed() {
        Messages messages = new Messages(plugin);
        messages.load();

        assertTrue(new File(dataFolder, "messages.yml").exists(),
                "messages.yml was not written to the plugin folder");
        assertTrue(messages.get("economy.balance").contains("%amount%"),
                "the balance message is not the one from the file: " + messages.get("economy.balance"));
    }

    @Test
    @DisplayName("an edited file is what the plugin reads")
    void anEditedFileIsUsed() throws Exception {
        Messages messages = new Messages(plugin);
        messages.load();

        YamlConfiguration edited = new YamlConfiguration();
        edited.set("economy.balance", "Your money: %amount%%symbol%");
        edited.save(new File(dataFolder, "messages.yml"));

        messages.load();

        assertEquals("Your money: %amount%%symbol%", messages.get("economy.balance"),
                "the edited file was not used");
    }

    @Test
    @DisplayName("a key the owner deleted falls back to the packaged default")
    void aMissingKeyFallsBack() throws Exception {
        Messages messages = new Messages(plugin);
        messages.load();

        YamlConfiguration edited = new YamlConfiguration();
        edited.set("economy.balance", "Your money: %amount%%symbol%");
        edited.save(new File(dataFolder, "messages.yml"));
        messages.load();

        assertEquals("Your money: %amount%%symbol%", messages.get("economy.balance"));
        assertTrue(messages.get("economy.paid").contains("%player%"),
                "a key that is not in the owner's file must fall back to the default");
    }

    @Test
    @DisplayName("the values the owner had in the config are copied into the file")
    void theOwnersConfigValuesAreMigrated() {
        config.set("economy.balance", "My own balance: %amount%");
        config.set("economy.admin-give", "My own give message");

        Messages messages = new Messages(plugin);
        messages.load();

        assertEquals("My own balance: %amount%", messages.get("economy.balance"),
                "the owner's own text was lost");
        assertEquals("My own give message", messages.get("economy.admin-give"),
                "the owner's own text was lost");
    }

    @Test
    @DisplayName("a file that is already there is not overwritten")
    void anExistingFileIsKept() throws Exception {
        Messages first = new Messages(plugin);
        first.load();
        YamlConfiguration edited = new YamlConfiguration();
        edited.set("economy.balance", "Your money: %amount%");
        edited.save(new File(dataFolder, "messages.yml"));

        Messages second = new Messages(plugin);
        second.load();

        assertEquals("Your money: %amount%", second.get("economy.balance"),
                "the owner's file was overwritten");
    }
}
