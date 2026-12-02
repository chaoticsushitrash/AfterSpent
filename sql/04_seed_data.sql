-- ============================================================================
-- AfterSpent - Step 4: Synthetic Seed Data (PHP Currency)
-- Run as postgres against afterspent_db:
--   psql -U postgres -d afterspent_db -f sql/04_seed_data.sql
--
-- Synthetic Test Credentials:
--   owner  / OwnerPass123!   (Role: OWNER  - Mom / Household Admin: Wallets, Budgets, Reports, Audit)
--   member / MemberPass123!  (Role: MEMBER - Family Spender: Own Receipts & Wallet Requests)
-- ============================================================================

-- 1. Users (PBKDF2WithHmacSHA256, 120,000 iterations, random 16-byte salt)
INSERT INTO users (username, full_name, password_hash, role, is_active) VALUES
  ('owner',  'Jordan Reyes (Owner)',    'pbkdf2_sha256$120000$59psRBrHPE4LxgoOMP+OjQ==$LSEzi+rmybG+TfzPUp+H9VKRfcWYTMbfbUnza1IpUsA=', 'OWNER',  TRUE),
  ('member', 'Sam Villanueva (Member)', 'pbkdf2_sha256$120000$sb05k5fBbyPS/8feLyRZ8Q==$FDOlfST/qXoNO2diSCdRj/K4x25FXo1LsUsqpOpUBO0=', 'MEMBER', TRUE);

-- 2. Saved Login Accounts / Netflix-Style Character Profiles
INSERT INTO accounts (user_id, display_name, avatar_key, show_on_login, account_status) VALUES
  (1, 'Jordan (Owner)', 'nerd',   TRUE, 'ACTIVE'),
  (2, 'Sam (Member)',   'eepy',   TRUE, 'ACTIVE');

-- 3. Wallets (PHP currency; includes one wallet below threshold to demonstrate Exception Report)
INSERT INTO wallets (wallet_code, wallet_name, wallet_type, balance, low_balance_threshold, is_active, created_by) VALUES
  ('WAL-CASH',  'Daily Cash Wallet',   'CASH',     1450.00,  500.00, TRUE, 1),
  ('WAL-GCASH', 'GCash E-Wallet',      'E_WALLET', 3200.00,  500.00, TRUE, 1),
  ('WAL-BANK',  'BPI Savings Account', 'BANK',    12500.00, 2000.00, TRUE, 1),
  ('WAL-COMM',  'Commute Coin Pouch',  'CASH',      350.00,  500.00, TRUE, 1);

-- 4. Spending Categories & Monthly Budget Caps (PHP)
INSERT INTO categories (category_code, category_name, monthly_budget, is_active) VALUES
  ('CAT-FOOD',    'Food & Dining',       4500.00, TRUE),
  ('CAT-TRANS',   'Transport & Commute', 1800.00, TRUE),
  ('CAT-SCHOOL',  'School & Supplies',   1500.00, TRUE),
  ('CAT-BILLS',   'Bills & Load',        2000.00, TRUE),
  ('CAT-LEISURE', 'Coffee & Leisure',     800.00, TRUE);

-- 5. Sample Wallet Top-Ups
INSERT INTO wallet_topups (wallet_id, created_by, source_name, amount, topup_date, notes) VALUES
  (1, 1, 'Weekly Allowance',     2000.00, '2026-11-01', 'Initial November cash allowance'),
  (2, 1, 'Freelance Commission', 4000.00, '2026-11-03', 'Transferred to GCash');

-- 6. Sample Expense Vouchers (Posted across 2025–2026 + 1 Draft in Nov 2026 to demonstrate Report Exclusion)
INSERT INTO expense_vouchers (voucher_no, wallet_id, created_by, merchant_name, expense_date, status, total_amount, notes, posted_at) VALUES
  ('EXP-20261105-1001', 1, 1, 'Campus Canteen',         '2026-11-05', 'POSTED',  285.00, 'Lunch and bottled water',        '2026-11-05 12:15:00'),
  ('EXP-20261110-1002', 2, 2, 'National Book Store',    '2026-11-10', 'POSTED',  640.00, 'Project printing & pens',        '2026-11-10 15:40:00'),
  ('EXP-20261114-1003', 2, 1, 'Cafe Brew Manila',       '2026-11-14', 'POSTED',  860.00, 'Study session coffee',           '2026-11-14 18:10:00'),
  ('EXP-20261118-1004', 4, 2, 'LRT & Jeepney Pass',     '2026-11-18', 'POSTED',  150.00, 'Weekly campus commute',          '2026-11-18 08:20:00'),
  ('EXP-20261122-1005', 1, 2, 'Draft Grocery List',     '2026-11-22', 'DRAFT',   950.00, 'Pending checkout - draft',       NULL),
  ('EXP-20250315-2001', 3, 1, 'Meralco & PLDT Fiber',   '2025-03-15', 'POSTED', 1850.00, 'March home internet & power',    '2025-03-15 10:30:00'),
  ('EXP-20250618-2002', 1, 2, 'Mang Inasal',            '2025-06-18', 'POSTED',  345.00, 'Post-exam lunch with friends',   '2025-06-18 13:05:00'),
  ('EXP-20250908-2003', 2, 1, 'Fully Booked BGC',       '2025-09-08', 'POSTED',  980.00, 'DBMS reference book & tabs',     '2025-09-08 16:45:00'),
  ('EXP-20251220-2004', 3, 1, 'SM Supermarket Holiday', '2025-12-20', 'POSTED', 2140.00, 'Christmas groceries & treats',   '2025-12-20 17:20:00'),
  ('EXP-20260112-2005', 4, 2, 'Angkas & MRT Reload',    '2026-01-12', 'POSTED',  260.00, 'First week of semester commute', '2026-01-12 07:50:00'),
  ('EXP-20260405-2006', 2, 1, 'Globe & Maynilad Bills', '2026-04-05', 'POSTED',  749.00, 'Mobile data promo & water bill', '2026-04-05 11:10:00'),
  ('EXP-20260722-2007', 1, 2, 'Jollibee Katipunan',     '2026-07-22', 'POSTED',  315.00, 'Rainy day dinner',               '2026-07-22 19:00:00'),
  ('EXP-20260914-2008', 2, 1, 'Starbucks Study Hub',    '2026-09-14', 'POSTED',  430.00, 'Midterm review coffee',          '2026-09-14 14:35:00'),
  ('EXP-20261019-2009', 1, 2, 'Copytrade & Pandayan',   '2026-10-19', 'POSTED',  480.00, 'Project binding & supplies',     '2026-10-19 16:00:00'),
  ('EXP-20261201-2010', 2, 1, 'Puregold & Grab',        '2026-12-01', 'POSTED', 1120.00, 'December pantry restock',        '2026-12-01 18:25:00');

-- 7. Voucher Line Items (M:N between expense_vouchers and categories)
INSERT INTO voucher_items (voucher_id, category_id, item_description, quantity, unit_price) VALUES
  (1,  1, 'Chicken Adobo Rice Meal',        2, 125.00),
  (1,  1, 'Mineral Water 500ml',            1,  35.00),
  (2,  3, 'Color Printing (Documentation)', 4, 110.00),
  (2,  3, 'Gel Pens & Folder Set',          2, 100.00),
  (3,  5, 'Iced Spanish Latte',             4, 165.00),
  (3,  5, 'Blueberry Muffin',               2, 100.00),
  (4,  2, 'Beep Card Reload',               1, 150.00),
  (5,  1, 'Planned Weekly Snacks (Draft)',  5, 190.00),
  (6,  4, 'PLDT Home Fiber Monthly Plan',   1, 1299.00),
  (6,  4, 'Meralco Electric Share',         1, 551.00),
  (7,  1, 'PM2 Chicken Inasal w/ Rice',     2, 155.00),
  (7,  1, 'Iced Tea Regular',               1,  35.00),
  (8,  3, 'Database Systems Textbook',      1, 780.00),
  (8,  3, 'Highlighters & Sticky Tabs',     2, 100.00),
  (9,  1, 'Noche Buena Grocery Basket',     1, 1640.00),
  (9,  5, 'Holiday Cake & Milk Tea Set',    2, 250.00),
  (10, 2, 'Angkas Ride to Campus',          1, 110.00),
  (10, 2, 'MRT Beep Card Reload',           1, 150.00),
  (11, 4, 'Globe Go+99 Data Promo',         2,  99.00),
  (11, 4, 'Maynilad Water Share',           1, 551.00),
  (12, 1, '2-pc Chickenjoy Value Meal',     1, 195.00),
  (12, 1, 'Jolly Spaghetti & Peach Pie',    1, 120.00),
  (13, 5, 'Iced Caramel Macchiato',         2, 215.00),
  (14, 3, 'Hardbound Project Print',        1, 350.00),
  (14, 3, 'Index Cards & Gel Pens',         1, 130.00),
  (15, 1, 'December Pantry Restock',        1, 940.00),
  (15, 2, 'Grab Delivery Fee',              1, 180.00);

-- 8. Initial Audit Log Entries
INSERT INTO audit_logs (user_id, action_type, entity_name, entity_id, details) VALUES
  (1, 'WALLET_TOPUP', 'wallet_topups', 1, 'Added PHP 2000.00 to WAL-CASH from Weekly Allowance'),
  (1, 'POST_EXPENSE', 'expense_vouchers', 1, 'Posted voucher EXP-20261105-1001 at Campus Canteen for PHP 285.00 from wallet WAL-CASH'),
  (2, 'POST_EXPENSE', 'expense_vouchers', 2, 'Posted voucher EXP-20261110-1002 at National Book Store for PHP 640.00 from wallet WAL-GCASH'),
  (1, 'POST_EXPENSE', 'expense_vouchers', 3, 'Posted voucher EXP-20261114-1003 at Cafe Brew Manila for PHP 860.00 from wallet WAL-GCASH'),
  (1, 'POST_EXPENSE', 'expense_vouchers', 6, 'Posted voucher EXP-20250315-2001 at Meralco & PLDT Fiber for PHP 1850.00 from wallet WAL-BANK'),
  (2, 'POST_EXPENSE', 'expense_vouchers', 7, 'Posted voucher EXP-20250618-2002 at Mang Inasal for PHP 345.00 from wallet WAL-CASH'),
  (1, 'POST_EXPENSE', 'expense_vouchers', 9, 'Posted voucher EXP-20251220-2004 at SM Supermarket Holiday for PHP 2140.00 from wallet WAL-BANK'),
  (1, 'POST_EXPENSE', 'expense_vouchers', 15, 'Posted voucher EXP-20261201-2010 at Puregold & Grab for PHP 1120.00 from wallet WAL-GCASH');
