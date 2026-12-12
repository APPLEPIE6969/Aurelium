package com.aureleconomy.database;

import java.util.Locale;

public enum DatabaseType {
    SQLITE("sqlite"),
    MYSQL("mysql");

    private final String value;

    DatabaseType(String value) {
        this.value = value;
    }

    public String getValue() {
        return value;
    }

    /**
     * Resolves a {@code database.type} config value. "mysql" and "mariadb" both map to
     * {@link #MYSQL} — the shaded MySQL Connector/J driver speaks to MariaDB servers too.
     * Unknown values fall back to {@link #SQLITE}, the plugin default.
     */
    public static DatabaseType fromConfig(String value) {
        if (value == null) {
            return SQLITE;
        }
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "mysql", "mariadb" -> MYSQL;
            default -> SQLITE;
        };
    }
}
