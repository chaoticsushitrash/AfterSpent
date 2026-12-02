package com.afterspent;

import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * JDBC connection factory targeting PostgreSQL.
 * Supports both local (.env DB_URL / DB_USER / DB_PASSWORD with least-privilege role)
 * and cloud-hosted DATABASE_URL (postgres:// or postgresql:// URI from Render / Neon / Railway).
 */
public final class Db {
    private final String url;
    private final String user;
    private final String password;

    public Db(Config config) {
        String databaseUrl = config.getOrDefault("DATABASE_URL", "");
        if (!databaseUrl.isBlank() && !databaseUrl.startsWith("jdbc:")) {
            URI uri = URI.create(databaseUrl.trim());
            String host = uri.getHost();
            int port = uri.getPort() > 0 ? uri.getPort() : 5432;
            String dbName = uri.getPath() != null && uri.getPath().startsWith("/")
                    ? uri.getPath().substring(1) : uri.getPath();
            String query = uri.getRawQuery();
            StringBuilder jdbc = new StringBuilder("jdbc:postgresql://")
                    .append(host).append(":").append(port).append("/").append(dbName);
            if (query != null && !query.isBlank()) {
                jdbc.append("?").append(query);
            }
            this.url = jdbc.toString();

            String userInfo = uri.getRawUserInfo();
            if (userInfo != null && userInfo.contains(":")) {
                int colon = userInfo.indexOf(':');
                this.user = URLDecoder.decode(userInfo.substring(0, colon), StandardCharsets.UTF_8);
                this.password = URLDecoder.decode(userInfo.substring(colon + 1), StandardCharsets.UTF_8);
            } else {
                this.user = config.getOrDefault("DB_USER", userInfo != null ? userInfo : "");
                this.password = config.getOrDefault("DB_PASSWORD", "");
            }
        } else {
            this.url = config.getRequired("DB_URL");
            this.user = config.getRequired("DB_USER");
            this.password = config.getRequired("DB_PASSWORD");
        }

        try {
            Class.forName("org.postgresql.Driver");
        } catch (ClassNotFoundException e) {
            throw new RuntimeException("PostgreSQL JDBC driver not found on classpath.", e);
        }
    }

    public Connection getConnection() throws SQLException {
        return DriverManager.getConnection(url, user, password);
    }

    public void verifyConnection() throws SQLException {
        try (Connection conn = getConnection()) {
            if (!conn.isValid(5)) {
                throw new SQLException("Database connection validation failed.");
            }
        }
    }

    /**
     * When AUTO_INIT_DB=true (used for first-boot cloud deployments like Render),
     * automatically applies sql/02_schema.sql and sql/04_seed_data.sql if the database is empty.
     */
    public void initializeIfEmpty() throws SQLException, IOException {
        try (Connection conn = getConnection(); Statement st = conn.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT to_regclass('public.users')")) {
                if (rs.next() && rs.getString(1) != null) {
                    System.out.println("  Database schema already initialized (public.users exists).");
                    return;
                }
            }
            System.out.println("  Empty database detected — initializing schema & multi-year seed data...");
            Path schemaPath = Path.of("sql", "02_schema.sql");
            Path seedPath = Path.of("sql", "04_seed_data.sql");
            if (!Files.exists(schemaPath) || !Files.exists(seedPath)) {
                throw new IOException("Missing sql/02_schema.sql or sql/04_seed_data.sql for AUTO_INIT_DB.");
            }
            String schemaSql = Files.readString(schemaPath, StandardCharsets.UTF_8);
            String seedSql = Files.readString(seedPath, StandardCharsets.UTF_8);
            conn.setAutoCommit(false);
            try {
                st.execute(schemaSql);
                st.execute(seedSql);
                conn.commit();
                System.out.println("  Schema (9 tables, triggers, views) + 15 multi-year seed vouchers initialized!");
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            }
        }
    }
}
