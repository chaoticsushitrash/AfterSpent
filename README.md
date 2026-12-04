# AfterSpent — Personal & Shared Finance, Wallet & Budget Manager (v1.0.0)

**Course:** CS 213 – Database Management System (SA 3 – Database Application Project)  
**Instructor:** Ivy Kim D. Machica  
**Live Cloud Deployment:** https://afterspent.onrender.com/ *(Render Web Service + Managed PostgreSQL)*  
**Source Repository:** https://github.com/chaoticsushitrash/AfterSpent  
**Currency:** Philippine Peso (₱ / PHP)  
**Stack:** Java 25 LTS (Multi-threaded HTTP Server + JDBC `PreparedStatement` + PBKDF2-SHA256) · PostgreSQL 17.12 · HTML5/CSS3/Vanilla JS Browser Client

> **Faculty Scope Note:** Per faculty instruction, distributed database / OLAP data warehousing features (`ADV-01` / `TC-11`) are excluded from scope, and all three database design diagrams use **Crow's Foot notation**.

---

## Project Structure

```text
afterspent/
├── .env.example                    # Template for DB credentials (copy to .env; real .env excluded from submission)
├── Dockerfile                      # Cloud container build (OpenJDK 25 + PostgreSQL JDBC + static web assets)
├── render.yaml                     # Render Blueprint (Web Service + Managed PostgreSQL with AUTO_INIT_DB)
├── run.ps1 / start-afterspent.bat  # One-command auto-start PostgreSQL, compile, and launch AfterSpent
├── reset-db.ps1 / reset-db.bat     # One-command reset of afterspent_db to clean synthetic seed data
├── run-tests.bat                   # Runs the 18-case automated verification suite (TC-01 .. TC-19, excl. TC-11)
├── stop-db.ps1 / stop-db.bat       # Cleanly stops the local PostgreSQL 17 server
├── open-db-terminal.bat            # Opens psql connected as least-privilege role afterspent_app
├── open-pgadmin.bat                # Opens local pgAdmin 4 GUI
├── lib/
│   └── postgresql-42.7.5.jar       # Official PostgreSQL JDBC Driver
├── sql/
│   ├── 01_setup_db_and_role.sql    # Creates afterspent_db & least-privilege afterspent_app role
│   ├── 02_schema.sql               # 3NF physical schema (9 tables, PK/FK/UNIQUE/CHECK, 12 indexes, 2 PL/pgSQL triggers, 3 SQL views)
│   ├── 03_grants.sql               # Least-privilege table/view/sequence grants (append-only audit_logs, zero DDL)
│   └── 04_seed_data.sql            # Synthetic 2025–2026 PHP wallets, categories, vouchers, PBKDF2 test accounts
├── src/main/java/com/afterspent/
│   ├── ApiServer.java              # Client-Server HTTP/JSON API + static web host (16-thread pool)
│   ├── AuthService.java            # HttpOnly session auth, server-side RBAC, member privacy, audit logging
│   ├── FinanceService.java         # Core CRUD, ACID transactions, SELECT FOR UPDATE, deadlock-safe transfers, 3 reports
│   ├── PasswordUtil.java           # PBKDF2WithHmacSHA256 (120,000 iterations, random 16-byte salt)
│   ├── Db.java / Config.java       # JDBC connection factory (.env locally or DATABASE_URL in cloud + AUTO_INIT_DB)
│   ├── JsonUtil.java               # Dependency-free JSON parser/serializer
│   └── TestSuite.java              # Automated live verification suite (18 active test cases: TC-01 to TC-19, excl. TC-11)
├── web/                            # Browser client (zero DB credentials in browser)
│   ├── index.html
│   ├── styles.css
│   ├── app.js
│   └── assets/                     # Custom cat avatars, logo lockup, and login wallpaper
└── docs/
    ├── AfterSpent_CS213_Project_Paper.docx    # Editable Word submission paper (documentation + test report + 11 screenshots)
    ├── PROJECT_DOCUMENTATION.md               # Sections 1–2: Problem, Scope, Reqs, Architecture, 3 Crow's Foot ERDs, 3NF, Data Dictionary
    ├── TEST_PLAN_AND_REPORT.md                # Section 3: Test Plan, Traceability Matrix (18/18 PASS), DEF-01 Retest & DB Proof
    ├── LIVE_DEFENSE_GUIDE.md                  # Step-by-step 5–7 min classroom demonstration script & defense Q&A
    ├── diagrams/
    │   ├── 01_architecture.svg                # Three-Tier Client-Server Architecture Diagram
    │   ├── 02_conceptual_erd_crowsfoot.svg    # Level 1 Conceptual ERD (Crow's Foot — 8 Business Entities)
    │   ├── 03_logical_erd_crowsfoot.svg       # Level 2 Logical ERD (Crow's Foot, 3NF — 9 Relations)
    │   └── 04_physical_erd_crowsfoot.svg      # Level 3 Physical ERD (Crow's Foot — PostgreSQL 17, 9 Tables, 12 Indexes)
    └── screenshots/                           # 11 live test execution & PostgreSQL verification screenshots
```

---

## Key Features Implemented

- **9 Normalized PostgreSQL 17 Tables (3NF) & 12 Indexes:** `users`, `accounts`, `wallets`, `categories`, `expense_vouchers`, `voucher_items`, `wallet_topups`, `wallet_requests`, and append-only `audit_logs`.
- **Server-Side Security & Member Privacy:** PBKDF2-HMAC-SHA256 (120k iterations), `HttpOnly` session cookies, server-enforced Role–Permission Matrix (`AuthService.requireOwner()` → HTTP `403` + `ACCESS_DENIED` audit log), `MEMBER` spending privacy (`created_by` scoped), parameterized JDBC `PreparedStatement`s, and least-privilege DB role `afterspent_app` (`SQLSTATE 42501` on `DELETE`/`DROP` of `audit_logs`).
- **ACID Transactions, Concurrency & Deadlock Prevention:** Multi-step atomic expense posting, controlled `TC-06` mid-transaction rollback toggle, `SELECT ... FOR UPDATE` row locking against concurrent double-spends, and deadlock-safe wallet-to-wallet transfers (`ORDER BY wallet_id ASC FOR UPDATE`).
- **Database Triggers, Read-Only SQL Views & Financial Reports:** Two PL/pgSQL immutability triggers blocking direct SQL mutations on `POSTED` vouchers/items (`SQLSTATE P0001`), three read-only SQL reporting views (`v_category_budget_status`, `v_low_balance_wallets`, `v_posted_expense_details`), visual category budget progress bars, and `OWNER`-only Detailed, Summary (strictly excluding drafts), and Exception reports with Excel-ready UTF-8 BOM CSV export.

---

## Quick Start (Windows PowerShell)

1. **Launch AfterSpent locally:**
   ```powershell
   .\run.ps1
   ```
2. **Open in your browser:**  
   `http://localhost:8080` *(or visit the live cloud deployment at `https://afterspent.onrender.com/`)*
3. **Reset to clean synthetic seed data anytime:**
   ```powershell
   .\reset-db.ps1
   ```
4. **Run the automated verification suite (18 / 18 active tests — while AfterSpent is running):**
   ```powershell
   .\run.ps1 -TestOnly
   ```

---

## Fresh Setup on Another Machine (For Evaluator / Grading)

1. Install **Java JDK 21+** and **PostgreSQL 16/17**.
2. Initialize the database, schema, least-privilege grants, and synthetic seed data:
   ```powershell
   psql -U postgres -f sql/01_setup_db_and_role.sql
   psql -U postgres -d afterspent_db -f sql/02_schema.sql
   psql -U postgres -d afterspent_db -f sql/03_grants.sql
   psql -U postgres -d afterspent_db -f sql/04_seed_data.sql
   ```
3. Copy `.env.example` to `.env` and confirm `DB_PASSWORD` matches the password assigned to `afterspent_app` in `sql/01_setup_db_and_role.sql`:
   ```powershell
   Copy-Item .env.example .env
   ```
4. Run `.\run.ps1` and open `http://localhost:8080`.

> **Security Note:** Real runtime `.env` credentials are excluded from this submission package and Git repository; `.env.example` documents all required configuration keys.

---

## Sample Synthetic Accounts

| Username | Password | Display Name | Role | Permitted Scope |
|---|---|---|---|---|
| `owner` | `OwnerPass123!` | Jam E. Jeep | `OWNER` | Full household admin: wallets, wallet approvals, top-ups, transfers, categories, all spendings, all 3 reports + CSV, user accounts, audit log |
| `member` | `MemberPass123!` | Wayne E. Bike | `MEMBER` | View wallets/categories, submit wallet creation requests for `OWNER` approval, create/edit/delete drafts & post **own** expenses only; **denied** admin tools, reports, user management, and audit log (HTTP `403 Forbidden` enforced on server) |
