# Aurelium - Changelog

## v1.5.5 - A Safer Economy, and a Dashboard That Behaves

*This release is about money not going missing, listings not going invisible, and a dashboard that does what its buttons say. The developer patch notes cover the same changes file by file and are at [patchnotes.md](https://github.com/APPLEPIE6969/Aurelium/blob/v1.5.5/patchnotes.md).*

### What Was Wrong

- **Several ways to be charged twice or not at all** - the auction house took a bid without taking the money, a failed balance read could invent a balance, filling a buy order could pay out and take the items twice, and a dashboard purchase that was retried after a timeout could be charged again. None of these were visible from inside the game: the server said the money moved before the database had agreed.
- **Money was rounded two different ways** - a balance and the price that produced it could disagree in the last cent, depending on which path the number took.
- **The auction house showed the first 45 listings and nothing else** - on a busy server every listing after that was invisible to buyers and expired unsold.
- **The dashboard could show a price of "NaN"** and, until this release, a player who opened their dashboard link from another website could have that website read their dashboard.
- **Finished data piled up forever** - ended auctions, old earnings that were never collected, and a database backup for every plugin update stayed in your files for good.
- **Some settings did nothing** - the list of websites allowed to reach your dashboard was read by no code, and the text file for translations was never loaded, so a server owner who translated their messages changed nothing at all.

### What's New

- **You can end a player's dashboard link from the dashboard itself** - the header has a Log out button now. It tells the server to revoke that link straight away, so it stops working for anyone who still has it.
- **Phone players can buy a stack with one tap** - buying a stack needed a shift-click, which is awkward on a phone. A player on Android or iOS, through the Bedrock bridge, now has their plain tap buy the stack, and every player can switch that on by hand.
- **The auction house has pages** - all of your listings are reachable now, not just the first 45, and a search pages through the matches it found rather than through everything.
- **Admins can put the prices back** - three new commands under `/eco`: one puts the configured price back for an item or for everything, one saves the current prices, and one restores them. If prices ever run away, the recovery is one command instead of a hand edit of the config while the server is stopped.
- **A dashboard purchase cannot be charged twice** - the dashboard now marks each purchase, so a click that is sent twice, or retried because the answer never arrived, is one purchase.
- **Every movement of money is recorded** - the plugin keeps a history of who paid whom, what was bought and what it cost, and `/eco history <player>` reads it.
- **Old data is cleaned up** - ended auctions that both sides have collected, earnings nobody came back for, and old database backups are removed on a schedule. The windows are yours to set.
- **The texts are in their own file** - the file for translations is now the source of the messages the plugin shows. It is written on the first start, the values you had set before are copied into it, and a message you delete falls back to the one that came with the plugin.

### Bug Fixes

- **Bids and purchases now move the money before they move the items.** If the payment cannot be made, nothing is delivered, and if a payout fails, your items are not taken away.
- **A buy order that is filled and cancelled at the same time cannot pay out twice.**
- **A price you type can no longer become a number that takes the server's memory.** A price with an exponent in it used to be read as an enormous number, which could slow the server down badly.
- **The dashboard is now throttled and its request bodies are bounded**, so one page in a loop cannot take the dashboard down for everybody.
- **A collected item is the item you listed**, not a copy of what the window drew.
- **The collection bin is drawn from a snapshot** rather than being read out of the database once a second, and collecting an item no longer blocks the server while it happens.
- **The search box keeps its query** when you turn a page or when the window is rebuilt.
- **An item you sell is priced as the item the window is holding**, and the same price is used everywhere: in game, on the dashboard and in the cloud.
- **A custom item is registered once**, order-only items are in the buy-order catalogue, items with the same lore but different materials are no longer treated as the same item, and registrations are written to the database before the server stops.
- **Mining a spawner now needs the permission and, by default, Silk Touch.** `/stocks` needs its own permission too.
- **Offline earnings are announced in the currency they were paid in.**
- **The database reads old text timestamps correctly**, and a migration that fails halfway now rolls back.
- **The update check runs once per start**, and a player's scan cooldown is cleared when they leave.
- **The dashboard's price and the price you were charged are the same number to the last cent.**
- **The dashboard never shows "NaN"** for an amount it could not read.
- **A purchase message tells you what you bought**, without counting the items twice.
- **Buying part of a stack is safe from a crash or a database error.** The payment, the reduced stack and a note that the purchase happened now move together, the item goes into your inventory on the server's main thread, and a server that stops between paying and handing over leaves the item waiting for you in your collection bin the next time it starts.
- **A buy order cannot exist without being paid for.** The money was taken and the answer thrown away, so an order could be placed for a balance that was not there, and selling into that order paid the seller out of nothing. The payment is the authority now: if it does not go through, no order is created and you are told.
- **A cancelled order tells you when the money could not be returned.** The refund was reported as done whether or not it was, so a player could be left with the order cancelled and the money gone and no idea. It is now reported as a failure, with the amount written to the console so an admin can return it by hand.
- **A seller is told when a buy order payment could not be credited.** The items had already changed hands by then, so the seller was told the sale was paid when it was not.
- **Listing an item tells you when the listing fee could not be charged,** and the item is not listed. If the listing fails and the fee cannot be returned, you are told that instead of being told the fee came back.
- **An admin command tells the admin when the money did not move.** Giving and taking money with `/eco` reported success even when the database refused the write, which is the wrong answer to believe when you are dealing with someone who is cheating.

### Security

- **A dashboard link cannot be used as a password in a web address.** The link used to be accepted as part of the address, which put a live session into browser history and into every log between the browser and the server. It is now sent as a header, and the browser is told not to pass the address on.
- **The dashboard API answers with a strict referrer policy**, so a page cannot learn where a player came from.
- **The Vault plugin is downloaded in the background and checked against a known checksum** before it is put in your plugins folder. It no longer holds up the server's start while it downloads.
- **Your cloud dashboard key is no longer written to the log**, not even partly.
- **The websites allowed to reach your dashboard are now honoured**, and the setting that was there but unused now does what it says.

### What You Need To Do

Nothing for the ordinary case. Take the download that matches your Minecraft version, the same as always.

Two things changed where you might want to look:

- **The messages moved out of your config file into a new file next to it**, the messages file. The texts you had set are copied into it, so nothing is lost. The new file is written on the first start and is yours to edit from then on.
- **Your database is upgraded on the first start** to add the money history, to store prices exactly, and to keep a record of the purchases the server has already handled. It happens once, on startup, and the console tells you when it is done. **Take a backup of your database before the first start on a new version**, the same as for any upgrade.

If you want the old texts back in your config file, they are still there and still ignored. Nothing reads them any more.

---

## v1.5.4.1 - Dashboard Market Item Fix

*Aurelium builds each market item at the moment you buy or sell it, so the item you end up with always matches the item the dashboard showed you. This release finishes that for the two kinds of item that share one base item between them: mob spawners and enchanted books. The developer patch notes cover the same change file by file and are at [patchnotes.md](https://github.com/APPLEPIE6969/Aurelium/blob/v1.5.4.1/patchnotes.md).*

### What Was Wrong

- **Buying a mob spawner from the dashboard gave you an empty spawner** - every mob spawner is the same basic item, with the specific mob stored inside it. When you bought through the dashboard that detail was dropped, so you paid the iron golem spawner price and received a spawner with nothing in it. Enchanted books had the same problem: you paid the price of the spell you picked and received a book with no spell on it.
- **Selling a spawner or an enchanted book paid out the most expensive price** - this was the more serious half. When you sold through the dashboard, the check only confirmed you were holding something of the same basic kind, so one empty spawner could be sold over and over as the most valuable spawner in the game, and one empty book could be sold as the most valuable spell. **If you sold any mob spawner or enchanted book through the dashboard, it is worth checking your balance.**

### What Changed

- Items bought through the dashboard are now built exactly the way they are when you trade through the in-game shop, so a mob spawner arrives with its mob in it and an enchanted book arrives with its spell on it.
- Selling now only takes the exact item you picked. A plain spawner can no longer be sold as an iron golem spawner, and a plain book can no longer be sold as a named spell.
- **Buying and selling through the dashboard now check the money actually moved.** Previously the server would hand over the item without confirming the payment had gone through, and would take your items without confirming it could pay you. If a payment fails you now get a clear message and nothing changes hands.
- **If your server's database is not on the same machine, money commands may feel slightly slower.** Buying, selling, paying and any other money operation now waits for the database to confirm before reporting back, instead of reporting immediately and quietly sorting it out afterwards. That wait is what makes it possible to tell you the truth about whether the money moved. If you notice lag spikes on money operations and your database is remote, this is why.
- Everything else, including all ordinary blocks, ores, mob drops and crops, behaves exactly as before.

### What You Need To Do

Nothing. This replaces your current download, your prices are unchanged, and no configuration needs editing. Take the download that matches your Minecraft version, the same as always.

## v1.5.4 - Version Checker & Cloud Dashboard Hardening

*Want the detail behind these changes? The developer patch notes cover the same
updates file by file, including why each one was needed. See them at
[patchnotes.md](https://github.com/APPLEPIE6969/Aurelium/blob/v1.5.4/patchnotes.md).*

### What's New

- **Aurelium tells you when a newer version is out** - when your server starts, it checks Modrinth to see whether there is a newer version for your Minecraft version. If there is, your console tells you how many versions behind you are and where to get the update. It does this quietly in the background, so it never slows your startup.
- **Your dashboard reconnects by itself if you change its key** - the dashboard, which is the web page players open from the game, gives your server a secret code so it knows which server is yours, and that code is saved in your config file. If you ever need to swap it for a new one, Aurelium now recognises the server and reconnects on its own, so you no longer have to sign in and set the dashboard up again by hand.
- **Dashboard admin commands are now locked** - the commands that manage servers now only work if you set a password first. You set it as `REGISTRATION_SECRET` in your host's environment settings, the same place you would put any other secret. If you never set one, the dashboard turns those commands away instead of leaving them open. **If you use admin commands on the dashboard, set this before you upgrade.**
- **Tested on the latest stable Paper** - Paper has released newer stable versions for 26.2 and 26.1.2. Aurelium is now tested on those instead of the earlier pre-release versions. Each Minecraft version still has its own download, so you pick the one matching your server.
- **The dashboard has a new home** - the hosted dashboard now runs at `https://aurelium.alwaysdata.net`. Your config updates itself the first time the server starts after upgrading, and the console confirms it happened. There is nothing to change by hand.
- **The local dashboard no longer opens itself to the internet** - if you set `mode: local`, the website used to answer any computer that could reach your server, even when your config said to keep it local. On a publicly reachable host that meant anyone who found the right address could see it, and the link players use travelled unencrypted. It now only answers the computers your config allows. **If you open your local dashboard from a different machine, add `host: "0.0.0.0"` under `web.local` to keep doing that** - the plugin warns you in the console when you use a setting like this.
- **You can end a player's dashboard link straight away** - if you want to cut a player off, their link stops working the moment you use the command, rather than staying usable until it times out on its own. Links already stopped working on their own when a player left the server.

### Bug Fixes

- **Spawners can be bought again** - every spawner was showing a price of 0, which meant they could not be bought at all. They appeared worthless on the dashboard too, and their price history charts came out as a flat line, which is why those charts looked empty. They now show and charge their real price. **You do not need to change your config**, the prices you already set are used as they are.
- **Your items show up on the dashboard again** - the dashboard was showing no items at all for many players. Two separate problems were causing it. One quietly threw away anything bigger than two megabytes, and your item list is normally bigger than that, so it was dropped every time. The other was worse: a routine background check was overwriting your real data with an empty update every thirty seconds. Both are fixed, and the dashboard now shows your actual items.
- **Purchases finish straight away** - buying something from the dashboard always waited about twenty seconds and then told you it had timed out, even when the purchase had actually gone through and the items were delivered. The dashboard was asking the server a question the server had no way to answer. It can answer now, so purchases confirm as soon as they land and you are no longer left wondering whether they worked.
- **The price history chart shows you values** - move your mouse across the chart and a line follows it, with a dot marking the spot and the price and time shown for that point.
- **The price history chart fits on the screen** - the window was too narrow to read the chart properly. It now opens much wider, and fades closed like the other popups instead of vanishing.
- **The currency badge is gone from market cards** - it repeated information already shown on the card and made the prices harder to line up.
- **A security hole in dashboard links is closed** - the parts of the website that open and refresh a player's link, and the part that confirms a purchase, could be reached without the right key. Anyone who knew or guessed your server's details could have opened a link for themselves and seen player balances, or confirmed purchases. All of it now requires your server's own key and turns away anything else.
- **Dashboard buttons work again** - the security improvements in this release initially stopped the dashboard's buttons, confirmation boxes and popups from responding. They all work again, and nothing about how the page looks has changed.
- **Google Analytics removed** - it was loading tracking code from another company onto a page that shows player balances, and it had never been set up to actually record anything.
- **Missing item icons no longer flood your console** - when an item picture could not be found, the plugin kept retrying and filled the console with repeated warnings. It now tries the older versions of that item once each, then gives up.
- **The price history chart can be opened again** - the little trend line next to each item did nothing when clicked, so the chart could not be reached from the dashboard at all. Click it, or tab to it and press Enter, and you get the price history for that item.
- **The price history chart is readable now** - the chart was being drawn at half the size it was displayed at, which shrank the date labels down to about 5 pixels tall and piled them on top of each other. It now draws at full size, so the dates are legible on any screen. The first and last dates are labelled, and the lowest price no longer sits on top of them.
- **MySQL is properly tested now** - we now check that a MySQL database really does save and hand back your balances, prices and auctions, instead of assuming it worked. If you use MySQL, that is confirmed on every release.

### Security

- The dashboard is now much harder to attack. The connection is always encrypted, another website cannot embed your dashboard on their own pages, and your browser is told not to hang on to player details after you close the page. None of this needs maintaining by hand, because none of it depends on code written straight into the page.
- The local dashboard gets the same protections. It keeps working over plain local connections, since that never leaves your machine.
- Dashboard links from players who have not joined your server in a few days are now cleared automatically instead of being kept forever, so the dashboard stays fast as more players use it.

## v1.5.3 - Paper 26.2 Support & Web Dashboard Overhaul

### What's New

- **Paper 26.2 support** - works with the latest Paper alpha builds
- **Web dashboard is now persistent** - your market data, auctions, and player sessions survive server restarts (powered by Astra DB)
- **All sensitive data is encrypted** - API keys, player UUIDs, balances, and session tokens are encrypted with AES-256 before being stored in the database. Even if someone gets access to the database, they can't read your players' data
- **Auction quantity selector (web)** - when buying a BIN auction with stacked items (like 64x Diamonds), you can now choose how many you want instead of being forced to buy the whole stack
- **Auction category sidebar (web)** - the auction page now has the same sidebar as the market, with filters for All Listings, BIN Listings, and BID Listings
- **Per-item pricing (web)** - auctions and market items now show the price per item, not just the total

### Bug Fixes

- **Sessions survive restarts** - player web sessions no longer break after the server restarts
- **No more silent data loss** - if the database write fails, you get an error instead of the server pretending everything worked fine
- **Better input validation (web)** - the website now properly rejects invalid amounts and IDs instead of silently accepting them
- **Network errors handled (web)** - temporary database connection issues no longer crash the website
- **Auction empty states (web)** - filtering by category now shows "No auctions in this category" instead of showing all auctions
- **Smooth modal animations (web)** - closing bid/purchase popups now animates smoothly instead of vanishing instantly
- **Quantity button states (web)** - the + button grays out when you hit the max, the - button grays out at 1
- **Correct BIN label (web)** - buy-now listings show "Price (per item)" instead of "Your Bid (per item)"
- **Better item icons (web)** - fallback chain tries multiple Minecraft versions before showing a generic box icon

---

## v1.5.2 - Custom Item Display Name Fix

### Bug Fixes

- Custom items now show their proper display name in the market instead of the raw material name

---

## v1.5.1 - Cloud Dashboard URL Fix

### Bug Fixes

- Fixed the cloud dashboard sometimes not registering properly

---

## v1.5.0 - Custom Item Scanner

### What's New

- **Auto-detects custom items** - Aurelium now automatically finds custom items from ItemsAdder, Oraxen, MMOItems, MythicMobs, ExecutableItems, Nexo, and SX-Item. No manual config needed
- **/customitems command** - manage discovered items:
  - `/customitems scan` - rescan for new items
  - `/customitems list` - see all discovered items
  - `/customitems info <id>` - item details
  - `/customitems reload` - reload config
  - `/customitems toggle <id>` - enable/disable an item
  - `/customitems price <id> <buy> [sell]` - set prices
- **Cross-plugin dedup** - if the same item exists in multiple plugins, it only shows up once
- **Config overrides** - discovered items are saved to config.yml so you can edit prices and they persist across restarts

### Bug Fixes

- Fixed database schema issues on fresh MySQL installs
- Fixed race conditions in custom item scanning
- Fixed price clamping bugs
- Fixed auction display names for custom items
- Fixed MySQL 8.0 compatibility

---

## v1.4.5 - MySQL & Auction House Fixes

### Bug Fixes

- Fixed MySQL 8.0.20+ compatibility
- Auction messages now show custom item display names

---

## v1.4.3 - CI & Testing Infrastructure

- Added automated in-game testing to ensure all commands work correctly

---

## v1.4.2 - Security & Performance Hardening

### What's New

- Session tokens now use cryptographically secure random generation

### Bug Fixes

- Fixed BungeeCord/Velocity balance sync
- Fixed performance issues with cloud sync and database cleanup

---

## v1.4.1 - Web Stability Hotfix

### Bug Fixes

- Cloud sync now automatically reconnects if the web server restarts

---

## v1.4.0 - Security, Enchantments & Cleanup

### What's New

- Enchantment books have individual prices based on rarity and level
- Added new enchantments: Breach, Density, Wind Burst
- Web dashboard balance updates instantly after in-game transactions

### Bug Fixes

- Various market, auction, and sell GUI fixes
- Economy transactions are now atomic (no duping possible)
- Web purchases are deduplicated
- All GUIs lock shift-click and drag to prevent exploits
