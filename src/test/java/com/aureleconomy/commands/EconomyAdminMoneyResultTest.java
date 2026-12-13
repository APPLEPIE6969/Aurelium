package com.aureleconomy.commands;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;

import java.io.File;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.MockedStatic;

import com.aureleconomy.AurelEconomy;
import com.aureleconomy.database.DatabaseManager;
import com.aureleconomy.economy.EconomyManager;
import com.aureleconomy.economy.LedgerReason;
import com.aureleconomy.economy.MoneyInvariants;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.logger.slf4j.ComponentLogger;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;

/**
 * M21's required test: {@code /eco give} and {@code /eco take} report a
 * refused write as a failure.
 *
 * <p>Both commands ignored the result of the write and then told the admin it
 * had happened. No money was created or destroyed here, so this is a lie
 * rather than a hole, but it is the lie an admin believes when they take money
 * from a cheater and it stays with the cheater.
 *
 * <p>The tests drive the real command against a real SQLite database and
 * refuse the write, which is the state the old code could not report.
 */
class EconomyAdminMoneyResultTest {

    private static final String CURRENCY = "Aurels";
    private static final BigDecimal START = new BigDecimal("250.00");

    @TempDir
    Path tempDir;

    private AurelEconomy plugin;
    private DatabaseManager manager;
    private EconomyManager economy;
    private EconomyCommand command;
    private Connection observer;
    private MockedStatic<Bukkit> bukkit;
    private final Map<String, OfflinePlayer> offlinePlayers = new ConcurrentHashMap<>();
    private final List<Component> messages = new ArrayList<>();

    private UUID targetId;
    private CommandSender sender;

    @BeforeEach
    void openBank() throws Exception {
        File dataFolder = tempDir.resolve("data").toFile();
        assertTrue(dataFolder.mkdirs());

        YamlConfiguration config = new YamlConfiguration();
        config.set("database.type", "sqlite");
        config.set("database.file", "database.db");
        config.set("economy.default-currency", CURRENCY);
        config.set("economy.currencies." + CURRENCY + ".symbol", "A");
        config.set("economy.starting-balance", 0.0d);

        plugin = mock(AurelEconomy.class);
        when(plugin.getConfig()).thenReturn(config);
        when(plugin.getDataFolder()).thenReturn(dataFolder);
        when(plugin.getComponentLogger()).thenReturn(mock(ComponentLogger.class));
        when(plugin.isEnabled()).thenReturn(true);

        // F8: the texts come from messages.yml now, not from the config.
        com.aureleconomy.utils.Messages texts = new com.aureleconomy.utils.Messages(plugin);
        texts.load();
        when(plugin.getMessages()).thenReturn(texts);

        manager = new DatabaseManager(plugin);
        assertTrue(manager.initialize(), "initialize() must succeed on an empty data folder");
        when(plugin.getDatabaseManager()).thenReturn(manager);

        economy = spy(new EconomyManager(plugin));
        when(plugin.getEconomyManager()).thenReturn(economy);

        bukkit = mockStatic(Bukkit.class);
        stubBukkit();

        observer = DriverManager.getConnection(
                "jdbc:sqlite:" + new File(dataFolder, "database.db").getAbsolutePath());

        targetId = new UUID(0xb1dde2L, 0x71L);
        seedBalance(targetId, START);
        offlinePlayer("target", targetId);

        sender = mock(CommandSender.class);
        when(sender.hasPermission(anyString())).thenReturn(true);
        doAnswer(call -> {
            messages.add(call.getArgument(0));
            return null;
        }).when(sender).sendMessage(any(Component.class));

        command = new EconomyCommand(plugin);
    }

    @AfterEach
    void closeBank() throws SQLException {
        if (bukkit != null) {
            bukkit.close();
        }
        if (observer != null) {
            observer.close();
        }
        if (manager != null) {
            manager.close();
        }
    }

    // -------------------- the required cases --------------------

    @Test
    @DisplayName("A give the database refused is reported as a failure")
    void refusedGiveIsReported() throws Exception {
        refuseCredits();
        BigDecimal before = MoneyInvariants.totalMoney(observer);

        run("give", "target", "100.00");

        assertAmount("the target's balance", START, balanceOf(targetId));
        MoneyInvariants.assertMoneyUnchanged(observer, "a give the database refused", before);
        assertTrue(told().contains("Could not give"),
                "the admin was told the money was given: " + told());
        assertTrue(!told().contains("Gave "),
                "the admin was told the money was given: " + told());
    }

    @Test
    @DisplayName("A take the database refused is reported as a failure")
    void refusedTakeIsReported() throws Exception {
        refuseDebits();
        BigDecimal before = MoneyInvariants.totalMoney(observer);

        run("take", "target", "100.00");

        assertAmount("the target's balance", START, balanceOf(targetId));
        MoneyInvariants.assertMoneyUnchanged(observer, "a take the database refused", before);
        assertTrue(told().contains("Could not take"),
                "the admin was told the money was taken: " + told());
        assertTrue(!told().contains("Took "),
                "the admin was told the money was taken: " + told());
    }

    // -------------------- the control --------------------

    @Test
    @DisplayName("A give the database accepted is reported as a success and moves the money")
    void acceptedGiveIsReported() throws Exception {
        BigDecimal before = MoneyInvariants.totalMoney(observer);

        run("give", "target", "100.00");

        assertAmount("the target's balance", START.add(new BigDecimal("100.00")), balanceOf(targetId));
        // An admin gift mints the amount, which is the one case where the total
        // is meant to rise.
        MoneyInvariants.assertMoneyMintedBy(observer, "a give the database accepted", before,
                new BigDecimal("100.00"));
        assertTrue(told().contains("Gave "),
                "the admin was not told the money was given: " + told());
    }

    // -------------------- helpers --------------------

    private void run(String action, String target, String amount) {
        command.onCommand(sender, mock(Command.class), "eco", new String[] { action, target, amount });
    }

    private void refuseCredits() {
        doReturn(false).when(economy).deposit(any(OfflinePlayer.class), any(BigDecimal.class), anyString(),
                any(LedgerReason.class), any(), any());
    }

    private void refuseDebits() {
        doReturn(false).when(economy).withdraw(any(OfflinePlayer.class), any(BigDecimal.class), anyString(),
                any(LedgerReason.class), any(), any());
    }

    /**
     * The scheduler runs its work inline: the command looks the target up
     * asynchronously and then does the money work on the main thread.
     */
    private void stubBukkit() {
        BukkitScheduler scheduler = mock(BukkitScheduler.class);
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTaskAsynchronously(any(Plugin.class), any(Runnable.class));
        doAnswer(call -> {
            ((Runnable) call.getArgument(1)).run();
            return null;
        }).when(scheduler).runTask(any(Plugin.class), any(Runnable.class));

        when(Bukkit.getScheduler()).thenReturn(scheduler);
        when(Bukkit.getOfflinePlayer(anyString())).thenAnswer(call -> {
            String name = call.getArgument(0);
            OfflinePlayer known = offlinePlayers.get(name);
            return known != null ? known : offlinePlayer(name, null);
        });
    }

    private OfflinePlayer offlinePlayer(String name, UUID id) {
        OfflinePlayer player = mock(OfflinePlayer.class);
        when(player.getName()).thenReturn(name);
        if (id != null) {
            when(player.getUniqueId()).thenReturn(id);
        }
        offlinePlayers.put(name, player);
        return player;
    }

    private void seedBalance(UUID account, BigDecimal amount) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "INSERT INTO player_balances (uuid, currency, balance) VALUES (?, ?, ?)")) {
            ps.setString(1, account.toString());
            ps.setString(2, CURRENCY);
            ps.setBigDecimal(3, amount);
            ps.executeUpdate();
        }
    }

    private BigDecimal balanceOf(UUID account) throws SQLException {
        try (PreparedStatement ps = observer.prepareStatement(
                "SELECT balance FROM player_balances WHERE uuid = ? AND currency = ?")) {
            ps.setString(1, account.toString());
            ps.setString(2, CURRENCY);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBigDecimal("balance") : null;
            }
        }
    }

    private static void assertAmount(String what, BigDecimal expected, BigDecimal actual) {
        com.aureleconomy.economy.MoneyInvariants.assertAmount(what, expected, actual);
    }

    private String told() {
        return messages.stream()
                .map(PlainTextComponentSerializer.plainText()::serialize)
                .collect(Collectors.joining(" | "));
    }
}
