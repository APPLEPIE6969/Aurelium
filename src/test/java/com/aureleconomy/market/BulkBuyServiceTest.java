package com.aureleconomy.market;

import com.aureleconomy.AurelEconomy;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Who buys a stack with a plain tap (F2).
 *
 * <p>Shift-click buys 64 items, but the sneak tap is unreliable on a phone, so
 * the feature was Java-only in practice. The detection turns it on for Bedrock
 * players on a phone, and every player can override the answer for the
 * session.
 */
class BulkBuyServiceTest {

    private AurelEconomy plugin;
    private YamlConfiguration config;
    private ComponentLogger logger;
    private Player player;

    @BeforeEach
    void setUp() {
        config = new YamlConfiguration();
        config.set("bulk-buy.auto-detect-mobile", true);
        config.set("bulk-buy.mobile-device-os", List.of("GOOGLE", "IOS"));
        config.set("bulk-buy.default-amount", 64);

        logger = mock(ComponentLogger.class);
        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getComponentLogger()).thenReturn(logger);

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("phone-player");
        when(player.hasPermission(anyString())).thenReturn(true);
    }

    /** A service whose Floodgate lookup answers with one fixed device. */
    private BulkBuyService serviceWith(String deviceOs) {
        return new BulkBuyService(plugin, uuid -> deviceOs);
    }

    @Test
    @DisplayName("without Floodgate a plain tap buys one item")
    void noFloodgateMeansOneItem() {
        assertFalse(serviceWith(null).isBulkMode(player),
                "a server without Floodgate must behave exactly as it did before");
    }

    @Test
    @DisplayName("an Android or an iOS player buys a stack with a plain tap")
    void phonesAreDetected() {
        assertTrue(serviceWith("GOOGLE").isBulkMode(player), "Android is a phone");
        assertTrue(serviceWith("IOS").isBulkMode(player), "iOS is a phone");
    }

    @Test
    @DisplayName("a console or a desktop is not a phone")
    void otherDevicesAreNotPhones() {
        for (String deviceOs : List.of("XBOX", "PS4", "NX", "UWP", "WIN32", "LINUX", "OSX", "UNKNOWN")) {
            assertFalse(serviceWith(deviceOs).isBulkMode(player), deviceOs + " is not a phone");
        }
    }

    @Test
    @DisplayName("the owner can turn the detection off")
    void detectionCanBeTurnedOff() {
        config.set("bulk-buy.auto-detect-mobile", false);

        assertFalse(serviceWith("GOOGLE").isBulkMode(player),
                "the detection has to obey the config");
    }

    @Test
    @DisplayName("a player without the permission buys one item")
    void permissionIsRequired() {
        when(player.hasPermission(anyString())).thenReturn(false);

        assertFalse(serviceWith("GOOGLE").isBulkMode(player),
                "the permission has to be able to keep a player on single buys");
    }

    @Test
    @DisplayName("the player's own choice wins over the detection, both ways")
    void manualChoiceOverridesTheDetection() {
        BulkBuyService service = serviceWith("GOOGLE");
        assertTrue(service.isBulkMode(player), "the phone is detected first");

        assertFalse(service.toggle(player), "the first toggle turns bulk mode off");
        assertFalse(service.isBulkMode(player), "the player's choice beats the device");

        assertTrue(service.toggle(player), "the second toggle turns bulk mode back on");
        assertTrue(service.isBulkMode(player));
    }

    @Test
    @DisplayName("a desktop player can turn bulk mode on by hand")
    void manualChoiceWorksWithoutADetection() {
        BulkBuyService service = serviceWith("XBOX");
        assertFalse(service.isBulkMode(player), "a console is not a phone");

        assertTrue(service.toggle(player), "the player can still ask for a stack");
        assertTrue(service.isBulkMode(player));
    }

    @Test
    @DisplayName("the auto-enable is logged once per player")
    void autoEnableIsLoggedOnce() {
        BulkBuyService service = serviceWith("GOOGLE");

        service.isBulkMode(player);
        service.isBulkMode(player);
        service.isBulkMode(player);

        verify(logger, times(1)).info("[AurelEconomy] Auto-enabled bulk-buy for phone-player (GOOGLE)");
    }

    @Test
    @DisplayName("the amount comes from the config")
    void amountComesFromTheConfig() {
        assertEquals(64, serviceWith("GOOGLE").amount(), "the default is 64");

        config.set("bulk-buy.default-amount", 32);
        assertEquals(32, serviceWith("GOOGLE").amount());

        config.set("bulk-buy.default-amount", 0);
        assertEquals(64, serviceWith("GOOGLE").amount(),
                "an amount of zero would buy nothing, so the default stands");
    }

    @Test
    @DisplayName("the choice does not outlive the session")
    void theChoiceIsForTheSession() {
        BulkBuyService service = serviceWith("XBOX");
        service.toggle(player);
        assertTrue(service.isBulkMode(player));

        service.forget(player);

        assertFalse(service.isBulkMode(player), "the choice was for this session only");
    }
}
