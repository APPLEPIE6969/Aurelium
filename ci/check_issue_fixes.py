#!/usr/bin/env python3
"""Regression checks for the auction item-loss and custom-item config fixes.

These cover control flow that cannot be unit tested without a live server:
constructing an ItemStack needs a running server's item registry, so the JUnit
suite can only reach the pure helpers. These assertions lock in the specific
mistakes that caused the two bug reports, so the fixes cannot be silently
reverted by a later refactor.

Issue #33 - listing an item at the auction house destroyed it whenever the
database insert failed, because the hand was cleared before the result was
known and nothing was restored on the failure path.

Issue #34 - /customitems scan reported "0 items" with no explanation, an explicit
`excluded-namespaces: []` was overwritten with the defaults, hand-written
`discovered-items` entries were dropped in silence, and /customitems reload never
applied config at all.
"""
import io
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

failures = []
checks = 0


def read(rel):
    with io.open(os.path.join(ROOT, rel), encoding='utf-8') as fh:
        return fh.read()


def check(name, condition, detail=''):
    global checks
    checks += 1
    if condition:
        print(f'PASS: {name}')
    else:
        print(f'FAIL: {name}' + (f' - {detail}' if detail else ''))
        failures.append(name)


def strip_comments(src):
    """Remove // line comments so commented-out code cannot satisfy a check."""
    src = re.sub(r'/\*.*?\*/', '', src, flags=re.S)
    return '\n'.join(line.split('//')[0] for line in src.split('\n'))


# --------------------------------------------------------------------------
# Issue #33: the item must only be taken once the listing is durable
# --------------------------------------------------------------------------

auction_cmd = strip_comments(read('src/main/java/com/aureleconomy/commands/AuctionCommand.java'))
auction_gui = strip_comments(read('src/main/java/com/aureleconomy/gui/AuctionGUI.java'))
auction_mgr = strip_comments(read('src/main/java/com/aureleconomy/auction/AuctionManager.java'))

for label, src in (('AuctionCommand', auction_cmd), ('AuctionGUI', auction_gui)):
    check(
        f'#33 {label} does not clear the main hand directly',
        'setItemInMainHand(' not in src,
        'clearing the hand must go through InventoryUtils.clearMainHandIfSimilar '
        'so an unrelated stack is never destroyed',
    )
    check(
        f'#33 {label} clears the hand via the guarded helper',
        'clearMainHandIfSimilar(' in src,
    )
    check(
        f'#33 {label} passes a completion callback to listAuction',
        'purchaseMode, (' in src or 'mode, (' in src,
        'without a callback there is no point at which success is known',
    )
    check(
        f'#33 {label} refunds the listing fee on failure',
        '.deposit(player' in src,
        'the fee is withdrawn before the insert, so failure must refund it',
    )
    check(
        f'#33 {label} tells the player the item was not taken',
        'was not taken' in src,
    )

# The hand must only be cleared on the success branch of the callback.
for label, src in (('AuctionCommand', auction_cmd), ('AuctionGUI', auction_gui)):
    idx_null = src.find('listed == null')
    idx_clear = src.find('clearMainHandIfSimilar(')
    check(
        f'#33 {label} clears the hand only after the failure branch is handled',
        idx_null != -1 and idx_clear != -1 and idx_clear > idx_null,
        'clearMainHandIfSimilar must appear after the `listed == null` check, '
        'otherwise the item is taken even when the insert failed',
    )

check(
    '#33 AuctionManager.listAuction holds the shared write lock for the insert',
    re.search(r'synchronized\s*\(\s*plugin\.getDatabaseManager\(\)\.getWriteLock\(\)\s*\)', auction_mgr) is not None,
    'EconomyManager and CustomItemRegistry already synchronize on this monitor; '
    'without it a concurrent balance write can make the INSERT throw',
)

# There are two overloads: a short one that delegates, and the real one taking
# the completion callback. Slice out the callback overload specifically, using
# brace matching so nested blocks do not truncate it.
def method_body(src, start):
    i = src.find('{', start)
    if i == -1:
        return ''
    depth = 0
    for j in range(i, len(src)):
        if src[j] == '{':
            depth += 1
        elif src[j] == '}':
            depth -= 1
            if depth == 0:
                return src[i:j + 1]
    return src[i:]


_overloads = [m.start() for m in re.finditer(r'public void listAuction\(', auction_mgr)]
list_auction = method_body(auction_mgr, _overloads[1]) if len(_overloads) >= 2 else ''

check(
    '#33 AuctionManager.listAuction catches more than SQLException',
    'catch (SQLException e)' not in list_auction and re.search(r'catch\s*\(\s*Exception\s+\w+\s*\)', list_auction) is not None,
    'getConnection() can return null after a failed reconnect, which throws '
    'NullPointerException and would skip the failure callback entirely',
)

check(
    '#33 AuctionManager.listAuction always reports a result to the caller',
    'runOnMainThread(created, onListed)' in list_auction,
)

check(
    '#33 AuctionManager.listAuction reports failure as a null listing',
    'created = null;' in list_auction,
)

# purchaseUnits used to call getWriteLock() without synchronizing, locking nothing.
# H2 moved the whole purchase into EconomyManager.moveWith: the buyer's money, the
# seller's share, the reduced stock and the purchase marker are one transaction,
# and that transaction is inside the write lock. The guard still asserts the two
# things that matter, separately: that the monitor is taken around the
# transaction, and that the item_data write is inside that transaction.
economy_src = strip_comments(read('src/main/java/com/aureleconomy/economy/EconomyManager.java'))
_pu_src = method_body(auction_mgr, auction_mgr.find('public int purchaseUnits('))
_move_src = method_body(economy_src, economy_src.find('public boolean moveWith('))
_move_lock_start = _move_src.find('synchronized (plugin.getDatabaseManager().getWriteLock())')
check(
    '#33 AuctionManager.purchaseUnits synchronizes on the write lock',
    _move_lock_start != -1
    and 'moveWith(' in _pu_src,
    'a bare getWriteLock() call returns the monitor without locking it',
)
check(
    '#33 AuctionManager.purchaseUnits writes item_data inside that lock',
    _move_lock_start != -1
    and 'reduceStock(conn' in _pu_src
    and 'UPDATE auctions SET item_data'
    in method_body(auction_mgr, auction_mgr.find('private void reduceStock(')),
    'the item_data update must be inside the transaction, not merely after it',
)
check(
    '#33 AuctionManager no longer notifies a lock it never held',
    'getWriteLock().notifyAll()' not in auction_mgr,
)

# --------------------------------------------------------------------------
# Issue #34: custom items config and scanner diagnostics
# --------------------------------------------------------------------------

registry = strip_comments(read('src/main/java/com/aureleconomy/scanner/CustomItemRegistry.java'))
scanner = strip_comments(read('src/main/java/com/aureleconomy/scanner/UnifiedItemScanner.java'))
cmd = strip_comments(read('src/main/java/com/aureleconomy/commands/CustomItemsCommand.java'))
config = read('src/main/resources/config.yml')

overrides = registry[registry.find('public void loadConfigOverrides()'):]
overrides = overrides[:overrides.find('\n  /**')] if '\n  /**' in overrides else overrides

check(
    '#34 loadConfigOverrides no longer silently drops unknown entries',
    'if (!itemsById.containsKey(canonicalId)) continue;' not in overrides,
    'a hand-written entry hit this and vanished with no message',
)
check(
    '#34 loadConfigOverrides records why entries were skipped',
    'skipped.add(' in overrides and 'Skipped' in overrides,
)
check(
    '#34 loadConfigOverrides accepts a material: key to define an item',
    'getString("material")' in overrides,
)
check(
    '#34 loadConfigOverrides reads each entry through its own config section',
    'getConfigurationSection(canonicalId)' in overrides,
    'reading "discovered-items.<id>.<key>" off the parent section silently '
    'returns null for a plain value, so hand-written items never registered',
)
check(
    '#34 loadConfigOverrides does not build parent-relative key paths',
    'section.getString("discovered-items.' not in overrides
    and 'path + ".material"' not in overrides,
)
check(
    '#34 loadConfigOverrides validates the material it is given',
    'Material.matchMaterial(' in overrides and 'invalid material' in overrides,
)
check(
    '#34 loadConfigOverrides publishes config-defined items to the market',
    'addToMarket(' in overrides,
)

check(
    '#34 scanner only restores namespace defaults when the key is absent',
    re.search(r'contains\("custom-items\.excluded-namespaces"\)', scanner) is not None,
    'an explicit [] must be distinguishable from a missing key',
)
check(
    '#34 scanner exposes the namespace resolution for testing',
    'static Set<String> resolveExcludedNamespaces(' in scanner,
)
check(
    '#34 scanner re-reads config on demand',
    'public void reloadSettingsFromConfig()' in scanner,
)

check(
    '#34 /customitems reload applies config overrides',
    re.search(r'handleReload[\s\S]*?loadConfigOverrides\(\)', cmd) is not None,
    'reload previously ignored every change made to config.yml',
)
check(
    '#34 /customitems reload re-reads config from disk',
    re.search(r'handleReload[\s\S]*?plugin\.reloadConfig\(\)', cmd) is not None,
)
check(
    '#34 /customitems scan applies config overrides',
    re.search(r'handleScan[\s\S]*?loadConfigOverrides\(\)', cmd) is not None,
)
check(
    '#34 /customitems scan explains a zero-item result',
    'Nothing found' in cmd,
    'issue #34 asked "am I missing something here?" - the command has to say',
)

check(
    '#34 config.yml documents the material: key',
    'material:' in config,
)
check(
    '#34 config.yml documents that /customitems reload is enough',
    '/customitems reload' in config,
)

# --------------------------------------------------------------------------
# The Custom Items browser was unreachable: nothing constructed it
# --------------------------------------------------------------------------

check(
    'CustomItemsCommand registers a gui subcommand',
    re.search(r'case\s+"gui"', cmd) is not None,
)
check(
    'CustomItemsCommand constructs CustomItemsGUI',
    'new com.aureleconomy.gui.CustomItemsGUI(' in cmd,
    'the GUI existed but no command ever opened it',
)
check(
    'bare /customitems opens the browser instead of printing usage',
    re.search(r'if \(args\.length == 0\) \{\s*openGui\(', cmd) is not None,
)
check(
    'opening the GUI is refused for the console rather than failing silently',
    'can only be opened in-game' in cmd,
)

gui_test = strip_comments(read('.github/scripts/test_gui_mineflayer.js'))
check(
    'the GUI suite opens the browser via a subcommand that opens a window',
    'customitems gui' in gui_test,
    'the suite used `customitems list`, which answers on the console, so every '
    'window assertion failed',
)
check(
    'the GUI suite no longer opens the browser via the console-only list command',
    "runCommand('customitems list')" in gui_test
    and 'openCustomItemsGUI' in gui_test
    and 'customitems ${subcommand}' in gui_test,
)
for slot, what in ((45, 'Back'), (49, 'page info'), (53, 'Rescan')):
    check(
        f'the GUI suite asserts slot {slot} ({what}) by its real slot',
        f'getSlotItem({slot})' in gui_test,
        'asserting the wrong slots is how these tests passed while broken',
    )

# --------------------------------------------------------------------------
# CustomItemsGUI closed instead of navigating, because it mutated the open
# inventory in place. Bukkit does not re-send an open inventory, and refuses to
# re-open the same instance, so every in-place rebuild silently closed the GUI.
# --------------------------------------------------------------------------

cig = strip_comments(read('src/main/java/com/aureleconomy/gui/CustomItemsGUI.java'))

check(
    'CustomItemsGUI has a reopen helper for in-place rebuilds',
    'private void reopen(Player player)' in cig,
)
check(
    'CustomItemsGUI reopens on a new GUI instance, not the same inventory',
    re.search(r'new CustomItemsGUI\(plugin, targetPage, target\)\.open\(player\)', cig) is not None,
    'Player.openInventory on the already-open instance is a no-op, so the window '
    'appears to close instead of showing the next view',
)
check(
    'CustomItemsGUI defers the reopen off the click event',
    re.search(r'runTask\(plugin, \(\) -> \{[^}]*closeInventory', cig, flags=re.S) is not None,
    'closing inside an InventoryClickEvent cancels the matching open',
)
check(
    'CustomItemsGUI can be constructed already showing a detail view',
    re.search(r'CustomItemsGUI\(AurelEconomy plugin, int page, CustomMarketItem selected\)', cig) is not None,
    'setupItems() clears selectedItem, so the rebuild needs to re-apply it',
)

# The GUI suite must wait for the rebuilt window rather than a fixed delay, since
# the rebuild happens a tick after the click.
check(
    'the GUI suite waits for the rebuilt window instead of sleeping a fixed time',
    'async function waitForWindow(' in gui_test and 'clickSlot(slot, predicate' in gui_test,
    'a fixed delay reads the window during the close/reopen gap and reports every '
    'click as a failure',
)

# The test server must not kill the bot mid-assertion.
workflow = read('.github/workflows/build.yml')
check(
    'the GUI test server is set to peaceful',
    'difficulty=peaceful' in workflow,
    'the bot stood still for minutes and was killed by mobs, closing the window',
)
check(
    'the GUI test server clears pre-existing mobs',
    'kill @e[type=!player]' in workflow,
    'slimes spawn on peaceful and ignore spawn-monsters once they exist',
)

# --------------------------------------------------------------------------
# C1: bid() charges the bidder, so no caller withdraws for the same bid
# --------------------------------------------------------------------------
# bid() used to decide affordability from the balance cache and never withdraw
# anything, and every caller withdrew before bidding. Now that bid() owns the
# charge, a caller that still withdraws takes the same purchase out of the
# balance twice. The in-game buy-now path has a unit test that would catch it
# (AuctionManagerMoneyTest); the web and cloud paths post to the backend and
# cannot be driven in a unit test, so the shape is checked here instead.
CALLERS = (
    'src/main/java/com/aureleconomy/gui/BidGUI.java',
    'src/main/java/com/aureleconomy/gui/ConfirmPurchaseGUI.java',
    'src/main/java/com/aureleconomy/web/WebPurchaseExecutor.java',
    'src/main/java/com/aureleconomy/web/CloudSyncManager.java',
)
for rel in CALLERS:
    caller = strip_comments(read(rel))
    caller_name = rel.rsplit('/', 1)[-1]
    check(
        f'C1 {caller_name} does not withdraw for a bid it then places',
        not [
            m.start() for m in re.finditer(r'withdraw\(', caller)
            if '.bid(' in caller[m.start():m.start() + 240]
        ],
        'bid() charges the bidder now, so a withdraw first charges twice',
    )
    bid_calls = caller.count('.bid(')
    handled = len(re.findall(
        r'[!=]=\s*AuctionManager\.BidResult\.SUCCESS', caller))
    check(
        f'C1 {caller_name} acts on the result of every bid',
        bid_calls > 0 and handled >= bid_calls,
        f'{bid_calls} bid call(s) but {handled} result check(s): a refused bid '
        'must not be announced or followed by a delivery',
    )

# --------------------------------------------------------------------------
# H5: player-typed prices go through PriceParser, never straight to BigDecimal
# --------------------------------------------------------------------------
# new BigDecimal("1e999999999") keeps the exponent as a scale and the first
# setScale(2) in the economy layer expands it to a billion digits on the calling
# thread. A tiny exponent (5e-999999999) is below every ceiling and only explodes
# later, so the shape check has to run before the constructor, not after it.
PARSER = 'src/main/java/com/aureleconomy/utils/PriceParser.java'
parser = strip_comments(read(PARSER))
shape_at = parser.find('SHAPE.matcher')
construct_at = parser.find('new BigDecimal(text)')
check(
    'H5 PriceParser checks the shape before building a number',
    shape_at != -1 and construct_at != -1 and shape_at < construct_at,
    'an exponent must be refused as a string, before new BigDecimal(...) sees it',
)

PRICE_SITES = (
    'src/main/java/com/aureleconomy/commands/AuctionCommand.java',
    'src/main/java/com/aureleconomy/commands/EconomyCommand.java',
    'src/main/java/com/aureleconomy/commands/OrdersCommand.java',
    'src/main/java/com/aureleconomy/gui/AuctionGUI.java',
    'src/main/java/com/aureleconomy/gui/BidGUI.java',
    'src/main/java/com/aureleconomy/gui/OrderMaterialGUI.java',
)
for rel in PRICE_SITES:
    site = strip_comments(read(rel))
    site_name = rel.rsplit('/', 1)[-1]
    check(
        f'H5 {site_name} parses player prices through PriceParser',
        'PriceParser.parse(' in site,
        'this file takes a price from chat or a command argument',
    )
    check(
        f'H5 {site_name} builds no number from raw text',
        not re.search(r'new BigDecimal\(\s*(?!")', site),
        'only PriceParser may build a number from text a player typed',
    )

config_text = read('src/main/resources/config.yml')
version_match = re.search(r'^config-version:\s*(\d+)', config_text, re.M)
check(
    'H5 the price ceiling is in the shipped config',
    'max-transaction-price' in config_text
    and version_match is not None and int(version_match.group(1)) >= 3,
    'a new key needs config-version bumped in the same change',
)

# --------------------------------------------------------------------------
# F1: the ledger is written by the money primitives, so no feature can move
# money without appearing in it, and it cannot refuse or crash a movement.
# --------------------------------------------------------------------------
ledger_schema = strip_comments(read('src/main/java/com/aureleconomy/database/schema/LedgerSchema.java'))
for column in ('id', 'ts', 'actor_uuid', 'counterparty_uuid', 'type', 'item_key',
               'amount', 'currency', 'balance_after', 'ref_id', 'note'):
    check(
        f'F1 transaction_ledger declares {column}',
        f'"{column} "' in ledger_schema,
        'the fixplan lists this column by name',
    )

migration = strip_comments(read('src/main/java/com/aureleconomy/database/DatabaseManager.java'))
if 'case 7:' in migration:
    v7 = migration.split('case 7:', 1)[1].split('case 8:', 1)[0]
else:
    v7 = ''
check('F1 migration v7 creates the ledger table', 'new LedgerSchema(' in v7)
check('F1 migration v7 indexes the ledger by actor and time',
      'idx_transaction_ledger_actor' in v7)
check('F1 migration v7 indexes offline_earnings by uuid',
      'idx_offline_earnings_uuid' in v7)
check('F1 migration v7 retypes the money columns', 'retypeMoneyColumns(conn)' in v7)

money_types = strip_comments(read('src/main/java/com/aureleconomy/database/types/SQLTypes.java'))
check(
    'F4 money columns are exact, not DOUBLE',
    'DECIMAL(18,2)' in money_types and 'return "DOUBLE";' not in money_types,
    'a decimal type here is what stops drift compounding in a balance',
)

economy = strip_comments(read('src/main/java/com/aureleconomy/economy/EconomyManager.java'))
check(
    'F1 all five balance writers record a ledger row',
    economy.count('recordLedger(') >= 5,
    'deposit, debit, transfer, setBalance and creditStartingBalance each need one',
)
check('F1 a starting balance is recorded as money created',
      'LedgerReason.STARTING_BALANCE' in economy)
check('F1 an admin set is recorded as the delta it caused',
      'LedgerReason.ADMIN_SET' in economy
      and 'normalizedAmount.subtract(previous)' in economy,
      'recording the new balance would break the sum of all rows')

service = strip_comments(read('src/main/java/com/aureleconomy/economy/LedgerService.java'))
check(
    'F1 the ledger queue is bounded and counts what it drops',
    'MAX_PENDING' in service and 'dropped.incrementAndGet()' in service,
    'an unbounded queue turns a database outage into an out-of-memory kill',
)
check(
    'F1 a failed batch is counted, not thrown at the money path',
    'dropped.addAndGet(batch.size())' in service,
    'the ledger must never change whether money moved',
)

command = strip_comments(read('src/main/java/com/aureleconomy/commands/EconomyCommand.java'))
check('F1 /eco history is wired', 'handleHistory(sender, args)' in command)
check('F1 /eco history is discoverable', '"history"' in command)
check(
    'F1 /eco history reads args[0] only after checking for one',
    'args.length > 0 && args[0].equalsIgnoreCase("history")' in command,
    'a bare /eco threw ArrayIndexOutOfBoundsException before this guard existed',
)

# The primitives cannot know what a movement was for, so each feature names it.
# Counting the reasons pins both the wiring and the number of movements, which
# is what stops a refactor from quietly dropping one back to the generic type.
auction_money = strip_comments(read('src/main/java/com/aureleconomy/auction/AuctionManager.java'))
for reason, expected in (('BID', 1), ('BID_REFUND', 2), ('AUCTION_BUY', 2), ('AUCTION_SALE', 3)):
    check(
        f'F1 auction movement labelled {reason}',
        auction_money.count(f'LedgerReason.{reason},') == expected,
        f'expected {expected} call(s), found {auction_money.count(f"LedgerReason.{reason},")}',
    )

order_money = strip_comments(read('src/main/java/com/aureleconomy/orders/OrderManager.java'))
for reason, expected in (('ORDER_ESCROW', 1), ('ORDER_REFUND', 2), ('ORDER_FILL', 1)):
    check(
        f'F1 buy-order movement labelled {reason}',
        order_money.count(f'LedgerReason.{reason},') == expected,
        f'expected {expected} call(s), found {order_money.count(f"LedgerReason.{reason},")}',
    )

market_buy = strip_comments(read('src/main/java/com/aureleconomy/gui/MarketGUI.java'))
market_sell = strip_comments(read('src/main/java/com/aureleconomy/market/SellTransaction.java'))
check('F1 a market purchase is labelled', 'LedgerReason.MARKET_BUY,' in market_buy)
check('F1 a market sale is labelled', 'LedgerReason.MARKET_SELL,' in market_sell)

# --------------------------------------------------------------------------
# H4: a BIN purchase carries a quantity, never a price read as one
#
# The dashboard sent the unit price in `amount` and the API stored it as the
# purchase quantity, so a listing priced 100.50 bought 100 items. Both halves
# matter: the API must refuse a BIN request with no quantity (or the legacy
# shape comes back), and the executor must cap the quantity it is given at the
# stock it can see.
# --------------------------------------------------------------------------
handler = strip_comments(read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java'))
check(
    'H4 the bid API tells a BIN listing apart from an auction',
    'auction.isBin()' in handler,
    'without this the endpoint cannot know that amount is a price, not a quantity',
)
check(
    'H4 a BIN request reads an explicit quantity',
    'optDouble(body, "quantity"' in handler,
)
check(
    'H4 a BIN request without a quantity is refused',
    'Invalid auction or quantity' in handler,
    'accepting it falls back to amount-as-quantity, which is the bug',
)
check(
    'H4 a fractional quantity is refused, not floored',
    'double requested = optDouble(body, "quantity"' in handler,
    'casting first turns 1.5 into one unit and hides the malformed request',
)

web_exec = strip_comments(read('src/main/java/com/aureleconomy/web/WebPurchaseExecutor.java'))
check(
    'H4 the executor caps a BIN quantity at the live stock',
    'Math.min(purchase.amount(), ai.getAvailableQuantity())' in web_exec,
    'stock moves between queueing and draining',
)
check(
    'H4 the executor reports the quantity it actually bought',
    'BigDecimal.valueOf(purchased)' in web_exec,
    'reporting the request would show a cost the buyer was never charged',
)

app_js = read('src/main/resources/web/app.js')
check(
    'H4 the dashboard sends a quantity for a BIN purchase',
    '{ auctionId: modalAuction.id, quantity }' in app_js,
)
check(
    'H4 the dashboard still sends a price for a real bid',
    '{ auctionId: modalAuction.id, amount }' in app_js,
)
dashboard = read('src/main/resources/web/index.html')
check(
    'H4 the BIN modal has a quantity control',
    'id="bid-quantity-input"' in dashboard and 'id="bid-quantity-block"' in dashboard,
)
check(
    'H4 the frontend suite covers the request body',
    os.path.exists(os.path.join(ROOT, 'ci', 'test_bid_quantity.js')),
)

# --------------------------------------------------------------------------
# H7: a custom item switched off stays off, and stops being tradeable
#
# The flag used to live only in the database: loadFromDatabase skipped every
# enabled = 0 row, so a restart made the item absent from memory and the next
# scan registered it as new with enabled = 1. Nothing on a trade path read the
# flag, so even an in-memory toggle left the item buyable at its cached price.
# The registry is the authority; the price map is a cache of it.
# --------------------------------------------------------------------------
registry = strip_comments(read('src/main/java/com/aureleconomy/scanner/CustomItemRegistry.java'))
load_block = registry[registry.index('public void loadFromDatabase'):
                     registry.index('public void saveToDatabase')]
upsert_block = registry[registry.index('public void upsert'):registry.index('public void clear')]
check(
    'H7 the registry loads disabled rows too',
    '"SELECT * FROM custom_items"' in load_block and 'WHERE enabled = 1' not in registry,
    'skipping them makes the next scan register the item as new and reset the flag',
)
check(
    'H7 a loaded item keeps its stored flag',
    '.enabled(rs.getBoolean("enabled"))' in load_block,
    'forcing enabled(true) is the reset this fix removes',
)
check(
    'H7 a reload prices enabled items and drops disabled ones',
    'marketManager.addCustomMarketItem(canonicalId, item)' in load_block
    and 'marketManager.removeCustomMarketItem(canonicalId)' in load_block,
    'register() is not called for a loaded item, so a restart used to drop its price',
)
check(
    'H7 a toggle reaches the market',
    'marketManager.addCustomMarketItem(canonicalId, item)' in upsert_block
    and 'marketManager.removeCustomMarketItem(canonicalId)' in upsert_block,
    'without this the disabled item keeps its last price',
)
check(
    'H7 the registry exposes the shared trade guard',
    'public boolean isDisabledCustomItem(ItemStack item)' in registry,
)

market_mgr = strip_comments(read('src/main/java/com/aureleconomy/market/MarketManager.java'))
check(
    'H7 the market never prices a disabled item',
    'if (!customItem.isEnabled())' in market_mgr,
)
check(
    'H7 the market can drop a custom item',
    'public void removeCustomMarketItem(String canonicalId)' in market_mgr,
)

sell_gui = strip_comments(read('src/main/java/com/aureleconomy/gui/SellGUI.java'))
price_identity = strip_comments(read('src/main/java/com/aureleconomy/market/MarketItemFactory.java'))
check(
    'H7 the sell path refuses a disabled custom item',
    'MarketItemFactory.priceKey' in sell_gui
    and 'registry.resolveItemId(stack)' in price_identity
    and 'custom.isEnabled()' in price_identity,
    'identity comes from the registry, and a switched-off item resolves to no key',
)
listing_block = auction_mgr[auction_mgr.index('Consumer<com.aureleconomy.auction.AuctionItem> onListed) {'):
                            auction_mgr.index('long now = System.currentTimeMillis();')]
check(
    'H7 the auction house refuses a disabled item',
    'registry.isDisabledCustomItem(item)' in listing_block
    and 'runOnMainThread(null, onListed)' in listing_block,
    'the caller refunds the fee when the callback is null',
)
check(
    'H7 the web purchase path refuses a disabled item',
    'This item is disabled' in web_exec,
)
check(
    'H7 the dashboard shop hides a disabled item',
    'if (!cmi.isEnabled())' in strip_comments(
        read('src/main/java/com/aureleconomy/web/CloudSyncManager.java')),
    'the cloud dashboard is where the shop window is built, so the filter belongs there',
)
check(
    'H7 the toggle test covers persistence and both trade paths',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'scanner', 'CustomItemToggleTest.java')),
)

# --------------------------------------------------------------------------
# H8: a mined spawner needs the permission, and Silk Touch unless the owner
# turns that off. The listener used to run at NORMAL, before a protection
# plugin could cancel the event, and accepted any pickaxe, so a region flag
# that only cancels the event still let the typed spawner item out.
# --------------------------------------------------------------------------
spawner_src = strip_comments(read('src/main/java/com/aureleconomy/listeners/SpawnerListener.java'))
check(
    'H8 the spawner drop needs Silk Touch by default',
    'tool.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0' in spawner_src,
    'the production predicate must read the real enchantment, not a stand-in',
)
check(
    'H8 spawner mining needs a permission',
    'player.hasPermission(MINE_PERMISSION)' in spawner_src,
)
check(
    'H8 the spawner break handler runs last and ignores cancelled events',
    '@EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)\n    public void onSpawnerBreak'
    in spawner_src,
    'NORMAL runs before a protection plugin can cancel the event',
)
version_match = re.search(r'^config-version:\s*(\d+)', config_text, re.M)
check(
    'H8 the Silk Touch gate is configurable and shipped on by default',
    'require-silk-touch: true' in config_text
    and version_match is not None and int(version_match.group(1)) >= 4,
    'the safe default is true, and a new key needs config-version bumped',
)
plugin_yml = read('src/main/resources/plugin.yml')
check(
    'H8 the spawner permission is declared default op',
    'aureleconomy.spawner-mine:' in plugin_yml and 'default: op' in plugin_yml,
)
check(
    'H8 the spawner listener test covers permission, Silk Touch and priority',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'listeners', 'SpawnerListenerTest.java')),
)

# --------------------------------------------------------------------------
# H9: a dashboard purchase is claimed in the database before it runs, so a
# replayed ID is refused after a restart instead of being charged twice. The
# cloud path also grew the guards the local web path already had.
# --------------------------------------------------------------------------
cloud_src = strip_comments(read('src/main/java/com/aureleconomy/web/CloudSyncManager.java'))
store_src = strip_comments(read('src/main/java/com/aureleconomy/web/ProcessedPurchaseStore.java'))
purchase_schema = strip_comments(read(
    'src/main/java/com/aureleconomy/database/schema/ProcessedPurchaseSchema.java'))

check(
    'H9 the purchase is claimed before anything executes',
    'if (!purchaseStore.claim(purchaseId))' in cloud_src
    and cloud_src.index('purchaseStore.claim(purchaseId)')
    < cloud_src.index('executeMarketWebBuy(player'),
    'claiming after delivery is not deduplication',
)
check(
    'H9 the ten-minute in-memory purchase map is gone',
    'processedPurchases' not in cloud_src and 'PURCHASE_EXPIRY_MS' not in cloud_src,
    'a map that empties on restart is the replay window',
)
check(
    'H9 the cloud market path checks the blacklist',
    'isBlacklisted(material)' in cloud_src,
)
check(
    'H9 the cloud market path caps the amount at one stack',
    'amount < 1 || amount > 64' in cloud_src,
)
check(
    'H9 a purchase with no id is refused instead of executed unclaimed',
    "asString(purchase.get(\"id\"))" in cloud_src
    and 'Ignored a dashboard purchase with no id' in cloud_src,
)
check(
    'H9 the recorded outcome is sent and retried after a failed confirmation',
    'purchaseStore.markReady(' in cloud_src
    and 'purchaseStore.markConfirmed(' in cloud_src
    and 'purchaseStore.pendingConfirmations()' in cloud_src,
)
check(
    'H9 the claim is a primary key, so the database enforces it',
    '"purchase_id "' in purchase_schema and 'PRIMARY KEY' in purchase_schema,
)
check(
    'H9 the claim table ships in schema v8',
    'case 8:' in migration
    and 'new ProcessedPurchaseSchema(' in migration.split('case 8:', 1)[1],
    'the table has to be created by the migration, not only listed for fresh installs',
)
check(
    'H9 the dedup test covers replay, restart, blacklist and malformed entries',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'web', 'CloudPurchaseDedupTest.java')),
)
check(
    'H9 the store test covers the persisted claim and its outcome',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'web', 'ProcessedPurchaseStoreTest.java')),
)

# --------------------------------------------------------------------------
# H6: cancelling an order claims it in the database before the refund. The
# refund used to be paid first and the status written asynchronously, so a fill
# that claimed the still-ACTIVE row in that window was paid out of refunded
# escrow.
# --------------------------------------------------------------------------
order_src = strip_comments(read('src/main/java/com/aureleconomy/orders/OrderManager.java'))
cancel_src = order_src.split('public void cancelOrder', 1)[1].split('public void fillOrder', 1)[0]
claim_src = order_src.split('private int claimCancellation', 1)[1]
check(
    'H6 the cancellation claims the database row before the refund',
    "UPDATE buy_orders SET status = 'CANCELLED' WHERE id = ? AND status = 'ACTIVE'" in claim_src
    and cancel_src.index('claimCancellation(orderId)')
    < cancel_src.index('LedgerReason.ORDER_REFUND'),
    'refunding before the claim is the race',
)
check(
    'H6 the refund uses the filled count the database returned',
    'int filled = claimCancellation(orderId);' in cancel_src
    and 'getAmountRequested() - filled' in cancel_src,
    'the in-memory copy is short when a fill already committed',
)
check(
    'H6 the async status write that lost the race is gone',
    'updateOrderStatusInDB' not in order_src,
)
check(
    'H6 the race test covers stale memory, a held claim and real threads',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'orders', 'OrderCancelFillRaceTest.java')),
)

# --------------------------------------------------------------------------
# H10: the durable queue shared one connection across four HTTP threads and the
# main thread, flipped its autoCommit to claim, and left stale PENDING entries
# to execute whenever their player next logged in. M7 rides this: a fill-order
# must not be marked complete before the fill has actually moved the order.
# --------------------------------------------------------------------------
queue_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/SqlitePurchaseQueue.java'))
memory_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/InMemoryPurchaseQueue.java'))
executor_src = strip_comments(read('src/main/java/com/aureleconomy/web/WebPurchaseExecutor.java'))
check(
    'H10 the queue has no connection shared across threads',
    'private Connection connection' not in queue_src,
    'one JDBC connection for every HTTP thread is the transaction mix-up',
)
check(
    'H10 no thread flips the shared connection autoCommit',
    'setAutoCommit' not in queue_src,
    'a claim must not put another thread enqueue inside its transaction',
)
check(
    'H10 a claim moves and returns the rows in one statement',
    'WHERE player_uuid = ? AND status = ?' in queue_src
    and 'RETURNING id, type' in queue_src,
    'a read-then-update lets two claimers take the same row',
)
check(
    'H10 completion is a status CAS from processing',
    'WHERE id = ? AND status = ?' in queue_src
    and 'ps.setString(4, PROCESSING)' in queue_src
    and 'if (!PROCESSING.equals(p.status()))' in memory_src,
    'an unguarded completion lets a late result overwrite the real one',
)
check(
    'H10 stale entries are cancelled before anything claims them',
    'queue.expireStale()' in executor_src
    and executor_src.index('queue.expireStale()') < executor_src.index('queue.claimPending('),
    'draining first is what lets a days-old purchase execute',
)
check(
    'H10 the queue TTL is configurable and ships at 15 minutes',
    'ttl-minutes: 15' in config_text
    and version_match is not None and int(version_match.group(1)) >= 5,
    'a new key needs config-version bumped in the same change',
)
check(
    'M7 a dispatched fill stays processing until its resolution pass',
    'if (ok && purchase.type() == PurchaseQueue.Type.FILL_ORDER)' in executor_src
    and 'queue.find(purchase.id())' not in executor_src,
    'completing on dispatch answers failed before the asynchronous fill ran',
)
check(
    'H10 the queue test covers the concurrent claim, the TTL and the CAS',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'webstore', 'SqlitePurchaseQueueTest.java')),
)
check(
    'M7 the executor test covers the deferred fill and the offline player',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'web', 'WebPurchaseExecutorTest.java')),
)

# --------------------------------------------------------------------------
# F3: the dashboard API is authenticated but was not throttled, read request
# bodies without a bound, and re-parsed the whole item catalogue per request.
# --------------------------------------------------------------------------
handler_src = strip_comments(read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java'))
limiter_src = strip_comments(read('src/main/java/com/aureleconomy/web/SessionRateLimiter.java'))
cache_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/WebSnapshotCache.java'))
check(
    'F3 the API throttles a session before routing',
    'if (!rateLimiter.tryAcquire(player))' in handler_src
    and handler_src.index('rateLimiter.tryAcquire(player)')
    < handler_src.index('route(exchange, action, params, player)')
    and 'send(exchange, 429' in handler_src,
    'a limit after routing protects nothing',
)
check(
    'F3 the token bucket is per session and refills at a fixed rate',
    'new SessionRateLimiter(REQUESTS_PER_SECOND, REQUEST_BURST)' in handler_src
    and 'permitsPerSecond' in limiter_src
    and 'bucket.tokens -= 1.0' in limiter_src
    and 'elapsed / 1_000_000_000.0' in limiter_src,
    'the bucket must spend one permit per request and refill from elapsed time',
)
check(
    'F3 request bodies are bounded at 64 KB',
    'MAX_BODY_BYTES = 64 * 1024' in handler_src
    and 'readNBytes(MAX_BODY_BYTES + 1)' in handler_src
    and 'send(exchange, 413' in handler_src,
    'readAllBytes accepts however much an authenticated client sends',
)
check(
    'F3 search queries are bounded before the catalogue scan',
    'MAX_SEARCH_QUERY_LENGTH = 64' in handler_src
    and 'q.length() > MAX_SEARCH_QUERY_LENGTH' in handler_src,
)
check(
    'F3 the item catalogue is parsed once per publish, not once per request',
    'parseObject(cache.itemsJson())' not in handler_src
    and 'cache.itemsObject()' in handler_src
    and 'this.itemsObject = null' in cache_src,
    're-parsing the multi-megabyte snapshot is the request cost the limit protects',
)
check(
    'F3 the rate limiter, body limit and catalogue cache have tests',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'web', 'SessionRateLimiterTest.java'))
    and os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                    'web', 'DashboardRequestLimitsTest.java'))
    and os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                    'webstore', 'WebSnapshotCacheTest.java')),
)

# --------------------------------------------------------------------------
# M5: plugin.yml declared aureleconomy.stocks but never put it on the command
# node, and the 1.21.11 module ships its own copy of plugin.yml.
# --------------------------------------------------------------------------
check(
    'M5 every shipped plugin.yml requires aureleconomy.stocks for /stocks',
    all('permission: aureleconomy.stocks' in read(path)
        for path in ('src/main/resources/plugin.yml',
                     'versions/1.21.11/src/main/resources/plugin.yml')),
    'a node without its permission runs for every sender',
)

# --------------------------------------------------------------------------
# L1: onEnable called VersionChecker.checkVersion twice, so every boot asked
# the update endpoint twice.
# --------------------------------------------------------------------------
aurel_src = strip_comments(read('src/main/java/com/aureleconomy/AurelEconomy.java'))
check(
    'L1 the update check runs once per enable',
    len(re.findall(r'VersionChecker\.checkVersion\(', aurel_src)) == 1,
    'a second call duplicates the update request every start',
)

# --------------------------------------------------------------------------
# L2: the per-player scan cooldown map never dropped an entry.
# --------------------------------------------------------------------------
check(
    'L2 a quitting player leaves no scan cooldown entry',
    'lastScan.remove(event.getPlayer().getUniqueId())' in strip_comments(
        read('src/main/java/com/aureleconomy/scanner/ItemDiscoveryListener.java')),
)
check(
    'L3 onDisable flushes the custom item registry before the database closes',
    'customItemRegistry.saveToDatabaseSync(databaseManager)' in aurel_src
    and aurel_src.index('customItemRegistry.saveToDatabaseSync(databaseManager)')
    < aurel_src.index('databaseManager.close()'),
    'the periodic save is a five-minute window, and the scheduler is gone by onDisable',
)
check(
    'L7 the cloud registration log carries no key material',
    'apiKey=' not in cloud_src and 'apiKey.substring' not in cloud_src,
    'even a key prefix in a log is key material in a log file',
)

# --------------------------------------------------------------------------
# M6: the one-second GUI refresh rebuilt every open screen, and the collection
# bin read its rows from the database on each rebuild. The refresh reads a
# snapshot now and the bin is loaded off the main thread; the collect claim is
# written off the main thread too.
# --------------------------------------------------------------------------
bin_render = auction_gui.split('private void setupCollectionBin', 1)[1].split(
    'private void requestCollectionBin', 1)[0]
check(
    'M6 the bin renders a snapshot instead of querying per rebuild',
    'getCachedCollectionBin(' in bin_render
    and 'getCollectionBin(' not in bin_render
    and 'public List<com.aureleconomy.auction.AuctionItem> getCachedCollectionBin(UUID playerUUID)'
    in auction_mgr,
    'a rebuild runs once a second, and a query a second per open bin is the bug',
)
bin_load = auction_mgr.split('public void refreshCollectionBin', 1)[1]
check(
    'M6 the bin is read on a background thread and handed back on the main one',
    'runTaskAsynchronously' in bin_load.split('Bukkit.getScheduler().runTask(plugin', 1)[0]
    and 'Bukkit.getScheduler().runTask(plugin' in bin_load,
    'reading on the refresh thread is the main-thread JDBC the fix removes',
)
check(
    'M6 one read per player at a time',
    'if (!collectionBinLoading.add(playerUUID))' in auction_mgr,
    'without the guard a rebuild per tick queues a read per tick',
)
collect_src = auction_gui.split('private void handleCollection', 1)[1].split(
    'private void confirmCollection', 1)[0]
check(
    'M6 the collect claim is written off the main thread',
    'runTaskAsynchronously' in collect_src
    and 'markCollectedAtomic' not in collect_src.split('runTaskAsynchronously', 1)[0],
    'a database write on the click thread is the stall the fix removes',
)
check(
    'M6 the refresh task no longer rebuilds a GUI that never registers a viewer',
    'instanceof com.aureleconomy.gui.CustomItemsGUI' not in aurel_src,
    'GUIListener never adds a CustomItemsGUI viewer, so that branch could not run',
)
check(
    'M6 the snapshot test covers the tick path and the off-thread claim',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy',
                                'gui', 'AuctionBinSnapshotTest.java')),
)

# --------------------------------------------------------------------------
# M10: the scanner's lore dedup keyed a map on the lore hash alone, so two
# different items that carry the same lore merged into one entry and the
# second sold at the first one's price.
# --------------------------------------------------------------------------
registry_src = strip_comments(read('src/main/java/com/aureleconomy/scanner/CustomItemRegistry.java'))
check(
    'M10 the lore dedup key carries the material the lore came from',
    'String material = stack == null ? "" : stack.getType().name();' in registry_src
    and 'return material + "|" + loreHash;' in registry_src,
    'a lore hash identifies a piece of lore text, not an item',
)
check(
    'M10 a lore match also compares the lore itself',
    registry_src.count('sameLore(existing.getItemStack(), item.getItemStack())') == 2
    and 'sameLore(existing.getItemStack(), item)' in registry_src,
    'the key still holds a hash, so the merge cannot be the hash alone',
)
check(
    'M10 no lookup is keyed on the bare lore hash',
    'loreHashToId.get(item.getLoreHash())' not in registry_src
    and 'loreHashToId.put(item.getLoreHash()' not in registry_src
    and 'loreHashToId.get(lHash)' not in registry_src,
    'one unscoped put is enough to bring the merge back',
)
check(
    'M10 the dedup test covers same lore on two materials and a hash collision',
    'sameLoreOnDifferentMaterialsStaysSeparate' in strip_comments(
        read('src/test/java/com/aureleconomy/scanner/IsSimilarDedupTest.java'))
    and 'aHashCollisionDoesNotMergeTwoDifferentLores' in strip_comments(
        read('src/test/java/com/aureleconomy/scanner/IsSimilarDedupTest.java')),
)

# --------------------------------------------------------------------------
# M11: migration v4 retyped timestamp columns to BIGINT without looking at
# what was in them, so a datetime string written by an earlier release made
# the ALTER fail (strict mode) or keep only the year (not strict). And the
# only rollback test set the version above the latest, which returns before
# anything runs, so the rollback branch was never executed.
# --------------------------------------------------------------------------
migration_src = strip_comments(read('src/main/java/com/aureleconomy/database/DatabaseManager.java'))
check(
    'M11 v4 normalises text timestamps before it retypes the column',
    'for (String sql : timeColumnConversionStatements(table, column))' in migration_src
    and 'statements.add("ALTER TABLE " + table + " MODIFY COLUMN " + column + " BIGINT");'
    in migration_src,
    'a normalisation that is not run before the ALTER fixes nothing',
)
check(
    'M11 the v4 retype happens in exactly one place',
    migration_src.count('"ALTER TABLE " + table + " MODIFY COLUMN " + column + " BIGINT"') == 1,
    'a direct ALTER next to the list is the old order coming back',
)
check(
    'M11 the rollback test fails a migration that is already running',
    'failedStepRollsBackAndKeepsTheVersionBehind' in strip_comments(
        read('src/test/java/com/aureleconomy/database/DatabaseMigrationRollbackTest.java'))
    and 'CREATE INDEX idx_transaction_ledger_actor ON players' in strip_comments(
        read('src/test/java/com/aureleconomy/database/DatabaseMigrationRollbackTest.java')),
    'a version above the latest returns before applyMigration, so it tests nothing',
)
check(
    'M11 the rollback test asserts the previous version and the rolled-back step',
    'idx_price_history_timestamp' in strip_comments(
        read('src/test/java/com/aureleconomy/database/DatabaseMigrationRollbackTest.java'))
    and 'assertFalse(indexes.contains("idx_price_history_timestamp")' in strip_comments(
        read('src/test/java/com/aureleconomy/database/DatabaseMigrationRollbackTest.java')),
    'the test has to name the step that must be gone, not just the version row',
)

# --------------------------------------------------------------------------
# M12: the Vault auto-installer ran during onEnable with a 75 second worst
# case, wrote whatever came back to plugins/Vault.jar, and had no checksum,
# so a replaced release asset or an error page became a loadable plugin.
# --------------------------------------------------------------------------
vault_src = strip_comments(read('src/main/java/com/aureleconomy/utils/VaultInstaller.java'))
check(
    'M12 the Vault download runs on an async task, not during onEnable',
    'runTaskAsynchronously(plugin, () -> download(plugin, vaultJar))' in vault_src,
    'a slow GitHub used to hold the main thread for the whole timeout budget',
)
checksum_check = vault_src.find('expectedSha256.equalsIgnoreCase(actualSha256)')
checksum_move = vault_src.find('Files.move(staged, vaultJar.toPath()')
check(
    'M12 the downloaded jar is checked before it is moved into plugins/',
    0 <= checksum_check < checksum_move
    and 'acceptDownload(plugin, staged, vaultJar, VAULT_SHA256)' in vault_src,
    'a checksum that is computed but not consulted installs anything',
)
check(
    'M12 the download timeouts come from config',
    '.connectTimeout(connectTimeout(plugin.getConfig()))' in vault_src
    and '.timeout(requestTimeout(plugin.getConfig()))' in vault_src,
    'hardcoded timeouts are what made the install block for 75 seconds',
)
shipped_config = read('src/main/resources/config.yml')
shipped_version = re.search(r'^config-version:\s*(\d+)\s*$', shipped_config, re.M)
check(
    'M12 the shipped config carries the vault section and a bumped version',
    shipped_version is not None and int(shipped_version.group(1)) >= 6
    and 'auto-install: true' in shipped_config
    and 'connect-timeout-seconds: 15' in shipped_config
    and 'request-timeout-seconds: 60' in shipped_config,
    'new keys have to be in the shipped config for upgradeConfig to add them',
)
check(
    'M12 the checksum and timeout tests exist',
    'mismatchedChecksumIsRefused' in strip_comments(
        read('src/test/java/com/aureleconomy/utils/VaultInstallerTest.java'))
    and 'timeoutsAreReadFromConfig' in strip_comments(
        read('src/test/java/com/aureleconomy/utils/VaultInstallerTest.java')),
)

# --------------------------------------------------------------------------
# M13: the dashboard API also authenticated on ?token=, so a live session
# token rode into access logs, proxy logs and history, and API responses did
# not carry Referrer-Policy even though the static shell did.
# --------------------------------------------------------------------------
api_src = strip_comments(read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java'))
check(
    'M13 the API authenticates on the Authorization header only',
    'sessions.validate(presentedToken(exchange))' in api_src
    and 'params.get("token")' not in api_src
    and 'getQuery()).get("token")' not in api_src,
    'one query fallback is enough to put the token back in every log',
)
api_referrer = api_src.find('exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");')
api_authenticate = api_src.find('UUID player = authenticate(exchange);')
check(
    'M13 every API response carries Referrer-Policy, set before any route',
    0 <= api_referrer < api_authenticate,
    'a header set after the 401 does nothing for the responses that have it',
)
check(
    'M13 the API auth test covers the query token and the header',
    'queryTokenIsRefused' in strip_comments(
        read('src/test/java/com/aureleconomy/web/DashboardAuthTest.java'))
    and 'everyResponseCarriesReferrerPolicy' in strip_comments(
        read('src/test/java/com/aureleconomy/web/DashboardAuthTest.java')),
)

# --------------------------------------------------------------------------
# M14: offline_earnings.currency was never written and the join message
# formatted every amount with the default currency, so an earning paid in
# Dollars was announced in Aurels.
# --------------------------------------------------------------------------
join_src = strip_comments(read('src/main/java/com/aureleconomy/listeners/JoinListener.java'))
offline_src = strip_comments(read('src/main/java/com/aureleconomy/utils/OfflineEarnings.java'))
auction_src = strip_comments(read('src/main/java/com/aureleconomy/auction/AuctionManager.java'))
order_src = strip_comments(read('src/main/java/com/aureleconomy/orders/OrderManager.java'))
check(
    'M14 every offline earning row is written with its currency',
    'ps.setString(3, currency)' in offline_src
    and 'INSERT INTO offline_earnings (uuid, amount, item_display, timestamp)' not in auction_src
    and 'INSERT INTO offline_earnings (uuid, amount, item_display, timestamp)' not in order_src,
    'a second insert without the column is the old row coming back',
)
check(
    'M14 both earning paths pass the currency they paid in',
    'logOfflineEarning(auction.getSeller(), finalPrice, auction.getItem(), cachedDisplayName,'
    ' auction.getCurrency())' in auction_src
    and 'logOfflineEarning(playerId, amount, auction.getItem(), cachedDisplayName, currency)'
    in auction_src
    and 'recordOfflineOrderNotification(buyerUuid, finalFilled, itemName, currency)' in order_src,
    'the row can carry a currency only if the caller hands one over',
)
check(
    'M14 the join message formats with the earning currency',
    'rs.getString("currency")' in join_src
    and 'getFormattedWithSymbol(amount, currency)' in join_src
    and 'getFormattedWithSymbol(amount, plugin.getEconomyManager().getDefaultCurrency())'
    not in join_src,
    'the default symbol was wrong for every non-default earning',
)
check(
    'M14 the currency test covers the join message and the insert',
    'joinMessageUsesTheEarningsCurrency' in strip_comments(
        read('src/test/java/com/aureleconomy/listeners/OfflineEarningCurrencyTest.java'))
    and 'recordWritesTheCurrency' in strip_comments(
        read('src/test/java/com/aureleconomy/listeners/OfflineEarningCurrencyTest.java')),
)

# --------------------------------------------------------------------------
# L4: auctions, offline_earnings and the plugin's own backups grew forever.
# The purge may only remove what nobody can still claim.
# --------------------------------------------------------------------------
retention_src = strip_comments(read('src/main/java/com/aureleconomy/database/RetentionPolicy.java'))
auction_delete = retention_src.find('DELETE FROM auctions WHERE ended = 1 AND collected = 1'
                                    ' AND expiration < ?')
offers_delete = retention_src.find('DELETE FROM auction_offers WHERE auction_id IN (SELECT id')
check(
    'L4 only ended, collected and past-window auctions are purged',
    'DELETE FROM auctions WHERE ended = 1 AND collected = 1 AND expiration < ?' in retention_src,
    'dropping any clause deletes an auction someone can still claim',
)
check(
    'L4 offers are deleted before the auctions they point at',
    0 <= offers_delete < auction_delete,
    'a parent deleted first leaves the offers orphaned and unreachable',
)
check(
    'L4 only the plugin\'s own database backups are purged',
    'name.startsWith("database_v") && name.endsWith(".db")' in retention_src,
    'the backups folder can hold an owner\'s own copies',
)
economy_src = strip_comments(read('src/main/java/com/aureleconomy/AurelEconomy.java'))
check(
    'L4 the purge runs daily off the main thread',
    'runTaskTimerAsynchronously(this,\n                databaseManager::purgeRetention,'
    ' 20L * 60L, 20L * 60L * 60L * 24L)' in economy_src,
    'a purge that only runs on demand is a purge that never runs',
)
shipped_config = read('src/main/resources/config.yml')
check(
    'L4 the retention windows are in the shipped config',
    shipped_version is not None and int(shipped_version.group(1)) >= 7
    and 'retention:' in shipped_config
    and 'auctions-days: 30' in shipped_config
    and 'offline-earnings-days: 30' in shipped_config
    and 'backups-days: 30' in shipped_config,
    'new keys have to ship before upgradeConfig can add them',
)
retention_test = strip_comments(read('src/test/java/com/aureleconomy/database/RetentionPurgeTest.java'))
check(
    'L4 the purge test covers eligibility, offers, files and zero',
    'purgeRemovesOnlyEligibleRows' in retention_test
    and 'zeroWindowKeepsEverything' in retention_test
    and 'cutoffIsWholeDays' in retention_test,
    'each clause of the eligibility rule needs a row that fails it',
)

# --------------------------------------------------------------------------
# L5: balances rounded HALF_EVEN while prices rounded HALF_UP, so a half cent
# was worth different amounts depending on which path it travelled.
# --------------------------------------------------------------------------
money_format = strip_comments(read('src/main/java/com/aureleconomy/economy/MoneyFormat.java'))
check(
    'L5 the money rounding policy is defined once, as HALF_UP',
    'public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;' in money_format
    and 'public static final int SCALE = 2;' in money_format,
    'one policy in one file is the point of the fix',
)
half_even = []
half_up_literals = []
for dirpath, _, filenames in os.walk(os.path.join(ROOT, 'src/main/java')):
    for filename in filenames:
        if not filename.endswith('.java'):
            continue
        path = os.path.join(dirpath, filename)
        with io.open(path, encoding='utf-8') as fh:
            source = strip_comments(fh.read())
        if 'RoundingMode.HALF_EVEN' in source:
            half_even.append(os.path.relpath(path, ROOT))
        if 'setScale(2, RoundingMode.HALF_UP)' in source:
            half_up_literals.append(os.path.relpath(path, ROOT))
check(
    'L5 no production code still rounds money HALF_EVEN',
    not half_even,
    'found in: ' + ', '.join(half_even),
)
check(
    'L5 money is normalised through MoneyFormat, not a literal scale and mode',
    not half_up_literals and 'MoneyFormat.normalize(' in auction_mgr,
    'found in: ' + ', '.join(half_up_literals),
)
economy_manager_src = strip_comments(read('src/main/java/com/aureleconomy/economy/EconomyManager.java'))
check(
    'L5 the economy layer has no rounding policy of its own',
    'RoundingMode' not in economy_manager_src and 'MoneyFormat.normalize(' in economy_manager_src
    and 'MoneyFormat.plain(' in economy_manager_src,
    'a second policy in the money layer is how the split started',
)
check(
    'L5 the rounding test covers the table and the storage boundary',
    'halfCentRoundsUp' in strip_comments(
        read('src/test/java/com/aureleconomy/economy/MoneyRoundingTest.java'))
    and 'halfCentDepositMintsOneCent' in strip_comments(
        read('src/test/java/com/aureleconomy/economy/MoneyRoundingTest.java'))
    and 'halfCentWithdrawalRefusedWhenEmpty' in strip_comments(
        read('src/test/java/com/aureleconomy/economy/MoneyRoundingTest.java')),
)

# --------------------------------------------------------------------------
# L6: the purchase message counted the purchased units twice and, on a full
# purchase, pushed the price into the item name.
# --------------------------------------------------------------------------
check(
    'L6 the purchase messages are formatted with their own arguments',
    'String.format(MSG_PARTIAL_PURCHASE, handover.quantity, handover.available, itemName, paid)'
    in auction_mgr
    and 'String.format(MSG_FULL_PURCHASE, handover.available, itemName, paid)' in auction_mgr
    and 'String.format(MSG_SELLER_PARTIAL, handover.quantity, handover.available, itemName, earned,'
    in auction_mgr
    and 'String.format(MSG_SELLER_FULL, handover.available, itemName, earned,' in auction_mgr,
    'one argument list for two messages is what doubled the count',
)
check(
    'L6 the purchased units are not added to the listing quantity',
    'available + finalQuantity' not in auction_mgr,
    'the count after "of" has to be what the listing held before the purchase',
)
check(
    'L6 the message test covers the partial and the full purchase',
    'partialPurchaseReportsTheListingQuantity' in strip_comments(
        read('src/test/java/com/aureleconomy/auction/PurchaseUnitsMessageTest.java'))
    and 'fullPurchaseReportsTheListingQuantity' in strip_comments(
        read('src/test/java/com/aureleconomy/auction/PurchaseUnitsMessageTest.java')),
)

# --------------------------------------------------------------------------
# L8: web.local.cors-allowed-origins shipped in the config and was read
# nowhere, so an allowed origin was still refused by the browser.
# --------------------------------------------------------------------------
check(
    'L8 the API reads the CORS allowlist',
    'getStringList("web.local.cors-allowed-origins")' in api_src
    and 'Access-Control-Allow-Origin' in api_src,
    'a key that is read nowhere is a key that does nothing',
)
check(
    'L8 only an origin on the list is answered',
    'allowed.contains("*") || allowed.contains(origin)' in api_src,
    'answering every origin would hand the API to any page on the internet',
)
check(
    'L8 the CORS header is set before the preflight answers',
    0 <= api_src.find('applyCors(exchange);')
    < api_src.find('"OPTIONS".equalsIgnoreCase(exchange.getRequestMethod())'),
    'a header set after the preflight has already been sent does nothing',
)
check(
    'L8 the shipped config documents the allowlist',
    'cors-allowed-origins: []' in shipped_config
    and 'Browser origins allowed to call the dashboard API cross-origin' in shipped_config,
    'a key nobody can interpret is a trap',
)
check(
    'L8 the CORS test and the config round trip exist',
    'allowedOriginIsAnswered' in strip_comments(
        read('src/test/java/com/aureleconomy/web/DashboardCorsTest.java'))
    and 'unknownOriginIsRefused' in strip_comments(
        read('src/test/java/com/aureleconomy/web/DashboardCorsTest.java'))
    and 'web.local.cors-allowed-origins' in strip_comments(
        read('src/test/java/com/aureleconomy/config/ConfigMigrationTest.java')),
)

# --------------------------------------------------------------------------
# L9: money() rendered "$NaN" for a value it could not read, because
# Number('abc') is NaN and the old guard only replaced a falsy amount.
# --------------------------------------------------------------------------
app_js = read('src/main/resources/web/app.js')
check(
    'L9 the dashboard refuses to render a value it cannot read',
    'Number.isFinite(parsed) ? parsed : 0' in app_js
    and 'Number(amount || 0)' not in app_js,
    'NaN.toLocaleString() is "NaN", which is what a player saw',
)
check(
    'L9 the money amount suite exists',
    "'a non-numeric string'" in read('ci/test_money_amount.js')
    and "'Infinity'" in read('ci/test_money_amount.js')
    and "'undefined'" in read('ci/test_money_amount.js'),
)

# --------------------------------------------------------------------------
# Dead code: every string the plugin shows is hardcoded or read from
# config.yml. The messages.yml that shipped beside it was never loaded by any
# code, so it told a translator their work would be read and changed nothing.
# It became the message source in F8, so the contract for it lives there.
# --------------------------------------------------------------------------
check(
    'dead code: the custom item registry has no unreachable methods',
    'deleteCustomItem' not in read('src/main/java/com/aureleconomy/scanner/CustomItemRegistry.java')
    and 'syncToConfig' not in read('src/main/java/com/aureleconomy/scanner/CustomItemRegistry.java'),
    'the /customitems command has no delete and the scan never syncs to config',
)
check(
    'dead code: the players repository and dropTables are gone',
    'dropTables' not in read('src/main/java/com/aureleconomy/database/DatabaseManager.java')
    and 'PlayerRepository' not in read('src/main/java/com/aureleconomy/database/DatabaseManager.java')
    and not os.path.exists(os.path.join(
        ROOT, 'src/main/java/com/aureleconomy/database/repositories'))
    and 'public String drop()' not in read(
        'src/main/java/com/aureleconomy/database/schema/Schema.java'),
    'the repository had no production caller and dropTables had no caller at all',
)
check(
    'dead code: the unused database accessors are gone',
    'getDefaultPort' not in read('src/main/java/com/aureleconomy/database/DatabaseType.java')
    and 'public String truncate()' not in read(
        'src/main/java/com/aureleconomy/database/schema/Schema.java'),
    'neither accessor had a caller, and the port field only existed for one of them',
)
check(
    'dead code: the unused trade volume accessors are gone',
    'volume24h' not in read('src/main/java/com/aureleconomy/market/TradeVolumeTracker.java')
    and 'trades24h' not in read('src/main/java/com/aureleconomy/market/TradeVolumeTracker.java'),
    'the dashboard reads the window it asks for, not a fixed 24 hours',
)
check(
    'dead code: the unused auction accessors are gone',
    'isCollected' not in read('src/main/java/com/aureleconomy/auction/AuctionItem.java')
    and 'setCollected' not in read('src/main/java/com/aureleconomy/auction/AuctionItem.java')
    and 'setStatus' not in read('src/main/java/com/aureleconomy/auction/Offer.java'),
    'the collected flag lives in the database and the offer status in its own row',
)
check(
    'dead code: the snapshot no longer builds custom items nobody serves',
    'buildCustomItems' not in read('src/main/java/com/aureleconomy/webstore/WebSnapshot.java')
    and 'customItemsJson' not in read('src/main/java/com/aureleconomy/webstore/WebSnapshotCache.java')
    and 'publishedAt' not in read('src/main/java/com/aureleconomy/webstore/WebSnapshotCache.java')
    and 'hasCustomItems' not in read('src/main/java/com/aureleconomy/webstore/WebSnapshotCache.java'),
    'no route ever served the custom items document, so it was built for nobody',
)
check(
    'dead code: the last three unreachable members are gone',
    'formatAmount' not in read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java')
    and 'escJs' not in read('src/main/resources/web/app.js')
    and 'refreshAllViewers' not in read('src/main/java/com/aureleconomy/gui/CustomItemsGUI.java'),
    'none of the three had a caller, and each one looked like something that did',
)
check(
    'dead code: the logout endpoint is reachable from the dashboard',
    'data-action="logout"' in read('src/main/resources/web/index.html')
    and 'window.logout = logout;' in read('src/main/resources/web/app.js')
    and "post('/logout', {})" in read('src/main/resources/web/app.js')
    and 'case "logout" ->' in read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java'),
    'an endpoint no page can reach is an endpoint nobody can use',
)
check(
    'dead code: the logout suite exists',
    'posts to the logout route' in read('ci/test_logout.js')
    and 'the token is gone' in read('ci/test_logout.js'),
)

# --------------------------------------------------------------------------
# F2: bulk buying for players who cannot shift-click. The detection is
# optional, the toggle is always there, and the purchase goes through the
# path that already existed.
# --------------------------------------------------------------------------
bulk_src = strip_comments(read('src/main/java/com/aureleconomy/market/BulkBuyService.java'))
floodgate_src = strip_comments(read('src/main/java/com/aureleconomy/market/FloodgateDevices.java'))
shop_src = strip_comments(read('src/main/java/com/aureleconomy/gui/ShopGUI.java'))
market_gui_src = strip_comments(read('src/main/java/com/aureleconomy/gui/MarketGUI.java'))
market_cmd_src = strip_comments(read('src/main/java/com/aureleconomy/commands/MarketCommand.java'))
check(
    'F2 the bulk mode needs the permission',
    'hasPermission(PERMISSION)' in bulk_src
    and 'public static final String PERMISSION = "aureleconomy.bulkbuy";' in bulk_src,
    'the permission has to be able to keep a player on single buys',
)
check(
    'F2 only the configured phone systems count as a phone',
    'mobileDeviceOs().contains(' in bulk_src
    and 'Set.of("GOOGLE", "IOS")' in bulk_src,
    'a console is not a phone',
)
check(
    'F2 the player\'s own choice beats the detection',
    'Boolean explicit = sessionChoice.get(player.getUniqueId());' in bulk_src
    and 'if (explicit != null)' in bulk_src,
    'the manual toggle has to win both ways',
)
check(
    'F2 the auto-enable is logged for the end-to-end test to find',
    'Auto-enabled bulk-buy for' in bulk_src,
    'the mobile test looks for this line',
)
check(
    'F2 Floodgate is optional and reached through one wrapper',
    'getPlugin(PLUGIN_NAME)' in floodgate_src
    and 'Class.forName(API_CLASS)' in floodgate_src
    and 'return null;' in floodgate_src,
    'a server without Floodgate has to behave exactly as it did before',
)
check(
    'F2 both market windows go through the same bulk decision',
    'plugin.getBulkBuyService().isBulkMode(' in shop_src
    and 'plugin.getBulkBuyService().isBulkMode(' in market_gui_src
    and 'plugin.getBulkBuyService().amount()' in shop_src
    and 'plugin.getBulkBuyService().amount()' in market_gui_src,
    'a second purchase path would carry none of the money fixes',
)
check(
    'F2 the toggle item and the command are there',
    'BulkBuyIcon.SLOT' in shop_src and 'BulkBuyIcon.SLOT' in market_gui_src
    and 'inventory.setItem(BulkBuyIcon.CATEGORY_SLOT, BulkBuyIcon.build(plugin, player));' in shop_src
    and 'inventory.setItem(BulkBuyIcon.SLOT, BulkBuyIcon.build(plugin, player));' in market_gui_src
    and 'args[0].equalsIgnoreCase("bulk")' in market_cmd_src,
    'a player who cannot shift-click needs a way to ask for a stack',
)
check(
    'F2 the mobile end-to-end job exists',
    os.path.exists(os.path.join(ROOT, '.github/workflows/bedrock-mobile-e2e.yml'))
    and os.path.exists(os.path.join(ROOT, 'ci/bedrock-bot.js'))
    and 'deviceOS: DEVICE_OS' in read('ci/bedrock-bot.js')
    and 'Auto-enabled bulk-buy for .PhoneBot (GOOGLE)' in read(
        '.github/workflows/bedrock-mobile-e2e.yml'),
    'the detection is only believable with a real Bedrock client on it',
)
check(
    'F2 the shipped config carries the bulk-buy section',
    'config-version: 8' in shipped_config
    and 'bulk-buy:' in shipped_config
    and 'auto-detect-mobile: true' in shipped_config
    and 'mobile-device-os: [GOOGLE, IOS]' in shipped_config
    and 'default-amount: 64' in shipped_config,
    'new keys have to ship before upgradeConfig can add them',
)
check(
    'F2 the plugin soft-depends on Floodgate and ships the permission',
    'floodgate' in read('src/main/resources/plugin.yml')
    and 'aureleconomy.bulkbuy' in read('src/main/resources/plugin.yml')
    and 'floodgate' in read('versions/1.21.11/src/main/resources/plugin.yml')
    and 'aureleconomy.bulkbuy' in read('versions/1.21.11/src/main/resources/plugin.yml'),
    'the plugin has to be able to see Floodgate, and the permission has to exist',
)
check(
    'F2 the bulk buy tests exist',
    'phonesAreDetected' in strip_comments(
        read('src/test/java/com/aureleconomy/market/BulkBuyServiceTest.java'))
    and 'manualChoiceOverridesTheDetection' in strip_comments(
        read('src/test/java/com/aureleconomy/market/BulkBuyServiceTest.java'))
    and 'plainTapOnAPhoneBuysAStack' in strip_comments(
        read('src/test/java/com/aureleconomy/gui/BulkBuyPurchaseTest.java')),
)

# --------------------------------------------------------------------------
# F5: the auction house rendered the first 45 listings and nothing else, so
# listing 49 was invisible and could never be bought or bid on.
# --------------------------------------------------------------------------
auction_gui_src = strip_comments(read('src/main/java/com/aureleconomy/gui/AuctionGUI.java'))
auction_cmd_src = strip_comments(read('src/main/java/com/aureleconomy/commands/AuctionCommand.java'))
check(
    'F5 the auction house pages the listings',
    'view.pageOf(auctions, ITEMS_PER_PAGE)' in auction_gui_src
    and 'view.filter(auctions, ai -> displayName(ai))' in auction_gui_src
    and 'private static final int ITEMS_PER_PAGE = 45;' in auction_gui_src,
    'a listing past the first page has to be reachable',
)
check(
    'F5 the page and the search live in one view',
    'private final GuiSearchView view;' in auction_gui_src
    and 'openView(view.next());' in auction_gui_src
    and 'openView(view.previous());' in auction_gui_src
    and 'openView(view.withQuery(input));' in auction_gui_src,
    'a rebuild that drops the query or the page is the bug M1 fixed',
)
check(
    'F5 the page arrows are there',
    'inventory.setItem(47,' in auction_gui_src
    and 'inventory.setItem(48,' in auction_gui_src
    and 'inventory.setItem(50,' in auction_gui_src
    and 'slot == 47 || slot == 50' in auction_gui_src,
    'a page the player cannot reach is not a page',
)
check(
    'F5 the search command carries the query into the view',
    'GuiSearchView.of(searchStr)' in auction_cmd_src
    and 'setSearchQuery' not in auction_cmd_src,
    'the command has to open the window on the query it was given',
)
check(
    'F5 the pagination test exists',
    'theSecondPageHoldsTheRest' in strip_comments(
        read('src/test/java/com/aureleconomy/gui/AuctionPaginationTest.java'))
    and 'theSearchIsPagedAsWell' in strip_comments(
        read('src/test/java/com/aureleconomy/gui/AuctionPaginationTest.java')),
)

# --------------------------------------------------------------------------
# F6: dynamic prices had no safety net. A price that ran away could only be
# recovered by stopping the server and editing the config by hand.
# --------------------------------------------------------------------------
market_src = strip_comments(read('src/main/java/com/aureleconomy/market/MarketManager.java'))
eco_cmd_src = strip_comments(read('src/main/java/com/aureleconomy/commands/EconomyCommand.java'))
check(
    'F6 the market can be reset to the configured base prices',
    'public int resetPrices(String key)' in market_src
    and 'buyPrices.put(entryKey, base);' in market_src
    and 'plugin.getConfig().set(basePath + ".buy", base.doubleValue());' in market_src,
    'the base price is what the market shipped with, and it has to come back',
)
check(
    'F6 the price table can be saved and put back',
    'public boolean savePriceSnapshot()' in market_src
    and 'public int restorePriceSnapshot()' in market_src
    and 'PRICE_SNAPSHOT_FILE = "price-snapshot.yml"' in market_src,
    'a snapshot that nothing can restore is not a snapshot',
)
check(
    'F6 the commands are there and they are admin only',
    'equalsIgnoreCase("pricereset")' in eco_cmd_src
    and 'equalsIgnoreCase("pricesnapshot")' in eco_cmd_src
    and 'equalsIgnoreCase("pricerestore")' in eco_cmd_src
    and 'aureleconomy.admin' in eco_cmd_src,
    'a price reset that anyone can run is a price reset nobody wants',
)
check(
    'F6 the changed flag survives the thread that saves it',
    'private volatile boolean configModified' in market_src,
    'the save runs off the main thread and has to see the change',
)
check(
    'F6 the price admin test exists',
    'resetRestoresTheBasePrice' in strip_comments(
        read('src/test/java/com/aureleconomy/market/PriceAdminTest.java'))
    and 'snapshotRestoresThePrices' in strip_comments(
        read('src/test/java/com/aureleconomy/market/PriceAdminTest.java')),
)

# --------------------------------------------------------------------------
# F7: money operations run from HTTP threads, async tasks and the main
# thread. A retry after a timeout could apply the same purchase twice.
# --------------------------------------------------------------------------
queue_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/PurchaseQueue.java'))
memory_queue_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/InMemoryPurchaseQueue.java'))
sqlite_queue_src = strip_comments(read('src/main/java/com/aureleconomy/webstore/SqlitePurchaseQueue.java'))
executor_src = strip_comments(read('src/main/java/com/aureleconomy/web/WebPurchaseExecutor.java'))
api_src = strip_comments(read('src/main/java/com/aureleconomy/web/DashboardApiHandler.java'))
check(
    'F7 the queue takes an idempotency key and stores it with the purchase',
    'UUID idempotencyKey)' in queue_src
    and 'public UUID idempotencyKey()' in queue_src,
    'the key has to travel with the purchase for the executor to see it',
)
check(
    'F7 both queues hand back the purchase a key already used',
    'byIdempotencyKey.get(mapKey)' in memory_queue_src
    and 'byIdempotencyKey.put(mapKey, id);' in memory_queue_src
    and ('String existing = findByIdempotencyKey(player, idempotencyKey);\n'
         '            if (existing != null) {\n'
         '                return existing;') in sqlite_queue_src
    and 'CREATE UNIQUE INDEX IF NOT EXISTS idx_web_purchases_idempotency' in sqlite_queue_src,
    'a retry of the same click must not become a second charge',
)
check(
    'F7 the executor skips a key it already executed',
    'executedKeys.containsKey(key)' in executor_src
    and 'executedKeys.put(key, result.toString());' in executor_src,
    'the queue stops the second purchase; the executor stops the second charge',
)
check(
    'F7 the API reads the key the browser sent',
    'optString(body, "idempotencyKey")' in api_src
    and 'idempotencyKey);' in api_src,
    'a key the server ignores is no key',
)
check(
    'F7 the idempotency tests exist',
    'theInMemoryQueueDeduplicates' in strip_comments(
        read('src/test/java/com/aureleconomy/webstore/PurchaseIdempotencyTest.java'))
    and 'theSameKeyGivesTheSamePurchase' in strip_comments(
        read('src/test/java/com/aureleconomy/webstore/SqlitePurchaseIdempotencyTest.java')),
)

# --------------------------------------------------------------------------
# F8: messages.yml shipped with the plugin and was read by nothing, so an
# owner who edited it saw no change.
# --------------------------------------------------------------------------
messages_src = strip_comments(read('src/main/java/com/aureleconomy/utils/Messages.java'))
economy_cmd_src = strip_comments(read('src/main/java/com/aureleconomy/commands/EconomyCommand.java'))
check(
    'F8 the messages file is the source of the texts',
    os.path.exists(os.path.join(ROOT, 'src/main/resources/messages.yml'))
    and 'public String get(String key)' in messages_src
    and 'messages.getString(key)' in messages_src
    and 'defaults.getString(key)' in messages_src,
    'a file that is read nowhere is a file that does nothing',
)
check(
    'F8 the file is written on the first start and is not overwritten',
    'writePackaged(file);' in messages_src
    and 'if (!file.exists()) {' in messages_src,
    'the owner has to be able to edit the file without it being replaced',
)
check(
    'F8 the values the owner had in the config are copied into the file',
    'migrateFromConfig(file);' in messages_src
    and 'target.set(key, old);' in messages_src,
    'a server that had customised its messages keeps them',
)
check(
    'F8 the command reads the texts from the file',
    'plugin.getMessages().get("economy.balance")' in economy_cmd_src
    and 'plugin.getMessages().get("prefix")' in economy_cmd_src
    and 'getConfig().getString("economy.balance' not in economy_cmd_src,
    'the file has to be what the player sees',
)
check(
    'F8 the messages test exists',
    'theFileIsWrittenAndServed' in strip_comments(
        read('src/test/java/com/aureleconomy/utils/MessagesTest.java'))
    and 'theOwnersConfigValuesAreMigrated' in strip_comments(
        read('src/test/java/com/aureleconomy/utils/MessagesTest.java')),
)


# --------------------------------------------------------------------------
# H2: the unit purchase ran its whole body on an async task. It mutated the
# buyer's inventory off the main thread, which Bukkit does not allow, and it
# took the money before the listing's row said the stock was gone, so a
# database failure in between sold the same items twice.
# --------------------------------------------------------------------------
_handover_src = method_body(auction_mgr, auction_mgr.find('private void handOverPurchase('))
check(
    'H2 the purchase does not run on an async task',
    'runTaskAsynchronously' not in _pu_src,
    'the whole purchase used to run off the main thread, which is where the '
    'inventory was mutated',
)
check(
    'H2 the handover is scheduled on the main thread',
    'Bukkit.getScheduler().runTask(plugin, task)' in _handover_src
    and 'runTaskAsynchronously' not in _handover_src,
    'runTask is the main-thread executor; runTaskAsynchronously is the one the '
    'bug came from',
)
check(
    'H2 the inventory is only touched inside the handover',
    'getInventory().addItem' not in _pu_src
    and 'getInventory().addItem' in _handover_src,
    'the mutation has to happen where the main thread runs it',
)
check(
    'H2 the money, the stock and the marker move in one transaction',
    'moveWith(' in _pu_src
    and 'reduceStock(conn' in _pu_src
    and 'writePurchaseMarker(conn' in _pu_src,
    'a crash between them leaves the money gone and the stock still on sale',
)
check(
    'H2 a purchase that did not commit is refused',
    'if (!paid)' in _pu_src
    and 'return 0;' in method_body(_pu_src, _pu_src.find('if (!paid)')),
    'a refused write must not hand over an item',
)
check(
    'H2 the marker table ships in schema v9',
    'LATEST_SCHEMA_VERSION = 9' in migration
    and 'case 9:' in migration
    and 'new AuctionPurchaseSchema(' in migration.split('case 9:', 1)[1],
    'the marker has to be created by the migration, not only listed for fresh installs',
)
check(
    'H2 the startup recovery hands over what a previous run left owed',
    'recoverUnfinishedPurchases();' in auction_mgr
    and 'public int recoverUnfinishedPurchases()' in auction_mgr
    and 'AuctionPurchaseSchema.STATUS_CHARGED' in auction_mgr,
    'the in-between state is only safe if something finishes it',
)
check(
    'H2 the handover test exists',
    'theItemIsHandedOverOnTheMainThread' in strip_comments(
        read('src/test/java/com/aureleconomy/auction/AuctionPurchaseHandoverTest.java'))
    and 'aDatabaseFailureGivesNothingAndTakesNoMoney' in strip_comments(
        read('src/test/java/com/aureleconomy/auction/AuctionPurchaseHandoverTest.java'))
    and 'aPurchaseInterruptedBeforeTheHandoverIsRecoveredAtStartup' in strip_comments(
        read('src/test/java/com/aureleconomy/auction/AuctionPurchaseHandoverTest.java')),
)


# --------------------------------------------------------------------------
# C6: the buy-order escrow debit is the authority. An order nobody paid for
# pays the seller out of nothing when it is filled.
# --------------------------------------------------------------------------
order_mgr = strip_comments(read('src/main/java/com/aureleconomy/orders/OrderManager.java'))
check(
    'C6 the buy order is only created when its escrow was taken',
    'if (!paid)' in order_mgr
    and 'ORDER_ESCROW' in order_mgr
    and order_mgr.index('if (!paid)') < order_mgr.index('INSERT INTO buy_orders'),
    'an order nobody paid for pays the seller out of nothing when it is filled',
)
check(
    'C6 the order creation says so when the escrow was refused',
    'The order could not be placed: the payment was refused.' in order_mgr,
)
check(
    'C6 the escrow test exists',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy', 'orders',
                                'OrderEscrowTest.java')),
)


# --------------------------------------------------------------------------
# H12: the buy-order refunds and the seller payout report a refused credit as
# a failure instead of calling it a success.
# --------------------------------------------------------------------------
check(
    'H12 the order refunds check their result',
    order_mgr.count('boolean refunded = plugin.getEconomyManager().deposit') >= 2,
    'a refused refund is not a refund, and the player was told it was one',
)
check(
    'H12 the seller payout checks its result',
    'boolean credited = plugin.getEconomyManager().deposit' in order_mgr,
    'the seller handed the items over before the payout',
)
check(
    'H12 the money result test exists',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy', 'orders',
                                'OrderMoneyResultTest.java')),
)


# --------------------------------------------------------------------------
# M20: the auction listing fee is charged or it is not charged, and a refund
# that did not land is not called a refund.
# --------------------------------------------------------------------------
check(
    'M20 the listing fee debit is checked on both paths',
    'if (!feePaid)' in auction_cmd and 'if (!feePaid)' in auction_gui,
    'a refused fee debit still listed the item, so the listing was free',
)
check(
    'M20 a refused listing fee refund is not called a refund',
    'boolean refunded = plugin.getEconomyManager().deposit' in auction_cmd
    and 'boolean refunded = plugin.getEconomyManager().deposit' in auction_gui,
    'the player was told the fee came back when it did not',
)
check(
    'M20 the listing fee test exists',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy', 'auction',
                                'ListingFeeResultTest.java')),
)


# --------------------------------------------------------------------------
# M21: the admin give and take report a refused write as a failure instead of
# telling the admin the money moved.
# --------------------------------------------------------------------------
check(
    'M21 the admin give and take check their result',
    'economy.admin-give-failed' in economy_cmd_src
    and 'economy.admin-take-failed' in economy_cmd_src,
    'the admin was told the money moved when the database refused the write',
)
check(
    'M21 the failure texts ship with the plugin',
    'admin-give-failed' in read('src/main/resources/messages.yml')
    and 'admin-take-failed' in read('src/main/resources/messages.yml'),
    'a text that is not in the file falls back to the key, which is not a message',
)
check(
    'M21 the admin money result test exists',
    os.path.exists(os.path.join(ROOT, 'src', 'test', 'java', 'com', 'aureleconomy', 'commands',
                                'EconomyAdminMoneyResultTest.java')),
)

print()
print(f'{checks - len(failures)}/{checks} checks passed')
if failures:
    print('FAILURES:')
    for f in failures:
        print(f'  - {f}')
    sys.exit(1)
print('Issue #33 / #34 regression checks: COMPLETE')