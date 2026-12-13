package com.aureleconomy.commands;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.auction.AuctionItem;
import com.aureleconomy.economy.MoneyFormat;
import com.aureleconomy.gui.AuctionGUI;
import com.aureleconomy.utils.PriceParser;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;
import org.bukkit.command.TabExecutor;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class AuctionCommand implements TabExecutor {

 private final AurelEconomy plugin;

 public AuctionCommand(AurelEconomy plugin) {
 this.plugin = plugin;
 }

 @Override
 public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
 @NotNull String[] args) {
 if (!(sender instanceof Player player)) {
 sender.sendMessage(Component.text("Only players."));
 return true;
 }

 if (!player.hasPermission("aureleconomy.ah")) {
 player.sendMessage(
 Component.text("You do not have permission to use the Auction House.", NamedTextColor.RED));
 return true;
 }

 if (args.length == 0) {
 player.openInventory(new AuctionGUI(plugin, player, false).getInventory());
 return true;
 }

 String sub = args[0].toLowerCase();

 if (sub.equals("collect")) {
 player.openInventory(new AuctionGUI(plugin, player, true).getInventory());
 return true;
 }

 if (sub.equals("offers")) {
 new com.aureleconomy.gui.OffersGUI(plugin, player).open();
 return true;
 }

 if (sub.equals("search")) {
 if (args.length < 2) {
 player.sendMessage(Component.text("Usage: /ah search <query>", NamedTextColor.RED));
 return true;
 }
 StringBuilder query = new StringBuilder();
 for (int i = 1; i < args.length; i++) {
 query.append(args[i]).append(" ");
 }
 String searchStr = query.toString().trim();
 new AuctionGUI(plugin, player, false,
 com.aureleconomy.gui.GuiSearchView.of(searchStr)).open();
 return true;
 }

 if (sub.equals("offer")) {
 if (args.length < 3) {
 player.sendMessage(Component.text("Usage: /ah offer <id> <amount>", NamedTextColor.RED));
 return true;
 }
 try {
 int id = Integer.parseInt(args[1]);
 PriceParser.Parsed parsed = PriceParser.parse(args[2], plugin);
 if (!parsed.ok()) {
 player.sendMessage(Component.text(parsed.rejection().message(), NamedTextColor.RED));
 return true;
 }
 AuctionItem ai = plugin.getAuctionManager().getAuctionById(id);
 if (ai == null) {
 player.sendMessage(Component.text("Auction not found.", NamedTextColor.RED));
 return true;
 }
 plugin.getAuctionManager().makeOffer(ai, player, parsed.amount());
 } catch (NumberFormatException e) {
 player.sendMessage(Component.text("Invalid ID or amount.", NamedTextColor.RED));
 }
 return true;
 }

 if (sub.equals("sell") || sub.equals("bin")) {
 if (args.length < 2) {
 player.sendMessage(Component.text("Usage: /ah " + sub + " <price>", NamedTextColor.RED));
 return true;
 }

 ItemStack item = player.getInventory().getItemInMainHand();
 if (item == null || item.getType() == Material.AIR) {
 player.sendMessage(Component.text("You must hold an item.", NamedTextColor.RED));
 return true;
 }

 if (plugin.getMarketManager().isBlacklisted(item.getType())) {
 player.sendMessage(Component.text("This item is blacklisted.", NamedTextColor.RED));
 return true;
 }

 PriceParser.Parsed parsedPrice = PriceParser.parse(args[1], plugin);
 if (!parsedPrice.ok()) {
 player.sendMessage(Component.text(parsedPrice.rejection().message(), NamedTextColor.RED));
 return true;
 }
 BigDecimal price = parsedPrice.amount();

 if (price.compareTo(BigDecimal.ZERO) <= 0) {
 player.sendMessage(Component.text("Price must be positive.", NamedTextColor.RED));
 return true;
 }

 long durationMillis = plugin.getConfig().getLong("auction-house.default-duration", 86400) * 1000;
 String currency = plugin.getEconomyManager().getDefaultCurrency();

 if (args.length == 3) {
 if (plugin.getConfig().getConfigurationSection("economy.currencies") != null && plugin.getConfig().getConfigurationSection("economy.currencies").contains(args[2])) {
 currency = args[2];
 } else {
 durationMillis = parseDuration(args[2]);
 if (durationMillis == -1) {
 player.sendMessage(
 Component.text("Invalid duration (e.g., 1h, 7d, 1y). Max 1 year.", NamedTextColor.RED));
 return true;
 }
 }
 } else if (args.length >= 4) {
 durationMillis = parseDuration(args[2]);
 if (durationMillis == -1) {
 player.sendMessage(
 Component.text("Invalid duration (e.g., 1h, 7d). Max 1 year.", NamedTextColor.RED));
 return true;
 }
 currency = args[3];
 var currencies = plugin.getConfig().getConfigurationSection("economy.currencies");
 if (currencies == null || !currencies.contains(currency)) {
 player.sendMessage(Component.text("Invalid currency: " + currency, NamedTextColor.RED));
 return true;
 }
 }

 BigDecimal feeRate = BigDecimal.valueOf(plugin.getConfig().getDouble("auction-house.listing-fee-percent", 2.0)).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
 BigDecimal days = BigDecimal.valueOf(durationMillis).divide(BigDecimal.valueOf(86400000L), 4, RoundingMode.HALF_UP);
 BigDecimal scalingMultiplier = BigDecimal.ONE.add(days.subtract(BigDecimal.ONE).max(BigDecimal.ZERO).multiply(BigDecimal.valueOf(0.05)));
 BigDecimal feeAmount = MoneyFormat.normalize(price.multiply(feeRate).multiply(scalingMultiplier));

 if (!plugin.getEconomyManager().has(player, feeAmount, currency)) {
 player.sendMessage(
 Component.text(
 "You cannot afford the listing fee of "
 + plugin.getEconomyManager().getFormattedWithSymbol(feeAmount, currency),
 NamedTextColor.RED));
 return true;
 }

 // M20: the fee debit is the authority. A refused debit means the fee was not
 // charged, so the item is not listed either: the seller would get a free
 // listing and the server would lose the fee.
 boolean feePaid = plugin.getEconomyManager().withdraw(player, feeAmount, currency);
 if (!feePaid) {
 player.sendMessage(Component.text("The listing fee could not be charged, so the item was not listed.",
 NamedTextColor.RED));
 return true;
 }
 boolean isBin = sub.equals("bin");
 AuctionItem.PurchaseMode purchaseMode = AuctionItem.PurchaseMode.valueOf(
 plugin.getConfig().getString("auction-house.purchase-mode", "STACK").toUpperCase());

// The item stays in the player's hand until the insert is confirmed. Taking
  // it here meant a failed insert destroyed the stack with no listing to
  // collect from (issue #33).
  ItemStack toList = item.clone();
  final String listingCurrency = currency;
  final BigDecimal listingFee = feeAmount;
  plugin.getAuctionManager().listAuction(player.getUniqueId(), toList, price, currency, isBin,
  durationMillis,
  feeAmount, purchaseMode, (listed) -> {
  if (listed == null) {
  // M20: a refused refund is not a refund. The player is told the truth and
  // the amount is logged, so an operator can return it by hand.
  boolean refunded = plugin.getEconomyManager().deposit(player, listingFee, listingCurrency);
  if (refunded) {
  player.sendMessage(
  Component.text("Could not list the item. Your item was not taken and your listing fee has been refunded.",
  NamedTextColor.RED));
  } else {
  plugin.getComponentLogger().error("The listing of " + listingFee + " " + listingCurrency + " for "
  + player.getName() + " failed and the fee refund was refused. The money is still held and has to be "
  + "returned by hand.");
  player.sendMessage(
  Component.text("Could not list the item. Your item was not taken, but the listing fee could not be "
  + "refunded. An admin has to return it.", NamedTextColor.RED));
  }
  return;
  }
  com.aureleconomy.utils.InventoryUtils.clearMainHandIfSimilar(player, toList);
  player.sendMessage(
  Component.text("Item listed for " + plugin.getEconomyManager().getFormattedWithSymbol(price, listingCurrency) + " (Fee: " + plugin.getEconomyManager().getFormattedWithSymbol(listingFee, listingCurrency) + ")",
  NamedTextColor.GREEN));
  });
  }

 return true;
 }

 private long parseDuration(String input) {
 try {
 long value = Long.parseLong(input.substring(0, input.length() - 1));
 char unit = input.toLowerCase().charAt(input.length() - 1);
 long millis = switch (unit) {
 case 'h' -> value * 3600000L;
 case 'd' -> value * 86400000L;
 case 'y' -> value * 31536000000L;
 default -> -1;
 };

 if (millis > 31536000000L)
 return -1;
 return millis;
 } catch (Exception e) {
 return -1;
 }
 }

 @Override
 public List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
 @NotNull String[] args) {
 if (args.length == 1) {
 List<String> subcommands = List.of("collect", "offers", "offer", "sell", "bid", "cancel", "search");
 List<String> completions = new ArrayList<>();
 for (String sub : subcommands) {
 if (sub.toLowerCase().startsWith(args[0].toLowerCase())) {
 completions.add(sub);
 }
 }
 return completions;
 }
 return Collections.emptyList();
 }
}
