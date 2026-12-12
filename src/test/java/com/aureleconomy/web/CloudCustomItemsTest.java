package com.aureleconomy.web;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.scanner.CustomItemRegistry;
import com.aureleconomy.scanner.CustomMarketItem;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * What the cloud dashboard shop shows (H7).
 *
 * <p>A custom item an admin switched off is not for sale, so it does not
 * belong in the shop window. The cloud dashboard is where that window is
 * built, so the filter belongs there. The local snapshot used to build a
 * second document that no route ever served, which is why the filter had no
 * effect where the shop actually is.
 */
class CloudCustomItemsTest {

    private AurelEconomy plugin;
    private CloudSyncManager sync;
    private CustomItemRegistry registry;

    @BeforeEach
    void setUp() {
        plugin = mock(AurelEconomy.class);
        YamlConfiguration config = new YamlConfiguration();
        config.set("economy.default-currency", "Aurels");
        config.set("economy.currencies.Aurels.symbol", "A");
        when(plugin.getConfig()).thenReturn(config);

        EconomyManager economy = mock(EconomyManager.class);
        when(economy.getDefaultCurrency()).thenReturn("Aurels");
        when(economy.getCurrencySymbol("Aurels")).thenReturn("A");
        when(plugin.getEconomyManager()).thenReturn(economy);

        registry = mock(CustomItemRegistry.class);
        when(plugin.getCustomItemRegistry()).thenReturn(registry);

        sync = new CloudSyncManager(plugin);
    }

    @Test
    @DisplayName("a disabled item is left out of the shop")
    void disabledItemIsHidden() throws Exception {
        List<CustomMarketItem> items = List.of(item("enabled-item", true), item("off-item", false));
        when(registry.getAllItems()).thenReturn(items);

        String json = payload();

        assertTrue(json.contains("enabled-item"), "the enabled item has to be in the shop: " + json);
        assertFalse(json.contains("off-item"), "a disabled item was offered for sale: " + json);
    }

    @Test
    @DisplayName("a registry of nothing but disabled items says it has no custom items")
    void onlyDisabledItemsMeansNoCustomItems() throws Exception {
        List<CustomMarketItem> items = List.of(item("off-item", false));
        when(registry.getAllItems()).thenReturn(items);

        Object[] result = payloadWithFlag();

        assertFalse((Boolean) result[0], "the shop claimed to have custom items it cannot show");
        assertEquals("", result[1], "a disabled item was serialised anyway");
    }

    // --- helpers ------------------------------------------------------------

    /**
     * The custom items payload the sync posts, as the two things the sync
     * needs: whether there is anything to show, and the JSON for it.
     */
    private Object[] payloadWithFlag() throws Exception {
        Method method = CloudSyncManager.class.getDeclaredMethod("customItemsPayload");
        method.setAccessible(true);
        Object payload = method.invoke(sync);
        Method hasItems = payload.getClass().getDeclaredMethod("hasItems");
        Method json = payload.getClass().getDeclaredMethod("json");
        hasItems.setAccessible(true);
        json.setAccessible(true);
        return new Object[] {hasItems.invoke(payload), json.invoke(payload)};
    }

    private String payload() throws Exception {
        Object[] result = payloadWithFlag();
        assertTrue((Boolean) result[0], "the shop should have an enabled item to show");
        return (String) result[1];
    }

    private CustomMarketItem item(String id, boolean enabled) {
        CustomMarketItem item = mock(CustomMarketItem.class);
        when(item.getCanonicalId()).thenReturn(id);
        when(item.getDisplayName()).thenReturn(id);
        when(item.isEnabled()).thenReturn(enabled);
        when(item.getBuyPrice()).thenReturn(new BigDecimal("10.00"));
        when(item.getSellPrice()).thenReturn(new BigDecimal("5.00"));
        ItemStack stack = mock(ItemStack.class);
        when(stack.getType()).thenReturn(Material.DIAMOND);
        when(item.getItemStack()).thenReturn(stack);
        return item;
    }
}
