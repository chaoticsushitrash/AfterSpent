package com.afterspent;

import com.afterspent.AuthService.ConflictException;
import com.afterspent.AuthService.ForbiddenException;
import com.afterspent.AuthService.NotFoundException;
import com.afterspent.AuthService.SessionUser;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Core business logic, ACID transaction processing, concurrency control, and reporting
 * for AfterSpent using parameterized JDBC PreparedStatements.
 */
public final class FinanceService {
    private static final Set<String> VALID_WALLET_TYPES = Set.of("CASH", "E_WALLET", "BANK", "SAVINGS");
    private static final Set<String> VALID_ROLES = Set.of("OWNER", "MEMBER");
    private static final Set<String> VALID_AVATARS = Set.of("nerd", "pizza", "suncat", "ghost", "eepy", "dum", "custom");

    private final Db db;
    private final AuthService auth;

    public FinanceService(Db db, AuthService auth) {
        this.db = db;
        this.auth = auth;
    }

    // =========================================================================
    // DASHBOARD SUMMARY
    // =========================================================================
    public Map<String, Object> getDashboard(SessionUser user) throws SQLException {
        Map<String, Object> out = new LinkedHashMap<>();
        try (Connection conn = db.getConnection()) {
            // Active wallet totals
            String wSql = """
                SELECT COUNT(*) AS wallet_count,
                       COALESCE(SUM(balance), 0.00) AS total_balance,
                       COUNT(*) FILTER (WHERE balance <= low_balance_threshold) AS low_balance_count
                FROM wallets
                WHERE is_active = TRUE
                """;
            try (PreparedStatement ps = conn.prepareStatement(wSql);
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    out.put("activeWalletCount", rs.getInt("wallet_count"));
                    out.put("totalBalance", rs.getBigDecimal("total_balance"));
                    out.put("lowBalanceCount", rs.getInt("low_balance_count"));
                }
            }

            // Current month posted spend & drafts (MEMBER sees own totals; MANAGER/ADMIN see all)
            boolean memberOnly = "MEMBER".equals(user.role());
            LocalDate firstOfMonth = LocalDate.now().withDayOfMonth(1);
            String vSql = """
                SELECT COALESCE(SUM(total_amount) FILTER (WHERE status = 'POSTED' AND expense_date >= ?), 0.00) AS month_spent,
                       COUNT(*) FILTER (WHERE status = 'POSTED' AND expense_date >= ?) AS month_posted_count,
                       COUNT(*) FILTER (WHERE status = 'DRAFT') AS draft_count
                FROM expense_vouchers
                """ + (memberOnly ? " WHERE created_by = ?" : "");
            try (PreparedStatement ps = conn.prepareStatement(vSql)) {
                ps.setDate(1, java.sql.Date.valueOf(firstOfMonth));
                ps.setDate(2, java.sql.Date.valueOf(firstOfMonth));
                if (memberOnly) ps.setInt(3, user.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        out.put("monthSpent", rs.getBigDecimal("month_spent"));
                        out.put("monthPostedCount", rs.getInt("month_posted_count"));
                        out.put("draftCount", rs.getInt("draft_count"));
                    }
                }
            }

            // Active wallets preview
            out.put("wallets", listWallets(null, false));
            // Recent 6 vouchers (scoped to actor if MEMBER)
            List<Map<String, Object>> recent = listVouchers(user, null, null, null);
            out.put("recentVouchers", recent.size() > 6 ? recent.subList(0, 6) : recent);
        }
        return out;
    }

    // =========================================================================
    // INTERACTIVE CALENDAR SPENDING SUMMARY (Day / Month / Year)
    // =========================================================================
    public Map<String, Object> getCalendarSummary(SessionUser actor, String mode, LocalDate date, int year, int month) throws SQLException {
        boolean memberOnly = actor != null && "MEMBER".equals(actor.role());
        String normalizedMode = (mode == null || mode.isBlank()) ? "day" : mode.trim().toLowerCase();
        LocalDate from;
        LocalDate to;
        String periodLabel;

        if ("year".equals(normalizedMode)) {
            from = LocalDate.of(year, 1, 1);
            to = LocalDate.of(year, 12, 31);
            periodLabel = "Year " + year;
        } else if ("month".equals(normalizedMode)) {
            LocalDate first = LocalDate.of(year, month, 1);
            from = first;
            to = first.withDayOfMonth(first.lengthOfMonth());
            periodLabel = first.getMonth().name().charAt(0) + first.getMonth().name().substring(1).toLowerCase() + " " + year;
        } else {
            normalizedMode = "day";
            from = date;
            to = date;
            periodLabel = date.toString();
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", normalizedMode);
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("year", year);
        out.put("month", month);
        out.put("selectedDate", date.toString());
        out.put("periodLabel", periodLabel);

        try (Connection conn = db.getConnection()) {
            // 1. Totals for selected period (POSTED vs DRAFT)
            String totSql = """
                SELECT COALESCE(SUM(total_amount) FILTER (WHERE status = 'POSTED'), 0.00) AS posted_total,
                       COUNT(*) FILTER (WHERE status = 'POSTED') AS posted_count,
                       COALESCE(SUM(total_amount) FILTER (WHERE status = 'DRAFT'), 0.00) AS draft_total,
                       COUNT(*) FILTER (WHERE status = 'DRAFT') AS draft_count
                FROM expense_vouchers
                WHERE expense_date BETWEEN ? AND ?
                """ + (memberOnly ? " AND created_by = ?" : "");
            try (PreparedStatement ps = conn.prepareStatement(totSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                if (memberOnly) ps.setInt(3, actor.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        out.put("totalSpent", rs.getBigDecimal("posted_total"));
                        out.put("voucherCount", rs.getInt("posted_count"));
                        out.put("draftTotal", rs.getBigDecimal("draft_total"));
                        out.put("draftCount", rs.getInt("draft_count"));
                    }
                }
            }

            // 2. Category breakdown for selected period (POSTED only)
            String catSql = """
                SELECT c.category_code, c.category_name,
                       COUNT(DISTINCT ev.voucher_id) AS voucher_count,
                       COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) AS total_spent
                FROM voucher_items vi
                JOIN expense_vouchers ev ON ev.voucher_id = vi.voucher_id
                JOIN categories c ON c.category_id = vi.category_id
                WHERE ev.status = 'POSTED'
                  AND ev.expense_date BETWEEN ? AND ?
                """ + (memberOnly ? " AND ev.created_by = ? " : "") + """
                GROUP BY c.category_code, c.category_name
                ORDER BY total_spent DESC, c.category_name ASC
                """;
            List<Map<String, Object>> byCategory = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(catSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                if (memberOnly) ps.setInt(3, actor.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("categoryCode", rs.getString("category_code"));
                        row.put("categoryName", rs.getString("category_name"));
                        row.put("voucherCount", rs.getInt("voucher_count"));
                        row.put("totalSpent", rs.getBigDecimal("total_spent"));
                        byCategory.add(row);
                    }
                }
            }
            out.put("byCategory", byCategory);

            // 3. Posted vouchers inside selected period (with compact item preview + who logged it)
            String vSql = """
                SELECT ev.voucher_id, ev.voucher_no, ev.expense_date, ev.merchant_name,
                       ev.total_amount, w.wallet_code, w.wallet_name,
                       u.username AS created_by_username, u.full_name AS created_by_name,
                       STRING_AGG(vi.item_description, ', ' ORDER BY vi.item_id) AS items_preview
                FROM expense_vouchers ev
                JOIN wallets w ON w.wallet_id = ev.wallet_id
                JOIN users u ON u.user_id = ev.created_by
                LEFT JOIN voucher_items vi ON vi.voucher_id = ev.voucher_id
                WHERE ev.status = 'POSTED'
                  AND ev.expense_date BETWEEN ? AND ?
                """ + (memberOnly ? " AND ev.created_by = ? " : "") + """
                GROUP BY ev.voucher_id, ev.voucher_no, ev.expense_date, ev.merchant_name,
                         ev.total_amount, w.wallet_code, w.wallet_name,
                         u.username, u.full_name
                ORDER BY ev.expense_date DESC, ev.voucher_id DESC
                LIMIT 40
                """;
            List<Map<String, Object>> vouchers = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(vSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                if (memberOnly) ps.setInt(3, actor.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> v = new LinkedHashMap<>();
                        v.put("voucherId", rs.getInt("voucher_id"));
                        v.put("voucherNo", rs.getString("voucher_no"));
                        v.put("expenseDate", rs.getDate("expense_date").toString());
                        v.put("merchantName", rs.getString("merchant_name"));
                        v.put("totalAmount", rs.getBigDecimal("total_amount"));
                        v.put("walletCode", rs.getString("wallet_code"));
                        v.put("walletName", rs.getString("wallet_name"));
                        v.put("createdBy", rs.getString("created_by_username"));
                        v.put("createdByName", rs.getString("created_by_name"));
                        v.put("itemsPreview", rs.getString("items_preview"));
                        vouchers.add(v);
                    }
                }
            }
            out.put("vouchers", vouchers);

            // 4. Daily totals map for the displayed calendar month (for calendar dots!)
            LocalDate calFirst = LocalDate.of(year, month, 1);
            LocalDate calLast = calFirst.withDayOfMonth(calFirst.lengthOfMonth());
            String dailySql = """
                SELECT expense_date,
                       COALESCE(SUM(total_amount), 0.00) AS day_total,
                       COUNT(*) AS day_count
                FROM expense_vouchers
                WHERE status = 'POSTED'
                  AND expense_date BETWEEN ? AND ?
                """ + (memberOnly ? " AND created_by = ? " : "") + """
                GROUP BY expense_date
                ORDER BY expense_date ASC
                """;
            Map<String, Object> dailyTotals = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(dailySql)) {
                ps.setDate(1, java.sql.Date.valueOf(calFirst));
                ps.setDate(2, java.sql.Date.valueOf(calLast));
                if (memberOnly) ps.setInt(3, actor.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> d = new LinkedHashMap<>();
                        d.put("total", rs.getBigDecimal("day_total"));
                        d.put("count", rs.getInt("day_count"));
                        dailyTotals.put(rs.getDate("expense_date").toString(), d);
                    }
                }
            }
            out.put("dailyTotals", dailyTotals);

            // 5. Monthly totals (1..12) for the selected year (powers the Year grid view!)
            String monthlySql = """
                SELECT EXTRACT(MONTH FROM expense_date)::INT AS m,
                       COALESCE(SUM(total_amount), 0.00) AS month_total,
                       COUNT(*) AS month_count
                FROM expense_vouchers
                WHERE status = 'POSTED'
                  AND expense_date BETWEEN ? AND ?
                """ + (memberOnly ? " AND created_by = ? " : "") + """
                GROUP BY m
                ORDER BY m ASC
                """;
            Map<Integer, Map<String, Object>> mMap = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(monthlySql)) {
                ps.setDate(1, java.sql.Date.valueOf(LocalDate.of(year, 1, 1)));
                ps.setDate(2, java.sql.Date.valueOf(LocalDate.of(year, 12, 31)));
                if (memberOnly) ps.setInt(3, actor.userId());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int m = rs.getInt("m");
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("month", m);
                        row.put("total", rs.getBigDecimal("month_total"));
                        row.put("count", rs.getInt("month_count"));
                        mMap.put(m, row);
                    }
                }
            }
            List<Map<String, Object>> monthlyTotals = new ArrayList<>();
            for (int m = 1; m <= 12; m++) {
                if (mMap.containsKey(m)) {
                    monthlyTotals.add(mMap.get(m));
                } else {
                    Map<String, Object> empty = new LinkedHashMap<>();
                    empty.put("month", m);
                    empty.put("total", new BigDecimal("0.00"));
                    empty.put("count", 0);
                    monthlyTotals.add(empty);
                }
            }
            out.put("monthlyTotals", monthlyTotals);
        }
        return out;
    }

    // =========================================================================
    // WALLETS (CRUD + Deactivate + Atomic Top-Up)
    // =========================================================================
    public List<Map<String, Object>> listWallets(String search, boolean includeInactive) throws SQLException {
        StringBuilder sql = new StringBuilder("""
            SELECT w.wallet_id, w.wallet_code, w.wallet_name, w.wallet_type, w.balance,
                   w.low_balance_threshold, w.is_active, w.created_at, w.updated_at,
                   u.username AS created_by_username, u.full_name AS created_by_name
            FROM wallets w
            JOIN users u ON u.user_id = w.created_by
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (!includeInactive) {
            sql.append(" AND w.is_active = TRUE");
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(w.wallet_code) LIKE ? OR LOWER(w.wallet_name) LIKE ? OR LOWER(w.wallet_type) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY w.is_active DESC, w.wallet_code ASC");

        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    BigDecimal bal = rs.getBigDecimal("balance");
                    BigDecimal thr = rs.getBigDecimal("low_balance_threshold");
                    m.put("walletId", rs.getInt("wallet_id"));
                    m.put("walletCode", rs.getString("wallet_code"));
                    m.put("walletName", rs.getString("wallet_name"));
                    m.put("walletType", rs.getString("wallet_type"));
                    m.put("balance", bal);
                    m.put("lowBalanceThreshold", thr);
                    m.put("isLowBalance", bal.compareTo(thr) <= 0);
                    m.put("isActive", rs.getBoolean("is_active"));
                    m.put("createdBy", rs.getString("created_by_username"));
                    m.put("createdByName", rs.getString("created_by_name"));
                    m.put("updatedAt", rs.getTimestamp("updated_at").toString());
                    rows.add(m);
                }
            }
        }
        return rows;
    }

    public Map<String, Object> createWallet(SessionUser actor, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "create wallet");
        String code = JsonUtil.reqStr(body, "walletCode").toUpperCase();
        String name = JsonUtil.reqStr(body, "walletName");
        String type = JsonUtil.reqStr(body, "walletType").toUpperCase();
        BigDecimal balance = JsonUtil.optDecimal(body, "balance", BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal threshold = JsonUtil.optDecimal(body, "lowBalanceThreshold", new BigDecimal("500.00")).setScale(2, RoundingMode.HALF_UP);

        if (!VALID_WALLET_TYPES.contains(type)) {
            throw new IllegalArgumentException("Invalid walletType. Allowed: CASH, E_WALLET, BANK, SAVINGS.");
        }
        if (balance.compareTo(BigDecimal.ZERO) < 0 || threshold.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Balance and lowBalanceThreshold must be >= 0.00.");
        }

        String sql = """
            INSERT INTO wallets (wallet_code, wallet_name, wallet_type, balance, low_balance_threshold, created_by)
            VALUES (?, ?, ?, ?, ?, ?)
            RETURNING wallet_id
            """;
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, code);
                ps.setString(2, name);
                ps.setString(3, type);
                ps.setBigDecimal(4, balance);
                ps.setBigDecimal(5, threshold);
                ps.setInt(6, actor.userId());
                int walletId;
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    walletId = rs.getInt("wallet_id");
                }
                auth.recordAudit(conn, actor.userId(), "CREATE_WALLET", "wallets", walletId,
                        "Created wallet " + code + " (" + name + ") with initial balance PHP " + balance);
                conn.commit();
                return getWalletById(walletId);
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictException("Wallet code '" + code + "' already exists.");
                }
                throw e;
            }
        }
    }

    public Map<String, Object> updateWallet(SessionUser actor, int walletId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "update wallet");
        Map<String, Object> existing = getWalletById(walletId);

        String code = body.containsKey("walletCode") ? JsonUtil.reqStr(body, "walletCode").toUpperCase()
                : (String) existing.get("walletCode");
        String name = body.containsKey("walletName") ? JsonUtil.reqStr(body, "walletName")
                : (String) existing.get("walletName");
        String type = body.containsKey("walletType") ? JsonUtil.reqStr(body, "walletType").toUpperCase()
                : (String) existing.get("walletType");
        BigDecimal threshold = body.containsKey("lowBalanceThreshold")
                ? JsonUtil.reqDecimal(body, "lowBalanceThreshold").setScale(2, RoundingMode.HALF_UP)
                : (BigDecimal) existing.get("lowBalanceThreshold");
        boolean isActive = body.containsKey("isActive")
                ? JsonUtil.optBool(body, "isActive", true)
                : (Boolean) existing.get("isActive");

        if (!VALID_WALLET_TYPES.contains(type)) {
            throw new IllegalArgumentException("Invalid walletType. Allowed: CASH, E_WALLET, BANK, SAVINGS.");
        }
        if (threshold.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("lowBalanceThreshold must be >= 0.00.");
        }

        String sql = """
            UPDATE wallets
            SET wallet_code = ?, wallet_name = ?, wallet_type = ?, low_balance_threshold = ?,
                is_active = ?, updated_at = CURRENT_TIMESTAMP
            WHERE wallet_id = ?
            """;
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, code);
                ps.setString(2, name);
                ps.setString(3, type);
                ps.setBigDecimal(4, threshold);
                ps.setBoolean(5, isActive);
                ps.setInt(6, walletId);
                ps.executeUpdate();

                auth.recordAudit(conn, actor.userId(), "UPDATE_WALLET", "wallets", walletId,
                        "Updated wallet " + code + " (name=" + name + ", threshold=" + threshold + ", active=" + isActive + ")");
                conn.commit();
                return getWalletById(walletId);
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictException("Wallet code '" + code + "' already exists.");
                }
                throw e;
            }
        }
    }

    /**
     * Atomic wallet top-up (income / allowance deposit): locks wallet row, inserts top-up record,
     * increments wallet balance, and logs audit entry in one transaction.
     */
    public Map<String, Object> topUpWallet(SessionUser actor, int walletId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "top up wallet");
        String sourceName = JsonUtil.reqStr(body, "sourceName");
        BigDecimal amount = JsonUtil.reqDecimal(body, "amount").setScale(2, RoundingMode.HALF_UP);
        LocalDate topupDate = body.containsKey("topupDate") && JsonUtil.str(body, "topupDate") != null
                ? LocalDate.parse(JsonUtil.str(body, "topupDate")) : LocalDate.now();
        String notes = JsonUtil.str(body, "notes");

        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Top-up amount must be greater than 0.00.");
        }

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Lock wallet row
                String lockSql = "SELECT wallet_code, balance, is_active FROM wallets WHERE wallet_id = ? FOR UPDATE";
                String walletCode;
                try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
                    ps.setInt(1, walletId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                        if (!rs.getBoolean("is_active")) {
                            throw new ConflictException("Cannot top up a deactivated wallet.");
                        }
                        walletCode = rs.getString("wallet_code");
                    }
                }

                int topupId;
                String insSql = """
                    INSERT INTO wallet_topups (wallet_id, created_by, source_name, amount, topup_date, notes)
                    VALUES (?, ?, ?, ?, ?, ?)
                    RETURNING topup_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insSql)) {
                    ps.setInt(1, walletId);
                    ps.setInt(2, actor.userId());
                    ps.setString(3, sourceName);
                    ps.setBigDecimal(4, amount);
                    ps.setDate(5, java.sql.Date.valueOf(topupDate));
                    ps.setString(6, notes);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        topupId = rs.getInt("topup_id");
                    }
                }

                String updSql = "UPDATE wallets SET balance = balance + ?, updated_at = CURRENT_TIMESTAMP WHERE wallet_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(updSql)) {
                    ps.setBigDecimal(1, amount);
                    ps.setInt(2, walletId);
                    ps.executeUpdate();
                }

                auth.recordAudit(conn, actor.userId(), "WALLET_TOPUP", "wallet_topups", topupId,
                        "Added PHP " + amount + " to " + walletCode + " from " + sourceName);
                conn.commit();
                return getWalletById(walletId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> getWalletById(int walletId) throws SQLException {
        String sql = """
            SELECT w.wallet_id, w.wallet_code, w.wallet_name, w.wallet_type, w.balance,
                   w.low_balance_threshold, w.is_active, w.updated_at,
                   u.username AS created_by_username, u.full_name AS created_by_name
            FROM wallets w
            JOIN users u ON u.user_id = w.created_by
            WHERE w.wallet_id = ?
            """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, walletId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                Map<String, Object> m = new LinkedHashMap<>();
                BigDecimal bal = rs.getBigDecimal("balance");
                BigDecimal thr = rs.getBigDecimal("low_balance_threshold");
                m.put("walletId", rs.getInt("wallet_id"));
                m.put("walletCode", rs.getString("wallet_code"));
                m.put("walletName", rs.getString("wallet_name"));
                m.put("walletType", rs.getString("wallet_type"));
                m.put("balance", bal);
                m.put("lowBalanceThreshold", thr);
                m.put("isLowBalance", bal.compareTo(thr) <= 0);
                m.put("isActive", rs.getBoolean("is_active"));
                m.put("createdBy", rs.getString("created_by_username"));
                m.put("createdByName", rs.getString("created_by_name"));
                m.put("updatedAt", rs.getTimestamp("updated_at").toString());
                return m;
            }
        }
    }

    public List<Map<String, Object>> listWalletTopups(int limit) throws SQLException {
        int safeLimit = Math.max(1, Math.min(100, limit));
        String sql = """
            SELECT wt.topup_id, wt.wallet_id, w.wallet_code, w.wallet_name,
                   wt.source_name, wt.amount, wt.topup_date, wt.notes, wt.created_at,
                   u.username AS created_by_username, u.full_name AS created_by_name
            FROM wallet_topups wt
            JOIN wallets w ON w.wallet_id = wt.wallet_id
            JOIN users u ON u.user_id = wt.created_by
            ORDER BY wt.topup_date DESC, wt.topup_id DESC
            LIMIT ?
            """;
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, safeLimit);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("topupId", rs.getInt("topup_id"));
                    m.put("walletId", rs.getInt("wallet_id"));
                    m.put("walletCode", rs.getString("wallet_code"));
                    m.put("walletName", rs.getString("wallet_name"));
                    m.put("sourceName", rs.getString("source_name"));
                    m.put("amount", rs.getBigDecimal("amount"));
                    m.put("topupDate", rs.getDate("topup_date").toString());
                    m.put("notes", rs.getString("notes"));
                    m.put("createdBy", rs.getString("created_by_username"));
                    m.put("createdByName", rs.getString("created_by_name"));
                    m.put("createdAt", rs.getTimestamp("created_at").toString());
                    rows.add(m);
                }
            }
        }
        return rows;
    }

    /**
     * Deadlock-Safe Atomic Wallet-to-Wallet Transfer (OWNER ONLY).
     * Acquires SELECT ... FOR UPDATE row locks in ascending wallet_id order so concurrent
     * opposite transfers (A->B and B->A) cannot deadlock, then atomically debits source,
     * credits destination, and logs WALLET_TRANSFER to audit_logs.
     */
    public Map<String, Object> transferBetweenWallets(SessionUser actor, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "transfer funds between wallets");
        int fromWalletId = JsonUtil.reqInt(body, "fromWalletId");
        int toWalletId = JsonUtil.reqInt(body, "toWalletId");
        BigDecimal amount = JsonUtil.reqDecimal(body, "amount").setScale(2, RoundingMode.HALF_UP);
        String notes = JsonUtil.str(body, "notes");
        if (notes == null) notes = "";

        if (fromWalletId == toWalletId) {
            throw new IllegalArgumentException("Source and destination wallets must be different.");
        }
        if (amount.compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("Transfer amount must be > 0.00.");
        }

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Deterministic ascending lock order prevents database deadlocks
                int firstId = Math.min(fromWalletId, toWalletId);
                int secondId = Math.max(fromWalletId, toWalletId);
                String lockSql = """
                    SELECT wallet_id, wallet_code, wallet_name, balance, is_active
                    FROM wallets
                    WHERE wallet_id IN (?, ?)
                    ORDER BY wallet_id ASC
                    FOR UPDATE
                    """;
                String fromCode = null, toCode = null;
                BigDecimal fromBalance = null;
                boolean fromActive = false, toActive = false;

                try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
                    ps.setInt(1, firstId);
                    ps.setInt(2, secondId);
                    try (ResultSet rs = ps.executeQuery()) {
                        while (rs.next()) {
                            int id = rs.getInt("wallet_id");
                            if (id == fromWalletId) {
                                fromCode = rs.getString("wallet_code");
                                fromBalance = rs.getBigDecimal("balance");
                                fromActive = rs.getBoolean("is_active");
                            } else if (id == toWalletId) {
                                toCode = rs.getString("wallet_code");
                                toActive = rs.getBoolean("is_active");
                            }
                        }
                    }
                }

                if (fromCode == null) throw new NotFoundException("Source wallet not found: " + fromWalletId);
                if (toCode == null) throw new NotFoundException("Destination wallet not found: " + toWalletId);
                if (!fromActive) throw new ConflictException("Source wallet " + fromCode + " is deactivated.");
                if (!toActive) throw new ConflictException("Destination wallet " + toCode + " is deactivated.");
                if (fromBalance.compareTo(amount) < 0) {
                    throw new ConflictException("Insufficient balance in " + fromCode +
                            ". Available: PHP " + fromBalance + ", Transfer: PHP " + amount);
                }

                String deductSql = "UPDATE wallets SET balance = balance - ?, updated_at = CURRENT_TIMESTAMP WHERE wallet_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(deductSql)) {
                    ps.setBigDecimal(1, amount);
                    ps.setInt(2, fromWalletId);
                    ps.executeUpdate();
                }

                String creditSql = "UPDATE wallets SET balance = balance + ?, updated_at = CURRENT_TIMESTAMP WHERE wallet_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(creditSql)) {
                    ps.setBigDecimal(1, amount);
                    ps.setInt(2, toWalletId);
                    ps.executeUpdate();
                }

                String noteSuffix = notes.isBlank() ? "" : " (" + notes.trim() + ")";
                auth.recordAudit(conn, actor.userId(), "WALLET_TRANSFER", "wallets", fromWalletId,
                        "Transferred PHP " + amount + " from " + fromCode + " to " + toCode + noteSuffix);
                conn.commit();

                Map<String, Object> result = new LinkedHashMap<>();
                result.put("fromWallet", getWalletById(fromWalletId));
                result.put("toWallet", getWalletById(toWalletId));
                result.put("amount", amount);
                result.put("message", "Transferred PHP " + amount + " from " + fromCode + " to " + toCode + ".");
                return result;
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    // =========================================================================
    // WALLET REQUESTS (Member Requests New Wallet -> Owner Reviews & Approves)
    // =========================================================================
    public List<Map<String, Object>> listWalletRequests(SessionUser actor, String statusFilter) throws SQLException {
        boolean isOwner = "OWNER".equals(actor.role());
        StringBuilder sql = new StringBuilder("""
            SELECT wr.request_id, wr.wallet_code, wr.wallet_name, wr.wallet_type,
                   wr.initial_balance, wr.low_balance_threshold, wr.reason, wr.status,
                   wr.review_notes, wr.reviewed_at, wr.created_wallet_id, wr.created_at,
                   req_u.username AS requested_by_username, req_u.full_name AS requested_by_name,
                   rev_u.username AS reviewed_by_username, rev_u.full_name AS reviewed_by_name
            FROM wallet_requests wr
            JOIN users req_u ON req_u.user_id = wr.requested_by
            LEFT JOIN users rev_u ON rev_u.user_id = wr.reviewed_by
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (!isOwner) {
            sql.append(" AND wr.requested_by = ?");
            params.add(actor.userId());
        }
        if (statusFilter != null && !statusFilter.isBlank()) {
            sql.append(" AND wr.status = ?");
            params.add(statusFilter.trim().toUpperCase());
        }
        sql.append(" ORDER BY CASE WHEN wr.status = 'PENDING' THEN 0 ELSE 1 END, wr.created_at DESC, wr.request_id DESC");

        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(mapWalletRequestRow(rs));
                }
            }
        }
        return rows;
    }

    private Map<String, Object> getWalletRequestById(int requestId) throws SQLException {
        String sql = """
            SELECT wr.request_id, wr.wallet_code, wr.wallet_name, wr.wallet_type,
                   wr.initial_balance, wr.low_balance_threshold, wr.reason, wr.status,
                   wr.review_notes, wr.reviewed_at, wr.created_wallet_id, wr.created_at,
                   req_u.username AS requested_by_username, req_u.full_name AS requested_by_name,
                   rev_u.username AS reviewed_by_username, rev_u.full_name AS reviewed_by_name
            FROM wallet_requests wr
            JOIN users req_u ON req_u.user_id = wr.requested_by
            LEFT JOIN users rev_u ON rev_u.user_id = wr.reviewed_by
            WHERE wr.request_id = ?
            """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, requestId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new NotFoundException("Wallet request not found: " + requestId);
                return mapWalletRequestRow(rs);
            }
        }
    }

    private Map<String, Object> mapWalletRequestRow(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", rs.getInt("request_id"));
        m.put("walletCode", rs.getString("wallet_code"));
        m.put("walletName", rs.getString("wallet_name"));
        m.put("walletType", rs.getString("wallet_type"));
        m.put("initialBalance", rs.getBigDecimal("initial_balance"));
        m.put("lowBalanceThreshold", rs.getBigDecimal("low_balance_threshold"));
        m.put("reason", rs.getString("reason"));
        m.put("status", rs.getString("status"));
        m.put("requestedBy", rs.getString("requested_by_username"));
        m.put("requestedByName", rs.getString("requested_by_name"));
        m.put("reviewedBy", rs.getString("reviewed_by_username"));
        m.put("reviewedByName", rs.getString("reviewed_by_name"));
        m.put("reviewNotes", rs.getString("review_notes"));
        Timestamp revAt = rs.getTimestamp("reviewed_at");
        m.put("reviewedAt", revAt == null ? null : revAt.toString());
        m.put("createdWalletId", rs.getObject("created_wallet_id"));
        m.put("createdAt", rs.getTimestamp("created_at").toString());
        return m;
    }

    public Map<String, Object> createWalletRequest(SessionUser actor, Map<String, Object> body) throws SQLException {
        String code = JsonUtil.reqStr(body, "walletCode").toUpperCase();
        String name = JsonUtil.reqStr(body, "walletName");
        String type = JsonUtil.reqStr(body, "walletType").toUpperCase();
        BigDecimal balance = JsonUtil.optDecimal(body, "initialBalance", BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        BigDecimal threshold = JsonUtil.optDecimal(body, "lowBalanceThreshold", new BigDecimal("500.00")).setScale(2, RoundingMode.HALF_UP);
        String reason = JsonUtil.reqStr(body, "reason");

        if (!VALID_WALLET_TYPES.contains(type)) {
            throw new IllegalArgumentException("Invalid walletType. Allowed: CASH, E_WALLET, BANK, SAVINGS.");
        }
        if (balance.compareTo(BigDecimal.ZERO) < 0 || threshold.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("Initial balance and lowBalanceThreshold must be >= 0.00.");
        }

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM wallets WHERE UPPER(wallet_code) = ?")) {
                    ps.setString(1, code);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) throw new ConflictException("Wallet code '" + code + "' already exists.");
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement(
                        "SELECT 1 FROM wallet_requests WHERE UPPER(wallet_code) = ? AND status = 'PENDING'")) {
                    ps.setString(1, code);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (rs.next()) throw new ConflictException("A pending request for '" + code + "' already exists.");
                    }
                }

                int requestId;
                String insSql = """
                    INSERT INTO wallet_requests
                        (requested_by, wallet_code, wallet_name, wallet_type, initial_balance, low_balance_threshold, reason)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    RETURNING request_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insSql)) {
                    ps.setInt(1, actor.userId());
                    ps.setString(2, code);
                    ps.setString(3, name);
                    ps.setString(4, type);
                    ps.setBigDecimal(5, balance);
                    ps.setBigDecimal(6, threshold);
                    ps.setString(7, reason);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        requestId = rs.getInt("request_id");
                    }
                }

                auth.recordAudit(conn, actor.userId(), "REQUEST_WALLET", "wallet_requests", requestId,
                        "Requested new wallet " + code + " (" + name + ", PHP " + balance + ") — Reason: " + reason);
                conn.commit();
                return getWalletRequestById(requestId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> approveWalletRequest(SessionUser actor, int requestId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "approve wallet request");
        String reviewNotes = JsonUtil.str(body, "reviewNotes");
        if (reviewNotes == null || reviewNotes.isBlank()) reviewNotes = "Approved by administrator.";

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String lockSql = """
                    SELECT wr.requested_by, wr.wallet_code, wr.wallet_name, wr.wallet_type,
                           wr.initial_balance, wr.low_balance_threshold, wr.status,
                           u.username AS requested_by_username
                    FROM wallet_requests wr
                    JOIN users u ON u.user_id = wr.requested_by
                    WHERE wr.request_id = ?
                    FOR UPDATE OF wr
                    """;
                int requestedBy;
                String code;
                String name;
                String type;
                BigDecimal balance;
                BigDecimal threshold;
                String reqUsername;
                try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
                    ps.setInt(1, requestId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Wallet request not found: " + requestId);
                        if (!"PENDING".equals(rs.getString("status"))) {
                            throw new ConflictException("Wallet request #" + requestId + " has already been reviewed.");
                        }
                        requestedBy = rs.getInt("requested_by");
                        code = rs.getString("wallet_code");
                        name = rs.getString("wallet_name");
                        type = rs.getString("wallet_type");
                        balance = rs.getBigDecimal("initial_balance");
                        threshold = rs.getBigDecimal("low_balance_threshold");
                        reqUsername = rs.getString("requested_by_username");
                    }
                }

                int walletId;
                String insWallet = """
                    INSERT INTO wallets (wallet_code, wallet_name, wallet_type, balance, low_balance_threshold, created_by)
                    VALUES (?, ?, ?, ?, ?, ?)
                    RETURNING wallet_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insWallet)) {
                    ps.setString(1, code);
                    ps.setString(2, name);
                    ps.setString(3, type);
                    ps.setBigDecimal(4, balance);
                    ps.setBigDecimal(5, threshold);
                    ps.setInt(6, requestedBy);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        walletId = rs.getInt("wallet_id");
                    }
                } catch (SQLException e) {
                    if ("23505".equals(e.getSQLState())) {
                        throw new ConflictException("Wallet code '" + code + "' already exists in active wallets.");
                    }
                    throw e;
                }

                String updReq = """
                    UPDATE wallet_requests
                    SET status = 'APPROVED',
                        reviewed_by = ?,
                        review_notes = ?,
                        reviewed_at = CURRENT_TIMESTAMP,
                        created_wallet_id = ?
                    WHERE request_id = ?
                    """;
                try (PreparedStatement ps = conn.prepareStatement(updReq)) {
                    ps.setInt(1, actor.userId());
                    ps.setString(2, reviewNotes);
                    ps.setInt(3, walletId);
                    ps.setInt(4, requestId);
                    ps.executeUpdate();
                }

                auth.recordAudit(conn, actor.userId(), "APPROVE_WALLET_REQUEST", "wallet_requests", requestId,
                        "Approved wallet " + code + " (" + name + ", PHP " + balance + ") requested by " + reqUsername);
                conn.commit();
                return getWalletRequestById(requestId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> rejectWalletRequest(SessionUser actor, int requestId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "reject wallet request");
        String reviewNotes = JsonUtil.str(body, "reviewNotes");
        if (reviewNotes == null || reviewNotes.isBlank()) reviewNotes = "Declined by administrator.";

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String lockSql = """
                    SELECT wr.wallet_code, wr.wallet_name, wr.status, u.username AS requested_by_username
                    FROM wallet_requests wr
                    JOIN users u ON u.user_id = wr.requested_by
                    WHERE wr.request_id = ?
                    FOR UPDATE OF wr
                    """;
                String code;
                String name;
                String reqUsername;
                try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
                    ps.setInt(1, requestId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Wallet request not found: " + requestId);
                        if (!"PENDING".equals(rs.getString("status"))) {
                            throw new ConflictException("Wallet request #" + requestId + " has already been reviewed.");
                        }
                        code = rs.getString("wallet_code");
                        name = rs.getString("wallet_name");
                        reqUsername = rs.getString("requested_by_username");
                    }
                }

                String updReq = """
                    UPDATE wallet_requests
                    SET status = 'REJECTED',
                        reviewed_by = ?,
                        review_notes = ?,
                        reviewed_at = CURRENT_TIMESTAMP
                    WHERE request_id = ?
                    """;
                try (PreparedStatement ps = conn.prepareStatement(updReq)) {
                    ps.setInt(1, actor.userId());
                    ps.setString(2, reviewNotes);
                    ps.setInt(3, requestId);
                    ps.executeUpdate();
                }

                auth.recordAudit(conn, actor.userId(), "REJECT_WALLET_REQUEST", "wallet_requests", requestId,
                        "Rejected wallet request " + code + " (" + name + ") by " + reqUsername + " — " + reviewNotes);
                conn.commit();
                return getWalletRequestById(requestId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    // =========================================================================
    // CATEGORIES (CRUD + Deactivate)
    // =========================================================================
    public List<Map<String, Object>> listCategories(SessionUser actor, String search, boolean includeInactive) throws SQLException {
        boolean memberOnly = actor != null && "MEMBER".equals(actor.role());
        StringBuilder sql = new StringBuilder("""
            WITH posted_lines AS (
                SELECT vi.category_id,
                       COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) AS posted_spent
                FROM voucher_items vi
                JOIN expense_vouchers ev ON ev.voucher_id = vi.voucher_id
                WHERE ev.status = 'POSTED'
            """);
        List<Object> params = new ArrayList<>();
        if (memberOnly) {
            sql.append(" AND ev.created_by = ?");
            params.add(actor.userId());
        }
        sql.append("""
                GROUP BY vi.category_id
            )
            SELECT c.category_id, c.category_code, c.category_name, c.monthly_budget, c.is_active, c.created_at,
                   COALESCE(pl.posted_spent, 0.00) AS posted_spent
            FROM categories c
            LEFT JOIN posted_lines pl ON pl.category_id = c.category_id
            WHERE 1=1
            """);
        if (!includeInactive) {
            sql.append(" AND c.is_active = TRUE");
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(c.category_code) LIKE ? OR LOWER(c.category_name) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY c.is_active DESC, c.category_name ASC");

        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = mapCategory(rs);
                    BigDecimal budget = rs.getBigDecimal("monthly_budget");
                    BigDecimal spent = rs.getBigDecimal("posted_spent");
                    m.put("postedSpent", spent);
                    m.put("remainingBudget", budget.subtract(spent));
                    rows.add(m);
                }
            }
        }
        return rows;
    }

    public Map<String, Object> createCategory(SessionUser actor, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "create category");
        String code = JsonUtil.reqStr(body, "categoryCode").toUpperCase();
        String name = JsonUtil.reqStr(body, "categoryName");
        BigDecimal budget = JsonUtil.optDecimal(body, "monthlyBudget", BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP);
        if (budget.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("monthlyBudget must be >= 0.00.");
        }

        String sql = "INSERT INTO categories (category_code, category_name, monthly_budget) VALUES (?, ?, ?) RETURNING category_id";
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, code);
                ps.setString(2, name);
                ps.setBigDecimal(3, budget);
                int id;
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getInt("category_id");
                }
                auth.recordAudit(conn, actor.userId(), "CREATE_CATEGORY", "categories", id,
                        "Created category " + code + " (" + name + ") budget PHP " + budget);
                conn.commit();
                return getCategoryById(id);
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictException("Category code or name already exists.");
                }
                throw e;
            }
        }
    }

    public Map<String, Object> updateCategory(SessionUser actor, int categoryId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "update category");
        Map<String, Object> existing = getCategoryById(categoryId);

        String code = body.containsKey("categoryCode") ? JsonUtil.reqStr(body, "categoryCode").toUpperCase()
                : (String) existing.get("categoryCode");
        String name = body.containsKey("categoryName") ? JsonUtil.reqStr(body, "categoryName")
                : (String) existing.get("categoryName");
        BigDecimal budget = body.containsKey("monthlyBudget")
                ? JsonUtil.reqDecimal(body, "monthlyBudget").setScale(2, RoundingMode.HALF_UP)
                : (BigDecimal) existing.get("monthlyBudget");
        boolean isActive = body.containsKey("isActive")
                ? JsonUtil.optBool(body, "isActive", true)
                : (Boolean) existing.get("isActive");

        if (budget.compareTo(BigDecimal.ZERO) < 0) {
            throw new IllegalArgumentException("monthlyBudget must be >= 0.00.");
        }

        String sql = "UPDATE categories SET category_code = ?, category_name = ?, monthly_budget = ?, is_active = ? WHERE category_id = ?";
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, code);
                ps.setString(2, name);
                ps.setBigDecimal(3, budget);
                ps.setBoolean(4, isActive);
                ps.setInt(5, categoryId);
                ps.executeUpdate();
                auth.recordAudit(conn, actor.userId(), "UPDATE_CATEGORY", "categories", categoryId,
                        "Updated category " + code + " (budget=" + budget + ", active=" + isActive + ")");
                conn.commit();
                return getCategoryById(categoryId);
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictException("Category code or name already exists.");
                }
                throw e;
            }
        }
    }

    private Map<String, Object> getCategoryById(int id) throws SQLException {
        String sql = "SELECT category_id, category_code, category_name, monthly_budget, is_active, created_at FROM categories WHERE category_id = ?";
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new NotFoundException("Category not found: " + id);
                return mapCategory(rs);
            }
        }
    }

    private Map<String, Object> mapCategory(ResultSet rs) throws SQLException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("categoryId", rs.getInt("category_id"));
        m.put("categoryCode", rs.getString("category_code"));
        m.put("categoryName", rs.getString("category_name"));
        m.put("monthlyBudget", rs.getBigDecimal("monthly_budget"));
        m.put("isActive", rs.getBoolean("is_active"));
        return m;
    }

    // =========================================================================
    // EXPENSE VOUCHERS (Main Workflow: Draft, Atomic Post, Rollback, Concurrency)
    // =========================================================================
    public List<Map<String, Object>> listVouchers(SessionUser actor, String status, Integer walletId, String search) throws SQLException {
        StringBuilder sql = new StringBuilder("""
            SELECT ev.voucher_id, ev.voucher_no, ev.wallet_id, w.wallet_code, w.wallet_name,
                   ev.created_by, u.username AS created_by_username, u.full_name AS created_by_name,
                   ev.merchant_name, ev.expense_date, ev.status, ev.total_amount, ev.notes,
                   ev.posted_at, ev.created_at
            FROM expense_vouchers ev
            JOIN wallets w ON w.wallet_id = ev.wallet_id
            JOIN users u ON u.user_id = ev.created_by
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (actor != null && "MEMBER".equals(actor.role())) {
            sql.append(" AND ev.created_by = ?");
            params.add(actor.userId());
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND ev.status = ?");
            params.add(status.trim().toUpperCase());
        }
        if (walletId != null) {
            sql.append(" AND ev.wallet_id = ?");
            params.add(walletId);
        }
        if (search != null && !search.isBlank()) {
            sql.append(" AND (LOWER(ev.voucher_no) LIKE ? OR LOWER(ev.merchant_name) LIKE ? OR LOWER(COALESCE(ev.notes,'')) LIKE ?)");
            String like = "%" + search.trim().toLowerCase() + "%";
            params.add(like);
            params.add(like);
            params.add(like);
        }
        sql.append(" ORDER BY ev.expense_date DESC, ev.voucher_id DESC");

        List<Map<String, Object>> vouchers = new ArrayList<>();
        Map<Integer, List<Map<String, Object>>> itemsByVoucher = new HashMap<>();

        try (Connection conn = db.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                bindParams(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int vid = rs.getInt("voucher_id");
                        Map<String, Object> v = new LinkedHashMap<>();
                        v.put("voucherId", vid);
                        v.put("voucherNo", rs.getString("voucher_no"));
                        v.put("walletId", rs.getInt("wallet_id"));
                        v.put("walletCode", rs.getString("wallet_code"));
                        v.put("walletName", rs.getString("wallet_name"));
                        v.put("createdBy", rs.getString("created_by_username"));
                        v.put("createdByName", rs.getString("created_by_name"));
                        v.put("merchantName", rs.getString("merchant_name"));
                        v.put("expenseDate", rs.getDate("expense_date").toString());
                        v.put("status", rs.getString("status"));
                        v.put("totalAmount", rs.getBigDecimal("total_amount"));
                        v.put("notes", rs.getString("notes"));
                        Timestamp posted = rs.getTimestamp("posted_at");
                        v.put("postedAt", posted == null ? null : posted.toString());
                        v.put("createdAt", rs.getTimestamp("created_at").toString());
                        List<Map<String, Object>> itemList = new ArrayList<>();
                        v.put("items", itemList);
                        itemsByVoucher.put(vid, itemList);
                        vouchers.add(v);
                    }
                }
            }

            if (!itemsByVoucher.isEmpty()) {
                String itemSql = """
                    SELECT vi.item_id, vi.voucher_id, vi.category_id, c.category_code, c.category_name,
                           vi.item_description, vi.quantity, vi.unit_price,
                           (vi.quantity * vi.unit_price) AS line_total
                    FROM voucher_items vi
                    JOIN categories c ON c.category_id = vi.category_id
                    ORDER BY vi.item_id ASC
                    """;
                try (PreparedStatement ps = conn.prepareStatement(itemSql);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<Map<String, Object>> target = itemsByVoucher.get(rs.getInt("voucher_id"));
                        if (target != null) {
                            Map<String, Object> item = new LinkedHashMap<>();
                            item.put("itemId", rs.getInt("item_id"));
                            item.put("categoryId", rs.getInt("category_id"));
                            item.put("categoryCode", rs.getString("category_code"));
                            item.put("categoryName", rs.getString("category_name"));
                            item.put("itemDescription", rs.getString("item_description"));
                            item.put("quantity", rs.getInt("quantity"));
                            item.put("unitPrice", rs.getBigDecimal("unit_price"));
                            item.put("lineTotal", rs.getBigDecimal("line_total"));
                            target.add(item);
                        }
                    }
                }
            }
        }
        return vouchers;
    }

    private record LineItemInput(int categoryId, String description, int quantity, BigDecimal unitPrice) {
        BigDecimal lineTotal() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP);
        }
    }

    @SuppressWarnings("unchecked")
    private List<LineItemInput> parseItems(Map<String, Object> body) {
        Object raw = body.get("items");
        if (!(raw instanceof List<?> list) || list.isEmpty()) {
            throw new IllegalArgumentException("At least one expense line item is required.");
        }
        List<LineItemInput> parsed = new ArrayList<>();
        for (Object obj : list) {
            if (!(obj instanceof Map<?, ?> mObj)) {
                throw new IllegalArgumentException("Invalid line item format.");
            }
            Map<String, Object> itemMap = (Map<String, Object>) mObj;
            int categoryId = JsonUtil.reqInt(itemMap, "categoryId");
            String desc = JsonUtil.reqStr(itemMap, "itemDescription");
            int qty = JsonUtil.optInt(itemMap, "quantity", 1);
            BigDecimal price = JsonUtil.reqDecimal(itemMap, "unitPrice").setScale(2, RoundingMode.HALF_UP);
            if (qty <= 0) throw new IllegalArgumentException("Item quantity must be > 0.");
            if (price.compareTo(BigDecimal.ZERO) <= 0) throw new IllegalArgumentException("Item unitPrice must be > 0.00.");
            parsed.add(new LineItemInput(categoryId, desc, qty, price));
        }
        return parsed;
    }

    /**
     * Creates an expense voucher either as DRAFT (no wallet deduction) or immediately POSTED
     * in a single ACID transaction with SELECT ... FOR UPDATE row locking and rollback protection.
     */
    public Map<String, Object> createVoucher(SessionUser actor, Map<String, Object> body) throws SQLException {
        int walletId = JsonUtil.reqInt(body, "walletId");
        String merchantName = JsonUtil.reqStr(body, "merchantName");
        LocalDate expenseDate = body.containsKey("expenseDate") && JsonUtil.str(body, "expenseDate") != null
                ? LocalDate.parse(JsonUtil.str(body, "expenseDate")) : LocalDate.now();
        String notes = JsonUtil.str(body, "notes");
        boolean postNow = JsonUtil.optBool(body, "postNow", true);
        boolean simulateFailure = JsonUtil.optBool(body, "simulateFailure", false);
        int testDelayMs = Math.max(0, Math.min(3000, JsonUtil.optInt(body, "testDelayMs", 0)));
        List<LineItemInput> items = parseItems(body);

        BigDecimal totalAmount = BigDecimal.ZERO;
        for (LineItemInput item : items) {
            totalAmount = totalAmount.add(item.lineTotal());
        }
        totalAmount = totalAmount.setScale(2, RoundingMode.HALF_UP);

        String voucherNo = "EXP-" + expenseDate.format(DateTimeFormatter.BASIC_ISO_DATE) + "-" +
                String.format("%04d", (int) (Math.random() * 9000) + 1000) + "-" +
                (System.nanoTime() % 1000);

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Validate active categories
                validateCategoriesActive(conn, items);

                String walletCode;
                BigDecimal currentBalance;
                if (postNow) {
                    // CONCURRENCY CONTROL: Lock target wallet row until COMMIT or ROLLBACK
                    String lockSql = "SELECT wallet_code, balance, is_active FROM wallets WHERE wallet_id = ? FOR UPDATE";
                    try (PreparedStatement ps = conn.prepareStatement(lockSql)) {
                        ps.setInt(1, walletId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                            if (!rs.getBoolean("is_active")) {
                                throw new ConflictException("Wallet is inactive and cannot be charged.");
                            }
                            walletCode = rs.getString("wallet_code");
                            currentBalance = rs.getBigDecimal("balance");
                        }
                    }

                    // Optional small delay strictly for live classroom concurrency demonstrations
                    if (testDelayMs > 0) {
                        try { Thread.sleep(testDelayMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                    }

                    if (currentBalance.compareTo(totalAmount) < 0) {
                        throw new ConflictException(
                                "Insufficient wallet balance in " + walletCode +
                                ". Available: PHP " + currentBalance + ", Required: PHP " + totalAmount);
                    }
                } else {
                    String checkSql = "SELECT wallet_code, is_active FROM wallets WHERE wallet_id = ?";
                    try (PreparedStatement ps = conn.prepareStatement(checkSql)) {
                        ps.setInt(1, walletId);
                        try (ResultSet rs = ps.executeQuery()) {
                            if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                            if (!rs.getBoolean("is_active")) {
                                throw new ConflictException("Wallet is inactive.");
                            }
                            walletCode = rs.getString("wallet_code");
                        }
                    }
                }

                // Step 1: Insert expense_vouchers header
                String status = postNow ? "POSTED" : "DRAFT";
                int voucherId;
                String insVoucher = """
                    INSERT INTO expense_vouchers
                        (voucher_no, wallet_id, created_by, merchant_name, expense_date, status, total_amount, notes, posted_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    RETURNING voucher_id
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insVoucher)) {
                    ps.setString(1, voucherNo);
                    ps.setInt(2, walletId);
                    ps.setInt(3, actor.userId());
                    ps.setString(4, merchantName);
                    ps.setDate(5, java.sql.Date.valueOf(expenseDate));
                    ps.setString(6, status);
                    ps.setBigDecimal(7, totalAmount);
                    ps.setString(8, notes);
                    if (postNow) ps.setTimestamp(9, new Timestamp(System.currentTimeMillis()));
                    else ps.setNull(9, Types.TIMESTAMP);
                    try (ResultSet rs = ps.executeQuery()) {
                        rs.next();
                        voucherId = rs.getInt("voucher_id");
                    }
                }

                // Step 2: Insert voucher_items line items
                String insItem = """
                    INSERT INTO voucher_items (voucher_id, category_id, item_description, quantity, unit_price)
                    VALUES (?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insItem)) {
                    for (LineItemInput item : items) {
                        ps.setInt(1, voucherId);
                        ps.setInt(2, item.categoryId());
                        ps.setString(3, item.description());
                        ps.setInt(4, item.quantity());
                        ps.setBigDecimal(5, item.unitPrice());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                // Controlled rollback verification hook (TC-06): fail AFTER header & line items are written
                if (postNow && simulateFailure) {
                    throw new SQLException("Simulated mid-transaction failure after inserting voucher header and line items (TC-06 rollback test).");
                }

                // Step 3 & 4 (only when posting): Deduct wallet balance & write audit trail
                if (postNow) {
                    String updWallet = "UPDATE wallets SET balance = balance - ?, updated_at = CURRENT_TIMESTAMP WHERE wallet_id = ?";
                    try (PreparedStatement ps = conn.prepareStatement(updWallet)) {
                        ps.setBigDecimal(1, totalAmount);
                        ps.setInt(2, walletId);
                        ps.executeUpdate();
                    }

                    auth.recordAudit(conn, actor.userId(), "POST_EXPENSE", "expense_vouchers", voucherId,
                            "Posted voucher " + voucherNo + " at " + merchantName +
                            " for PHP " + totalAmount + " from wallet " + walletCode);
                } else {
                    auth.recordAudit(conn, actor.userId(), "CREATE_DRAFT", "expense_vouchers", voucherId,
                            "Saved draft voucher " + voucherNo + " at " + merchantName +
                            " for PHP " + totalAmount + " on wallet " + walletCode);
                }

                conn.commit();
                return getVoucherById(voucherId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    /**
     * Posts an existing DRAFT voucher atomically with row-level wallet locking.
     */
    public Map<String, Object> postDraftVoucher(SessionUser actor, int voucherId, Map<String, Object> body) throws SQLException {
        boolean simulateFailure = JsonUtil.optBool(body, "simulateFailure", false);
        int testDelayMs = Math.max(0, Math.min(3000, JsonUtil.optInt(body, "testDelayMs", 0)));

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Lock voucher row
                String vSql = "SELECT voucher_no, wallet_id, created_by, merchant_name, status, total_amount FROM expense_vouchers WHERE voucher_id = ? FOR UPDATE";
                String voucherNo, merchantName, status;
                int walletId;
                BigDecimal totalAmount;
                try (PreparedStatement ps = conn.prepareStatement(vSql)) {
                    ps.setInt(1, voucherId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Voucher not found: " + voucherId);
                        if ("MEMBER".equals(actor.role()) && rs.getInt("created_by") != actor.userId()) {
                            throw new ForbiddenException("Members can only post their own draft vouchers.");
                        }
                        voucherNo = rs.getString("voucher_no");
                        walletId = rs.getInt("wallet_id");
                        merchantName = rs.getString("merchant_name");
                        status = rs.getString("status");
                        totalAmount = rs.getBigDecimal("total_amount");
                    }
                }
                if (!"DRAFT".equals(status)) {
                    throw new ConflictException("Voucher " + voucherNo + " is already POSTED.");
                }

                // Lock wallet row
                String wSql = "SELECT wallet_code, balance, is_active FROM wallets WHERE wallet_id = ? FOR UPDATE";
                String walletCode;
                BigDecimal balance;
                try (PreparedStatement ps = conn.prepareStatement(wSql)) {
                    ps.setInt(1, walletId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                        if (!rs.getBoolean("is_active")) throw new ConflictException("Wallet is inactive.");
                        walletCode = rs.getString("wallet_code");
                        balance = rs.getBigDecimal("balance");
                    }
                }

                if (testDelayMs > 0) {
                    try { Thread.sleep(testDelayMs); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
                }

                if (balance.compareTo(totalAmount) < 0) {
                    throw new ConflictException("Insufficient wallet balance in " + walletCode +
                            ". Available: PHP " + balance + ", Required: PHP " + totalAmount);
                }

                String updVoucher = "UPDATE expense_vouchers SET status = 'POSTED', posted_at = CURRENT_TIMESTAMP WHERE voucher_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(updVoucher)) {
                    ps.setInt(1, voucherId);
                    ps.executeUpdate();
                }

                if (simulateFailure) {
                    throw new SQLException("Simulated mid-transaction failure after updating voucher status (rollback test).");
                }

                String updWallet = "UPDATE wallets SET balance = balance - ?, updated_at = CURRENT_TIMESTAMP WHERE wallet_id = ?";
                try (PreparedStatement ps = conn.prepareStatement(updWallet)) {
                    ps.setBigDecimal(1, totalAmount);
                    ps.setInt(2, walletId);
                    ps.executeUpdate();
                }

                auth.recordAudit(conn, actor.userId(), "POST_EXPENSE", "expense_vouchers", voucherId,
                        "Posted draft voucher " + voucherNo + " at " + merchantName +
                        " for PHP " + totalAmount + " from wallet " + walletCode);
                conn.commit();
                return getVoucherById(voucherId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> updateDraftVoucher(SessionUser actor, int voucherId, Map<String, Object> body) throws SQLException {
        int walletId = JsonUtil.reqInt(body, "walletId");
        String merchantName = JsonUtil.reqStr(body, "merchantName");
        LocalDate expenseDate = body.containsKey("expenseDate") && JsonUtil.str(body, "expenseDate") != null
                ? LocalDate.parse(JsonUtil.str(body, "expenseDate")) : LocalDate.now();
        String notes = JsonUtil.str(body, "notes");
        List<LineItemInput> items = parseItems(body);

        BigDecimal totalAmount = BigDecimal.ZERO;
        for (LineItemInput item : items) {
            totalAmount = totalAmount.add(item.lineTotal());
        }
        totalAmount = totalAmount.setScale(2, RoundingMode.HALF_UP);

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String check = "SELECT voucher_no, created_by, status FROM expense_vouchers WHERE voucher_id = ? FOR UPDATE";
                String voucherNo;
                try (PreparedStatement ps = conn.prepareStatement(check)) {
                    ps.setInt(1, voucherId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Voucher not found: " + voucherId);
                        if ("MEMBER".equals(actor.role()) && rs.getInt("created_by") != actor.userId()) {
                            throw new ForbiddenException("Members can only edit their own draft vouchers.");
                        }
                        if (!"DRAFT".equals(rs.getString("status"))) {
                            throw new ConflictException("Posted vouchers cannot be modified to preserve financial integrity.");
                        }
                        voucherNo = rs.getString("voucher_no");
                    }
                }

                validateCategoriesActive(conn, items);
                try (PreparedStatement ps = conn.prepareStatement("SELECT is_active FROM wallets WHERE wallet_id = ?")) {
                    ps.setInt(1, walletId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Wallet not found: " + walletId);
                        if (!rs.getBoolean("is_active")) throw new ConflictException("Wallet is inactive.");
                    }
                }

                String updHeader = """
                    UPDATE expense_vouchers
                    SET wallet_id = ?, merchant_name = ?, expense_date = ?, total_amount = ?, notes = ?
                    WHERE voucher_id = ?
                    """;
                try (PreparedStatement ps = conn.prepareStatement(updHeader)) {
                    ps.setInt(1, walletId);
                    ps.setString(2, merchantName);
                    ps.setDate(3, java.sql.Date.valueOf(expenseDate));
                    ps.setBigDecimal(4, totalAmount);
                    ps.setString(5, notes);
                    ps.setInt(6, voucherId);
                    ps.executeUpdate();
                }

                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM voucher_items WHERE voucher_id = ?")) {
                    ps.setInt(1, voucherId);
                    ps.executeUpdate();
                }

                String insItem = """
                    INSERT INTO voucher_items (voucher_id, category_id, item_description, quantity, unit_price)
                    VALUES (?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement ps = conn.prepareStatement(insItem)) {
                    for (LineItemInput item : items) {
                        ps.setInt(1, voucherId);
                        ps.setInt(2, item.categoryId());
                        ps.setString(3, item.description());
                        ps.setInt(4, item.quantity());
                        ps.setBigDecimal(5, item.unitPrice());
                        ps.addBatch();
                    }
                    ps.executeBatch();
                }

                auth.recordAudit(conn, actor.userId(), "UPDATE_DRAFT", "expense_vouchers", voucherId,
                        "Updated draft voucher " + voucherNo + " (merchant=" + merchantName + ", total=PHP " + totalAmount + ")");
                conn.commit();
                return getVoucherById(voucherId);
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public void deleteDraftVoucher(SessionUser actor, int voucherId) throws SQLException {
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String check = "SELECT voucher_no, created_by, status FROM expense_vouchers WHERE voucher_id = ? FOR UPDATE";
                String voucherNo;
                try (PreparedStatement ps = conn.prepareStatement(check)) {
                    ps.setInt(1, voucherId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("Voucher not found: " + voucherId);
                        if ("MEMBER".equals(actor.role()) && rs.getInt("created_by") != actor.userId()) {
                            throw new ForbiddenException("Members can only delete their own draft vouchers.");
                        }
                        if (!"DRAFT".equals(rs.getString("status"))) {
                            throw new ConflictException("Posted vouchers cannot be deleted to preserve financial integrity.");
                        }
                        voucherNo = rs.getString("voucher_no");
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("DELETE FROM expense_vouchers WHERE voucher_id = ?")) {
                    ps.setInt(1, voucherId);
                    ps.executeUpdate();
                }
                auth.recordAudit(conn, actor.userId(), "DELETE_DRAFT", "expense_vouchers", voucherId,
                        "Deleted draft voucher " + voucherNo);
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> getVoucherById(int voucherId) throws SQLException {
        List<Map<String, Object>> all = listVouchers(null, null, null, null);
        for (Map<String, Object> v : all) {
            if (Integer.valueOf(voucherId).equals(v.get("voucherId"))) return v;
        }
        throw new NotFoundException("Voucher not found: " + voucherId);
    }

    private void validateCategoriesActive(Connection conn, List<LineItemInput> items) throws SQLException {
        String sql = "SELECT is_active FROM categories WHERE category_id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (LineItemInput item : items) {
                ps.setInt(1, item.categoryId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new NotFoundException("Category not found: " + item.categoryId());
                    if (!rs.getBoolean("is_active")) {
                        throw new ConflictException("Category ID " + item.categoryId() + " is inactive.");
                    }
                }
            }
        }
    }

    // =========================================================================
    // REPORTS (OWNER ONLY - Server-Side Role Enforced!)
    // =========================================================================
    public Map<String, Object> getDetailedReport(SessionUser actor, LocalDate from, LocalDate to,
                                                 Integer walletId, Integer categoryId) throws SQLException {
        auth.requireOwner(actor, "generate detailed report");
        StringBuilder sql = new StringBuilder("""
            SELECT ev.voucher_id, ev.voucher_no, ev.expense_date, ev.merchant_name, ev.status,
                   w.wallet_code, w.wallet_name, u.username AS posted_by, u.full_name AS posted_by_name,
                   c.category_code, c.category_name, vi.item_description,
                   vi.quantity, vi.unit_price, (vi.quantity * vi.unit_price) AS line_total
            FROM expense_vouchers ev
            JOIN voucher_items vi ON vi.voucher_id = ev.voucher_id
            JOIN wallets w ON w.wallet_id = ev.wallet_id
            JOIN categories c ON c.category_id = vi.category_id
            JOIN users u ON u.user_id = ev.created_by
            WHERE ev.status = 'POSTED'
              AND ev.expense_date BETWEEN ? AND ?
            """);
        List<Object> params = new ArrayList<>();
        params.add(java.sql.Date.valueOf(from));
        params.add(java.sql.Date.valueOf(to));

        if (walletId != null) {
            sql.append(" AND ev.wallet_id = ?");
            params.add(walletId);
        }
        if (categoryId != null) {
            sql.append(" AND vi.category_id = ?");
            params.add(categoryId);
        }
        sql.append(" ORDER BY ev.expense_date DESC, ev.voucher_no DESC, vi.item_id ASC");

        List<Map<String, Object>> rows = new ArrayList<>();
        BigDecimal grandTotal = BigDecimal.ZERO;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    BigDecimal lt = rs.getBigDecimal("line_total");
                    grandTotal = grandTotal.add(lt);
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("voucherNo", rs.getString("voucher_no"));
                    r.put("expenseDate", rs.getDate("expense_date").toString());
                    r.put("merchantName", rs.getString("merchant_name"));
                    r.put("walletCode", rs.getString("wallet_code"));
                    r.put("walletName", rs.getString("wallet_name"));
                    r.put("categoryCode", rs.getString("category_code"));
                    r.put("categoryName", rs.getString("category_name"));
                    r.put("itemDescription", rs.getString("item_description"));
                    r.put("quantity", rs.getInt("quantity"));
                    r.put("unitPrice", rs.getBigDecimal("unit_price"));
                    r.put("lineTotal", lt);
                    r.put("postedBy", rs.getString("posted_by"));
                    r.put("postedByName", rs.getString("posted_by_name"));
                    rows.add(r);
                }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", from.toString());
        result.put("to", to.toString());
        result.put("recordCount", rows.size());
        result.put("grandTotal", grandTotal.setScale(2, RoundingMode.HALF_UP));
        result.put("rows", rows);
        return result;
    }

    public Map<String, Object> getSummaryReport(SessionUser actor, LocalDate from, LocalDate to) throws SQLException {
        auth.requireOwner(actor, "generate summary report");
        List<Map<String, Object>> byCategory = new ArrayList<>();
        List<Map<String, Object>> byWallet = new ArrayList<>();
        BigDecimal totalPosted = BigDecimal.ZERO;
        int excludedDraftCount = 0;
        BigDecimal excludedDraftTotal = BigDecimal.ZERO;

        try (Connection conn = db.getConnection()) {
            // Grouped by category (POSTED only - excludes DRAFT and out-of-range vouchers via CTE!)
            String catSql = """
                WITH posted_lines AS (
                    SELECT vi.category_id, vi.voucher_id, vi.item_id,
                           (vi.quantity * vi.unit_price) AS line_total
                    FROM voucher_items vi
                    JOIN expense_vouchers ev ON ev.voucher_id = vi.voucher_id
                    WHERE ev.status = 'POSTED'
                      AND ev.expense_date BETWEEN ? AND ?
                )
                SELECT c.category_id, c.category_code, c.category_name, c.monthly_budget,
                       COUNT(DISTINCT pl.voucher_id) AS voucher_count,
                       COUNT(pl.item_id) AS item_count,
                       COALESCE(SUM(pl.line_total), 0.00) AS total_spent
                FROM categories c
                LEFT JOIN posted_lines pl ON pl.category_id = c.category_id
                WHERE c.is_active = TRUE
                GROUP BY c.category_id, c.category_code, c.category_name, c.monthly_budget
                ORDER BY total_spent DESC, c.category_name ASC
                """;
            try (PreparedStatement ps = conn.prepareStatement(catSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        BigDecimal spent = rs.getBigDecimal("total_spent");
                        BigDecimal budget = rs.getBigDecimal("monthly_budget");
                        totalPosted = totalPosted.add(spent);
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("categoryId", rs.getInt("category_id"));
                        row.put("categoryCode", rs.getString("category_code"));
                        row.put("categoryName", rs.getString("category_name"));
                        row.put("monthlyBudget", budget);
                        row.put("voucherCount", rs.getInt("voucher_count"));
                        row.put("itemCount", rs.getInt("item_count"));
                        row.put("totalSpent", spent);
                        row.put("remainingBudget", budget.subtract(spent));
                        byCategory.add(row);
                    }
                }
            }

            // Grouped by wallet (POSTED only)
            String walSql = """
                SELECT w.wallet_id, w.wallet_code, w.wallet_name, w.wallet_type, w.balance,
                       COUNT(ev.voucher_id) AS voucher_count,
                       COALESCE(SUM(ev.total_amount), 0.00) AS total_spent
                FROM wallets w
                LEFT JOIN expense_vouchers ev
                       ON ev.wallet_id = w.wallet_id
                      AND ev.status = 'POSTED'
                      AND ev.expense_date BETWEEN ? AND ?
                WHERE w.is_active = TRUE
                GROUP BY w.wallet_id, w.wallet_code, w.wallet_name, w.wallet_type, w.balance
                ORDER BY total_spent DESC, w.wallet_code ASC
                """;
            try (PreparedStatement ps = conn.prepareStatement(walSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("walletId", rs.getInt("wallet_id"));
                        row.put("walletCode", rs.getString("wallet_code"));
                        row.put("walletName", rs.getString("wallet_name"));
                        row.put("walletType", rs.getString("wallet_type"));
                        row.put("currentBalance", rs.getBigDecimal("balance"));
                        row.put("voucherCount", rs.getInt("voucher_count"));
                        row.put("totalSpent", rs.getBigDecimal("total_spent"));
                        byWallet.add(row);
                    }
                }
            }

            // Excluded drafts metadata (helps verify drafts are never counted in posted totals)
            String draftSql = """
                SELECT COUNT(*) AS cnt, COALESCE(SUM(total_amount), 0.00) AS total
                FROM expense_vouchers
                WHERE status = 'DRAFT' AND expense_date BETWEEN ? AND ?
                """;
            try (PreparedStatement ps = conn.prepareStatement(draftSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        excludedDraftCount = rs.getInt("cnt");
                        excludedDraftTotal = rs.getBigDecimal("total");
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("totalPostedSpent", totalPosted.setScale(2, RoundingMode.HALF_UP));
        out.put("excludedDraftCount", excludedDraftCount);
        out.put("excludedDraftTotal", excludedDraftTotal);
        out.put("byCategory", byCategory);
        out.put("byWallet", byWallet);
        return out;
    }

    public Map<String, Object> getExceptionReport(SessionUser actor, LocalDate from, LocalDate to) throws SQLException {
        auth.requireOwner(actor, "generate exception report");
        List<Map<String, Object>> lowBalanceWallets = new ArrayList<>();
        List<Map<String, Object>> overBudgetCategories = new ArrayList<>();

        try (Connection conn = db.getConnection()) {
            // Exception 1: Active wallets at or below their low_balance_threshold
            String lowSql = """
                SELECT wallet_id, wallet_code, wallet_name, wallet_type, balance, low_balance_threshold,
                       (low_balance_threshold - balance) AS shortfall
                FROM wallets
                WHERE is_active = TRUE AND balance <= low_balance_threshold
                ORDER BY balance ASC, wallet_code ASC
                """;
            try (PreparedStatement ps = conn.prepareStatement(lowSql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("walletId", rs.getInt("wallet_id"));
                    r.put("walletCode", rs.getString("wallet_code"));
                    r.put("walletName", rs.getString("wallet_name"));
                    r.put("walletType", rs.getString("wallet_type"));
                    r.put("balance", rs.getBigDecimal("balance"));
                    r.put("lowBalanceThreshold", rs.getBigDecimal("low_balance_threshold"));
                    r.put("shortfall", rs.getBigDecimal("shortfall"));
                    lowBalanceWallets.add(r);
                }
            }

            // Exception 2: Active categories where posted spending >= monthly_budget (budget > 0)
            String overSql = """
                SELECT c.category_id, c.category_code, c.category_name, c.monthly_budget,
                       COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) AS total_spent
                FROM categories c
                JOIN voucher_items vi ON vi.category_id = c.category_id
                JOIN expense_vouchers ev ON ev.voucher_id = vi.voucher_id
                WHERE c.is_active = TRUE
                  AND c.monthly_budget > 0
                  AND ev.status = 'POSTED'
                  AND ev.expense_date BETWEEN ? AND ?
                GROUP BY c.category_id, c.category_code, c.category_name, c.monthly_budget
                HAVING COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) >= c.monthly_budget
                ORDER BY (COALESCE(SUM(vi.quantity * vi.unit_price), 0.00) - c.monthly_budget) DESC
                """;
            try (PreparedStatement ps = conn.prepareStatement(overSql)) {
                ps.setDate(1, java.sql.Date.valueOf(from));
                ps.setDate(2, java.sql.Date.valueOf(to));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        BigDecimal budget = rs.getBigDecimal("monthly_budget");
                        BigDecimal spent = rs.getBigDecimal("total_spent");
                        Map<String, Object> r = new LinkedHashMap<>();
                        r.put("categoryId", rs.getInt("category_id"));
                        r.put("categoryCode", rs.getString("category_code"));
                        r.put("categoryName", rs.getString("category_name"));
                        r.put("monthlyBudget", budget);
                        r.put("totalSpent", spent);
                        r.put("overBy", spent.subtract(budget));
                        overBudgetCategories.add(r);
                    }
                }
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("from", from.toString());
        out.put("to", to.toString());
        out.put("lowBalanceWallets", lowBalanceWallets);
        out.put("overBudgetCategories", overBudgetCategories);
        return out;
    }

    // =========================================================================
    // ACCOUNTS (Netflix-Style Login Profiles, Character Picker, Upload & Delete)
    // =========================================================================
    public List<Map<String, Object>> listLoginProfiles() throws SQLException {
        String sql = """
            SELECT a.account_id, u.user_id, u.username, a.display_name, u.role,
                   a.avatar_key, a.custom_avatar_path
            FROM accounts a
            JOIN users u ON u.user_id = a.user_id
            WHERE u.is_active = TRUE
              AND a.account_status = 'ACTIVE'
              AND a.show_on_login = TRUE
            ORDER BY CASE WHEN u.role = 'OWNER' THEN 0 ELSE 1 END, a.account_id ASC
            """;
        List<Map<String, Object>> profiles = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("accountId", rs.getInt("account_id"));
                m.put("userId", rs.getInt("user_id"));
                m.put("username", rs.getString("username"));
                m.put("displayName", rs.getString("display_name"));
                m.put("role", rs.getString("role"));
                m.put("avatarKey", rs.getString("avatar_key"));
                m.put("customAvatarPath", rs.getString("custom_avatar_path"));
                profiles.add(m);
            }
        }
        return profiles;
    }

    public Map<String, Object> getAccountProfile(int userId) throws SQLException {
        String sql = """
            SELECT a.account_id, u.user_id, u.username, u.full_name, u.role, u.is_active,
                   COALESCE(a.display_name, u.full_name) AS display_name,
                   COALESCE(a.avatar_key, 'nerd') AS avatar_key,
                   a.custom_avatar_path,
                   COALESCE(a.show_on_login, TRUE) AS show_on_login,
                   COALESCE(a.account_status, 'ACTIVE') AS account_status
            FROM users u
            LEFT JOIN accounts a ON a.user_id = u.user_id
            WHERE u.user_id = ?
            """;
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new NotFoundException("Account not found for user: " + userId);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("accountId", rs.getObject("account_id"));
                m.put("userId", rs.getInt("user_id"));
                m.put("username", rs.getString("username"));
                m.put("fullName", rs.getString("full_name"));
                m.put("displayName", rs.getString("display_name"));
                m.put("role", rs.getString("role"));
                m.put("avatarKey", rs.getString("avatar_key"));
                m.put("customAvatarPath", rs.getString("custom_avatar_path"));
                m.put("showOnLogin", rs.getBoolean("show_on_login"));
                m.put("accountStatus", rs.getString("account_status"));
                return m;
            }
        }
    }

    public Map<String, Object> updateMyAccount(SessionUser actor, Map<String, Object> body) throws SQLException {
        Map<String, Object> cur = getAccountProfile(actor.userId());
        String displayName = body.containsKey("displayName") && JsonUtil.str(body, "displayName") != null && !JsonUtil.str(body, "displayName").isEmpty()
                ? JsonUtil.str(body, "displayName")
                : String.valueOf(cur.get("displayName"));
        String avatarKey = body.containsKey("avatarKey")
                ? JsonUtil.reqStr(body, "avatarKey").toLowerCase()
                : String.valueOf(cur.get("avatarKey"));
        boolean showOnLogin = body.containsKey("showOnLogin")
                ? JsonUtil.optBool(body, "showOnLogin", true)
                : Boolean.TRUE.equals(cur.get("showOnLogin"));

        if (!VALID_AVATARS.contains(avatarKey)) {
            throw new IllegalArgumentException("Invalid avatarKey. Allowed: nerd, pizza, suncat, ghost, eepy, dum, custom.");
        }

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String upsert = """
                    INSERT INTO accounts (user_id, display_name, avatar_key, show_on_login, account_status, updated_at)
                    VALUES (?, ?, ?, ?, 'ACTIVE', CURRENT_TIMESTAMP)
                    ON CONFLICT (user_id) DO UPDATE
                    SET display_name = EXCLUDED.display_name,
                        avatar_key = EXCLUDED.avatar_key,
                        show_on_login = EXCLUDED.show_on_login,
                        updated_at = CURRENT_TIMESTAMP
                    """;
                try (PreparedStatement ps = conn.prepareStatement(upsert)) {
                    ps.setInt(1, actor.userId());
                    ps.setString(2, displayName);
                    ps.setString(3, avatarKey);
                    ps.setBoolean(4, showOnLogin);
                    ps.executeUpdate();
                }
                if (body.containsKey("displayName") && JsonUtil.str(body, "displayName") != null && !JsonUtil.str(body, "displayName").isEmpty()) {
                    try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET full_name = ? WHERE user_id = ?")) {
                        ps.setString(1, displayName);
                        ps.setInt(2, actor.userId());
                        ps.executeUpdate();
                    }
                }
                auth.recordAudit(conn, actor.userId(), "UPDATE_PROFILE", "accounts", actor.userId(),
                        "Updated profile for '" + actor.username() + "' (character=" + avatarKey + ", showOnLogin=" + showOnLogin + ")");
                conn.commit();
                return getAccountProfile(actor.userId());
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public Map<String, Object> uploadMyAvatar(SessionUser actor, Map<String, Object> body) throws SQLException, IOException {
        String dataUrl = JsonUtil.reqStr(body, "dataUrl");
        int comma = dataUrl.indexOf(',');
        if (comma < 0 || !dataUrl.startsWith("data:image/")) {
            throw new IllegalArgumentException("Invalid image format. Please upload a PNG, JPG, GIF, or WEBP image.");
        }
        String header = dataUrl.substring(5, comma).toLowerCase(); // e.g. image/png;base64
        String ext;
        if (header.startsWith("image/png")) ext = "png";
        else if (header.startsWith("image/jpeg") || header.startsWith("image/jpg")) ext = "jpg";
        else if (header.startsWith("image/gif")) ext = "gif";
        else if (header.startsWith("image/webp")) ext = "webp";
        else throw new IllegalArgumentException("Unsupported image type. Allowed: PNG, JPG, GIF, WEBP.");

        byte[] bytes = Base64.getDecoder().decode(dataUrl.substring(comma + 1));
        if (bytes.length == 0 || bytes.length > 2 * 1024 * 1024) {
            throw new IllegalArgumentException("Image file must be under 2 MB.");
        }

        Path uploadDir = Path.of("web", "assets", "uploads").toAbsolutePath().normalize();
        Files.createDirectories(uploadDir);
        String fileName = "avatar_" + actor.userId() + "_" + System.currentTimeMillis() + "." + ext;
        Files.write(uploadDir.resolve(fileName), bytes);
        String webPath = "/assets/uploads/" + fileName;

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String upsert = """
                    INSERT INTO accounts (user_id, display_name, avatar_key, custom_avatar_path, show_on_login, account_status, updated_at)
                    VALUES (?, ?, 'custom', ?, TRUE, 'ACTIVE', CURRENT_TIMESTAMP)
                    ON CONFLICT (user_id) DO UPDATE
                    SET avatar_key = 'custom',
                        custom_avatar_path = EXCLUDED.custom_avatar_path,
                        updated_at = CURRENT_TIMESTAMP
                    """;
                try (PreparedStatement ps = conn.prepareStatement(upsert)) {
                    ps.setInt(1, actor.userId());
                    ps.setString(2, actor.fullName());
                    ps.setString(3, webPath);
                    ps.executeUpdate();
                }
                auth.recordAudit(conn, actor.userId(), "UPLOAD_AVATAR", "accounts", actor.userId(),
                        "Uploaded custom character avatar: " + webPath);
                conn.commit();
                return getAccountProfile(actor.userId());
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public void deleteMyAccount(SessionUser actor) throws SQLException {
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if ("OWNER".equals(actor.role())) {
                    String cntSql = "SELECT COUNT(*) FROM users WHERE role = 'OWNER' AND is_active = TRUE AND user_id <> ?";
                    try (PreparedStatement ps = conn.prepareStatement(cntSql)) {
                        ps.setInt(1, actor.userId());
                        try (ResultSet rs = ps.executeQuery()) {
                            rs.next();
                            if (rs.getInt(1) == 0) {
                                throw new ConflictException("Cannot delete the last active OWNER account.");
                            }
                        }
                    }
                }
                try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET is_active = FALSE WHERE user_id = ?")) {
                    ps.setInt(1, actor.userId());
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE accounts SET account_status = 'DELETED', show_on_login = FALSE, updated_at = CURRENT_TIMESTAMP
                        WHERE user_id = ?
                        """)) {
                    ps.setInt(1, actor.userId());
                    ps.executeUpdate();
                }
                auth.recordAudit(conn, actor.userId(), "DELETE_ACCOUNT", "accounts", actor.userId(),
                        "User '" + actor.username() + "' deleted their own account");
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    // =========================================================================
    // GLOBAL EXPENSE SEARCH & DATE FINDER (e.g. "What days did I eat Jollibee?")
    // =========================================================================
    public Map<String, Object> searchExpenses(SessionUser actor, String q, Integer walletId, Integer categoryId,
                                              String status, LocalDate from, LocalDate to) throws SQLException {
        StringBuilder sql = new StringBuilder("""
            SELECT DISTINCT ev.voucher_id, ev.voucher_no, ev.expense_date, ev.merchant_name,
                   ev.status, ev.total_amount, ev.notes, w.wallet_id, w.wallet_code, w.wallet_name,
                   u.username AS created_by, u.full_name AS created_by_name
            FROM expense_vouchers ev
            JOIN wallets w ON w.wallet_id = ev.wallet_id
            JOIN users u ON u.user_id = ev.created_by
            LEFT JOIN voucher_items vi ON vi.voucher_id = ev.voucher_id
            LEFT JOIN categories c ON c.category_id = vi.category_id
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (actor != null && "MEMBER".equals(actor.role())) {
            sql.append(" AND ev.created_by = ?");
            params.add(actor.userId());
        }

        if (q != null && !q.isBlank()) {
            sql.append("""
                 AND (LOWER(ev.merchant_name) LIKE ?
                   OR LOWER(ev.voucher_no) LIKE ?
                   OR LOWER(COALESCE(ev.notes, '')) LIKE ?
                   OR LOWER(w.wallet_name) LIKE ?
                   OR LOWER(w.wallet_code) LIKE ?
                   OR LOWER(COALESCE(vi.item_description, '')) LIKE ?
                   OR LOWER(COALESCE(c.category_name, '')) LIKE ?)
                """);
            String like = "%" + q.trim().toLowerCase() + "%";
            for (int k = 0; k < 7; k++) params.add(like);
        }
        if (walletId != null) {
            sql.append(" AND ev.wallet_id = ?");
            params.add(walletId);
        }
        if (categoryId != null) {
            sql.append(" AND vi.category_id = ?");
            params.add(categoryId);
        }
        if (status != null && !status.isBlank()) {
            sql.append(" AND ev.status = ?");
            params.add(status.trim().toUpperCase());
        }
        if (from != null) {
            sql.append(" AND ev.expense_date >= ?");
            params.add(java.sql.Date.valueOf(from));
        }
        if (to != null) {
            sql.append(" AND ev.expense_date <= ?");
            params.add(java.sql.Date.valueOf(to));
        }
        sql.append(" ORDER BY ev.expense_date DESC, ev.voucher_id DESC LIMIT 100");

        List<Map<String, Object>> vouchers = new ArrayList<>();
        Map<Integer, List<Map<String, Object>>> itemsByVoucher = new HashMap<>();
        Map<String, BigDecimal> totalByDate = new LinkedHashMap<>();
        Map<String, Integer> countByDate = new LinkedHashMap<>();
        BigDecimal totalPosted = BigDecimal.ZERO;
        BigDecimal totalAll = BigDecimal.ZERO;

        try (Connection conn = db.getConnection()) {
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                bindParams(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        int vid = rs.getInt("voucher_id");
                        String expDate = rs.getDate("expense_date").toString();
                        String st = rs.getString("status");
                        BigDecimal amt = rs.getBigDecimal("total_amount");

                        totalAll = totalAll.add(amt);
                        if ("POSTED".equals(st)) totalPosted = totalPosted.add(amt);
                        totalByDate.put(expDate, totalByDate.getOrDefault(expDate, BigDecimal.ZERO).add(amt));
                        countByDate.put(expDate, countByDate.getOrDefault(expDate, 0) + 1);

                        Map<String, Object> v = new LinkedHashMap<>();
                        v.put("voucherId", vid);
                        v.put("voucherNo", rs.getString("voucher_no"));
                        v.put("expenseDate", expDate);
                        v.put("merchantName", rs.getString("merchant_name"));
                        v.put("status", st);
                        v.put("totalAmount", amt);
                        v.put("notes", rs.getString("notes"));
                        v.put("walletCode", rs.getString("wallet_code"));
                        v.put("walletName", rs.getString("wallet_name"));
                        v.put("createdBy", rs.getString("created_by"));
                        v.put("createdByName", rs.getString("created_by_name"));
                        List<Map<String, Object>> itemList = new ArrayList<>();
                        v.put("items", itemList);
                        itemsByVoucher.put(vid, itemList);
                        vouchers.add(v);
                    }
                }
            }

            if (!itemsByVoucher.isEmpty()) {
                String itemSql = """
                    SELECT vi.voucher_id, c.category_name, vi.item_description, vi.quantity, vi.unit_price
                    FROM voucher_items vi
                    JOIN categories c ON c.category_id = vi.category_id
                    ORDER BY vi.item_id ASC
                    """;
                try (PreparedStatement ps = conn.prepareStatement(itemSql);
                     ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        List<Map<String, Object>> target = itemsByVoucher.get(rs.getInt("voucher_id"));
                        if (target != null) {
                            Map<String, Object> it = new LinkedHashMap<>();
                            it.put("categoryName", rs.getString("category_name"));
                            it.put("itemDescription", rs.getString("item_description"));
                            it.put("quantity", rs.getInt("quantity"));
                            it.put("unitPrice", rs.getBigDecimal("unit_price"));
                            target.add(it);
                        }
                    }
                }
            }
        }

        List<Map<String, Object>> dates = new ArrayList<>();
        for (Map.Entry<String, BigDecimal> e : totalByDate.entrySet()) {
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("date", e.getKey());
            d.put("count", countByDate.get(e.getKey()));
            d.put("total", e.getValue().setScale(2, RoundingMode.HALF_UP));
            dates.add(d);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("query", q == null ? "" : q.trim());
        out.put("matchCount", vouchers.size());
        out.put("dateCount", dates.size());
        out.put("totalPostedSpent", totalPosted.setScale(2, RoundingMode.HALF_UP));
        out.put("totalAllMatched", totalAll.setScale(2, RoundingMode.HALF_UP));
        out.put("dates", dates);
        out.put("vouchers", vouchers);
        return out;
    }

    // =========================================================================
    // USER & ACCOUNT MANAGEMENT + AUDIT LOG (OWNER ONLY)
    // =========================================================================
    public List<Map<String, Object>> listUsers(SessionUser actor) throws SQLException {
        auth.requireOwner(actor, "view user accounts");
        String sql = """
            SELECT u.user_id, u.username, u.full_name, u.role, u.is_active, u.created_at,
                   a.account_id,
                   COALESCE(a.display_name, u.full_name) AS display_name,
                   COALESCE(a.avatar_key, 'nerd') AS avatar_key,
                   a.custom_avatar_path,
                   COALESCE(a.show_on_login, TRUE) AS show_on_login,
                   COALESCE(a.account_status, CASE WHEN u.is_active THEN 'ACTIVE' ELSE 'DEACTIVATED' END) AS account_status
            FROM users u
            LEFT JOIN accounts a ON a.user_id = u.user_id
            ORDER BY u.user_id ASC
            """;
        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("userId", rs.getInt("user_id"));
                m.put("accountId", rs.getObject("account_id"));
                m.put("username", rs.getString("username"));
                m.put("fullName", rs.getString("full_name"));
                m.put("displayName", rs.getString("display_name"));
                m.put("role", rs.getString("role"));
                m.put("avatarKey", rs.getString("avatar_key"));
                m.put("customAvatarPath", rs.getString("custom_avatar_path"));
                m.put("showOnLogin", rs.getBoolean("show_on_login"));
                m.put("accountStatus", rs.getString("account_status"));
                m.put("isActive", rs.getBoolean("is_active"));
                m.put("createdAt", rs.getTimestamp("created_at").toString());
                rows.add(m);
            }
        }
        return rows;
    }

    public Map<String, Object> createUser(SessionUser actor, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "create user account");
        String username = JsonUtil.reqStr(body, "username").toLowerCase();
        String fullName = JsonUtil.reqStr(body, "fullName");
        String displayName = JsonUtil.str(body, "displayName");
        if (displayName == null || displayName.isEmpty()) displayName = fullName;
        String password = JsonUtil.reqStr(body, "password");
        String role = JsonUtil.reqStr(body, "role").toUpperCase();
        String avatarKey = JsonUtil.str(body, "avatarKey");
        if (avatarKey == null || avatarKey.isEmpty()) avatarKey = "nerd";
        avatarKey = avatarKey.toLowerCase();
        boolean showOnLogin = JsonUtil.optBool(body, "showOnLogin", true);

        if (!VALID_ROLES.contains(role)) {
            throw new IllegalArgumentException("Invalid role. Allowed: OWNER, MEMBER.");
        }
        if (!VALID_AVATARS.contains(avatarKey) || "custom".equals(avatarKey)) {
            avatarKey = "nerd";
        }
        String hash = PasswordUtil.hash(password);

        String sql = "INSERT INTO users (username, full_name, password_hash, role) VALUES (?, ?, ?, ?) RETURNING user_id, created_at";
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, username);
                ps.setString(2, fullName);
                ps.setString(3, hash);
                ps.setString(4, role);
                int id;
                Timestamp createdAt;
                try (ResultSet rs = ps.executeQuery()) {
                    rs.next();
                    id = rs.getInt("user_id");
                    createdAt = rs.getTimestamp("created_at");
                }

                String accSql = """
                    INSERT INTO accounts (user_id, display_name, avatar_key, show_on_login, account_status)
                    VALUES (?, ?, ?, ?, 'ACTIVE')
                    """;
                try (PreparedStatement aps = conn.prepareStatement(accSql)) {
                    aps.setInt(1, id);
                    aps.setString(2, displayName);
                    aps.setString(3, avatarKey);
                    aps.setBoolean(4, showOnLogin);
                    aps.executeUpdate();
                }

                auth.recordAudit(conn, actor.userId(), "CREATE_USER", "users", id,
                        "Created user & account '" + username + "' with role " + role + " (avatar=" + avatarKey + ")");
                conn.commit();

                Map<String, Object> out = new LinkedHashMap<>();
                out.put("userId", id);
                out.put("username", username);
                out.put("fullName", fullName);
                out.put("displayName", displayName);
                out.put("role", role);
                out.put("avatarKey", avatarKey);
                out.put("showOnLogin", showOnLogin);
                out.put("accountStatus", "ACTIVE");
                out.put("isActive", true);
                out.put("createdAt", createdAt.toString());
                return out;
            } catch (SQLException e) {
                conn.rollback();
                if ("23505".equals(e.getSQLState())) {
                    throw new ConflictException("Username '" + username + "' already exists.");
                }
                throw e;
            }
        }
    }

    public Map<String, Object> updateUser(SessionUser actor, int targetUserId, Map<String, Object> body) throws SQLException {
        auth.requireOwner(actor, "update user account");
        if (targetUserId == actor.userId() && body.containsKey("isActive") && !JsonUtil.optBool(body, "isActive", true)) {
            throw new ConflictException("You cannot deactivate your own active OWNER account.");
        }

        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String curSql = "SELECT username, full_name, role, is_active FROM users WHERE user_id = ?";
                String username, fullName, role;
                boolean isActive;
                try (PreparedStatement ps = conn.prepareStatement(curSql)) {
                    ps.setInt(1, targetUserId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("User not found: " + targetUserId);
                        username = rs.getString("username");
                        fullName = rs.getString("full_name");
                        role = rs.getString("role");
                        isActive = rs.getBoolean("is_active");
                    }
                }

                if (body.containsKey("fullName")) fullName = JsonUtil.reqStr(body, "fullName");
                if (body.containsKey("role")) {
                    role = JsonUtil.reqStr(body, "role").toUpperCase();
                    if (!VALID_ROLES.contains(role)) throw new IllegalArgumentException("Invalid role.");
                }
                if (body.containsKey("isActive")) isActive = JsonUtil.optBool(body, "isActive", isActive);
                String newPass = JsonUtil.str(body, "password");

                if (newPass != null && !newPass.isEmpty()) {
                    String updSql = "UPDATE users SET full_name = ?, role = ?, is_active = ?, password_hash = ? WHERE user_id = ?";
                    try (PreparedStatement ps = conn.prepareStatement(updSql)) {
                        ps.setString(1, fullName);
                        ps.setString(2, role);
                        ps.setBoolean(3, isActive);
                        ps.setString(4, PasswordUtil.hash(newPass));
                        ps.setInt(5, targetUserId);
                        ps.executeUpdate();
                    }
                } else {
                    String updSql = "UPDATE users SET full_name = ?, role = ?, is_active = ? WHERE user_id = ?";
                    try (PreparedStatement ps = conn.prepareStatement(updSql)) {
                        ps.setString(1, fullName);
                        ps.setString(2, role);
                        ps.setBoolean(3, isActive);
                        ps.setInt(4, targetUserId);
                        ps.executeUpdate();
                    }
                }

                // Sync accounts table status & optional avatarKey / showOnLogin
                String newStatus = isActive ? "ACTIVE" : "DEACTIVATED";
                String avatarKey = JsonUtil.str(body, "avatarKey");
                if (avatarKey != null && !avatarKey.isEmpty() && VALID_AVATARS.contains(avatarKey.toLowerCase())) {
                    try (PreparedStatement aps = conn.prepareStatement("""
                            UPDATE accounts SET account_status = ?, avatar_key = ?, updated_at = CURRENT_TIMESTAMP
                            WHERE user_id = ?
                            """)) {
                        aps.setString(1, newStatus);
                        aps.setString(2, avatarKey.toLowerCase());
                        aps.setInt(3, targetUserId);
                        aps.executeUpdate();
                    }
                } else {
                    try (PreparedStatement aps = conn.prepareStatement("""
                            UPDATE accounts SET account_status = ?, updated_at = CURRENT_TIMESTAMP
                            WHERE user_id = ?
                            """)) {
                        aps.setString(1, newStatus);
                        aps.setInt(2, targetUserId);
                        aps.executeUpdate();
                    }
                }

                auth.recordAudit(conn, actor.userId(), isActive ? "UPDATE_USER" : "DEACTIVATE_USER", "accounts", targetUserId,
                        "Updated account '" + username + "' (role=" + role + ", status=" + newStatus + ")");
                conn.commit();

                Map<String, Object> out = new LinkedHashMap<>();
                out.put("userId", targetUserId);
                out.put("username", username);
                out.put("fullName", fullName);
                out.put("role", role);
                out.put("isActive", isActive);
                out.put("accountStatus", newStatus);
                return out;
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public void deleteUser(SessionUser actor, int targetUserId) throws SQLException {
        auth.requireOwner(actor, "delete user account");
        if (targetUserId == actor.userId()) {
            throw new ConflictException("You cannot delete your own active OWNER account.");
        }
        try (Connection conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                String username;
                try (PreparedStatement ps = conn.prepareStatement("SELECT username FROM users WHERE user_id = ?")) {
                    ps.setInt(1, targetUserId);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) throw new NotFoundException("User not found: " + targetUserId);
                        username = rs.getString("username");
                    }
                }
                // Soft-delete preserves referential integrity with vouchers/wallets/audit_logs
                try (PreparedStatement ps = conn.prepareStatement("UPDATE users SET is_active = FALSE WHERE user_id = ?")) {
                    ps.setInt(1, targetUserId);
                    ps.executeUpdate();
                }
                try (PreparedStatement ps = conn.prepareStatement("""
                        UPDATE accounts SET account_status = 'DELETED', show_on_login = FALSE, updated_at = CURRENT_TIMESTAMP
                        WHERE user_id = ?
                        """)) {
                    ps.setInt(1, targetUserId);
                    ps.executeUpdate();
                }
                auth.recordAudit(conn, actor.userId(), "DELETE_ACCOUNT", "accounts", targetUserId,
                        "Owner deleted account '" + username + "' (removed from login profiles & access revoked)");
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                if (e instanceof RuntimeException re) throw re;
                if (e instanceof SQLException se) throw se;
                throw new RuntimeException(e);
            }
        }
    }

    public List<Map<String, Object>> listAuditLogs(SessionUser actor, String actionType, int limit) throws SQLException {
        auth.requireOwner(actor, "view audit log");
        int safeLimit = Math.max(1, Math.min(200, limit));
        StringBuilder sql = new StringBuilder("""
            SELECT a.audit_id, a.user_id, u.username, u.full_name, u.role,
                   a.action_type, a.entity_name, a.entity_id, a.details, a.created_at
            FROM audit_logs a
            JOIN users u ON u.user_id = a.user_id
            WHERE 1=1
            """);
        List<Object> params = new ArrayList<>();
        if (actionType != null && !actionType.isBlank()) {
            sql.append(" AND a.action_type = ?");
            params.add(actionType.trim().toUpperCase());
        }
        sql.append(" ORDER BY a.created_at DESC, a.audit_id DESC LIMIT ?");
        params.add(safeLimit);

        List<Map<String, Object>> rows = new ArrayList<>();
        try (Connection conn = db.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            bindParams(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("auditId", rs.getInt("audit_id"));
                    m.put("username", rs.getString("username"));
                    m.put("fullName", rs.getString("full_name"));
                    m.put("role", rs.getString("role"));
                    m.put("actionType", rs.getString("action_type"));
                    m.put("entityName", rs.getString("entity_name"));
                    Object eid = rs.getObject("entity_id");
                    m.put("entityId", eid);
                    m.put("details", rs.getString("details"));
                    m.put("createdAt", rs.getTimestamp("created_at").toString());
                    rows.add(m);
                }
            }
        }
        return rows;
    }

    private void bindParams(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object p = params.get(i);
            if (p instanceof String s) ps.setString(i + 1, s);
            else if (p instanceof Integer n) ps.setInt(i + 1, n);
            else if (p instanceof java.sql.Date d) ps.setDate(i + 1, d);
            else ps.setObject(i + 1, p);
        }
    }
}
