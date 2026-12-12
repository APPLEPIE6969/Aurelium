package com.aureleconomy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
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
import org.mockito.MockedStatic;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.MoneyInvariants;
import com.aureleconomy.utils.InventoryUtils;

import net.kyori.adventure.text.logger.slf4j.ComponentLogger;

/**
 * H2's required tests: the unit purchase hands the item over on the main
 * thread, and a purchase the database refuses gives nothing and takes no money.
 *
 * <p>The bug: {@code purchaseUnits} ran its whole body on an async task. It
 * called {@code addItem} on the buyer's inventory from that thread, which
 * Bukkit does not allow, and it withdrew the money before the listing's row
 * said the stock was gone. A database failure in between left the money taken,
 * the item delivered and the stock still on sale, so the same items could be
 * sold again after a restart.
 *
 * <p>What each test pins down:
 *
 * <ul>
 *   <li>{@link #theItemIsHandedOverOnTheMainThread()}: nothing touches the
 *       inventory until the scheduled main-thread task runs, and the handover
 *       itself happens while the thread is the main thread.
 *   <li>{@link #theRowIsTheAuthorityBeforeTheHandover()}: the listing's row
 *       already shows the reduced stock before the item is handed over.
 *   <li>{@link #aDatabaseFailureGivesNothingAndTakesNoMoney()}: a purchase
 *       whose write fails changes nothing: no item, no money, no handover.
 *   <li>{@link #aPurchaseInterruptedBeforeTheHandoverIsRecoveredAtStartup()}:
 *       a purchase that was paid for but never handed over is finished at the
 *       next start, and the marker says so afterwards.
 * </ul>
 *
 * <p>The money is measured in the database, where the plugin keeps it, and the
 * rule 2 invariant is asserted for every path that moves it.
 */
class AuctionPurchaseHandoverTest {

    private static final String CURRENCY = "Aurels";
    private static final BigDecimal START = new BigDecimal("500.00");
    private static final BigDecimal UNIT_PRICE = new BigDecimal("100.00");
    private static final BigDecimal TAX_PERCENT = new BigDecimal("5.0");
    private static final int LISTING_AMOUNT = 5;

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private DatabaseManager manager;
    private EconomyManager economy;
    private AuctionManager auctions;
    private Connection observer;
    private MockedStatic<Bukkit> bukkit;
    private MockedStatic<InventoryUtils> inventoryUtils;

    /** The tasks the scheduler was asked to run on the main thread. */
    private final List<Runnable> mainThreadTasks = new ArrayList<>();
    /** The tasks the scheduler was asked to run off the main thread. */
    private final List<Runnable> asyncTasks = new ArrayList<>();

    /** Whether the test thread is standing in for the server's main thread. */
    private final AtomicBoolean onMainThread = new AtomicBoolean(false);
    /** What the thread looked like at the moment the item was handed over. */
    private final AtomicBoolean mainThreadWhenGiven = new AtomicBoolean(false);

    private UUID seller;
    private UUID buyerId;
    private Player buyer;
    private PlayerInventory buyerInventory;

    @BeforeEach
    void openAuctionHouse() throws Exception {
        File dataFolder = tempDir.resolve("data").toFile();
        assertTrue(dataFolder.mkdirs());

        YamlConfiguration config = new YamlConfiguration();
        config.set("database.type", "sqlite");
        config.set("database.file", "database.db");
        config.set("economy.default-currency", CURRENCY);
        config.set("economy.currencies." + CURRENCY + ".symbol", "A");
        config.set("economy.starting-balance", 0.0d);
        config.set("auction-house.sales-tax-percent", TAX_PERCENT.doubleValue());

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.getCustomItemRegistry()).thenReturn(null);
        when(plugin.isEnabled()).thenReturn(true);

        manager = new DatabaseManager(plugin);
        assertTrue(manager.initialize(), "initialize() must succeed on an empty data folder");
        when(plugin.getDatabaseManager()).thenReturn(manager);

        economy = new EconomyManager(plugin);
        when(plugin.getEconomyManager()).thenReturn(economy);

        seller = new UUID(0x5e11e2L, 0x1L);
        buyerId = new UUID(0xb1dde2L, 0x2L);

        buyer = mock(Player.class);
        when(buyer.getUniqueId()).thenReturn(buyerId);
        when(buyer.getName()).thenReturn("buyer");
        buyerInventory = mock(PlayerInventory.class);
        when(buyer.getInventory()).thenReturn(buyerInventory);
        when(buyerInventory.addItem(any(ItemStack.class))).thenAnswer(call -> {
            mainThreadWhenGiven.set(Bukkit.isPrimaryThread());
            return new HashMap<>();
        });

        bukkit = mockStatic(Bukkit.class);
        when(Bukkit.isPrimaryThread()).thenAnswer(call -> onMainThread.get());
        // The scheduler is built before it is handed over: stubbing it inside
        // another stubbing confuses Mockito.
        BukkitScheduler scheduler = scheduler();
        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(call -> offline(call.getArgument(0)));
        when(Bukkit.getPlayer(any(UUID.class))).thenReturn(null);

        inventoryUtils = mockStatic(InventoryUtils.class);
        inventoryUtils.when(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), anyInt()))
                .thenReturn(true);

        observer = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(dataFolder, "database.db").getAbsolutePath());

        seedBalance(seller, START);
        seedBalance(buyerId, START);
    }

    @AfterEach
    void closeAuctionHouse() throws SQLException {
        if (inventoryUtils != null) {
            inventoryUtils.close();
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

    // -------------------- the handover --------------------

    @Test
    @DisplayName("The item is handed over on the main thread, not on the thread that paid")
    void theItemIsHandedOverOnTheMainThread() throws Exception {
        AuctionItem listing = listing();
        BigDecimal before = MoneyInvariants.totalMoney(observer);

        // The purchase runs off the main thread, the way the web and cloud paths
        // reach it.
        int bought = auctions.purchaseUnits(listing, buyer, 3);

        assertEquals(3, bought, "the purchase did not report what it bought");
        verify(buyerInventory, never()).addItem(any(ItemStack.class));
        assertEquals(1, mainThreadTasks.size(),
                "the handover was not scheduled as a main-thread task");
        assertEquals(0, asyncTasks.size(),
                "the handover was scheduled off the main thread");

        // The server's main thread runs the handover.
        onMainThread.set(true);
        mainThreadTasks.remove(0).run();

        verify(buyerInventory).addItem(any(ItemStack.class));
        assertTrue(mainThreadWhenGiven.get(),
                "the inventory was touched while the thread was not the main thread");

        // The money moved the way it is supposed to: the buyer paid three units,
        // the seller got the price minus the tax, and the tax is the only money
        // that stayed gone.
        BigDecimal cost = UNIT_PRICE.multiply(new BigDecimal("3"));
        BigDecimal tax = cost.multiply(TAX_PERCENT).divide(new BigDecimal("100"));
        MoneyInvariants.assertAmount("the buyer's balance", START.subtract(cost), balanceOf(buyerId));
        MoneyInvariants.assertAmount("the seller's balance", START.add(cost.subtract(tax)),
                balanceOf(seller));
        MoneyInvariants.assertMoneyBurnedBy(observer, "a unit purchase", before, tax);
    }

    @Test
    @DisplayName("The listing's row is the authority: the stock is reduced before the handover")
    void theRowIsTheAuthorityBeforeTheHandover() throws Exception {
        AuctionItem listing = listing();

        auctions.purchaseUnits(listing, buyer, 3);

        // The row already says two are left, before the item has moved.
        assertEquals(LISTING_AMOUNT - 3, stockOf(listing.getId()),
                "the listing's row did not take the reduced stack");
        assertEquals(1, markerCount(), "the purchase was not marked");
        // And the marker says the buyer is still owed the item, because it is.
        assertEquals("CHARGED", markerStatus(),
                "the purchase was marked as handed over before it was");

        onMainThread.set(true);
        mainThreadTasks.remove(0).run();

        // And the marker says the buyer has the item once it does.
        assertEquals("DELIVERED", markerStatus(),
                "the purchase was not marked as handed over");
    }

    // -------------------- the failure path --------------------

    @Test
    @DisplayName("A purchase the database refuses gives nothing and takes no money")
    void aDatabaseFailureGivesNothingAndTakesNoMoney() throws Exception {
        AuctionItem listing = listing();

        // The marker table is gone, so the purchase cannot be committed.
        try (Statement stmt = observer.createStatement()) {
            stmt.execute("DROP TABLE auction_purchases");
        }

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        int bought = auctions.purchaseUnits(listing, buyer, 3);

        assertEquals(0, bought, "a purchase that was not committed reported a purchase");
        verify(buyerInventory, never()).addItem(any(ItemStack.class));
        assertEquals(0, mainThreadTasks.size(),
                "a purchase that was not committed still scheduled a handover");
        MoneyInvariants.assertAmount("the buyer's balance", START, balanceOf(buyerId));
        MoneyInvariants.assertAmount("the seller's balance", START, balanceOf(seller));
        MoneyInvariants.assertMoneyUnchanged(observer, "a purchase that was not committed", before);
        assertEquals(LISTING_AMOUNT, stockOf(listing.getId()),
                "the listing lost stock for a purchase that was not committed");
    }

    // -------------------- the recovery --------------------

    @Test
    @DisplayName("A purchase that was paid for but never handed over is finished at the next start")
    void aPurchaseInterruptedBeforeTheHandoverIsRecoveredAtStartup() throws Exception {
        int auctionId = seedListing();
        // The purchase was paid for and the stock was reduced, then the server
        // died before the item was handed over.
        String markerId = "ap-interrupted";
        seedPendingPurchase(markerId, auctionId, buyerId, 2);

        onMainThread.set(true);
        try (MockedStatic<ItemStack> items = mockStatic(ItemStack.class)) {
            // The stack is built before the stubbing, so its own stubbing does
            // not run inside another one.
            ItemStack recovered = stack(2);
            when(ItemStack.deserializeBytes(any(byte[].class))).thenReturn(recovered);

            // The next start: the manager is built again and the recovery runs.
            auctions = new AuctionManager(plugin);
            when(plugin.getAuctionManager()).thenReturn(auctions);
        }

        assertEquals("DELIVERED", markerStatus(markerId),
                "the interrupted purchase was not settled");
        assertEquals(1, binRows(buyerId),
                "the buyer was not given the item they paid for");
        assertEquals(2, binStack(buyerId),
                "the item in the buyer's bin is not the stack that was paid for");
    }

    // -------------------- helpers --------------------

    private BukkitScheduler scheduler() {
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class))).thenAnswer(call -> {
            mainThreadTasks.add(call.getArgument(1));
            return null;
        });
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class))).thenAnswer(call -> {
            asyncTasks.add(call.getArgument(1));
            return null;
        });
        when(scheduler.runTaskTimer(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenReturn(null);
        when(scheduler.runTaskTimerAsynchronously(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenReturn(null);
        return scheduler;
    }

    private OfflinePlayer offline(UUID id) {
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getUniqueId()).thenReturn(id);
        when(player.getName()).thenReturn("player-" + id.toString().substring(0, 8));
        return player;
    }

    /**
     * A stack that behaves like the real one for the two things the purchase
     * does to it: the amount is remembered, and a clone starts from it.
     *
     * <p>The serialized bytes carry the amount, so the stock in the row can be
     * read back out of the database.
     */
    private ItemStack stack(int amount) {
        AtomicInteger value = new AtomicInteger(amount);
        ItemStack mock = mock(ItemStack.class);
        when(mock.getType()).thenReturn(Material.DIAMOND);
        when(mock.getAmount()).thenAnswer(call -> value.get());
        doAnswer(call -> {
            value.set(call.getArgument(0));
            return null;
        }).when(mock).setAmount(anyInt());
        when(mock.serializeAsBytes()).thenAnswer(call -> new byte[] { (byte) value.get() });
        when(mock.clone()).thenAnswer(call -> stack(value.get()));
        return mock;
    }

    private AuctionItem listing() throws SQLException {
        // The manager is built before the listing is seeded, so the
        // constructor's loadAuctions() has nothing to deserialize.
        if (auctions == null) {
            auctions = new AuctionManager(plugin);
            when(plugin.getAuctionManager()).thenReturn(auctions);
        }
        int id = seedListing();
        return new AuctionItem.Builder()
                .id(id)
                .seller(seller)
                .item(stack(LISTING_AMOUNT))
                .price(UNIT_PRICE)
                .currency(CURRENCY)
                .isBin(true)
                .expiration(System.currentTimeMillis() + 3_600_000L)
                .startTime(System.currentTimeMillis())
                .purchaseMode(AuctionItem.PurchaseMode.UNIT)
                .build();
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

    private int seedListing() throws SQLException {
        String itemData = Base64.getEncoder().encodeToString(new byte[] { (byte) LISTING_AMOUNT });
        try (PreparedStatement ps = observer.prepareStatement(
                "INSERT INTO auctions (seller_uuid, item_data, price, currency, is_bin, expiration, "
                        + "highest_bidder_uuid, ended, collected, listing_fee, start_time, purchase_mode) "
                        + "VALUES (?, ?, ?, ?, 1, ?, NULL, 0, 0, 0, ?, 'UNIT')",
                Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, seller.toString());
            ps.setString(2, itemData);
            ps.setBigDecimal(3, UNIT_PRICE);
            ps.setString(4, CURRENCY);
            ps.setLong(5, System.currentTimeMillis() + 3_600_000L);
            ps.setLong(6, System.currentTimeMillis());
            ps.executeUpdate();
            try (ResultSet keys = ps.getGeneratedKeys()) {
                assertTrue(keys.next(), "the seeded auction has no id");
                return keys.getInt(1);
            }
        }
    }

    private void seedPendingPurchase(String markerId, int auctionId, UUID account, int amount)
            throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "INSERT INTO auction_purchases (id, auction_id, buyer_uuid, item_data, amount, cost, "
                        + "currency, status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, 'CHARGED', ?)")) {
            ps.setString(1, markerId);
            ps.setInt(2, auctionId);
            ps.setString(3, account.toString());
            ps.setString(4, Base64.getEncoder().encodeToString(new byte[] { (byte) amount }));
            ps.setInt(5, amount);
            ps.setBigDecimal(6, UNIT_PRICE.multiply(new BigDecimal(String.valueOf(amount))));
            ps.setString(7, CURRENCY);
            ps.setLong(8, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    /** How many items the listing's row says are left. */
    private int stockOf(int auctionId) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT item_data FROM auctions WHERE id = ?")) {
            ps.setInt(1, auctionId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "auction " + auctionId + " is missing");
                byte[] bytes = Base64.getDecoder().decode(rs.getString("item_data"));
                return bytes.length == 0 ? 0 : bytes[0];
            }
        }
    }

    private int markerCount() throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT COUNT(*) FROM auction_purchases");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private String markerStatus() throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT status FROM auction_purchases LIMIT 1");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next(), "the purchase was not marked");
            return rs.getString("status");
        }
    }

    private String markerStatus(String markerId) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT status FROM auction_purchases WHERE id = ?")) {
            ps.setString(1, markerId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the purchase " + markerId + " is missing");
                return rs.getString("status");
            }
        }
    }

    /** How many items the player's collection bin holds. */
    private int binRows(UUID account) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT COUNT(*) FROM auctions WHERE collected = 0 AND ended = 1 AND seller_uuid = ?")) {
            ps.setString(1, account.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                return rs.getInt(1);
            }
        }
    }

    /** The size of the stack in the player's collection bin. */
    private int binStack(UUID account) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT item_data FROM auctions WHERE collected = 0 AND ended = 1 AND seller_uuid = ?")) {
            ps.setString(1, account.toString());
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "the buyer's bin is empty");
                byte[] bytes = Base64.getDecoder().decode(rs.getString("item_data"));
                assertNotNull(bytes);
                return bytes.length == 0 ? 0 : bytes[0];
            }
        }
    }

    private BigDecimal balanceOf(UUID account) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT balance FROM player_balances WHERE uuid = ? AND currency = ?")) {
            ps.setString(1, account.toString());
            ps.setString(2, CURRENCY);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal("balance") : null;
            }
        }
    }
}
