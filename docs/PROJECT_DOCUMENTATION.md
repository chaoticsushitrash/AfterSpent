# AfterSpent — Project Documentation
**CS 213 – Database Management System | SA 3 – Database Application Project**  
**Application Version:** v1.0.0  
**Target DBMS:** PostgreSQL 17  
**Application Stack:** Java 25 LTS (HTTP Server + JDBC `PreparedStatement`) · HTML/CSS/JavaScript Browser Client  
**Currency:** Philippine Peso (₱ / PHP)

> **Scope Note (Per Faculty Instruction):** Advanced database features (distributed database / data warehousing / reporting data mart — `ADV-01` / `TC-11`) are excluded from this project scope, and all three database design diagrams use **Crow's Foot notation**.

---

## 1. Problem Definition, Scope, Requirements, and Business Rules

### 1.1 Problem Statement
Students and young professionals commonly manage their daily Philippine Peso (₱) funds across multiple pockets—physical cash, e-wallets (GCash/Maya), bank accounts, and commute coin pouches—often while splitting recurring expenses with a roommate or family member. Tracking expenses manually in notes apps or spreadsheets creates four recurring failures:
1. **No atomicity or balance integrity:** Editing a receipt total without updating the wallet balance (or failing midway) leaves balances out of sync.
2. **No access boundaries for shared spending:** Giving a household/shared member access to log expenses exposes account settings, budget caps, and full financial history.
3. **No draft-vs-posted control:** Planned or tentative shopping lists get mixed into actual spending summaries, inflating totals.
4. **No proactive alerts:** Users only discover depleted wallets or overspent category budgets after running out of funds.

**Intended Users:**
- **Account Owner (`OWNER`):** The primary household/finance manager who configures wallets, alert thresholds, spending categories, monthly budget caps, and user accounts, approves or rejects member wallet creation requests, records top-ups/expenses, views all family spendings, and reviews financial reports and security audit logs.
- **Shared Member (`MEMBER`):** A trusted family member, roommate, or household contributor who can view active wallets, submit wallet creation requests for `OWNER` approval, and create/edit/search/post **their own** itemized expense vouchers (private from other users' spendings), while denied master record edits, sensitive reports, audit logs, and user management.

### 1.2 Project Scope
**In Scope:**
- End-to-end **Expense Management Workflow**: configure wallets & categories (plus `MEMBER` wallet request → `OWNER` approval workflow) → save or post itemized expense vouchers → atomically deduct wallet balance with row-level concurrency locking → record append-only audit log → generate Detailed, Summary (excluding drafts), and Exception reports.
- Wallet top-up (income/allowance deposit) atomic workflow.
- Role-Based Access Control (RBAC) and `MEMBER` spending privacy enforced on the Java application server, secure PBKDF2-SHA256 password hashing, Netflix-style profile accounts (`accounts`), least-privilege PostgreSQL database account, and parameterized SQL queries.
- Repeatable test plan and executed verification suite (`TC-01` to `TC-19`, excluding `TC-11` per faculty instruction — 18 active tests).

**Out of Scope:**
- Live bank/GCash API syncing or automated payment gateway charges.
- Multi-currency exchange conversion (all amounts are strictly PHP / ₱).
- Distributed database replication or OLAP data warehousing / data marts (omitted per faculty instruction).

### 1.3 Testable Requirements (Core vs. Enhancements)

| Req ID | Type | Requirement Statement |
|---|---|---|
| **FR-01** | Core | The system shall allow an authorized `OWNER` to create, view, search, update, and deactivate wallet and category records, and persist changes in PostgreSQL. |
| **FR-02** | Core | The system shall enforce entity and domain integrity using primary keys, foreign keys, `UNIQUE` codes (`wallet_code`, `category_code`, `voucher_no`, `username`), and `CHECK` constraints (`balance >= 0`, `quantity > 0`, `unit_price > 0`). |
| **FR-03** | Core | The system shall allow an authorized user (`OWNER` or `MEMBER`) to create multi-item expense vouchers as `DRAFT`, edit or delete unposted drafts, post vouchers atomically, and search vouchers by status or keyword. |
| **FR-04** | Enhancement | The system shall allow an `OWNER` to record atomic wallet top-ups (allowance/income deposits) that log the deposit and increment the wallet balance in one transaction. |
| **FR-05** | Enhancement | The system shall provide a Netflix-style login profile selector (`accounts` table) with selectable/uploadable character avatars, account deactivation/deletion controls, an interactive Day/Month/Year spending calendar, and a global keyword/filter search that identifies exact spending dates. |
| **FR-06** | Enhancement | The system shall allow a `MEMBER` to submit new wallet creation requests (`wallet_requests` table) with justification, and allow only an `OWNER` to approve (atomically provisioning the new wallet) or reject pending requests. |
| **FR-07** | Enhancement | The system shall allow an `OWNER` to transfer funds atomically between two active wallets using deadlock-safe ascending `wallet_id` row locking (`ORDER BY wallet_id ASC FOR UPDATE`), enforce `POSTED` voucher immutability via PostgreSQL triggers, expose read-only SQL reporting views (`v_category_budget_status`, `v_low_balance_wallets`, `v_posted_expense_details`), render visual category budget progress bars, and export all three financial reports to Excel-ready CSV. |
| **SEC-01** | Core | The system shall authenticate users with PBKDF2-SHA256 salted password hashes, establish an `HttpOnly` server-side session cookie on login, deny invalid passwords, and invalidate the session on logout. |
| **SEC-02** | Core | The system shall enforce a Role–Permission Matrix and spending privacy on the Java service layer (returning HTTP `403 Forbidden` to `MEMBER` requests targeting `OWNER`-only endpoints such as `/api/users`, `/api/reports/*`, `/api/audit-logs`, wallet/category mutations, wallet request approvals, or another user's vouchers), regardless of hidden UI controls. |
| **SEC-03** | Enhancement | The system shall record sensitive actions (`CREATE_DRAFT`, `POST_EXPENSE`, `WALLET_TOPUP`, `REQUEST_WALLET`, `APPROVE_WALLET_REQUEST`, `REJECT_WALLET_REQUEST`, `CREATE_USER`, `DEACTIVATE_USER`, `DELETE_ACCOUNT`, `ACCESS_DENIED`, `LOGIN_SUCCESS`, `LOGIN_FAILED`, `LOGIN_BLOCKED`) in an append-only `audit_logs` table accessible only with `SELECT, INSERT` privileges by the least-privilege DB role `afterspent_app`. |
| **TRX-01** | Core | When posting an expense voucher, the system shall insert/update the voucher header, insert all line items, deduct the wallet balance, and write an audit log entry inside a single ACID transaction. |
| **TRX-02** | Core | If any error occurs before commit (including a simulated failure after inserting the header and items), the system shall execute `ROLLBACK` so zero header/item rows persist and the wallet balance remains unchanged. |
| **TRX-03** | Core | When two concurrent sessions attempt to spend from the same wallet simultaneously, the system shall lock the wallet row with `SELECT ... FOR UPDATE` so only valid transactions commit and the wallet balance can never become negative. |
| **RPT-01** | Core | The system shall generate a **Detailed Expense Report** for `OWNER` users listing posted itemized expenses filtered by date range, wallet, and/or category, excluding `DRAFT` vouchers. |
| **RPT-02** | Core | The system shall generate a **Summary Report** for `OWNER` users showing grouped posted totals by category (with budget remaining) and by wallet, strictly excluding `DRAFT` vouchers. |
| **RPT-03** | Core | The system shall generate an **Exception Report** for `OWNER` users flagging active wallets with `balance <= low_balance_threshold` and active categories whose posted spending meets or exceeds `monthly_budget`. |

### 1.4 Business Rules
1. **Role Restrictions & Spending Privacy:** Only `OWNER` may create/edit/deactivate wallets, categories, or user accounts, approve/reject wallet requests, post wallet top-ups, view all family spendings, view financial reports, or view audit logs. `MEMBER` may view active wallets/categories, submit wallet creation requests for `OWNER` approval, and create/edit/post/search only their own (`created_by`) expense vouchers.
2. **Valid Financial Values:** Wallet `balance >= 0.00`, `low_balance_threshold >= 0.00`, category `monthly_budget >= 0.00`, line item `quantity > 0`, `unit_price > 0.00`, top-up `amount > 0.00`.
3. **Posting Preconditions (Transaction Guards):**
   - A voucher must have at least one line item referencing an active category.
   - The target wallet must be active (`is_active = TRUE`).
   - The locked wallet's current `balance` must be `>= total_amount`; otherwise the transaction rolls back with HTTP `409 Conflict`.
4. **Immutability of Posted Financial History:** Once an expense voucher reaches `POSTED` status, it cannot be deleted or edited. Only `DRAFT` vouchers may be deleted.
5. **Deactivation Over Deletion:** Users, wallets, and categories are deactivated (`is_active = FALSE`) rather than hard-deleted so historical foreign-key references remain intact. The database role `afterspent_app` does not even hold `DELETE` privilege on `users`, `wallets`, `categories`, `wallet_topups`, or `audit_logs`.
6. **Self-Lockout Prevention:** An `OWNER` cannot deactivate their own currently logged-in account.

---

## 2. System and Database Design

### 2.1 Client–Server Architecture

> **Standalone Printable SVG:** `docs/diagrams/01_architecture.svg`

The browser client never connects to PostgreSQL and never receives database credentials. Every request passes through the Java 25 Application/Service Layer, which handles authentication, server-side RBAC authorization, business rule validation, ACID transaction control, and parameterized JDBC execution using the least-privilege PostgreSQL role `afterspent_app`.

```mermaid
flowchart LR
    subgraph Client["Client Tier (Web Browser)"]
        UI["AfterSpent Web UI\n(HTML / CSS / JS)\nNo DB credentials"]
    end

    subgraph AppServer["Application / Service Tier (Java 25 LTS — 127.0.0.1:8080)"]
        HTTP["ApiServer\n(Multi-threaded HTTP/JSON Router)"]
        AUTH["AuthService\n- PBKDF2-SHA256 Password Verification\n- HttpOnly Session Cookie Auth\n- Server-Side RBAC (OWNER vs MEMBER)"]
        BIZ["FinanceService\n- Business Rule Validation\n- ACID Transactions (COMMIT / ROLLBACK)\n- Row Locking (SELECT ... FOR UPDATE)\n- Parameterized JDBC PreparedStatements"]
    end

    subgraph Database["Database Tier (PostgreSQL 17 — localhost:5432)"]
        PG[("afterspent_db\nRole: afterspent_app (Least Privilege)\n9 Normalized Tables (3NF)\nPK / FK / UNIQUE / CHECK / 12 Indexes")]
    end

    UI -- "1. HTTPS/HTTP JSON Requests\n+ HttpOnly Session Cookie" --> HTTP
    HTTP -- "2. Validate Session &\nCheck Role-Permission Matrix" --> AUTH
    AUTH -- "3. Authorized User Context\n(or 401 / 403 + Audit Log)" --> BIZ
    BIZ -- "4. JDBC Parameterized SQL\n(BEGIN / FOR UPDATE / DML / COMMIT)" --> PG
    PG -- "5. Committed Result / Lock Release /\nConstraint Error" --> BIZ
    BIZ -- "6. JSON Response (PHP Totals / Status)" --> HTTP
    HTTP -- "7. Render Updated UI / Alert" --> UI
```

#### Main Workflow Walkthrough (Posting an Itemized Expense Voucher)
1. **Request Submission:** A logged-in `MEMBER` (or `OWNER`) fills out the Expense Voucher form in the browser (selecting wallet `WAL-GCASH`, merchant `National Book Store`, and two itemized lines) and clicks **Post Expense**. The browser sends `POST /api/vouchers` with JSON payload and the `AFTERSPENT_SESSION` cookie.
2. **Authentication & Authorization (`ApiServer` → `AuthService`):** `ApiServer` extracts the session token from the cookie, verifies the active session in `AuthService` (returning `401` if missing/expired), and verifies the user is authorized to post expenses.
3. **Business Rules & Row Locking (`FinanceService`):** `FinanceService` validates all quantities, prices, and active categories, starts a JDBC transaction (`conn.setAutoCommit(false)`), and executes `SELECT wallet_code, balance, is_active FROM wallets WHERE wallet_id = ? FOR UPDATE` to lock the wallet row in PostgreSQL.
4. **Atomic Multi-Step Write:** After confirming `is_active = TRUE` and `balance >= total_amount`, the service executes parameterized inserts into `expense_vouchers` (`status = 'POSTED'`) and `voucher_items`, updates `wallets.balance = balance - total_amount`, and inserts a `POST_EXPENSE` entry into `audit_logs`.
5. **Commit or Rollback:** If every step succeeds, `conn.commit()` persists all four changes atomically and releases the row lock. If any step throws an exception (insufficient balance, constraint violation, or simulated failure), `conn.rollback()` undoes every write and returns an error JSON message.
6. **Response:** `ApiServer` returns HTTP `201 Created` with the saved voucher JSON, and the browser updates the voucher table and wallet balance immediately.

---

### 2.2 Role–Permission Matrix

| Function / Endpoint | `OWNER` (Admin) | `MEMBER` (Shared Contributor) | Server Enforcement |
|---|---|---|---|
| Sign in / Sign out (`/api/auth/*`) | Allowed | Allowed | PBKDF2-SHA256 verification + `HttpOnly` cookie |
| View dashboard, wallets, categories (`GET /api/dashboard`, `/api/wallets`, `/api/categories`) | Allowed | Allowed | Requires valid session (`401` otherwise) |
| Create / update / deactivate wallets (`POST/PUT /api/wallets`) | Allowed | **Denied (403)** (can submit `POST /api/wallet-requests`) | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| Approve / reject wallet requests (`POST /api/wallet-requests/{id}/approve\|reject`) | Allowed (all requests) | **Denied (403)** (views own requests only) | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| Record wallet top-up or transfer (`POST /api/wallets/{id}/topup`, `POST /api/wallets/transfer`) | Allowed | **Denied (403)** | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| Create / update / deactivate categories (`POST/PUT /api/categories`) | Allowed | **Denied (403)** | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| Create, edit, delete draft, search & post expense vouchers (`/api/vouchers*`, `/api/search`) | Allowed (**all users**) | Allowed (**own vouchers only**) | Server scopes `MEMBER` queries/mutations to `created_by` |
| Generate Detailed, Summary, & Exception reports (`GET /api/reports/*`) | Allowed | **Denied (403)** | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| View, create, update, deactivate user accounts (`/api/users*`) | Allowed | **Denied (403)** | `auth.requireOwner()` + `ACCESS_DENIED` audit log |
| View security audit log (`GET /api/audit-logs`) | Allowed | **Denied (403)** | `auth.requireOwner()` + `ACCESS_DENIED` audit log |

---

### 2.3 Three Levels of Database Design (Crow's Foot Notation)

All three ERDs below use **Crow's Foot notation** with consistent naming across levels.

#### Level 1 — Conceptual ERD (Crow's Foot)
> **Standalone Printable SVG:** `docs/diagrams/02_conceptual_erd_crowsfoot.svg`

*Answers: What core business entities does AfterSpent track and how do they relate? (No DBMS data types, keys, or implementation details.)*

```mermaid
erDiagram
    USER ||--|| ACCOUNT : "owns profile"
    USER ||--o{ WALLET : "creates"
    USER ||--o{ WALLET_REQUEST : "submits / reviews"
    USER ||--o{ EXPENSE_VOUCHER : "records"
    USER ||--o{ WALLET_TOPUP : "deposits"
    USER ||--o{ AUDIT_LOG : "triggers"
    WALLET |o--o{ WALLET_REQUEST : "provisions"
    WALLET ||--o{ EXPENSE_VOUCHER : "funds"
    WALLET ||--o{ WALLET_TOPUP : "receives"
    EXPENSE_VOUCHER }|--|{ CATEGORY : "categorizes items in"
```

*Conceptual Relationship Summary (8 Business Entities):*
- One `USER` owns exactly one `ACCOUNT` login/character profile (1:1), creates zero-to-many `WALLET`s, submits or reviews zero-to-many `WALLET_REQUEST`s, records zero-to-many `EXPENSE_VOUCHER`s, logs zero-to-many `WALLET_TOPUP`s, and triggers zero-to-many `AUDIT_LOG` entries.
- One `WALLET` funds zero-to-many `EXPENSE_VOUCHER`s, receives zero-to-many `WALLET_TOPUP`s, and may optionally be provisioned from an approved `WALLET_REQUEST` (0..1 : 0..N).
- An `EXPENSE_VOUCHER` has a **many-to-many (M:N)** relationship with `CATEGORY` because a single receipt can include items from multiple categories (e.g., Food and School Supplies), and each category appears across many expense vouchers.

---

#### Level 2 — Logical ERD (Crow's Foot, Normalized to 3NF)
> **Standalone Printable SVG:** `docs/diagrams/03_logical_erd_crowsfoot.svg`

*Answers: How is data structured into normalized relations with PKs, FKs, optionality, and associative entities to eliminate redundancy?*

The M:N relationship between `EXPENSE_VOUCHER` and `CATEGORY` is resolved by the associative entity **`VOUCHER_ITEM`**.

```mermaid
erDiagram
    USER {
        int user_id PK
        string username UK "required"
        string full_name "required"
        string password_hash "required"
        string role "required"
        boolean is_active "required"
        datetime created_at "required"
    }

    ACCOUNT {
        int account_id PK
        int user_id FK,UK "required"
        string display_name "required"
        string avatar_key "required"
        string custom_avatar_path "optional"
        boolean show_on_login "required"
        string account_status "required"
        datetime updated_at "required"
    }

    WALLET {
        int wallet_id PK
        string wallet_code UK "required"
        string wallet_name "required"
        string wallet_type "required"
        decimal balance "required"
        decimal low_balance_threshold "required"
        boolean is_active "required"
        int created_by FK "required"
        datetime created_at "required"
        datetime updated_at "required"
    }

    CATEGORY {
        int category_id PK
        string category_code UK "required"
        string category_name UK "required"
        decimal monthly_budget "required"
        boolean is_active "required"
        datetime created_at "required"
    }

    EXPENSE_VOUCHER {
        int voucher_id PK
        string voucher_no UK "required"
        int wallet_id FK "required"
        int created_by FK "required"
        string merchant_name "required"
        date expense_date "required"
        string status "required"
        decimal total_amount "required (controlled summary)"
        text notes "optional"
        datetime posted_at "optional"
        datetime created_at "required"
    }

    VOUCHER_ITEM {
        int item_id PK
        int voucher_id FK "required"
        int category_id FK "required"
        string item_description "required"
        int quantity "required"
        decimal unit_price "required"
    }

    WALLET_TOPUP {
        int topup_id PK
        int wallet_id FK "required"
        int created_by FK "required"
        string source_name "required"
        decimal amount "required"
        date topup_date "required"
        text notes "optional"
        datetime created_at "required"
    }

    AUDIT_LOG {
        int audit_id PK
        int user_id FK "required"
        string action_type "required"
        string entity_name "required"
        int entity_id "optional"
        text details "required"
        datetime created_at "required"
    }

    WALLET_REQUEST {
        int request_id PK
        int requested_by FK "required"
        string wallet_code "required"
        string wallet_name "required"
        string wallet_type "required"
        decimal initial_balance "required"
        decimal low_balance_threshold "required"
        text reason "required"
        string status "required"
        int reviewed_by FK "optional"
        text review_notes "optional"
        datetime reviewed_at "optional"
        int created_wallet_id FK "optional"
        datetime created_at "required"
    }

    USER ||--|| ACCOUNT : "owns"
    USER ||--o{ WALLET : "creates"
    USER ||--o{ WALLET_REQUEST : "submits / reviews"
    USER ||--o{ EXPENSE_VOUCHER : "records"
    USER ||--o{ WALLET_TOPUP : "deposits"
    USER ||--o{ AUDIT_LOG : "generates"
    WALLET |o--o{ WALLET_REQUEST : "provisions"
    WALLET ||--o{ EXPENSE_VOUCHER : "funds"
    WALLET ||--o{ WALLET_TOPUP : "receives"
    EXPENSE_VOUCHER ||--|{ VOUCHER_ITEM : "contains"
    CATEGORY ||--o{ VOUCHER_ITEM : "classifies"
```

##### Normalization Justification (1NF → 2NF → 3NF)
- **First Normal Form (1NF):** Every column holds atomic values (no comma-separated item lists or repeating columns). Multiple items per receipt are stored as separate rows in `voucher_items`. Every table has an explicit surrogate primary key.
- **Second Normal Form (2NF):** Every table has a single-column primary key (`user_id`, `account_id`, `wallet_id`, `category_id`, `voucher_id`, `item_id`, `topup_id`, `audit_id`, `request_id`), so no partial dependencies on a composite key exist.
- **Third Normal Form (3NF):** Every non-key attribute depends solely on its table's primary key—no transitive dependencies exist:
  - Login profile/character attributes live in `accounts` (1:1 via `user_id`), cleanly separated from authentication credentials/roles in `users`.
  - Pending member wallet proposals live in `wallet_requests` until approved, preventing unapproved proposals from polluting live `wallets`.
  - Category names and monthly budgets live only in `categories` (referenced via `category_id` FK in `voucher_items`).
  - Wallet names, types, and thresholds live only in `wallets` (referenced via `wallet_id` FK).
  - User full names and roles live only in `users` (referenced via `user_id`/`created_by`/`requested_by`/`reviewed_by` FKs).
  - `voucher_items` intentionally omits a stored `line_total` column (`quantity * unit_price` is computed dynamically in SQL queries to prevent update anomalies).
- **Documented Deliberate Exception (`expense_vouchers.total_amount`):** Storing `total_amount` on the header table is a controlled, documented denormalization. It is computed exclusively inside the server's ACID transaction from the exact sum of `voucher_items` at creation/posting time, and posted vouchers are immutable. This preserves an exact financial snapshot for ledger lists and wallet-level reporting without rescanning all line items.

---

#### Level 3 — Physical ERD (Crow's Foot — PostgreSQL 17 Implementation)
> **Standalone Printable SVG:** `docs/diagrams/04_physical_erd_crowsfoot.svg`

*Answers: How is the design physically implemented in PostgreSQL 17? Matches `sql/02_schema.sql` 1-to-1.*

**Notation Legend:** Crow's Foot cardinalities (`||` = one, `o{` = zero or many, `|{` = one or many); `PK` = Primary Key, `FK` = Foreign Key, `UK` = Unique Constraint; `NN` = `NOT NULL`, `CHK` = `CHECK` constraint, `IDX` = Secondary Index.

```mermaid
erDiagram
    users {
        SERIAL user_id PK "NN"
        VARCHAR_50 username UK "NN"
        VARCHAR_100 full_name "NN"
        VARCHAR_255 password_hash "NN"
        VARCHAR_20 role "NN CHK(OWNER,MEMBER)"
        BOOLEAN is_active "NN DEFAULT TRUE"
        TIMESTAMP created_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    accounts {
        SERIAL account_id PK "NN"
        INTEGER user_id FK,UK "NN REF users(user_id) CASCADE"
        VARCHAR_100 display_name "NN"
        VARCHAR_30 avatar_key "NN DEFAULT nerd CHK(nerd..custom)"
        VARCHAR_255 custom_avatar_path "NULL"
        BOOLEAN show_on_login "NN DEFAULT TRUE IDX"
        VARCHAR_20 account_status "NN DEFAULT ACTIVE CHK(ACTIVE,DEACTIVATED,DELETED) IDX"
        TIMESTAMP updated_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    wallets {
        SERIAL wallet_id PK "NN"
        VARCHAR_20 wallet_code UK "NN"
        VARCHAR_100 wallet_name "NN"
        VARCHAR_30 wallet_type "NN CHK(CASH,E_WALLET,BANK,SAVINGS)"
        NUMERIC_12_2 balance "NN DEFAULT 0.00 CHK(>=0)"
        NUMERIC_12_2 low_balance_threshold "NN DEFAULT 500.00 CHK(>=0)"
        BOOLEAN is_active "NN DEFAULT TRUE"
        INTEGER created_by FK "NN REF users(user_id) RESTRICT"
        TIMESTAMP created_at "NN DEFAULT CURRENT_TIMESTAMP"
        TIMESTAMP updated_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    categories {
        SERIAL category_id PK "NN"
        VARCHAR_20 category_code UK "NN"
        VARCHAR_80 category_name UK "NN"
        NUMERIC_12_2 monthly_budget "NN DEFAULT 0.00 CHK(>=0)"
        BOOLEAN is_active "NN DEFAULT TRUE"
        TIMESTAMP created_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    expense_vouchers {
        SERIAL voucher_id PK "NN"
        VARCHAR_30 voucher_no UK "NN"
        INTEGER wallet_id FK "NN IDX REF wallets(wallet_id) RESTRICT"
        INTEGER created_by FK "NN IDX REF users(user_id) RESTRICT"
        VARCHAR_120 merchant_name "NN"
        DATE expense_date "NN IDX(status,expense_date)"
        VARCHAR_15 status "NN DEFAULT DRAFT CHK(DRAFT,POSTED)"
        NUMERIC_12_2 total_amount "NN DEFAULT 0.00 CHK(>=0)"
        TEXT notes "NULL"
        TIMESTAMP posted_at "NULL"
        TIMESTAMP created_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    voucher_items {
        SERIAL item_id PK "NN"
        INTEGER voucher_id FK "NN IDX REF expense_vouchers CASCADE"
        INTEGER category_id FK "NN IDX REF categories RESTRICT"
        VARCHAR_150 item_description "NN"
        INTEGER quantity "NN DEFAULT 1 CHK(>0)"
        NUMERIC_12_2 unit_price "NN CHK(>0)"
    }

    wallet_topups {
        SERIAL topup_id PK "NN"
        INTEGER wallet_id FK "NN IDX(wallet_id,topup_date) REF wallets RESTRICT"
        INTEGER created_by FK "NN REF users(user_id) RESTRICT"
        VARCHAR_120 source_name "NN"
        NUMERIC_12_2 amount "NN CHK(>0)"
        DATE topup_date "NN"
        TEXT notes "NULL"
        TIMESTAMP created_at "NN DEFAULT CURRENT_TIMESTAMP"
    }

    audit_logs {
        SERIAL audit_id PK "NN"
        INTEGER user_id FK "NN IDX REF users(user_id) RESTRICT"
        VARCHAR_50 action_type "NN"
        VARCHAR_50 entity_name "NN"
        INTEGER entity_id "NULL"
        TEXT details "NN"
        TIMESTAMP created_at "NN IDX(DESC) DEFAULT CURRENT_TIMESTAMP"
    }

    wallet_requests {
        SERIAL request_id PK "NN"
        INTEGER requested_by FK "NN IDX REF users(user_id) RESTRICT"
        VARCHAR_20 wallet_code "NN"
        VARCHAR_100 wallet_name "NN"
        VARCHAR_30 wallet_type "NN CHK(CASH,E_WALLET,BANK,SAVINGS)"
        NUMERIC_12_2 initial_balance "NN DEFAULT 0.00 CHK(>=0)"
        NUMERIC_12_2 low_balance_threshold "NN DEFAULT 500.00 CHK(>=0)"
        TEXT reason "NN"
        VARCHAR_20 status "NN DEFAULT PENDING CHK(PENDING,APPROVED,REJECTED) IDX"
        INTEGER reviewed_by FK "NULL REF users(user_id) RESTRICT"
        TEXT review_notes "NULL"
        TIMESTAMP reviewed_at "NULL"
        INTEGER created_wallet_id FK "NULL REF wallets(wallet_id) SET NULL"
        TIMESTAMP created_at "NN IDX(DESC) DEFAULT CURRENT_TIMESTAMP"
    }

    users ||--|| accounts : "user_id"
    users ||--o{ wallets : "created_by"
    users ||--o{ wallet_requests : "requested_by / reviewed_by"
    users ||--o{ expense_vouchers : "created_by"
    users ||--o{ wallet_topups : "created_by"
    users ||--o{ audit_logs : "user_id"
    wallets |o--o{ wallet_requests : "created_wallet_id"
    wallets ||--o{ expense_vouchers : "wallet_id"
    wallets ||--o{ wallet_topups : "wallet_id"
    expense_vouchers ||--|{ voucher_items : "voucher_id"
    categories ||--o{ voucher_items : "category_id"
```

---

### 2.4 Data Dictionary

| Table | Column | PostgreSQL Type | Keys / Constraints | Valid Values / Meaning |
|---|---|---|---|---|
| `users` | `user_id` | `SERIAL` | `PK` | Auto-incrementing unique user identifier |
| `users` | `username` | `VARCHAR(50)` | `NOT NULL, UNIQUE` | Lowercase login handle (e.g., `owner`, `member`) |
| `users` | `full_name` | `VARCHAR(100)` | `NOT NULL` | Display name of the user |
| `users` | `password_hash` | `VARCHAR(255)` | `NOT NULL` | Salted `pbkdf2_sha256$120000$<salt>$<hash>` digest |
| `users` | `role` | `VARCHAR(20)` | `NOT NULL, CHECK` | `'OWNER'` or `'MEMBER'` |
| `users` | `is_active` | `BOOLEAN` | `NOT NULL, DEFAULT TRUE` | `TRUE` = can sign in; `FALSE` = deactivated |
| `users` | `created_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Account creation timestamp |
| `accounts` | `account_id` | `SERIAL` | `PK` | Auto-incrementing login profile/account identifier |
| `accounts` | `user_id` | `INTEGER` | `NOT NULL, UNIQUE, FK → users(user_id) CASCADE` | 1:1 link to authentication user record |
| `accounts` | `display_name` | `VARCHAR(100)` | `NOT NULL` | Display label shown on Netflix-style login card |
| `accounts` | `avatar_key` | `VARCHAR(30)` | `NOT NULL, DEFAULT 'nerd', CHECK` | `'nerd'`, `'pizza'`, `'suncat'`, `'ghost'`, `'eepy'`, `'dum'`, or `'custom'` |
| `accounts` | `custom_avatar_path` | `VARCHAR(255)` | `NULL` | Local path to uploaded custom sticker image (`/assets/uploads/...`) |
| `accounts` | `show_on_login` | `BOOLEAN` | `NOT NULL, DEFAULT TRUE` | Controls whether profile card is saved on login screen |
| `accounts` | `account_status` | `VARCHAR(20)` | `NOT NULL, DEFAULT 'ACTIVE', CHECK` | `'ACTIVE'`, `'DEACTIVATED'`, or `'DELETED'` |
| `accounts` | `updated_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Last profile update timestamp |
| `wallets` | `wallet_id` | `SERIAL` | `PK` | Unique wallet identifier |
| `wallets` | `wallet_code` | `VARCHAR(20)` | `NOT NULL, UNIQUE` | Short unique code (e.g., `WAL-CASH`, `WAL-GCASH`) |
| `wallets` | `wallet_name` | `VARCHAR(100)` | `NOT NULL` | Descriptive wallet name |
| `wallets` | `wallet_type` | `VARCHAR(30)` | `NOT NULL, CHECK` | `'CASH'`, `'E_WALLET'`, `'BANK'`, `'SAVINGS'` |
| `wallets` | `balance` | `NUMERIC(12,2)` | `NOT NULL, DEFAULT 0.00, CHECK (>= 0)` | Current PHP balance; never negative |
| `wallets` | `low_balance_threshold` | `NUMERIC(12,2)` | `NOT NULL, DEFAULT 500.00, CHECK (>= 0)` | Exception report alert threshold in PHP |
| `wallets` | `is_active` | `BOOLEAN` | `NOT NULL, DEFAULT TRUE` | Soft-deactivation flag |
| `wallets` | `created_by` | `INTEGER` | `NOT NULL, FK → users(user_id)` | Owner who created the wallet |
| `wallets` | `created_at` / `updated_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Creation and last balance/detail update time |
| `categories` | `category_id` | `SERIAL` | `PK` | Unique category identifier |
| `categories` | `category_code` | `VARCHAR(20)` | `NOT NULL, UNIQUE` | Short unique code (e.g., `CAT-FOOD`) |
| `categories` | `category_name` | `VARCHAR(80)` | `NOT NULL, UNIQUE` | Unique category label |
| `categories` | `monthly_budget` | `NUMERIC(12,2)` | `NOT NULL, DEFAULT 0.00, CHECK (>= 0)` | Target monthly budget cap in PHP (`0.00` = uncapped) |
| `categories` | `is_active` | `BOOLEAN` | `NOT NULL, DEFAULT TRUE` | Soft-deactivation flag |
| `categories` | `created_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Creation timestamp |
| `expense_vouchers` | `voucher_id` | `SERIAL` | `PK` | Unique voucher identifier |
| `expense_vouchers` | `voucher_no` | `VARCHAR(30)` | `NOT NULL, UNIQUE` | Human-readable voucher reference (`EXP-YYYYMMDD-...`) |
| `expense_vouchers` | `wallet_id` | `INTEGER` | `NOT NULL, FK → wallets(wallet_id)` | Wallet charged when posted |
| `expense_vouchers` | `created_by` | `INTEGER` | `NOT NULL, FK → users(user_id)` | User who recorded the expense |
| `expense_vouchers` | `merchant_name` | `VARCHAR(120)` | `NOT NULL` | Store, vendor, or payee name |
| `expense_vouchers` | `expense_date` | `DATE` | `NOT NULL` | Transaction date used in report date filters |
| `expense_vouchers` | `status` | `VARCHAR(15)` | `NOT NULL, DEFAULT 'DRAFT', CHECK` | `'DRAFT'` (unposted) or `'POSTED'` (finalized) |
| `expense_vouchers` | `total_amount` | `NUMERIC(12,2)` | `NOT NULL, DEFAULT 0.00, CHECK (>= 0)` | Sum of line items in PHP |
| `expense_vouchers` | `notes` | `TEXT` | `NULL` | Optional memo |
| `expense_vouchers` | `posted_at` | `TIMESTAMP` | `NULL` | Populated upon posting; `NULL` while `DRAFT` |
| `expense_vouchers` | `created_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Voucher creation timestamp |
| `voucher_items` | `item_id` | `SERIAL` | `PK` | Unique line-item identifier |
| `voucher_items` | `voucher_id` | `INTEGER` | `NOT NULL, FK → expense_vouchers(voucher_id) CASCADE` | Parent expense voucher |
| `voucher_items` | `category_id` | `INTEGER` | `NOT NULL, FK → categories(category_id)` | Category assigned to this line item |
| `voucher_items` | `item_description` | `VARCHAR(150)` | `NOT NULL` | Name/description of item purchased |
| `voucher_items` | `quantity` | `INTEGER` | `NOT NULL, DEFAULT 1, CHECK (> 0)` | Positive integer unit count |
| `voucher_items` | `unit_price` | `NUMERIC(12,2)` | `NOT NULL, CHECK (> 0)` | Positive unit cost in PHP |
| `wallet_topups` | `topup_id` | `SERIAL` | `PK` | Unique top-up identifier |
| `wallet_topups` | `wallet_id` | `INTEGER` | `NOT NULL, FK → wallets(wallet_id)` | Wallet credited |
| `wallet_topups` | `created_by` | `INTEGER` | `NOT NULL, FK → users(user_id)` | Owner who logged the deposit |
| `wallet_topups` | `source_name` | `VARCHAR(120)` | `NOT NULL` | Funding source (e.g., Weekly Allowance, Freelance) |
| `wallet_topups` | `amount` | `NUMERIC(12,2)` | `NOT NULL, CHECK (> 0)` | Deposit amount in PHP |
| `wallet_topups` | `topup_date` | `DATE` | `NOT NULL` | Date funds were received |
| `wallet_topups` | `notes` | `TEXT` | `NULL` | Optional deposit note |
| `wallet_topups` | `created_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Creation timestamp |
| `audit_logs` | `audit_id` | `SERIAL` | `PK` | Unique audit entry ID |
| `audit_logs` | `user_id` | `INTEGER` | `NOT NULL, FK → users(user_id)` | Acting user |
| `audit_logs` | `action_type` | `VARCHAR(50)` | `NOT NULL` | Event code (`POST_EXPENSE`, `ACCESS_DENIED`, `CREATE_USER`, etc.) |
| `audit_logs` | `entity_name` | `VARCHAR(50)` | `NOT NULL` | Affected table/module (`expense_vouchers`, `users`, `wallets`, `security`) |
| `audit_logs` | `entity_id` | `INTEGER` | `NULL` | Primary key of affected record (if applicable) |
| `audit_logs` | `details` | `TEXT` | `NOT NULL` | Human-readable summary of the event |
| `audit_logs` | `created_at` | `TIMESTAMP` | `NOT NULL, DEFAULT CURRENT_TIMESTAMP` | Exact event timestamp |
| `wallet_requests` | `request_id` | `SERIAL` | `PK` | Unique wallet approval request ID |
| `wallet_requests` | `requested_by` | `INTEGER` | `NOT NULL, FK → users(user_id)` | Member/user requesting the new wallet |
| `wallet_requests` | `wallet_code / wallet_name` | `VARCHAR(20)/(100)` | `NOT NULL` | Proposed unique code & descriptive wallet name |
| `wallet_requests` | `wallet_type` | `VARCHAR(30)` | `NOT NULL, CHECK` | `'CASH'`, `'E_WALLET'`, `'BANK'`, or `'SAVINGS'` |
| `wallet_requests` | `initial_balance / low_balance_threshold` | `NUMERIC(12,2)` | `NOT NULL, CHECK (>= 0)` | Proposed opening PHP balance & alert threshold |
| `wallet_requests` | `reason` | `TEXT` | `NOT NULL` | Justification submitted for Owner review |
| `wallet_requests` | `status` | `VARCHAR(20)` | `NOT NULL, DEFAULT 'PENDING', CHECK` | `'PENDING'`, `'APPROVED'`, or `'REJECTED'` |
| `wallet_requests` | `reviewed_by / review_notes / reviewed_at` | `INTEGER / TEXT / TIMESTAMP` | `NULL / FK → users(user_id)` | Owner who reviewed request, notes & timestamp |
| `wallet_requests` | `created_wallet_id` | `INTEGER` | `NULL, FK → wallets(wallet_id)` | Approved wallet ID created upon approval |

---

### 2.5 Key Design & Implementation Choices
1. **Exact Decimal Arithmetic (`NUMERIC(12,2)`):** Floating-point types (`FLOAT`/`DOUBLE`) introduce binary rounding errors in currency math. `NUMERIC(12,2)` in PostgreSQL paired with `java.math.BigDecimal` guarantees centavo-accurate PHP totals.
2. **Composite Reporting Index (`idx_vouchers_status_date`):** Both the Detailed and Summary reports filter by `status = 'POSTED'` and `expense_date BETWEEN ? AND ?`. A composite B-Tree index on `(status, expense_date)` directly accelerates these queries.
3. **Pessimistic Row Locking (`SELECT ... FOR UPDATE`):** Prevents the classic lost-update / double-spend race condition when two sessions draw from the same wallet simultaneously, backed up by the `CHECK (balance >= 0.00)` constraint as defense-in-depth.
4. **Tamper-Evident Least-Privilege Database Role (`afterspent_app`):** Granted `SELECT, INSERT` *only* on `audit_logs` (no `UPDATE` or `DELETE`), and no `DDL` privileges anywhere—so even if the application layer were compromised, audit history and table schemas cannot be erased.
5. **Externalized Credentials (`.env`):** `Config.java` reads `DB_URL`, `DB_USER`, and `DB_PASSWORD` from a local `.env` file excluded via `.gitignore`, ensuring zero hardcoded secrets in submitted source code.
6. **PostgreSQL Immutability Triggers & Reporting Views:** Two `BEFORE UPDATE OR DELETE` PL/pgSQL triggers (`trg_prevent_posted_voucher_mutation` and `trg_prevent_posted_item_mutation`) enforce `POSTED` financial immutability directly inside PostgreSQL (`SQLSTATE P0001`), even against direct SQL connections. Three read-only SQL views (`v_category_budget_status`, `v_low_balance_wallets`, `v_posted_expense_details`) provide live reporting snapshots without adding redundant tables.
7. **Deadlock-Safe Ordered Row Locking (`WALLET_TRANSFER`):** When moving funds between two wallets (`POST /api/wallets/transfer`), both rows are locked in ascending `wallet_id` order (`ORDER BY wallet_id ASC FOR UPDATE`), mathematically preventing circular wait deadlocks under concurrent opposite transfers.

---

### 2.6 Report Descriptions (All `OWNER`-Restricted)
1. **Detailed Expense Report (`GET /api/reports/detailed`):** Multi-table join across `expense_vouchers`, `voucher_items`, `wallets`, `categories`, and `users` listing individual posted line items with date range, wallet, and category filters plus PHP grand total.
2. **Summary Report (`GET /api/reports/summary`):** Aggregate `GROUP BY` report summarizing posted spending by category (comparing against `monthly_budget` and computing remaining budget) and by wallet. Strictly enforces `ev.status = 'POSTED'` so `DRAFT` vouchers never inflate spending totals (and explicitly displays the excluded draft count/total for verification).
3. **Exception Report (`GET /api/reports/exceptions`):** Actionable alert report identifying (a) active wallets whose `balance <= low_balance_threshold` along with the shortfall amount, and (b) active categories whose posted spending in the selected period meets or exceeds `monthly_budget`.
