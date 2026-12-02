package com.afterspent;

import java.math.BigDecimal;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;

/**
 * Repeatable End-to-End Test Suite for AfterSpent (CS 213 SA 3: TC-01 to TC-12, excluding TC-11).
 * Executes live HTTP requests against the running ApiServer and verifies actual PostgreSQL database state.
 */
public final class TestSuite {
    private final String base;
    private final Db db;
    private int passed = 0;
    private int failed = 0;

    public TestSuite(Db db, int port) {
        this.db = db;
        this.base = "http://127.0.0.1:" + port;
    }

    public static void main(String[] args) throws Exception {
        Config cfg = Config.load();
        Db db = new Db(cfg);
        TestSuite suite = new TestSuite(db, cfg.getIntOrDefault("APP_PORT", 8080));
        suite.runAll();
    }

    private HttpClient newClient() {
        return HttpClient.newBuilder()
                .cookieHandler(new CookieManager())
                .build();
    }

    private HttpResponse<String> send(HttpClient client, String method, String path, String jsonBody) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(base + path))
                .header("Content-Type", "application/json");
        if ("GET".equals(method)) b.GET();
        else if ("DELETE".equals(method)) b.DELETE();
        else b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody == null ? "{}" : jsonBody));
        return client.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    private void record(String tcId, String reqId, String name, boolean ok, String actual) {
        if (ok) passed++; else failed++;
        System.out.printf("[%s] %s (%s) - %s%n   Actual: %s%n",
                ok ? "PASS" : "FAIL", tcId, reqId, name, actual);
    }

    private BigDecimal queryWalletBalance(int walletId) throws SQLException {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT balance FROM wallets WHERE wallet_id = ?")) {
            ps.setInt(1, walletId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBigDecimal("balance");
            }
        }
    }

    private int queryCount(String sql, Object... params) throws SQLException {
        try (Connection c = db.getConnection();
             PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    @SuppressWarnings("unchecked")
    public void runAll() throws Exception {
        System.out.println("====================================================================");
        System.out.println("  AfterSpent v1.0.0 - Automated Verification Suite (TC-01 .. TC-12)");
        System.out.println("====================================================================");

        HttpClient owner = newClient();
        HttpClient member = newClient();

        // TC-03: Authentication & Logout (Wrong password -> Valid login -> Logout -> Protected route 401)
        HttpClient authClient = newClient();
        var badLogin = send(authClient, "POST", "/api/auth/login", "{\"username\":\"owner\",\"password\":\"WrongPass!\"}");
        var goodLogin = send(authClient, "POST", "/api/auth/login", "{\"username\":\"owner\",\"password\":\"OwnerPass123!\"}");
        var beforeLogout = send(authClient, "GET", "/api/wallets", null);
        var logout = send(authClient, "POST", "/api/auth/logout", "{}");
        var afterLogout = send(authClient, "GET", "/api/wallets", null);
        boolean tc03 = badLogin.statusCode() == 401 && goodLogin.statusCode() == 200
                && beforeLogout.statusCode() == 200 && logout.statusCode() == 200 && afterLogout.statusCode() == 401;
        record("TC-03", "SEC-01", "Authentication and logout", tc03,
                String.format("WrongPwd=%d, ValidLogin=%d, AuthGet=%d, Logout=%d, PostLogoutGet=%d",
                        badLogin.statusCode(), goodLogin.statusCode(), beforeLogout.statusCode(),
                        logout.statusCode(), afterLogout.statusCode()));

        // Sign in owner & member sessions for remaining tests
        send(owner, "POST", "/api/auth/login", "{\"username\":\"owner\",\"password\":\"OwnerPass123!\"}");
        send(member, "POST", "/api/auth/login", "{\"username\":\"member\",\"password\":\"MemberPass123!\"}");

        // TC-01: Core workflow (Create wallet -> Search by code -> Update name -> Deactivate & verify active filter)
        var createW = send(owner, "POST", "/api/wallets",
                "{\"walletCode\":\"WAL-TC01\",\"walletName\":\"Test Wallet Original\",\"walletType\":\"E_WALLET\",\"balance\":1000.00,\"lowBalanceThreshold\":250.00}");
        Map<String, Object> wObj = (Map<String, Object>) JsonUtil.parseObject(createW.body()).get("wallet");
        int wTc01Id = ((Number) wObj.get("walletId")).intValue();
        var searchW = send(owner, "GET", "/api/wallets?q=WAL-TC01", null);
        var updW = send(owner, "PUT", "/api/wallets/" + wTc01Id, "{\"walletName\":\"Test Wallet Updated\"}");
        var reloadW = send(owner, "GET", "/api/wallets?q=WAL-TC01", null);
        var deactW = send(owner, "PUT", "/api/wallets/" + wTc01Id, "{\"isActive\":false}");
        var activeOnlyW = send(owner, "GET", "/api/wallets?q=WAL-TC01", null);
        var includeInactiveW = send(owner, "GET", "/api/wallets?q=WAL-TC01&includeInactive=true", null);
        int dbWalletCnt = queryCount("SELECT COUNT(*) FROM wallets WHERE wallet_code = ?", "WAL-TC01");
        boolean tc01 = createW.statusCode() == 201 && searchW.body().contains("WAL-TC01")
                && updW.statusCode() == 200 && reloadW.body().contains("Test Wallet Updated")
                && deactW.statusCode() == 200 && !activeOnlyW.body().contains("WAL-TC01")
                && includeInactiveW.body().contains("WAL-TC01") && dbWalletCnt == 1;
        record("TC-01", "FR-01", "Core workflow (Create/Search/Update/Deactivate wallet)", tc01,
                String.format("Create=%d, Update=%d, Deactivate=%d, HiddenWhenActiveOnly=%s, VisibleWithIncludeInactive=%s, DBCount=%d",
                        createW.statusCode(), updW.statusCode(), deactW.statusCode(),
                        !activeOnlyW.body().contains("WAL-TC01"), includeInactiveW.body().contains("WAL-TC01"), dbWalletCnt));

        // TC-02: Data integrity (Duplicate wallet_code rejected by UNIQUE constraint)
        var dupW = send(owner, "POST", "/api/wallets",
                "{\"walletCode\":\"WAL-TC01\",\"walletName\":\"Duplicate Attempt\",\"walletType\":\"CASH\",\"balance\":100.00}");
        int dbWalletCntAfter = queryCount("SELECT COUNT(*) FROM wallets WHERE wallet_code = ?", "WAL-TC01");
        boolean tc02 = dupW.statusCode() == 409 && dbWalletCntAfter == 1;
        record("TC-02", "FR-02", "Data integrity (UNIQUE wallet_code)", tc02,
                String.format("DuplicateStatus=%d, DBCount=%d, Msg=%s", dupW.statusCode(), dbWalletCntAfter, dupW.body()));

        // TC-04: Authorization (MEMBER denied /api/users & /api/reports/summary; OWNER allowed)
        var memUsers = send(member, "GET", "/api/users", null);
        var memCreateUser = send(member, "POST", "/api/users",
                "{\"username\":\"tc04_hacker\",\"fullName\":\"Hacker\",\"password\":\"Secret123!\",\"role\":\"OWNER\"}");
        var memReports = send(member, "GET", "/api/reports/summary?from=2026-11-01&to=2026-11-30", null);
        var ownUsers = send(owner, "GET", "/api/users", null);
        var ownCreateUser = send(owner, "POST", "/api/users",
                "{\"username\":\"test_member_tc04\",\"fullName\":\"Test Member TC04\",\"password\":\"TestPass123!\",\"role\":\"MEMBER\"}");
        int hackerExists = queryCount("SELECT COUNT(*) FROM users WHERE username = ?", "tc04_hacker");
        int legitExists = queryCount("SELECT COUNT(*) FROM users WHERE username = ?", "test_member_tc04");
        boolean tc04 = memUsers.statusCode() == 403 && memCreateUser.statusCode() == 403
                && memReports.statusCode() == 403 && ownUsers.statusCode() == 200
                && ownCreateUser.statusCode() == 201 && hackerExists == 0 && legitExists == 1;
        record("TC-04", "SEC-02", "Server-side RBAC authorization", tc04,
                String.format("MemberUsers=%d, MemberCreate=%d, MemberReport=%d, OwnerUsers=%d, OwnerCreate=%d, HackerInDB=%d, LegitInDB=%d",
                        memUsers.statusCode(), memCreateUser.statusCode(), memReports.statusCode(),
                        ownUsers.statusCode(), ownCreateUser.statusCode(), hackerExists, legitExists));

        // Prepare dedicated transaction wallet WAL-TRX with PHP 500.00
        var trxWRes = send(owner, "POST", "/api/wallets",
                "{\"walletCode\":\"WAL-TRX\",\"walletName\":\"Transaction Test Wallet\",\"walletType\":\"CASH\",\"balance\":500.00,\"lowBalanceThreshold\":100.00}");
        int trxWalletId = ((Number) ((Map<String, Object>) JsonUtil.parseObject(trxWRes.body()).get("wallet")).get("walletId")).intValue();

        // TC-05: Successful ACID transaction (Balance 500 -> Post 200 -> Balance 300)
        var postOk = send(member, "POST", "/api/vouchers",
                "{\"walletId\":" + trxWalletId + ",\"merchantName\":\"TC05 Store\",\"expenseDate\":\"2026-11-25\",\"postNow\":true," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Meal A\",\"quantity\":2,\"unitPrice\":100.00}]}");
        BigDecimal balAfterTc05 = queryWalletBalance(trxWalletId);
        int tc05VoucherCnt = queryCount("SELECT COUNT(*) FROM expense_vouchers WHERE merchant_name = ?", "TC05 Store");
        int tc05ItemCnt = queryCount("SELECT COUNT(*) FROM voucher_items vi JOIN expense_vouchers ev ON ev.voucher_id=vi.voucher_id WHERE ev.merchant_name = ?", "TC05 Store");
        boolean tc05 = postOk.statusCode() == 201 && balAfterTc05.compareTo(new BigDecimal("300.00")) == 0
                && tc05VoucherCnt == 1 && tc05ItemCnt == 1;
        record("TC-05", "TRX-01", "Successful multi-step ACID transaction", tc05,
                String.format("Status=%d, WalletBalance=PHP %s (expected 300.00), HeaderRows=%d, ItemRows=%d",
                        postOk.statusCode(), balAfterTc05, tc05VoucherCnt, tc05ItemCnt));

        // TC-06: Controlled Transaction Rollback (Balance 300 -> simulateFailure=true -> 0 rows persisted, balance stays 300)
        var postFail = send(member, "POST", "/api/vouchers",
                "{\"walletId\":" + trxWalletId + ",\"merchantName\":\"TC06 Rollback Store\",\"expenseDate\":\"2026-11-25\",\"postNow\":true,\"simulateFailure\":true," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Should Rollback\",\"quantity\":1,\"unitPrice\":150.00}]}");
        BigDecimal balAfterTc06 = queryWalletBalance(trxWalletId);
        int tc06VoucherCnt = queryCount("SELECT COUNT(*) FROM expense_vouchers WHERE merchant_name = ?", "TC06 Rollback Store");
        int tc06ItemCnt = queryCount("SELECT COUNT(*) FROM voucher_items WHERE item_description = ?", "Should Rollback");
        boolean tc06 = postFail.statusCode() == 500 && balAfterTc06.compareTo(new BigDecimal("300.00")) == 0
                && tc06VoucherCnt == 0 && tc06ItemCnt == 0;
        record("TC-06", "TRX-02", "Atomic transaction rollback on mid-flight error", tc06,
                String.format("Status=%d, WalletBalance=PHP %s (unchanged), PersistedHeaders=%d, PersistedItems=%d",
                        postFail.statusCode(), balAfterTc06, tc06VoucherCnt, tc06ItemCnt));

        // TC-07: Concurrent Transactions (Wallet = PHP 500; two parallel sessions attempt PHP 400 each simultaneously)
        var concWRes = send(owner, "POST", "/api/wallets",
                "{\"walletCode\":\"WAL-CONC\",\"walletName\":\"Concurrency Test Wallet\",\"walletType\":\"E_WALLET\",\"balance\":500.00,\"lowBalanceThreshold\":50.00}");
        int concWalletId = ((Number) ((Map<String, Object>) JsonUtil.parseObject(concWRes.body()).get("wallet")).get("walletId")).intValue();

        HttpClient s1 = newClient();
        HttpClient s2 = newClient();
        send(s1, "POST", "/api/auth/login", "{\"username\":\"owner\",\"password\":\"OwnerPass123!\"}");
        send(s2, "POST", "/api/auth/login", "{\"username\":\"member\",\"password\":\"MemberPass123!\"}");

        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        String concBody = "{\"walletId\":" + concWalletId + ",\"merchantName\":\"TC07 Race Shop\",\"expenseDate\":\"2026-11-25\",\"postNow\":true,\"testDelayMs\":250," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Race Item\",\"quantity\":1,\"unitPrice\":400.00}]}";

        Callable<Integer> task1 = () -> { ready.countDown(); start.await(); return send(s1, "POST", "/api/vouchers", concBody).statusCode(); };
        Callable<Integer> task2 = () -> { ready.countDown(); start.await(); return send(s2, "POST", "/api/vouchers", concBody).statusCode(); };
        Future<Integer> f1 = pool.submit(task1);
        Future<Integer> f2 = pool.submit(task2);
        ready.await();
        start.countDown();
        int r1 = f1.get();
        int r2 = f2.get();
        pool.shutdown();

        BigDecimal balAfterTc07 = queryWalletBalance(concWalletId);
        int concCommitted = queryCount("SELECT COUNT(*) FROM expense_vouchers WHERE wallet_id = ? AND status = 'POSTED'", concWalletId);
        boolean tc07 = ((r1 == 201 && r2 == 409) || (r1 == 409 && r2 == 201))
                && balAfterTc07.compareTo(new BigDecimal("100.00")) == 0 && concCommitted == 1;
        record("TC-07", "TRX-03", "Concurrent transactions (SELECT FOR UPDATE row lock)", tc07,
                String.format("Session1=%d, Session2=%d, CommittedVouchers=%d, FinalDBBalance=PHP %s (expected 100.00)",
                        r1, r2, concCommitted, balAfterTc07));

        // TC-08: Detailed Report and Date Filters (Range 2026-11-01..2026-11-12 includes Nov 5 & Nov 10, excludes Nov 14 & Nov 18)
        var detRes = send(owner, "GET", "/api/reports/detailed?from=2026-11-01&to=2026-11-12", null);
        Map<String, Object> detJson = JsonUtil.parseObject(detRes.body());
        boolean tc08 = detRes.statusCode() == 200
                && detRes.body().contains("EXP-20261105-1001")
                && detRes.body().contains("EXP-20261110-1002")
                && !detRes.body().contains("EXP-20261114-1003")
                && !detRes.body().contains("EXP-20261122-1005")
                && new BigDecimal(String.valueOf(detJson.get("grandTotal"))).compareTo(new BigDecimal("925.00")) == 0;
        record("TC-08", "RPT-01", "Detailed report date-range filtering & draft exclusion", tc08,
                String.format("Status=%d, RecordCount=%s, GrandTotal=PHP %s (expected 925.00 = 285+640)",
                        detRes.statusCode(), detJson.get("recordCount"), detJson.get("grandTotal")));

        // TC-09: Summary Report Accuracy (Nov 1..Nov 23: Posted = 285 + 640 + 860 + 150 = 1935.00; Draft 950.00 excluded!)
        var sumRes = send(owner, "GET", "/api/reports/summary?from=2026-11-01&to=2026-11-23", null);
        Map<String, Object> sumJson = JsonUtil.parseObject(sumRes.body());
        BigDecimal totalPosted = new BigDecimal(String.valueOf(sumJson.get("totalPostedSpent")));
        int excDrafts = ((Number) sumJson.get("excludedDraftCount")).intValue();
        boolean tc09 = sumRes.statusCode() == 200
                && totalPosted.compareTo(new BigDecimal("1935.00")) == 0 && excDrafts == 1;
        record("TC-09", "RPT-02", "Summary report grouped totals (excludes DRAFT)", tc09,
                String.format("Status=%d, TotalPosted=PHP %s (expected 1935.00), ExcludedDrafts=%d (PHP %s)",
                        sumRes.statusCode(), totalPosted, excDrafts, sumJson.get("excludedDraftTotal")));

        // TC-10: Exception Report (Threshold rule balance <= low_balance_threshold: test 400, 500, 600 vs threshold 500)
        send(owner, "POST", "/api/wallets", "{\"walletCode\":\"WAL-EXC400\",\"walletName\":\"Exc 400\",\"walletType\":\"CASH\",\"balance\":400.00,\"lowBalanceThreshold\":500.00}");
        send(owner, "POST", "/api/wallets", "{\"walletCode\":\"WAL-EXC500\",\"walletName\":\"Exc 500\",\"walletType\":\"CASH\",\"balance\":500.00,\"lowBalanceThreshold\":500.00}");
        send(owner, "POST", "/api/wallets", "{\"walletCode\":\"WAL-EXC600\",\"walletName\":\"Exc 600\",\"walletType\":\"CASH\",\"balance\":600.00,\"lowBalanceThreshold\":500.00}");
        var excRes = send(owner, "GET", "/api/reports/exceptions?from=2026-11-01&to=2026-11-30", null);
        boolean tc10 = excRes.statusCode() == 200
                && excRes.body().contains("WAL-EXC400")
                && excRes.body().contains("WAL-EXC500")
                && !excRes.body().contains("WAL-EXC600")
                && excRes.body().contains("CAT-LEISURE"); // 860 >= 800 budget!
        record("TC-10", "RPT-03", "Exception report (low-balance <= threshold & over-budget)", tc10,
                String.format("Status=%d, Flags400=%s, Flags500=%s, Excludes600=%s, FlagsOverBudgetLeisure=%s",
                        excRes.statusCode(), excRes.body().contains("WAL-EXC400"),
                        excRes.body().contains("WAL-EXC500"), !excRes.body().contains("WAL-EXC600"),
                        excRes.body().contains("CAT-LEISURE")));

        // TC-12: Audit Trail (Verify POST_EXPENSE from TC-05 and ACCESS_DENIED from TC-04 recorded with user, action, timestamp)
        var auditRes = send(owner, "GET", "/api/audit-logs?limit=50", null);
        boolean tc12 = auditRes.statusCode() == 200
                && auditRes.body().contains("POST_EXPENSE")
                && auditRes.body().contains("TC05 Store")
                && auditRes.body().contains("ACCESS_DENIED")
                && auditRes.body().contains("CREATE_USER");
        record("TC-12", "SEC-03", "Audit trail records sensitive actions", tc12,
                String.format("Status=%d, HasPostExpense=%s, HasAccessDenied=%s, HasCreateUser=%s",
                        auditRes.statusCode(), auditRes.body().contains("TC05 Store"),
                        auditRes.body().contains("ACCESS_DENIED"), auditRes.body().contains("CREATE_USER")));

        // TC-13 (Enhancement): Database-level least-privilege check (afterspent_app cannot DELETE audit_logs or DROP tables)
        String deleteErrState = "NONE";
        String dropErrState = "NONE";
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            try { st.executeUpdate("DELETE FROM audit_logs"); } catch (SQLException e) { deleteErrState = e.getSQLState(); }
            try { st.executeUpdate("DROP TABLE audit_logs"); } catch (SQLException e) { dropErrState = e.getSQLState(); }
        }
        boolean tc13 = "42501".equals(deleteErrState) && "42501".equals(dropErrState);
        record("TC-13", "SEC-03", "Least-privilege DB role blocks DELETE audit_logs & DROP TABLE", tc13,
                String.format("DeleteAuditSQLState=%s (expected 42501), DropTableSQLState=%s (expected 42501)",
                        deleteErrState, dropErrState));

        // TC-14 (Enhancement): Draft voucher update (PUT) & Atomic Wallet Top-Up (POST /topup)
        var draftCreate = send(member, "POST", "/api/vouchers",
                "{\"walletId\":1,\"merchantName\":\"Draft Initial\",\"expenseDate\":\"2026-11-26\",\"postNow\":false," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Snack\",\"quantity\":1,\"unitPrice\":50.00}]}");
        int draftId = ((Number) ((Map<String, Object>) JsonUtil.parseObject(draftCreate.body()).get("voucher")).get("voucherId")).intValue();
        var draftEdit = send(member, "PUT", "/api/vouchers/" + draftId,
                "{\"walletId\":1,\"merchantName\":\"Draft Edited\",\"expenseDate\":\"2026-11-26\"," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Snack Updated\",\"quantity\":2,\"unitPrice\":60.00}]}");
        var draftDel = send(member, "DELETE", "/api/vouchers/" + draftId, null);
        BigDecimal balBeforeTopup = queryWalletBalance(1);
        var topupMemberDenied = send(member, "POST", "/api/wallets/1/topup",
                "{\"sourceName\":\"Unauthorized\",\"amount\":100.00,\"topupDate\":\"2026-11-26\"}");
        var topupOwner = send(owner, "POST", "/api/wallets/1/topup",
                "{\"sourceName\":\"Allowance Bonus\",\"amount\":250.00,\"topupDate\":\"2026-11-26\"}");
        BigDecimal balAfterTopup = queryWalletBalance(1);
        boolean tc14 = draftCreate.statusCode() == 201 && draftEdit.statusCode() == 200
                && draftEdit.body().contains("Draft Edited") && draftEdit.body().contains("120.00")
                && draftDel.statusCode() == 200 && topupMemberDenied.statusCode() == 403
                && topupOwner.statusCode() == 200
                && balAfterTopup.subtract(balBeforeTopup).compareTo(new BigDecimal("250.00")) == 0;
        record("TC-14", "FR-03/FR-04", "Draft edit/delete lifecycle & OWNER-only atomic wallet top-up", tc14,
                String.format("DraftEdit=%d, DraftDelete=%d, MemberTopup=%d, OwnerTopup=%d, BalanceDelta=+PHP %s",
                        draftEdit.statusCode(), draftDel.statusCode(), topupMemberDenied.statusCode(),
                        topupOwner.statusCode(), balAfterTopup.subtract(balBeforeTopup)));

        // TC-15 (Enhancement): Netflix-style accounts profile table, character update, account delete & global search
        var profilesRes = send(newClient(), "GET", "/api/accounts/profiles", null);
        var updateChar = send(member, "PUT", "/api/accounts/me", "{\"avatarKey\":\"pizza\",\"showOnLogin\":true,\"displayName\":\"Sam (Pizza)\"}");
        var searchJollibee = send(member, "GET", "/api/search?q=National", null);
        int tc04Id = queryCount("SELECT user_id FROM users WHERE username = ?", "test_member_tc04");
        var delAcc = send(owner, "DELETE", "/api/users/" + tc04Id, null);
        int delStatusCnt = queryCount("SELECT COUNT(*) FROM accounts WHERE user_id = ? AND account_status = 'DELETED' AND show_on_login = FALSE", tc04Id);
        var loginDeleted = send(newClient(), "POST", "/api/auth/login", "{\"username\":\"test_member_tc04\",\"password\":\"TestPass123!\"}");
        boolean tc15 = profilesRes.statusCode() == 200 && profilesRes.body().contains("nerd")
                && updateChar.statusCode() == 200 && updateChar.body().contains("pizza")
                && searchJollibee.statusCode() == 200 && searchJollibee.body().contains("2026-11-10")
                && delAcc.statusCode() == 200 && delStatusCnt == 1 && loginDeleted.statusCode() == 401;
        record("TC-15", "FR-05/SEC-02", "Accounts table profiles, character selection, account deletion & global search", tc15,
                String.format("Profiles=%d, UpdateChar=%d, SearchDateFound=%s, DeleteAcc=%d, DeletedInDB=%d, DeletedLogin=%d",
                        profilesRes.statusCode(), updateChar.statusCode(), searchJollibee.body().contains("2026-11-10"),
                        delAcc.statusCode(), delStatusCnt, loginDeleted.statusCode()));

        // TC-16 (Enhancement): Member submits wallet request -> Member blocked from approving -> Owner approves -> wallet created
        var reqCreate = send(member, "POST", "/api/wallet-requests",
                "{\"walletCode\":\"WAL-TC16\",\"walletName\":\"TC16 Request Wallet\",\"walletType\":\"E_WALLET\",\"initialBalance\":200.00,\"lowBalanceThreshold\":100.00,\"reason\":\"Club printing fund\"}");
        int reqId = ((Number) ((Map<String, Object>) JsonUtil.parseObject(reqCreate.body()).get("request")).get("requestId")).intValue();
        var reqApproveMemberDenied = send(member, "POST", "/api/wallet-requests/" + reqId + "/approve", "{}");
        var reqApproveOwner = send(owner, "POST", "/api/wallet-requests/" + reqId + "/approve", "{\"reviewNotes\":\"Verified\"}");
        int createdWalCnt = queryCount("SELECT COUNT(*) FROM wallets WHERE wallet_code = 'WAL-TC16' AND balance = 200.00");
        boolean tc16 = reqCreate.statusCode() == 201 && reqApproveMemberDenied.statusCode() == 403
                && reqApproveOwner.statusCode() == 200 && reqApproveOwner.body().contains("APPROVED") && createdWalCnt == 1;
        record("TC-16", "FR-04/SEC-02", "Member wallet creation request & OWNER-only approval workflow", tc16,
                String.format("ReqCreate=%d, MemberApprove=%d, OwnerApprove=%d, WalletCreatedInDB=%d",
                        reqCreate.statusCode(), reqApproveMemberDenied.statusCode(),
                        reqApproveOwner.statusCode(), createdWalCnt));

        // TC-17 (Enhancement): Member spending privacy (MEMBER sees only own vouchers/search/calendar; OWNER sees all)
        var ownDraft = send(owner, "POST", "/api/vouchers",
                "{\"walletId\":1,\"merchantName\":\"OwnerPrivateTC17\",\"expenseDate\":\"2026-11-26\",\"postNow\":false," +
                "\"items\":[{\"categoryId\":1,\"itemDescription\":\"Private Item\",\"quantity\":1,\"unitPrice\":75.00}]}");
        int ownDraftId = ((Number) ((Map<String, Object>) JsonUtil.parseObject(ownDraft.body()).get("voucher")).get("voucherId")).intValue();
        var memList = send(member, "GET", "/api/vouchers", null);
        var ownList = send(owner, "GET", "/api/vouchers", null);
        var memCal = send(member, "GET", "/api/calendar/summary?mode=month&date=2026-11-10&year=2026&month=11", null);
        var memSearchOwnerItem = send(member, "GET", "/api/search?q=Campus%20Canteen", null);
        var memDelOwnDraft = send(member, "DELETE", "/api/vouchers/" + ownDraftId, null);
        send(owner, "DELETE", "/api/vouchers/" + ownDraftId, null);
        boolean tc17 = !memList.body().contains("EXP-20261105-1001")
                && ownList.body().contains("EXP-20261105-1001")
                && !memCal.body().contains("EXP-20261105-1001")
                && !memSearchOwnerItem.body().contains("EXP-20261105-1001")
                && memDelOwnDraft.statusCode() == 403;
        record("TC-17", "SEC-02", "MEMBER sees only own spendings while OWNER sees all household entries", tc17,
                String.format("MemberHiddenOwnerVoucher=%s, OwnerSeesIt=%s, MemberCalExcludes=%s, MemberSearchExcludes=%s, MemberDeleteOwnerDraft=%d",
                        !memList.body().contains("EXP-20261105-1001"), ownList.body().contains("EXP-20261105-1001"),
                        !memCal.body().contains("EXP-20261105-1001"), !memSearchOwnerItem.body().contains("EXP-20261105-1001"),
                        memDelOwnDraft.statusCode()));

        // TC-18 (Enhancement): PostgreSQL POSTED Immutability Trigger (P0001) & Reporting SQL Views
        String updPostedState = "NONE";
        String delPostedState = "NONE";
        String delPostedItemState = "NONE";
        int viewBudgetRows = 0;
        int viewLowBalRows = 0;
        int viewDetailRows = 0;
        try (Connection c = db.getConnection(); Statement st = c.createStatement()) {
            try { st.executeUpdate("UPDATE expense_vouchers SET total_amount = 1.00 WHERE voucher_id = 1"); }
            catch (SQLException e) { updPostedState = e.getSQLState(); }
            try { st.executeUpdate("DELETE FROM expense_vouchers WHERE voucher_id = 1"); }
            catch (SQLException e) { delPostedState = e.getSQLState(); }
            try { st.executeUpdate("DELETE FROM voucher_items WHERE voucher_id = 1"); }
            catch (SQLException e) { delPostedItemState = e.getSQLState(); }
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM v_category_budget_status")) { if (rs.next()) viewBudgetRows = rs.getInt(1); }
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM v_low_balance_wallets")) { if (rs.next()) viewLowBalRows = rs.getInt(1); }
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM v_posted_expense_details")) { if (rs.next()) viewDetailRows = rs.getInt(1); }
        }
        boolean tc18 = "P0001".equals(updPostedState) && "P0001".equals(delPostedState) && "P0001".equals(delPostedItemState)
                && viewBudgetRows >= 5 && viewLowBalRows >= 1 && viewDetailRows >= 4;
        record("TC-18", "FR-02/RPT-02", "PostgreSQL immutability trigger blocks POSTED mutations & SQL views query live data", tc18,
                String.format("UpdPosted=%s, DelPosted=%s, DelItem=%s (all P0001), ViewBudgetRows=%d, ViewLowBalRows=%d, ViewDetailRows=%d",
                        updPostedState, delPostedState, delPostedItemState, viewBudgetRows, viewLowBalRows, viewDetailRows));

        // TC-19 (Enhancement): Deadlock-Safe Atomic Wallet-to-Wallet Transfer (OWNER-only, ordered FOR UPDATE lock)
        BigDecimal w1Before = queryWalletBalance(1);
        BigDecimal w2Before = queryWalletBalance(2);
        var trMemberDenied = send(member, "POST", "/api/wallets/transfer",
                "{\"fromWalletId\":2,\"toWalletId\":1,\"amount\":100.00,\"notes\":\"Unauthorized\"}");
        var trSameWallet = send(owner, "POST", "/api/wallets/transfer",
                "{\"fromWalletId\":1,\"toWalletId\":1,\"amount\":50.00}");
        var trOverdraft = send(owner, "POST", "/api/wallets/transfer",
                "{\"fromWalletId\":1,\"toWalletId\":2,\"amount\":999999.00}");
        var trOwnerOk = send(owner, "POST", "/api/wallets/transfer",
                "{\"fromWalletId\":2,\"toWalletId\":1,\"amount\":300.00,\"notes\":\"GCash to Cash ATM\"}");
        BigDecimal w1After = queryWalletBalance(1);
        BigDecimal w2After = queryWalletBalance(2);
        int trAuditCnt = queryCount("SELECT COUNT(*) FROM audit_logs WHERE action_type = 'WALLET_TRANSFER'");
        boolean tc19 = trMemberDenied.statusCode() == 403 && trSameWallet.statusCode() == 400
                && trOverdraft.statusCode() == 409 && trOwnerOk.statusCode() == 200
                && w1After.subtract(w1Before).compareTo(new BigDecimal("300.00")) == 0
                && w2Before.subtract(w2After).compareTo(new BigDecimal("300.00")) == 0
                && trAuditCnt == 1;
        record("TC-19", "TRX-03/SEC-02", "Deadlock-safe atomic wallet-to-wallet transfer & OWNER-only enforcement", tc19,
                String.format("MemberDenied=%d, SameWallet=%d, Overdraft=%d, OwnerTransfer=%d, DestDelta=+PHP %s, SrcDelta=-PHP %s, AuditLogged=%d",
                        trMemberDenied.statusCode(), trSameWallet.statusCode(), trOverdraft.statusCode(),
                        trOwnerOk.statusCode(), w1After.subtract(w1Before), w2Before.subtract(w2After), trAuditCnt));

        System.out.println("====================================================================");
        System.out.printf("  SUMMARY: %d PASSED, %d FAILED (%d of %d active test cases)%n", passed, failed, passed, passed + failed);
        System.out.println("====================================================================");
        if (failed > 0) System.exit(1);
    }
}
