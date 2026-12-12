package com.aureleconomy.gui;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.market.BulkBuyService;
import com.aureleconomy.market.MarketItems;
import com.aureleconomy.market.MarketManager;
import com.aureleconomy.utils.InventoryUtils;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A plain tap in the market (F2).
 *
 * <p>Bulk buying must go through the same purchase the shift-click already
 * used: the same price check, the same inventory-space check and the same
 * money call. A second purchase path would carry none of the money fixes that
 * landed since, so these tests assert on the money call and on the amount the
 * inventory check was given.
 *
 * <p>The market window is the one that is driven here, because the shop
 * window plays a sound on the way out and the sound constants need a live
 * registry this suite does not have. Both windows go through the same bulk
 * decision, which the static contracts pin.
 */
class BulkBuyPurchaseTest {

    private static final BigDecimal UNIT_PRICE = new BigDecimal("1.50");
    private static final String CURRENCY = "Aurels";
    /** The first item of the market window. */
    private static final int FIRST_ITEM_SLOT = 0;

    private MockedStatic<Bukkit> bukkit;
    private MockedConstruction<ItemStack> stacks;
    private MockedStatic<InventoryUtils> inventoryUtils;

    private AurelEconomy plugin;
    private Player player;
    private EconomyManager economy;
    private Inventory inventory;

    @BeforeEach
    void setUp() {
        // The window is opened on the spawner category: those entries carry
        // their own name, so nothing asks the server for a material translation
        // key, which needs a live registry this suite does not have.
        BlockStateMeta blockState = mock(BlockStateMeta.class);
        when(blockState.getBlockState()).thenReturn(mock(CreatureSpawner.class));
        stacks = mockConstruction(ItemStack.class, (stack, context) -> {
            when(stack.getItemMeta()).thenReturn(blockState);
            when(stack.getAmount()).thenReturn(1);
            when(stack.clone()).thenReturn(stack);
        });

        inventory = mock(Inventory.class);

        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTaskTimer(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(call -> mock(BukkitTask.class));
        when(scheduler.runTaskLater(any(Plugin.class), any(Runnable.class), anyLong()))
                .thenAnswer(call -> mock(BukkitTask.class));

        Server server = mock(Server.class);
        when(server.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
                .thenReturn(inventory);
        when(server.getScheduler()).thenReturn(scheduler);

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);

        inventoryUtils = mockStatic(InventoryUtils.class);
        inventoryUtils.when(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), anyInt()))
                .thenReturn(true);

        YamlConfiguration config = new YamlConfiguration();
        config.set("bulk-buy.auto-detect-mobile", true);
        config.set("bulk-buy.mobile-device-os", List.of("GOOGLE", "IOS"));
        config.set("bulk-buy.default-amount", 64);

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.getServer()).thenReturn(server);

        MarketManager market = mock(MarketManager.class);
        when(market.isBlacklisted(any(Material.class))).thenReturn(false);
        when(market.getBuyPrice(any(Material.class))).thenReturn(UNIT_PRICE);
        when(market.getBuyPrice(any(String.class))).thenReturn(UNIT_PRICE);
        when(market.getCurrency(any(Material.class))).thenReturn(CURRENCY);
        when(market.getCurrency(any(String.class))).thenReturn(CURRENCY);
        when(market.entryKey(any(MarketItems.MarketEntry.class))).thenReturn("SPAWNER_IRON_GOLEM_SPAWNER");
        when(plugin.getMarketManager()).thenReturn(market);

        economy = mock(EconomyManager.class);
        when(economy.withdrawIfSufficient(any(OfflinePlayer.class), any(BigDecimal.class), any(String.class),
                any(LedgerReason.class), any(), any())).thenReturn(true);
        when(economy.getFormattedWithSymbol(any(BigDecimal.class), any(String.class))).thenReturn("A1.50");
        when(plugin.getEconomyManager()).thenReturn(economy);

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getName()).thenReturn("buyer");
        when(player.hasPermission(any(String.class))).thenReturn(true);
        when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
    }

    @AfterEach
    void tearDown() {
        if (inventoryUtils != null) {
            inventoryUtils.close();
        }
        if (bukkit != null) {
            bukkit.close();
        }
        if (stacks != null) {
            stacks.close();
        }
    }

    @Test
    @DisplayName("a plain tap on a phone buys 64 and charges 64 unit prices")
    void plainTapOnAPhoneBuysAStack() {
        // A phone: the detection turns bulk mode on by itself.
        when(plugin.getBulkBuyService())
                .thenReturn(new BulkBuyService(plugin, uuid -> "GOOGLE"));

        click(false);

        verify(economy).withdrawIfSufficient(eq(player), eq(new BigDecimal("96.00")), eq(CURRENCY),
                eq(LedgerReason.MARKET_BUY), any(), any());
        inventoryUtils.verify(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), eq(64)));
    }

    @Test
    @DisplayName("a plain tap on a desktop still buys one")
    void plainTapOnADesktopBuysOne() {
        when(plugin.getBulkBuyService())
                .thenReturn(new BulkBuyService(plugin, uuid -> "XBOX"));

        click(false);

        verify(economy).withdrawIfSufficient(eq(player), eq(new BigDecimal("1.50")), eq(CURRENCY),
                eq(LedgerReason.MARKET_BUY), any(), any());
        inventoryUtils.verify(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), eq(1)));
    }

    @Test
    @DisplayName("a shift-click still buys 64 on a desktop")
    void shiftClickStillBuysAStack() {
        when(plugin.getBulkBuyService())
                .thenReturn(new BulkBuyService(plugin, uuid -> "XBOX"));

        click(true);

        verify(economy).withdrawIfSufficient(eq(player), eq(new BigDecimal("96.00")), eq(CURRENCY),
                eq(LedgerReason.MARKET_BUY), any(), any());
        inventoryUtils.verify(() -> InventoryUtils.hasSpace(any(), any(ItemStack.class), eq(64)));
    }

    /** Clicks the first item in the market window. */
    private void click(boolean shift) {
        MarketGUI gui = new MarketGUI(plugin, player, MarketItems.Category.SPAWNERS, GuiSearchView.none());

        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getSlot()).thenReturn(FIRST_ITEM_SLOT);
        when(event.getClickedInventory()).thenReturn(inventory);
        when(event.isLeftClick()).thenReturn(true);
        when(event.isShiftClick()).thenReturn(shift);

        gui.handleClick(event);
    }
}
