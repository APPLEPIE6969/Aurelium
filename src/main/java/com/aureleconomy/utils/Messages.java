package com.aureleconomy.utils;

import com.aureleconomy.AurelEconomy;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;

/**
 * The player-facing texts, in their own file (F8).
 *
 * <p>messages.yml used to ship with the plugin and be read by nothing, so an
 * owner who edited it saw no change at all. The file is now the source: it is
 * written to the plugin folder on the first start, the values an owner had in
 * config.yml are copied into it, and a key that is missing falls back to the
 * packaged default, so a half-edited file still works.
 */
public class Messages {

    /** The keys that used to live in config.yml and moved here (F8). */
    private static final List<String> MIGRATED_KEYS = List.of(
            "prefix",
            "economy.balance",
            "economy.balance-other",
            "economy.paid",
            "economy.received",
            "economy.admin-give",
            "economy.admin-take",
            "economy.admin-set");

    private final AurelEconomy plugin;
    private YamlConfiguration messages = new YamlConfiguration();
    private YamlConfiguration defaults = new YamlConfiguration();

    public Messages(AurelEconomy plugin) {
        this.plugin = plugin;
    }

    /** Loads the file. Safe to call again after a reload. */
    public void load() {
        defaults = packaged();
        File file = new File(plugin.getDataFolder(), "messages.yml");
        if (!file.exists()) {
            writePackaged(file);
            migrateFromConfig(file);
        }
        messages = YamlConfiguration.loadConfiguration(file);
    }

    /**
     * The text for a key, or the packaged default when the owner's file does
     * not have it.
     */
    public String get(String key) {
        String value = messages.getString(key);
        if (value == null) {
            value = defaults.getString(key);
        }
        return value == null ? key : value;
    }

    /** The owner's own file, for tests and for a reload. */
    public YamlConfiguration file() {
        return messages;
    }

    /**
     * Copies the values the owner had in config.yml into the new file, so a
     * server that had customised its messages keeps them.
     */
    private void migrateFromConfig(File file) {
        YamlConfiguration target = YamlConfiguration.loadConfiguration(file);
        boolean changed = false;
        for (String key : MIGRATED_KEYS) {
            String old = plugin.getConfig().getString(key);
            if (old != null) {
                target.set(key, old);
                changed = true;
            }
        }
        // The shipped config had the prefix under economy.prefix and nothing
        // read it. The code read a top-level "prefix", so that one wins.
        if (plugin.getConfig().getString("prefix") == null) {
            String oldPrefix = plugin.getConfig().getString("economy.prefix");
            if (oldPrefix != null) {
                target.set("prefix", oldPrefix);
                changed = true;
            }
        }
        if (changed) {
            try {
                target.save(file);
            } catch (IOException e) {
                plugin.getComponentLogger().error("Could not write the migrated messages.yml", e);
            }
        }
    }

    /** Writes the packaged file to the plugin folder. */
    private void writePackaged(File file) {
        try (InputStream stream = packagedStream()) {
            if (stream == null) {
                plugin.getComponentLogger().error("messages.yml is missing from the jar");
                return;
            }
            Files.copy(stream, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getComponentLogger().error("Could not write messages.yml", e);
        }
    }

    /** The packaged defaults, which are also the fallback for a missing key. */
    private YamlConfiguration packaged() {
        try (InputStream stream = packagedStream()) {
            if (stream == null) {
                return new YamlConfiguration();
            }
            return YamlConfiguration.loadConfiguration(
                    new java.io.InputStreamReader(stream, java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            plugin.getComponentLogger().error("Could not read the packaged messages.yml", e);
            return new YamlConfiguration();
        }
    }

    private InputStream packagedStream() {
        InputStream stream = Messages.class.getResourceAsStream("/messages.yml");
        return stream != null ? stream : plugin.getResource("messages.yml");
    }
}
