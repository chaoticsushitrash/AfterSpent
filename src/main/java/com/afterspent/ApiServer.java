package com.afterspent;

import com.afterspent.AuthService.ConflictException;
import com.afterspent.AuthService.ForbiddenException;
import com.afterspent.AuthService.LoginResult;
import com.afterspent.AuthService.NotFoundException;
import com.afterspent.AuthService.SessionUser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.Executors;

/**
 * AfterSpent Application Server (Client-Server Architecture - Application/Service Layer).
 * Serves the browser client from web/ and exposes authenticated, role-enforced JSON APIs.
 */
public final class ApiServer {
    private final AuthService auth;
    private final FinanceService finance;
    private final Path webRoot = Path.of("web").toAbsolutePath().normalize();

    public ApiServer(AuthService auth, FinanceService finance) {
        this.auth = auth;
        this.finance = finance;
    }

    public static void main(String[] args) throws Exception {
        Config config = Config.load();
        Db db = new Db(config);
        db.verifyConnection();
        if ("true".equalsIgnoreCase(config.getOrDefault("AUTO_INIT_DB", "false"))) {
            db.initializeIfEmpty();
        }

        AuthService auth = new AuthService(db);
        FinanceService finance = new FinanceService(db, auth);
        ApiServer app = new ApiServer(auth, finance);

        String cloudPort = config.getOrDefault("PORT", "");
        int port = !cloudPort.isBlank() ? Integer.parseInt(cloudPort) : config.getIntOrDefault("APP_PORT", 8080);
        String bindHost = config.getOrDefault("BIND_HOST", !cloudPort.isBlank() ? "0.0.0.0" : "127.0.0.1");
        HttpServer server = HttpServer.create(new InetSocketAddress(bindHost, port), 0);
        server.createContext("/api/", app::handleApi);
        server.createContext("/", app::handleStatic);
        // Multi-threaded executor so concurrent requests truly run in parallel against PostgreSQL
        server.setExecutor(Executors.newFixedThreadPool(16));
        server.start();

        System.out.println("====================================================");
        System.out.println("  AfterSpent v1.0.0 running at http://" + bindHost + ":" + port);
        System.out.println("  Database connected cleanly.");
        System.out.println("====================================================");
    }

    private boolean isSecureRequest(HttpExchange ex) {
        String proto = ex.getRequestHeaders().getFirst("X-Forwarded-Proto");
        return "https".equalsIgnoreCase(proto);
    }

    private void handleApi(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod().toUpperCase();
        String path = ex.getRequestURI().getPath();
        Map<String, String> query = parseQuery(ex.getRequestURI().getRawQuery());

        try {
            // Public Health Check (for cloud hosting platforms like Render)
            if ("GET".equals(method) && "/api/health".equals(path)) {
                sendJson(ex, 200, Map.of("status", "ok", "app", "AfterSpent"));
                return;
            }

            // Public Netflix-Style Saved Profiles (non-secret display info only!)
            if ("GET".equals(method) && "/api/accounts/profiles".equals(path)) {
                sendJson(ex, 200, Map.of("profiles", finance.listLoginProfiles()));
                return;
            }

            // Public Auth Endpoints
            if ("POST".equals(method) && "/api/auth/login".equals(path)) {
                Map<String, Object> body = readJson(ex);
                String username = JsonUtil.reqStr(body, "username").toLowerCase();
                String password = JsonUtil.reqStr(body, "password");
                LoginResult res = auth.login(username, password);
                // Optional profile updates supplied right from the login character picker
                if (body.containsKey("avatarKey") || body.containsKey("showOnLogin")) {
                    finance.updateMyAccount(res.user(), body);
                }
                String secureFlag = isSecureRequest(ex) ? "; Secure" : "";
                ex.getResponseHeaders().add("Set-Cookie",
                        AuthService.COOKIE_NAME + "=" + res.token() + "; Path=/; HttpOnly; SameSite=Lax" + secureFlag);
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("user", res.user().toMap());
                resp.put("account", finance.getAccountProfile(res.user().userId()));
                sendJson(ex, 200, resp);
                return;
            }
            if ("POST".equals(method) && "/api/auth/logout".equals(path)) {
                auth.logout(extractSessionToken(ex));
                String secureFlag = isSecureRequest(ex) ? "; Secure" : "";
                ex.getResponseHeaders().add("Set-Cookie",
                        AuthService.COOKIE_NAME + "=; Path=/; HttpOnly; Max-Age=0; SameSite=Lax" + secureFlag);
                sendJson(ex, 200, Map.of("message", "Logged out successfully."));
                return;
            }

            // All remaining /api/* routes require a valid authenticated session
            SessionUser user = auth.getSessionUser(extractSessionToken(ex));
            if (user == null) {
                sendJson(ex, 401, Map.of("error", "Authentication required. Please sign in."));
                return;
            }

            if ("GET".equals(method) && "/api/auth/me".equals(path)) {
                Map<String, Object> resp = new LinkedHashMap<>();
                resp.put("user", user.toMap());
                resp.put("account", finance.getAccountProfile(user.userId()));
                sendJson(ex, 200, resp);
                return;
            }
            if ("PUT".equals(method) && "/api/accounts/me".equals(path)) {
                sendJson(ex, 200, Map.of("account", finance.updateMyAccount(user, readJson(ex))));
                return;
            }
            if ("POST".equals(method) && "/api/accounts/me/avatar".equals(path)) {
                sendJson(ex, 200, Map.of("account", finance.uploadMyAvatar(user, readJson(ex))));
                return;
            }
            if ("DELETE".equals(method) && "/api/accounts/me".equals(path)) {
                finance.deleteMyAccount(user);
                auth.logout(extractSessionToken(ex));
                ex.getResponseHeaders().add("Set-Cookie",
                        AuthService.COOKIE_NAME + "=; Path=/; HttpOnly; Max-Age=0; SameSite=Lax");
                sendJson(ex, 200, Map.of("message", "Your account has been deleted."));
                return;
            }
            if ("GET".equals(method) && "/api/search".equals(path)) {
                String q = query.get("q");
                Integer walletId = parseOptionalInt(query.get("walletId"));
                Integer categoryId = parseOptionalInt(query.get("categoryId"));
                String status = query.get("status");
                LocalDate from = (query.get("from") != null && !query.get("from").isBlank())
                        ? LocalDate.parse(query.get("from").trim()) : null;
                LocalDate to = (query.get("to") != null && !query.get("to").isBlank())
                        ? LocalDate.parse(query.get("to").trim()) : null;
                sendJson(ex, 200, finance.searchExpenses(user, q, walletId, categoryId, status, from, to));
                return;
            }
            if ("GET".equals(method) && "/api/dashboard".equals(path)) {
                sendJson(ex, 200, finance.getDashboard(user));
                return;
            }
            if ("GET".equals(method) && "/api/calendar/summary".equals(path)) {
                String mode = query.getOrDefault("mode", "day");
                LocalDate date = parseDateOrDefault(query.get("date"), LocalDate.now());
                int year = query.containsKey("year") && !query.get("year").isBlank()
                        ? Integer.parseInt(query.get("year")) : date.getYear();
                int month = query.containsKey("month") && !query.get("month").isBlank()
                        ? Integer.parseInt(query.get("month")) : date.getMonthValue();
                if (month < 1 || month > 12) throw new IllegalArgumentException("Month must be between 1 and 12.");
                sendJson(ex, 200, finance.getCalendarSummary(user, mode, date, year, month));
                return;
            }

            // Wallets
            if ("GET".equals(method) && "/api/wallets".equals(path)) {
                boolean inc = "true".equalsIgnoreCase(query.get("includeInactive"));
                sendJson(ex, 200, Map.of("wallets", finance.listWallets(query.get("q"), inc)));
                return;
            }
            if ("POST".equals(method) && "/api/wallets".equals(path)) {
                sendJson(ex, 201, Map.of("wallet", finance.createWallet(user, readJson(ex))));
                return;
            }
            if ("PUT".equals(method) && path.matches("^/api/wallets/\\d+$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("wallet", finance.updateWallet(user, id, readJson(ex))));
                return;
            }
            if ("POST".equals(method) && "/api/wallets/transfer".equals(path)) {
                sendJson(ex, 200, finance.transferBetweenWallets(user, readJson(ex)));
                return;
            }
            if ("POST".equals(method) && path.matches("^/api/wallets/\\d+/topup$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("wallet", finance.topUpWallet(user, id, readJson(ex))));
                return;
            }
            if ("GET".equals(method) && "/api/wallet-topups".equals(path)) {
                int limit = query.containsKey("limit") ? Integer.parseInt(query.get("limit")) : 30;
                sendJson(ex, 200, Map.of("topups", finance.listWalletTopups(limit)));
                return;
            }

            // Wallet Requests (Member submits -> Owner/Admin reviews & approves/rejects)
            if ("GET".equals(method) && "/api/wallet-requests".equals(path)) {
                sendJson(ex, 200, Map.of("requests", finance.listWalletRequests(user, query.get("status"))));
                return;
            }
            if ("POST".equals(method) && "/api/wallet-requests".equals(path)) {
                sendJson(ex, 201, Map.of("request", finance.createWalletRequest(user, readJson(ex))));
                return;
            }
            if ("POST".equals(method) && path.matches("^/api/wallet-requests/\\d+/approve$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("request", finance.approveWalletRequest(user, id, readJson(ex))));
                return;
            }
            if ("POST".equals(method) && path.matches("^/api/wallet-requests/\\d+/reject$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("request", finance.rejectWalletRequest(user, id, readJson(ex))));
                return;
            }

            // Categories
            if ("GET".equals(method) && "/api/categories".equals(path)) {
                boolean inc = "true".equalsIgnoreCase(query.get("includeInactive"));
                sendJson(ex, 200, Map.of("categories", finance.listCategories(user, query.get("q"), inc)));
                return;
            }
            if ("POST".equals(method) && "/api/categories".equals(path)) {
                sendJson(ex, 201, Map.of("category", finance.createCategory(user, readJson(ex))));
                return;
            }
            if ("PUT".equals(method) && path.matches("^/api/categories/\\d+$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("category", finance.updateCategory(user, id, readJson(ex))));
                return;
            }

            // Expense Vouchers (MEMBER sees own vouchers; OWNER sees all)
            if ("GET".equals(method) && "/api/vouchers".equals(path)) {
                Integer walletId = query.containsKey("walletId") && !query.get("walletId").isBlank()
                        ? Integer.parseInt(query.get("walletId")) : null;
                sendJson(ex, 200, Map.of("vouchers", finance.listVouchers(user, query.get("status"), walletId, query.get("q"))));
                return;
            }
            if ("POST".equals(method) && "/api/vouchers".equals(path)) {
                sendJson(ex, 201, Map.of("voucher", finance.createVoucher(user, readJson(ex))));
                return;
            }
            if ("POST".equals(method) && path.matches("^/api/vouchers/\\d+/post$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("voucher", finance.postDraftVoucher(user, id, readJson(ex))));
                return;
            }
            if ("PUT".equals(method) && path.matches("^/api/vouchers/\\d+$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("voucher", finance.updateDraftVoucher(user, id, readJson(ex))));
                return;
            }
            if ("DELETE".equals(method) && path.matches("^/api/vouchers/\\d+$")) {
                int id = extractId(path, 3);
                finance.deleteDraftVoucher(user, id);
                sendJson(ex, 200, Map.of("message", "Draft voucher deleted."));
                return;
            }

            // Reports (OWNER ONLY - enforced inside FinanceService via auth.requireOwner)
            if ("GET".equals(method) && "/api/reports/detailed".equals(path)) {
                LocalDate from = parseDateOrDefault(query.get("from"), LocalDate.now().withDayOfMonth(1));
                LocalDate to = parseDateOrDefault(query.get("to"), LocalDate.now());
                Integer walletId = parseOptionalInt(query.get("walletId"));
                Integer categoryId = parseOptionalInt(query.get("categoryId"));
                sendJson(ex, 200, finance.getDetailedReport(user, from, to, walletId, categoryId));
                return;
            }
            if ("GET".equals(method) && "/api/reports/summary".equals(path)) {
                LocalDate from = parseDateOrDefault(query.get("from"), LocalDate.now().withDayOfMonth(1));
                LocalDate to = parseDateOrDefault(query.get("to"), LocalDate.now());
                sendJson(ex, 200, finance.getSummaryReport(user, from, to));
                return;
            }
            if ("GET".equals(method) && "/api/reports/exceptions".equals(path)) {
                LocalDate from = parseDateOrDefault(query.get("from"), LocalDate.now().withDayOfMonth(1));
                LocalDate to = parseDateOrDefault(query.get("to"), LocalDate.now());
                sendJson(ex, 200, finance.getExceptionReport(user, from, to));
                return;
            }

            // User Management & Audit Logs (OWNER ONLY)
            if ("GET".equals(method) && "/api/users".equals(path)) {
                sendJson(ex, 200, Map.of("users", finance.listUsers(user)));
                return;
            }
            if ("POST".equals(method) && "/api/users".equals(path)) {
                sendJson(ex, 201, Map.of("user", finance.createUser(user, readJson(ex))));
                return;
            }
            if ("PUT".equals(method) && path.matches("^/api/users/\\d+$")) {
                int id = extractId(path, 3);
                sendJson(ex, 200, Map.of("user", finance.updateUser(user, id, readJson(ex))));
                return;
            }
            if ("DELETE".equals(method) && path.matches("^/api/users/\\d+$")) {
                int id = extractId(path, 3);
                finance.deleteUser(user, id);
                sendJson(ex, 200, Map.of("message", "Account deleted."));
                return;
            }
            if ("GET".equals(method) && "/api/audit-logs".equals(path)) {
                int limit = query.containsKey("limit") ? Integer.parseInt(query.get("limit")) : 100;
                sendJson(ex, 200, Map.of("logs", finance.listAuditLogs(user, query.get("actionType"), limit)));
                return;
            }

            sendJson(ex, 404, Map.of("error", "API endpoint not found: " + method + " " + path));
        } catch (SecurityException e) {
            sendJson(ex, 401, Map.of("error", e.getMessage()));
        } catch (ForbiddenException e) {
            sendJson(ex, 403, Map.of("error", e.getMessage()));
        } catch (NotFoundException e) {
            sendJson(ex, 404, Map.of("error", e.getMessage()));
        } catch (ConflictException e) {
            sendJson(ex, 409, Map.of("error", e.getMessage()));
        } catch (IllegalArgumentException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        } catch (SQLException e) {
            sendJson(ex, 500, Map.of("error", "Database transaction error (rolled back): " + e.getMessage()));
        } catch (Exception e) {
            sendJson(ex, 500, Map.of("error", "Internal server error: " + e.getMessage()));
        }
    }

    private void handleStatic(HttpExchange ex) throws IOException {
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(405, -1);
            ex.close();
            return;
        }
        String reqPath = ex.getRequestURI().getPath();
        if ("/".equals(reqPath) || reqPath.isEmpty()) reqPath = "/index.html";

        Path target = webRoot.resolve(reqPath.substring(1)).normalize();
        if (!target.startsWith(webRoot) || !Files.exists(target) || Files.isDirectory(target)) {
            byte[] notFound = "404 Not Found".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(404, notFound.length);
            try (OutputStream os = ex.getResponseBody()) { os.write(notFound); }
            return;
        }

        String contentType = switch (getExtension(target.getFileName().toString())) {
            case "html" -> "text/html; charset=UTF-8";
            case "css"  -> "text/css; charset=UTF-8";
            case "js"   -> "application/javascript; charset=UTF-8";
            case "svg"  -> "image/svg+xml";
            case "png"  -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif"  -> "image/gif";
            case "webp" -> "image/webp";
            default     -> "application/octet-stream";
        };
        byte[] bytes = Files.readAllBytes(target);
        ex.getResponseHeaders().set("Content-Type", contentType);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private String getExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1).toLowerCase() : "";
    }

    private Map<String, Object> readJson(HttpExchange ex) throws IOException {
        try (InputStream is = ex.getRequestBody()) {
            String raw = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            return JsonUtil.parseObject(raw);
        }
    }

    private void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        byte[] bytes = JsonUtil.stringify(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) { os.write(bytes); }
    }

    private String extractSessionToken(HttpExchange ex) {
        List<String> cookies = ex.getRequestHeaders().get("Cookie");
        if (cookies == null) return null;
        for (String header : cookies) {
            for (String part : header.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith(AuthService.COOKIE_NAME + "=")) {
                    return trimmed.substring((AuthService.COOKIE_NAME + "=").length()).trim();
                }
            }
        }
        return null;
    }

    private Map<String, String> parseQuery(String raw) {
        Map<String, String> map = new HashMap<>();
        if (raw == null || raw.isBlank()) return map;
        for (String pair : raw.split("&")) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8);
                String v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8);
                map.put(k, v);
            }
        }
        return map;
    }

    private int extractId(String path, int segmentIndex) {
        String[] parts = path.split("/");
        return Integer.parseInt(parts[segmentIndex]);
    }

    private LocalDate parseDateOrDefault(String value, LocalDate def) {
        if (value == null || value.isBlank()) return def;
        return LocalDate.parse(value.trim());
    }

    private Integer parseOptionalInt(String value) {
        if (value == null || value.isBlank()) return null;
        return Integer.parseInt(value.trim());
    }
}
