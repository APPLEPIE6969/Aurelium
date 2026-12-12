package com.aureleconomy.commands;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.economy.LedgerService;
import com.aureleconomy.economy.MoneyFormat;
import com.aureleconomy.utils.PriceParser;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class EconomyCommand implements CommandExecutor, TabCompleter {

 private final AurelEconomy plugin;
 private final MiniMessage mm = MiniMessage.miniMessage();

 public EconomyCommand(AurelEconomy plugin) {
 this.plugin = plugin;
 }

 private boolean isValidCurrency(String currency) {
 org.bukkit.configuration.ConfigurationSection section = plugin.getConfig().getConfigurationSection("economy.currencies");
 if (section == null) {
  // currencies section missing - fall back to first available currency
 return currency.equals(plugin.getEconomyManager().getDefaultCurrency());
 }
 return section.contains(currency);
 }

 @Override
 public boolean onCommand(@NotNull CommandSender sender, @NotNull Command command, @NotNull String label,
 @NotNull String[] args) {
 try {
 if (label.equalsIgnoreCase("bal") || label.equalsIgnoreCase("balance") || label.equalsIgnoreCase("money")) {
 handleBalance(sender, args);
 return true;
 }

 if (label.equalsIgnoreCase("pay")) {
 handlePay(sender, args);
 return true;
 }

 if (label.equalsIgnoreCase("eco")) {
 handleEco(sender, args);
 return true;
 }

 return false;
 } catch (Exception e) {
 plugin.getComponentLogger().error("Unhandled exception in EconomyCommand for /" + label, e);
 sender.sendMessage(Component.text("An internal error occurred in /" + label + ": " + e.getClass().getSimpleName(), NamedTextColor.RED));
 return true;
 }
 }

 private void handleBalance(CommandSender sender, String[] args) {
 if (!sender.hasPermission("aureleconomy.bal")) {
 sender.sendMessage(Component.text("No permission.", NamedTextColor.RED));
 return;
 }

 String targetName;
 String currencyParam = null;

 if (args.length == 0) {
 if (!(sender instanceof Player)) {
 sender.sendMessage(Component.text("Console must specify a player."));
 return;
 }
 targetName = sender.getName();
 } else if (args.length == 1) {
 if (isValidCurrency(args[0])) {
 if (!(sender instanceof Player)) {
 sender.sendMessage(Component.text("Console must specify a player."));
 return;
 }
 targetName = sender.getName();
 currencyParam = args[0];
 } else {
 targetName = args[0];
 }
 } else {
 targetName = args[0];
 currencyParam = args[1];
 }

 final String finalCurrency = currencyParam != null ? currencyParam
 : plugin.getEconomyManager().getDefaultCurrency();

 sender.sendMessage(Component.text("Checking balance...", NamedTextColor.GRAY));

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try {
 OfflinePlayer target = Bukkit.getOfflinePlayer(targetName);
 BigDecimal bal = plugin.getEconomyManager().getBalance(target, finalCurrency);
 String prefix = plugin.getConfig().getString("prefix", "<gold>[AurelEconomy] <gray>");

 Bukkit.getScheduler().runTask(plugin, () -> {
 try {
 String formatted = plugin.getEconomyManager().format(bal, finalCurrency);
 String symbol = plugin.getEconomyManager().getCurrencySymbol(finalCurrency);
 if (sender instanceof Player p && target.getUniqueId().equals(p.getUniqueId())) {
 String msg = plugin.getConfig().getString("economy.balance",
 "Balance (%currency%): %amount%%symbol%");
 sender.sendMessage(mm.deserialize(prefix + msg
 .replace("%currency%", finalCurrency)
 .replace("%amount%", formatted)
 .replace("%symbol%", symbol)));
 } else {
 String msg = plugin.getConfig().getString("economy.balance-other",
 "Balance of %player% (%currency%): %amount%%symbol%");
 sender.sendMessage(mm.deserialize(prefix + msg
 .replace("%player%", target.getName() != null ? target.getName() : targetName)
 .replace("%currency%", finalCurrency)
 .replace("%amount%", formatted)
 .replace("%symbol%", symbol)));
 }
 } catch (Exception e) {
 plugin.getComponentLogger().error("Error displaying balance", e);
 sender.sendMessage(Component.text("An error occurred while retrieving balance.", NamedTextColor.RED));
 }
 });
 } catch (Exception e) {
 plugin.getComponentLogger().error("Error loading balance", e);
 Bukkit.getScheduler().runTask(plugin, () ->
 sender.sendMessage(Component.text("An error occurred while retrieving balance.", NamedTextColor.RED)));
 }
 });
 }

 private void handlePay(CommandSender sender, String[] args) {
 if (!(sender instanceof Player player)) {
 sender.sendMessage(Component.text("Only players can pay."));
 return;
 }

 if (!player.hasPermission("aureleconomy.pay")) {
 player.sendMessage(Component.text("You do not have permission to pay other players.", NamedTextColor.RED));
 return;
 }

 if (args.length < 2) {
 player.sendMessage(Component.text("Usage: /pay <player> <amount> [currency]"));
 return;
 }

 PriceParser.Parsed parsedAmount = PriceParser.parse(args[1], plugin);
 if (!parsedAmount.ok()) {
 player.sendMessage(Component.text(parsedAmount.rejection().message(), NamedTextColor.RED));
 return;
 }
 BigDecimal amount = parsedAmount.amount();

 if (amount.compareTo(BigDecimal.ZERO) <= 0) {
 player.sendMessage(Component.text("Amount must be positive.", NamedTextColor.RED));
 return;
 }

 String currency = (args.length >= 3) ? args[2] : plugin.getEconomyManager().getDefaultCurrency();
 if (!isValidCurrency(currency)) {
 player.sendMessage(Component.text("Invalid currency: " + currency, NamedTextColor.RED));
 return;
 }

 String targetName = args[0];
 player.sendMessage(Component.text("Processing payment...", NamedTextColor.GRAY));

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try {
 OfflinePlayer target = Bukkit.getOfflinePlayer(targetName);

 if (target.getUniqueId().equals(player.getUniqueId())) {
 Bukkit.getScheduler().runTask(plugin,
 () -> player.sendMessage(Component.text("You cannot pay yourself.", NamedTextColor.RED)));
 return;
 }

 Bukkit.getScheduler().runTask(plugin, () -> {
 try {
 // C3: one transfer, not a balance check followed by an unchecked withdraw and
 // an unconditional deposit. transfer() moves both legs in one transaction or
 // neither, so a balance that changed after it was read can no longer pay
 // somebody with money that was never taken from the payer.
 if (!plugin.getEconomyManager().transfer(player, target, amount, currency, LedgerReason.PAY)) {
 // Nothing moved and nothing is half-done. An empty balance and a database
 // fault both land here, and transfer() reports both as false (fixplan C1
 // note 3), so both are named as insufficient funds.
 player.sendMessage(Component.text("Insufficient funds.", NamedTextColor.RED));
 return;
 }
 String formatted = plugin.getEconomyManager().format(amount, currency);
 String symbol = plugin.getEconomyManager().getCurrencySymbol(currency);

 String payMsg = plugin.getConfig().getString("economy.paid",
 "<green>You paid <white>%player% <yellow>%amount%%symbol%")
 .replace("%player%", target.getName() != null ? target.getName() : targetName)
 .replace("%amount%", formatted)
 .replace("%symbol%", symbol)
 .replace("%currency%", currency);
 player.sendMessage(mm.deserialize(payMsg));

 if (target.isOnline()) {
 Player op = target.getPlayer();
 if (op != null) {
 String recvMsg = plugin.getConfig().getString("economy.received",
 "<green>You received <yellow>%amount%%symbol% <green>from <white>%player%")
 .replace("%player%", player.getName())
 .replace("%amount%", formatted)
 .replace("%symbol%", symbol)
 .replace("%currency%", currency);
 op.sendMessage(mm.deserialize(recvMsg));
 }
 }
 } catch (Exception e) {
 plugin.getComponentLogger().error("Error processing payment", e);
 player.sendMessage(Component.text("An error occurred while processing payment.", NamedTextColor.RED));
 }
 });
 } catch (Exception e) {
 plugin.getComponentLogger().error("Error looking up player for payment", e);
 Bukkit.getScheduler().runTask(plugin,
 () -> player.sendMessage(Component.text("An error occurred while processing payment.", NamedTextColor.RED)));
 }
 });
 }

 private void handleEco(CommandSender sender, String[] args) {
 if (!sender.hasPermission("aureleconomy.admin")) {
 sender.sendMessage(Component.text("No permission."));
 return;
 }

 if (args.length > 0 && args[0].equalsIgnoreCase("history")) {
 handleHistory(sender, args);
 return;
 }

 // F6: the price safety net. A price that ran away has no way back on its
 // own, so an admin can put the base price back or restore the table as it
 // was.
 if (args.length > 0 && args[0].equalsIgnoreCase("pricereset")) {
 handlePriceReset(sender, args);
 return;
 }
 if (args.length > 0 && args[0].equalsIgnoreCase("pricesnapshot")) {
 handlePriceSnapshot(sender);
 return;
 }
 if (args.length > 0 && args[0].equalsIgnoreCase("pricerestore")) {
 handlePriceRestore(sender);
 return;
 }

 if (args.length < 3) {
 sender.sendMessage(Component.text("Usage: /eco <give|take|set> <player> <amount> [currency] | /eco history <player> [page]"));
 return;
 }

 String action = args[0].toLowerCase();

 if (!action.equals("give") && !action.equals("take") && !action.equals("set")) {
 sender.sendMessage(Component.text("Unknown action: " + action + ". Use give, take, or set."));
 return;
 }

 PriceParser.Parsed parsedAmount = PriceParser.parse(args[2], plugin);
 if (!parsedAmount.ok()) {
 sender.sendMessage(Component.text(parsedAmount.rejection().message(), NamedTextColor.RED));
 return;
 }
 BigDecimal amount = parsedAmount.amount();
 if (amount.compareTo(BigDecimal.ZERO) <= 0) {
 sender.sendMessage(Component.text("Amount must be positive.", NamedTextColor.RED));
 return;
 }

 String currency = args.length >= 4 ? args[3] : plugin.getEconomyManager().getDefaultCurrency();
 if (!isValidCurrency(currency)) {
 sender.sendMessage(Component.text("Invalid currency: " + currency));
 return;
 }

 String targetName = args[1];

 // run all economy operations async to avoid blocking the main thread
 sender.sendMessage(Component.text("Processing...", NamedTextColor.GRAY));

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try {
 OfflinePlayer target = Bukkit.getOfflinePlayer(targetName);
 String displayName = target.getName() != null ? target.getName() : targetName;
 String prefix = plugin.getConfig().getString("prefix", "<gold>[AurelEconomy] <gray>");

 switch (action) {
 case "give":
 plugin.getEconomyManager().deposit(target, amount, currency, LedgerReason.ADMIN_GIVE, null, null);
 Bukkit.getScheduler().runTask(plugin, () ->
 sender.sendMessage(mm.deserialize(prefix +
 plugin.getConfig().getString("economy.admin-give", "Gave %player% %amount% (%currency%)")
 .replace("%player%", displayName)
 .replace("%currency%", currency)
 .replace("%amount%", plugin.getEconomyManager().format(amount, currency))
 .replace("%symbol%", plugin.getEconomyManager().getCurrencySymbol(currency)))));
 break;
 case "take":
 plugin.getEconomyManager().withdraw(target, amount, currency, LedgerReason.ADMIN_TAKE, null, null);
 Bukkit.getScheduler().runTask(plugin, () ->
 sender.sendMessage(mm.deserialize(prefix +
 plugin.getConfig().getString("economy.admin-take", "Took %amount% (%currency%) from %player%")
 .replace("%player%", displayName)
 .replace("%currency%", currency)
 .replace("%amount%", plugin.getEconomyManager().format(amount, currency))
 .replace("%symbol%", plugin.getEconomyManager().getCurrencySymbol(currency)))));
 break;
 case "set":
 plugin.getEconomyManager().setBalance(target, amount, currency);
 Bukkit.getScheduler().runTask(plugin, () ->
 sender.sendMessage(mm.deserialize(prefix +
 plugin.getConfig().getString("economy.admin-set", "Set balance of %player% to %amount% (%currency%)")
 .replace("%player%", displayName)
 .replace("%currency%", currency)
 .replace("%amount%", plugin.getEconomyManager().format(amount, currency))
 .replace("%symbol%", plugin.getEconomyManager().getCurrencySymbol(currency)))));
 break;
 }
 } catch (Exception e) {
 plugin.getComponentLogger().error("Error executing /eco " + action, e);
 Bukkit.getScheduler().runTask(plugin, () ->
 sender.sendMessage(Component.text("An error occurred while executing /eco " + action + ".", NamedTextColor.RED)));
 }
 });
 }

 /**
  * F6: puts the configured base price back for one entry or for all of them.
  *
  * <p>The message carries the price before and after for a single entry, so
  * the admin can see what changed without opening the config.
  */
 private void handlePriceReset(CommandSender sender, String[] args) {
 if (args.length < 2) {
 sender.sendMessage(Component.text("Usage: /eco pricereset <key|*>"));
 return;
 }
 String key = args[1];
 BigDecimal before = plugin.getMarketManager().getBuyPrice(key);
 int reset = plugin.getMarketManager().resetPrices(key);
 if (reset == 0) {
 sender.sendMessage(Component.text("No market entry matched " + key + ".", NamedTextColor.RED));
 return;
 }
 savePrices();
 if (reset == 1) {
 BigDecimal after = plugin.getMarketManager().getBuyPrice(key);
 sender.sendMessage(Component.text("Reset " + key + " from "
 + plugin.getEconomyManager().getFormattedWithSymbol(before, plugin.getEconomyManager().getDefaultCurrency())
 + " to "
 + plugin.getEconomyManager().getFormattedWithSymbol(after, plugin.getEconomyManager().getDefaultCurrency())
 + ".", NamedTextColor.GREEN));
 } else {
 sender.sendMessage(Component.text("Reset " + reset + " market prices to the configured base price.",
 NamedTextColor.GREEN));
 }
 }

 /** F6: writes the current price table to the snapshot file. */
 private void handlePriceSnapshot(CommandSender sender) {
 if (!plugin.getMarketManager().savePriceSnapshot()) {
 sender.sendMessage(Component.text("Could not write the price snapshot.", NamedTextColor.RED));
 return;
 }
 sender.sendMessage(Component.text("Price snapshot saved to "
 + com.aureleconomy.market.MarketManager.PRICE_SNAPSHOT_FILE + ".", NamedTextColor.GREEN));
 }

 /** F6: puts the price table back the way the snapshot has it. */
 private void handlePriceRestore(CommandSender sender) {
 int restored = plugin.getMarketManager().restorePriceSnapshot();
 if (restored < 0) {
 sender.sendMessage(Component.text("There is no price snapshot to restore.", NamedTextColor.RED));
 return;
 }
 savePrices();
 sender.sendMessage(Component.text("Restored " + restored + " market prices from the snapshot.",
 NamedTextColor.GREEN));
 }

 /** Saves the prices off the main thread: the config file is not small. */
 private void savePrices() {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> plugin.getMarketManager().persistPrices());
 }

 /**
  * F1: reads a player's money history out of the ledger.
  *
  * <p>The read happens off the main thread and the output is sent back on it, the
  * same shape {@code /eco give|take|set} already uses.
  */
 private void handleHistory(CommandSender sender, String[] args) {
  if (args.length < 2) {
  sender.sendMessage(Component.text("Usage: /eco history <player> [page]"));
  return;
  }

  int page;
  try {
  page = args.length >= 3 ? Math.max(1, Integer.parseInt(args[2])) : 1;
  } catch (NumberFormatException e) {
  sender.sendMessage(Component.text("Page must be a number.", NamedTextColor.RED));
  return;
  }

  String targetName = args[1];
  int requestedPage = page;

  if (plugin.getLedgerService() == null) {
  sender.sendMessage(Component.text("The ledger is not available.", NamedTextColor.RED));
  return;
  }

  sender.sendMessage(Component.text("Processing...", NamedTextColor.GRAY));

  Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
  try {
  OfflinePlayer target = Bukkit.getOfflinePlayer(targetName);
  String displayName = target.getName() != null ? target.getName() : targetName;
  List<LedgerService.Row> rows = plugin.getLedgerService().history(target.getUniqueId(), requestedPage);

  // Resolved off the main thread: a name lookup can hit the usercache or the
  // database, and the output is only built once it is back.
  java.util.Map<String, String> names = new java.util.HashMap<>();
  for (LedgerService.Row row : rows) {
  String counterparty = row.counterparty();
  if (counterparty != null && !names.containsKey(counterparty)) {
  OfflinePlayer other = Bukkit.getOfflinePlayer(java.util.UUID.fromString(counterparty));
  names.put(counterparty, other.getName() != null ? other.getName() : counterparty.substring(0, 8));
  }
  }

  Bukkit.getScheduler().runTask(plugin, () -> sendHistory(sender, displayName, requestedPage, rows, names));
  } catch (Exception e) {
  plugin.getComponentLogger().error("Could not read the ledger for " + targetName, e);
  Bukkit.getScheduler().runTask(plugin, () ->
  sender.sendMessage(Component.text("The ledger could not be read.", NamedTextColor.RED)));
  }
  });
 }

 /** Two decimals always, because a ledger row is money and "+10" reads like a count. */
 private String money(java.math.BigDecimal amount) {
  return MoneyFormat.plain(amount);
 }

 private void sendHistory(CommandSender sender, String displayName, int page,
  List<LedgerService.Row> rows, java.util.Map<String, String> names) {
  if (rows.isEmpty()) {
  sender.sendMessage(Component.text("No ledger rows for " + displayName
  + " on page " + page + ".", NamedTextColor.GRAY));
  return;
  }

  sender.sendMessage(Component.text(displayName + " - money history, page " + page, NamedTextColor.GOLD));
  java.time.format.DateTimeFormatter format = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
  for (LedgerService.Row row : rows) {
  boolean paid = row.amount().signum() < 0;
  StringBuilder line = new StringBuilder();
  line.append(format.format(java.time.Instant.ofEpochMilli(row.ts())
  .atZone(java.time.ZoneId.systemDefault())))
  .append("  ").append(row.type())
  .append("  ").append(paid ? "" : "+").append(money(row.amount()))
  .append(" ").append(row.currency());
  if (row.balanceAfter() != null) {
  line.append("  balance ").append(money(row.balanceAfter()));
  }
  if (row.counterparty() != null) {
  line.append("  with ").append(names.getOrDefault(row.counterparty(), row.counterparty()));
  }
  if (row.refId() != null) {
  line.append("  #").append(row.refId());
  }
  sender.sendMessage(Component.text(line.toString(), paid ? NamedTextColor.RED : NamedTextColor.GREEN));
  }
 }

 @Override
 public @Nullable List<String> onTabComplete(@NotNull CommandSender sender, @NotNull Command command,
 @NotNull String label, @NotNull String[] args) {
        org.bukkit.configuration.ConfigurationSection currencySection = plugin.getConfig().getConfigurationSection("economy.currencies");
 List<String> currencies = new ArrayList<>(
 currencySection != null ? currencySection.getKeys(false) : java.util.Set.of());

 if (label.equalsIgnoreCase("bal") || label.equalsIgnoreCase("balance") || label.equalsIgnoreCase("money")) {
 if (args.length == 1) {
 List<String> suggestions = new ArrayList<>(currencies);
 for (Player p : Bukkit.getOnlinePlayers()) {
 suggestions.add(p.getName());
 }
 return suggestions;
 }
 if (args.length == 2)
 return currencies;
 }

 if (label.equalsIgnoreCase("pay")) {
 if (args.length == 1)
 return null;
 if (args.length == 2)
 return Collections.emptyList();
 if (args.length == 3)
 return currencies;
 }

 if (label.equalsIgnoreCase("eco")) {
 if (args.length == 1)
 return List.of("give", "take", "set", "history", "pricereset", "pricesnapshot", "pricerestore");
 if (args.length == 2)
 return null;
 if (args.length == 3)
 return Collections.emptyList();
 if (args.length == 4)
 return currencies;
 }
 return Collections.emptyList();
 }
}
