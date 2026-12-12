package com.aureleconomy.market;

import com.aureleconomy.AurelEconomy;
import org.bukkit.entity.Player;

import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bulk buying for players who cannot shift-click (F2).
 *
 * <p>Shift-click buys 64 of an item at once, but on a phone the sneak tap is
 * unreliable, so the feature is effectively Java-only. This service decides
 * whether a player's plain tap buys one item or a stack:
 *
 * <ul>
 *   <li>An explicit session toggle wins. A player can turn bulk mode on or off
 *       for the session whatever the device is, and that choice beats the
 *       detection both ways.
 *   <li>Otherwise the device is detected, when the owner left the detection on.
 *       Bedrock players are recognised through Floodgate, and a phone (Android
 *       or iOS) turns bulk mode on by itself.
 *   <li>Everything else buys one item, exactly as before.
 * </ul>
 *
 * <p>The detection reads Floodgate through {@link FloodgateDevices}, which
 * reaches the API reflectively and answers null when Floodgate is not
 * installed. A server without Floodgate, Geyser or both behaves exactly as it
 * did before this existed.
 */
public class BulkBuyService {

    /** The permission that lets a player use bulk mode at all. */
    public static final String PERMISSION = "aureleconomy.bulkbuy";

    /** How many items a bulk purchase is. */
    public static final int DEFAULT_AMOUNT = 64;

    /**
     * The device a player is on, or null when it is not known.
     *
     * <p>This is the seam the tests drive: the production lookup talks to
     * Floodgate, and the test hands over a fixed answer.
     */
    public interface DeviceOsLookup {
        String deviceOsOf(UUID uuid);
    }

    private final AurelEconomy plugin;
    private final DeviceOsLookup lookup;
    /** The player's own choice for this session. Null means "no choice yet". */
    private final Map<UUID, Boolean> sessionChoice = new ConcurrentHashMap<>();
    /** Players the detection already switched on, so the log says it once. */
    private final Set<UUID> autoEnabled = ConcurrentHashMap.newKeySet();
    /** The device each player was seen on. Empty means "not a Bedrock player". */
    private final Map<UUID, String> deviceCache = new ConcurrentHashMap<>();

    public BulkBuyService(AurelEconomy plugin) {
        this(plugin, FloodgateDevices::deviceOsOf);
    }

    public BulkBuyService(AurelEconomy plugin, DeviceOsLookup lookup) {
        this.plugin = plugin;
        this.lookup = lookup;
    }

    /**
     * Whether this player's plain tap buys a stack.
     */
    public boolean isBulkMode(Player player) {
        if (player == null) {
            return false;
        }
        if (!player.hasPermission(PERMISSION)) {
            return false;
        }
        Boolean explicit = sessionChoice.get(player.getUniqueId());
        if (explicit != null) {
            return explicit;
        }
        return autoDetected(player);
    }

    /**
     * Turns bulk mode on or off for this session and answers the new state.
     *
     * <p>The choice is remembered for the session, so it survives opening and
     * closing the market but not a reconnect.
     */
    public boolean toggle(Player player) {
        boolean now = !isBulkMode(player);
        sessionChoice.put(player.getUniqueId(), now);
        return now;
    }

    /** Forgets a player's choice. Used when they leave. */
    public void forget(Player player) {
        if (player != null) {
            sessionChoice.remove(player.getUniqueId());
            autoEnabled.remove(player.getUniqueId());
            deviceCache.remove(player.getUniqueId());
        }
    }

    /**
     * Whether bulk mode is on because the device said so, rather than because
     * the player asked for it. The GUI shows this so a player can tell why.
     */
    public boolean isAutoDetected(Player player) {
        if (player == null) {
            return false;
        }
        if (sessionChoice.containsKey(player.getUniqueId())) {
            return false;
        }
        return isBulkMode(player) && detectedDeviceOs(player) != null;
    }

    /**
     * The device the player was detected on, or null. The GUI shows it so a
     * player can tell why bulk mode is on.
     */
    public String detectedDeviceOs(Player player) {
        if (player == null) {
            return null;
        }
        String deviceOs = deviceOs(player.getUniqueId());
        return deviceOs.isEmpty() ? null : deviceOs;
    }

    /** How many items a bulk purchase is. */
    public int amount() {
        int configured = plugin.getConfig().getInt("bulk-buy.default-amount", DEFAULT_AMOUNT);
        return configured > 0 ? configured : DEFAULT_AMOUNT;
    }

    private boolean autoDetected(Player player) {
        if (!autoDetectEnabled()) {
            return false;
        }
        String deviceOs = deviceOs(player.getUniqueId());
        if (deviceOs.isEmpty()) {
            return false;
        }
        if (!mobileDeviceOs().contains(deviceOs.trim().toUpperCase(Locale.ROOT))) {
            return false;
        }
        if (autoEnabled.add(player.getUniqueId())) {
            // One line per player, and the line the mobile end-to-end test
            // looks for.
            plugin.getComponentLogger().info("[AurelEconomy] Auto-enabled bulk-buy for "
                    + player.getName() + " (" + deviceOs + ")");
        }
        return true;
    }

    private boolean autoDetectEnabled() {
        return plugin.getConfig().getBoolean("bulk-buy.auto-detect-mobile", true);
    }

    /** The device system the player is on, or an empty string when unknown. */
    private String deviceOs(UUID uuid) {
        return deviceCache.computeIfAbsent(uuid, id -> {
            String os = lookup.deviceOsOf(id);
            return os == null ? "" : os;
        });
    }

    /** The device systems that count as a phone. */
    private Set<String> mobileDeviceOs() {
        Set<String> configured = new HashSet<>();
        for (String os : plugin.getConfig().getStringList("bulk-buy.mobile-device-os")) {
            if (os != null && !os.isBlank()) {
                configured.add(os.trim().toUpperCase(Locale.ROOT));
            }
        }
        return configured.isEmpty() ? Set.of("GOOGLE", "IOS") : configured;
    }
}
