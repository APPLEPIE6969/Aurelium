# Aurelium - Patch Notes

## v1.5.5 - A Safer Economy, and a Dashboard That Behaves

Every entry below names the file it touched and the fix it belongs to. The
player-facing summary of the same release is in
[changelog.md](https://github.com/APPLEPIE6969/Aurelium/blob/v1.5.5/changelog.md).

### Breaking Changes

- **Money operations are synchronous on the calling thread (economy)** *(fixes C3-core)* - `withdraw`, `withdrawIfSufficient`, `deposit` and the new `transfer` write to the database before they answer. A method that answers before its write lands cannot report whether the write happened, and every money caller in the plugin was being told the money moved when it might not have. On a server whose database is remote this means the calling thread waits for the write.

- **A web purchase that cannot be charged delivers nothing (web)** *(fixes H3c)* - `WebPurchaseExecutor.buy` and `CloudSyncManager.executeMarketWebBuy` charge first and deliver second, and a web sale pays before it takes. Neither path silently continued before.

- **The dashboard API takes its token from a header (web)** *(fixes M13)* - `?token=` on the address is refused with a 401. A token in a URL ends up in browser history and in every log between the browser and the server. The dashboard page still receives the token in its own address, scrubs it, and sends it as a header from then on.

- **The player-facing texts moved out of `config.yml` into `messages.yml` (config, new file)** *(fixes F8)* - the values an owner had in `config.yml` are copied into the new file on the first start, so nothing is lost. The keys in `config.yml` are no longer read.

- **A unit purchase waits for the database before the item changes hands (auction)** *(fixes H2)* - the purchase ran entirely on a background task, so the money was taken and the item was given without the database having agreed to either. On a server whose database is remote this means the purchase waits for the write.

### Money

- **The auction bid path charges the bidder and refunds the one it displaced (auction)** *(fixes C1)* - `AuctionManager.bid` now takes the money inside the same lock that moves the auction, and reports what happened instead of answering that it worked.

- **A failed balance read no longer creates a balance (economy)** *(fixes C4)* - the read path asked the cache, and a miss wrote a zero row before the real read. The row is only written when the write itself succeeds.

- **`/pay` moves money or moves nothing (economy)** *(fixes C3)* - one transaction on the shared connection under the write lock, so a failure on either leg rolls the other back. Paying yourself is a successful no-op.

- **An offer is sold once, to the bidder who paid (auction)** *(fixes C2)* - the offer is claimed and settled in one step, so two buyers cannot both be handed the same item.

- **A buy order removes the slots it counted (orders)** *(fixes C5)* - the fill took the items and counted them separately, so a second fill could find the same slots again.

- **A BIN purchase carries a quantity, never a price (auction)** *(fixes H4)* - the browser sent the unit price in the quantity field, so a listing priced at 100.50 bought 100 units.

- **Cancelling a buy order and filling it cannot both pay out (orders)** *(fixes H6)* - the cancel claims the row before it refunds, so the fill and the cancel cannot both move the escrow.

- **A dashboard purchase is delivered once, even after a restart (web)** *(fixes H9)* - the purchase is claimed in the database before it executes, and the cloud path inherits the blacklist and the amount caps the local path already had.

- **The purchase queue is pooled and each purchase settles once (web)** *(fixes H10, M7)* - the queue had one connection for every thread and flipped its autoCommit to make a claim, so an enqueue could be rolled back after the browser had the id. The claim is a single `UPDATE ... RETURNING`, the completion is a compare-and-set, and a fill order stays processing until its persisted counter moves.

- **A price typed by a player is refused before it becomes a number (economy)** *(fixes H5)* - `PriceParser` caps the value and refuses the exponent notation that used to read as an enormous number.

- **A buy order is only created when its escrow was taken (orders)** *(fixes C6)* - `createOrder` withdrew the escrow and the creation fee, ignored the result, and inserted the order row whatever the database said. The debit is the guarded one, so a refused debit left an order nobody had paid for, and filling that order paid the seller with a real credit and handed the buyer the items. The debit is the authority now: a refused debit creates no order, the player is told the order was not placed, and the creation fee is not announced.

- **A refused refund or payout is reported as a failure (orders)** *(fixes H12)* - the refund after a failed order insert, the cancellation refund and the seller payout on a fill all ignored their result and reported a success. The player was told "Your money has been refunded" when the refund did not land, and the seller was told the sale was paid when the payout was refused after the items had gone. Each one checks the result now, reports the refusal and logs the amount with the order, the player and the seller, so an operator can return it by hand.

- **`/eco give` and `/eco take` report a refused write as a failure (commands, resources)** *(fixes M21)* - both commands ignored the result of the write and told the admin it had happened. Both check the result now, and `messages.yml` carries the two failure texts. A key that is missing from an owner's `messages.yml` falls back to the packaged default, so an existing server needs nothing done to it.

- **Money columns are exact and there is a ledger for them (database)** *(fixes F1, F4)* - migration v7 adds `transaction_ledger` and retypes the money columns to `DECIMAL(18,2)` on MySQL. The writer is a bounded queue flushed every five seconds and on disable, and `/eco history <player>` reads it back a page at a time. The retype is skipped on SQLite on purpose: `DECIMAL` there is NUMERIC affinity and would rewrite every money table for a type name, and the write path's `setScale(2)` already bounds the drift.

- **Every rounding of money goes through one policy (economy, new file)** *(fixes L5)* - `MoneyFormat` holds the scale and the mode, and every amount the plugin stores or shows is rounded HALF_UP. The economy layer used HALF_EVEN while the prices used HALF_UP, so a balance and the price that produced it could disagree in the last cent.

- **An offline earning is recorded and announced in its own currency (economy, listeners)** *(fixes M14)* - `OfflineEarnings.record` is the only insert into `offline_earnings`, and it writes the currency. The join message formats with that currency and falls back to the default one for the rows that predate the column.

- **A market item is registered once and an order-only item is in the catalogue (market)** *(fixes M8, M9)* - the scanner registered a custom item under two keys, and the buy-order catalogue missed the items that only exist as an order.

### Auction House And Market

- **The search query survives pages and rebuilds (gui)** *(fixes M1)* - `GuiSearchView` carries the query and the page together, so a rebuild cannot lose either.

- **The item that is sold is the item the window holds (sell, market)** *(fixes M2, M3)* - `MarketItemFactory` is the one place that builds the stack an entry means, and it is what the price, the count and the removal all use.

- **A collected item is the item that was listed (auction)** *(fixes M4)* - the bin keeps the canonical stack and hands that over, not the copy the window drew.

- **The collection bin is drawn from a snapshot and claimed off the thread (gui, auction)** *(fixes M6)* - the bin used to be read out of the database once a second while it was open, and the claim ran on the main thread.

- **The auction house has pages (gui)** *(fixes F5)* - 45 listings a page, with the page living in the same view as the search, so a player who searched pages through the matches.

- **A purchase message tells you what you bought (auction)** *(fixes L6)* - the count after "of" is what the listing held, and the full-stack message no longer prints the count twice and loses the price.

- **The listing fee is charged or it is not charged (auction, gui)** *(fixes M20)* - `/ah sell` and the auction house window both withdrew the fee and ignored the result, so a refused debit still listed the item and the seller got a free listing while the server lost the fee. When the insert failed, both paths refunded the fee and ignored that result too, and told the player the fee had been refunded when it had not. A refused debit now lists nothing and says the fee could not be charged, and a refused refund says the money was not returned and is logged with the player and the amount.

- **A unit purchase moves the money, the stock and the handover together (auction, economy, database)** *(fixes H2)* - `purchaseUnits` ran its whole body on an async task. It called `addItem` on the buyer's inventory from that thread, which Bukkit does not allow, and it withdrew before the listing's row said the stock was gone, so a database failure in between duplicated the stock after a restart. The buyer's money, the seller's share, the reduced stock and a new `auction_purchases` marker are one transaction now, through `EconomyManager.moveWith`, and the handover is scheduled with `runTask`, the main-thread executor. The marker says `CHARGED` until the handover finishes, and a row that is still `CHARGED` at the next start is handed to the buyer's collection bin by the startup recovery. The marker table ships as schema v9.

- **A toggled-off custom item stays off (scanner)** *(fixes H7)* - the flag survives a restart, the market is told about it, and the sell, auction and web paths refuse the item.

- **Mining a spawner needs the permission and Silk Touch by default (listeners, config)** *(fixes H8)* - `spawners.require-silk-touch` ships as true and `config-version` moves with it.

- **`/stocks` has its own permission (commands)** *(fixes M5)* - `aureleconomy.stocks` ships as true.

### Dashboard And Web

- **Dashboard sessions are throttled and the request bodies are bounded (web)** *(fixes F3)* - a token bucket of 10 requests a second with a burst of 20 answers 429 with a retry hint, a body over 64 KB answers 413, and a search over 64 characters answers 400. The catalogue is parsed once per publish instead of once per request.

- **The dashboard API answers with a strict referrer policy (web)** *(fixes M13)* - every response carries `Referrer-Policy: no-referrer`, set before the routing so the errors carry it too.

- **The allowed websites are honoured (web, config)** *(fixes L8)* - `web.local.cors-allowed-origins` is read now. It was shipped and read by nothing, so a site that was told it could call the API was refused by the browser.

- **An unreadable amount is rendered as zero (web)** *(fixes L9)* - `money()` in `app.js` reads the value and anything that is not a finite number is zero. `Number('abc')` is NaN, and `NaN.toLocaleString()` is "NaN".

- **A browser can say that a purchase is the same purchase twice (web)** *(fixes F7)* - the queue stores an idempotency key with the purchase and hands back the purchase that already used it, and the executor skips a key it already executed. A queue file from before the key existed has the column added when the queue opens.

- **The dashboard has a Log out button (web)** *(fixes dead code item 14)* - the `POST /logout` endpoint existed and was documented, and no page could reach it.

- **The api key is kept out of the registration log (cloud)** *(fixes L7)* - the log used to show the first eight characters of the key.

- **The dashboard javascript suites run in CI (ci, workflow)** - they only ever ran on the maintainer's machine, so a change to `app.js` could pass the build and break the dashboard.

### Database And Startup

- **Finished auctions, old earnings and old backups are cleaned up (database, new file)** *(fixes L4)* - `RetentionPolicy` removes ended and collected auctions, the earnings nobody came back for and the plugin's own backup files. The windows are `database.retention.*`, and 0 disables one.

- **The vault plugin is downloaded in the background and checked (utils, new file)** *(fixes M12)* - the download is async, staged beside the target and moved into place only when its size and its SHA-256 match the pinned Vault release. The timeouts come from the config.

- **Old text timestamps are normalised before the columns are retyped (database)** *(fixes M11)* - the migration converts the text timestamps first and alters the columns last, and the rollback test forces a real mid-migration failure.

- **The registrations are written before the database closes (scanner)** *(fixes L3)* - the registry is flushed on disable instead of waiting for the next start.

- **A player's scan cooldown is cleared when they leave (scanner)** *(fixes L2)* - the map was never cleared, so the cooldown grew for the whole life of the server.

- **The update check runs once per start (startup)** *(fixes L1)* - it ran twice, once from the command and once from the enable.

### Features

- **A phone player buys a stack with a plain tap (market, gui, new files)** *(fixes F2)* - `BulkBuyService` decides it from an explicit session toggle first and the Floodgate device second, and the purchase goes through the handler the shift-click already used. Floodgate is optional and reached through one wrapper that answers null when it is not installed.

- **Admins can reset and restore market prices (market, commands)** *(fixes F6)* - `/eco pricereset`, `/eco pricesnapshot` and `/eco pricerestore`. The config is saved off the main thread and the flag that says the prices changed is volatile, because the save runs on another thread.

- **The texts live in their own file (utils, new file, resources)** *(fixes F8)* - `Messages` writes `messages.yml` on the first start, copies the values the owner had in `config.yml` into it and falls back to the packaged default for a key that is not there.

### Tests

- **`MoneyInvariantTest` (economy, new file)** - the ledger harness every money test uses. It sums `player_balances`, `offline_earnings` and the unfilled remainder of every active buy order, and it names the three cases a money test can have: value moved, value minted, value burned.

- **`DatabaseConcurrencyTest` (database)** - the pooled provider under concurrent money traffic, the borrow ownership rules and the per-connection PRAGMAs. The players repository test now runs through the production path that replaced the repository.

- **`RetentionPurgeTest` (database, new file)** - over a real SQLite database: an ended and collected auction past the window goes with its offers, and an uncollected one, an active one and one inside the window stay.

- **`MoneyRoundingTest` (economy, new file)** - the rounding table, and the half cent cases at the storage boundary: a deposit of 0.005 mints 0.01, a withdrawal of 0.005 empties a one-cent balance, and it is refused against an empty one.

- **`PurchaseUnitsMessageTest` (gui, new file)** - the real market window: a plain tap on a phone withdraws exactly 64 unit prices and asks the inventory check for 64, a plain tap on a desktop still buys one, and a shift-click still buys 64.

- **`DashboardAuthTest`, `DashboardCorsTest` (web, new files)** - the token is refused in a query and accepted in a header, every response carries the referrer policy, and an origin that is on the list is answered while one that is not is not.

- **`AuctionPaginationTest` (gui, new file)** - 50 listings: the first page holds 45, the next arrow opens the rest, a search is applied before the page is cut, and there is no next arrow when everything fits.

- **`PriceAdminTest` (market, new file)** - the reset puts the base price back, a reset of one entry leaves the others alone, a snapshot can be restored after the prices moved, and there is nothing to restore when no snapshot was taken.

- **`AuctionPurchaseHandoverTest` (auction, new file)** - the handover does not touch the inventory until the scheduled main-thread task runs, and it runs on the main thread; the listing's row is reduced and the marker says `CHARGED` before the item moves; a purchase the database refuses gives nothing, takes no money and schedules no handover; and a purchase that was paid for but never handed over is finished at the next start.

- **`OrderEscrowTest`, `OrderMoneyResultTest` (orders, new files)** - the escrow debit is the authority: an order against a balance the database refuses creates no row and takes no money. The three credits that ignored their result are the other side of the same file: a refused refund after a failed insert, a refused cancellation refund and a refused seller payout each leave the money where it was, are reported as failures and are logged.

- **`ListingFeeResultTest` (auction, new file)** - a refused listing fee lists nothing and says so, a refused refund says the money was not returned rather than that it was, and a paid-for listing still goes through.

- **`EconomyAdminMoneyResultTest` (commands, new file)** - a refused `/eco give` and a refused `/eco take` report the failure and change no balance, and an accepted give moves the money and says so.

- **`PurchaseIdempotencyTest`, `SqlitePurchaseIdempotencyTest` (webstore, new files)** - the same key gives the same purchase in both queues, a different key a different one, another player's key is not the same purchase, and a queue file from before the key existed still opens and deduplicates.

- **`MessagesTest` (utils, new file)** - the file is written on the first start, an edited file is what the plugin reads, a key the owner deleted falls back to the packaged default, the owner's config values are copied into the file, and a file that is already there is not overwritten.

- **`BulkBuyServiceTest`, `BulkBuyPurchaseTest` (market, gui, new files)** - the detection matrix (no Floodgate, Android, iOS, every console and desktop, the config off, the permission, the manual override both ways) and the purchase that goes through the existing handler.

### Dead Code

- The unused `messages.yml` was removed and is now the message source (F8).
- `CustomItemRegistry.syncToConfig` and `deleteCustomItem`, `DatabaseManager.dropTables` and `players`, the `PlayerRepository` and `Repository` classes, `DatabaseType.getDefaultPort`, `Schema.truncate` and `Schema.drop`, `TradeVolumeTracker.volume24h` and `trades24h`, `AuctionItem.isCollected` and `setCollected`, `Offer.setStatus`, `WebSnapshotCache.customItemsJson`, `hasCustomItems` and `publishedAt` with `WebSnapshot.buildCustomItems`, `DashboardApiHandler.formatAmount`, `app.js` `escJs` and `CustomItemsGUI.refreshAllViewers` are gone. The `POST /logout` endpoint got a button instead.

### Not in this release

- **H11** *(one corrupt `auctions` row can hard-crash the boot)* - a recorded candidate, not
  scheduled work. It does not belong in this release and nothing here depends on it.

### Test index

Every fix and feature in this release, and the test that covers it. The ones marked "contract" are
guarded by a static check in `ci/check_issue_fixes.py` rather than by a JUnit test, because the
change is a single line that a unit test cannot reach.

| ID | Test |
|----|------|
| C3-core | `EconomyMoneyApiTest`, `MoneyInvariantTest` |
| C1 | `AuctionManagerMoneyTest` |
| C2 | `AuctionOfferTest` |
| C3 | `EconomyTransferTest` |
| C4 | `EconomyManagerLoadBalanceTest` |
| C5 | `OrderManagerFillTest` |
| C6 | `OrderEscrowTest` |
| H1 | `DatabaseConcurrencyTest` |
| H2 | `AuctionPurchaseHandoverTest` |
| H4 | `WebBinPurchaseTest`, `DashboardApiHandlerBidTest` |
| H5 | `PriceParserTest` |
| H6 | `OrderCancelFillRaceTest` |
| H7 | `CustomItemToggleTest` |
| H8 | `SpawnerListenerTest` |
| H9 | `CloudPurchaseDedupTest`, `ProcessedPurchaseStoreTest` |
| H10 | `SqlitePurchaseQueueTest`, `WebPurchaseExecutorTest` |
| H12 | `OrderMoneyResultTest` |
| F1 | `EconomyLedgerTest`, `LedgerServiceTest`, `EconomyHistoryTest` |
| F2 | `BulkBuyServiceTest`, `BulkBuyPurchaseTest`, the Bedrock mobile end-to-end job |
| F3 | `SessionRateLimiterTest`, `DashboardRequestLimitsTest` |
| F4 | `DatabaseMigrationTest`, `SchemaDdlTest` |
| F5 | `AuctionPaginationTest` |
| F6 | `PriceAdminTest` |
| F7 | `PurchaseIdempotencyTest`, `SqlitePurchaseIdempotencyTest` |
| F8 | `MessagesTest` |
| M1 | `GuiSearchTest` |
| M2, M3 | `MarketItemFactoryTest`, `SellKeyTest` |
| M4 | `AuctionCollectionTest` |
| M5 | `StocksPermissionTest` |
| M6 | `AuctionBinSnapshotTest` |
| M7 | `WebPurchaseExecutorTest` |
| M8 | `MarketItemsDupTest` |
| M9 | `MarketItemsOrderItemsTest` |
| M10 | `IsSimilarDedupTest` |
| M11 | `DatabaseMigrationRollbackTest` |
| M12 | `VaultInstallerTest` |
| M13 | `DashboardAuthTest` |
| M14 | `OfflineEarningCurrencyTest` |
| M20 | `ListingFeeResultTest` |
| M21 | `EconomyAdminMoneyResultTest` |
| L1 | contract (the update check runs once per enable) |
| L2 | `ItemDiscoveryListenerTest` |
| L3 | `CustomItemDisableFlushTest` |
| L4 | `RetentionPurgeTest` |
| L5 | `MoneyRoundingTest` |
| L6 | `PurchaseUnitsMessageTest` |
| L7 | contract (the api key stays out of the log) |
| L8 | `DashboardCorsTest` |
| L9 | `ci/test_money_amount.js` |

### Notes

- Every fix above ships with a test that fails on the old code, and every test was mutation-verified: the target line was changed back and the test was watched to fail.
- `config-version` moved from 2 to 8 over the release. The config is migrated on startup and the console says so. The database schema is at v9 (v8 adds the dashboard's purchase claims, v9 the auction purchase marker) and is migrated on startup as well.
- The money API was moved onto the honest methods one call site at a time. Each move is in its own commit with its own test, so a money change is never hidden inside a bigger one.
- The ten call sites that ignored the money result are covered by C6, H12, M20 and M21. Each one checks the result now, and each has a test that fails on the old code. The window path of M20 needs a chat prompt and a window rebuild to reach, so it is guarded by a static contract instead.
- The static contract checks in `ci/check_issue_fixes.py` were extended with every fix in this release, and each new contract was mutation-verified as well.

## v1.5.4.1 - Dashboard Market Item Identity, and an honest money API

### Breaking Changes

- **Money operations are now synchronous on the calling thread (economy)** *(fixes C3-core)* - `withdraw`, `withdrawIfSufficient` and `deposit` used to update the balance cache immediately, queue the database write on an async task, and return. They now hold the write lock, write, and return the row count of the write itself. On a server whose database is remote this means the calling thread waits for the write, so **an admin will see main-thread latency on money operations that used to be instant**. This is not incidental: a method that returns before its write lands cannot report whether the write happened, and every money caller in the plugin was being told the money moved when it might not have. The read path is unchanged, `getBalance` already read through to the database on a cache miss.

- **Two web money paths now refuse rather than proceeding on a refused write (web)** *(fixes H3c)* - a web or cloud purchase whose charge the database refused now reports "Not enough funds" and delivers nothing, and a web sale whose payout failed now reports the failure and removes nothing. Neither path silently continued before.

### Security

- **Web purchases resolve the item from the entry, not the material (web)** *(fixes H3)* - `WebPurchaseExecutor.buy` and `CloudSyncManager.executeMarketWebBuy` both ended in `new ItemStack(material, amount)`. For a named entry that is the wrong item: the spawner's mob lives in its `BlockStateMeta` and the book's enchant lives in its `EnchantmentStorageMeta`, neither of which survives a plain `new ItemStack`. A player was charged the custom price and handed an empty spawner or an empty book. Both now call the factory.

- **Web sell may only take the item the entry names (web)** *(fixes H3b)* - `WebPurchaseExecutor.sell` resolved the price key to a `Material` and then counted and removed stacks with `getType()`. A key that failed to parse fell back to `Material.SPAWNER`. Every spawner is `Material.SPAWNER` and every enchanted book is `Material.ENCHANTED_BOOK`, so the material carries no identity at all for exactly the entries that need one. A player holding one bare spawner, or one pig spawner, could post a sale for `SPAWNER_IRON_GOLEM_SPAWNER` repeatedly: `countInInventory` counted it, `removeFromInventory` took it, and `deposit` paid the iron golem spawner price. Counting and removal now compare `isSimilar` against the stack the factory builds for the entry, and both use the *same* stack, so a stack can never be counted as one item and removed as another. `countSimilar` caps at the amount requested so a refusal cannot claim more than was asked for. `countInInventory` is kept for the fill-order path, which uses a material count only as an upper bound and delegates the real removal to `OrderManager.fillOrder`.

- **A refused charge no longer delivers an item, and a failed payout no longer eats items (web)** *(fixes H3c)* - `buy` called `withdraw` and ignored the answer, then handed the item over unconditionally. A web or cloud purchase that raced another one on the same account could be charged nothing and still receive the item. `sell` did the mirror image: it removed the seller's items first and then deposited, ignoring the deposit, so a failed payout destroyed the items for nothing. That is a real outcome rather than a theoretical one, since the scheduled trade volume query on the shared connection has been observed failing with "the database has been closed". Buy now charges before delivering and records no trade volume on a refusal; sell now pays before taking. An unknown price key is refused before any money moves in either direction.

- **The money API reports what the database actually did (economy)** *(fixes C3-core)* - `withdraw` and `withdrawIfSufficient` decided affordability from the balance cache, queued the guarded `UPDATE ... AND balance >= ?` asynchronously, and returned before it ran. When the cache and the database disagreed, which is exactly what happens when a web purchase and an in-game purchase touch one account at once, the UPDATE matched no rows, the old code reloaded the balance and gave up quietly, and the caller was still told the money had been taken. All three money methods now return the real row count of the write. The guarded UPDATE is the only authority on affordability, so the cache no longer over-refuses either.

  New `transfer(from, to, amount, currency)` runs both legs in one transaction on the shared connection under the write lock, so a failure on either leg rolls the other back. Transferring to yourself is a successful no-op.

  Scope lock for this release: the only call sites moved onto the honest API are the two web money legs above. The auction bid path and every other caller keep their current behaviour and are migrated in v1.5.5. This is deliberate. Two consumers is the smallest possible canary for a change to the money API, with the full suite watching it, and the rest of the plugin should not be the first thing to meet it.

- **`MarketItemFactory` (market, new file)** - extracted from the private `ShopGUI.buildTransactionItem`, which was already correct, which is why the in-game path was unaffected and the two web paths were not. `ShopGUI.buildTransactionItem` is now a one-line delegation, so all three call sites share one implementation. Exposes `build`, `build(plugin, entry, amount)`, `entryForKey` and `buildForKey`. An unresolvable key returns `null` and callers refuse on it rather than substitute a default.

  Key resolution goes through the entry cache only. The old code guessed a material from the key, first assuming `SPAWNER` and later falling back to `Material.matchMaterial`. Every market item, plain or named, is cached under the same key its price is stored under, so a key missing from the cache has no price and the caller refuses it on price regardless. The guess could therefore only ever reach a refusal, while still being able to construct an item that is not a market entry at all.

  Verified against all 80 spawner entries, all of which map to a real `EntityType`, and all 125 enchanted book entries.

### Tests

- **`EconomyMoneyApiTest` (economy, new file, 19 tests)** - over a real SQLite file, built from the production `Schema` classes rather than copied. Covers all six cases the fix plan requires. Two fail on the old verdict, reproduced inside the new signature by deciding from the cache and reporting success without reading the row count: a stale cache claiming affordability still produced a phantom withdrawal, and a stale cache in the other direction refused a withdrawal the database could fund.

- **`MoneyInvariantTest` (economy, new file)** - the ledger harness every later money test uses. It sums `player_balances`, `offline_earnings` and the unfilled remainder of every active buy order, which is where escrow lives. It deliberately asserts three things rather than one: `assertMoneyUnchanged` for value merely moving between accounts, `assertMoneyMintedBy`, and `assertMoneyBurnedBy`. A withdrawal out of thin air is a burn rather than a movement, because nothing in the ledger owes that player anything, and a test that withdraws and expects the sum unchanged is asserting that the money came from nowhere.

- **`WebSellIdentityTest` (web, new file, 13 tests)** - drives the private `sell` method reflectively, since `PurchaseQueue.Purchase` is package private in `com.aureleconomy.webstore`. Every held stack reports `SPAWNER` or `ENCHANTED_BOOK` from `getType()`, whichever identity it claims, which is what a bare spawner, a pig spawner and an iron golem spawner all really do, so only `isSimilar` can tell them apart. Fails 3 of 13 when the comparisons are reverted to `getType()`, including `a bare spawner was accepted as an iron golem spawner`. Fails `a failed payout leaves the seller's items alone` when the payout is moved back after the removal.

- **`WebBuyChargeTest` (web, new file, 4 tests)** - drives the private `buy` method the same way. `a refused charge delivers nothing at all` fails when the charge check is removed, and reports that the buyer received the item anyway. `a refused charge moves no trade volume` guards the other half, because recording volume for a sale that never happened walks the market price on phantom trades. `InventoryUtils.hasSpace` is stubbed, since it is a real static call that asks the material for its max stack size and reaches `org.bukkit.Registry`.

- **`MarketItemFactoryTest` (market, new file, 13 tests)** - covers the dispatch and the mob type, and walks every spawner and book entry in `MarketItems`. Fails 8 of 13 on the pre-fix behaviour.

- **`ci/test_currency.js` (ci, rewritten)** - was failing at HEAD and unrelated to this work. Commit `af05452` ("drop the currency badge from market cards") deleted `currencyBadge` from `app.js`, but the test still sliced a region out of `updateBalanceDisplay` and asserted the symbol was stripped from the balance string. The badge was removed deliberately, so asserting on it could never pass again. Rewritten against the current behaviour, the shared `money(amount, currency, symbol)` helper that replaced it. Decimal-separator assertions are locale-agnostic, because `toLocaleString` groups per the viewer's locale and the suite would otherwise fail on a comma-decimal machine.

### Notes

- Both web item-construction test classes and the factory test intercept `new ItemStack` with `Mockito.mockConstruction` rather than really constructing stacks. `new ItemStack` reaches `Material.asItemType` and then `org.bukkit.Registry`, which throws `IllegalStateException: No RegistryAccess implementation found` with no server running. Every existing test in this suite already mocks `ItemStack` for the same reason. A stub `RegistryAccess` was considered and rejected: it would have made the enchantment assertions pass against a fake, which is worse than not testing them.
- `MarketItems.createEnchantedBook` is pre-existing code reached through the factory and is not retested. Parsing it needs real `Enchantment` instances, and the fix is only that the factory reaches it at all with the entry's stored name, which is what the two web paths never did.
- `SellGUI` does match by `getType()` when it pulls items into the sell area, but `calculateAndPrompt` then prices every item from its own key, reading the spawner's block state, so a pig spawner pulled in by type is priced as a pig spawner. The in-game path is not exploitable, which is consistent with the fix plan rating it M2 and medium rather than critical. `CloudSyncManager` has no material-only matcher on a sell route; the one `getType()` comparison it has is the fill-order gate whose real removal is delegated.
- No config or schema change. `config-version` stays at 2 and `LATEST_SCHEMA_VERSION` stays at 6.
- Version bumped to `1.5.4.1` in `build.gradle.kts`, in both `plugin.yml` files, and in all three module build files, which each hardcode the release string three times (`version`, `archiveBaseName`, and the `Implementation-Version` manifest attribute).

## v1.5.4 - Version Checker & Cloud Dashboard Hardening

### Breaking Changes

- **`web.local.host` is now respected (web)** - the local dashboard's HTTP server was hardcoded to listen on every network interface, so the `host` setting in `config.yml` did nothing and `localhost` was never actually enforced. On a publicly reachable Minecraft host this exposed the dashboard, and the session link in its URL in cleartext, to anyone who found the port. The server now binds where your config says. **If you run `mode: local` and reach the dashboard from another machine, add `host: "0.0.0.0"` under `web.local`** - a wildcard bind is still supported and the plugin now warns you in the console when you use one.

### Security

- **Session endpoints now require the server API key (web)** - the endpoints that create and update player sessions, and the one that confirms a purchase, were not checking credentials. Anyone who knew or could guess a server ID could have created a session for it and read player balances, or confirmed purchases on its behalf. All three now require the server's API key and reject anything else. If you run a local dashboard, the dashboard's own session handling was unaffected, but please rotate your API key out of caution.
- **Local dashboard is protected against framing (web)** - any website could previously embed your dashboard in an iframe and clickjack the Buy and Sell buttons. `Content-Security-Policy`, `X-Frame-Options` and `X-Content-Type-Options` are now sent, framing is restricted to your own origin, and player data is marked `no-store` so it is not kept in browser caches. The content security policy needs no exceptions, so there is no list of hashes to maintain when the dashboard changes.
- **Sessions can be revoked on demand (web)** - a new `POST /logout` endpoint invalidates a session link immediately, rather than leaving it usable until an hour of inactivity passes. Sessions were already cancelled when a player disconnects.

### Plugin Changes

- **Updated to the current stable Paper builds** - the CI matrix previously compiled and tested against Paper 26.2 build 40 and 26.1.2 build 72, both of which have since shipped newer stable builds. The matrix now uses 26.2 build 132 and 26.1.2 build 74, and the release job downloads the matching server jars so the integration tests run against the same builds you download. 1.21.11 stays on build 132
- **Version Checker**: On server startup, Aurelium now asynchronously queries the Modrinth API to check if you are running the latest version for your server's Minecraft version. If you are behind, a console message is logged:
    - `[Aurelium] You are X versions behind based on your server's Minecraft version. Latest is X.Y.Z, you have A.B.C.`
    - `[Aurelium] Download the latest version at: https://modrinth.com/plugin/aurelium/versions`
    - The check is non-blocking and runs on an async thread, so it does not impact server startup time
    - All log messages are prefixed with `[Aurelium]` so they are clearly identifiable
- **Cloud Dashboard Key Rotation**: The plugin now sends the previous API key as `X-Current-Api-Key` header during registration, allowing legitimate server restarts with rotated keys to re-register without manual intervention. On successful key rotation, the plugin automatically saves the current key as `prev-api-key` in config for future restarts
- **REGISTRATION_SECRET Support**: Admin-only endpoints on the web dashboard now require a `REGISTRATION_SECRET` environment variable to be set - rejects with 403 if missing, preventing unauthenticated access when the secret is not configured
- **Cloud dashboard has moved** - the dashboard is now hosted at `https://aurelium.alwaysdata.net`, replacing the previous address. Configs pointing at the old address, or at any other dashboard you had configured, are rewritten automatically on startup and the change is logged, so there is nothing to change by hand
- **RCON reconnection (web)** - the dashboard recovers on its own if the connection to the server drops, instead of requiring a restart
- **Reloads no longer stall on shutdown (web)** - the dashboard's request threads are now shut down cleanly when the plugin disables, so a `/reload` no longer leaves threads running or holds the port
- **Spawners are buyable again (market)** - every spawner read back as 0. All 52 spawners are `Material.SPAWNER`, so the material alone cannot tell them apart and each one is stored under a composite key made from the material and the display name, for example `SPAWNER_IRON_GOLEM_SPAWNER`. The fourteen read sites passed the display name on its own, `Iron Golem Spawner`, which is never a key that exists, so `getBuyPrice` returned its zero default. Spawners were unbuyable, valued at nothing on the dashboard, and wrote a flat 0 into price history. `MarketManager.entryKey()` now builds the key for both sides. Two sites that branched on whether an entry was a spawner were simplified rather than patched, since `entryKey` already falls back to the material key when there is no custom name, which removes the shape of the bug instead of leaving two branches to keep in step. No config change is needed
- **The plugin no longer overwrites dashboard data (cloud)** - the pending-purchase check was posting a 23-byte empty snapshot to `/api/sync`, which is the snapshot-publish route, every 30 seconds. Each poll replaced the server's real data with nothing. It now reads from a new read-only `GET /api/:server_id/pending-purchases`. A second fault was on the receiving end: axum's default body limit is 2 MB and a real snapshot is about 3.3 MB, so even a correct upload was rejected. The limit is now 16 MB, which leaves headroom on a small host without leaving the door open
- **Player session links are far smaller (cloud)** - the `/player` endpoint returned the entire item snapshot, about 3.3 MB, on every poll, and nothing read it. The snapshot has been removed, taking that response from 3339 KB to 0.3 KB
- **Purchases confirm without a timeout (cloud)** - the dashboard polls `GET /api/:server_id/purchase-status` to learn whether a purchase landed. That endpoint had never been implemented, so every buy waited the full 20 seconds and then reported a timeout regardless of outcome. It now returns the real state

### Dashboard Frontend

- **Buttons work under a strict content security policy** - the dashboard used inline click handlers, which a strict policy blocks outright. They are now bound from the page's own script, so the dashboard can be served with `script-src 'self'` and no exceptions. This is also why the security header added earlier in this release no longer breaks the Buy, Sell, Bid and confirm buttons
- **Google Analytics removed** - it required third-party script on a page showing player balances, and its inline bootstrap would have needed a policy exception. It was only ever configured with a placeholder ID, so no analytics data was being collected.
- **The price history chart can be opened again (web)** - the trend sparkline next to each item never opened anything, so the chart could not be reached from the dashboard at all, even though the code to draw it was already there. The sparkline is now a button that opens the price history for that item, and it works with the keyboard as well as the mouse. Items without enough history still show `no data` inline instead of opening a modal that has nothing to show
- **The price history chart is readable now (web)** - the canvas was drawn at half the size it was displayed at, so the axis labels came out about 5 pixels tall and the dates overlapped into an unreadable pile. The chart now draws at its real size, sharp on any display. The first and last dates are labelled, and the lowest price is drawn inside the plot so it no longer collides with them
- **Missing item icons no longer spam the console (web)** - the fallback that walks a chain of icon URLs when a texture fails to load was being blocked by the content security policy. It now works, and stops after the final attempt instead of retrying
- Apart from the sparkline now showing a hover and keyboard-focus outline, the security work in this release left the dashboard rendering identically before and after
- **Purchases no longer report a false timeout (web)** - see the purchase-status note above. The dashboard waits for the server to confirm, and the server had nothing to answer with, so a completed purchase still looked like a failure
- **The chart shows values on hover (web)** - a crosshair follows the pointer with a dot on the line and a tooltip giving the price and time. Price history for a page is fetched once and cached for the rest of the visit, instead of refetching all of it every time a chart opens
- **The chart window fits the chart (web)** - widened from 420px to 1100px, with the canvas at 1050 by 520
- **The currency badge is gone from market cards (web)** - it duplicated what was already on the card and pushed the prices out of alignment

### CI Changes

- **Cloud Registration CI Test**: New `cloud-registration-test` CI job that starts a fresh Paper server with a unique server-id/api-key, warms up the cloud dashboard, and verifies successful registration by grepping server logs for "Cloud dashboard registered" - catches registration regressions before release
- **VersionChecker CI Test**: Non-blocking test that verifies the Modrinth version check runs without errors (network failures are non-fatal)
- **MySQL verified on every run** - the checks that verify a MySQL-backed server writes correctly were not actually reading the values back, so they passed or failed for the wrong reason. They now check what they claim to, and the MySQL job is green for the first time
- **New guards against the regressions fixed in this release**: one checks the dashboard's parameter binding so a broken query cannot be mistaken for a database that is not writing, and another checks the local server's bind address, response headers and shutdown so the issues above cannot silently return
- Explicit timeouts on the long-running jobs, so a stuck server fails the run instead of holding it open
- **Test servers deregister themselves (ci)** - each CI job that registers a server with the production dashboard now deletes its registration afterwards, run with `if: always()` so it happens even when the job fails. New `DELETE /api/:server_id`, authenticated with the server's own key, plus `ci/cleanup-registration.sh`. It treats 401 and 403 as success, because the API cannot tell a wrong key from an absent server without leaking whether that server exists, and it always exits 0 so cleanup never masks a real failure. A backlog of 295 dead test servers was purged from the dashboard, taking its database from 132 MB to 3.4 MB
- **The restart cycle test pins its server id (ci)** - it previously let the plugin generate a random one that nothing recorded, so there was no way to clean the registration up afterwards

---

## v1.5.3 - Paper 26.2 Support & Web Dashboard Overhaul

### Plugin Changes

- **Paper 26.2 (build 40) Support**: Full compatibility with Paper 26.2 alpha — CI matrix now builds and tests against 26.2, 26.1.2 (build 72), and 1.21.11 (build 132)
- **ViaVersion 5.10.1-SNAPSHOT** & **ViaBackwards 5.10.1-SNAPSHOT**: Updated protocol support for cross-version connectivity
- **Node.js 24** in CI: Updated from Node 22 (deprecated June 2026) for mineflayer test jobs
- **SQLite Race Condition Fix**: `DatabaseManager.getConnection()` and `close()` now `synchronized` to prevent concurrent access issues on async threads
- **Cloud Dashboard Registration**: Failure logs now at `ERROR` level (was `WARN`) — registration failures are actionable and should be visible
- **CI Heredoc Fixes**: Corrected bash heredoc escaping in workflow YAML (`<< \'PROPS\'` vs `<< \\\'PROPS\\\'`) preventing server.properties corruption
- **MySQL 8.0 Compatibility**: Docker service configured with `mysql_native_password` auth plugin; JDBC URL includes `allowPublicKeyRetrieval=true`
- **54 In-Game CI Tests**: Full RCON-based test suite covering economy commands, auctions, orders, and web dashboard integration across all 3 Paper versions

### Website Changes ([WebMarketMC](https://github.com/APPLEPIE6969/WebMarketMC))

- **Astra DB Persistence**: Full rewrite of `server.js` with write-through cache, startup cache load from all pages (paginated), and automatic fallback to in-memory mode when no `ASTRA_TOKEN` is set
- **AES-256-GCM Field-Level Encryption**: All sensitive data stored in Astra DB is encrypted at rest — `api_key`, `session_token`, `player_uuid`, `balances_json`, and `result_json`. Uses deterministic HMAC-SHA256 for session primary keys (stable across restarts) and random-IV AES-256-GCM for everything else. Backward compatible: old plaintext data is read as-is. Server refuses to start with `ASTRA_TOKEN` but no `ENCRYPTION_KEY` (fail-closed)
- **Write-Through Integrity**: Failed Astra DB writes now return 503 to the caller instead of silently succeeding with cache-only data — no more data loss on restart after a failed write
- **Transport Error Handling**: `astraFetch()` and `astraQuery()` catch timeout/network errors and return structured `{ ok: false }` instead of throwing into route handlers
- **Session Cache Consistency**: `sessionCache` keyed by `tokenHash(token)` everywhere — startup load, session creation, lookup, and cleanup all use the same HMAC-based key, so persisted sessions survive restarts
- **Input Validation Hardening**: Buy amounts validated with `Number()` + `Number.isInteger()` (no more NaN bypass); auction/order IDs validated with `Number()` + `Number.isFinite()` + `Number.isInteger()` (no more partial parses like `parseInt('12abc')`)
- **Auction Modal Quantity Selector**: BIN auctions with stacked items now show +/- quantity buttons (1 to remaining), per-unit price, and live total cost calculation
- **Currency Display**: Uses each item's assigned currency instead of hardcoded dollars
- **Auction Quantity Display**: Listings show available quantity, remaining count, and per-item price
- **Auction Category Sidebar**: Auction page now has the same sidebar layout as the market page, with filters for All Listings, BIN Listings, and BID Listings
- **Empty State Messages**: Category filters with no results show "No auctions in this category" with smooth animation instead of falling back to showing all auctions
- **Modal Close Animations**: Confirm bid/purchase modals now animate closed smoothly instead of vanishing instantly
- **Quantity Button States**: Plus button grays out at listing limit, minus button grays out at quantity 1
- **BIN Modal Label**: Shows "Price (per item)" instead of "Your Bid (per item)" for buy-now listings
- **Minecraft Item Icon Fallback Chain**: 26.2 item -> 26.2 block -> 26.1 item -> 26.1 block -> 1.21.11 item -> 1.21.11 block -> box icon SVG
- **RAM-Based Registration Queue**: OOM protection with configurable limits (`MAX_RAM_MB=500`, `MAX_QUEUE_SIZE=50`) for Render free tier
- **CQL Injection Fix**: Parameterized queries in `astraQuery` function (was string interpolation)
- **Security Audit**: Verified no dupe/money bypass vulnerabilities in purchase flow; IDOR protection on purchase-status endpoint

---

## v1.5.2 - Custom Item Display Name Fix

### Fixes

- **Market Custom Item Display Names**: Discovered custom items now show their configured display name in the market (alerts, GUI, price lookups) instead of falling back to raw material name. Previously, `MarketManager.addCustomMarketItem()` created `MarketEntry` with only material and price, discarding the display name — auction messages already worked correctly, but market-side name resolution did not.

---

## v1.5.1 - Cloud Dashboard URL Fix

### Fixes

- **Cloud Dashboard Registration**: Fixed cloud dashboard sometimes not registering.

---

## v1.5.0 - Custom Item Scanner & Stability Improvements

**Aurelium now automatically discovers custom items from popular third-party plugins and integrates them seamlessly into your server market—no manual configuration required.**

### New - Auto Custom Item Detection (Scanner)

- **UnifiedItemScanner**: Automatically detects custom items from installed third-party plugins on server startup and via `/customitems scan`
  - Supported plugins (via reflection, zero hard dependencies): ItemsAdder, Oraxen, MMOItems, MythicMobs, ExecutableItems, Nexo, SX-Item
  - Each plugin API is accessed via reflection only—no compile-time dependencies required
- **Cross-Plugin Deduplication**: If the same item is registered by multiple plugins (e.g., ItemsAdder ruby_sword and MMOItems SWORD:RUBY_BLADE), it is deduplicated by canonical ID and stored as a single entry in `custom_items`
- **Config Override Sync**: Discovered items are written to `config.yml` under `discovered-items:` with source plugin, display name, material type, and default buy/sell prices
  - Server owners can edit prices/flags in config, and changes persist across restarts
- **Database schema v2**: Added `custom_items` table for persistent custom item tracking with automatic v1-to-v2 migration
- **Thread-Safe Scanning**: All scan operations run async with proper locking to avoid race conditions during startup
- Custom items appear in the market with proper display names and configurable pricing

### New - /customitems Command

- **Full management commands** for discovered custom items:
  - `/customitems scan` — Force rescan of all supported plugins
  - `/customitems list` — View all discovered custom items
  - `/customitems info <id>` — Show details for a specific item
  - `/customitems reload` — Reload config overrides from disk
  - `/customitems toggle <id>` — Enable or disable a discovered item in the market
  - `/customitems price <id> <buy> [sell]` — Set buy/sell prices for a discovered item

### Fixes

- **DatabaseManager DDL Propagation**: `createTables()` now re-throws `SQLException` if `custom_items` table creation fails, preventing schema version mismatch on fresh MySQL installs
- **Cloud Dashboard Retry Logic**: HTTP 4xx/5xx errors stop retrying immediately (permanent errors); only transient errors (network, DNS) retry with backoff
- **CustomItemRegistry Concurrency**: Fixed race conditions in `register()`, `upsert()`, and `clear()` — all write operations now use proper read-write locking
- **MarketItems Price Clamping**: Fixed inverted floor/ceiling clamping when `buyPrice` was unset (-1 sentinel), preventing price recovery drift toward -1
- **Auction Display Names**: Auction messages now show custom display names instead of raw material types (uses `PlainTextComponentSerializer` for safe Component handling)
- **MySQL 8.0.20+ Compatibility**: Replaced deprecated `VALUES(col)` syntax with modern `AS new` alias syntax in all upsert queries

### Testing

- Expanded MySQL CI test suite: scanner integration, dedup accuracy, schema migration, custom_items persistence
- Mineflayer in-game tests: 96/96 pass covering economy commands, auction lifecycle, and customitems subcommands
- All CI jobs pass: build, smoke-test, ingame-test, mysql-test, scanner-mysql, custom-item-detection, custom-items-persistence

### Platform

- Targets **Paper 26.1+** (Java 25, api-version: '26.1')
- Uses Paper's `RegistryAccess` / `RegistryKey` API for enchantment lookups
- CI tested against Paper 26.1.2

---

## v1.4.5 - MySQL & Auction House Fixes

**MySQL 8.0.20+ compatibility and auction display name improvements.**

### Fixes

- **MySQL 8.0.20+ Compatibility**: Replaced deprecated `VALUES(col)` syntax with modern `AS new` alias syntax in all upsert queries
- **Auction Custom Display Names**: Auction messages now show custom item display names instead of raw material types (uses `PlainTextComponentSerializer` for safe Component handling)
- **PreparedStatement Param Mismatch**: MySQL upserts now only set the parameters they actually use (4th param was SQLite-only)

### Testing

- Added expanded MySQL CI test suite (10 tests) running against MySQL 8.0 service container
- All 4 CI jobs pass: build, smoke-test, ingame-test, mysql-test

### Platform

- Targets **Paper 26.1+** (Java 25, api-version: '26.1')
- Uses Paper's `RegistryAccess` / `RegistryKey` API for enchantment lookups
- CI tested against Paper 26.1.2

---

## v1.4.3 - CI & Testing Infrastructure

**Automated in-game testing ensures every command works correctly on Paper 26.1.2.**

### Testing

- Added RCON-based in-game command testing to GitHub Actions CI (25 tests covering all commands)
- `/bal` variants, `/eco` admin commands, player-only command rejection
- All tests pass on every push

---

## v1.4.2 - Security & Performance Hardening

**This update is mandatory for all servers using the web dashboard.**

### Security

- Session tokens now use cryptographically secure `SecureRandom` (256-bit) instead of `UUID.randomUUID()`

### Performance

- Cloud sync retries no longer block ForkJoinPool threads (uses Bukkit scheduler)
- Offline earnings cleanup uses bulk DELETE instead of N+1 queries

### Fixes

- Fixed BungeeCord/Velocity balance sync — player data now refreshes from MySQL on server switch
- Added proper exception logging to previously empty catch blocks

---

## v1.4.1 - Web Stability Hotfix

### Fixes

- Cloud sync automatically reconnects if render server restarts (Fixes 403 Invalid server ID)

---

## v1.4.0 - Security, Enchantments & Cleanup

### New

- Enchantment books have individual prices based on rarity and level
- Added 1.21.11 enchantments: Breach, Density, Wind Burst
- Web dashboard balance updates instantly after in-game transactions

### Fixes

- `/bal` permission check fixed
- SellGUI total display fixed
- Market GUI prices update after transaction
- AH cancellation flicker fixed
- Collection bin item drop fix
- "All Items" button filter fix
- Cloud sync HTML spam fix

### Security

- Economy/market/auction transactions are atomic (no duping)
- Auction bids use price-checked SQL
- Web purchases deduplicated
- All GUIs lock shift-click and drag
- SellGUI locks price at review time
- CORS is configurable whitelist

### Internal

- All money math uses BigDecimal
- Market item prices moved to `market-items` in config
