# Aurelium

> **Experimental Web Features**
> The web dashboard is in active development. Expect potential bugs or instability if you enable `web.enabled`. The core in-game economy, GUI markets, and auction house are stable.

A standalone economy plugin for Minecraft Paper.

**Compatibility**: Paper, Purpur, Pufferfish, Leaves

---

## Features

### Economy
- **Multi-Currency** - Define multiple currencies (e.g., Aurels, Dollars, Euros) with unique symbols and starting balances
- **Per-Item Currency** - Assign specific currencies to individual market items
- **Vault Support** - Fully compatible with Vault-dependent plugins (ShopGUI+, Essentials, etc.)
- **Database** - SQLite or MySQL storage with automatic migration
- **Offline Earnings** - Get paid for auction sales even when offline
- **Money History** - Every movement of money is recorded, and `/eco history <player>` reads it back

### Server Market
A server-owned shop with dynamic pricing and three interface modes:

- **Classic** - Traditional chest-based inventory GUI
- **Modern** - Styled chest GUI with MiniMessage gradient titles, glass-pane borders, formatted lore
- **Web** - Browser dashboard (see the Web Dashboard section below)

**Pricing Mechanics:**
- Prices automatically rise on buys (Demand) and fall on sells (Supply)
- Anti-Exploit: Sell price can never exceed Buy price
- Price Floor: Can't drop below 20% of base (configurable)
- Price Ceiling: Can't rise above 500% of base (configurable)
- Natural Recovery: Prices passively drift toward base value every 10 minutes

**Quality of Life:**
- Live updates: the window refreshes when the market changes, not on a timer
- Phone friendly: a plain tap can buy a whole stack, and shift-click still works on a desktop
- Page indicator books showing current page (e.g., "Page 1 of 5")
- Compass search button to find any item
- Market Crash Alerts for bargain-priced high-value items
- Smart inventory: purchases fill partial stacks first

**Performance:**
- Viewer-Only Work: the windows read from a snapshot and refresh on change
- Batched Disk I/O: transaction data saved in background batches
- O(1) Data Access: local caching for near-zero CPU impact
- Massive Catalog: over a thousand items, including every building block and 80+ mob spawners

### Auction House
A fully self-contained player-driven exchange:

- GUI Driven: sell items, place bids, make private offers from the window or the command
- Safety Confirmations: dedicated confirmation screen before deducting funds
- Manage Offers: `/ah offers` to Accept or Decline incoming deals
- Live Updates: the window refreshes for everyone when an auction changes
- Auto-Refunds: outbid? Money instantly returned
- Paged Listings: 45 a page, so a busy auction house is never hidden behind the first screen
- Buy Part of a Stack: the server can list items per unit, and the buyer chooses how many

### Buy Orders
A global request system for offline purchasing:

- Request any item (including 120+ enchanted books and ingots) at your price
- Other players browse and fulfill orders from their inventory
- Escrow System: money held safely, refunded on cancel
- Offline Collections: fulfilled items go to `/ah collect` bin; notified on login
- Buyer Notifications: real-time when filled, or on next login

### Custom Item Detection
Automatically discovers custom items from popular third-party plugins:

- **Auto-Scan on Startup** - runs once, detects all custom items
- **Supported Plugins** (zero hard dependencies, all via reflection):
  - ItemsAdder, Oraxen, MMOItems, MythicMobs, ExecutableItems, Nexo, SX-Item
- Discovered items written to `config.yml` under `discovered-items:`
- Persisted in `custom_items` database table (schema v2, auto-migrates)
- No supported plugins installed? Scanner silently skips with zero overhead

### Web Dashboard

<a href="https://stats.uptimerobot.com/yuE5bcmFts?utm_source=status_badge&utm_medium=referral" target="_blank" rel="noopener"><picture><source media="(prefers-color-scheme: dark)" srcset="https://badge.uptimerobot.com/psp/d16cbb693ca830c5ed7050c793ce27a7.svg?style=logo&theme=dark"><img src="https://badge.uptimerobot.com/psp/d16cbb693ca830c5ed7050c793ce27a7.svg?style=logo&theme=light" alt="Aurelium"></picture></a>

- **Server Market** - purchase items from the web, delivered instantly in-game

![Web Market](https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/Latest/docs/images/web-market.png)

- **Auction House** - place bids and buyout items (BIN) from the browser

![Web Auction House](https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/Latest/docs/images/web-auction-house.png)

- **Buy Orders** - fulfill player buy orders from your online inventory

![Web Buy Orders](https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/Latest/docs/images/web-buy-orders.png)

- **Price Tracker** - a chart per item with 7-day history, a gradient fill and a hover readout

![Web Chart](https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/Latest/docs/images/web-price-tracker.png)

![Web Chart Detail](https://raw.githubusercontent.com/APPLEPIE6969/Aurelium/Latest/docs/images/web-chart-detail.png)

**Web Features:**
- Live Sync: in-game changes reflect instantly on the web and vice-versa
- Prices recorded every 10 minutes, stored for 7 days
- Cloud Mode: optional cloud hosted dashboard, works on every host with no port forwarding
- Multi-Currency UI: custom currency symbols synced from `config.yml`
- Icon Fallbacks: falls back to older item textures on older MC versions
- Secure Sessions: `/web` in-game generates a time-limited link (rolling 1-hour timeout)
- Log Out: the header has a button that ends the session link straight away
- Price Tracker: a chart per item, with the last seven days of prices and the volume behind it
- Tab Sleep Mode: no network/CPU when tab is inactive; instant wake on return
- RAM Optimized: per-server memory under 1MB via raw JSON string caching
- Activation Queue: fair waitlist when cloud server hits its 256MB limit

---

## Commands

### Player Commands

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/bal [player] [currency]` | Check your own or another player's balance | `aureleconomy.bal` |
| `/pay <player> <amount> [currency]` | Pay another player | `aureleconomy.pay` |
| `/market` | Open the in-game server market | `aureleconomy.market` |
| `/sell` | Sell items from your inventory | `aureleconomy.sell` |
| `/stocks` | View market trends | `aureleconomy.stocks` |
| `/web` | Generate a secure link to the browser dashboard | `aureleconomy.web` |
| `/ah` | Open the Auction House | `aureleconomy.ah` |
| `/ah sell <price> [duration] [currency]` | List held item as BIN. Duration: e.g. `1h`, `7d` | `aureleconomy.ah` |
| `/ah bid <price> [duration]` | List held item for auction. Duration: e.g. `1h`, `7d` | `aureleconomy.ah` |
| `/ah offer <id> <qty>` | Send a private offer for an auction item | `aureleconomy.ah` |
| `/ah offers` | Manage incoming private offers | `aureleconomy.ah` |
| `/ah collect` | Collect expired/purchased items | `aureleconomy.ah` |
| `/ah search <query>` | Open a filtered Auction House view | `aureleconomy.ah` |
| `/orders` | Open the Buy Orders GUI | `aureleconomy.orders` |
| `/orders create <item> <amount> <price> [currency]` | Place a buy order | `aureleconomy.orders` |
| `/orders fill <id> [amount]` | Fulfill an order from your inventory | `aureleconomy.orders` |
| `/orders cancel <id>` | Cancel your order and get a refund | `aureleconomy.orders` |
| `/orders my` | List your active buy orders | `aureleconomy.orders` |
| `/orders search <query>` | Search active orders by item name | `aureleconomy.orders` |

### Admin Commands

| Command | Description | Permission |
| :--- | :--- | :--- |
| `/eco <give\|take\|set> <player> <amount> [currency]` | Modify player balances | `aureleconomy.admin` |
| `/eco history <player> [page]` | Read a player's money history | `aureleconomy.admin` |
| `/eco pricereset <key\|*>` | Put the configured price back for one item or for all of them | `aureleconomy.admin` |
| `/eco pricesnapshot` | Save the current prices so they can be put back later | `aureleconomy.admin` |
| `/eco pricerestore` | Restore the saved prices | `aureleconomy.admin` |
| `/customitems` | Open the custom items browser | `aureleconomy.admin` |
| `/customitems scan` | Force rescan all supported custom item plugins | `aureleconomy.admin` |
| `/customitems list` | View all discovered custom items | `aureleconomy.admin` |
| `/customitems info <id>` | Show details for a specific custom item | `aureleconomy.admin` |
| `/customitems reload` | Reload config overrides from disk | `aureleconomy.admin` |
| `/customitems toggle <id>` | Enable or disable a discovered item in the market | `aureleconomy.admin` |
| `/customitems price <id> <buy> [sell]` | Set buy/sell prices for a discovered item | `aureleconomy.admin` |

---

## Permissions

| Permission | Description | Default |
| :--- | :--- | :--- |
| `aureleconomy.bal` | Check balance | Everyone |
| `aureleconomy.pay` | Pay players | Everyone |
| `aureleconomy.market` | Use the market | Everyone |
| `aureleconomy.sell` | Use /sell | Everyone |
| `aureleconomy.ah` | Use the auction house | Everyone |
| `aureleconomy.orders` | Use buy orders | Everyone |
| `aureleconomy.stocks` | View market trends | Everyone |
| `aureleconomy.web` | Use /web | Everyone |
| `aureleconomy.bulkbuy` | Buy a stack with a plain tap in the market | Everyone |
| `aureleconomy.spawner-mine` | Mine a spawner and receive it with its mob type | OP only |
| `aureleconomy.admin` | Admin commands (eco, customitems) | OP only |

---

## Setup

1. Download the jar that matches your server's Minecraft version from [Modrinth](https://modrinth.com/plugin/aurelium/versions)
   - Files ending in `1.21.x` are for Minecraft 1.21 through 1.21.11, and need Java 21
   - Files ending in `26.1.x` are for Minecraft 26.1, 26.1.1 and 26.1.2, and need Java 25
   - Files ending in `26.2.x` are for Minecraft 26.2, and need Java 25
2. Place it in your server's `plugins/` folder
3. Restart the server
   - If Vault is not detected, Aurelium automatically extracts and installs it on first run

---

## Configuration

### Database

```yaml
database:
  type: sqlite          # sqlite or mysql
  file: "database.db"   # SQLite only, relative to the plugin folder
  mysql:                # MySQL only
    host: "localhost"
    port: 3306
    database: "aurelium"
    username: "root"
    password: "password"
    ssl-mode: "PREFERRED"  # DISABLED | PREFERRED | REQUIRED | VERIFY_CA | VERIFY_IDENTITY
```

`ssl-mode` defaults to `PREFERRED`: the connection is encrypted whenever the server offers TLS,
without needing a truststore. Use `VERIFY_CA` or `VERIFY_IDENTITY` if the database is reached over
an untrusted network, since those also validate the server certificate.

### Data Retention

Ended auctions that both sides have collected, offline earnings nobody came back for and old
database backups are removed on a schedule. Set a value to 0 to keep that kind of data forever.

```yaml
database:
  retention:
    auctions-days: 30
    offline-earnings-days: 30
    backups-days: 30
```

### Economy

```yaml
economy:
  default-currency: "Aurels"
  currencies:
    Aurels:
      symbol: "₳"
      starting-balance: 100.0
  max-balance: -1       # -1 = unlimited
  min-pay-amount: 0.01
  max-transaction-price: 1.0e12  # ceiling for any amount a player types
```

### Market Items

Control every price directly:

```yaml
market-items:
  DIAMOND:
    buy: 5000.0    # Cost to buy from server
    sell: 0.0      # 0.0 = selling disabled
  DIRT:
    buy: 2.0
    sell: 1.0      # Players can sell for 1.0
  BEDROCK:
    buy: -1.0      # -1.0 = buying disabled
```

### Market Settings

```yaml
market:
  enabled: true
  gui-mode: modern              # "classic" or "modern"
  dynamic-pricing: true
  price-increase-per-buy: 0.001 # +0.1% per item bought
  price-decrease-per-sell: 0.001 # -0.1% per item sold
  default-sell-ratio: 0.5
  price-floor: 0.2              # Can't drop below 20% of base
  price-ceiling: 5.0            # Can't rise above 500% of base
  price-recovery:
    enabled: true
    rate: 0.01                  # 1% of gap per cycle
    interval-minutes: 10
```

### Auction House

```yaml
auction-house:
  enabled: true
  default-duration: 86400       # 24 hours (seconds)
  max-duration: 604800          # 7 days max
  listing-fee-percent: 2.0
  sales-tax-percent: 5.0
  max-listings-per-player: -1   # -1 = unlimited
  min-listing-price: 1.0
  purchase-mode: STACK          # STACK sells the whole stack, UNIT sells it per item
```

### Bulk Buy

A plain tap buys one item by default and shift-click buys a stack. On a phone the shift-click is
unreliable, so a player on a phone can have a plain tap buy the stack instead. The plugin detects
Android and iOS players through Floodgate, and every player can switch it on or off by hand.

```yaml
bulk-buy:
  auto-detect-mobile: true
  mobile-device-os: [GOOGLE, IOS]  # GOOGLE is Android, IOS is iOS
  default-amount: 64
```

### Spawners

A spawner is only mined with a tool that has Silk Touch, and only by a player who has the
`aureleconomy.spawner-mine` permission.

```yaml
spawners:
  require-silk-touch: true      # false lets any pickaxe produce the item
```

### Buy Orders

```yaml
buy-orders:
  enabled: true
  max-active-orders-per-player: 10
  min-price-per-piece: 0.1
  max-order-value: -1           # -1 = unlimited
  creation-fee-percent: 2.0
  sales-tax-percent: 5.0
```

### Web Dashboard

```yaml
web:
  enabled: true
  mode: cloud            # "local" = webserver inside the plugin (needs an open port)
                         # "cloud" = syncs to an external server (works on all hosts)
  local:                 # only used when mode is "local"
    host: "localhost"    # keeps the dashboard on this machine. "0.0.0.0" exposes it,
                         # and the session link in its URL, on every network interface
    port: 8585
    server-id: "local"   # how this server is addressed in dashboard URLs
    session-timeout-minutes: 60
    snapshot-interval-seconds: 30
    price-history-interval-minutes: 10
    cors-allowed-origins: []   # full origins allowed to call the API, empty means same-origin only
  cloud:                 # only used when mode is "cloud"
    url: "https://aurelium.alwaysdata.net"
    sync-interval: 30
```

Your server's `server-id` and `api-key` under `web.cloud` are generated automatically
on first run and saved to config. Don't share them: the key is what authorizes your
server to the dashboard.

In `local` mode the dashboard runs inside the plugin, so there is nothing else to host.
In `cloud` mode everything syncs to the hosted dashboard, so it works even on hosts
where you cannot open a port. Players open the dashboard with `/web`, which generates
a time-limited link; a session can also be revoked at any time.

Web purchases are queued before they are charged, and whether that queue survives a
restart is configurable:

```yaml
web-queue:
  type: memory           # memory (lost on restart) or sqlite (kept on disk)
  file: "web-queue.db"
```

### Network Syncing (MySQL Required)

Aurelium supports cross-server synchronization for BungeeCord and Velocity networks.

**MySQL is required** for synchronization. SQLite does not support cross-server data sharing. Point all backend servers to the same MySQL database:

- **Global Balances** - player balances refreshed on join across the network
- **Global Auction House** - active auctions and collection bin shared across all linked servers
- **Per-Server Markets** - dynamic prices stored in each server's local `config.yml`, allowing different economies per server while players keep the same wallet

### Language

The player-facing texts live in `messages.yml` in the plugin folder. It is
written on the first start and can be edited freely; a text you delete falls
back to the one that shipped with the plugin. A restart applies the changes.

- **Translate**: Change any message to your language
- **Color Codes**: Use MiniMessage formatting (e.g., `<green>`) or legacy `&` codes

---

## FAQ

**"Unknown Command"** - If `/market` or `/eco` says "Unknown command", the plugin failed to load.
- Check server console/logs for errors
- Ensure you have `Aurelium.jar` in `plugins/`
- Ensure you are running Paper (or compatible forks: Purpur, Pufferfish, Leaves)

**"No Permission"** - You need OP (`/op <player>`) or the `aureleconomy.admin` permission node. Standard player commands are enabled for everyone by default.

**Still not working?** - Open an issue on [GitHub](https://github.com/APPLEPIE6969/Aurelium/issues) with your server version, error logs, and steps to reproduce.
