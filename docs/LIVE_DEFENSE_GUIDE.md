# AfterSpent — Live Defense & Demonstration Guide
**CS 213 – SA 3 Presentation Checklist (5–7 Minutes)**

Follow this exact 6-step script during your defense to demonstrate every rubric item smoothly and confidently.

---

## Pre-Demo Reset (Optional — Run 2 minutes before presenting if you want clean synthetic seed data)
Open PowerShell inside `afterspent/` and run:

```powershell
.\reset-db.ps1
.\run.ps1
```
*(Skip `.\reset-db.ps1` if you want to keep your current custom data in `afterspent_db`!)*

Open a second PowerShell window to run `psql` proof queries:
```powershell
$env:PGPASSWORD = 'ChangeMe_AfterSpent_2026!'
$psql = "$env:LOCALAPPDATA\Programs\PostgreSQL\17\pgsql\bin\psql.exe"
& $psql -h 127.0.0.1 -p 5432 -U afterspent_app -d afterspent_db
```
*(Optional GUI: pgAdmin 4 is at `%LOCALAPPDATA%\Programs\PostgreSQL\17\pgsql\pgAdmin 4\runtime\pgAdmin4.exe` — Host `127.0.0.1`, Port `5432`, DB `afterspent_db`, User `postgres` / `postgres` or `afterspent_app` / `ChangeMe_AfterSpent_2026!`.)*

---

## Demo Step 1 — Complete End-to-End Workflow (as `owner`)
1. Open `http://localhost:8080`, show the Netflix-style profile chooser (`accounts` table), and sign in as **`owner`** / **`OwnerPass123!`**.
2. Show the **Dashboard**: point out Total Active Balance (₱), Monthly Posted Spend, Interactive Day/Month/Year Spending Calendar, Draft Vouchers count (excluded from reports), and Low-Balance Alerts (`WAL-COMM` at ₱ 350.00 ≤ ₱ 500.00).
3. Open **Wallets**:
   - Create a new wallet (`WAL-MAYA`, *Maya E-Wallet*, `E_WALLET`, Balance `₱ 1,000.00`, Threshold `₱ 300.00`).
   - Show duplicate key integrity by trying to add `WAL-MAYA` again → cleanly rejected (`409 Conflict`, PostgreSQL `UNIQUE` constraint).
4. Open **Expense Vouchers**:
   - Create a multi-item expense on `WAL-MAYA` (e.g., *7-Eleven*: "Siopao" `2 × ₱ 45.00` under *Food* + "Ballpen" `1 × ₱ 25.00` under *School* = `₱ 115.00`).
   - Click **Post Expense (Deduct Wallet)** → `WAL-MAYA` drops atomically from `₱ 1,000.00` to `₱ 885.00` and displays **Logged By**.

---

## Demo Step 2 — Authentication, Server-Side RBAC, Wallet Request & Privacy (`SEC-01`, `SEC-02`, `FR-06`)
1. Click **Sign Out**.
2. Try logging in as `owner` with a **wrong password** → denied (`401 Unauthorized`, logged as `LOGIN_FAILED`).
3. Sign in as **`member`** / **`MemberPass123!`** (`MEMBER` role).
4. Point out:
   - **Member Spending Privacy (`TC-17`):** Member sees ONLY their own spendings on Dashboard, Calendar, Global Search, and Expense Vouchers (`created_by` scoped on the server).
   - **Wallet Request Workflow (`TC-16`):** On **Wallets**, `member` cannot create wallets directly, but can click **Request New Wallet** (submits a `PENDING` row into `wallet_requests` for `OWNER` approval).
   - **Reports**, **Users**, and **Audit Log** are hidden from the sidebar.
5. **Prove server-side RBAC enforcement (not just hidden UI buttons):**
   - In the browser address bar, manually type `http://localhost:8080/#users` (or `#reports`).
   - The app displays the red **403 Access Denied (Server-Enforced RBAC)** banner returned directly by `AuthService.requireOwner()` — and writes an `ACCESS_DENIED` record into `audit_logs`.

---

## Demo Step 3 — Controlled Transaction Rollback (`TRX-02`, `TC-06`)
1. On **Expense Vouchers**, note the exact balance of `WAL-CASH` (`₱ 1,450.00`).
2. Enter an expense for `WAL-CASH` (Merchant: `Rollback Demo Store`, 1 item of `₱ 200.00`).
3. Expand **"Transaction Testing Options (Rollback Demo — TC-06)"** and check **"Simulate a mid-transaction failure after inserting header & items"**.
4. Click **Post Expense** → observe the red error message (*Database transaction error (rolled back)*).
5. **Prove DB state directly in `psql`:**
   ```sql
   SELECT wallet_code, balance FROM wallets WHERE wallet_code = 'WAL-CASH';
   SELECT * FROM expense_vouchers WHERE merchant_name = 'Rollback Demo Store';
   ```
   - `WAL-CASH` balance is **unchanged** and **`0 rows`** exist in `expense_vouchers` or `voucher_items`.

---

## Demo Step 4 — DB Triggers, SQL Views, Concurrency & Least-Privilege (`TRX-03`, `TC-07`, `TC-13`, `TC-18`)
1. In `psql` (connected as **`afterspent_app`**), run these 3 one-liners to impress your prof at the DB engine level:
   ```sql
   -- 1. Least-Privilege Check (SQLSTATE 42501: permission denied)
   DELETE FROM audit_logs;

   -- 2. Database Immutability Trigger (SQLSTATE P0001: cannot mutate POSTED voucher!)
   DELETE FROM expense_vouchers WHERE status = 'POSTED';

   -- 3. Live Read-Only Reporting SQL Views
   SELECT category_code, monthly_budget, posted_spent, percent_used, budget_status FROM v_category_budget_status;
   SELECT * FROM v_low_balance_wallets;
   ```
2. Explain or run `.\run.ps1 -TestOnly` (on a fresh baseline) to highlight **`TC-07`** (and all **18/18** automated tests passing):
   - Two parallel sessions (`owner` and `member`) simultaneously spend **₱ 400.00 each** from `WAL-CONC` (`₱ 500.00`).
   - PostgreSQL `SELECT ... FOR UPDATE` locks the wallet row: **one commits (`201`)**, **the other is rejected (`409 Insufficient wallet balance`)**, and final DB balance is **`₱ 100.00`** (never negative).
   - Also highlight **⇄ Transfer Between Wallets (`TC-19`)** on the **Wallets** tab: locks both source & destination wallets in ascending `wallet_id` order (`ORDER BY wallet_id ASC FOR UPDATE`) to mathematically prevent deadlocks!

---

## Demo Step 5 — Wallet Request Approval, Reports + CSV Export, Progress Bars & Audit Trail (`RPT-01..03`, `SEC-03`)
1. Sign back in as **`owner`** / **`OwnerPass123!`**.
2. Open **Wallets** → show the pending **Member Wallet Request** → click **Approve** (atomically creates the wallet and logs `APPROVE_WALLET_REQUEST`). Optionally demo **⇄ Transfer Between Wallets** (e.g., `₱ 200.00` from `WAL-BANK` → `WAL-CASH`).
3. Open **Category & Budgets** → show live color-coded **Budget Progress Bars** (green/amber/red `OVER!`).
4. Open **Financial Reports** (`2026-11-01` to `2026-11-23` or `2026-11-30`):
   - **Detailed Report:** Filter by date range, wallet, or category; show exact itemized rows, **Logged By**, PHP total, and click **`⬇ Download CSV`** to export straight into Excel!
   - **Summary Report:** Show grouped totals by Category (with **Budget Progress Bars**) & Wallet, and point out **Excluded Drafts: 1 (`₱ 950.00`)** — mention **Defect `DEF-01`** caught by `TC-09` and fixed with a PostgreSQL CTE!
   - **Exception Report:** Show low-balance wallets (`balance <= threshold`) and over-budget categories (`CAT-LEISURE`: `₱ 860.00 ≥ ₱ 800.00`).
5. Open **Audit Log**: show the append-only timeline with actor names/roles (`POST_EXPENSE`, `WALLET_TRANSFER`, `ACCESS_DENIED`, `REQUEST_WALLET`, `APPROVE_WALLET_REQUEST`, `LOGIN_FAILED`, `WALLET_TOPUP`).

---

## Ready Answers for Professor Q&A
- **Q: Why did you choose PostgreSQL and `NUMERIC(12,2)`?**  
  *A: Financial currency requires exact base-10 decimal math with zero floating-point rounding error (`NUMERIC(12,2)` + Java `BigDecimal`), strict `CHECK`/`FK` constraints, true ACID transactions, and native `SELECT ... FOR UPDATE` row locking.*
- **Q: How do you prevent SQL injection?**  
  *A: 100% of queries in `AuthService.java` and `FinanceService.java` use JDBC `PreparedStatement` with `?` placeholders — user input is never concatenated into SQL.*
- **Q: How is the 9-table database in 3NF, and do you have any exceptions?**  
  *A: All values are atomic (1NF), every table has a single-column surrogate PK (2NF), M:N between vouchers and categories is resolved via `voucher_items`, login profiles (`accounts`) and pending wallet proposals (`wallet_requests`) are cleanly separated, and non-key attributes depend solely on their PK (3NF). We omitted `line_total` on `voucher_items` (computed dynamically) and documented `expense_vouchers.total_amount` as a deliberate, ACID-maintained snapshot exception.*
- **Q: What did your test plan catch?**  
  *A: During Run #1, `TC-09` failed (`DEF-01`) because a chained `LEFT JOIN` summed `voucher_items` belonging to `DRAFT` and out-of-range vouchers (`₱ 3,485` instead of `₱ 1,935`). Refactoring to a `WITH posted_lines AS (...)` CTE fixed it cleanly; our latest Run #3 passed 16/16 active test cases.*
