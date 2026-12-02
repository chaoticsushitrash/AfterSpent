# AfterSpent — Personal & Shared Finance, Wallet & Budget Manager (v1.0.0)

**Course:** CS 213 – Database Management System (SA 3 – Database Application Project)  
**Currency:** Philippine Peso (₱ / PHP)  
**Stack:** Java 25 LTS (Multi-threaded HTTP Server + JDBC `PreparedStatement` + PBKDF2-SHA256) · PostgreSQL 17.12 · HTML/CSS/JS Browser Client

---

## Project Structure

```text
afterspent/
├── .env.example                    # Template for DB credentials (copy to .env; EXCLUDE .env from submission!)
├── run.ps1                         # One-command auto-start PostgreSQL, compile, and launch AfterSpent
├── reset-db.ps1                    # One-command reset of afterspent_db to clean synthetic seed data
├── stop-db.ps1                     # Cleanly stops the local PostgreSQL 17 server
├── lib/
│   └── postgresql-42.7.5.jar       # Official PostgreSQL JDBC Driver
├── sql/
│   ├── 01_setup_db_and_role.sql    # Creates afterspent_db & least-privilege afterspent_app role
│   ├── 02_schema.sql               # 3NF physical schema (7 tables, PK/FK/UNIQUE/CHECK, 8 indexes)
│   ├── 03_grants.sql               # Least-privilege table/sequence grants (append-only audit_logs)
│   └── 04_seed_data.sql            # Synthetic PHP wallets, categories, vouchers, PBKDF2 test accounts
├── src/main/java/com/afterspent/
│   ├── ApiServer.java              # Client-Server HTTP API + static web host (16-thread pool)
│   ├── AuthService.java            # HttpOnly session auth, server-side RBAC, audit logging
│   ├── FinanceService.java         # Core CRUD, ACID transactions, SELECT FOR UPDATE, 3 reports
│   ├── PasswordUtil.java           # PBKDF2WithHmacSHA256 (120k iterations, random 16-byte salt)
│   ├── Db.java / Config.java       # JDBC connection factory & .env externalized credentials loader
│   ├── JsonUtil.java               # Dependency-free JSON parser/serializer
│   └── TestSuite.java              # Automated live verification suite (TC-01 to TC-14, excl. TC-11)
├── web/                            # Browser client (100% offline-ready, zero external CDNs)
│   ├── index.html
│   ├── styles.css
│   └── app.js
└── docs/
    ├── PROJECT_DOCUMENTATION.md               # Sections 1–2: Problem, Scope, Reqs, Architecture, 3 Crow's Foot ERDs, 3NF, Data Dictionary
    ├── TEST_PLAN_AND_REPORT.md                # Section 4: Test Plan, Traceability Matrix, Executed Results, DEF-01 Defect & Retest Proof
    ├── LIVE_DEFENSE_GUIDE.md                  # Step-by-step 5-7 min live classroom demo script & defense Q&A
    ├── AfterSpent_Complete_Submission_Report.html # Print-to-PDF all-in-one formatted submission document with embedded Crow's Foot SVGs
    └── diagrams/
        ├── 01_architecture.svg                # Three-Tier Client-Server Architecture Diagram
        ├── 02_conceptual_erd_crowsfoot.svg    # Level 1 Conceptual ERD (Crow's Foot)
        ├── 03_logical_erd_crowsfoot.svg       # Level 2 Logical ERD (Crow's Foot, 3NF)
        └── 04_physical_erd_crowsfoot.svg      # Level 3 Physical ERD (Crow's Foot, PostgreSQL 17)
```

---

## Quick Start (Windows PowerShell)

PostgreSQL 17.12 is already configured locally (at `%LOCALAPPDATA%\Programs\PostgreSQL\17\pgsql\bin`, including `psql` and `pgAdmin 4`) and `.\run.ps1` starts it automatically!

1. **Launch AfterSpent:**
   ```powershell
   .\run.ps1
   ```
2. **Open in your browser:**  
   `http://localhost:8080`
3. **Reset to clean synthetic seed data anytime (e.g. right before defense):**
   ```powershell
   .\reset-db.ps1
   ```
4. **Run the automated verification suite (in a second terminal while AfterSpent is running):**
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

> **Security Reminder Before Zipping for Submission:** Exclude `.env` and `out/` when packaging your source zip so real runtime credentials stay out of submitted source files (`.env.example` documents the required keys).

---

## Sample Synthetic Accounts

| Username | Password | Role | Permitted Scope |
|---|---|---|---|
| `owner` | `OwnerPass123!` | `OWNER` | Full access: wallets, categories, top-ups, expenses, all 3 reports, user accounts, audit log |
| `member` | `MemberPass123!` | `MEMBER` | View wallets & categories, create/edit/delete drafts, post expense vouchers; **denied** wallet/category edits, top-ups, reports, user admin, and audit log (HTTP `403 Forbidden` enforced on server) |
