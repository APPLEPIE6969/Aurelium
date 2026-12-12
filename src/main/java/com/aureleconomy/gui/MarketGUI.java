package com.aureleconomy.gui;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.market.MarketItems;
import com.aureleconomy.market.MarketItems.Category;
import com.aureleconomy.market.MarketItems.MarketEntry;
import com.aureleconomy.utils.ItemBuilder;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class MarketGUI extends GUIHolder {

    private final AurelEconomy plugin;
    /** The player this window belongs to. The bulk-buy toggle shows their state. */
    private final Player player;
    private final Category category;
    private final GuiSearchView search;
    private final Map<Integer, Category> slots = new HashMap<>();
    private final Map<Integer, MarketEntry> itemSlots = new HashMap<>();
    private static final Map<java.util.UUID, Long> clickCooldowns = new HashMap<>();
    private static final long COOLDOWN_MS = 100; // 0.1s cooldown

    public MarketGUI(AurelEconomy plugin, Player player, Category category, GuiSearchView search) {
        this.plugin = plugin;
        this.player = player;
        this.category = category;
        this.search = search;

        this.inventory = plugin.getServer().createInventory(this, 54,
                Component.text("Market - " + (category != null ? category.name : "Categories")));

        if (search.active()) {
            setupSearch();
        } else if (category == null) {
            setupCategories();
        } else {
            setupItems();
        }
    }

    public MarketGUI(AurelEconomy plugin, Player player) {
        this(plugin, player, null, GuiSearchView.none());
    }

    /** Read-only view state, for tests and for rebuilds. */
    GuiSearchView view() {
        return search;
    }

    private void setupCategories() {
        int[] slotIndices = { 10, 11, 12, 13, 14, 15, 16, 19, 20, 21, 22, 23, 24, 25 };
        int index = 0;

        for (Category cat : Category.values()) {
            if (index >= slotIndices.length)
                break;

            inventory.setItem(slotIndices[index], new ItemBuilder(cat.icon)
                    .name(Component.text(cat.name, NamedTextColor.GOLD))
                    .lore(Component.text("Click to view items", NamedTextColor.GRAY))
                    .build());

            this.slots.put(slotIndices[index], cat);
            index++;
        }

        inventory.setItem(46, new ItemBuilder(Material.COMPASS)
                .name(Component.text("Search Items", NamedTextColor.AQUA))
                .lore(Component.text("Click to search by name", NamedTextColor.GRAY))
                .build());

        // The bulk-buy toggle (F2), here as well as in the item view, so a
        // player sees it before they browse and the device is looked at as soon
        // as the market opens.
        inventory.setItem(BulkBuyIcon.SLOT, BulkBuyIcon.build(plugin, player));
    }

    private void setupSearch() {
        itemSlots.clear();
        inventory.clear();

        List<MarketEntry> matches = search.filter(MarketItems.getItems(Category.ALL_ITEMS),
                entry -> entry.searchName);

        renderItems(matches);
    }

    private void setupItems() {
        List<MarketEntry> allItems = MarketItems.getItems(category);
        renderItems(allItems);
    }

    private void renderItems(List<MarketEntry> allItems) {
        allItems = allItems.stream().filter(entry -> !plugin.getMarketManager().isBlacklisted(entry.material)).toList();

        int itemsPerPage = 45;
        int totalItems = allItems.size();
        int totalPages = (int) Math.ceil((double) totalItems / itemsPerPage);

        inventory.setItem(46, new ItemBuilder(Material.COMPASS)
                .name(Component.text(search.active() ? "Change Search: " + search.query() : "Search Market",
                        NamedTextColor.AQUA))
                .lore(Component.text("Click to find specific items", NamedTextColor.GRAY))
                .build());

        inventory.setItem(49, new ItemBuilder(Material.BOOK)
                .name(Component.text("Page " + (search.page() + 1) + " of " + totalPages, NamedTextColor.WHITE))
                .lore(Component.text(
                        search.active() ? "Search Results: " + totalItems : "Total Items: " + totalItems,
                        NamedTextColor.GRAY))
                .build());

        if (search.hasPrevious()) {
            inventory.setItem(48,
                    new ItemBuilder(Material.PAPER).name(Component.text("Previous Page", NamedTextColor.YELLOW))
                            .build());
        }

        if (search.hasNext(totalItems, itemsPerPage)) {
            inventory.setItem(50,
                    new ItemBuilder(Material.PAPER).name(Component.text("Next Page", NamedTextColor.YELLOW)).build());
        }

        inventory.setItem(45, new ItemBuilder(Material.BARRIER)
                .name(Component.text(search.active() ? "Clear Search" : "Back to Categories", NamedTextColor.RED))
                .build());

        // The bulk-buy toggle (F2). A player who cannot shift-click uses it to
        // make a plain tap buy a stack.
        inventory.setItem(BulkBuyIcon.SLOT, BulkBuyIcon.build(plugin, player));

        int startIndex = search.page() * itemsPerPage;
        int endIndex = Math.min(startIndex + itemsPerPage, totalItems);

        for (int i = startIndex; i < endIndex; i++) {
            MarketEntry entry = allItems.get(i);
            int slot = i - startIndex;

            itemSlots.put(slot, entry);

            BigDecimal buyPrice;
            String currency;
            if (entry.material == Material.SPAWNER && entry.customName != null) {
                buyPrice = plugin.getMarketManager().getBuyPrice(plugin.getMarketManager().entryKey(entry));
                currency = plugin.getMarketManager().getCurrency(plugin.getMarketManager().entryKey(entry));
            } else {
                buyPrice = plugin.getMarketManager().getBuyPrice(entry.material);
                currency = plugin.getMarketManager().getCurrency(entry.material);
            }

            ItemStack item;
            if (entry.material == Material.SPAWNER && entry.customName != null) {
                item = new ItemStack(Material.SPAWNER);
                BlockStateMeta meta = (BlockStateMeta) item.getItemMeta();
                CreatureSpawner spawner = (CreatureSpawner) meta.getBlockState();

                try {
                    String mobName = entry.customName.replace(" Spawner", "").toUpperCase().replace(" ", "_");
                    EntityType type = EntityType.valueOf(mobName);
                    spawner.setSpawnedType(type);
                    meta.setBlockState(spawner);
                } catch (IllegalArgumentException e) {
                    plugin.getComponentLogger().warn("Invalid entity type in MarketItems: " + entry.customName);
                }

                meta.displayName(Component.text(entry.customName, NamedTextColor.AQUA));
                item.setItemMeta(meta);
            } else {
                Component name = entry.customName != null ? Component.text(entry.customName, NamedTextColor.AQUA)
                        : Component.translatable(entry.material.translationKey(), NamedTextColor.AQUA);

                item = new ItemBuilder(entry.material).name(name).build();
            }

            ItemBuilder builder = new ItemBuilder(item);

            if (buyPrice.compareTo(BigDecimal.ZERO) > 0) {
                builder.lore(
                        Component.text("Cost: " + plugin.getEconomyManager().getFormattedWithSymbol(buyPrice, currency),
                                NamedTextColor.GREEN));
                builder.lore(Component.text("Left-Click to Buy (1)", NamedTextColor.YELLOW));
                builder.lore(Component.text("Shift-Left-Click to Buy (64)", NamedTextColor.YELLOW));
            }

            inventory.setItem(slot, builder.build());
        }
    }

    @Override
    public void handleClick(InventoryClickEvent event) {
        event.setCancelled(true);
        Player player = (Player) event.getWhoClicked();

        if (event.getClickedInventory() != null && event.getClickedInventory().equals(player.getInventory())) {
            return;
        }

        int slot = event.getSlot();

        if (category == null) {
            if (slots.containsKey(slot)) {
                new MarketGUI(plugin, player, slots.get(slot), GuiSearchView.none()).open(player);
            } else if (slot == 46) {
                promptSearch(player);
            } else if (slot == BulkBuyIcon.SLOT) {
                boolean bulk = plugin.getBulkBuyService().toggle(player);
                player.sendMessage(Component.text(bulk
                        ? "Bulk buying on: a plain tap buys " + plugin.getBulkBuyService().amount() + " at once."
                        : "Bulk buying off: a plain tap buys 1 at a time.",
                        bulk ? NamedTextColor.GREEN : NamedTextColor.GRAY));
                new MarketGUI(plugin, player, category, search).open(player);
            }
        } else {
            if (slot == 45 || (slot == 49 && search.active())) {
                if (search.active()) {
                    openView(player, search.withQuery(null));
                } else {
                    new MarketGUI(plugin, player).open(player);
                }
            } else if (slot == 48 && search.hasPrevious()) {
                openView(player, search.previous());
            } else if (slot == 50) {
                List<MarketEntry> allItems;
                if (search.active()) {
                    allItems = search.filter(MarketItems.getItems(Category.ALL_ITEMS), entry -> entry.searchName);
                } else {
                    allItems = MarketItems.getItems(category);
                }

                allItems = allItems.stream().filter(entry -> !plugin.getMarketManager().isBlacklisted(entry.material))
                        .collect(java.util.stream.Collectors.toList());

                if (search.hasNext(allItems.size(), 45)) {
                    openView(player, search.next());
                }
            } else if (slot == 46) {
                promptSearch(player);
            } else if (slot == BulkBuyIcon.SLOT) {
                boolean bulk = plugin.getBulkBuyService().toggle(player);
                player.sendMessage(Component.text(bulk
                        ? "Bulk buying on: a plain tap buys " + plugin.getBulkBuyService().amount() + " at once."
                        : "Bulk buying off: a plain tap buys 1 at a time.",
                        bulk ? NamedTextColor.GREEN : NamedTextColor.GRAY));
                new MarketGUI(plugin, player, category, search).open(player);
            } else if (itemSlots.containsKey(slot)) {

                long now = System.currentTimeMillis();
                if (clickCooldowns.containsKey(player.getUniqueId())) {
                    long lastClick = clickCooldowns.get(player.getUniqueId());
                    if (now - lastClick < COOLDOWN_MS) {
                        return;
                    }
                }
                clickCooldowns.put(player.getUniqueId(), now);

                handleTransaction(player, itemSlots.get(slot), event.isLeftClick(), event.isShiftClick());
            }
        }
    }

    private void handleTransaction(Player player, MarketEntry entry, boolean isBuy, boolean isShift) {
        // Bulk mode (F2) makes a plain tap buy the stack, and shift-click still does.
        boolean bulk = isShift || plugin.getBulkBuyService().isBulkMode(player);
        int amount = bulk ? plugin.getBulkBuyService().amount() : 1;

        BigDecimal unitPrice;
        String currency;
        if (entry.material == Material.SPAWNER && entry.customName != null) {
            unitPrice = plugin.getMarketManager().getBuyPrice(plugin.getMarketManager().entryKey(entry));
            currency = plugin.getMarketManager().getCurrency(plugin.getMarketManager().entryKey(entry));
        } else {
            unitPrice = plugin.getMarketManager().getBuyPrice(entry.material);
            currency = plugin.getMarketManager().getCurrency(entry.material);
        }

        if (!isBuy) {
            if (entry.material == Material.SPAWNER && entry.customName != null) {
                unitPrice = plugin.getMarketManager().getSellPrice(plugin.getMarketManager().entryKey(entry));
            } else {
                unitPrice = plugin.getMarketManager().getSellPrice(entry.material);
            }
        }

        if (unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
            player.sendMessage(Component.text("This action is disabled for this item.", NamedTextColor.RED));
            return;
        }

        BigDecimal totalPrice = unitPrice.multiply(BigDecimal.valueOf(amount));

        if (isBuy) {
            ItemStack item;
            if (entry.material == Material.SPAWNER && entry.customName != null) {
                item = new ItemStack(Material.SPAWNER);
                BlockStateMeta meta = (BlockStateMeta) item.getItemMeta();
                CreatureSpawner spawner = (CreatureSpawner) meta.getBlockState();
                String mobName = entry.customName.replace(" Spawner", "").toUpperCase().replace(" ", "_");
                try {
                    spawner.setSpawnedType(EntityType.valueOf(mobName));
                } catch (Exception ignored) {
                }
                meta.setBlockState(spawner);
                meta.displayName(Component.text(entry.customName, NamedTextColor.AQUA));
                item.setItemMeta(meta);
            } else if (entry.material == Material.ENCHANTED_BOOK && entry.customName != null) {
                item = com.aureleconomy.market.MarketItems.createEnchantedBook(entry.customName);
            } else {
                item = new ItemStack(entry.material);
            }
            item.setAmount(amount);

            if (com.aureleconomy.utils.InventoryUtils.hasSpace(player.getInventory(), item, amount)) {
                if (plugin.getEconomyManager().withdrawIfSufficient(player, totalPrice, currency,
                    LedgerReason.MARKET_BUY, null, null)) {
                    player.getInventory().addItem(item);

                    String key = plugin.getMarketManager().entryKey(entry);
                    plugin.getMarketManager().onTransaction(key, true, amount);

                    player.sendMessage(Component.text(
                            "Bought " + amount + "x "
                                    + (entry.customName != null ? entry.customName : entry.material.name()),
                            NamedTextColor.GREEN));

                    plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                        if (player.getOpenInventory().getTopInventory().getHolder() instanceof MarketGUI) {
                            refresh();
                            player.updateInventory();
                        }
                    }, 1L);

                    if (plugin.getCloudSync() != null) {
                        plugin.getCloudSync().updatePlayerBalance(player);
                    }
                } else {
                    player.sendMessage(Component.text("Insufficient funds!", NamedTextColor.RED));
                }
            } else {
                player.sendMessage(Component.text("Not enough space in inventory.", NamedTextColor.RED));
            }
        } else {
            player.sendMessage(Component.text("Selling via Market is disabled. Use /sell.", NamedTextColor.RED));
        }
    }

    public void open(Player player) {
        player.openInventory(inventory);
    }

    private void promptSearch(Player player) {
        player.closeInventory();
        player.sendMessage(
                Component.text("Type your search query in chat (or type 'cancel' to abort):", NamedTextColor.AQUA));
        plugin.getChatPromptManager().prompt(player, (input) -> {
            if (input.equalsIgnoreCase("cancel")) {
                open(player);
                return;
            }
            openView(player, search.withQuery(input));
        });
    }

    private void openView(Player player, GuiSearchView view) {
        new MarketGUI(plugin, player, category, view).open(player);
    }

    public void refresh() {
        inventory.clear();
        if (search.active()) {
            setupSearch();
        } else if (category == null) {
            setupCategories();
        } else {
            setupItems();
        }
    }
}
