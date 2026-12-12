package com.aureleconomy.webstore;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * A retried purchase is one purchase (F7).
 *
 * <p>A browser that posts the same click twice, or retries because the answer
 * never arrived, must not be charged twice. The browser may send a key with the
 * click, and the queue hands back the purchase that already used the key.
 */
class PurchaseIdempotencyTest {

    private static final UUID PLAYER = UUID.randomUUID();

    @Test
    @DisplayName("the in-memory queue hands back the purchase a key already used")
    void theInMemoryQueueDeduplicates() {
        InMemoryPurchaseQueue queue = new InMemoryPurchaseQueue();
        UUID key = UUID.randomUUID();

        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);
        String second = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);

        assertEquals(first, second, "the same key must not make a second purchase");
        assertEquals(1, queue.claimPending(PLAYER).size(),
                "the key made two purchases, so the player could be charged twice");
    }

    @Test
    @DisplayName("a different key makes a different purchase")
    void aDifferentKeyMakesANewPurchase() {
        InMemoryPurchaseQueue queue = new InMemoryPurchaseQueue();

        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1,
                UUID.randomUUID());
        String second = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1,
                UUID.randomUUID());

        assertNotEquals(first, second, "two different keys must be two purchases");
    }

    @Test
    @DisplayName("another player's key is not the same purchase")
    void theKeyIsPerPlayer() {
        InMemoryPurchaseQueue queue = new InMemoryPurchaseQueue();
        UUID key = UUID.randomUUID();

        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);
        String second = queue.enqueue(PurchaseQueue.Type.BUY, UUID.randomUUID(), "DIAMOND", 0, 0, 1, key);

        assertNotEquals(first, second, "one player's key must not swallow another player's purchase");
    }

    @Test
    @DisplayName("a purchase without a key is still queued")
    void aPurchaseWithoutAKeyIsQueued() {
        InMemoryPurchaseQueue queue = new InMemoryPurchaseQueue();

        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1);
        String second = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1);

        assertNotEquals(first, second, "without a key every click is its own purchase");
        PurchaseQueue.Purchase purchase = queue.find(first);
        assertNotNull(purchase);
        assertEquals(null, purchase.idempotencyKey(), "there was no key to store");
    }
}
