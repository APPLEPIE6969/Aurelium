package com.aureleconomy.auction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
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
import java.util.function.Consumer;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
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
import com.aureleconomy.commands.AuctionCommand;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.MoneyInvariants;
import com.aureleconomy.market.MarketManager;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * M20's required test: the auction listing fee is charged or it is not charged,
 * and a refund that did not land is not called a refund.
 *
 * <p>{@code /ah sell} withdrew the listing fee and ignored the result, so a
 * refused debit still listed the item and the seller got a free listing. When
 * the insert failed it refunded the fee and ignored that result too, and told
 * the player "your listing fee has been refunded" when the money was still
 * gone. The auction house window did the same two things.
 *
 * <p>The command path is driven here. The window path is the same two steps
 * and is guarded by a static contract in {@code ci/check_issue_fixes.py},
 * because reaching it needs a chat prompt and a window rebuild.
 */
class ListingFeeResultTest {

    private static final String CURRENCY = "Aurels";
    private static final BigDecimal START = new BigDecimal("500.00");
    private static final BigDecimal PRICE = new BigDecimal("100.00");

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private DatabaseManager manager;
    private EconomyManager economy;
    private AuctionManager auctions;
    private AuctionCommand command;
    private Connection observer;
    private MockedStatic<Bukkit> bukkit;
    private MockedStatic<com.aureleconomy.utils.InventoryUtils> inventoryUtils;
    private final List<Component> messages = new ArrayList<>();

    private UUID sellerId;
    private Player seller;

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
        config.set("auction-house.listing-fee-percent", 2.0d);
        config.set("auction-house.default-duration", 86400);

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.isEnabled()).thenReturn(true);

        manager = new DatabaseManager(plugin);
        assertTrue(manager.initialize(), "initialize() must succeed on an empty data folder");
        when(plugin.getDatabaseManager()).thenReturn(manager);

        economy = spy(new EconomyManager(plugin));
        when(plugin.getEconomyManager()).thenReturn(economy);

        MarketManager market = mock(MarketManager.class);
        when(market.isBlacklisted(any(Material.class))).thenReturn(false);
        when(plugin.getMarketManager()).thenReturn(market);

        bukkit = mockStatic(Bukkit.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTask(any(Plugin.class), any(Runnable.class));
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTaskAsynchronously(any(Plugin.class), any(Runnable.class));
        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.getOfflinePlayer(any(UUID.class))).thenAnswer(call -> offline(call.getArgument(0)));

        observer = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(dataFolder, "database.db").getAbsolutePath());

        sellerId = new UUID(0x5e11e2L, 0x81L);
        seller = mock(Player.class);
        when(seller.getUniqueId()).thenReturn(sellerId);
        when(seller.getName()).thenReturn("seller");
        when(seller.hasPermission(anyString())).thenReturn(true);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(seller.getInventory()).thenReturn(inventory);
        // The stack is built before it is handed over: creating a mock inside a
        // stubbing confuses Mockito.
        ItemStack inHand = stack();
        when(inventory.getItemInMainHand()).thenReturn(inHand);
        doAnswer(call -> {
            messages.add(call.getArgument(0));
            return null;
        }).when(seller).sendMessage(any(Component.class));

        seedBalance(sellerId, START);

        // The successful path clears the hand, and that helper reaches the item
        // registry, which does not exist in a unit test.
        inventoryUtils = mockStatic(com.aureleconomy.utils.InventoryUtils.class);

        auctions = mock(AuctionManager.class);
        when(plugin.getAuctionManager()).thenReturn(auctions);

        command = new AuctionCommand(plugin);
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

    // -------------------- the required cases --------------------

    @Test
    @DisplayName("A listing fee the database refused lists nothing and says so")
    void refusedFeeDebitListsNothing() throws Exception {
        doReturn(false).when(economy).withdraw(any(OfflinePlayer.class), any(BigDecimal.class), anyString());
        BigDecimal before = MoneyInvariants.totalMoney(observer);

        command.onCommand(seller, mock(Command.class), "ah", new String[] { "sell", "100.00" });

        verify(auctions, never()).listAuction(any(), any(), any(), anyString(), anyBoolean(), anyLong(), any(),
                any(), any());
        assertEquals(0, listingCount(), "the item was listed without a fee");
        MoneyInvariants.assertMoneyUnchanged(observer, "a listing whose fee was refused", before);
        assertTrue(told().contains("The listing fee could not be charged"),
                "the seller was not told the fee failed: " + told());
    }

    @Test
    @DisplayName("A listing fee refund that was refused is not called a refund")
    void refusedFeeRefundIsNotCalledARefund() throws Exception {
        // The insert fails, so the fee is refunded, and the refund is refused too.
        doAnswer(call -> {
            @SuppressWarnings("unchecked")
            Consumer<AuctionItem> onListed = call.getArgument(8);
            onListed.accept(null);
            return null;
        }).when(auctions).listAuction(any(), any(), any(), anyString(), anyBoolean(), anyLong(), any(), any(),
                any());
        doReturn(false).when(economy).deposit(any(OfflinePlayer.class), any(BigDecimal.class), anyString());

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        command.onCommand(seller, mock(Command.class), "ah", new String[] { "sell", "100.00" });

        // The fee left the seller and the refund did not come back, so the money
        // is held with no listing. The old code said it had been refunded.
        assertEquals(0, listingCount(), "the item was listed even though the insert failed");
        MoneyInvariants.assertMoneyBurnedBy(observer, "a listing that failed and a refund that was refused", before,
                new BigDecimal("2.00"));
        assertTrue(told().contains("the listing fee could not be refunded"),
                "the seller was not told the refund failed: " + told());
        assertTrue(!told().contains("has been refunded"),
                "the seller was told the money came back: " + told());
    }

    // -------------------- the control --------------------

    @Test
    @DisplayName("A listing whose fee was paid for is created")
    void paidForListingIsCreated() throws Exception {
        // The real item is built rather than mocked: a mocked AuctionItem drags
        // the Bukkit registry into the test.
        AuctionItem listed = new AuctionItem.Builder()
                .id(1)
                .seller(sellerId)
                .item(stack())
                .price(PRICE)
                .currency(CURRENCY)
                .isBin(false)
                .build();
        doAnswer(call -> {
            @SuppressWarnings("unchecked")
            Consumer<AuctionItem> onListed = call.getArgument(8);
            onListed.accept(listed);
            return null;
        }).when(auctions).listAuction(any(), any(), any(), anyString(), anyBoolean(), anyLong(), any(), any(),
                any());

        BigDecimal before = MoneyInvariants.totalMoney(observer);

        command.onCommand(seller, mock(Command.class), "ah", new String[] { "sell", "100.00" });

        // Two percent of a hundred is the fee. It left the seller and the server
        // keeps it, so the total fell by exactly that.
        MoneyInvariants.assertMoneyBurnedBy(observer, "a listing whose fee was paid", before,
                new BigDecimal("2.00"));
        assertTrue(told().contains("Item listed for"),
                "the seller was not told the item was listed: " + told());
    }

    // -------------------- helpers --------------------

    private ItemStack stack() {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.DIAMOND);
        when(item.getAmount()).thenReturn(1);
        when(item.clone()).thenReturn(item);
        when(item.serializeAsBytes()).thenReturn(new byte[] { 1 });
        return item;
    }

    private OfflinePlayer offline(UUID id) {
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

    private int listingCount() throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement("SELECT COUNT(*) FROM auctions");
                ResultSet rs = ps.executeQuery()) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private String told() {
        return messages.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .collect(Collectors.joining(" | "));
    }
}
