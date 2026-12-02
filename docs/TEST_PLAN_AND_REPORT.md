# AfterSpent — Test Plan and Executed Test Report
**CS 213 – Database Management System | SA 3 – Database Application Project**

---

## 1. Test Environment & Metadata

| Field | Details |
|---|---|
| **Application Name & Version** | AfterSpent v1.0.0 |
| **Application Runtime** | OpenJDK Temurin 25.0.4.1 LTS (`ApiServer`, 16-thread pool) |
| **Target DBMS** | PostgreSQL 17.12 (9 tables, 12 indexes, 2 immutability triggers, 3 reporting SQL views, JDBC `postgresql-42.7.5.jar`, least-privilege role `afterspent_app`) |
| **Currency** | Philippine Peso (₱ / PHP) |
| **Test Execution Dates** | Run #1: 2026-11-27 14:46 · Run #2 (`DEF-01` retest): 2026-11-27 14:47 · Run #3 (`TC-15`–`TC-17`): 2026-12-02 13:06 · Run #4 (Full 18-test regression incl. Triggers, Views & Wallet Transfer): 2026-12-02 13:41 |
| **Scope Note** | `TC-11` (Advanced Database Feature — Data Mart / Distributed DB) is omitted per faculty instruction. Seven enhancement test cases (`TC-13`–`TC-19`) were added to verify DB least-privilege, draft/top-up lifecycle, `accounts` profiles & global search, `wallet_requests` approval workflow, `MEMBER` spending privacy, PostgreSQL `POSTED` immutability triggers & SQL views, and deadlock-safe atomic wallet-to-wallet transfers. |
| **Person Responsible** | Solo Developer / Student |
| **Test Data Source** | 100% synthetic test data (`sql/04_seed_data.sql`) |

### Test Accounts & Roles
| Account | Password (Synthetic) | Role | Purpose |
|---|---|---|---|
| `owner` | `OwnerPass123!` | `OWNER` | Full household admin (wallets, wallet approvals, categories, top-ups, all spendings, reports, users, audit logs) |
| `member` | `MemberPass123!` | `MEMBER` | Shared contributor (view wallets/categories, submit wallet requests, record/edit/post/search **own** expenses only; denied admin & reports) |

### Setup and Reset Steps (Repeatable Baseline)
Before each formal test run, reset `afterspent_db` to the exact synthetic baseline:

```powershell
.\reset-db.ps1
```

(Or manually run `sql/02_schema.sql`, `sql/03_grants.sql`, and `sql/04_seed_data.sql` against `afterspent_db`.)  
Then start AfterSpent (`.\run.ps1`) and run the automated test harness (`.\run.ps1 -TestOnly`).

---

## 2. Executed Test Cases & Traceability Matrix (`TC-01` – `TC-19`, excl. `TC-11`)

| Test ID | Req ID | What to Verify | Preconditions, Inputs & Steps | Expected Result | Actual Result (Run #3 Final) | Status | Evidence / Defect Ref |
|---|---|---|---|---|---|---|---|
| **TC-01** | `FR-01` | Core workflow (Create, Search, Update, Deactivate) | **Pre:** Signed in as `owner`. **Steps:** Create wallet `WAL-TC01` (`Test Wallet Original`, `E_WALLET`, ₱1,000.00), search `q=WAL-TC01`, update name to `Test Wallet Updated`, reload, then deactivate (`isActive=false`) and verify active-only vs `includeInactive=true`. | Stored once (`COUNT=1`), retrievable, updated name persists, hidden from active list after deactivation and visible with `includeInactive=true`. | `Create=201`, `Update=200`, `Deactivate=200`, `HiddenWhenActiveOnly=true`, `VisibleWithIncludeInactive=true`, `DBCount=1`. | **PASS** | `TestSuite` Run #3 |
| **TC-02** | `FR-02` | Data integrity (`UNIQUE` constraint) | **Pre:** `WAL-TC01` exists. **Steps:** Send duplicate `POST /api/wallets` with `walletCode=WAL-TC01`. | Rejected with HTTP `409 Conflict`; `wallets` count for `WAL-TC01` remains `1` and original row unchanged. | `DuplicateStatus=409`, `DBCount=1`, response: `{"error":"Wallet code 'WAL-TC01' already exists."}`. | **PASS** | `TestSuite` Run #3 |
| **TC-03** | `SEC-01` | Authentication & logout | **Pre:** Seeded user `owner`. **Steps:** Login with `WrongPass!`, then valid `OwnerPass123!`, call `GET /api/wallets`, call `POST /api/auth/logout`, re-call `GET /api/wallets`. | Wrong password `401`; valid login `200` + `HttpOnly` cookie; authenticated call `200`; post-logout call `401`. | `WrongPwd=401`, `ValidLogin=200`, `AuthGet=200`, `Logout=200`, `PostLogoutGet=401`. | **PASS** | `TestSuite` Run #3 |
| **TC-04** | `SEC-02` | Server-side RBAC authorization | **Pre:** Sessions for `member` and `owner`. **Steps:** As `member`, directly call `GET /api/users`, `POST /api/users` (`tc04_hacker`), and `GET /api/reports/summary`. Repeat as `owner` creating `test_member_tc04`. | All 3 `member` calls denied (`403`), `tc04_hacker` not created (`0` rows). `owner` succeeds (`200`/`201`) and `test_member_tc04` exists once (`1` row). | `MemberUsers=403`, `MemberCreate=403`, `MemberReport=403`, `OwnerUsers=200`, `OwnerCreate=201`, `HackerInDB=0`, `LegitInDB=1`. | **PASS** | `TestSuite` Run #3 + `audit_logs` |
| **TC-05** | `TRX-01` | Successful multi-step ACID transaction | **Pre:** Wallet `WAL-TRX` created with `₱ 500.00`. **Steps:** As `member`, post voucher at `TC05 Store` (`2 × ₱ 100.00 = ₱ 200.00`). Query `wallets`, `expense_vouchers`, `voucher_items`. | HTTP `201`; 1 header row + 1 item row committed; `WAL-TRX` balance updates to `₱ 300.00`. | `Status=201`, `WalletBalance=PHP 300.00`, `HeaderRows=1`, `ItemRows=1`. | **PASS** | Section 4 DB Proof (`WAL-TRX`) |
| **TC-06** | `TRX-02` | Controlled transaction rollback | **Pre:** `WAL-TRX` balance is `₱ 300.00`. **Steps:** Post voucher at `TC06 Rollback Store` (`₱ 150.00`) with `simulateFailure=true` (raises SQL error *after* header & item inserts, before `COMMIT`). Query PostgreSQL directly. | Server returns error (`500`); `ROLLBACK` leaves `0` persisted header/item rows and `WAL-TRX` balance unchanged at `₱ 300.00`. | `Status=500`, `WalletBalance=PHP 300.00` (unchanged), `PersistedHeaders=0`, `PersistedItems=0`. | **PASS** | Section 4 DB Proof (`WAL-TRX = 300.00`) |
| **TC-07** | `TRX-03` | Concurrent transactions (`SELECT ... FOR UPDATE`) | **Pre:** Wallet `WAL-CONC` created with `₱ 500.00`. **Steps:** Two parallel authenticated sessions (`owner` and `member`) simultaneously post `₱ 400.00` each against `WAL-CONC`. Query PostgreSQL directly. | Exactly 1 session commits (`201`), competing session rejected (`409 Insufficient wallet balance`), `1` committed voucher, final balance `₱ 100.00`. | `Session1=201`, `Session2=409`, `CommittedVouchers=1`, `FinalDBBalance=PHP 100.00`. | **PASS** | Section 4 DB Proof (`WAL-CONC = 100.00`) |
| **TC-08** | `RPT-01` | Detailed report & date filters | **Pre:** Seeded vouchers on Nov 5 (`₱285`), Nov 10 (`₱640`), Nov 14 (`₱860`), Nov 18 (`₱150`), and Nov 22 Draft (`₱950`). **Steps:** Run `GET /api/reports/detailed?from=2026-11-01&to=2026-11-12`. | Includes only Nov 5 & Nov 10 posted lines (4 items); excludes out-of-range & draft; grand total `₱ 925.00`. | `Status=200`, `RecordCount=4`, `GrandTotal=PHP 925.00`. | **PASS** | `TestSuite` Run #3 |
| **TC-09** | `RPT-02` | Summary report accuracy (excludes `DRAFT`) | **Pre:** Nov 1–23 data contains 4 posted vouchers (`285+640+860+150 = ₱ 1,935.00`) + 1 `DRAFT` (`₱ 950.00`) + Nov 25 posted vouchers outside range. **Steps:** Run `GET /api/reports/summary?from=2026-11-01&to=2026-11-23`. | Grouped posted total equals `₱ 1,935.00`; `excludedDraftCount=1` (`₱ 950.00` excluded). | Run #1 **FAIL** (`PHP 3485.00` due to `DEF-01`). Retest Run #2 & Run #3: `Status=200`, `TotalPosted=PHP 1935.00`, `ExcludedDrafts=1 (PHP 950.00)`. | **PASS** *(Retested)* | `DEF-01` fixed & verified |
| **TC-10** | `RPT-03` | Exception report (boundary test) | **Pre:** 3 active wallets with threshold `₱ 500.00` and balances `₱ 400`, `₱ 500`, `₱ 600`; `CAT-LEISURE` budget `₱ 800` vs posted spend `₱ 860`. **Steps:** Run `GET /api/reports/exceptions?from=2026-11-01&to=2026-11-30`. | Flags `WAL-EXC400` and `WAL-EXC500` (`≤ 500`), excludes `WAL-EXC600` (`> 500`), and flags over-budget `CAT-LEISURE`. | `Status=200`, `Flags400=true`, `Flags500=true`, `Excludes600=true`, `FlagsOverBudgetLeisure=true`. | **PASS** | `TestSuite` Run #3 |
| **TC-12** | `SEC-03` | Security audit trail | **Pre:** Executed `TC-04` and `TC-05`. **Steps:** As `owner`, query `GET /api/audit-logs?limit=50` and inspect `audit_logs` table. | Audit trail records user, role, action (`POST_EXPENSE`, `ACCESS_DENIED`, `CREATE_USER`), timestamp, entity, and details. | `Status=200`, `HasPostExpense=true`, `HasAccessDenied=true`, `HasCreateUser=true`. | **PASS** | Section 4 DB Proof (`audit_logs`) |
| **TC-13** | `SEC-03` | DB least-privilege enforcement *(Enhancement)* | **Pre:** Connected via `afterspent_app`. **Steps:** Execute `DELETE FROM audit_logs` and `DROP TABLE audit_logs` directly via JDBC. | PostgreSQL rejects both with `SQLSTATE 42501` (`permission denied`). | `DeleteAuditSQLState=42501`, `DropTableSQLState=42501`. | **PASS** | `TestSuite` Run #3 |
| **TC-14** | `FR-03` / `FR-04` | Draft edit/delete & atomic top-up *(Enhancement)* | **Pre:** Signed in as `member` and `owner`. **Steps:** Create draft (`₱50`), edit via `PUT` (`₱120`), delete draft; attempt wallet top-up as `member` (`403`), then top up `₱250` as `owner` (`200`). | Draft edits/deletes succeed; `member` top-up denied (`403`); `owner` top-up atomically adds `+₱250.00`. | `DraftEdit=200`, `DraftDelete=200`, `MemberTopup=403`, `OwnerTopup=200`, `BalanceDelta=+PHP 250.00`. | **PASS** | Section 4 DB Proof (`audit_logs` #27–#30) |
| **TC-15** | `FR-05` / `SEC-02` | Accounts profiles, character theme, account deletion & global search *(Enhancement)* | **Pre:** Seeded `accounts` + `test_member_tc04`. **Steps:** Fetch `GET /api/accounts/profiles`, update `member` character to `pizza`, search `GET /api/search?q=National`, delete `test_member_tc04` via `DELETE /api/users/{id}`, and attempt login with deleted account. | Profiles return active cards; character updates; search finds `2026-11-10`; deleted account marked `DELETED` (`show_on_login=FALSE`) and blocked (`401`, `LOGIN_BLOCKED`). | `Profiles=200`, `UpdateChar=200`, `SearchDateFound=true`, `DeleteAcc=200`, `DeletedInDB=1`, `DeletedLogin=401`. | **PASS** | Section 4 DB Proof (`audit_logs` #31–#33) |
| **TC-16** | `FR-06` / `SEC-02` | Member wallet request & Owner-only approval *(Enhancement)* | **Pre:** Sessions for `member` and `owner`. **Steps:** `member` submits `POST /api/wallet-requests` (`WAL-TC16`, ₱200.00); `member` tries to approve own request (`POST .../approve`); `owner` approves request. Query `wallets` and `wallet_requests`. | Request created (`201`); `member` approval denied (`403` + `ACCESS_DENIED`); `owner` approval atomically creates `WAL-TC16` (`balance=200.00`) and sets status `APPROVED`. | `ReqCreate=201`, `MemberApprove=403`, `OwnerApprove=200`, `WalletCreatedInDB=1`. | **PASS** | Section 4 DB Proof (`wallet_requests` #1, `audit_logs` #34–#36) |
| **TC-17** | `SEC-02` | Member spending privacy *(Enhancement)* | **Pre:** `owner` owns `EXP-20261105-1001` (`Campus Canteen`) and creates draft `OwnerPrivateTC17`. **Steps:** As `member`, call `GET /api/vouchers`, `GET /api/calendar/summary`, `GET /api/search?q=Campus%20Canteen`, and `DELETE /api/vouchers/{ownerDraftId}`. Compare against `owner`'s view. | `member` never sees `owner`'s vouchers in list/calendar/search and gets `403` deleting `owner`'s draft; `owner` sees all household vouchers. | `MemberHiddenOwnerVoucher=true`, `OwnerSeesIt=true`, `MemberCalExcludes=true`, `MemberSearchExcludes=true`, `MemberDeleteOwnerDraft=403`. | **PASS** | `TestSuite` Run #4 |
| **TC-18** | `FR-02` / `RPT-02` | PostgreSQL immutability trigger & SQL views *(Enhancement)* | **Pre:** Posted voucher `#1` exists; connected as `afterspent_app`. **Steps:** Attempt direct SQL `UPDATE` and `DELETE` on posted voucher `#1` and its `voucher_items`; query `v_category_budget_status`, `v_low_balance_wallets`, and `v_posted_expense_details`. | PostgreSQL triggers block all three mutations with `SQLSTATE P0001`; all three read-only SQL views return live aggregated rows. | `UpdPosted=P0001`, `DelPosted=P0001`, `DelItem=P0001`, `ViewBudgetRows=5`, `ViewLowBalRows=3`, `ViewDetailRows=9`. | **PASS** | Section 4.3 View Proof |
| **TC-19** | `TRX-03` / `SEC-02` | Deadlock-safe atomic wallet transfer *(Enhancement)* | **Pre:** Active wallets `#1` and `#2`. **Steps:** Attempt transfer as `member` (`403`), same-wallet transfer (`400`), overdraft transfer (`409`), then valid `owner` transfer of `₱300.00` from `#2` → `#1` (`ORDER BY wallet_id ASC FOR UPDATE`). | Unauthorized/invalid transfers rejected; valid `owner` transfer atomically shifts `±₱300.00` (invariant total) and logs `WALLET_TRANSFER`. | `MemberDenied=403`, `SameWallet=400`, `Overdraft=409`, `OwnerTransfer=200`, `DestDelta=+PHP 300.00`, `SrcDelta=-PHP 300.00`, `AuditLogged=1`. | **PASS** | `TestSuite` Run #4 |

**Overall Execution Summary (Run #4):** **18 Passed, 0 Failed (100% Pass Rate across all 18 active test cases; `TC-11` omitted per faculty instruction).**

---

## 3. Detailed Sample Test Case (`TC-04` / `TC-SEC-01`)

| Field | Details |
|---|---|
| **Test ID** | `TC-04` (`TC-SEC-01`) |
| **Requirement ID** | `SEC-02` |
| **Objective** | Verify that only an `OWNER` can view/create user accounts or generate financial reports, and that server-side RBAC rejects direct requests from a `MEMBER`. |
| **Precondition** | Seeded accounts `owner` (`OWNER`) and `member` (`MEMBER`) exist. Neither `tc04_hacker` nor `test_member_tc04` exists in `users`. |
| **Steps** | 1. Sign in as `member` and send direct HTTP requests to `GET /api/users`, `POST /api/users` (`tc04_hacker`), and `GET /api/reports/summary`.<br>2. Query PostgreSQL `users` table to verify `tc04_hacker` count is `0`.<br>3. Sign in as `owner`, request `GET /api/users`, and create `test_member_tc04` (`MEMBER`).<br>4. Query `users` table to verify `test_member_tc04` count is `1`. |
| **Expected Result** | `member` receives HTTP `403 Forbidden` on all three endpoints, `ACCESS_DENIED` entries are written to `audit_logs`, and `tc04_hacker` is not created. `owner` receives `200`/`201` and `test_member_tc04` exists exactly once. |
| **Actual Result and Status** | **PASS.** `MemberUsers=403`, `MemberCreate=403`, `MemberReport=403`, `OwnerUsers=200`, `OwnerCreate=201`, `HackerInDB=0`, `LegitInDB=1`. Verified `ACCESS_DENIED` and `CREATE_USER` rows in `audit_logs`. |

---

## 4. Direct PostgreSQL Database-State Evidence (Rollback, Concurrency, Wallet Requests & Audit Trail)

Captured directly via `psql -U afterspent_app` immediately after Run #3 (2026-12-02):

### 4.1 Rollback (`TC-06`), Concurrency (`TC-07`) & Wallet Approval (`TC-16`) Resulting Database State
```text
SELECT wallet_code, balance FROM wallets WHERE wallet_code IN ('WAL-TRX','WAL-CONC','WAL-TC16') ORDER BY wallet_code;

 wallet_code | balance 
-------------+---------
 WAL-CONC    |  100.00
 WAL-TC16    |  200.00
 WAL-TRX     |  300.00
(3 rows)

SELECT request_id, wallet_code, status, created_wallet_id FROM wallet_requests ORDER BY request_id;

 request_id | wallet_code |  status  | created_wallet_id 
------------+-------------+----------+-------------------
          1 | WAL-TC16    | APPROVED |                12
(1 row)
```
- **Rollback proof (`TC-06`):** `TC06 Rollback Store` left **`0` persisted rows** in `expense_vouchers` / `voucher_items`, and `WAL-TRX` stayed unchanged at **`₱ 300.00`**.
- **Concurrency proof (`TC-07`):** Out of two simultaneous `₱ 400.00` postings against `WAL-CONC` (`₱ 500.00`), exactly **1** committed (`201`), the other returned **`409`**, and `WAL-CONC` ended at **`₱ 100.00`**.
- **Wallet approval proof (`TC-16`):** `wallet_requests` #1 transitioned to `APPROVED` and atomically provisioned wallet `#12` (`WAL-TC16`, `₱ 200.00`).

### 4.2 Audit Trail Proof (`TC-12`, `TC-14`, `TC-15`, `TC-16`)
```text
 audit_id |     username     |      action_type       |   entity_name    |                         details_preview                          
----------+------------------+------------------------+------------------+------------------------------------------------------------------
       38 | owner            | DELETE_DRAFT           | expense_vouchers | Deleted draft voucher EXP-20261126-8897-700
       37 | owner            | CREATE_DRAFT           | expense_vouchers | Saved draft voucher EXP-20261126-8897-700 at OwnerPrivateTC17 fo
       36 | owner            | APPROVE_WALLET_REQUEST | wallet_requests  | Approved wallet WAL-TC16 (TC16 Request Wallet, PHP 200.00) reque
       35 | member           | ACCESS_DENIED          | security         | Role MEMBER denied access to: approve wallet request
       34 | member           | REQUEST_WALLET         | wallet_requests  | Requested new wallet WAL-TC16 (TC16 Request Wallet, PHP 200.00) 
       33 | test_member_tc04 | LOGIN_BLOCKED          | accounts         | Inactive/deleted account (DELETED) attempted login: test_member_
       32 | owner            | DELETE_ACCOUNT         | accounts         | Owner deleted account 'test_member_tc04' (removed from login pro
       31 | member           | UPDATE_PROFILE         | accounts         | Updated profile for 'member' (character=pizza, showOnLogin=true)
       30 | owner            | WALLET_TOPUP           | wallet_topups    | Added PHP 250.00 to WAL-CASH from Allowance Bonus
       29 | member           | ACCESS_DENIED          | security         | Role MEMBER denied access to: top up wallet
```

### 4.3 PostgreSQL Reporting SQL Views Proof (`TC-18`)
```text
SELECT category_code, category_name, monthly_budget, posted_spent, remaining_budget, percent_used, budget_status
FROM v_category_budget_status;

 category_code |    category_name    | monthly_budget | posted_spent | remaining_budget | percent_used | budget_status 
---------------+---------------------+----------------+--------------+------------------+--------------+---------------
 CAT-LEISURE   | Coffee & Leisure    |         800.00 |       860.00 |           -60.00 |        107.5 | OVER_BUDGET
 CAT-SCHOOL    | School & Supplies   |        1500.00 |       640.00 |           860.00 |         42.7 | OK
 CAT-FOOD      | Food & Dining       |        4500.00 |       885.00 |          3615.00 |         19.7 | OK
 CAT-TRANS     | Transport & Commute |        1800.00 |       150.00 |          1650.00 |          8.3 | OK
 CAT-BILLS     | Bills & Load        |        2000.00 |         0.00 |          2000.00 |          0.0 | OK
(5 rows)
```

---

## 5. Defects Found, Root-Cause Fix, and Retest Log

| Defect ID | Test Case | Severity | Observed Failure (Run #1) | Root Cause | Resolution Applied | Retest Result (Run #2 & #3) |
|---|---|---|---|---|---|---|
| **DEF-01** | `TC-09` (`RPT-02`) | High | Summary Report returned `TotalPosted = PHP 3,485.00` instead of expected `PHP 1,935.00` for range `2026-11-01..2026-11-23`. | In `FinanceService.getSummaryReport()`, chaining `LEFT JOIN voucher_items vi` followed by `LEFT JOIN expense_vouchers ev ON ... AND ev.status = 'POSTED' AND ev.expense_date BETWEEN ? AND ?` kept `vi` rows even when `ev` did not match (`DRAFT` of `₱950` and Nov 25 test vouchers of `₱200 + ₱400 = ₱1,550`), causing `SUM(vi.quantity * vi.unit_price)` to include excluded items (`1,935 + 1,550 = 3,485`). | Refactored `catSql` in `FinanceService.java` to use a CTE (`WITH posted_lines AS (SELECT ... FROM voucher_items vi JOIN expense_vouchers ev ON ... WHERE ev.status = 'POSTED' AND ev.expense_date BETWEEN ? AND ?)`) and `LEFT JOIN posted_lines` from `categories`. | **PASS** (`TotalPosted = PHP 1,935.00`, `ExcludedDrafts = 1 / PHP 950.00`). |

---

## 6. Known / Unresolved Limitations
1. **In-Memory Session Store:** Active session tokens are stored in `ConcurrentHashMap` inside `AuthService.java`. Restarting `ApiServer` invalidates active browser sessions and requires signing in again (acceptable for a single-node local deployment).
2. **Local HTTP Transport:** For classroom demonstration on `127.0.0.1:8080`, traffic uses local HTTP with `HttpOnly; SameSite=Lax` cookies. Deploying over a public network would require placing the server behind an HTTPS/TLS reverse proxy and adding the `Secure` cookie attribute.
3. **Single Currency (PHP):** All balances, budgets, and reports are denominated strictly in Philippine Pesos (₱) without foreign-exchange conversion.
