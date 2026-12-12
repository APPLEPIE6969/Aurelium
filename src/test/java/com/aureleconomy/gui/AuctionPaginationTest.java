package com.aureleconomy.gui;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.auction.AuctionItem;
import com.aureleconomy.auction.AuctionManager;
import com.aureleconomy.economy.EconomyManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedConstruction;
import org.mockito.MockedStatic;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockConstruction;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The auction house shows every listing (F5).
 *
 * <p>The window used to render the first 45 listings and nothing else, so
 * listing 49 was invisible and could never be bought or bid on. The window now
 * has pages, and the page lives in the same view as the search, so a player who
 * searched for something pages through the matches rather than through
 * everything.
 */
class AuctionPaginationTest {

    /** The listings one page holds. */
    private static final int PER_PAGE = 45;

    private MockedStatic<Bukkit> bukkit;
    private MockedConstruction<ItemStack> stacks;

    private AurelEconomy plugin;
    private Player player;
    private AuctionManager auctions;
    private Inventory inventory;

    @BeforeEach
    void setUp() {
        stacks = mockConstruction(ItemStack.class, (stack, context) -> {
            when(stack.getItemMeta()).thenReturn(mock(ItemMeta.class));
            when(stack.getAmount()).thenReturn(1);
            when(stack.clone()).thenReturn(stack);
        });

        inventory = mock(Inventory.class);

        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        when(scheduler.runTask(any(Plugin.class), any(Runnable.class)))
                .thenAnswer(call -> mock(BukkitTask.class));
        when(scheduler.runTaskTimer(any(Plugin.class), any(Runnable.class), anyLong(), anyLong()))
                .thenAnswer(call -> mock(BukkitTask.class));

        Server server = mock(Server.class);
        when(server.getScheduler()).thenReturn(scheduler);

        OfflinePlayer offline = mock(OfflinePlayer.class);
        when(offline.getName()).thenReturn("seller");

        bukkit = mockStatic(Bukkit.class);
        bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
        bukkit.when(Bukkit::isPrimaryThread).thenReturn(true);
        bukkit.when(() -> Bukkit.createInventory(any(InventoryHolder.class), anyInt(), any(Component.class)))
                .thenReturn(inventory);
        bukkit.when(() -> Bukkit.getOfflinePlayer(any(UUID.class))).thenReturn(offline);

        YamlConfiguration config = new YamlConfiguration();
        config.set("economy.default-currency", "Aurels");
        config.set("bulk-buy.default-amount", 64);
        config.set("bulk-buy.mobile-device-os", List.of("GOOGLE", "IOS"));

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.namespace()).thenReturn("aurelium");
        when(plugin.getName()).thenReturn("Aurelium");
        when(plugin.getServer()).thenReturn(server);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));

        EconomyManager economy = mock(EconomyManager.class);
        when(economy.getFormattedWithSymbol(any(BigDecimal.class), any(String.class))).thenReturn("A100.00");
        when(plugin.getEconomyManager()).thenReturn(economy);

        auctions = mock(AuctionManager.class);
        when(plugin.getAuctionManager()).thenReturn(auctions);
        when(plugin.getBulkBuyService())
                .thenReturn(new com.aureleconomy.market.BulkBuyService(plugin, uuid -> null));

        player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenReturn(mock(PlayerInventory.class));
    }

    @AfterEach
    void tearDown() {
        bukkit.close();
        stacks.close();
    }

    @Test
    @DisplayName("the listings past the first page are on the next page, not lost")
    void theSecondPageHoldsTheRest() {
        List<AuctionItem> all = listings(50);
        when(auctions.getActiveAuctions()).thenReturn(all);

        AuctionGUI gui = new AuctionGUI(plugin, player, false);
        gui.open();

        assertEquals(PER_PAGE, listingSlots(),
                "the first page must hold a full page of listings");

        clearInvocations(inventory);
        clickNext(gui);

        assertEquals(5, listingSlots(), "the rest of the listings are on the second page");
        verify(inventory).setItem(eq(47), any(ItemStack.class));
    }

    @Test
    @DisplayName("a search is paged too, so the matches are what the player pages through")
    void theSearchIsPagedAsWell() {
        List<AuctionItem> all = new ArrayList<>();
        for (int i = 0; i < 47; i++) {
            all.add(listing(Material.DIAMOND, i));
        }
        for (int i = 0; i < 60; i++) {
            all.add(listing(Material.GOLD_INGOT, 100 + i));
        }
        when(auctions.getActiveAuctions()).thenReturn(all);

        new AuctionGUI(plugin, player, false, GuiSearchView.of("gold")).open();

        List<Material> shown = listingMaterials();
        assertEquals(PER_PAGE, shown.size(),
                "the search has to be applied before the page is cut");
        assertTrue(shown.stream().allMatch(material -> material == Material.GOLD_INGOT),
                "the page must hold the matches, not the listings that were filtered out: " + shown);
    }

    @Test
    @DisplayName("there is no next arrow when everything fits on one page")
    void noNextArrowOnASinglePage() {
        List<AuctionItem> all = listings(10);
        when(auctions.getActiveAuctions()).thenReturn(all);

        new AuctionGUI(plugin, player, false).open();

        verify(inventory, org.mockito.Mockito.never()).setItem(eq(50), any(ItemStack.class));
    }

    // --- helpers ------------------------------------------------------------

    /** Clicks the next page arrow of the window that is open. */
    private void clickNext(AuctionGUI gui) {
        InventoryClickEvent event = mock(InventoryClickEvent.class);
        when(event.getWhoClicked()).thenReturn(player);
        when(event.getSlot()).thenReturn(50);
        when(event.getClickedInventory()).thenReturn(inventory);
        when(event.getCurrentItem()).thenReturn(mock(ItemStack.class));

        gui.handleClick(event);
    }

    /** What the listing slots hold. The controls live above slot 45. */
    private List<Material> listingMaterials() {
        ArgumentCaptor<Integer> slots = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<ItemStack> placed = ArgumentCaptor.forClass(ItemStack.class);
        verify(inventory, atLeastOnce()).setItem(slots.capture(), placed.capture());
        List<Material> materials = new ArrayList<>();
        List<Integer> allSlots = slots.getAllValues();
        List<ItemStack> allPlaced = placed.getAllValues();
        for (int i = 0; i < allSlots.size(); i++) {
            if (allSlots.get(i) < PER_PAGE) {
                materials.add(allPlaced.get(i).getType());
            }
        }
        return materials;
    }

    /** How many listing slots were filled. The controls live above slot 45. */
    private long listingSlots() {
        ArgumentCaptor<Integer> slots = ArgumentCaptor.forClass(Integer.class);
        verify(inventory, atLeastOnce()).setItem(slots.capture(), any(ItemStack.class));
        return slots.getAllValues().stream().filter(slot -> slot < PER_PAGE).count();
    }

    private List<AuctionItem> listings(int count) {
        List<AuctionItem> items = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            items.add(listing(Material.DIAMOND, i));
        }
        return items;
    }

    private AuctionItem listing(Material material, int id) {
        AuctionItem item = mock(AuctionItem.class);
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(material);
        when(stack.hasItemMeta()).thenReturn(false);
        when(stack.clone()).thenReturn(stack);
        when(item.getItem()).thenReturn(stack);
        when(item.getId()).thenReturn(id);
        when(item.getPrice()).thenReturn(new BigDecimal("100.00"));
        when(item.getCurrency()).thenReturn("Aurels");
        when(item.isBin()).thenReturn(true);
        when(item.getPurchaseMode()).thenReturn(AuctionItem.PurchaseMode.STACK);
        when(item.getExpiration()).thenReturn(System.currentTimeMillis() + 3_600_000L);
        when(item.getSeller()).thenReturn(UUID.randomUUID());
        return item;
    }

}
