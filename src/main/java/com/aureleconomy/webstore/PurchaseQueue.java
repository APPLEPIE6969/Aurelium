package com.aureleconomy.webstore;

import java.util.List;
import java.util.UUID;

/**
 * Durable queue of browser-submitted actions waiting to run in-game.
 *
 * <p>The dashboard POSTs a purchase and immediately starts polling its status,
 * exactly as it does against the standalone backend, so the request thread only
 * ever enqueues. Execution happens on the main thread via
 * {@code WebPurchaseExecutor}, which is what keeps Bukkit API calls off an HTTP
 * worker.
 *
 * <p>This is the only part of the dashboard that is worth persisting. A purchase
 * is marked completed only after the player has been charged and given the
 * item, so a lost pending entry is a failed click rather than lost money — but
 * the player still deserves not to have their click evaporate, which is what
 * {@link SqlitePurchaseQueue} is for.
 */
public interface PurchaseQueue {

    enum Type {
        /** Buy {@code amount} of {@code itemKey} from the server market. */
        BUY,
        /**
         * Sell {@code amount} of {@code itemKey} into the server market. The
         * mirror image of {@link #BUY}: items leave the player, balance arrives.
         */
        SELL,
        /** Place a bid on {@code auctionId}. */
        BID,
        /** Fulfill buy order {@code orderId} with {@code amount} items. */
        FILL_ORDER
    }

    /** One queued action. */
    final class Purchase {
        private final String id;
        private final Type type;
        private final UUID player;
        private final String itemKey;
        private final int auctionId;
        private final int orderId;
        private final int amount;
        private final long createdAt;
        private final UUID idempotencyKey;
        private volatile String status;
        private volatile String resultJson;

        Purchase(String id, Type type, UUID player, String itemKey, int auctionId,
                 int orderId, int amount, long createdAt, String status, String resultJson) {
            this(id, type, player, itemKey, auctionId, orderId, amount, createdAt, status,
                    resultJson, null);
        }

        Purchase(String id, Type type, UUID player, String itemKey, int auctionId,
                 int orderId, int amount, long createdAt, String status, String resultJson,
                 UUID idempotencyKey) {
            this.id = id;
            this.type = type;
            this.player = player;
            this.itemKey = itemKey;
            this.auctionId = auctionId;
            this.orderId = orderId;
            this.amount = amount;
            this.createdAt = createdAt;
            this.status = status;
            this.resultJson = resultJson;
            this.idempotencyKey = idempotencyKey;
        }

        /**
         * The key the browser sent, or null when it sent none (F7).
         *
         * <p>A retry of the same click carries the same key, and the queue hands
         * back the purchase that already used it instead of making a second one.
         */
        public UUID idempotencyKey() {
            return idempotencyKey;
        }

        public String id() {
            return id;
        }

        public Type type() {
            return type;
        }

        public UUID player() {
            return player;
        }

        public String itemKey() {
            return itemKey;
        }

        public int auctionId() {
            return auctionId;
        }

        public int orderId() {
            return orderId;
        }

        public int amount() {
            return amount;
        }

        public long createdAt() {
            return createdAt;
        }

        public String status() {
            return status;
        }

        void status(String status) {
            this.status = status;
        }

        public String resultJson() {
            return resultJson;
        }

        void resultJson(String resultJson) {
            this.resultJson = resultJson;
        }
    }

    String PENDING = "pending";
    String PROCESSING = "processing";
    String COMPLETED = "completed";
    String FAILED = "failed";

    /** Result written when an entry is cancelled because it waited too long. */
    String EXPIRED_RESULT = "{\"error\":\"This purchase expired before it could run.\"}";

    /** Queue an action and return the id the browser polls with. */
    String enqueue(Type type, UUID player, String itemKey, int auctionId, int orderId, int amount);

    /**
     * Queue an action with an idempotency key (F7).
     *
     * <p>When this player already used the key, the purchase that used it is
     * returned instead of a new one. A browser that retries the same click, or
     * posts it twice, therefore cannot be charged twice.
     */
    String enqueue(Type type, UUID player, String itemKey, int auctionId, int orderId, int amount,
                   UUID idempotencyKey);

    /**
     * Atomically claim every pending action for one player, moving them to
     * {@code processing} so a second claim cannot pick them up.
     */
    List<Purchase> claimPending(UUID player);

    Purchase find(String purchaseId);

    /**
     * Settle a claimed purchase. Returns {@code true} only when this call made
     * the transition; a second completion of the same purchase, or one arriving
     * after the TTL cancelled it, changes nothing and returns {@code false}.
     */
    boolean complete(String purchaseId, boolean success, String resultJson);

    /**
     * Cancel pending and processing entries older than the configured TTL, and
     * return how many were cancelled. Called every drain tick, so a purchase for
     * a player who never comes back cannot sit in the queue and run days later
     * at a different price.
     */
    int expireStale();

    /** Drop settled entries older than {@code maxAgeMs}. */
    void prune(long maxAgeMs);

    void close();
}
