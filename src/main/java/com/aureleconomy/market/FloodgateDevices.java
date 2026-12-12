package com.aureleconomy.market;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * The Bedrock device a player is on, read through Floodgate (F2).
 *
 * <p>Floodgate is optional. Everything here answers null when it is not
 * installed, when the player is not a Bedrock player, or when the API is not
 * shaped the way this expects, so a server without Geyser behaves exactly as
 * it did before.
 *
 * <p>The API is reached reflectively, like the other soft dependencies in this
 * plugin. Floodgate's API artifact lives in a snapshot repository, and a build
 * that has to fetch it from there to compile is a build that breaks when that
 * repository is unreachable. The reflection is confined to this one class.
 */
public final class FloodgateDevices {

    private static final String API_CLASS = "org.geysermc.floodgate.api.FloodgateApi";
    private static final String PLUGIN_NAME = "floodgate";

    private FloodgateDevices() {
    }

    /**
     * The device system the player is on, for example {@code GOOGLE} for
     * Android or {@code IOS}, or null when it is not known.
     */
    public static String deviceOsOf(UUID uuid) {
        if (uuid == null || !installed()) {
            return null;
        }
        try {
            Class<?> apiClass = Class.forName(API_CLASS);
            Object api = apiClass.getMethod("getInstance").invoke(null);
            if (api == null) {
                return null;
            }
            Method getPlayer = apiClass.getMethod("getPlayer", UUID.class);
            Object player = getPlayer.invoke(api, uuid);
            if (player == null) {
                return null;
            }
            Object deviceOs = player.getClass().getMethod("getDeviceOs").invoke(player);
            if (deviceOs == null) {
                return null;
            }
            // The enum's toString() is the friendly name ("Android"), so the
            // constant name is what the config list is written in.
            return deviceOs instanceof Enum<?> constant ? constant.name() : deviceOs.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            // A Floodgate that is not shaped the way this expects must not
            // break the market.
            return null;
        }
    }

    private static boolean installed() {
        try {
            Plugin floodgate = Bukkit.getPluginManager().getPlugin(PLUGIN_NAME);
            return floodgate != null && floodgate.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
