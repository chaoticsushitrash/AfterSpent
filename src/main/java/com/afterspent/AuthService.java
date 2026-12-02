package com.afterspent;

import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-side authentication, session management, and Role-Based Access Control (RBAC).
 */
public final class AuthService {
    public static final String COOKIE_NAME = "AFTERSPENT_SESSION";
    private static final long SESSION_TTL_SECONDS = 8 * 3600; // 8 hours

    private final Db db;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    public AuthService(Db db) {
        this.db = db;
    }

    public record SessionUser(int userId, String username, String fullName, String role) {
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("userId", userId);
            m.put("username", username);
            m.put("fullName", fullName);
            m.put("role", role);
            return m;
        }
    }

    private record Session(SessionUser user, Instant expiresAt) {}

    public record LoginResult(String token, SessionUser user) {}

    public LoginResult login(String username, String password) throws SQLException {
        String sql = """
            SELECT u.user_id, u.username, u.full_name, u.password_hash, u.role, u.is_active,
                   COALESCE(a.account_status, 'ACTIVE') AS account_status
            FROM users u
            LEFT JOIN accounts a ON a.user_id = u.user_id
            WHERE u.username = ?
            """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, username);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    throw new SecurityException("Invalid username or password.");
                }
                int userId = rs.getInt("user_id");
                String dbUsername = rs.getString("username");
                String fullName = rs.getString("full_name");
                String storedHash = rs.getString("password_hash");
                String role = rs.getString("role");
                boolean isActive = rs.getBoolean("is_active");
                String accountStatus = rs.getString("account_status");

                if (!isActive || !"ACTIVE".equals(accountStatus)) {
                    recordAuditSafe(conn, userId, "LOGIN_BLOCKED", "accounts", userId,
                            "Inactive/deleted account (" + accountStatus + ") attempted login: " + dbUsername);
                    throw new SecurityException(
                            "DELETED".equals(accountStatus)
                                    ? "This account has been deleted."
                                    : "Account is deactivated. Contact the Account Owner.");
                }
                if (!PasswordUtil.verify(password, storedHash)) {
                    recordAuditSafe(conn, userId, "LOGIN_FAILED", "users", userId,
                            "Failed password login attempt for user: " + dbUsername);
                    throw new SecurityException("Invalid username or password.");
                }

                byte[] tokenBytes = new byte[32];
                random.nextBytes(tokenBytes);
                String token = HexFormat.of().formatHex(tokenBytes);
                SessionUser user = new SessionUser(userId, dbUsername, fullName, role);
                sessions.put(token, new Session(user, Instant.now().plusSeconds(SESSION_TTL_SECONDS)));

                recordAuditSafe(conn, userId, "LOGIN_SUCCESS", "users", userId,
                        "User logged in with role " + role);
                return new LoginResult(token, user);
            }
        }
    }

    public void logout(String token) {
        if (token == null || token.isBlank()) return;
        Session removed = sessions.remove(token);
        if (removed != null) {
            try (Connection conn = db.getConnection()) {
                recordAuditSafe(conn, removed.user().userId(), "LOGOUT", "users", removed.user().userId(),
                        "User logged out: " + removed.user().username());
            } catch (SQLException ignored) {
            }
        }
    }

    public SessionUser getSessionUser(String token) {
        if (token == null || token.isBlank()) return null;
        Session s = sessions.get(token);
        if (s == null) return null;
        if (Instant.now().isAfter(s.expiresAt())) {
            sessions.remove(token);
            return null;
        }
        return s.user();
    }

    /**
     * Enforces server-side RBAC. Logs ACCESS_DENIED when an authenticated user
     * tries to invoke an action outside their role.
     */
    public void requireOwner(SessionUser user, String attemptedAction) {
        if (!"OWNER".equals(user.role())) {
            try (Connection conn = db.getConnection()) {
                recordAuditSafe(conn, user.userId(), "ACCESS_DENIED", "security", null,
                        "Role " + user.role() + " denied access to: " + attemptedAction);
            } catch (SQLException ignored) {
            }
            throw new ForbiddenException("Access Denied: Only an OWNER can perform '" + attemptedAction + "'.");
        }
    }

    public void recordAudit(Connection conn, int userId, String actionType, String entityName, Integer entityId, String details)
            throws SQLException {
        String sql = "INSERT INTO audit_logs (user_id, action_type, entity_name, entity_id, details) VALUES (?, ?, ?, ?, ?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            ps.setString(2, actionType);
            ps.setString(3, entityName);
            if (entityId == null) ps.setNull(4, Types.INTEGER);
            else ps.setInt(4, entityId);
            ps.setString(5, details);
            ps.executeUpdate();
        }
    }

    private void recordAuditSafe(Connection conn, int userId, String actionType, String entityName, Integer entityId, String details) {
        try {
            recordAudit(conn, userId, actionType, entityName, entityId, details);
        } catch (SQLException ignored) {
        }
    }

    public static final class ForbiddenException extends RuntimeException {
        public ForbiddenException(String message) { super(message); }
    }

    public static final class ConflictException extends RuntimeException {
        public ConflictException(String message) { super(message); }
    }

    public static final class NotFoundException extends RuntimeException {
        public NotFoundException(String message) { super(message); }
    }
}
