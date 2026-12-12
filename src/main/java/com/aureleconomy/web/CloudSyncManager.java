package com.aureleconomy.web;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.auction.AuctionManager;
import com.aureleconomy.economy.MoneyFormat;
import com.aureleconomy.market.MarketItems;
import com.aureleconomy.market.MarketItems.Category;
import com.aureleconomy.market.MarketItems.MarketEntry;
import com.aureleconomy.scanner.CustomItemRegistry;
import com.aureleconomy.scanner.CustomMarketItem;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.security.SecureRandom;

/**
 * Manages all communication between the MC plugin and the central
 * Render web server. Uses java.net.http.HttpClient (JDK 21, no deps).
 *
 * Lifecycle:
 * 1. register() — called once on startup
 * 2. startSync() — begins periodic data push + purchase polling
 * 3. stop() — cancels timers on shutdown
 */
public class CloudSyncManager {

    private static final MiniMessage MM = MiniMessage.miniMessage();
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    /** Where the dashboard lives now. */
    public static final String CURRENT_DASHBOARD_URL = "https://aurelium.alwaysdata.net";

    /**
     * Hosts that shipped as the configured default and have since been retired.
     *
     * <p>Bukkit never overwrites a user's config.yml, so an install upgrading from an earlier
     * version still has the old host sitting in web.cloud.url. That host is gone, so the server
     * would sync into a 503 for ever. getString(path, default) does not help: the key is present,
     * so the default never applies. These entries are rewritten on startup instead.
     *
     * <p>Matching ignores scheme, trailing slashes and case, so http://, https:// and
     * HTTPS://WebAureliumMC.onrender.com/ all resolve to the same host.
     */
    private static final String[] RETIRED_DASHBOARD_HOSTS = {
            "webaureliummc.onrender.com",
    };

    private final AurelEconomy plugin;
    private final HttpClient http;
    private final String baseUrl;
    private String serverId;
    private String apiKey;
    private String prevApiKey;
    private final String registrationSecret;
    private final int syncInterval;
    private final ProcessedPurchaseStore purchaseStore;

    private BukkitTask syncTask;
    private BukkitTask purchaseTask;
    private BukkitTask priceHistoryTask;
    private boolean registered = false;
    private boolean registrationFailed = false;
    private int registrationFailureCount = 0;
    private static final int MAX_REGISTRATION_FAILURES = 3;

    public CloudSyncManager(AurelEconomy plugin) {
        this.plugin = plugin;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(60))
                .build();

        this.baseUrl = resolveDashboardUrl();
        this.syncInterval = plugin.getConfig().getInt("web.cloud.sync-interval", 30);

        String id = plugin.getConfig().getString("web.cloud.server-id", "");
        String key = plugin.getConfig().getString("web.cloud.api-key", "");
        String prevKey = plugin.getConfig().getString("web.cloud.prev-api-key", "");
        String regSecret = plugin.getConfig().getString("web.cloud.registration-secret", "");

        if (id.isEmpty()) {
            id = UUID.randomUUID().toString().substring(0, 8);
            plugin.getConfig().set("web.cloud.server-id", id);
            plugin.saveConfig();
        }
        if (key.isEmpty()) {
            key = UUID.randomUUID().toString().replace("-", "");
            plugin.getConfig().set("web.cloud.api-key", key);
            plugin.saveConfig();
        }

        this.serverId = id;
        this.apiKey = key;
        this.prevApiKey = prevKey;
        this.registrationSecret = regSecret;
        this.purchaseStore = new ProcessedPurchaseStore(plugin);
    }

    /**
     * Reads web.cloud.url, rewriting it when it still points at a retired host.
     *
     * <p>Returns the URL to use for this session and persists the change, so the fix survives
     * restarts and the user's file matches what the plugin is actually using.
     */
    private String resolveDashboardUrl() {
        String configured = plugin.getConfig().getString("web.cloud.url", CURRENT_DASHBOARD_URL);
        if (configured == null || configured.isBlank()) {
            configured = CURRENT_DASHBOARD_URL;
            plugin.getConfig().set("web.cloud.url", configured);
            plugin.saveConfig();
            return configured;
        }

        String trimmed = configured.trim();
        String host = hostOf(trimmed);
        for (String retired : RETIRED_DASHBOARD_HOSTS) {
            if (retired.equals(host)) {
                plugin.getConfig().set("web.cloud.url", CURRENT_DASHBOARD_URL);
                plugin.saveConfig();
                plugin.getComponentLogger().warn("Cloud dashboard URL '" + trimmed
                        + "' has been retired. Updated web.cloud.url to " + CURRENT_DASHBOARD_URL
                        + ". This is expected when upgrading from an older version.");
                return CURRENT_DASHBOARD_URL;
            }
        }
        // Not retired: respect whatever the admin chose, including a self-hosted dashboard.
        return trimmed;
    }

    /** Host portion of a URL, lower-cased, for comparing against the retired list. */
    private static String hostOf(String url) {
        String rest = url;
        int schemeEnd = rest.indexOf("://");
        if (schemeEnd >= 0) {
            rest = rest.substring(schemeEnd + 3);
        }
        int cut = rest.length();
        for (char c : new char[]{'/', '?', '#', ':'}) {
            int i = rest.indexOf(c);
            if (i >= 0 && i < cut) {
                cut = i;
            }
        }
        return rest.substring(0, cut).toLowerCase(java.util.Locale.ROOT);
    }

    // ── Lifecycle ────────────────────────────────────────────────────

    public void start() {
        attemptRegistration(1);

        long syncTicks = syncInterval * 20L;
        syncTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            if (!registered && !registrationFailed) {
                try {
                    register();
                    registered = true;
                    registrationFailureCount = 0; // Reset on success
                    plugin.getComponentLogger().info("Cloud dashboard registered (late) — server ID: " + serverId);
                } catch (Exception e) {
                    String msg = e.getMessage();
                    if (msg != null && (msg.contains("HTTP 403") || msg.contains("HTTP 401"))) {
                        registrationFailureCount++;
                        if (registrationFailureCount >= MAX_REGISTRATION_FAILURES) {
                            registrationFailed = true;
                            plugin.getComponentLogger().error("Cloud dashboard registration failed after " + MAX_REGISTRATION_FAILURES + " attempts (auth error): " + msg);
                            plugin.getComponentLogger().error("Your server-id has a stale entry in the dashboard with a different API key.");
                            plugin.getComponentLogger().error("Fix: Delete the old server entry from the dashboard at https://aurelium.alwaysdata.net, or set web.cloud.registration-secret in config.yml to match the dashboard's REGISTRATION_SECRET env var.");
                        } else {
                            plugin.getComponentLogger().warn("Cloud dashboard registration failed (attempt " + registrationFailureCount + "/" + MAX_REGISTRATION_FAILURES + "): " + msg);
                        }
                    }
                    return;
                }
            }
            try {
                syncMarketData();
            } catch (Exception e) {
                String msg = e.getMessage();
                if (msg != null && (msg.contains("received no bytes") || msg.contains("Connection reset") || msg.contains("timed out"))) {
                    plugin.getComponentLogger().warn("Cloud sync: Server is likely waking up or connection reset. Retrying in " + syncInterval + "s...");
                } else {
                    plugin.getComponentLogger().warn("Cloud sync failed: " + msg);
                }
            }
        }, syncTicks, syncTicks);

        purchaseTask = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            if (!registered)
                return;
            CompletableFuture.supplyAsync(() -> {
                try {
                    return fetchPendingPurchases();
                } catch (Exception e) {
                    if (e.getMessage() != null && !e.getMessage().contains("Dash")) {
                        plugin.getComponentLogger().warn("Purchase fetch failed: " + e.getMessage());
                    }
                    return Collections.<Map<String, Object>>emptyList();
                }
            }).thenAccept(pending -> {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    executePurchases(pending);
                    if (!pending.isEmpty()) {
                        CompletableFuture.runAsync(() -> {
                            try {
                                syncMarketData();
                            } catch (Exception ignored) {
                            }
                        });
                    }
                });
            });
        }, 40L, 40L);

        priceHistoryTask = Bukkit.getScheduler().runTaskTimerAsynchronously(plugin, () -> {
            if (!registered)
                return;
            try {
                recordPriceSnapshot();
            } catch (Exception e) {
                plugin.getComponentLogger().warn("Price history snapshot failed: " + e.getMessage());
            }
        }, 200L, 12000L);

        reconcileConfirmations();
    }

    /**
     * H9: a confirmation that never reached the dashboard leaves its row READY.
     * The purchase itself already happened, so it must not be executed again:
     * only the answer is re-sent.
     */
    private void reconcileConfirmations() {
        try {
            purchaseStore.prune();
            List<ProcessedPurchaseStore.Confirmation> pending = purchaseStore.pendingConfirmations();
            if (pending.isEmpty()) {
                return;
            }
            plugin.getComponentLogger().info("Retrying " + pending.size()
                    + " purchase confirmation(s) that did not reach the dashboard.");
            for (ProcessedPurchaseStore.Confirmation confirmation : pending) {
                CompletableFuture.runAsync(() -> deliverConfirmation(
                        confirmation.purchaseId(), confirmation.success(),
                        confirmation.newBalance(), confirmation.spent()));
            }
        } catch (RuntimeException e) {
            plugin.getComponentLogger().warn("Could not reconcile web purchases: " + e.getMessage());
        }
    }

    private void attemptRegistration(int attempt) {
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
            try {
                plugin.getComponentLogger().info("Cloud dashboard: registering (attempt " + attempt + "/3)...");
                register();
                registered = true;
                registrationFailureCount = 0; // Reset on success
                plugin.getComponentLogger().info("Cloud dashboard registered — server ID: " + serverId);
                try {
                    syncMarketData();
                } catch (Exception ignored) {
                }
            } catch (Exception e) {
                String msg = e.getMessage();
                if (msg != null && (msg.contains("HTTP 403") || msg.contains("HTTP 401"))) {
                    registrationFailureCount++;
                    // Auto-recover from stale entry: dashboard now auto-deletes stale entries, so retry with SAME serverId
                    if (msg.contains("stale entry") || msg.contains("already registered with different API key")) {
                        plugin.getComponentLogger().warn("Stale dashboard entry detected — retrying with same serverId (dashboard auto-cleans stale entries)...");
                        if (attempt < 3) {
                            long delay = 300L * attempt;
                            Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> attemptRegistration(attempt + 1), delay);
                        } else {
                            plugin.getComponentLogger().error("Cloud dashboard registration gave up after " + attempt + " attempts");
                            registrationFailed = true;
                        }
                        return;
                    }
                    if (registrationFailureCount >= MAX_REGISTRATION_FAILURES) {
                        registrationFailed = true;
                        plugin.getComponentLogger().error("Cloud dashboard registration failed after " + MAX_REGISTRATION_FAILURES + " attempts (auth error): " + msg);
                        plugin.getComponentLogger().error("Your server-id has a stale entry in the dashboard with a different API key.");
                        plugin.getComponentLogger().error("Fix: Delete the old server entry from the dashboard at https://aurelium.alwaysdata.net, or set web.cloud.registration-secret in config.yml to match the dashboard's REGISTRATION_SECRET env var.");
                    } else {
                        plugin.getComponentLogger().warn("Cloud dashboard registration failed (attempt " + registrationFailureCount + "/" + MAX_REGISTRATION_FAILURES + "): " + msg);
                        if (attempt < 3) {
                            long delay = 300L * attempt;
                            Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> attemptRegistration(attempt + 1), delay);
                        }
                    }
                } else if (msg != null && (msg.contains("HTTP 4") || msg.contains("HTTP 5") || msg.contains("http 4") || msg.contains("http 5"))) {
                    registrationFailed = true;
                    plugin.getComponentLogger().error("Cloud dashboard registration failed (dashboard returned error): " + msg);
                    plugin.getComponentLogger().error("Cloud dashboard disabled. Set web.cloud.url in config if you have a dashboard.");
                } else {
                    plugin.getComponentLogger().error("Registration attempt " + attempt + " failed (transient): " + msg);
                    if (attempt < 3) {
                        long delay = 300L * attempt;
                        Bukkit.getScheduler().runTaskLaterAsynchronously(plugin, () -> attemptRegistration(attempt + 1), delay);
                    } else {
                        plugin.getComponentLogger().error("Cloud dashboard registration gave up after " + attempt + " attempts");
                    }
                }
            }
        });
    }

    public void stop() {
        if (syncTask != null)
            syncTask.cancel();
        if (purchaseTask != null)
            purchaseTask.cancel();
        if (priceHistoryTask != null)
            priceHistoryTask.cancel();
    }

    public boolean isRegistered() {
        return registered;
    }

    public String getServerId() {
        return serverId;
    }

    public CompletableFuture<String> createSessionUrl(Player player) {
        byte[] tokenBytes = new byte[32];
        SECURE_RANDOM.nextBytes(tokenBytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);

        return CompletableFuture.supplyAsync(() -> {
            int maxRetries = 3;
            for (int attempt = 1; attempt <= maxRetries; attempt++) {
                try {
                    String sessionJson = buildPlayerJson(player, token);
                    postJson("/api/session", sessionJson);
                    return baseUrl + "/shop/" + serverId + "?token=" + token;
                } catch (Exception e) {
                    if (attempt == maxRetries) {
                        plugin.getComponentLogger().warn("Failed to create cloud session after " + maxRetries + " attempts: " + e.getMessage());
                        throw new CompletionException(e);
                    }
                    plugin.getComponentLogger().warn("Cloud session creation attempt " + attempt + " failed, retrying: " + e.getMessage());
                    try { Thread.sleep(500L * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); throw new CompletionException(ie); }
                }
            }
            throw new IllegalStateException("Unreachable");
        });
    }

    public void updatePlayerBalance(Player player) {
        if (!registered) return;

        CompletableFuture.runAsync(() -> {
            try {
                String json = buildPlayerJson(player, null);
                postJson("/api/session-update", json);
            } catch (Exception e) {
            }
        });
    }

    private String buildPlayerJson(Player player, String token) {
        String defaultCurrency = plugin.getEconomyManager().getDefaultCurrency();
        BigDecimal balance = plugin.getEconomyManager().getBalance(player, defaultCurrency);

        StringBuilder balancesJson = new StringBuilder("{");
        balancesJson.append("\"").append(escJson(defaultCurrency)).append("\":").append(balance);

        if (plugin.getConfig().isConfigurationSection("economy.currencies")) {
            for (String cur : plugin.getConfig()
                    .getConfigurationSection("economy.currencies").getKeys(false)) {
                if (!cur.equals(defaultCurrency)) {
                    BigDecimal bal = plugin.getEconomyManager().getBalance(player, cur);
                    balancesJson.append(",\"").append(escJson(cur)).append("\":").append(bal);
                }
            }
        }
        balancesJson.append("}");

        StringBuilder json = new StringBuilder();
        json.append("{\"playerUuid\":\"").append(player.getUniqueId()).append("\"")
                .append(",\"playerName\":\"").append(escJson(player.getName())).append("\"")
                .append(",\"balances\":").append(balancesJson)
                .append(",\"defaultCurrency\":\"").append(escJson(defaultCurrency)).append("\"")
                .append(",\"serverId\":\"").append(escJson(serverId)).append("\"");

        if (token != null) {
            json.append(",\"token\":\"").append(token).append("\"");
        }

        json.append("}");
        return json.toString();
    }

    // ── Registration ─────────────────────────────────────────────────

    private void register() throws Exception {
        String serverName = plugin.getServer().getName();

        plugin.getComponentLogger().info("Cloud dashboard: registering serverId=" + serverId + " (apiKey redacted)");

        StringBuilder json = new StringBuilder();
        json.append("{\"serverId\":\"").append(escJson(serverId)).append("\"")
                .append(",\"apiKey\":\"").append(escJson(apiKey)).append("\"")
                .append(",\"serverName\":\"").append(escJson(serverName)).append("\"}");

        String response = postJsonWithCurrentKey("/api/register", json.toString());

        // Update prev-api-key on every successful registration so we always have proof of current key
        if (response.contains("\"success\":true")) {
            plugin.getConfig().set("web.cloud.prev-api-key", apiKey);
            plugin.saveConfig();
            this.prevApiKey = apiKey;
            if (response.contains("\"reRegistered\":true")) {
                plugin.getComponentLogger().info("Cloud dashboard: API key rotated, prev-api-key updated");
            } else {
                plugin.getComponentLogger().info("Cloud dashboard: registered successfully");
            }
        }
    }

    private String postJsonWithCurrentKey(String endpoint, String json) throws Exception {
        HttpRequest.Builder req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + endpoint))
                .header("Content-Type", "application/json")
                .header("X-Api-Key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(60));

        // Send previous API key as proof of ownership for key rotation
        if (prevApiKey != null && !prevApiKey.isEmpty()) {
            req.header("X-Current-Api-Key", prevApiKey);
        }

        // Send registration secret for authorized key rotation
        if (registrationSecret != null && !registrationSecret.isEmpty()) {
            req.header("X-Registration-Secret", registrationSecret);
        }

        HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            String body = resp.body();
            if (resp.statusCode() == 503 && body.contains("\"queued\":true")) {
                int posIndex = body.indexOf("\"position\":");
                String pos = "?";
                if (posIndex != -1) {
                    int start = posIndex + 11;
                    int end = body.indexOf("}", start);
                    if (end != -1)
                        pos = body.substring(start, end).trim();
                }
                throw new RuntimeException("Dashboard Waitlist active. Waiting in queue (Position: " + pos + ").");
            }

            if (resp.statusCode() == 403 && body.contains("Invalid server ID or API key")) {
                this.registered = false;
            }

            String snippet = body.length() > 200 ? body.substring(0, 200) + "..." : body;
            throw new RuntimeException("HTTP " + resp.statusCode() + " (" + endpoint + "): " + snippet);
        }
        return resp.body();
    }

    // ── Data Sync ────────────────────────────────────────────────────

    private void syncMarketData() throws Exception {
        StringBuilder json = new StringBuilder();
        json.append("{\"serverId\":\"").append(escJson(serverId)).append("\"");

        // Categories
        json.append(",\"categories\":[");
        Category[] cats = Category.values();
        for (int i = 0; i < cats.length; i++) {
            Category cat = cats[i];
            if (i > 0)
                json.append(",");
            json.append("{\"id\":\"").append(escJson(cat.name())).append("\"");
            json.append(",\"name\":\"").append(escJson(cat.name)).append("\"");
            json.append(",\"icon\":\"").append(escJson(cat.icon.name().toLowerCase())).append("\"");
            json.append(",\"itemCount\":").append(MarketItems.getItems(cat).size());
            json.append("}");
        }
        json.append("]");

        // Items grouped by category
        json.append(",\"items\":{");
        for (int c = 0; c < cats.length; c++) {
            Category cat = cats[c];
            if (c > 0)
                json.append(",");
            json.append("\"").append(escJson(cat.name())).append("\":[");

            List<MarketEntry> entries = MarketItems.getItems(cat).stream()
                    .filter(e -> !plugin.getMarketManager().isBlacklisted(e.material))
                    .toList();

            for (int i = 0; i < entries.size(); i++) {
                MarketEntry entry = entries.get(i);
                if (i > 0)
                    json.append(",");

                String key = plugin.getMarketManager().entryKey(entry);
                String displayName = entry.customName != null ? entry.customName
                        : entry.material.name().replace("_", " ");
                BigDecimal buyPrice = plugin.getMarketManager().getBuyPrice(key);
                String currency = plugin.getMarketManager().getCurrency(key);

                json.append("{\"key\":\"").append(escJson(key)).append("\"");
                json.append(",\"material\":\"").append(escJson(entry.material.name().toLowerCase())).append("\"");
                json.append(",\"name\":\"").append(escJson(displayName)).append("\"");
                json.append(",\"price\":").append(buyPrice.doubleValue());
                json.append(",\"priceFormatted\":\"")
                        .append(escJson(plugin.getEconomyManager().getFormattedWithSymbol(buyPrice, currency))).append("\"");
                json.append(",\"currency\":\"").append(escJson(currency)).append("\"");
                json.append(",\"currencySymbol\":\"")
                        .append(escJson(plugin.getEconomyManager().getCurrencySymbol(currency))).append("\"");
                json.append("}");
            }
            json.append("]");
        }
        json.append("}");

        // ── Auctions
        json.append(",\"auctions\":[");
        List<com.aureleconomy.auction.AuctionItem> auctions = plugin.getAuctionManager().getActiveAuctions();
        for (int i = 0; i < auctions.size(); i++) {
            com.aureleconomy.auction.AuctionItem ai = auctions.get(i);
            if (i > 0)
                json.append(",");
            String sellerName = resolvePlayerName(ai.getSeller());
            String itemName = ai.getItem().getType().name().replace("_", " ");
            if (ai.getItem().hasItemMeta() && ai.getItem().getItemMeta().hasDisplayName()) {
                itemName = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer
                        .plainText().serialize(ai.getItem().getItemMeta().displayName());
            }
            json.append("{\"id\":").append(ai.getId());
            json.append(",\"seller\":\"").append(escJson(sellerName)).append("\"");
            json.append(",\"sellerUuid\":\"").append(ai.getSeller().toString()).append("\"");
            json.append(",\"itemName\":\"").append(escJson(itemName)).append("\"");
            json.append(",\"material\":\"").append(escJson(ai.getItem().getType().name().toLowerCase())).append("\"");
            json.append(",\"amount\":").append(ai.getItem().getAmount());
            json.append(",\"price\":").append(ai.getPrice());
            json.append(",\"currency\":\"").append(escJson(ai.getCurrency())).append("\"");
            json.append(",\"currencySymbol\":\"")
                    .append(escJson(plugin.getEconomyManager().getCurrencySymbol(ai.getCurrency()))).append("\"");
            json.append(",\"isBin\":").append(ai.isBin());
            json.append(",\"purchaseMode\":\"").append(escJson(ai.getPurchaseMode().name())).append("\"");
            json.append(",\"remaining\":").append(ai.getAvailableQuantity());
            json.append(",\"expiration\":").append(ai.getExpiration());
            json.append(",\"startTime\":").append(ai.getStartTime());
            String bidderName = ai.getHighestBidder() != null ? resolvePlayerName(ai.getHighestBidder()) : "";
            json.append(",\"highestBidder\":\"").append(escJson(bidderName)).append("\"");
            json.append("}");
        }
        json.append("]");

        // ── Buy Orders
        json.append(",\"orders\":[");
        var orders = plugin.getOrderManager().getActiveOrders();
        int oi = 0;
        for (var order : orders) {
            if (oi++ > 0)
                json.append(",");
            String buyerName = resolvePlayerName(order.getBuyerUuid());
            json.append("{\"id\":").append(order.getId());
            json.append(",\"buyer\":\"").append(escJson(buyerName)).append("\"");
            json.append(",\"buyerUuid\":\"").append(order.getBuyerUuid().toString()).append("\"");
            json.append(",\"material\":\"").append(escJson(order.getMaterial().name().toLowerCase())).append("\"");
            json.append(",\"itemName\":\"").append(escJson(order.getMaterial().name().replace("_", " "))).append("\"");
            json.append(",\"amountRequested\":").append(order.getAmountRequested());
            json.append(",\"amountFilled\":").append(order.getAmountFilled());
            json.append(",\"pricePerPiece\":").append(order.getPricePerPiece());
            json.append(",\"currency\":\"").append(escJson(order.getCurrency())).append("\"");
            json.append(",\"currencySymbol\":\"")
                    .append(escJson(plugin.getEconomyManager().getCurrencySymbol(order.getCurrency()))).append("\"");
            json.append(",\"status\":\"").append(escJson(order.getStatus())).append("\"");
            json.append("}");
        }
        json.append("]");

        // ── Stocks / Price Tracker
        json.append(",\"stocks\":[");
        List<MarketEntry> allStocks = new ArrayList<>(plugin.getMarketManager().getEntryCache().values());
        for (int i = 0; i < allStocks.size(); i++) {
            MarketEntry entry = allStocks.get(i);

            if (plugin.getMarketManager().isBlacklisted(entry.material)) {
                continue;
            }

            if (json.charAt(json.length() - 1) != '[') {
                json.append(",");
            }

            String priceKey = plugin.getMarketManager().entryKey(entry);
            String displayName = entry.customName != null ? entry.customName
                    : entry.material.name().replace("_", " ");

            BigDecimal buyPrice = plugin.getMarketManager().getBuyPrice(priceKey);
            BigDecimal sellPrice = plugin.getMarketManager().getSellPrice(priceKey);
            BigDecimal basePrice = entry.price;

            if (basePrice.compareTo(BigDecimal.ONE) == 0 && buyPrice.compareTo(BigDecimal.ONE) <= 0) {
                BigDecimal lastSold = plugin.getOrderManager().getLastSoldPrice(priceKey);
                if (lastSold != null) {
                    buyPrice = lastSold;
                    sellPrice = lastSold;
                } else if (buyPrice.compareTo(BigDecimal.ONE) == 0) {
                    buyPrice = BigDecimal.ZERO;
                    sellPrice = BigDecimal.ZERO;
                }
            }

            BigDecimal change = BigDecimal.ZERO;
            if (basePrice.compareTo(BigDecimal.ZERO) > 0 && buyPrice.compareTo(BigDecimal.ZERO) > 0 && basePrice.compareTo(BigDecimal.ONE) != 0) {
                change = buyPrice.subtract(basePrice)
                        .multiply(BigDecimal.valueOf(100))
                        .divide(basePrice, 4, RoundingMode.HALF_UP);
            }

            String currency = plugin.getMarketManager().getCurrency(priceKey);

            json.append("{\"key\":\"").append(escJson(priceKey)).append("\"");
            json.append(",\"material\":\"").append(escJson(entry.material.name().toLowerCase())).append("\"");
            json.append(",\"name\":\"").append(escJson(displayName)).append("\"");
            json.append(",\"buyPrice\":").append(buyPrice.doubleValue());
            json.append(",\"sellPrice\":").append(sellPrice.doubleValue());
            json.append(",\"change\":").append(change.doubleValue());
            json.append(",\"currency\":\"").append(escJson(currency)).append("\"");
            json.append(",\"currencySymbol\":\"")
                    .append(escJson(plugin.getEconomyManager().getCurrencySymbol(currency))).append("\"");
            json.append("}");
        }
        json.append("]");

        // ── Custom Items (scanner)
        CustomItemsPayload customItems = customItemsPayload();
        json.append(",\"hasCustomItems\":").append(customItems.hasItems());
        if (customItems.hasItems()) {
            json.append(",\"customItems\":[").append(customItems.json()).append("]");
        }

        // ── Price History
        json.append(",\"priceHistory\":");
        json.append(loadPriceHistoryJson());

        json.append("}");

        postJson("/api/sync", json.toString());
    }

    /**
     * The custom items the dashboard shop may show (H7).
     *
     * <p>A disabled item is not for sale, so it does not belong in the shop
     * window. The cloud dashboard is where the shop window is built, so this is
     * where the filter has to be: the local snapshot built a second document
     * that no route ever served.
     *
     * <p>The flag says whether anything is left to show, so a registry that
     * holds nothing but disabled items does not claim to have custom items.
     */
    private CustomItemsPayload customItemsPayload() {
        CustomItemRegistry registry = plugin.getCustomItemRegistry();
        if (registry == null) {
            return new CustomItemsPayload(false, "");
        }
        StringBuilder json = new StringBuilder();
        int count = 0;
        for (CustomMarketItem cmi : registry.getAllItems()) {
            if (!cmi.isEnabled()) {
                continue;
            }
            if (count++ > 0) {
                json.append(",");
            }
            String cName = cmi.getDisplayName() != null ? cmi.getDisplayName() : cmi.getCanonicalId();
            String material = cmi.getItemStack().getType().name().toLowerCase();
            BigDecimal buy = cmi.getBuyPrice();
            BigDecimal sell = cmi.getSellPrice();
            String currency = plugin.getEconomyManager().getDefaultCurrency();
            String symbol = plugin.getEconomyManager().getCurrencySymbol(currency);
            json.append("{\"id\":\"").append(escJson(cmi.getCanonicalId())).append("\"");
            json.append(",\"name\":\"").append(escJson(cName)).append("\"");
            json.append(",\"material\":\"").append(escJson(material)).append("\"");
            json.append(",\"buyPrice\":").append(buy.doubleValue());
            json.append(",\"sellPrice\":").append(sell.doubleValue());
            json.append(",\"currency\":\"").append(escJson(currency)).append("\"");
            json.append(",\"currencySymbol\":\"").append(escJson(symbol)).append("\"");
            json.append("}");
        }
        return new CustomItemsPayload(count > 0, json.toString());
    }

    /** Whether the shop has any custom item to show, and the JSON for them. */
    private record CustomItemsPayload(boolean hasItems, String json) {
    }

    private String resolvePlayerName(java.util.UUID uuid) {
        org.bukkit.entity.Player online = Bukkit.getPlayer(uuid);
        if (online != null)
            return online.getName();
        org.bukkit.OfflinePlayer off = Bukkit.getOfflinePlayer(uuid);
        return off.getName() != null ? off.getName() : uuid.toString().substring(0, 8);
    }

    // ── Price History ────────────────────────────────────────────────

    private void recordPriceSnapshot() {
        long now = System.currentTimeMillis();
        List<MarketEntry> allItems = MarketItems.getItems(Category.ALL_ITEMS).stream()
                .filter(e -> !plugin.getMarketManager().isBlacklisted(e.material))
                .toList();

        try (var conn = plugin.getDatabaseManager().getConnection();
             var ps = conn.prepareStatement(
                     "INSERT INTO price_history (item_key, buy_price, sell_price, timestamp) VALUES (?, ?, ?, ?)")) {
            for (MarketEntry entry : allItems) {
                String priceKey = plugin.getMarketManager().entryKey(entry);
                BigDecimal buyPrice = plugin.getMarketManager().getBuyPrice(priceKey);
                BigDecimal sellPrice = plugin.getMarketManager().getSellPrice(priceKey);

                if (entry.price.compareTo(BigDecimal.ONE) == 0 && buyPrice.compareTo(BigDecimal.ONE) == 0)
                    continue;

                ps.setString(1, priceKey);
                ps.setBigDecimal(2, buyPrice);
                ps.setBigDecimal(3, sellPrice);
                ps.setLong(4, now);
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (Exception e) {
            plugin.getComponentLogger().warn("Price history record failed: " + e.getMessage());
        }

        try (var conn = plugin.getDatabaseManager().getConnection();
             var ps = conn.prepareStatement("DELETE FROM price_history WHERE timestamp < ?")) {
            ps.setLong(1, now - 7L * 24 * 60 * 60 * 1000);
            ps.executeUpdate();
        } catch (Exception e) {
            plugin.getComponentLogger().warn("Failed to prune old price history: " + e.getMessage());
        }
    }

    private String loadPriceHistoryJson() {
        StringBuilder sb = new StringBuilder("{");
        long cutoff = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000;
        try (var conn = plugin.getDatabaseManager().getConnection();
             var ps = conn.prepareStatement(
                     "SELECT item_key, buy_price, sell_price, timestamp FROM price_history " +
                             "WHERE timestamp > ? ORDER BY timestamp ASC")) {
            ps.setLong(1, cutoff);
            var rs = ps.executeQuery();

            Map<String, List<String>> grouped = new LinkedHashMap<>();
            while (rs.next()) {
                String key = rs.getString("item_key");
                double bp = rs.getDouble("buy_price");
                double sp = rs.getDouble("sell_price");
                long ts = rs.getLong("timestamp");
                StringBuilder entry = new StringBuilder();
                entry.append("{\"t\":").append(ts)
                        .append(",\"b\":").append(bp)
                        .append(",\"s\":").append(sp)
                        .append("}");
                grouped.computeIfAbsent(key, k -> new ArrayList<>())
                        .add(entry.toString());
            }

            int idx = 0;
            for (var e : grouped.entrySet()) {
                if (idx++ > 0)
                    sb.append(",");
                sb.append("\"").append(escJson(e.getKey())).append("\":[");
                sb.append(String.join(",", e.getValue()));
                sb.append("]");
            }
        } catch (Exception e) {
            plugin.getComponentLogger().warn("Price history load failed: " + e.getMessage());
        }
        sb.append("}");
        return sb.toString();
    }

    // ── Purchase Polling ─────────────────────────────────────────────

    private List<Map<String, Object>> fetchPendingPurchases() throws Exception {
        // A GET against the read-only pending-purchases route. This used to POST a
        // stub body {"serverId":...} to /api/sync, but that route publishes the
        // snapshot, so every poll overwrote the server's real market data with an
        // empty object and the dashboard showed no items. The dashboard never sent
        // a pendingPurchases field back on that route either, so the poll found
        // nothing and only did damage.
        String url = baseUrl + "/api/" + java.net.URLEncoder.encode(serverId, java.nio.charset.StandardCharsets.UTF_8)
                + "/pending-purchases";
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .header("X-Api-Key", apiKey)
                .GET()
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() != 200)
            return Collections.emptyList();

        String body = resp.body();
        if (body.contains("\"pendingPurchases\":[")) {
            return parsePendingPurchases(body);
        }
        return Collections.emptyList();
    }

    /**
     * H9: the database claim is the dedup, and it is taken before any money
     * moves. The ten-minute in-memory map this replaced forgot everything on
     * restart, so a purchase the dashboard re-sent after a restart charged
     * twice.
     */
    private void executePurchases(List<Map<String, Object>> pending) {
        for (Map<String, Object> purchase : pending) {
            String purchaseId = asString(purchase.get("id"));
            // A purchase with no ID cannot be deduped, so it cannot be executed.
            if (purchaseId == null || purchaseId.isBlank()) {
                plugin.getComponentLogger().warn("Ignored a dashboard purchase with no id.");
                continue;
            }
            if (!purchaseStore.claim(purchaseId)) {
                // A replay, or a row claimed before a restart. Both mean this
                // server has already dealt with this purchase.
                continue;
            }

            // Every exit path below confirms the purchase, so the dashboard is
            // never left waiting on a claim this server took.
            try {
                UUID uuid = parseUuid(asString(purchase.get("playerUuid")));
                Player player = uuid == null ? null : Bukkit.getPlayer(uuid);
                if (player == null || !player.isOnline()) {
                    confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Player offline");
                    continue;
                }

                String type = purchase.get("type") instanceof String s ? s : "buy";

                if ("bin".equals(type)) {
                    executeAuctionWebBinPurchase(player, purchase, purchaseId);
                } else if ("bid".equals(type)) {
                    executeAuctionWebBid(player, purchase, purchaseId);
                } else if ("fill_order".equals(type)) {
                    executeOrderWebFill(player, purchase, purchaseId);
                } else {
                    executeMarketWebBuy(player, purchase, purchaseId);
                }
            } catch (RuntimeException e) {
                // One malformed entry must not drop the rest of the batch.
                plugin.getComponentLogger().warn("Web purchase " + purchaseId
                        + " failed: " + e.getMessage());
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Purchase failed");
            }
        }
    }

    private static String asString(Object value) {
        return value instanceof String s ? s : null;
    }

    private static UUID parseUuid(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /**
     * Handle BIN auction purchases from the web dashboard.
     * Reads the "quantity" field for UNIT mode, or buys full stack for STACK mode.
     */
    private void executeAuctionWebBinPurchase(Player player, Map<String, Object> purchase, String purchaseId) {
        int auctionId = parseFieldInt(purchase, "auctionId", 0);

        com.aureleconomy.auction.AuctionItem auction = plugin.getAuctionManager().getAuctionById(auctionId);
        if (auction == null || auction.isEnded()) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Auction ended or invalid");
            return;
        }

        if (!auction.isBin()) {
            executeAuctionWebBid(player, purchase, purchaseId);
            return;
        }

        if (auction.getSeller().equals(player.getUniqueId())) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "You cannot buy your own auction");
            return;
        }

        if (auction.getPurchaseMode() == com.aureleconomy.auction.AuctionItem.PurchaseMode.UNIT) {
            // UNIT mode: buy specific quantity
            int quantity = parseFieldInt(purchase, "quantity", 1);
            quantity = Math.max(1, Math.min(quantity, auction.getAvailableQuantity()));

            BigDecimal unitPrice = auction.getPricePerUnit();
            BigDecimal totalCost = MoneyFormat.normalize(
                    unitPrice.multiply(BigDecimal.valueOf(quantity)));
            String currency = auction.getCurrency();

            if (!plugin.getEconomyManager().has(player, totalCost, currency)) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough funds");
                return;
            }

            int purchased = plugin.getAuctionManager().purchaseUnits(auction, player, quantity);
            if (purchased <= 0) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Purchase failed");
                return;
            }

            BigDecimal newBalance = plugin.getEconomyManager().getBalance(player, currency);
            String formatted = plugin.getEconomyManager().getFormattedWithSymbol(totalCost, currency);
            confirmPurchase(purchaseId, true, newBalance, formatted);
        } else {
            // STACK mode: buy entire stack
            BigDecimal totalCost = auction.getPrice();
            String currency = auction.getCurrency();

            if (!plugin.getEconomyManager().has(player, totalCost, currency)) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough funds");
                return;
            }

            if (!com.aureleconomy.utils.InventoryUtils.hasSpace(player.getInventory(), auction.getItem(),
                    auction.getItem().getAmount())) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Inventory full");
                return;
            }

            if (!plugin.getAuctionManager().claimAuctionAtomic(auction.getId())) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Auction already sold");
                return;
            }

            // The separate withdraw that used to sit here is gone: bid() charges
            // the buyer itself now (C1), and charging here as well would take the
            // same purchase out of the balance twice.
            AuctionManager.BidResult bidResult = plugin
                    .getAuctionManager().bid(auction, player.getUniqueId(), totalCost);
            if (bidResult != AuctionManager.BidResult.SUCCESS) {
                confirmPurchase(purchaseId, false, BigDecimal.ZERO, bidResult.playerMessage());
                return;
            }
            plugin.getAuctionManager().endAuction(auction);
            player.getInventory().addItem(auction.getItem().clone());
            plugin.getAuctionManager().markCollectedAtomic(auction.getId());

            player.sendMessage(MM.deserialize("<green><bold>✔</bold> Web purchase: <white>"
                    + auction.getItem().getAmount() + "x " + auction.getItem().getType().name().replace("_", " ")
                    + "</white> from Auction House</green>"));

            BigDecimal newBalance = plugin.getEconomyManager().getBalance(player, currency);
            String formatted = plugin.getEconomyManager().getFormattedWithSymbol(totalCost, currency);
            confirmPurchase(purchaseId, true, newBalance, formatted);
        }
    }

    /**
     * Handle auction BIDS (non-BIN) from the web dashboard.
     */
    private void executeAuctionWebBid(Player player, Map<String, Object> purchase, String purchaseId) {
        int auctionId = parseFieldInt(purchase, "auctionId", 0);
        BigDecimal amount = parseFieldBigDecimal(purchase, "amount", BigDecimal.ZERO);

        com.aureleconomy.auction.AuctionItem auction = plugin.getAuctionManager().getAuctionById(auctionId);
        if (auction == null || auction.isEnded()) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Auction ended or invalid");
            return;
        }

        if (auction.getSeller().equals(player.getUniqueId())) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "You cannot bid on your own auction");
            return;
        }

        if (auction.isBin()) {
            executeAuctionWebBinPurchase(player, purchase, purchaseId);
            return;
        }

        if (!plugin.getEconomyManager().has(player, amount, auction.getCurrency())) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough funds");
            return;
        }

        if (amount.compareTo(auction.getPrice()) <= 0) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Bid must be higher than current price");
            return;
        }
        AuctionManager.BidResult bidResult = plugin.getAuctionManager().bid(auction, player.getUniqueId(), amount);
        if (bidResult != AuctionManager.BidResult.SUCCESS) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, bidResult.playerMessage());
            return;
        }
        player.sendMessage(MM.deserialize("<green><bold>✔</bold> Web bid placed: <gold>"
                + plugin.getEconomyManager().getFormattedWithSymbol(amount, auction.getCurrency()) + "</gold> on <white>"
                + auction.getItem().getType().name().replace("_", " ") + "</white></green>"));

        BigDecimal newBalance = plugin.getEconomyManager().getBalance(player, auction.getCurrency());
        String formatted = plugin.getEconomyManager().getFormattedWithSymbol(amount, auction.getCurrency());
        confirmPurchase(purchaseId, true, newBalance, formatted);
    }

    /** Parse an int field from the purchase map, with fallback. */
    private int parseFieldInt(Map<String, Object> map, String key, int defaultVal) {
        Object val = map.get(key);
        if (val instanceof Number) return ((Number) val).intValue();
        if (val instanceof String) {
            try { return Integer.parseInt((String) val); } catch (Exception ignored) {}
        }
        return defaultVal;
    }

    /** Parse a BigDecimal field from the purchase map, with fallback. */
    private BigDecimal parseFieldBigDecimal(Map<String, Object> map, String key, BigDecimal defaultVal) {
        Object val = map.get(key);
        if (val instanceof Number) return BigDecimal.valueOf(((Number) val).doubleValue());
        if (val instanceof String) {
            try { return new BigDecimal((String) val); } catch (Exception ignored) {}
        }
        return defaultVal;
    }

    private void executeMarketWebBuy(Player player, Map<String, Object> purchase, String purchaseId) {
        String itemKey = asString(purchase.get("item"));
        // H9: the cloud path never passes through the dashboard's HTTP handler,
        // so the guards the local web path relies on have to be repeated here.
        if (itemKey == null || itemKey.isBlank()) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Item not specified");
            return;
        }
        int amount = parseFieldInt(purchase, "amount", 1);
        if (amount < 1 || amount > 64) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Invalid amount");
            return;
        }

        BigDecimal buyPrice;
        String currency;
        Material material;

        // Resolve the item from the key the dashboard sent. Every market item, plain or
            // named, is cached under the same key its price is stored under, so a key
            // that misses the cache has no price either. An unknown key is refused
            // rather than turned into some other item, which is how a player ends up
            // with the wrong thing in their inventory.
            //
            // A named item, which is every spawner and every enchanted book, shares one
            // material across all of them, so the material has to come from the entry.
            MarketEntry entry = com.aureleconomy.market.MarketItemFactory.entryForKey(plugin, itemKey);
            if (entry == null) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Item not for sale");
            return;
            }
            material = entry.material;
            // A disabled or blacklisted item is not for sale, whatever the
            // cached price says. Same check as the local web path (H7).
            if (plugin.getMarketManager().isBlacklisted(material)) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Item not for sale");
            return;
            }
            buyPrice = plugin.getMarketManager().getBuyPrice(itemKey);
            currency = plugin.getMarketManager().getCurrency(itemKey);

        if (buyPrice == null || buyPrice.compareTo(BigDecimal.ZERO) <= 0) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Item not for sale");
            return;
        }

        BigDecimal totalCost = buyPrice.multiply(BigDecimal.valueOf(amount));

        if (!plugin.getEconomyManager().has(player, totalCost, currency)) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough funds");
            return;
        }

        ItemStack toGive = com.aureleconomy.market.MarketItemFactory
            .build(plugin, entry, amount);
            if (toGive == null) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Item not available");
            return;
            }
        if (!com.aureleconomy.utils.InventoryUtils.hasSpace(player.getInventory(), toGive, amount)) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Inventory full");
            return;
        }

        // The charge decides whether the sale happened, same as the local web path.
        // Delivering first and charging second is how a player walks away with a
        // free item whenever the debit is refused.
        if (!plugin.getEconomyManager().withdraw(player, totalCost, currency)) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough funds");
            return;
        }
        player.getInventory().addItem(toGive);
        plugin.getMarketManager().onTransaction(itemKey, true, amount);

        BigDecimal newBalance = plugin.getEconomyManager().getBalance(player, currency);
        String formatted = plugin.getEconomyManager().getFormattedWithSymbol(totalCost, currency);

        player.sendMessage(MM.deserialize(
                "<green><bold>✔</bold> Web purchase: <white>" + amount + "x "
                        + material.name().replace("_", " ") + "</white> for <gold>"
                        + formatted + "</gold></green>"));

        confirmPurchase(purchaseId, true, newBalance, formatted);
    }

    private void executeOrderWebFill(Player seller, Map<String, Object> purchase, String purchaseId) {
        int orderId = parseFieldInt(purchase, "orderId", 0);

        int amount = parseFieldInt(purchase, "amount", 0);

        if (amount <= 0) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Amount must be positive");
            return;
        }

        com.aureleconomy.orders.BuyOrder order = null;
        for (com.aureleconomy.orders.BuyOrder o : plugin.getOrderManager().getActiveOrders()) {
            if (o.getId() == orderId) {
                order = o;
                break;
            }
        }

        if (order == null || order.getAmountRemaining() <= 0) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Order is fully filled or invalid");
            return;
        }

        if (order.getBuyerUuid().equals(seller.getUniqueId())) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "You cannot fill your own order");
            return;
        }

        int playerHas = 0;
        for (ItemStack item : seller.getInventory().getContents()) {
            if (item != null && item.getType() == order.getMaterial()) {
                playerHas += item.getAmount();
            }
        }

        if (playerHas < amount) {
            confirmPurchase(purchaseId, false, BigDecimal.ZERO, "Not enough items in inventory");
            return;
        }

        plugin.getOrderManager().fillOrder(seller, orderId, amount);

        BigDecimal newBalance = plugin.getEconomyManager().getBalance(seller, order.getCurrency());
        BigDecimal totalPayout = order.getPricePerPiece().multiply(BigDecimal.valueOf(amount));
        String formatted = plugin.getEconomyManager().getFormattedWithSymbol(totalPayout, order.getCurrency());
        confirmPurchase(purchaseId, true, newBalance, formatted);
    }

    /**
     * Records the outcome, then tells the dashboard. Only the first outcome
     * for a purchase is sent: a later failure path after a successful sale
     * would otherwise report a second, contradictory result.
     */
    void confirmPurchase(String purchaseId, boolean success, BigDecimal newBalance, String spent) {
        if (!purchaseStore.markReady(purchaseId, success, newBalance, spent)) {
            return;
        }
        CompletableFuture.runAsync(() -> deliverConfirmation(purchaseId, success, newBalance, spent));
    }

    /**
     * Sends one confirmation. A failure leaves the row READY, so the next
     * {@link #start()} retries it instead of losing the answer.
     */
    void deliverConfirmation(String purchaseId, boolean success, BigDecimal newBalance, String spent) {
        try {
            StringBuilder json = new StringBuilder();
            json.append("{\"purchaseId\":\"").append(escJson(purchaseId)).append("\"")
                    .append(",\"serverId\":\"").append(escJson(serverId)).append("\"")
                    .append(",\"success\":").append(success)
                    .append(",\"newBalance\":").append(newBalance != null ? newBalance.doubleValue() : 0)
                    .append(",\"spent\":\"").append(escJson(spent)).append("\"}");
            postJson("/api/confirm-purchase", json.toString());
            purchaseStore.markConfirmed(purchaseId);
        } catch (Exception e) {
            plugin.getComponentLogger().warn("Failed to confirm purchase " + purchaseId
                    + ": " + e.getMessage());
        }
    }

    // ── HTTP Helpers ─────────────────────────────────────────────────

    private String postJson(String endpoint, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + endpoint))
                .header("Content-Type", "application/json")
                .header("X-Api-Key", apiKey)
                .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                .timeout(Duration.ofSeconds(60))
                .build();

        HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            String body = resp.body();
            if (resp.statusCode() == 503 && body.contains("\"queued\":true")) {
                int posIndex = body.indexOf("\"position\":");
                String pos = "?";
                if (posIndex != -1) {
                    int start = posIndex + 11;
                    int end = body.indexOf("}", start);
                    if (end != -1)
                        pos = body.substring(start, end).trim();
                }
                throw new RuntimeException("Dashboard Waitlist active. Waiting in queue (Position: " + pos + ").");
            }

            if (resp.statusCode() == 403 && body.contains("Invalid server ID or API key")) {
                this.registered = false;
            }

            String snippet = body.length() > 200 ? body.substring(0, 200) + "..." : body;
            throw new RuntimeException("HTTP " + resp.statusCode() + " (" + endpoint + "): " + snippet);
        }
        return resp.body();
    }

    /**
     * Escape JSON string values. Covers all required control characters.
     */
    private static String escJson(String s) {
        if (s == null)
            return "";
        return s.replace("\\", "\\\\")
                .replace("\"", "\\\"")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
                .replace("\b", "\\b")
                .replace("\f", "\\f");
    }

    private List<Map<String, Object>> parsePendingPurchases(String jsonBody) {
        List<Map<String, Object>> result = new ArrayList<>();

        int idx = jsonBody.indexOf("\"pendingPurchases\"");
        if (idx < 0) return result;

        int arrStart = jsonBody.indexOf('[', idx);
        int arrEnd = jsonBody.indexOf(']', arrStart);
        if (arrStart < 0 || arrEnd < 0) return result;

        String arrStr = jsonBody.substring(arrStart + 1, arrEnd).trim();
        if (arrStr.isEmpty()) return result;

        String[] objects = arrStr.split("\\}\\s*,\\s*\\{");
        for (String obj : objects) {
            obj = obj.replace("{", "").replace("}", "").trim();
            Map<String, Object> map = new HashMap<>();

            String[] pairs = obj.split(",");
            for (String pair : pairs) {
                String[] kv = pair.split(":", 2);
                if (kv.length == 2) {
                    String key = kv[0].trim().replace("\"", "");
                    String value = kv[1].trim().replace("\"", "");

                    try {
                        if (value.contains(".")) map.put(key, Double.parseDouble(value));
                        else map.put(key, Integer.parseInt(value));
                    } catch (NumberFormatException e) {
                        map.put(key, value);
                    }
                }
            }
            if (map.containsKey("id") && map.containsKey("playerUuid")) {
                result.add(map);
            }
        }
        return result;
    }
}
