package com.aureleconomy.orders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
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
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.auction.AuctionManager;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.economy.MoneyInvariants;
import com.aureleconomy.market.MarketManager;
import com.aureleconomy.market.TradeVolumeTracker;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * H12's required test: the buy-order refunds and the seller payout report a
 * refused write as a failure.
 *
 * <p>Three credits ignored their result. The refund after a failed order
 * insert told the player "Your money has been refunded" when the refund did
 * not land. The cancellation refund told the buyer the order was cancelled and
 * refunded when the refund did not land. The seller payout on a fill told the
 * seller the sale happened when the payout was refused, after the seller had
 * already handed the items over.
 *
 * <p>Each case below refuses the credit and asserts what the old code did not
 * do: the money stays where it was, the player is told the truth, and the
 * amount is logged so an operator can return it by hand.
 */
class OrderMoneyResultTest {

    private static final String CURRENCY = "Aurels";
    private static final Material MATERIAL = Material.DIAMOND;
    private static final int REQUESTED = 20;
    private static final int STORAGE = 36;
    private static final BigDecimal UNIT_PRICE = new BigDecimal("2.50");

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private DatabaseManager manager;
    private EconomyManager economy;
    private OrderManager orders;
    private Connection observer;
    private MockedStatic<Bukkit> bukkit;
    private MockedConstruction<ItemStack> constructedItems;
    private ComponentLogger logger;
    private final List<Component> messages = new ArrayList<>();

    private UUID buyerId;
    private UUID sellerId;
    private Player buyer;
    private Player seller;
    private ItemStack[] contents;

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
        config.set("buy-orders.sales-tax-percent", 0.0d);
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
        logger = mock(ComponentLogger.class);
        when(plugin.getComponentLogger()).thenReturn(logger);
        when(plugin.getServer()).thenReturn(server);
        when(plugin.isEnabled()).thenReturn(true);

        manager = new DatabaseManager(plugin);
        assertTrue(manager.initialize(), "initialize() must succeed on an empty data folder");
        when(plugin.getDatabaseManager()).thenReturn(manager);

        economy = spy(new EconomyManager(plugin));
        when(plugin.getEconomyManager()).thenReturn(economy);
        when(plugin.getTradeVolumeTracker()).thenReturn(mock(TradeVolumeTracker.class));
        when(plugin.getAuctionManager()).thenReturn(mock(AuctionManager.class));

        MarketManager market = mock(MarketManager.class);
        when(market.isBlacklisted(any(Material.class))).thenReturn(false);
        when(plugin.getMarketManager()).thenReturn(market);

        bukkit = mockStatic(Bukkit.class);
        when(Bukkit.isPrimaryThread()).thenReturn(true);
        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(call -> offlinePlayer(call.getArgument(0)));

        // The fill constructs the stack it hands to the collection bin, and there
        // is no registry in a unit test.
        constructedItems = mockConstruction(ItemStack.class);

        observer = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(dataFolder, "database.db").getAbsolutePath());

        buyerId = new UUID(0xb0e1L, 0x61L);
        sellerId = new UUID(0x5e11e2L, 0x62L);

        contents = new ItemStack[41];
        buyer = mock(Player.class);
        when(buyer.getUniqueId()).thenReturn(buyerId);
        when(buyer.getName()).thenReturn("buyer");
        capture(buyer);
        seller = mock(Player.class);
        when(seller.getUniqueId()).thenReturn(sellerId);
        when(seller.getName()).thenReturn("seller");
        // The inventory is built before it is handed over: creating a mock
        // inside a stubbing confuses Mockito.
        PlayerInventory inventory = fakeInventory();
        when(seller.getInventory()).thenReturn(inventory);
        capture(seller);

        seedBalance(buyerId, new BigDecimal("500.00"));

        orders = new OrderManager(plugin);
        orders.loadOrders();
    }

    @AfterEach
    void closeMarket() throws SQLException {
        if (constructedItems != null) {
            constructedItems.close();
        }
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

    // -------------------- the required cases --------------------

    @Test
    @DisplayName("A refund that was refused after a failed insert is reported as not refunded")
    void refusedRefundAfterAFailedInsertIsReported() throws Exception {
        // The insert is refused by the database, the way a broken table or a
        // locked row refuses it.
        blockInsertsFor(buyerId);
        refuseCredits();

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        orders.createOrder(buyer, MATERIAL, 10, UNIT_PRICE, CURRENCY);

        // The escrow and the creation fee left the buyer, the insert failed and
        // the refund was refused as well, so the money is held with no order.
        // The old code told the player it had been refunded.
        assertEquals(0, orderCount(), "the order was created even though the insert failed");
        assertEquals(0, balanceOf(buyerId).compareTo(new BigDecimal("474.75")),
                "the refused refund credited the buyer anyway");
        MoneyInvariants.assertMoneyBurnedBy(observer, "an order insert that failed and a refund that was refused",
                before, new BigDecimal("25.25"));
        assertTrue(told().contains("your money could not be refunded automatically"),
                "the player was not told the refund failed: " + told());
        assertTrue(!told().contains("Your money has been refunded"),
                "the player was told the money came back: " + told());
        verify(logger).error(contains("The buy order insert failed and the refund of"));
    }

    @Test
    @DisplayName("A cancellation refund that was refused is reported as not refunded")
    void refusedCancellationRefundIsReported() throws Exception {
        int orderId = seedOrder();
        orders.loadOrders();
        refuseCredits();

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        orders.cancelOrder(buyer, orderId);

        assertEquals(0, balanceOf(buyerId).compareTo(new BigDecimal("500.00")),
                "the refused refund credited the buyer anyway");
        MoneyInvariants.assertMoneyBurnedBy(observer, "a cancellation whose refund was refused", before,
                new BigDecimal("50.00"));
        assertTrue(told().contains("the refund could not be credited"),
                "the buyer was not told the refund failed: " + told());
        assertTrue(!told().contains("Order cancelled. Refunded"),
                "the buyer was told the money came back: " + told());
        verify(logger).error(contains("the refund of"));
    }

    @Test
    @DisplayName("A seller payout that was refused is reported as unpaid")
    void refusedSellerPayoutIsReported() throws Exception {
        int orderId = seedOrder();
        orders.loadOrders();
        contents[0] = stack(MATERIAL, 10);
        refuseCredits();

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        orders.fillOrder(seller, orderId, 10);

        assertEquals(0, balanceOf(sellerId).compareTo(BigDecimal.ZERO),
                "the refused payout credited the seller anyway");
        MoneyInvariants.assertMoneyBurnedBy(observer, "a fill whose payout was refused", before,
                new BigDecimal("25.00"));
        assertTrue(told().contains("the payment could not be credited"),
                "the seller was not told the payout failed: " + told());
        assertTrue(!told().contains("You sold 10x items"),
                "the seller was told the sale was paid: " + told());
        verify(logger).error(contains("The payout of"));
    }

    // -------------------- helpers --------------------

    /** Every credit the plugin makes is refused, which is the fault to survive. */
    private void refuseCredits() {
        doReturn(false).when(economy).deposit(any(OfflinePlayer.class), any(BigDecimal.class), anyString(),
                any(LedgerReason.class), any(), any());
    }

    private void capture(Player player) {
        doAnswer(call -> {
            messages.add(call.getArgument(0));
            return null;
        }).when(player).sendMessage(any(Component.class));
    }

    /** A trigger that refuses every insert for one buyer, the way a fault would. */
    private void blockInsertsFor(UUID account) throws SQLException {
        try (java.sql.Statement stmt = observer.createStatement()) {
            stmt.execute("CREATE TRIGGER block_orders BEFORE INSERT ON buy_orders WHEN NEW.buyer_uuid = '"
                    + account + "' BEGIN SELECT RAISE(ABORT, 'the insert was refused'); END");
        }
    }

    private PlayerInventory fakeInventory() {
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(inventory.getSize()).thenReturn(STORAGE);
        when(inventory.getContents()).thenReturn(contents);
        when(inventory.getItem(anyInt())).thenAnswer(call -> contents[call.getArgument(0)]);
        doAnswer(call -> {
            contents[call.getArgument(0)] = call.getArgument(1);
            return null;
        }).when(inventory).setItem(anyInt(), any());
        return inventory;
    }

    private ItemStack stack(Material material, int amount) {
        ItemStack item = mock(ItemStack.class);
        AtomicInteger held = new AtomicInteger(amount);
        when(item.getType()).thenReturn(material);
        when(item.getAmount()).thenAnswer(call -> held.get());
        doAnswer(call -> {
            held.set(call.getArgument(0));
            return null;
        }).when(item).setAmount(anyInt());
        return item;
    }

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

    private int seedOrder() throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "INSERT INTO buy_orders (buyer_uuid, material, amount_requested, amount_filled, price_per_piece, currency, status) "
                        + "VALUES (?, ?, ?, 0, ?, ?, 'ACTIVE')",
                PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, buyerId.toString());
            ps.setString(2, MATERIAL.name());
            ps.setInt(3, REQUESTED);
            ps.setBigDecimal(4, UNIT_PRICE);
            ps.setString(5, CURRENCY);
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertTrue(keys.next(), "the seeded order has no id");
                return keys.getInt(1);
            }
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
                .collect(Collectors.joining(" | "));
    }
}
