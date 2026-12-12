package com.aureleconomy.auction;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.gui.AuctionGUI;
import com.aureleconomy.utils.InventoryUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * What a UNIT-mode purchase tells the buyer and the seller (L6).
 *
 * <p>The message counted the purchased units twice: a listing with five left,
 * of which three were bought, was reported as "Purchased 3 of 8". The number
 * after "of" has to be what the listing held before the purchase, because that
 * is what the buyer was choosing from.
 */
class PurchaseUnitsMessageTest {

    private static final String CURRENCY = "Aurels";
    private static final BigDecimal UNIT_PRICE = new BigDecimal("100.50");

    private AurelEconomy plugin;
    private AuctionManager auctions;
    private Player buyer;
    private Player seller;
    private MockedStatic<Bukkit> bukkit;
    private MockedStatic<InventoryUtils> inventory;
    private MockedStatic<AuctionGUI> gui;

    @BeforeEach
    void openAuctionHouse() throws Exception {
        plugin = mock(AurelEconomy.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("auction-house.sales-tax-percent", 5.0);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.getCustomItemRegistry()).thenReturn(null);

        DatabaseManager database = mock(DatabaseManager.class);
        when(database.getWriteLock()).thenReturn(new Object());
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeUpdate()).thenReturn(1);
        ResultSet rows = mock(ResultSet.class);
        when(rows.next()).thenReturn(false);
        when(statement.executeQuery()).thenReturn(rows);
        when(database.getConnection()).thenReturn(connection);
        when(plugin.getDatabaseManager()).thenReturn(database);

        EconomyManager economy = mock(EconomyManager.class);
        when(economy.getDefaultCurrency()).thenReturn(CURRENCY);
        when(economy.has(any(OfflinePlayer.class), any(BigDecimal.class), anyString())).thenReturn(true);
        when(economy.withdraw(any(OfflinePlayer.class), any(BigDecimal.class), anyString(),
                any(LedgerReason.class), any(), any())).thenReturn(true);
        when(economy.deposit(any(OfflinePlayer.class), any(BigDecimal.class), anyString(),
                any(LedgerReason.class), any(), any())).thenReturn(true);
        // H2: the unit purchase moves the money, the seller's share, the reduced
        // stock and the purchase marker in one transaction. This test is about
        // the messages, so the transaction is answered, not driven.
        when(economy.moveWith(any(OfflinePlayer.class), any(OfflinePlayer.class), any(BigDecimal.class),
                any(BigDecimal.class), anyString(), any(LedgerReason.class), any(LedgerReason.class),
                any(), any(), any()))
                .thenReturn(true);
        when(economy.getFormattedWithSymbol(any(BigDecimal.class), anyString())).thenReturn("A301.50");
        when(plugin.getEconomyManager()).thenReturn(economy);

        buyer = player("buyer");
        seller = player("seller");

        bukkit = org.mockito.Mockito.mockStatic(Bukkit.class);
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.isPrimaryThread()).thenReturn(false);
        when(Bukkit.getPlayer(any(UUID.class))).thenReturn(seller);
        when(Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(mock(OfflinePlayer.class));
        // The purchase runs on the scheduler; running it inline is what lets this
        // test see the messages it sends.
        when(scheduler.runTaskAsynchronously(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(call -> {
                    ((Runnable) call.getArgument(1)).run();
                    return null;
                });
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(call -> {
                    ((Runnable) call.getArgument(1)).run();
                    return null;
                });
        when(scheduler.runTaskTimer(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(call -> null);

        inventory = org.mockito.Mockito.mockStatic(InventoryUtils.class);
        inventory.when(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), anyInt()))
                .thenReturn(true);
        gui = org.mockito.Mockito.mockStatic(AuctionGUI.class);

        auctions = new AuctionManager(plugin);
        when(plugin.getAuctionManager()).thenReturn(auctions);
    }

    @AfterEach
    void closeAuctionHouse() {
        if (gui != null) {
            gui.close();
        }
        if (inventory != null) {
            inventory.close();
        }
        if (bukkit != null) {
            bukkit.close();
        }
    }

    @Test
    @DisplayName("a partial purchase reports the listing's own quantity, not the sum of both")
    void partialPurchaseReportsTheListingQuantity() {
        AuctionItem listing = listing(5);

        auctions.purchaseUnits(listing, buyer, 3);

        String told = messagesTo(buyer);
        assertTrue(told.contains("Purchased 3 of 5 Diamond"),
                "the buyer has to be told how many of the listing they took: " + told);
        assertFalse(told.contains("of 8"),
                "the purchased units were counted twice: " + told);

        String sold = messagesTo(seller);
        assertTrue(sold.contains("Sold 3 of 5 Diamond"),
                "the seller has to be told the same thing: " + sold);
        assertFalse(sold.contains("of 8"),
                "the purchased units were counted twice: " + sold);
    }

    @Test
    @DisplayName("a full purchase reports the listing's own quantity too")
    void fullPurchaseReportsTheListingQuantity() {
        AuctionItem listing = listing(2);

        auctions.purchaseUnits(listing, buyer, 2);

        String told = messagesTo(buyer);
        assertTrue(told.contains("Purchased full stack of 2 Diamond"),
                "the full stack is what the listing held: " + told);
        assertFalse(told.contains("of 4"),
                "the purchased units were counted twice: " + told);
    }

    // --- helpers ------------------------------------------------------------

    private AuctionItem listing(int amount) {
        ItemStack item = mock(ItemStack.class);
        when(item.getType()).thenReturn(Material.DIAMOND);
        when(item.getAmount()).thenReturn(amount);
        when(item.serializeAsBytes()).thenReturn(new byte[] {1});
        ItemStack copy = mock(ItemStack.class);
        when(copy.getType()).thenReturn(Material.DIAMOND);
        when(copy.getAmount()).thenReturn(amount);
        when(copy.serializeAsBytes()).thenReturn(new byte[] {1});
        when(item.clone()).thenReturn(copy);

        return new AuctionItem.Builder()
                .id(7)
                .seller(seller.getUniqueId())
                .item(item)
                .price(UNIT_PRICE)
                .currency(CURRENCY)
                .isBin(true)
                .expiration(System.currentTimeMillis() + 3_600_000L)
                .purchaseMode(AuctionItem.PurchaseMode.UNIT)
                .build();
    }

    private Player player(String name) {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn(name);
        PlayerInventory inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        return player;
    }

    private String messagesTo(Player player) {
        ArgumentCaptor<Component> sent = ArgumentCaptor.forClass(Component.class);
        verify(player, atLeastOnce()).sendMessage(sent.capture());
        return sent.getAllValues().stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .collect(Collectors.joining(" | "));
    }
}
