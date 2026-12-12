package com.aureleconomy.gui;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.market.BulkBuyService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.ArrayList;
import java.util.List;

/**
 * The item that switches bulk buying on and off (F2).
 *
 * <p>Both market windows show it in the same corner, so a player who learned
 * it in one window finds it in the other.
 */
public final class BulkBuyIcon {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    /** The corner slot of the 54 slot windows. */
    public static final int SLOT = 52;

    /** The corner slot of the 27 slot category window. */
    public static final int CATEGORY_SLOT = 26;

    private BulkBuyIcon() {
    }

    /**
     * The toggle item, showing what a plain tap buys right now.
     */
    public static ItemStack build(AurelEconomy plugin, Player player) {
        BulkBuyService service = plugin.getBulkBuyService();
        boolean bulk = service.isBulkMode(player);
        int amount = service.amount();

        ItemStack icon = new ItemStack(Material.COMPARATOR);
        ItemMeta meta = icon.getItemMeta();
        meta.displayName(MM.deserialize("<gold><bold>Buy amount: "
                + (bulk ? amount : 1) + " / " + amount + "</bold></gold>")
                .decoration(TextDecoration.ITALIC, false));

        List<Component> lore = new ArrayList<>();
        lore.add(MM.deserialize("<gray>" + (bulk
                ? "A plain tap buys " + amount + " at once."
                : "A plain tap buys one at a time.") + "</gray>")
                .decoration(TextDecoration.ITALIC, false));
        if (service.isAutoDetected(player)) {
            lore.add(MM.deserialize("<aqua>auto: mobile detected ("
                    + service.detectedDeviceOs(player) + ")</aqua>")
                    .decoration(TextDecoration.ITALIC, false));
        }
        lore.add(MM.deserialize("<yellow>Click to toggle</yellow>")
                .decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);

        icon.setItemMeta(meta);
        return icon;
    }
}
