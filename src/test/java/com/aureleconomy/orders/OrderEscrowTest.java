package com.aureleconomy.orders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.when;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.MoneyInvariants;
import com.aureleconomy.market.MarketManager;
import com.aureleconomy.market.TradeVolumeTracker;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * C6's required test: a buy order is only created when its escrow was taken.
 *
 * <p>{@code createOrder} withdrew the escrow and the creation fee, ignored the
 * result, and inserted the order row whatever the database said. The debit is
 * the guarded one, so it is refused when the balance the cache promised is not
 * there: a spend that landed between the check and the write, a row that was
 * deleted, or a database fault. The order row was inserted anyway, and filling
 * that order paid the seller with a real credit and handed the buyer the
 * items, for a buyer who never paid. That is money printed from nothing.
 *
 * <p>The test drives the real {@link OrderManager} against a real SQLite
 * database and reaches the state the old code could not survive: the cache says
 * the player can pay and the row says otherwise.
 */
class OrderEscrowTest {

    private static final String CURRENCY = "Aurels";
    private static final Material MATERIAL = Material.DIAMOND;
    private static final int AMOUNT = 10;
    private static final BigDecimal UNIT_PRICE = new BigDecimal("2.50");

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private DatabaseManager manager;
    private EconomyManager economy;
    private OrderManager orders;
    private Connection observer;
    private MockedStatic<Bukkit> bukkit;
    private final List<Component> messages = new ArrayList<>();

    private UUID buyerId;
    private Player buyer;

    @BeforeEach
    void openMarket() throws Exception {
        File dataFolder = tempDir.resolve("data").toFile();
        assertTrue(dataFolder.mkdirs());

        YamlConfiguration config = new YamlConfiguration();
        config.set("database.type", "sqlite");
        config.set("database.file", "database.db");
        config.set("economy.default-currency", CURRENCY);
        config.set("economy.currencies." + CURRENCY + ".symbol", "A");
        config.set("economy.starting-balance", 0.0d);
        config.set("buy-orders.creation-fee-percent", 1.0d);
        config.set("buy-orders.max-active-orders-per-player", 10);

        Server server = mock(Server.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTaskAsynchronously(any(Plugin.class), any(Runnable.class));
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTask(any(Plugin.class), any(Runnable.class));
        when(server.getScheduler()).thenReturn(scheduler);

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.getServer()).thenReturn(server);
        when(plugin.isEnabled()).thenReturn(true);

        manager = new DatabaseManager(plugin);
        assertTrue(manager.initialize(), "initialize() must succeed on an empty data folder");
        when(plugin.getDatabaseManager()).thenReturn(manager);

        economy = new EconomyManager(plugin);
        when(plugin.getEconomyManager()).thenReturn(economy);
        when(plugin.getTradeVolumeTracker()).thenReturn(mock(TradeVolumeTracker.class));

        MarketManager market = mock(MarketManager.class);
        when(market.isBlacklisted(any(Material.class))).thenReturn(false);
        when(plugin.getMarketManager()).thenReturn(market);

        bukkit = mockStatic(Bukkit.class);
        when(Bukkit.isPrimaryThread()).thenReturn(true);
        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(call -> offlinePlayer(call.getArgument(0)));

        observer = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(dataFolder, "database.db").getAbsolutePath());

        buyerId = new UUID(0xb0e1L, 0x51L);
        buyer = mock(Player.class);
        when(buyer.getUniqueId()).thenReturn(buyerId);
        when(buyer.getName()).thenReturn("buyer");
        doAnswer(call -> {
            messages.add(call.getArgument(0));
            return null;
        }).when(buyer).sendMessage(any(Component.class));

        orders = new OrderManager(plugin);
    }

    @AfterEach
    void closeMarket() throws SQLException {
        if (bukkit != null) {
            bukkit.close();
        }
        if (observer != null) {
            observer.close();
        }
        if (manager != null) {
            manager.close();
        }
    }

    // -------------------- the required case --------------------

    @Test
    @DisplayName("An order whose escrow was refused creates no order and takes no money")
    void refusedEscrowCreatesNoOrder() throws Exception {
        // The divergence the old code could not survive: the cache says the
        // player can pay and the row says otherwise. The `has()` check reads the
        // cache, so it says yes; the guarded UPDATE matches no row.
        economy.setBalance(offlinePlayer(buyerId), new BigDecimal("1000.00"), CURRENCY);
        setBehindTheApi(buyerId, "0.00");

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        orders.createOrder(buyer, MATERIAL, AMOUNT, UNIT_PRICE, CURRENCY);

        assertEquals(0, orderCount(), "an order was created without its escrow");
        assertEquals(0, balanceOf(buyerId).compareTo(BigDecimal.ZERO),
                "the escrow was taken even though the database refused the debit");
        MoneyInvariants.assertMoneyUnchanged(observer, "an order whose escrow was refused", before);

        assertEquals("The order could not be placed: the payment was refused.", lastMessage());
        assertTrue(!told().contains("Paid a creation fee"),
                "the creation fee was announced for an order that was not placed: " + told());
    }

    // -------------------- the control --------------------

    @Test
    @DisplayName("An order that is paid for is created and holds its escrow")
    void paidOrderIsCreated() throws Exception {
        seedBalance(buyerId, new BigDecimal("500.00"));

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        orders.createOrder(buyer, MATERIAL, AMOUNT, UNIT_PRICE, CURRENCY);

        assertEquals(1, orderCount(), "the order was not created");
        // Twenty-five coins of escrow left the buyer and the order now holds
        // that money, so the total did not move. The one percent creation fee is
        // the only money that stayed gone: it is the server's revenue and
        // nothing pays it back.
        MoneyInvariants.assertMoneyBurnedBy(observer, "a buy order that was paid for", before,
                new BigDecimal("0.25"));
        assertEquals(0, balanceOf(buyerId).compareTo(new BigDecimal("474.75")),
                "the escrow and the creation fee did not leave the buyer");
        assertTrue(told().contains("Paid a creation fee of A0.25."),
                "the creation fee was not announced: " + told());
    }

    // -------------------- helpers --------------------

    private OfflinePlayer offlinePlayer(UUID id) {
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("player-" + id.toString().substring(0, 8));
        return player;
    }

    private void seedBalance(UUID account, BigDecimal amount) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "INSERT INTO player_balances (uuid, currency, balance) VALUES (?, ?, ?)")) {
            ps.setString(1, account.toString());
            ps.setString(2, CURRENCY);
            ps.setBigDecimal(3, amount);
            ps.executeUpdate();
        }
    }

    /** Sets the stored balance behind the API's back, leaving the cache stale. */
    private void setBehindTheApi(UUID account, String amount) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "UPDATE player_balances SET balance = ? WHERE uuid = ? AND currency = ?")) {
            ps.setBigDecimal(1, new BigDecimal(amount));
            ps.setString(2, account.toString());
            ps.setString(3, CURRENCY);
            ps.executeUpdate();
        }
    }

    private int orderCount() throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement("SELECT COUNT(*) FROM buy_orders");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private BigDecimal balanceOf(UUID account) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT balance FROM player_balances WHERE uuid = ? AND currency = ?")) {
            ps.setString(1, account.toString());
            ps.setString(2, CURRENCY);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal("balance") : BigDecimal.ZERO;
            }
        }
    }

    private String told() {
        return messages.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .collect(java.util.stream.Collectors.joining(" | "));
    }

    private String lastMessage() {
        assertTrue(!messages.isEmpty(), "the player was told nothing");
        return PlainTextComponentSerializer.plainText().serialize(messages.get(messages.size() - 1));
    }
}
