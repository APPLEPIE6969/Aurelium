package com.aureleconomy.webstore;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * The durable queue keeps the idempotency key (F7).
 *
 * <p>The queue file survives a restart, so the key has to survive it too: a
 * browser that retries after the server came back has to find the purchase it
 * already made.
 */
class SqlitePurchaseIdempotencyTest {

    private static final UUID PLAYER = UUID.randomUUID();

    @TempDir
    Path tempDir;

    private SqlitePurchaseQueue queue;

    @BeforeEach
    void setUp() {
        com.aureleconomy.AurelEconomy plugin = mock(com.aureleconomy.AurelEconomy.class);
        File dataFolder = tempDir.resolve("data").toFile();
        dataFolder.mkdirs();
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(
                mock(net.kyori.adventure.text.logger.slf4j.ComponentLogger.class));

        queue = new SqlitePurchaseQueue(plugin, "web-queue.db");
        queue.open();
    }

    @AfterEach
    void tearDown() {
        queue.close();
    }

    @Test
    @DisplayName("the same key gives the same purchase")
    void theSameKeyGivesTheSamePurchase() {
        UUID key = UUID.randomUUID();

        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);
        String second = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);

        assertEquals(first, second, "the same key must not make a second purchase");
        assertEquals(1, queue.claimPending(PLAYER).size(),
                "the key made two purchases, so the player could be charged twice");
    }

    @Test
    @DisplayName("the key is stored with the purchase")
    void theKeyIsStoredWithThePurchase() {
        UUID key = UUID.randomUUID();
        String id = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);

        PurchaseQueue.Purchase purchase = queue.find(id);

        assertEquals(key, purchase.idempotencyKey(), "the key was not stored with the purchase");
    }

    @Test
    @DisplayName("a different key makes a different purchase")
    void aDifferentKeyMakesANewPurchase() {
        String first = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1,
                UUID.randomUUID());
        String second = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1,
                UUID.randomUUID());

        assertNotEquals(first, second, "two different keys must be two purchases");
    }

    @Test
    @DisplayName("a queue file from before the key existed still works")
    void anOldQueueFileStillWorks() throws Exception {
        queue.close();

        // The table as it looked before F7: no key column.
        File file = new File(tempDir.resolve("data").toFile(), "web-queue.db");
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection(
                "jdbc:sqlite:" + file.getAbsolutePath());
                java.sql.Statement st = conn.createStatement()) {
            st.execute("DROP TABLE IF EXISTS web_purchases");
            st.execute("CREATE TABLE web_purchases ("
                    + "id TEXT PRIMARY KEY, type TEXT NOT NULL, player_uuid TEXT NOT NULL,"
                    + " item_key TEXT, auction_id INTEGER DEFAULT 0, order_id INTEGER DEFAULT 0,"
                    + " amount INTEGER NOT NULL, status TEXT NOT NULL, result TEXT,"
                    + " created_at INTEGER NOT NULL)");
        }

        queue = new SqlitePurchaseQueue(plugin(), "web-queue.db");
        queue.open();

        UUID key = UUID.randomUUID();
        String id = queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key);

        assertEquals(key, queue.find(id).idempotencyKey(),
                "the column was not added to the old queue file");
        assertEquals(id, queue.enqueue(PurchaseQueue.Type.BUY, PLAYER, "DIAMOND", 0, 0, 1, key),
                "the old queue file does not deduplicate");
    }

    private com.aureleconomy.AurelEconomy plugin() {
        com.aureleconomy.AurelEconomy plugin = mock(com.aureleconomy.AurelEconomy.class);
        File dataFolder = tempDir.resolve("data").toFile();
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(
                mock(net.kyori.adventure.text.logger.slf4j.ComponentLogger.class));
        return plugin;
    }
}
