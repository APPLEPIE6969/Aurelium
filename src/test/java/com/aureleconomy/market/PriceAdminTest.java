package com.aureleconomy.market;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.economy.EconomyManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

/**
 * The price safety net for an admin (F6).
 *
 * <p>Dynamic prices only move one way on their own: the recovery job pulls
 * them toward the base a little every few minutes, and the value they had is
 * lost. If a bug or an exploit session sends a price to the moon, the only
 * recovery today is stopping the server and editing the config by hand.
 */
class PriceAdminTest {

    private static final String CURRENCY = "Aurels";
    private static final String KEY = "DIAMOND";

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private MarketManager market;
    private YamlConfiguration config;
    private org.mockito.MockedStatic<Bukkit> bukkit;

    @BeforeEach
    void setUp() {
        config = new YamlConfiguration();
        config.set("economy.default-currency", CURRENCY);
        config.set("economy.currencies." + CURRENCY + ".symbol", "A");
        config.set("market.dynamic-pricing", true);
        config.set("market.price-increase-per-buy", 0.05);
        config.set("market.price-recovery.enabled", false);
        config.set("market.default-sell-ratio", 0.5);

        File dataFolder = tempDir.resolve("data").toFile();
        assertTrue(dataFolder.mkdirs());

        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTaskTimer(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(call -> mock(BukkitTask.class));
        Server server = mock(Server.class);
        when(server.getScheduler()).thenReturn(scheduler);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);

        EconomyManager economy = mock(EconomyManager.class);
        when(economy.getDefaultCurrency()).thenReturn(CURRENCY);
        when(economy.getFormattedWithSymbol(any(BigDecimal.class), any(String.class))).thenReturn("A1.00");

        TradeVolumeTracker tracker = mock(TradeVolumeTracker.class);

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getEconomyManager()).thenReturn(economy);
        when(plugin.getTradeVolumeTracker()).thenReturn(tracker);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));

        market = new MarketManager(plugin);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() {
        if (bukkit != null) {
            bukkit.close();
        }
    }

    @Test
    @DisplayName("the reset puts the base price back after the price ran away")
    void resetRestoresTheBasePrice() {
        BigDecimal base = market.getEntryCache().get(KEY).price;

        market.onTransaction(KEY, true, 10);
        BigDecimal runaway = market.getBuyPrice(KEY);
        assertTrue(runaway.compareTo(base) > 0, "the price did not run away, so the test proves nothing");

        int reset = market.resetPrices("*");

        assertTrue(reset > 0, "nothing was reset");
        assertEquals(0, base.compareTo(market.getBuyPrice(KEY)),
                "the price is not back at the base price");
        assertEquals(base.doubleValue(),
                config.getDouble("market-items." + KEY + ".buy"), 0.001,
                "the config was not reset either");
    }

    @Test
    @DisplayName("the reset of one entry leaves the others alone")
    void resetOfOneEntryLeavesTheOthers() {
        BigDecimal otherBefore = market.getBuyPrice("COAL");
        market.onTransaction("COAL", true, 10);
        BigDecimal coalRunaway = market.getBuyPrice("COAL");

        int reset = market.resetPrices(KEY);

        assertEquals(1, reset, "only the named entry may be reset");
        assertEquals(coalRunaway.doubleValue(), market.getBuyPrice("COAL").doubleValue(), 0.001,
                "another entry's price was reset too");
        assertTrue(otherBefore.compareTo(BigDecimal.ZERO) > 0);
    }

    @Test
    @DisplayName("a snapshot can be restored after the prices moved")
    void snapshotRestoresThePrices() {
        market.onTransaction(KEY, true, 10);
        BigDecimal saved = market.getBuyPrice(KEY);

        assertTrue(market.savePriceSnapshot(), "the snapshot was not written");
        assertTrue(new File(plugin.getDataFolder(), MarketManager.PRICE_SNAPSHOT_FILE).exists(),
                "the snapshot file is not there");

        market.resetPrices("*");
        assertTrue(saved.compareTo(market.getBuyPrice(KEY)) != 0,
                "the reset did not move the price, so the restore proves nothing");

        int restored = market.restorePriceSnapshot();

        assertTrue(restored > 0, "nothing was restored");
        assertEquals(0, saved.compareTo(market.getBuyPrice(KEY)),
                "the price is not the one the snapshot had");
        assertEquals(saved.doubleValue(),
                config.getDouble("market-items." + KEY + ".buy"), 0.001,
                "the config was not restored either");
    }

    @Test
    @DisplayName("there is nothing to restore when no snapshot was taken")
    void restoreWithoutASnapshotSaysSo() {
        assertEquals(-1, market.restorePriceSnapshot(),
                "restoring without a snapshot has to say so rather than reset everything");
    }

    @Test
    @DisplayName("the command resets the prices and says what it did")
    void theCommandResetsThePrices() {
        BigDecimal base = market.getEntryCache().get(KEY).price;
        market.onTransaction(KEY, true, 10);
        when(plugin.getMarketManager()).thenReturn(market);

        Player admin = mock(Player.class);
        when(admin.hasPermission("aureleconomy.admin")).thenReturn(true);
        com.aureleconomy.commands.EconomyCommand command =
                new com.aureleconomy.commands.EconomyCommand(plugin);

        command.onCommand(admin, mock(org.bukkit.command.Command.class), "eco",
                new String[] {"pricereset", KEY});

        assertEquals(0, base.compareTo(market.getBuyPrice(KEY)),
                "the command did not put the base price back");
    }
}
