package com.aureleconomy.auction;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.database.schema.AuctionPurchaseSchema;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.economy.MoneyFormat;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.Base64;
import java.sql.Connection;

public class AuctionManager {

 // loaded from config on init, no hardcoded fallback
   private String defaultCurrency;
 private static final String CONF_TAX_PERCENT = "auction-house.sales-tax-percent";
 private static final BigDecimal DEFAULT_TAX = new BigDecimal("5.0");
 private static final long TICK_MINUTE = 1200L;

 // Message Constants
 private static final String MSG_OUTBID = "You have been outbid on %s! Your bid of %s was refunded.";
 private static final String MSG_CANCEL_OWN = "You can only cancel your own auctions.";
 private static final String MSG_CANCEL_BIDS = "You cannot cancel an auction that has bids!";
 private static final String MSG_CANCEL_SUCCESS = "Auction cancelled.";
 private static final String MSG_CANCEL_REFUND = "Auction cancelled. Refunded %s of listing fee.";
 private static final String MSG_INV_FULL = "Your inventory is full! Collect your item in /ah collect.";
 private static final String MSG_ITEM_RETURNED = "The item has been returned to your inventory.";
 private static final String MSG_OFFER_OWN = "You cannot make an offer on your own item!";
 private static final String MSG_OFFER_LIMIT = "Your offer must be lower than the current price (use bidding for higher amounts).";
 private static final String MSG_OFFER_SENT = "Offer of %s sent to the seller!";
 private static final String MSG_NEW_OFFER = "You received a new offer of %s for your %s! View it with /ah offers";
 private static final String MSG_OFFER_ACCEPTED = "Offer accepted! You earned %s";
 private static final String MSG_OFFER_ACCEPTED_BIDDER = "Your offer for %s was accepted! Money removed and item delivered.";
 private static final String MSG_NO_FUNDS = "The bidder no longer has enough funds.";
 private static final String MSG_PARTIAL_PURCHASE = "Purchased %d of %d %s for %s";
 private static final String MSG_FULL_PURCHASE = "Purchased full stack of %d %s for %s";
 private static final String MSG_SELLER_PARTIAL = "Sold %d of %d %s for %s (buyer: %s)";
 private static final String MSG_SELLER_FULL = "Sold full stack of %d %s for %s (buyer: %s)";
 private static final String MSG_INVALID_QTY = "Invalid quantity. Must be between 1 and %d.";
 private static final String MSG_INSUFFICIENT_ITEMS = "Only %d items remaining in this listing.";
 private static final String MSG_MUST_USE_UNIT = "This listing is in STACK mode. Use direct purchase.";

 private final AurelEconomy plugin;
 private final List<com.aureleconomy.auction.AuctionItem> activeAuctions = new ArrayList<>();

 // M6: the bin used to be read from the database on every GUI rebuild, which the
 // one-second refresh task ran for as long as a bin was open. The snapshot is the
 // render source now; reads happen off the main thread and are handed back to it.
 private final java.util.Map<UUID, List<com.aureleconomy.auction.AuctionItem>> collectionBinCache =
  new java.util.concurrent.ConcurrentHashMap<>();
 private final java.util.Set<UUID> collectionBinLoading = java.util.concurrent.ConcurrentHashMap.newKeySet();

 public AuctionManager(AurelEconomy plugin) {
   this.plugin = plugin;
   this.defaultCurrency = plugin.getEconomyManager().getDefaultCurrency();
   loadAuctions();
   // H2: a purchase that was paid for but never handed over is finished here,
   // before the server takes its first order.
   recoverUnfinishedPurchases();
   startExpiryTask();
   }

 private void loadAuctions() {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT id, seller_uuid, item_data, price, currency, is_bin, expiration, highest_bidder_uuid, ended, collected, listing_fee, start_time, purchase_mode FROM auctions WHERE ended = 0")) {
 ResultSet rs = ps.executeQuery();
 while (rs.next()) {
 activeAuctions.add(mapResultSet(rs));
 }
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Failed to load active auctions", e);
 }
 }

 private com.aureleconomy.auction.AuctionItem mapResultSet(ResultSet rs) throws SQLException {
 String currency = rs.getString("currency");
 if (currency == null)
   currency = defaultCurrency;

 BigDecimal price = rs.getBigDecimal("price");
 if (price == null)
 price = BigDecimal.ZERO;

 BigDecimal listingFee = rs.getBigDecimal("listing_fee");
 if (listingFee == null)
 listingFee = BigDecimal.ZERO;

 String bidderUuid = rs.getString("highest_bidder_uuid");

 String modeStr = rs.getString("purchase_mode");
 AuctionItem.PurchaseMode mode = AuctionItem.PurchaseMode.STACK;
 if ("UNIT".equalsIgnoreCase(modeStr)) {
 mode = AuctionItem.PurchaseMode.UNIT;
 }

 return new com.aureleconomy.auction.AuctionItem.Builder()
 .id(rs.getInt("id"))
 .seller(UUID.fromString(rs.getString("seller_uuid")))
 .item(itemFromBase64(rs.getString("item_data")))
 .price(price)
 .currency(currency)
 .isBin(rs.getBoolean("is_bin"))
 .expiration(rs.getLong("expiration"))
 .listingFee(listingFee)
 .startTime(rs.getLong("start_time"))
 .purchaseMode(mode)
 .highestBidder(bidderUuid != null ? UUID.fromString(bidderUuid) : null)
 .ended(rs.getBoolean("ended"))
 .collected(rs.getBoolean("collected"))
 .build();
 }

 public void listAuction(UUID seller, ItemStack item, BigDecimal price, String currency, boolean isBin,
 long durationMillis, BigDecimal listingFee, AuctionItem.PurchaseMode purchaseMode) {
 listAuction(seller, item, price, currency, isBin, durationMillis, listingFee, purchaseMode, null);
 }

 /**
  * Persists a listing on an async task.
  *
  * <p>{@code onListed} is invoked back on the main thread once the listing is in
  * {@link #activeAuctions} (success) or the insert failed (null), so callers can
  * rebuild GUI state that depends on the new listing existing in memory.
  */
 public void listAuction(UUID seller, ItemStack item, BigDecimal price, String currency, boolean isBin,
 long durationMillis, BigDecimal listingFee, AuctionItem.PurchaseMode purchaseMode,
 Consumer<com.aureleconomy.auction.AuctionItem> onListed) {
 // A custom item switched off in /customitems must not reach the auction
 // house either. The caller already treats a null callback as "listing
 // failed" and refunds the fee, so this reuses that path (H7).
 com.aureleconomy.scanner.CustomItemRegistry registry = plugin.getCustomItemRegistry();
 if (registry != null && registry.isDisabledCustomItem(item)) {
 runOnMainThread(null, onListed);
 return;
 }

 long now = System.currentTimeMillis();
 long expiration = now + durationMillis;

Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
  com.aureleconomy.auction.AuctionItem created = null;
  // Hold the shared write lock for the whole insert. EconomyManager and
  // CustomItemRegistry already synchronize on this monitor; without it a
  // concurrent balance write can make this INSERT throw and lose the listing.
  synchronized (plugin.getDatabaseManager().getWriteLock()) {
  try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement(
  "INSERT INTO auctions (seller_uuid, item_data, price, currency, is_bin, expiration, listing_fee, start_time, purchase_mode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
  java.sql.Statement.RETURN_GENERATED_KEYS)) {
  ps.setString(1, seller.toString());
  ps.setString(2, itemToBase64(item));
  ps.setBigDecimal(3, price);
  ps.setString(4, currency);
  ps.setBoolean(5, isBin);
  ps.setLong(6, expiration);
  ps.setBigDecimal(7, listingFee);
  ps.setLong(8, now);
  ps.setString(9, purchaseMode.name());
  ps.executeUpdate();

  ResultSet rs = ps.getGeneratedKeys();
  if (!rs.next()) {
   throw new SQLException("No generated key returned for the new auction");
  }

  int id = rs.getInt(1);
  created = new com.aureleconomy.auction.AuctionItem.Builder()
  .id(id).seller(seller).item(item).price(price).currency(currency)
  .isBin(isBin).expiration(expiration).listingFee(listingFee)
  .startTime(now).purchaseMode(purchaseMode).build();

  synchronized (activeAuctions) {
  activeAuctions.add(created);
  }
  } catch (Exception e) {
  // Deliberately broad: getConnection() can hand back null after a failed
  // reconnect, which throws NullPointerException rather than SQLException.
  // Callers only take the player's item once this reports success, so a
  // failure here must always reach onListed as null.
  plugin.getComponentLogger().error("Database error while listing auction", e);
  created = null;
  }
  }
  runOnMainThread(created, onListed);
  });
  }

 /** Bounces a {@link #listAuction} completion callback back onto the main thread. */
 private void runOnMainThread(com.aureleconomy.auction.AuctionItem listed,
 Consumer<com.aureleconomy.auction.AuctionItem> onListed) {
 if (!plugin.isEnabled())
  return;
 Bukkit.getScheduler().runTask(plugin, () -> {
 if (onListed != null) onListed.accept(listed);
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 });
 }

 /**
  * Places a bid, charging for it before the bid is committed.
  *
  * <p>C1: this method used to verify funds with a cache read and never charge the
  * new bidder at all, so every winner collected their item for free, every
  * outbid player was refunded money they never spent, and the seller was paid out
  * of nothing. The charge lives here now, through the honest money API, and the
  * outcome is returned so no caller can announce a bid the database refused.
  *
  * <p>The whole decision is one critical section per auction. The refund has to
  * return exactly the bid this bid displaced, and two bidders reading the same
  * "previous bidder" would both refund them.
  *
  * @return what happened; only {@link BidResult#SUCCESS} commits anything
  */
 public BidResult bid(com.aureleconomy.auction.AuctionItem auction, UUID bidder, BigDecimal amount) {
 String currency = auction.getCurrency();

 final String cachedDisplayName = getItemDisplayName(auction.getItem());

 synchronized (auction) {
 UUID previousBidder = auction.getHighestBidder();
 BigDecimal previousPrice = auction.getPrice();

 // Refused here rather than at the database, so a bid that cannot win never
 // costs the bidder a charge it would only have to hand back.
 if (previousBidder != null && previousPrice.compareTo(amount) >= 0) {
 return BidResult.OUTBID;
 }

 // The guarded UPDATE inside withdraw() is the sole authority on whether the
 // bidder can pay. A refused charge means nothing has changed anywhere, so
 // there is nothing to undo and no caller may proceed as if it had.
 if (!plugin.getEconomyManager().withdraw(Bukkit.getOfflinePlayer(bidder), amount, currency,
   LedgerReason.BID, String.valueOf(auction.getId()), null)) {
 return BidResult.INSUFFICIENT_FUNDS;
 }

 int affectedRows;
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET highest_bidder_uuid = ?, price = ? WHERE id = ? AND (price < ? OR highest_bidder_uuid IS NULL)")) {
 ps.setString(1, bidder.toString());
 ps.setBigDecimal(2, amount);
 ps.setInt(3, auction.getId());
 ps.setBigDecimal(4, amount);

 affectedRows = ps.executeUpdate();
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error during bidding", e);
 affectedRows = -1;
 }

 if (affectedRows <= 0) {
 // Either the row moved under us, which only a writer outside this JVM can
 // do now that the decision is serialised above, or the update failed. Hand
 // the charge back: a bid that did not take the row must not cost anything.
 refund(auction, bidder, amount, currency, cachedDisplayName);
 return affectedRows < 0 ? BidResult.ERROR : BidResult.OUTBID;
 }

 auction.setPrice(amount);
 auction.setHighestBidder(bidder);

 if (previousBidder != null) {
 // After the bid is committed, never before: refunding first would pay a
 // bidder that this bid then failed to displace.
 refund(auction, previousBidder, previousPrice, currency, cachedDisplayName);
 Player prev = Bukkit.getPlayer(previousBidder);
 if (prev != null) {
 String formatted = plugin.getEconomyManager().getFormattedWithSymbol(previousPrice, currency);
 prev.sendMessage(Component.text(String.format(MSG_OUTBID, cachedDisplayName, formatted), NamedTextColor.YELLOW));
 }
 }
 }

 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 return BidResult.SUCCESS;
 }

 /**
  * Returns money a bid took and did not keep, naming the debt if even that
  * fails. A refund the database refuses has to leave a record somewhere: the
  * alternative is a silent burn of a player's money.
  */
 private void refund(com.aureleconomy.auction.AuctionItem auction, UUID playerId, BigDecimal amount, String currency, String cachedDisplayName) {
 if (plugin.getEconomyManager().deposit(Bukkit.getOfflinePlayer(playerId), amount, currency,
   LedgerReason.BID_REFUND, String.valueOf(auction.getId()), null)) {
 return;
 }
 plugin.getComponentLogger().error("Refund of " + amount + " " + currency + " to " + playerId
 + " failed while bidding on auction " + auction.getId() + "; recorded as an offline earning so it is not lost.");
 logOfflineEarning(playerId, amount, auction.getItem(), cachedDisplayName, currency);
 }

 /** What a bid did. Every caller has to handle all four; only SUCCESS commits anything. */
 public enum BidResult {
 /** The bid stands: the bidder was charged and the bid it displaced was refunded. */
 SUCCESS,
 /** The database refused the charge. The bidder cannot pay and nothing changed. */
 INSUFFICIENT_FUNDS,
 /** Someone else holds the auction at this price or higher. Nothing was charged. */
 OUTBID,
 /** The database could not be reached, or the row moved under us. Nothing was charged. */
 ERROR;

 /**
  * The line a player should see when their bid did not go through, or null when
  * it did. Kept with the result so the six call sites cannot each invent their
  * own wording for a refusal.
  */
 public String playerMessage() {
 return switch (this) {
 case SUCCESS -> null;
 case INSUFFICIENT_FUNDS -> "Insufficient funds!";
 case OUTBID -> "Your bid was too late! Someone else already bid higher.";
 case ERROR -> "Your bid could not be placed. Nothing was charged.";
 };
 }
 }

 /**
 * Purchase a specific quantity of items from a UNIT-mode listing.
 *
 * <p>H2: the money, the seller's share, the reduced stock and the purchase
 * marker move in one database transaction, and the item is handed over on the
 * thread that owns the inventory.
 *
 * <p>The purchase used to run entirely on an async task. It mutated the
 * buyer's inventory off the main thread, which Bukkit does not allow, and it
 * took the money before the listing said the stock was gone, so a database
 * failure in between sold the same items twice. Now the row is the authority:
 * a purchase that did not commit changed nothing, and a server that died after
 * the commit leaves a marker that says the buyer is owed the item. The
 * recovery at startup hands it over.
 *
 * @return the amount actually bought, or 0 when nothing was bought
 */
 public int purchaseUnits(com.aureleconomy.auction.AuctionItem auction, Player buyer, int quantity) {
 if (auction.getPurchaseMode() != AuctionItem.PurchaseMode.UNIT) {
 buyer.sendMessage(Component.text(MSG_MUST_USE_UNIT, NamedTextColor.RED));
 return 0;
 }

 if (auction.isEnded()) {
 buyer.sendMessage(Component.text("This auction has ended.", NamedTextColor.RED));
 return 0;
 }

 int available = auction.getAvailableQuantity();
 if (available <= 0) {
 buyer.sendMessage(Component.text("This listing has no items remaining.", NamedTextColor.RED));
 return 0;
 }

 quantity = Math.min(quantity, available);
 if (quantity <= 0) {
 buyer.sendMessage(Component.text("Invalid quantity.", NamedTextColor.RED));
 return 0;
 }

 final int finalQuantity = quantity;
 final String currency = auction.getCurrency();
 final BigDecimal unitPrice = auction.getPricePerUnit();
 final BigDecimal totalCost = MoneyFormat.normalize(unitPrice.multiply(BigDecimal.valueOf(finalQuantity)));
 final String purchaseId = "ap-" + UUID.randomUUID();

 if (!plugin.getEconomyManager().has(buyer, totalCost, currency)) {
 buyer.sendMessage(Component.text("You don't have enough %currency!".replace("%currency%", currency), NamedTextColor.RED));
 return 0;
 }

 BigDecimal taxRate = BigDecimal.valueOf(plugin.getConfig().getDouble(CONF_TAX_PERCENT, DEFAULT_TAX.doubleValue()))
 .divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP);
 BigDecimal tax = MoneyFormat.normalize(totalCost.multiply(taxRate));
 final BigDecimal payout = MoneyFormat.normalize(totalCost.subtract(tax));

 synchronized (auction) {
 // The stock is read again inside the lock, so two buyers cannot both take
 // the last item and the stack that is written back is the one that is left.
 int current = auction.getAvailableQuantity();
 if (current < finalQuantity) {
 buyer.sendMessage(Component.text(MSG_INSUFFICIENT_ITEMS.replace("%d", String.valueOf(current)), NamedTextColor.RED));
 return 0;
 }
 final int remaining = current - finalQuantity;

 final ItemStack purchased = auction.getItem().clone();
 purchased.setAmount(finalQuantity);
 final String itemData = itemToBase64(purchased);
 final OfflinePlayer seller = Bukkit.getOfflinePlayer(auction.getSeller());

 // One transaction: the buyer's money, the seller's share, the reduced stock
 // and the marker. Either all of it happened or none of it did, so a failure
 // cannot leave the money gone and the stock still on sale.
 boolean paid = plugin.getEconomyManager().moveWith(buyer, seller, totalCost, payout, currency,
 LedgerReason.AUCTION_BUY, LedgerReason.AUCTION_SALE, String.valueOf(auction.getId()), null, conn -> {
 reduceStock(conn, auction, remaining, unitPrice);
 writePurchaseMarker(conn, purchaseId, auction.getId(), buyer.getUniqueId(), itemData,
 finalQuantity, totalCost, currency);
 });

 if (!paid) {
 // The database refused the payment or the write. Nothing moved, so nothing is
 // owed and the listing still has all of its stock.
 buyer.sendMessage(Component.text("The purchase could not be completed.", NamedTextColor.RED));
 return 0;
 }

 // The in-memory listing follows the row.
 auction.getItem().setAmount(remaining);

 // The handover, on the thread that owns the inventory.
 handOverPurchase(new PurchaseHandover(purchaseId, auction, buyer, purchased, finalQuantity,
 current, remaining, totalCost, payout, currency));
 }

 return finalQuantity;
 }

 /**
 * Everything the handover needs, so the scheduled task carries the numbers it
 * was given rather than reading them back out of the listing (H2).
 */
 private static final class PurchaseHandover {
 final String purchaseId;
 final com.aureleconomy.auction.AuctionItem auction;
 final Player buyer;
 final ItemStack item;
 final int quantity;
 final int available;
 final int remaining;
 final BigDecimal totalCost;
 final BigDecimal payout;
 final String currency;

 PurchaseHandover(String purchaseId, com.aureleconomy.auction.AuctionItem auction, Player buyer,
 ItemStack item, int quantity, int available, int remaining, BigDecimal totalCost,
 BigDecimal payout, String currency) {
 this.purchaseId = purchaseId;
 this.auction = auction;
 this.buyer = buyer;
 this.item = item;
 this.quantity = quantity;
 this.available = available;
 this.remaining = remaining;
 this.totalCost = totalCost;
 this.payout = payout;
 this.currency = currency;
 }
 }

 /**
 * Hands the purchased stack to the buyer, on the main thread (H2).
 *
 * <p>Bukkit only lets the thread that owns a player touch its inventory, so
 * the handover is scheduled rather than run inline. The database has already
 * committed by then: the marker says the buyer is owed the item until the
 * handover finishes, and the recovery at startup finishes it if the server
 * died in between.
 */
 private void handOverPurchase(PurchaseHandover handover) {
 Runnable task = () -> {
 Player buyer = handover.buyer;
 if (com.aureleconomy.utils.InventoryUtils.hasSpace(buyer.getInventory(), handover.item,
 handover.quantity)) {
 buyer.getInventory().addItem(handover.item);
 // The item is in the buyer's hands. Until this lands the marker says the
 // buyer is still owed it, and the recovery would hand it over again.
 markPurchaseDelivered(handover.purchaseId);
 } else {
 // Give item via /ah collect
 deliverPurchaseToBin(handover.purchaseId, buyer.getUniqueId(), handover.item);
 buyer.sendMessage(Component.text("Your inventory was full! The item has been sent to /ah collect.", NamedTextColor.YELLOW));
 }

 String itemName = getItemDisplayName(handover.auction.getItem());
 String paid = plugin.getEconomyManager().getFormattedWithSymbol(handover.totalCost, handover.currency);
 // The partial and full messages take different arguments: the partial one
 // names the quantity bought and the quantity the listing held, the full one
 // names only the stack. Passing the partial arguments to both is what made
 // the count appear twice and pushed the price into the item name.
 String buyerMsg = handover.remaining > 0
 ? String.format(MSG_PARTIAL_PURCHASE, handover.quantity, handover.available, itemName, paid)
 : String.format(MSG_FULL_PURCHASE, handover.available, itemName, paid);
 buyer.sendMessage(Component.text(buyerMsg, NamedTextColor.GREEN));

 String earned = plugin.getEconomyManager().getFormattedWithSymbol(handover.payout, handover.currency);
 String sellerMsg = handover.remaining > 0
 ? String.format(MSG_SELLER_PARTIAL, handover.quantity, handover.available, itemName, earned, buyer.getName())
 : String.format(MSG_SELLER_FULL, handover.available, itemName, earned, buyer.getName());
 Player onlineSeller = Bukkit.getPlayer(handover.auction.getSeller());
 if (onlineSeller != null) {
 onlineSeller.sendMessage(Component.text(sellerMsg, NamedTextColor.GREEN));
 }

 if (handover.remaining <= 0) {
 endAuction(handover.auction);
 } else {
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 }
 };

 try {
 Bukkit.getScheduler().runTask(plugin, task);
 } catch (org.bukkit.plugin.IllegalPluginAccessException | IllegalStateException e) {
 // The server is shutting down, so the task will never run. The marker stays
 // CHARGED and the recovery at the next start hands the item over.
 plugin.getComponentLogger().error("Could not schedule the auction handover for purchase "
 + handover.purchaseId + "; the buyer stays owed the item", e);
 }
 }

 /**
 * Reduces the listing's stock in the row, inside the purchase transaction.
 *
 * <p>The row is the authority: it is written before anything is handed over,
 * so a crash after this point leaves the listing showing less stock, not more.
 */
 private void reduceStock(Connection conn, com.aureleconomy.auction.AuctionItem auction, int remaining,
 BigDecimal unitPrice) throws SQLException {
 ItemStack updatedStack = auction.getItem().clone();
 updatedStack.setAmount(remaining);
 try (PreparedStatement ps = conn.prepareStatement(
 "UPDATE auctions SET item_data = ?, price = ? WHERE id = ?")) {
 ps.setString(1, itemToBase64(updatedStack));
 ps.setBigDecimal(2, remaining > 0 ? unitPrice : BigDecimal.ZERO);
 ps.setInt(3, auction.getId());
 if (ps.executeUpdate() < 1) {
 // The listing is gone. A purchase cannot be committed against a row that is
 // not there, so the whole transaction is rolled back.
 throw new SQLException("The auction " + auction.getId() + " is no longer in the database");
 }
 }
 }

 /** Writes the marker that says this purchase has been paid for (H2). */
 private void writePurchaseMarker(Connection conn, String id, int auctionId, UUID buyer,
 String itemData, int amount, BigDecimal cost, String currency) throws SQLException {
 try (PreparedStatement ps = conn.prepareStatement(
 "INSERT INTO " + AuctionPurchaseSchema.TABLE_NAME
 + " (id, auction_id, buyer_uuid, item_data, amount, cost, currency, status, created_at)"
 + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
 ps.setString(1, id);
 ps.setInt(2, auctionId);
 ps.setString(3, buyer.toString());
 ps.setString(4, itemData);
 ps.setInt(5, amount);
 ps.setBigDecimal(6, cost);
 ps.setString(7, currency);
 ps.setString(8, AuctionPurchaseSchema.STATUS_CHARGED);
 ps.setLong(9, System.currentTimeMillis());
 ps.executeUpdate();
 }
 }

 /** Marks the purchase as handed over (H2). */
 private void markPurchaseDelivered(String purchaseId) {
 try (Connection conn = plugin.getDatabaseManager().getConnection()) {
 settlePurchase(conn, purchaseId);
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Could not mark the auction purchase " + purchaseId
 + " as delivered; the startup recovery may hand the item over twice", e);
 }
 }

 /** The write that says the buyer has the item (H2). */
 private void settlePurchase(Connection conn, String purchaseId) throws SQLException {
 try (PreparedStatement ps = conn.prepareStatement(
 "UPDATE " + AuctionPurchaseSchema.TABLE_NAME + " SET status = ? WHERE id = ?")) {
 ps.setString(1, AuctionPurchaseSchema.STATUS_DELIVERED);
 ps.setString(2, purchaseId);
 ps.executeUpdate();
 }
 }

 /**
 * Puts the item in the buyer's collection bin and settles the purchase in one
 * transaction (H2).
 *
 * <p>Both writes move together, so a crash cannot leave the marker saying the
 * buyer is owed an item that is already in the bin.
 */
 private void deliverPurchaseToBin(String purchaseId, UUID buyer, ItemStack item) {
 String itemData = itemToBase64(item);
 synchronized (plugin.getDatabaseManager().getWriteLock()) {
 try (Connection conn = plugin.getDatabaseManager().getConnection()) {
 boolean previousAutoCommit = true;
 try {
 previousAutoCommit = conn.getAutoCommit();
 conn.setAutoCommit(false);
 insertCollectionBinRow(conn, buyer, itemData);
 settlePurchase(conn, purchaseId);
 conn.commit();
 } catch (SQLException e) {
 try {
 conn.rollback();
 } catch (SQLException rollbackFailure) {
 plugin.getComponentLogger().error("Could not roll back a failed collection bin delivery", rollbackFailure);
 }
 plugin.getComponentLogger().error("Could not deliver the auction purchase " + purchaseId
 + " to the collection bin", e);
 } finally {
 try {
 conn.setAutoCommit(previousAutoCommit);
 } catch (SQLException restoreFailure) {
 plugin.getComponentLogger().error("Could not restore autocommit after a collection bin delivery", restoreFailure);
 }
 }
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Could not borrow a connection to deliver the auction purchase "
 + purchaseId + " to the collection bin", e);
 }
 }
 // The player's remembered bin no longer matches the table (M6).
 invalidateCollectionBin(buyer);
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 }

 /** The collection bin row itself, so every path writes the same row. */
 private void insertCollectionBinRow(Connection conn, UUID playerUUID, String itemData) throws SQLException {
 try (PreparedStatement ps = conn.prepareStatement(
 "INSERT INTO auctions (seller_uuid, item_data, price, currency, is_bin, expiration, listing_fee, start_time, ended, collected) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
 ps.setString(1, playerUUID.toString());
 ps.setString(2, itemData);
 ps.setBigDecimal(3, BigDecimal.ZERO);
 ps.setString(4, defaultCurrency);
 ps.setBoolean(5, true);
 ps.setLong(6, System.currentTimeMillis());
 ps.setBigDecimal(7, BigDecimal.ZERO);
 ps.setLong(8, System.currentTimeMillis());
 ps.setBoolean(9, true);
 ps.setBoolean(10, false);
 ps.executeUpdate();
 }
 }

 /** One unfinished purchase, read back from the marker table (H2). */
 private static final class PendingPurchase {
 final String id;
 final UUID buyer;
 final String itemData;

 PendingPurchase(String id, UUID buyer, String itemData) {
 this.id = id;
 this.buyer = buyer;
 this.itemData = itemData;
 }
 }

 /** The purchases a previous run paid for but did not finish (H2). */
 private List<PendingPurchase> readUnfinishedPurchases() {
 List<PendingPurchase> pending = new ArrayList<>();
 try (Connection conn = plugin.getDatabaseManager().getConnection();
 PreparedStatement ps = conn.prepareStatement(
 "SELECT id, buyer_uuid, item_data FROM " + AuctionPurchaseSchema.TABLE_NAME
 + " WHERE status = ?")) {
 ps.setString(1, AuctionPurchaseSchema.STATUS_CHARGED);
 try (ResultSet rs = ps.executeQuery()) {
 while (rs.next()) {
 pending.add(new PendingPurchase(rs.getString("id"),
 UUID.fromString(rs.getString("buyer_uuid")), rs.getString("item_data")));
 }
 }
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Could not read the unfinished auction purchases", e);
 }
 return pending;
 }

 /**
 * Finishes the purchases a previous run paid for but did not hand over (H2).
 *
 * <p>A purchase writes its marker in the same transaction as the payment and
 * the reduced stock, so a row that still says CHARGED after a restart is a
 * purchase the server took the money for and never finished. The item goes to
 * the buyer's collection bin, which is a database row and therefore survives
 * another crash.
 *
 * @return how many purchases were finished
 */
 public int recoverUnfinishedPurchases() {
 List<PendingPurchase> pending = readUnfinishedPurchases();
 if (pending.isEmpty()) {
 return 0;
 }
 int recovered = 0;
 for (PendingPurchase purchase : pending) {
 ItemStack item = itemFromBase64(purchase.itemData);
 if (item == null) {
 plugin.getComponentLogger().error("Auction purchase " + purchase.id
 + " has no item to hand over; it stays owed to " + purchase.buyer);
 continue;
 }
 deliverPurchaseToBin(purchase.id, purchase.buyer, item);
 recovered++;
 plugin.getComponentLogger().info("Recovered auction purchase " + purchase.id
 + ": the item was sent to the collection bin of " + purchase.buyer);
 }
 plugin.getComponentLogger().warn("Recovered " + recovered
 + " auction purchase(s) that a previous run paid for but did not finish.");
 return recovered;
 }

 public void cancelAuction(com.aureleconomy.auction.AuctionItem ai, Player player) {
 if (!ai.getSeller().equals(player.getUniqueId())) {
 player.sendMessage(Component.text(MSG_CANCEL_OWN, NamedTextColor.RED));
 return;
 }

 if (ai.getHighestBidder() != null) {
 player.sendMessage(Component.text(MSG_CANCEL_BIDS, NamedTextColor.RED));
 return;
 }

 ai.setEnded(true);
 synchronized (activeAuctions) {
 activeAuctions.remove(ai);
 }

 long totalDuration = ai.getExpiration() - ai.getStartTime();
 long remainingTime = ai.getExpiration() - System.currentTimeMillis();
 BigDecimal refund = BigDecimal.ZERO;
 if (totalDuration > 0 && remainingTime > 0) {
 BigDecimal ratio = BigDecimal.valueOf(remainingTime).divide(BigDecimal.valueOf(totalDuration), 4,
 RoundingMode.HALF_UP);
 refund = MoneyFormat.normalize(ai.getListingFee().multiply(ratio));
 }

 final BigDecimal finalRefund = refund;

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET ended = 1 WHERE id = ? AND ended = 0")) {
 ps.setInt(1, ai.getId());
 int rows = ps.executeUpdate();

 if (rows == 0) return;

 Bukkit.getScheduler().runTask(plugin, (Runnable) () -> {
 if (finalRefund.compareTo(BigDecimal.ZERO) > 0) {
 plugin.getEconomyManager().deposit(player, finalRefund, ai.getCurrency(),
   LedgerReason.BID_REFUND, String.valueOf(ai.getId()), null);
 String formatted = plugin.getEconomyManager().getFormattedWithSymbol(finalRefund,
 ai.getCurrency());
 player.sendMessage(
 Component.text(String.format(MSG_CANCEL_REFUND, formatted), NamedTextColor.GREEN));
 } else {
 player.sendMessage(Component.text(MSG_CANCEL_SUCCESS, NamedTextColor.GREEN));
 }

 if (com.aureleconomy.utils.InventoryUtils.hasSpace(player.getInventory(), ai.getItem(),
 ai.getItem().getAmount())) {
 player.getInventory().addItem(ai.getItem());
 markCollected(ai.getId());
 player.sendMessage(Component.text(MSG_ITEM_RETURNED, NamedTextColor.GREEN));
 } else {
 player.sendMessage(Component.text(MSG_INV_FULL, NamedTextColor.YELLOW));
 }
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 });
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error during cancellation", e);
 }
 });
 }

 public void endAuction(com.aureleconomy.auction.AuctionItem auction) {
 auction.setEnded(true);
 synchronized (activeAuctions) {
 activeAuctions.remove(auction);
 }

 final String cachedDisplayName = getItemDisplayName(auction.getItem());

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET ended = 1 WHERE id = ?")) {
 ps.setInt(1, auction.getId());
 ps.executeUpdate();
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Failed to end auction in database", e);
 }
 });

 Player seller = Bukkit.getPlayer(auction.getSeller());
 double taxRate = plugin.getConfig().getDouble(CONF_TAX_PERCENT, DEFAULT_TAX.doubleValue());
 BigDecimal taxMultiplier = BigDecimal.ONE
 .subtract(BigDecimal.valueOf(taxRate).divide(BigDecimal.valueOf(100), 4, RoundingMode.HALF_UP));

 if (auction.getHighestBidder() != null) {
 BigDecimal finalPrice = MoneyFormat.normalize(auction.getPrice().multiply(taxMultiplier));
 plugin.getEconomyManager().deposit(Bukkit.getOfflinePlayer(auction.getSeller()), finalPrice,
 auction.getCurrency(), LedgerReason.AUCTION_SALE, String.valueOf(auction.getId()), null);

 if (seller != null) {
 seller.sendMessage(Component.text(
 "Your auction sold for "
 + plugin.getEconomyManager().getFormattedWithSymbol(finalPrice, auction.getCurrency()),
 NamedTextColor.GREEN));
 } else {
 logOfflineEarning(auction.getSeller(), finalPrice, auction.getItem(), cachedDisplayName, auction.getCurrency());
 }
 } else if (seller != null) {
 seller.sendMessage(Component.text("Your auction expired without bids. Collect items in /ah collect.",
 NamedTextColor.YELLOW));
 }
 }

 private void logOfflineEarning(UUID uuid, BigDecimal amount, ItemStack item, String displayName, String currency) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () ->
  com.aureleconomy.utils.OfflineEarnings.record(plugin, uuid, amount, currency,
   displayName + " (x" + item.getAmount() + ")"));
 }

 private void startExpiryTask() {
 Bukkit.getScheduler().runTaskTimer(plugin, () -> {
 long now = System.currentTimeMillis();
 List<com.aureleconomy.auction.AuctionItem> toEnd = new ArrayList<>();
 synchronized (activeAuctions) {
 for (com.aureleconomy.auction.AuctionItem ai : activeAuctions) {
 if (ai.getExpiration() <= now) {
 toEnd.add(ai);
 }
 }
 }
 for (com.aureleconomy.auction.AuctionItem ai : toEnd)
 endAuction(ai);
 }, TICK_MINUTE, TICK_MINUTE);
 }

 public List<com.aureleconomy.auction.AuctionItem> getActiveAuctions() {
 synchronized (activeAuctions) {
 return new ArrayList<>(activeAuctions);
 }
 }

 public com.aureleconomy.auction.AuctionItem getAuctionById(int id) {
 synchronized (activeAuctions) {
 return activeAuctions.stream().filter(ai -> ai.getId() == id).findFirst().orElse(null);
 }
 }

 public List<com.aureleconomy.auction.AuctionItem> getCollectionBin(UUID playerUUID) {
 List<com.aureleconomy.auction.AuctionItem> items = new ArrayList<>();
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement(
 "SELECT id, seller_uuid, item_data, price, currency, is_bin, expiration, highest_bidder_uuid, ended, collected, listing_fee, start_time, purchase_mode FROM auctions WHERE collected = 0 AND ended = 1 AND ((seller_uuid = ? AND highest_bidder_uuid IS NULL) OR (highest_bidder_uuid = ?))")) {
 ps.setString(1, playerUUID.toString());
 ps.setString(2, playerUUID.toString());
 ResultSet rs = ps.executeQuery();
 while (rs.next()) {
 items.add(mapResultSet(rs));
 }
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error fetching collection bin", e);
 }
 collectionBinCache.put(playerUUID, items);
 return items;
 }

 /**
  * The bin as it was last read, or null when this player's bin has never been
  * loaded. Never touches the database, so a GUI rebuild can call it on the main
  * thread (M6).
  */
 public List<com.aureleconomy.auction.AuctionItem> getCachedCollectionBin(UUID playerUUID) {
 return collectionBinCache.get(playerUUID);
 }

 /** Drops a player's snapshot, so the next rebuild reads the bin again (M6). */
 public void invalidateCollectionBin(UUID playerUUID) {
 collectionBinCache.remove(playerUUID);
 }

 /**
  * Reads a player's bin on a background thread and hands the result back on the
  * main thread. One read per player at a time: while a load is in flight, further
  * requests are dropped rather than queued, because the load that is running will
  * answer for all of them.
  */
 public void refreshCollectionBin(UUID playerUUID, Consumer<List<com.aureleconomy.auction.AuctionItem>> onLoaded) {
 if (!collectionBinLoading.add(playerUUID))
  return;
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
  List<com.aureleconomy.auction.AuctionItem> items = getCollectionBin(playerUUID);
  collectionBinLoading.remove(playerUUID);
  if (!plugin.isEnabled())
   return;
  Bukkit.getScheduler().runTask(plugin, () -> onLoaded.accept(items));
 });
 }

 public void getOffersForSeller(UUID seller, Consumer<List<Offer>> callback) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 List<Offer> offers = new ArrayList<>();
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement(
 "SELECT o.id, o.auction_id, o.bidder_uuid, o.amount, o.currency, o.status, o.timestamp FROM auction_offers o JOIN auctions a ON o.auction_id = a.id WHERE a.seller_uuid = ? AND o.status = 'PENDING'")) {
 ps.setString(1, seller.toString());
 ResultSet rs = ps.executeQuery();
 while (rs.next()) {
 offers.add(new Offer(
 rs.getInt("id"),
 rs.getInt("auction_id"),
 UUID.fromString(rs.getString("bidder_uuid")),
 rs.getBigDecimal("amount"),
 OfferStatus.valueOf(rs.getString("status")),
 rs.getLong("timestamp")));
 }
 callback.accept(offers);
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error fetching offers", e);
 }
 });
 }

 public void makeOffer(com.aureleconomy.auction.AuctionItem ai, Player bidder, BigDecimal amount) {
 if (ai.getSeller().equals(bidder.getUniqueId())) {
 bidder.sendMessage(Component.text(MSG_OFFER_OWN, NamedTextColor.RED));
 return;
 }

 if (amount.compareTo(ai.getPrice()) >= 0) {
 bidder.sendMessage(Component.text(MSG_OFFER_LIMIT, NamedTextColor.RED));
 return;
 }

 final String cachedDisplayName = getItemDisplayName(ai.getItem());

 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement(
 "INSERT INTO auction_offers (auction_id, bidder_uuid, amount, status, timestamp) VALUES (?, ?, ?, ?, ?)")) {
 ps.setInt(1, ai.getId());
 ps.setString(2, bidder.getUniqueId().toString());
 ps.setBigDecimal(3, amount);
 ps.setString(4, OfferStatus.PENDING.name());
 ps.setLong(5, System.currentTimeMillis());
 ps.executeUpdate();

 bidder.sendMessage(Component.text(String.format(MSG_OFFER_SENT, amount), NamedTextColor.GREEN));

 Player seller = Bukkit.getPlayer(ai.getSeller());
 if (seller != null) {
 seller.sendMessage(Component.text(
 String.format(MSG_NEW_OFFER, amount, cachedDisplayName), NamedTextColor.GOLD));
 }
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error making offer", e);
 }
 });
 }

 public void acceptOffer(int offerId, Player seller) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try {
 Offer offer = null;
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("SELECT id, auction_id, bidder_uuid, amount, currency, status, timestamp FROM auction_offers WHERE id = ?")) {
 ps.setInt(1, offerId);
 ResultSet rs = ps.executeQuery();
 if (rs.next()) {
 offer = new Offer(rs.getInt("id"), rs.getInt("auction_id"),
 UUID.fromString(rs.getString("bidder_uuid")), rs.getBigDecimal("amount"),
 OfferStatus.valueOf(rs.getString("status")), rs.getLong("timestamp"));
 }
 }

 if (offer == null)
 return;

 Offer finalOffer = offer;
 Bukkit.getScheduler().runTask(plugin, (Runnable) () -> {
 com.aureleconomy.auction.AuctionItem ai = getAuctionById(finalOffer.getAuctionId());
 if (ai == null) {
 seller.sendMessage(Component.text("That auction is no longer active.", NamedTextColor.YELLOW));
 return;
 }
 acceptOfferNow(finalOffer, ai, seller, getItemDisplayName(ai.getItem()));
 });
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Error accepting offer", e);
 }
 });
 }

 /**
  * C2: completes an accepted offer once, and only for a sale that really happens.
  *
  * <p>What this used to do: mark the offer accepted, read the buyer's balance from
  * the cache, withdraw without looking at the result, pay the seller
  * unconditionally, and then hand the item over inside a branch that an offline
  * bidder never entered. The seller kept the item, the buyer paid for nothing, and
  * because the guard was per offer, a second offer on the same auction could be
  * accepted the same way and duplicate the item.
  *
  * <p>What it does now: charge the buyer, claim the auction with one conditional
  * UPDATE that records the winner as it retires the listing, hand the item over
  * (inventory if there is room, otherwise the collection bin, which the claim has
  * already attributed to them), then pay the seller. A failure before the claim
  * leaves the offer pending and costs the buyer nothing. After the claim the item
  * has an owner, so the seller can be paid. An auction that went to an offer also
  * stops paying the seller for a standing bid as well, and refunds that bid.
  */
 private void acceptOfferNow(Offer offer, com.aureleconomy.auction.AuctionItem ai, Player seller, String cachedDisplayName) {
 String currency = ai.getCurrency();

 // Only the auction's own seller may accept, and the payout goes to the
 // recorded seller rather than to whoever happens to call this.
 if (!ai.getSeller().equals(seller.getUniqueId())) {
 seller.sendMessage(Component.text("That offer is not yours to accept.", NamedTextColor.RED));
 return;
 }

 if (offer.getStatus() != OfferStatus.PENDING) {
 seller.sendMessage(Component.text("That offer is no longer pending.", NamedTextColor.YELLOW));
 return;
 }

 if (!plugin.getEconomyManager().withdraw(Bukkit.getOfflinePlayer(offer.getBidder()), offer.getAmount(), currency,
   LedgerReason.AUCTION_BUY, String.valueOf(ai.getId()), null)) {
 // Nothing has changed, so the offer stays pending and can be accepted once the
 // buyer has the money. Marking it expired for a sale that never happened was
 // the old behaviour.
 seller.sendMessage(Component.text(MSG_NO_FUNDS, NamedTextColor.RED));
 return;
 }

 // One statement, one winner. A second accept on this auction, by offer or by
 // buy-now, matches no row, so it cannot charge anyone. The winner is written in
 // the same statement that retires the listing, so there is no state where the
 // money is gone and the item has no owner.
 if (!claimForOffer(ai.getId(), offer.getBidder(), offer.getAmount())) {
 refund(ai, offer.getBidder(), offer.getAmount(), currency, cachedDisplayName);
 seller.sendMessage(Component.text("That auction was already sold.", NamedTextColor.RED));
 return;
 }

 if (!updateOfferStatusAtomic(offer.getId(), OfferStatus.ACCEPTED)) {
 plugin.getComponentLogger().error("Offer " + offer.getId() + " was accepted but its status did not change");
 }

 // The current top bid, before the auction becomes the offer winner's. Its
 // charge has to come back: it bought nothing.
 UUID standingBidder = ai.getHighestBidder();
 BigDecimal standingPrice = ai.getPrice();

 ai.setHighestBidder(offer.getBidder());
 ai.setPrice(offer.getAmount());
 ai.setEnded(true);
 synchronized (activeAuctions) {
 activeAuctions.remove(ai);
 }

 Player bidder = Bukkit.getPlayer(offer.getBidder());
 if (bidder != null) {
 if (com.aureleconomy.utils.InventoryUtils.hasSpace(bidder.getInventory(), ai.getItem(), ai.getItem().getAmount())) {
 bidder.getInventory().addItem(ai.getItem().clone());
 markCollected(ai.getId());
 bidder.sendMessage(Component.text(
 String.format(MSG_OFFER_ACCEPTED_BIDDER, cachedDisplayName),
 NamedTextColor.GREEN));
 } else {
 bidder.sendMessage(Component.text(
 "Your inventory was full! The item has been sent to /ah collect.",
 NamedTextColor.YELLOW));
 }
 }
 // Offline bidder: nothing to deliver here, and nothing lost. The claim recorded
 // them as the winner, and getCollectionBin keys on the winner, so the item is
 // waiting for them at /ah collect.

 if (!plugin.getEconomyManager().deposit(Bukkit.getOfflinePlayer(ai.getSeller()), offer.getAmount(), currency,
   LedgerReason.AUCTION_SALE, String.valueOf(ai.getId()), null)) {
 plugin.getComponentLogger().error("Failed to pay " + ai.getSeller() + " the accepted offer of "
 + offer.getAmount() + " " + currency + " on auction " + ai.getId());
 }

 if (standingBidder != null) {
 refund(ai, standingBidder, standingPrice, currency, cachedDisplayName);
 Player standing = Bukkit.getPlayer(standingBidder);
 if (standing != null) {
 String formatted = plugin.getEconomyManager().getFormattedWithSymbol(standingPrice, currency);
 standing.sendMessage(Component.text(String.format(MSG_OUTBID, cachedDisplayName, formatted),
 NamedTextColor.YELLOW));
 }
 }

 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 seller.sendMessage(Component.text(String.format(MSG_OFFER_ACCEPTED, offer.getAmount()),
 NamedTextColor.GREEN));
 }

 /**
  * Retires an auction for an accepted offer and records the winner in the same
  * statement. The {@code ended = 0} condition is what makes a second sale of the
  * same auction impossible: it matches no row and charges nobody.
  */
 private boolean claimForOffer(int auctionId, UUID winner, BigDecimal salePrice) {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET ended = 1, highest_bidder_uuid = ?, price = ? WHERE id = ? AND ended = 0")) {
 ps.setString(1, winner.toString());
 ps.setBigDecimal(2, salePrice);
 ps.setInt(3, auctionId);
 return ps.executeUpdate() > 0;
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error claiming auction for an offer", e);
 return false;
 }
 }

 public void declineOffer(int offerId, Player seller) {
 updateOfferStatus(offerId, OfferStatus.REJECTED);
 seller.sendMessage(Component.text("Offer declined.", NamedTextColor.YELLOW));
 }

 public boolean claimAuctionAtomic(int id) {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET ended = 1 WHERE id = ? AND ended = 0")) {
 ps.setInt(1, id);
 return ps.executeUpdate() > 0;
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error claiming auction", e);
 return false;
 }
 }

 public boolean updateOfferStatusAtomic(int offerId, OfferStatus newStatus) {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auction_offers SET status = ? WHERE id = ? AND status = 'PENDING'")) {
 ps.setString(1, newStatus.name());
 ps.setInt(2, offerId);
 return ps.executeUpdate() > 0;
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error updating offer status", e);
 return false;
 }
 }

 public void updateOfferStatus(int offerId, OfferStatus status) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auction_offers SET status = ? WHERE id = ?")) {
 ps.setString(1, status.name());
 ps.setInt(2, offerId);
 ps.executeUpdate();
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error updating offer status", e);
 }
 });
 }

 public boolean markCollectedAtomic(int id) {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET collected = 1 WHERE id = ? AND collected = 0")) {
 ps.setInt(1, id);
 int rowsUpdated = ps.executeUpdate();
 return rowsUpdated > 0;
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error marking collected", e);
 return false;
 }
 }

 public void markCollected(int id) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection();
        PreparedStatement ps = conn.prepareStatement("UPDATE auctions SET collected = 1 WHERE id = ? AND collected = 0")) {
 ps.setInt(1, id);
 ps.executeUpdate();
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error marking collected", e);
 }
 });
 }

 public void sendToCollectionBin(UUID playerUUID, ItemStack item) {
 Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
 try (Connection conn = plugin.getDatabaseManager().getConnection()) {
 insertCollectionBinRow(conn, playerUUID, itemToBase64(item));
 // The player's remembered bin no longer matches the table (M6).
 invalidateCollectionBin(playerUUID);
 com.aureleconomy.gui.AuctionGUI.refreshAllViewers(plugin);
 } catch (SQLException e) {
 plugin.getComponentLogger().error("Database error sending item to collection bin", e);
 }
 });
 }

 String getItemDisplayName(ItemStack item) {
 if (Bukkit.isPrimaryThread()) {
 com.aureleconomy.scanner.CustomItemRegistry registry = plugin.getCustomItemRegistry();
 if (registry != null) {
 java.util.Optional<String> customId = registry.resolveItemId(item);
 if (customId.isPresent()) {
 com.aureleconomy.scanner.CustomMarketItem customItem = registry.getById(customId.get());
 if (customItem != null && customItem.getDisplayName() != null && !customItem.getDisplayName().isEmpty()) {
 return customItem.getDisplayName();
 }
 }
 }
 if (item.hasItemMeta()) {
 ItemMeta meta = item.getItemMeta();
 if (meta.hasDisplayName() || meta.displayName() != null) {
 net.kyori.adventure.text.Component display = meta.displayName();
 if (display != null) {
 return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
 .serialize(display);
 }
 }
 }
 }
 // Fallback for async context: avoid ItemMeta reads
 // Format MATERIAL_NAME as "Material Name" for display
 String typeName = item.getType().name();
 StringBuilder formatted = new StringBuilder();
 for (String part : typeName.split("_")) {
 if (!formatted.isEmpty()) formatted.append(" ");
 formatted.append(part.charAt(0)).append(part.substring(1).toLowerCase());
 }
 return formatted.toString();
 }

 private String itemToBase64(ItemStack item) {
 return Base64.getEncoder().encodeToString(item.serializeAsBytes());
 }

 private ItemStack itemFromBase64(String data) {
 return ItemStack.deserializeBytes(Base64.getDecoder().decode(data));
 }
}
