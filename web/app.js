let currentUser = null;
let currentAccount = null;
let cachedWallets = [];
let cachedCategories = [];
let currentView = 'dashboard';
let loginSelectedChar = 'nerd';
let loginCustomAvatarPath = null;
let profileModalSelectedChar = 'nerd';

const MONTH_NAMES = [
  'January', 'February', 'March', 'April', 'May', 'June',
  'July', 'August', 'September', 'October', 'November', 'December'
];
const MONTH_SHORT = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const DAY_SHORT = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT'];

const calState = {
  mode: 'day',
  year: new Date().getFullYear(),
  month: new Date().getMonth() + 1,
  selectedDate: new Date().toISOString().slice(0, 10)
};

const CHARACTERS = {
  nerd: {
    src: '/assets/cats/cat-nerd.png',
    label: 'Nerd Cat',
    quotes: [
      'erm ackshually 🤓☝️ logging every peso is peak smart-cat behavior meow',
      'no cap bestie, small savings lowkey add up fr fr ✦',
      'did u check ur low-balance alerts or are we winging it today?? 🐾',
      'tap any calendar day to see where ur allowance vanished lol ♡'
    ]
  },
  pizza: {
    src: '/assets/cats/cat-pizza.png',
    label: 'Pizza Cat',
    quotes: [
      "bestie u can't keep saying 'deserve ko to' for extra cheese 😭🍕",
      'girl dinner? boy dinner? log the receipt either way meow ✦',
      'search "Jollibee" in Search & Filter to see the damage fr 🐾'
    ]
  },
  suncat: {
    src: '/assets/cats/cat-sun.png',
    label: 'Sun Cat',
    quotes: [
      "rise & shine bestie, let's secure the bag (and not spend it all) ☀️♡",
      'saving ₱50 today is literally such a slay, purr ✦',
      'tap Year on the calendar to witness ur whole 2026 lore 🐾'
    ]
  },
  ghost: {
    src: '/assets/cats/cat-ghost.png',
    label: 'Ghost Cat',
    quotes: [
      "boo! stop ghosting ur receipts or I'm haunting ur GCash 👻♡",
      "delulu shopping lists stay safe in Drafts so totals don't cry lol ✦",
      'ur wallet almost turned into a ghost too—check alerts bestie 🐾'
    ]
  },
  eepy: {
    src: '/assets/cats/cat-eepy.png',
    label: 'Eepy Cat',
    quotes: [
      'so eepy... zZz... log the receipt real quick then we nap fr ☁️♡',
      'just a sleepy lil guy guarding ur pesos while u snooze meow ✦',
      'no-spend day = elite nap energy, trust me bro ✿'
    ]
  },
  dum: {
    src: '/assets/cats/cat-dum.png',
    label: 'Dum Cat',
    quotes: [
      'head empty, 0 braincells, just sticky note & tracked pesos meow ♡',
      'wait where did my ₱500 go?? oh right iced coffee again 😭🐾',
      'little treat culture got me in a chokehold fr... log it anyway ✦'
    ]
  }
};
let quoteIdx = 0;

function avatarSrcFor(avatarKey, customPath) {
  if (avatarKey === 'custom' && customPath) return customPath;
  return (CHARACTERS[avatarKey] || CHARACTERS.nerd).src;
}

const php = (val) => {
  const n = Number(val || 0);
  return '₱ ' + n.toLocaleString('en-PH', { minimumFractionDigits: 2, maximumFractionDigits: 2 });
};

function formatUserBadge(username, fullName) {
  const display = fullName || username || 'Unknown';
  const handle = username ? `@${username}` : '';
  if (!handle || display === username) return `<strong>${esc(display)}</strong>`;
  return `<strong>${esc(display)}</strong><div class="muted" style="font-size:11px;">${esc(handle)}</div>`;
}

const todayStr = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
};
const firstOfMonthStr = () => {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-01`;
};

async function api(url, options = {}) {
  const opts = {
    credentials: 'same-origin',
    headers: { 'Content-Type': 'application/json', ...(options.headers || {}) },
    ...options
  };
  const res = await fetch(url, opts);
  const data = await res.json().catch(() => ({}));
  if (!res.ok) {
    const err = new Error(data.error || `Request failed (${res.status})`);
    err.status = res.status;
    throw err;
  }
  return data;
}

function showToast(msg, isError = false) {
  const el = document.getElementById('toast');
  el.textContent = msg;
  el.className = 'toast' + (isError ? ' error' : '');
  clearTimeout(el._t);
  el._t = setTimeout(() => el.classList.add('hidden'), 4000);
}

function showAccessDenied(msg) {
  document.getElementById('accessDeniedMsg').textContent = msg;
  document.getElementById('accessDeniedBanner').classList.remove('hidden');
}
function clearAccessDenied() {
  document.getElementById('accessDeniedBanner').classList.add('hidden');
}

// =========================================================================
// APPLY LOGGED-IN ACCOUNT CHARACTER & FLIP CLOCK
// =========================================================================
function applyAccountVisuals(account) {
  currentAccount = account;
  const key = account?.avatarKey || 'nerd';
  document.body.setAttribute('data-theme', key);
  const src = avatarSrcFor(key, account?.customAvatarPath);

  ['sidebarMascotMini', 'dashMascotImg', 'profileModalImg'].forEach((id) => {
    const el = document.getElementById(id);
    if (el) {
      el.src = src;
      el.classList.remove('crop-nerdy');
    }
  });

  const displayName = account?.displayName || currentUser?.fullName || 'User';
  document.getElementById('userFullName').textContent = displayName;
  const charMeta = CHARACTERS[key] || CHARACTERS.nerd;
  const tagName = key === 'custom' ? 'Custom Cat Sticker' : charMeta.label;
  document.getElementById('mascotNameTag').textContent = `${tagName} · tap for quote ✦`;
  document.getElementById('mascotQuote').textContent = charMeta.quotes[quoteIdx % charMeta.quotes.length];
}

function cycleMascotQuote() {
  const key = currentAccount?.avatarKey || 'nerd';
  const charMeta = CHARACTERS[key] || CHARACTERS.nerd;
  quoteIdx = (quoteIdx + 1) % charMeta.quotes.length;
  document.getElementById('mascotQuote').textContent = charMeta.quotes[quoteIdx];
}

function startFlipClock() {
  const tick = () => {
    const now = new Date();
    const h24 = now.getHours();
    const h12 = h24 % 12 || 12;
    const min = String(now.getMinutes()).padStart(2, '0');
    const hEl = document.getElementById('clockHour');
    if (hEl) {
      hEl.textContent = String(h12).padStart(2, '0');
      document.getElementById('clockMin').textContent = min;
      document.getElementById('clockAmPm').textContent = h24 >= 12 ? 'PM' : 'AM';
      document.getElementById('clockDayName').textContent = DAY_SHORT[now.getDay()];
    }
  };
  tick();
  setInterval(tick, 15000);
}

// =========================================================================
// NETFLIX-STYLE PROFILE LOGIN FLOW
// =========================================================================
async function loadLoginProfiles() {
  const grid = document.getElementById('profileCardsGrid');
  try {
    const data = await api('/api/accounts/profiles');
    const profiles = data.profiles || [];
    grid.innerHTML = profiles.map((p) => `
      <button type="button" class="profile-card" onclick='selectLoginProfile(${JSON.stringify(p)})'>
        <img src="${esc(avatarSrcFor(p.avatarKey, p.customAvatarPath))}" alt="${esc(p.displayName)}" class="profile-card-img">
        <div class="profile-card-name">${esc(p.displayName)}</div>
        <span class="pill ${p.role === 'OWNER' ? 'pill-owner' : 'pill-member'}">${esc(p.role)}</span>
      </button>
    `).join('') + `
      <button type="button" class="profile-card profile-card-add" onclick="openManualLogin()">
        <div class="profile-plus-circle">+</div>
        <div class="profile-card-name">Manual Login</div>
        <span class="muted" style="font-size:11px;">Other account</span>
      </button>`;
  } catch {
    grid.innerHTML = `
      <button type="button" class="profile-card profile-card-add" onclick="openManualLogin()">
        <div class="profile-plus-circle">+</div>
        <div class="profile-card-name">Sign In</div>
      </button>`;
  }
}

window.selectLoginProfile = (p) => {
  document.getElementById('profilePickerPane').classList.add('hidden');
  document.getElementById('loginFormPane').classList.remove('hidden');
  document.getElementById('loginError').classList.add('hidden');

  document.getElementById('loginUsername').value = p.username;
  document.getElementById('loginPassword').value = '';
  document.getElementById('loginPreviewName').textContent = p.displayName;
  const badge = document.getElementById('selectedProfileBadge');
  badge.textContent = p.role;
  badge.className = 'pill ' + (p.role === 'OWNER' ? 'pill-owner' : 'pill-member');

  loginSelectedChar = p.avatarKey || 'nerd';
  loginCustomAvatarPath = p.customAvatarPath || null;
  document.getElementById('loginPreviewAvatar').src = avatarSrcFor(loginSelectedChar, loginCustomAvatarPath);
  highlightCharPicker('loginCharPicker', loginSelectedChar);
  document.getElementById('loginRememberProfile').checked = true;
  document.getElementById('loginPassword').focus();
};

window.openManualLogin = () => {
  document.getElementById('profilePickerPane').classList.add('hidden');
  document.getElementById('loginFormPane').classList.remove('hidden');
  document.getElementById('loginError').classList.add('hidden');
  document.getElementById('loginUsername').value = '';
  document.getElementById('loginPassword').value = '';
  document.getElementById('loginPreviewName').textContent = 'Sign In';
  document.getElementById('selectedProfileBadge').textContent = 'ACCOUNT';
  loginSelectedChar = 'nerd';
  loginCustomAvatarPath = null;
  document.getElementById('loginPreviewAvatar').src = avatarSrcFor('nerd', null);
  highlightCharPicker('loginCharPicker', 'nerd');
  document.getElementById('loginUsername').focus();
};

function showProfilePicker() {
  document.getElementById('loginFormPane').classList.add('hidden');
  document.getElementById('profilePickerPane').classList.remove('hidden');
  loadLoginProfiles();
}

function highlightCharPicker(containerId, activeKey) {
  document.querySelectorAll(`#${containerId} .char-option`).forEach((btn) => {
    btn.classList.toggle('active', btn.dataset.char === activeKey);
  });
}

// =========================================================================
// AUTH & BOOTSTRAP
// =========================================================================
async function init() {
  calState.selectedDate = todayStr();
  document.getElementById('vDate').value = todayStr();
  document.getElementById('topupDate').value = todayStr();
  document.getElementById('repFrom').value = firstOfMonthStr();
  document.getElementById('repTo').value = todayStr();

  populateCalendarDropdowns();
  startFlipClock();
  bindEvents();

  try {
    const data = await api('/api/auth/me');
    enterApp(data.user, data.account);
  } catch {
    showLogin();
  }
}

function showLogin() {
  currentUser = null;
  currentAccount = null;
  document.body.removeAttribute('data-theme');
  document.body.removeAttribute('data-role');
  document.getElementById('loginView').classList.remove('hidden');
  document.getElementById('appView').classList.add('hidden');
  showProfilePicker();
}

function enterApp(user, account) {
  currentUser = user;
  document.body.setAttribute('data-role', user.role);
  document.getElementById('loginView').classList.add('hidden');
  document.getElementById('appView').classList.remove('hidden');

  document.getElementById('userUsername').textContent = '@' + user.username;
  const badge = document.getElementById('userRoleBadge');
  badge.textContent = user.role;
  badge.className = 'pill ' + (user.role === 'OWNER' ? 'pill-owner' : 'pill-member');

  applyAccountVisuals(account || { displayName: user.fullName, avatarKey: 'nerd', showOnLogin: true });

  document.querySelectorAll('.owner-only').forEach((el) => {
    el.classList.toggle('hidden', user.role !== 'OWNER');
  });
  document.querySelectorAll('.member-only').forEach((el) => {
    el.classList.toggle('hidden', user.role !== 'MEMBER');
  });

  const hashView = window.location.hash.replace('#', '');
  switchView(hashView || 'dashboard');
}

function bindEvents() {
  document.getElementById('backToProfilesBtn').addEventListener('click', showProfilePicker);

  document.querySelectorAll('#loginCharPicker .char-option').forEach((btn) => {
    btn.addEventListener('click', () => {
      loginSelectedChar = btn.dataset.char;
      loginCustomAvatarPath = null;
      document.getElementById('loginPreviewAvatar').src = avatarSrcFor(loginSelectedChar, null);
      highlightCharPicker('loginCharPicker', loginSelectedChar);
    });
  });

  document.getElementById('loginForm').addEventListener('submit', async (e) => {
    e.preventDefault();
    const errBox = document.getElementById('loginError');
    errBox.classList.add('hidden');
    try {
      const payload = {
        username: document.getElementById('loginUsername').value.trim(),
        password: document.getElementById('loginPassword').value,
        showOnLogin: document.getElementById('loginRememberProfile').checked
      };
      // Only overwrite avatarKey if user selected a preset character (keeps custom Pinterest sticker intact!)
      if (loginSelectedChar && loginSelectedChar !== 'custom') {
        payload.avatarKey = loginSelectedChar;
      }
      const data = await api('/api/auth/login', { method: 'POST', body: JSON.stringify(payload) });
      document.getElementById('loginPassword').value = '';
      enterApp(data.user, data.account);
    } catch (err) {
      errBox.textContent = err.message;
      errBox.classList.remove('hidden');
    }
  });

  document.getElementById('logoutBtn').addEventListener('click', async () => {
    await api('/api/auth/logout', { method: 'POST' }).catch(() => {});
    window.location.hash = '';
    showLogin();
  });

  // Profile Settings & Pinterest Avatar Upload Modal
  document.getElementById('openProfileSettingsBtn').addEventListener('click', openProfileModal);
  document.getElementById('closeProfileModalBtn').addEventListener('click', () =>
    document.getElementById('profileModal').classList.add('hidden')
  );
  document.querySelectorAll('#profileCharPicker .char-option').forEach((btn) => {
    btn.addEventListener('click', () => {
      profileModalSelectedChar = btn.dataset.char;
      document.getElementById('profileModalImg').src = avatarSrcFor(profileModalSelectedChar, null);
      highlightCharPicker('profileCharPicker', profileModalSelectedChar);
    });
  });
  document.getElementById('avatarFileInput').addEventListener('change', handleAvatarUpload);
  document.getElementById('profileSettingsForm').addEventListener('submit', saveProfileSettings);
  document.getElementById('deleteMyAccountBtn').addEventListener('click', deleteMyAccount);

  // Quick search in topbar
  document.getElementById('quickSearchForm').addEventListener('submit', (e) => {
    e.preventDefault();
    const q = document.getElementById('quickSearchInput').value.trim();
    document.getElementById('gsQuery').value = q;
    switchView('search');
  });

  // Global search page
  document.getElementById('globalSearchForm').addEventListener('submit', (e) => {
    e.preventDefault();
    runGlobalSearch();
  });
  document.getElementById('gsClearBtn').addEventListener('click', () => {
    document.getElementById('globalSearchForm').reset();
    document.getElementById('quickSearchInput').value = '';
    runGlobalSearch();
  });

  document.querySelectorAll('.nav-item').forEach((btn) => {
    btn.addEventListener('click', () => switchView(btn.dataset.view));
  });

  document.getElementById('mascotClickArea').addEventListener('click', cycleMascotQuote);

  // Calendar controls
  document.querySelectorAll('.cal-mode-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      calState.mode = btn.dataset.calMode;
      loadCalendar();
    });
  });
  document.getElementById('calTodayBtn').addEventListener('click', () => {
    const now = new Date();
    calState.mode = 'day';
    calState.year = now.getFullYear();
    calState.month = now.getMonth() + 1;
    calState.selectedDate = todayStr();
    loadCalendar();
  });
  document.getElementById('calPrevBtn').addEventListener('click', () => {
    if (calState.mode === 'year') {
      calState.year -= 1;
    } else {
      calState.mode = 'month';
      calState.month -= 1;
      if (calState.month < 1) { calState.month = 12; calState.year -= 1; }
    }
    loadCalendar();
  });
  document.getElementById('calNextBtn').addEventListener('click', () => {
    if (calState.mode === 'year') {
      calState.year += 1;
    } else {
      calState.mode = 'month';
      calState.month += 1;
      if (calState.month > 12) { calState.month = 1; calState.year += 1; }
    }
    loadCalendar();
  });
  document.getElementById('calMonthSelect').addEventListener('change', (e) => {
    calState.month = Number(e.target.value);
    calState.mode = 'month';
    loadCalendar();
  });
  document.getElementById('calYearSelect').addEventListener('change', (e) => {
    calState.year = Number(e.target.value);
    if (calState.mode === 'day') calState.mode = 'month';
    loadCalendar();
  });

  window.addEventListener('hashchange', () => {
    if (!currentUser) return;
    const target = window.location.hash.replace('#', '');
    if (target) switchView(target);
  });

  // Voucher form
  document.getElementById('addLineBtn').addEventListener('click', () => addVoucherLineRow());
  document.getElementById('saveDraftBtn').addEventListener('click', () => submitVoucher(false));
  document.getElementById('cancelDraftEditBtn').addEventListener('click', resetVoucherForm);
  document.getElementById('voucherForm').addEventListener('submit', (e) => {
    e.preventDefault();
    submitVoucher(true);
  });
  document.getElementById('vFilterBtn').addEventListener('click', loadVouchers);

  // Wallets & Categories
  document.getElementById('walletForm').addEventListener('submit', saveWallet);
  document.getElementById('walletResetBtn').addEventListener('click', resetWalletForm);
  document.getElementById('walletTransferForm').addEventListener('submit', submitWalletTransfer);
  document.getElementById('walletRequestForm').addEventListener('submit', submitWalletRequest);
  document.getElementById('wSearchBtn').addEventListener('click', loadWalletsView);
  document.getElementById('topupForm').addEventListener('submit', submitTopup);
  document.getElementById('catForm').addEventListener('submit', saveCategory);
  document.getElementById('catResetBtn').addEventListener('click', resetCatForm);
  document.getElementById('cSearchBtn').addEventListener('click', loadCategoriesView);

  // Reports
  document.getElementById('runReportsBtn').addEventListener('click', loadReports);
  document.getElementById('exportDetailedCsvBtn').addEventListener('click', exportDetailedCsv);
  document.getElementById('exportSummaryCsvBtn').addEventListener('click', exportSummaryCsv);
  document.getElementById('exportExceptionsCsvBtn').addEventListener('click', exportExceptionsCsv);
  document.querySelectorAll('.tab-btn').forEach((btn) => {
    btn.addEventListener('click', () => {
      document.querySelectorAll('.tab-btn').forEach((b) => b.classList.remove('active'));
      btn.classList.add('active');
      document.querySelectorAll('.report-pane').forEach((p) => p.classList.add('hidden'));
      document.getElementById('report-' + btn.dataset.report).classList.remove('hidden');
    });
  });

  // Users & Audit
  document.getElementById('userForm').addEventListener('submit', createUser);
  document.getElementById('auditRefreshBtn').addEventListener('click', loadAuditLogs);
  document.getElementById('auditFilter').addEventListener('change', loadAuditLogs);
}

// =========================================================================
// PROFILE SETTINGS, PINTEREST UPLOAD & SELF-DELETE
// =========================================================================
function openProfileModal() {
  document.getElementById('profileModalUser').textContent = '@' + currentUser.username;
  document.getElementById('profDisplayName').value = currentAccount?.displayName || currentUser.fullName;
  document.getElementById('profShowOnLogin').checked = currentAccount?.showOnLogin !== false;
  profileModalSelectedChar = currentAccount?.avatarKey || 'nerd';
  document.getElementById('profileModalImg').src = avatarSrcFor(profileModalSelectedChar, currentAccount?.customAvatarPath);
  highlightCharPicker('profileCharPicker', profileModalSelectedChar);
  document.getElementById('profileModal').classList.remove('hidden');
}

async function handleAvatarUpload(e) {
  const file = e.target.files?.[0];
  if (!file) return;
  if (file.size > 2 * 1024 * 1024) {
    showToast('Please choose an image smaller than 2 MB.', true);
    return;
  }
  const reader = new FileReader();
  reader.onload = async () => {
    try {
      const res = await api('/api/accounts/me/avatar', {
        method: 'POST',
        body: JSON.stringify({ dataUrl: reader.result })
      });
      profileModalSelectedChar = 'custom';
      highlightCharPicker('profileCharPicker', 'custom');
      applyAccountVisuals(res.account);
      showToast('Custom Pinterest picture saved to your profile! ♡');
    } catch (err) {
      showToast(err.message, true);
    }
  };
  reader.readAsDataURL(file);
}

async function saveProfileSettings(e) {
  e.preventDefault();
  try {
    const res = await api('/api/accounts/me', {
      method: 'PUT',
      body: JSON.stringify({
        displayName: document.getElementById('profDisplayName').value.trim(),
        avatarKey: profileModalSelectedChar,
        showOnLogin: document.getElementById('profShowOnLogin').checked
      })
    });
    applyAccountVisuals(res.account);
    document.getElementById('profileModal').classList.add('hidden');
    showToast('Profile saved!');
  } catch (err) {
    showToast(err.message, true);
  }
}

async function deleteMyAccount() {
  if (!confirm('Are you sure you want to delete your account? You will be signed out and removed from the login screen.')) return;
  try {
    await api('/api/accounts/me', { method: 'DELETE' });
    document.getElementById('profileModal').classList.add('hidden');
    window.location.hash = '';
    showLogin();
  } catch (err) {
    showToast(err.message, true);
  }
}

const VIEW_META = {
  dashboard:  ['AfterSpent Dashboard', 'Your cozy PHP wallet overview & interactive spending calendar'],
  search:     ['Search & Date Finder', 'Search by store, item, or category to find exact spending dates'],
  vouchers:   ['Expense Vouchers', 'Create drafts or post itemized expenses in one atomic transaction'],
  wallets:    ['Wallets', 'Manage cash, e-wallets, bank accounts, and top-ups'],
  categories: ['Categories & Budgets', 'Organize spending categories and monthly PHP limits'],
  reports:    ['Financial Reports', 'Detailed, grouped summary (excluding drafts), and exception alerts'],
  users:      ['Accounts & Users', 'Manage user accounts, saved login profiles, deactivation & deletion'],
  audit:      ['Security Audit Log', 'Append-only record of sensitive user actions and access checks']
};

async function switchView(view) {
  if (!VIEW_META[view]) view = 'dashboard';
  currentView = view;
  window.location.hash = view;
  clearAccessDenied();

  document.getElementById('pageTitle').textContent = VIEW_META[view][0];
  let subtitle = VIEW_META[view][1];
  if (currentUser?.role === 'MEMBER' && (view === 'dashboard' || view === 'search' || view === 'vouchers')) {
    subtitle += ' (showing your own spendings)';
  }
  document.getElementById('pageSubtitle').textContent = subtitle;

  document.querySelectorAll('.nav-item').forEach((b) => {
    b.classList.toggle('active', b.dataset.view === view);
  });
  document.querySelectorAll('.view-section').forEach((s) => s.classList.add('hidden'));
  document.getElementById('view-' + view).classList.remove('hidden');

  try {
    if (view === 'dashboard') await loadDashboard();
    else if (view === 'search') await loadSearchView();
    else if (view === 'vouchers') await loadVouchersView();
    else if (view === 'wallets') await loadWalletsView();
    else if (view === 'categories') await loadCategoriesView();
    else if (view === 'reports') await loadReportsView();
    else if (view === 'users') await loadUsers();
    else if (view === 'audit') await loadAuditLogs();
  } catch (err) {
    if (err.status === 401) showLogin();
    else if (err.status === 403) {
      document.getElementById('view-' + view).classList.add('hidden');
      showAccessDenied(err.message);
    } else showToast(err.message, true);
  }
}

// =========================================================================
// 1. DASHBOARD + INTERACTIVE CALENDAR
// =========================================================================
function populateCalendarDropdowns() {
  document.getElementById('calMonthSelect').innerHTML =
    MONTH_NAMES.map((name, idx) => `<option value="${idx + 1}">${name}</option>`).join('');
  const curY = new Date().getFullYear();
  let yHtml = '';
  for (let y = curY - 4; y <= curY + 3; y++) yHtml += `<option value="${y}">${y}</option>`;
  document.getElementById('calYearSelect').innerHTML = yHtml;
}

async function loadDashboard() {
  const [d] = await Promise.all([api('/api/dashboard'), loadCalendar()]);
  document.getElementById('kpiTotalBalance').textContent = php(d.totalBalance);
  document.getElementById('kpiWalletCount').textContent = `${d.activeWalletCount} active wallet(s)`;
  document.getElementById('kpiMonthSpent').textContent = php(d.monthSpent);
  document.getElementById('kpiMonthCount').textContent = `${d.monthPostedCount} posted voucher(s)`;
  document.getElementById('kpiDraftCount').textContent = d.draftCount;
  document.getElementById('kpiLowCount').textContent = d.lowBalanceCount;

  document.getElementById('dashWallets').innerHTML = d.wallets.map((w) => `
    <div class="wallet-tile ${w.isLowBalance ? 'low' : ''}">
      <div>
        <strong>${esc(w.walletName)}</strong> <span class="muted">(${esc(w.walletCode)})</span>
        <div class="muted">${esc(w.walletType)} · Alert ≤ ${php(w.lowBalanceThreshold)}</div>
      </div>
      <div class="num">
        <strong>${php(w.balance)}</strong><br>
        ${w.isLowBalance ? '<span class="pill pill-danger">LOW BALANCE</span>' : '<span class="pill pill-ok">HEALTHY</span>'}
      </div>
    </div>
  `).join('') || '<p class="muted">No active wallets yet.</p>';

  document.getElementById('dashVouchersBody').innerHTML = d.recentVouchers.map((v) => `
    <tr>
      <td><code>${esc(v.voucherNo)}</code></td>
      <td>${esc(v.merchantName)}</td>
      <td>${esc(v.walletCode)}</td>
      <td>${formatUserBadge(v.createdBy, v.createdByName)}</td>
      <td><span class="pill ${v.status === 'POSTED' ? 'pill-ok' : 'pill-warn'}">${v.status}</span></td>
      <td class="num"><strong>${php(v.totalAmount)}</strong></td>
    </tr>
  `).join('') || '<tr><td colspan="6" class="muted">No expense vouchers recorded yet.</td></tr>';
}

async function loadCalendar() {
  const ySel = document.getElementById('calYearSelect');
  if (![...ySel.options].some((o) => Number(o.value) === calState.year)) {
    const opt = document.createElement('option');
    opt.value = calState.year;
    opt.textContent = calState.year;
    ySel.appendChild(opt);
  }
  document.getElementById('calMonthSelect').value = String(calState.month);
  document.getElementById('calYearSelect').value = String(calState.year);
  document.getElementById('calMonthSelect').classList.toggle('hidden', calState.mode === 'year');
  document.querySelectorAll('.cal-mode-btn').forEach((b) =>
    b.classList.toggle('active', b.dataset.calMode === calState.mode)
  );

  const params = new URLSearchParams({
    mode: calState.mode,
    date: calState.selectedDate,
    year: String(calState.year),
    month: String(calState.month)
  });
  const data = await api('/api/calendar/summary?' + params.toString());
  renderCalendarGrid(data);
  renderCalendarSummary(data);
}

function renderCalendarGrid(data) {
  const daysView = document.getElementById('calDaysView');
  const yearGrid = document.getElementById('calYearGrid');
  if (calState.mode === 'year') {
    daysView.classList.add('hidden');
    yearGrid.classList.remove('hidden');
    yearGrid.innerHTML = (data.monthlyTotals || []).map((m) => {
      const hasSpend = Number(m.total) > 0;
      const isSelected = m.month === calState.month;
      return `
        <button type="button" class="cal-month-tile ${hasSpend ? 'has-spend' : ''} ${isSelected ? 'selected' : ''}"
                onclick="selectCalendarMonth(${m.month})">
          <span class="m-name">${MONTH_SHORT[m.month - 1]}</span>
          <span class="m-amt">${hasSpend ? php(m.total) : '₱ 0'}</span>
        </button>`;
    }).join('');
    return;
  }

  yearGrid.classList.add('hidden');
  daysView.classList.remove('hidden');
  const grid = document.getElementById('calDaysGrid');
  const dailyTotals = data.dailyTotals || {};
  const today = todayStr();
  const firstDay = new Date(calState.year, calState.month - 1, 1);
  const startOffset = (firstDay.getDay() + 6) % 7;
  const daysInMonth = new Date(calState.year, calState.month, 0).getDate();
  const prevMonthDays = new Date(calState.year, calState.month - 1, 0).getDate();

  let html = '';
  for (let i = startOffset - 1; i >= 0; i--) {
    html += `<button type="button" class="cal-day other-month" disabled>${prevMonthDays - i}</button>`;
  }
  for (let d = 1; d <= daysInMonth; d++) {
    const iso = `${calState.year}-${String(calState.month).padStart(2, '0')}-${String(d).padStart(2, '0')}`;
    const info = dailyTotals[iso];
    const hasSpend = info && Number(info.total) > 0;
    const isSelected = calState.mode === 'day' && iso === calState.selectedDate;
    const isToday = iso === today;
    const tip = hasSpend ? `${iso}: ${php(info.total)} (${info.count})` : `${iso}: No posted spending`;
    html += `<button type="button" class="cal-day ${hasSpend ? 'has-spend' : ''} ${isToday ? 'today' : ''} ${isSelected ? 'selected' : ''}"
        title="${esc(tip)}" onclick="selectCalendarDay('${iso}')">${d}</button>`;
  }
  const trailing = (7 - ((startOffset + daysInMonth) % 7)) % 7;
  for (let i = 1; i <= trailing; i++) {
    html += `<button type="button" class="cal-day other-month" disabled>${i}</button>`;
  }
  grid.innerHTML = html;
}

window.selectCalendarDay = (isoDate) => {
  calState.mode = 'day';
  calState.selectedDate = isoDate;
  const [y, m] = isoDate.split('-').map(Number);
  calState.year = y;
  calState.month = m;
  loadCalendar();
};

window.selectCalendarMonth = (monthNum) => {
  calState.mode = 'month';
  calState.month = monthNum;
  loadCalendar();
};

window.jumpToDateOnCalendar = (isoDate) => {
  const [y, m] = isoDate.split('-').map(Number);
  calState.mode = 'day';
  calState.selectedDate = isoDate;
  calState.year = y;
  calState.month = m;
  switchView('dashboard');
};

function formatNiceDate(iso) {
  const [y, m, d] = iso.split('-').map(Number);
  return `${MONTH_NAMES[m - 1]} ${d}, ${y}`;
}

function renderCalendarSummary(data) {
  const kickerMap = { day: 'DAILY SPENDING SUMMARY', month: 'MONTHLY SPENDING SUMMARY', year: 'YEARLY SPENDING SUMMARY' };
  document.getElementById('calSummaryKicker').textContent = kickerMap[data.mode] || 'SPENDING SUMMARY';
  document.getElementById('calSummaryTitle').textContent = data.mode === 'day' ? formatNiceDate(data.selectedDate) : data.periodLabel;
  document.getElementById('calSummaryTotal').textContent = php(data.totalSpent);
  const draftNote = data.draftCount > 0 ? ` · ${data.draftCount} draft(s) (${php(data.draftTotal)}) excluded` : ' · no drafts in period';
  document.getElementById('calSummaryMeta').textContent = `${data.voucherCount} posted voucher(s) between ${data.from} and ${data.to}${draftNote}`;

  const cats = data.byCategory || [];
  const totalNum = Math.max(0.01, Number(data.totalSpent || 0));
  document.getElementById('calSummaryCats').innerHTML = cats.length === 0
    ? '<div class="cal-empty">No posted spendings for this period — yay for saving! ♡</div>'
    : cats.map((c) => {
      const pct = Math.min(100, Math.round((Number(c.totalSpent) / totalNum) * 100));
      return `
        <div class="cat-bar-row">
          <div class="cat-bar-head">
            <span><strong>${esc(c.categoryName)}</strong> <span class="muted">(${c.voucherCount})</span></span>
            <span><strong>${php(c.totalSpent)}</strong> <span class="muted">(${pct}%)</span></span>
          </div>
          <div class="cat-bar-track"><div class="cat-bar-fill" style="width:${pct}%"></div></div>
        </div>`;
    }).join('');

  const vList = data.vouchers || [];
  document.getElementById('calSummaryVouchers').innerHTML = vList.length === 0
    ? '<p class="muted" style="text-align:center;padding:6px 0;">Click a highlighted date (with a dot) or switch to Month / Year view!</p>'
    : vList.map((v) => `
      <div class="cal-v-item">
        <div>
          <strong>${esc(v.merchantName)}</strong>
          <div class="sub">${esc(v.expenseDate)} · ${esc(v.walletCode)} · ${esc(v.itemsPreview || v.voucherNo)} · by ${esc(v.createdByName || v.createdBy || 'user')}${v.createdBy ? ` (@${esc(v.createdBy)})` : ''}</div>
        </div>
        <div class="num"><strong>${php(v.totalAmount)}</strong></div>
      </div>`).join('');
}

// =========================================================================
// 2. GLOBAL SEARCH & DATE FINDER
// =========================================================================
async function loadSearchView() {
  await loadMasterData();
  const wSel = document.getElementById('gsWallet');
  const prevW = wSel.value;
  wSel.innerHTML = '<option value="">All Wallets</option>' +
    cachedWallets.map((w) => `<option value="${w.walletId}">${esc(w.walletCode)} — ${esc(w.walletName)}</option>`).join('');
  wSel.value = prevW;

  const cSel = document.getElementById('gsCategory');
  const prevC = cSel.value;
  cSel.innerHTML = '<option value="">All Categories</option>' +
    cachedCategories.map((c) => `<option value="${c.categoryId}">${esc(c.categoryName)}</option>`).join('');
  cSel.value = prevC;

  await runGlobalSearch();
}

async function runGlobalSearch() {
  const q = document.getElementById('gsQuery').value.trim();
  const walletId = document.getElementById('gsWallet').value;
  const categoryId = document.getElementById('gsCategory').value;
  const status = document.getElementById('gsStatus').value;
  const from = document.getElementById('gsFrom').value;
  const to = document.getElementById('gsTo').value;

  const params = new URLSearchParams();
  if (q) params.set('q', q);
  if (walletId) params.set('walletId', walletId);
  if (categoryId) params.set('categoryId', categoryId);
  if (status) params.set('status', status);
  if (from) params.set('from', from);
  if (to) params.set('to', to);

  const data = await api('/api/search?' + params.toString());
  document.getElementById('gsTotalSpent').textContent = php(data.totalPostedSpent);
  document.getElementById('gsSummaryHeading').textContent =
    q ? `Results for "${q}"` : 'Filtered Spending History';
  document.getElementById('gsSummarySub').textContent =
    `Found ${data.matchCount} voucher(s) across ${data.dateCount} date(s).`;

  const datesSec = document.getElementById('gsDatesSection');
  const pillsWrap = document.getElementById('gsDatePills');
  if ((data.dates || []).length > 0) {
    datesSec.classList.remove('hidden');
    pillsWrap.innerHTML = data.dates.map((d) => `
      <button type="button" class="date-jump-pill" onclick="jumpToDateOnCalendar('${d.date}')">
        ✦ ${esc(formatNiceDate(d.date))} · ${d.count}x · ${php(d.total)}
      </button>`).join('');
  } else {
    datesSec.classList.add('hidden');
  }

  document.getElementById('gsTableBody').innerHTML = (data.vouchers || []).map((v) => {
    const itemsText = (v.items || []).map((i) => `${esc(i.itemDescription)} (${i.quantity}×${php(i.unitPrice)})`).join('; ');
    return `
      <tr>
        <td><button type="button" class="btn btn-sm btn-secondary" onclick="jumpToDateOnCalendar('${v.expenseDate}')">${esc(v.expenseDate)}</button></td>
        <td><code>${esc(v.voucherNo)}</code></td>
        <td><strong>${esc(v.merchantName)}</strong></td>
        <td style="max-width:260px;">${itemsText}</td>
        <td>${esc(v.walletCode)}</td>
        <td>${formatUserBadge(v.createdBy, v.createdByName)}</td>
        <td><span class="pill ${v.status === 'POSTED' ? 'pill-ok' : 'pill-warn'}">${v.status}</span></td>
        <td class="num"><strong>${php(v.totalAmount)}</strong></td>
      </tr>`;
  }).join('') || '<tr><td colspan="8" class="muted">No matching spendings found for your filter.</td></tr>';
}

// =========================================================================
// 3. VOUCHERS, WALLETS, CATEGORIES, REPORTS, USERS & AUDIT
// =========================================================================
async function loadMasterData() {
  const [wRes, cRes] = await Promise.all([api('/api/wallets'), api('/api/categories')]);
  cachedWallets = wRes.wallets;
  cachedCategories = cRes.categories;
}

async function loadVouchersView() {
  await loadMasterData();
  document.getElementById('vWallet').innerHTML = cachedWallets.map((w) =>
    `<option value="${w.walletId}">${esc(w.walletCode)} — ${esc(w.walletName)} (${php(w.balance)})</option>`
  ).join('');
  const container = document.getElementById('voucherItemsContainer');
  if (container.children.length === 0) addVoucherLineRow();
  await loadVouchers();
}

function addVoucherLineRow(preset = null) {
  const container = document.getElementById('voucherItemsContainer');
  const row = document.createElement('div');
  row.className = 'line-item-row';
  const catOpts = cachedCategories.map((c) => `<option value="${c.categoryId}">${esc(c.categoryName)}</option>`).join('');
  row.innerHTML = `
    <select class="li-cat" required>${catOpts}</select>
    <input class="li-desc" type="text" placeholder="Item description (e.g. Chickenjoy)" required>
    <input class="li-qty" type="number" min="1" value="1" required>
    <input class="li-price" type="number" step="0.01" min="0.01" placeholder="Price (₱)" required>
    <button type="button" class="btn btn-sm btn-secondary li-del" title="Remove">×</button>
  `;
  if (preset) {
    row.querySelector('.li-cat').value = String(preset.categoryId);
    row.querySelector('.li-desc').value = preset.itemDescription;
    row.querySelector('.li-qty').value = String(preset.quantity);
    row.querySelector('.li-price').value = String(preset.unitPrice);
  }
  row.querySelector('.li-del').addEventListener('click', () => {
    if (container.children.length > 1) { row.remove(); recalcVoucherTotal(); }
  });
  row.querySelectorAll('.li-qty, .li-price').forEach((inp) => inp.addEventListener('input', recalcVoucherTotal));
  container.appendChild(row);
}

function resetVoucherForm() {
  document.getElementById('vEditId').value = '';
  document.getElementById('voucherFormTitle').textContent = 'Record New Expense Voucher';
  document.getElementById('cancelDraftEditBtn').classList.add('hidden');
  document.getElementById('saveDraftBtn').textContent = 'Save as Draft';
  document.getElementById('vMerchant').value = '';
  document.getElementById('vNotes').value = '';
  document.getElementById('vDate').value = todayStr();
  document.getElementById('vSimulateFail').checked = false;
  document.getElementById('voucherItemsContainer').innerHTML = '';
  addVoucherLineRow();
  recalcVoucherTotal();
}

function recalcVoucherTotal() {
  let total = 0;
  document.querySelectorAll('#voucherItemsContainer .line-item-row').forEach((r) => {
    total += Number(r.querySelector('.li-qty').value || 0) * Number(r.querySelector('.li-price').value || 0);
  });
  document.getElementById('vComputedTotal').textContent = php(total);
}

async function submitVoucher(postNow) {
  const editId = document.getElementById('vEditId').value;
  const items = [];
  document.querySelectorAll('#voucherItemsContainer .line-item-row').forEach((r) => {
    items.push({
      categoryId: Number(r.querySelector('.li-cat').value),
      itemDescription: r.querySelector('.li-desc').value.trim(),
      quantity: Number(r.querySelector('.li-qty').value),
      unitPrice: r.querySelector('.li-price').value
    });
  });
  const payload = {
    walletId: Number(document.getElementById('vWallet').value),
    merchantName: document.getElementById('vMerchant').value.trim(),
    expenseDate: document.getElementById('vDate').value,
    notes: document.getElementById('vNotes').value.trim(),
    postNow,
    simulateFailure: postNow && document.getElementById('vSimulateFail').checked,
    items
  };
  try {
    if (editId && !postNow) {
      const res = await api(`/api/vouchers/${editId}`, { method: 'PUT', body: JSON.stringify(payload) });
      showToast(`Updated draft ${res.voucher.voucherNo} (${php(res.voucher.totalAmount)}).`);
    } else if (editId && postNow) {
      await api(`/api/vouchers/${editId}`, { method: 'PUT', body: JSON.stringify(payload) });
      const res = await api(`/api/vouchers/${editId}/post`, {
        method: 'POST', body: JSON.stringify({ simulateFailure: payload.simulateFailure })
      });
      showToast(`Updated & posted ${res.voucher.voucherNo} (${php(res.voucher.totalAmount)}) — wallet updated!`);
    } else {
      const res = await api('/api/vouchers', { method: 'POST', body: JSON.stringify(payload) });
      showToast(postNow
        ? `Posted ${res.voucher.voucherNo} (${php(res.voucher.totalAmount)}) — wallet updated!`
        : `Saved draft ${res.voucher.voucherNo} (wallet balance unchanged).`);
    }
    resetVoucherForm();
    await loadVouchersView();
  } catch (err) { showToast(err.message, true); }
}

async function loadVouchers() {
  const params = new URLSearchParams();
  const status = document.getElementById('vStatusFilter').value;
  const q = document.getElementById('vSearch').value.trim();
  if (status) params.set('status', status);
  if (q) params.set('q', q);
  const data = await api('/api/vouchers?' + params.toString());
  document.getElementById('vouchersTableBody').innerHTML = data.vouchers.map((v) => {
    const itemSummary = v.items.map((it) => `${esc(it.itemDescription)} (${it.quantity}×${php(it.unitPrice)})`).join('; ');
    const actions = v.status === 'DRAFT'
      ? `<button class="btn btn-sm btn-secondary" onclick='editDraft(${JSON.stringify(v)})'>Edit</button>
         <button class="btn btn-sm btn-primary" onclick="postDraft(${v.voucherId})">Post</button>
         <button class="btn btn-sm btn-secondary" onclick="deleteDraft(${v.voucherId})">Delete</button>`
      : '<span class="muted">Locked</span>';
    return `
      <tr>
        <td><code>${esc(v.voucherNo)}</code></td>
        <td>${esc(v.expenseDate)}</td>
        <td><strong>${esc(v.merchantName)}</strong></td>
        <td>${esc(v.walletCode)}</td>
        <td style="max-width:260px;">${itemSummary}</td>
        <td>${formatUserBadge(v.createdBy, v.createdByName)}</td>
        <td><span class="pill ${v.status === 'POSTED' ? 'pill-ok' : 'pill-warn'}">${v.status}</span></td>
        <td class="num"><strong>${php(v.totalAmount)}</strong></td>
        <td>${actions}</td>
      </tr>`;
  }).join('') || '<tr><td colspan="9" class="muted">No vouchers found.</td></tr>';
}

window.editDraft = (v) => {
  document.getElementById('vEditId').value = v.voucherId;
  document.getElementById('voucherFormTitle').textContent = 'Edit Draft Voucher (' + v.voucherNo + ')';
  document.getElementById('cancelDraftEditBtn').classList.remove('hidden');
  document.getElementById('saveDraftBtn').textContent = 'Update Draft';
  document.getElementById('vWallet').value = String(v.walletId);
  document.getElementById('vMerchant').value = v.merchantName;
  document.getElementById('vDate').value = v.expenseDate;
  document.getElementById('vNotes').value = v.notes || '';
  const container = document.getElementById('voucherItemsContainer');
  container.innerHTML = '';
  (v.items || []).forEach((it) => addVoucherLineRow(it));
  if (container.children.length === 0) addVoucherLineRow();
  recalcVoucherTotal();
  window.scrollTo({ top: 0, behavior: 'smooth' });
};
window.postDraft = async (id) => {
  try {
    const res = await api(`/api/vouchers/${id}/post`, { method: 'POST', body: '{}' });
    showToast(`Draft ${res.voucher.voucherNo} posted!`);
    await loadVouchersView();
  } catch (err) { showToast(err.message, true); }
};
window.deleteDraft = async (id) => {
  if (!confirm('Delete this draft voucher?')) return;
  try {
    await api(`/api/vouchers/${id}`, { method: 'DELETE' });
    showToast('Draft deleted.');
    await loadVouchers();
  } catch (err) { showToast(err.message, true); }
};

async function loadWalletsView() {
  const params = new URLSearchParams();
  const q = document.getElementById('wSearch').value.trim();
  if (q) params.set('q', q);
  if (document.getElementById('wShowInactive').checked) params.set('includeInactive', 'true');
  const [data, reqRes, topupRes] = await Promise.all([
    api('/api/wallets?' + params.toString()),
    api('/api/wallet-requests'),
    api('/api/wallet-topups?limit=25')
  ]);
  const isOwner = currentUser.role === 'OWNER';
  const activeWallets = (data.wallets || []).filter((w) => w.isActive);
  if (isOwner) {
    const opts = activeWallets.map((w) =>
      `<option value="${w.walletId}">${esc(w.walletCode)} — ${esc(w.walletName)} (${php(w.balance)})</option>`
    ).join('');
    const fromSel = document.getElementById('trFromWallet');
    const toSel = document.getElementById('trToWallet');
    if (fromSel && toSel) {
      const prevFrom = fromSel.value;
      const prevTo = toSel.value;
      fromSel.innerHTML = opts || '<option value="">No active wallets</option>';
      toSel.innerHTML = opts || '<option value="">No active wallets</option>';
      if (prevFrom && activeWallets.some((w) => String(w.walletId) === prevFrom)) fromSel.value = prevFrom;
      if (prevTo && activeWallets.some((w) => String(w.walletId) === prevTo)) {
        toSel.value = prevTo;
      } else if (activeWallets.length > 1) {
        toSel.value = String(activeWallets[1].walletId);
      }
    }
  }
  document.getElementById('walletsTableBody').innerHTML = data.wallets.map((w) => {
    const statusPill = !w.isActive
      ? '<span class="pill pill-muted">INACTIVE</span>'
      : (w.isLowBalance ? '<span class="pill pill-danger">LOW</span>' : '<span class="pill pill-ok">ACTIVE</span>');
    const actions = isOwner ? `
      <button class="btn btn-sm btn-secondary" onclick='editWallet(${JSON.stringify(w)})'>Edit</button>
      ${w.isActive ? `<button class="btn btn-sm btn-primary" onclick="openTopup(${w.walletId}, '${esc(w.walletCode)}')">Top Up</button>` : ''}
      <button class="btn btn-sm btn-secondary" onclick="toggleWalletActive(${w.walletId}, ${!w.isActive})">${w.isActive ? 'Deactivate' : 'Activate'}</button>
    ` : '<span class="muted">View only</span>';
    return `
      <tr>
        <td><code>${esc(w.walletCode)}</code></td>
        <td><strong>${esc(w.walletName)}</strong></td>
        <td>${esc(w.walletType)}</td>
        <td>${formatUserBadge(w.createdBy, w.createdByName)}</td>
        <td class="num"><strong>${php(w.balance)}</strong></td>
        <td class="num">${php(w.lowBalanceThreshold)}</td>
        <td>${statusPill}</td>
        <td>${actions}</td>
      </tr>`;
  }).join('') || '<tr><td colspan="8" class="muted">No wallets found.</td></tr>';

  const requests = reqRes.requests || [];
  const pendingCount = requests.filter((r) => r.status === 'PENDING').length;
  document.getElementById('walletRequestsTitle').textContent =
    isOwner ? 'Wallet Approval Requests (Admin Queue)' : 'My Wallet Requests';
  const badge = document.getElementById('pendingReqBadge');
  badge.textContent = `${pendingCount} pending`;
  badge.className = 'pill ' + (pendingCount > 0 ? 'pill-warn' : 'pill-muted');

  document.getElementById('walletRequestsBody').innerHTML = requests.map((r) => {
    const reqPill = r.status === 'APPROVED' ? 'pill-ok'
      : (r.status === 'REJECTED' ? 'pill-danger' : 'pill-warn');
    let reviewHtml;
    if (r.status === 'PENDING') {
      reviewHtml = isOwner
        ? `<button class="btn btn-sm btn-primary" onclick="approveWalletReq(${r.requestId})">Approve</button>
           <button class="btn btn-sm btn-danger" onclick="rejectWalletReq(${r.requestId})">Reject</button>`
        : '<span class="muted">Awaiting Admin review</span>';
    } else {
      reviewHtml = `<div>${formatUserBadge(r.reviewedBy, r.reviewedByName)}</div>` +
        (r.reviewNotes ? `<div class="muted" style="font-size:11px;">${esc(r.reviewNotes)}</div>` : '');
    }
    return `
      <tr>
        <td>${formatUserBadge(r.requestedBy, r.requestedByName)}</td>
        <td><code>${esc(r.walletCode)}</code></td>
        <td><strong>${esc(r.walletName)}</strong><div class="muted" style="font-size:11px;">${esc(r.walletType)} · Alert ≤ ${php(r.lowBalanceThreshold)}</div></td>
        <td class="num"><strong>${php(r.initialBalance)}</strong></td>
        <td style="max-width:200px;">${esc(r.reason)}</td>
        <td><span class="pill ${reqPill}">${r.status}</span></td>
        <td>${reviewHtml}</td>
      </tr>`;
  }).join('') || `<tr><td colspan="7" class="muted">${isOwner ? 'No wallet requests submitted yet.' : 'You have not requested any new wallets yet.'}</td></tr>`;

  document.getElementById('walletTopupsBody').innerHTML = (topupRes.topups || []).map((t) => `
    <tr>
      <td>${esc(t.topupDate)}</td>
      <td><code>${esc(t.walletCode)}</code> <span class="muted">${esc(t.walletName)}</span></td>
      <td>${esc(t.sourceName)}</td>
      <td>${formatUserBadge(t.createdBy, t.createdByName)}</td>
      <td class="num"><strong>+ ${php(t.amount)}</strong></td>
    </tr>
  `).join('') || '<tr><td colspan="5" class="muted">No wallet top-ups recorded yet.</td></tr>';
}

async function submitWalletRequest(e) {
  e.preventDefault();
  try {
    const payload = {
      walletCode: document.getElementById('wrCode').value.trim(),
      walletName: document.getElementById('wrName').value.trim(),
      walletType: document.getElementById('wrType').value,
      initialBalance: document.getElementById('wrBalance').value,
      lowBalanceThreshold: document.getElementById('wrThreshold').value,
      reason: document.getElementById('wrReason').value.trim()
    };
    const res = await api('/api/wallet-requests', { method: 'POST', body: JSON.stringify(payload) });
    showToast(`Wallet request ${res.request.walletCode} submitted for Admin approval!`);
    document.getElementById('walletRequestForm').reset();
    document.getElementById('wrThreshold').value = '500.00';
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
}

window.approveWalletReq = async (id) => {
  try {
    const res = await api(`/api/wallet-requests/${id}/approve`, { method: 'POST', body: JSON.stringify({ reviewNotes: 'Approved by Admin' }) });
    showToast(`Approved & created wallet ${res.request.walletCode}!`);
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
};

window.rejectWalletReq = async (id) => {
  const note = prompt('Optional reason for rejecting this wallet request:', 'Declined by administrator.');
  if (note === null) return;
  try {
    const res = await api(`/api/wallet-requests/${id}/reject`, { method: 'POST', body: JSON.stringify({ reviewNotes: note.trim() || 'Declined by administrator.' }) });
    showToast(`Rejected wallet request ${res.request.walletCode}.`);
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
};

window.editWallet = (w) => {
  document.getElementById('wId').value = w.walletId;
  document.getElementById('wCode').value = w.walletCode;
  document.getElementById('wName').value = w.walletName;
  document.getElementById('wType').value = w.walletType;
  document.getElementById('wThreshold').value = w.lowBalanceThreshold;
  document.getElementById('wInitialBalGroup').classList.add('hidden');
  document.getElementById('walletFormTitle').textContent = 'Edit Wallet (' + w.walletCode + ')';
  document.getElementById('walletResetBtn').classList.remove('hidden');
};
function resetWalletForm() {
  document.getElementById('walletForm').reset();
  document.getElementById('wId').value = '';
  document.getElementById('wInitialBalGroup').classList.remove('hidden');
  document.getElementById('walletFormTitle').textContent = 'Add New Wallet';
  document.getElementById('walletResetBtn').classList.add('hidden');
}
async function saveWallet(e) {
  e.preventDefault();
  const id = document.getElementById('wId').value;
  const payload = {
    walletCode: document.getElementById('wCode').value.trim(),
    walletName: document.getElementById('wName').value.trim(),
    walletType: document.getElementById('wType').value,
    lowBalanceThreshold: document.getElementById('wThreshold').value
  };
  if (!id) payload.balance = document.getElementById('wBalance').value;
  try {
    await api(id ? `/api/wallets/${id}` : '/api/wallets', { method: id ? 'PUT' : 'POST', body: JSON.stringify(payload) });
    showToast(id ? 'Wallet updated.' : 'Wallet created.');
    resetWalletForm();
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
}
window.toggleWalletActive = async (id, active) => {
  try {
    await api(`/api/wallets/${id}`, { method: 'PUT', body: JSON.stringify({ isActive: active }) });
    showToast(active ? 'Wallet reactivated.' : 'Wallet deactivated.');
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
};
window.openTopup = (id, code) => {
  document.getElementById('topupWalletId').value = id;
  document.getElementById('topupWalletLabel').textContent = code;
  document.getElementById('topupCard').classList.remove('hidden');
};
window.closeTopup = () => document.getElementById('topupCard').classList.add('hidden');
async function submitTopup(e) {
  e.preventDefault();
  const id = document.getElementById('topupWalletId').value;
  try {
    const res = await api(`/api/wallets/${id}/topup`, {
      method: 'POST',
      body: JSON.stringify({
        sourceName: document.getElementById('topupSource').value.trim(),
        amount: document.getElementById('topupAmount').value,
        topupDate: document.getElementById('topupDate').value
      })
    });
    showToast(`Added funds! New balance: ${php(res.wallet.balance)}`);
    document.getElementById('topupForm').reset();
    document.getElementById('topupDate').value = todayStr();
    closeTopup();
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
}

async function submitWalletTransfer(e) {
  e.preventDefault();
  const fromWalletId = Number(document.getElementById('trFromWallet').value);
  const toWalletId = Number(document.getElementById('trToWallet').value);
  if (!fromWalletId || !toWalletId) {
    showToast('Select both source and destination wallets.', true);
    return;
  }
  if (fromWalletId === toWalletId) {
    showToast('Source and destination wallets must be different.', true);
    return;
  }
  try {
    const res = await api('/api/wallets/transfer', {
      method: 'POST',
      body: JSON.stringify({
        fromWalletId,
        toWalletId,
        amount: document.getElementById('trAmount').value,
        notes: document.getElementById('trNotes').value.trim()
      })
    });
    showToast(res.message || 'Funds transferred atomically!');
    document.getElementById('trAmount').value = '';
    document.getElementById('trNotes').value = '';
    await loadWalletsView();
  } catch (err) { showToast(err.message, true); }
}

function renderBudgetBar(spentVal, budgetVal) {
  const spent = Number(spentVal || 0);
  const budget = Number(budgetVal || 0);
  if (budget <= 0) {
    return `<div class="budget-bar-wrap"><div class="budget-bar-label"><span class="muted">Uncapped</span><span>${php(spent)}</span></div></div>`;
  }
  const rawPct = (spent / budget) * 100;
  const pct = Math.round(rawPct * 10) / 10;
  const widthPct = Math.min(100, Math.max(0, rawPct));
  const cls = rawPct >= 100 ? 'budget-over' : (rawPct >= 75 ? 'budget-warn' : 'budget-ok');
  const tag = rawPct >= 100 ? ' · OVER!' : '';
  return `
    <div class="budget-bar-wrap">
      <div class="budget-bar-label">
        <span>${php(spent)}</span>
        <strong class="${cls}-text">${pct}%${tag}</strong>
      </div>
      <div class="budget-bar-track">
        <div class="budget-bar-fill ${cls}" style="width:${widthPct}%"></div>
      </div>
    </div>`;
}

async function loadCategoriesView() {
  const params = new URLSearchParams();
  const q = document.getElementById('cSearch').value.trim();
  if (q) params.set('q', q);
  if (document.getElementById('cShowInactive').checked) params.set('includeInactive', 'true');
  const data = await api('/api/categories?' + params.toString());
  const isOwner = currentUser.role === 'OWNER';
  document.getElementById('categoriesTableBody').innerHTML = data.categories.map((c) => `
    <tr>
      <td><code>${esc(c.categoryCode)}</code></td>
      <td><strong>${esc(c.categoryName)}</strong></td>
      <td class="num">${php(c.monthlyBudget)}</td>
      <td>${renderBudgetBar(c.postedSpent, c.monthlyBudget)}</td>
      <td><span class="pill ${c.isActive ? 'pill-ok' : 'pill-muted'}">${c.isActive ? 'ACTIVE' : 'INACTIVE'}</span></td>
      <td>${isOwner ? `
        <button class="btn btn-sm btn-secondary" onclick='editCategory(${JSON.stringify(c)})'>Edit</button>
        <button class="btn btn-sm btn-secondary" onclick="toggleCatActive(${c.categoryId}, ${!c.isActive})">${c.isActive ? 'Deactivate' : 'Activate'}</button>
      ` : '<span class="muted">View only</span>'}</td>
    </tr>
  `).join('') || '<tr><td colspan="6" class="muted">No categories found.</td></tr>';
}
window.editCategory = (c) => {
  document.getElementById('cId').value = c.categoryId;
  document.getElementById('cCode').value = c.categoryCode;
  document.getElementById('cName').value = c.categoryName;
  document.getElementById('cBudget').value = c.monthlyBudget;
  document.getElementById('catFormTitle').textContent = 'Edit Category (' + c.categoryCode + ')';
  document.getElementById('catResetBtn').classList.remove('hidden');
};
function resetCatForm() {
  document.getElementById('catForm').reset();
  document.getElementById('cId').value = '';
  document.getElementById('catFormTitle').textContent = 'Add Category';
  document.getElementById('catResetBtn').classList.add('hidden');
}
async function saveCategory(e) {
  e.preventDefault();
  const id = document.getElementById('cId').value;
  const payload = {
    categoryCode: document.getElementById('cCode').value.trim(),
    categoryName: document.getElementById('cName').value.trim(),
    monthlyBudget: document.getElementById('cBudget').value
  };
  try {
    await api(id ? `/api/categories/${id}` : '/api/categories', { method: id ? 'PUT' : 'POST', body: JSON.stringify(payload) });
    showToast(id ? 'Category updated.' : 'Category created.');
    resetCatForm();
    await loadCategoriesView();
  } catch (err) { showToast(err.message, true); }
}
window.toggleCatActive = async (id, active) => {
  try {
    await api(`/api/categories/${id}`, { method: 'PUT', body: JSON.stringify({ isActive: active }) });
    showToast(active ? 'Category activated.' : 'Category deactivated.');
    await loadCategoriesView();
  } catch (err) { showToast(err.message, true); }
};

async function loadReportsView() {
  await loadMasterData();
  document.getElementById('repWallet').innerHTML = '<option value="">All Wallets</option>' +
    cachedWallets.map((w) => `<option value="${w.walletId}">${esc(w.walletCode)} — ${esc(w.walletName)}</option>`).join('');
  document.getElementById('repCategory').innerHTML = '<option value="">All Categories</option>' +
    cachedCategories.map((c) => `<option value="${c.categoryId}">${esc(c.categoryName)}</option>`).join('');
  await loadReports();
}

let lastReportCache = { detailed: null, summary: null, exceptions: null, from: '', to: '' };

function downloadCsv(filename, headers, rows) {
  const escapeCell = (v) => {
    const s = String(v ?? '');
    return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s;
  };
  const lines = [headers.map(escapeCell).join(',')];
  for (const r of rows) {
    lines.push(r.map(escapeCell).join(','));
  }
  // UTF-8 BOM ensures Microsoft Excel displays Philippine Peso (₱) cleanly
  const blob = new Blob(['\uFEFF' + lines.join('\r\n')], { type: 'text/csv;charset=utf-8;' });
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  URL.revokeObjectURL(url);
  showToast(`Exported ${filename}`);
}

function exportDetailedCsv() {
  const det = lastReportCache.detailed;
  if (!det) { showToast('Generate reports first.', true); return; }
  const rows = (det.rows || []).map((r) => [
    r.expenseDate, r.voucherNo, r.merchantName, r.walletCode, r.categoryName,
    r.itemDescription, `${r.postedByName || r.postedBy} (@${r.postedBy})`,
    r.quantity, Number(r.unitPrice).toFixed(2), Number(r.lineTotal).toFixed(2)
  ]);
  rows.push(['', '', '', '', '', '', 'GRAND TOTAL', '', '', Number(det.grandTotal || 0).toFixed(2)]);
  downloadCsv(
    `AfterSpent_Detailed_${lastReportCache.from}_to_${lastReportCache.to}.csv`,
    ['Date', 'Voucher No', 'Merchant', 'Wallet', 'Category', 'Item Description', 'Logged By', 'Qty', 'Unit Price (PHP)', 'Line Total (PHP)'],
    rows
  );
}

function exportSummaryCsv() {
  const sum = lastReportCache.summary;
  if (!sum) { showToast('Generate reports first.', true); return; }
  const rows = [];
  rows.push(['SECTION: SPENDING BY CATEGORY', '', '', '', '', '']);
  rows.push(['Category Code', 'Category Name', 'Posted Vouchers', 'Items', 'Monthly Budget (PHP)', 'Total Spent (PHP)', 'Remaining (PHP)']);
  for (const c of (sum.byCategory || [])) {
    rows.push([c.categoryCode, c.categoryName, c.voucherCount, c.itemCount,
      Number(c.monthlyBudget).toFixed(2), Number(c.totalSpent).toFixed(2), Number(c.remainingBudget).toFixed(2)]);
  }
  rows.push([]);
  rows.push(['SECTION: SPENDING BY WALLET', '', '', '', '']);
  rows.push(['Wallet Code', 'Wallet Name', 'Type', 'Posted Vouchers', 'Total Spent (PHP)', 'Current Balance (PHP)']);
  for (const w of (sum.byWallet || [])) {
    rows.push([w.walletCode, w.walletName, w.walletType, w.voucherCount,
      Number(w.totalSpent).toFixed(2), Number(w.currentBalance).toFixed(2)]);
  }
  rows.push([]);
  rows.push(['Total Posted Spent (PHP)', Number(sum.totalPostedSpent || 0).toFixed(2)]);
  rows.push(['Excluded Draft Vouchers', sum.excludedDraftCount, 'Excluded Draft Total (PHP)', Number(sum.excludedDraftTotal || 0).toFixed(2)]);
  downloadCsv(
    `AfterSpent_Summary_${lastReportCache.from}_to_${lastReportCache.to}.csv`,
    ['AfterSpent Summary Report', `Period: ${lastReportCache.from} to ${lastReportCache.to}`],
    rows
  );
}

function exportExceptionsCsv() {
  const exc = lastReportCache.exceptions;
  if (!exc) { showToast('Generate reports first.', true); return; }
  const rows = [];
  rows.push(['LOW-BALANCE WALLETS (Balance <= Threshold)']);
  rows.push(['Wallet Code', 'Wallet Name', 'Type', 'Balance (PHP)', 'Threshold (PHP)', 'Shortfall (PHP)']);
  for (const w of (exc.lowBalanceWallets || [])) {
    rows.push([w.walletCode, w.walletName, w.walletType,
      Number(w.balance).toFixed(2), Number(w.lowBalanceThreshold).toFixed(2), Number(w.shortfall).toFixed(2)]);
  }
  rows.push([]);
  rows.push(['OVER-BUDGET CATEGORIES (Posted Spent >= Monthly Budget)']);
  rows.push(['Category Code', 'Category Name', 'Monthly Budget (PHP)', 'Posted Spent (PHP)', 'Over By (PHP)']);
  for (const c of (exc.overBudgetCategories || [])) {
    rows.push([c.categoryCode, c.categoryName,
      Number(c.monthlyBudget).toFixed(2), Number(c.totalSpent).toFixed(2), Number(c.overBy).toFixed(2)]);
  }
  downloadCsv(
    `AfterSpent_Exceptions_${lastReportCache.from}_to_${lastReportCache.to}.csv`,
    ['AfterSpent Exception Report', `Period: ${lastReportCache.from} to ${lastReportCache.to}`],
    rows
  );
}

async function loadReports() {
  const from = document.getElementById('repFrom').value;
  const to = document.getElementById('repTo').value;
  const walletId = document.getElementById('repWallet').value;
  const categoryId = document.getElementById('repCategory').value;
  const detParams = new URLSearchParams({ from, to });
  if (walletId) detParams.set('walletId', walletId);
  if (categoryId) detParams.set('categoryId', categoryId);
  const baseParams = new URLSearchParams({ from, to });

  const [det, sum, exc] = await Promise.all([
    api('/api/reports/detailed?' + detParams.toString()),
    api('/api/reports/summary?' + baseParams.toString()),
    api('/api/reports/exceptions?' + baseParams.toString())
  ]);
  lastReportCache = { detailed: det, summary: sum, exceptions: exc, from, to };

  document.getElementById('repDetailedTotal').textContent = `Total (${det.recordCount} lines): ${php(det.grandTotal)}`;
  document.getElementById('repDetailedBody').innerHTML = det.rows.map((r) => `
    <tr>
      <td>${esc(r.expenseDate)}</td><td><code>${esc(r.voucherNo)}</code></td><td>${esc(r.merchantName)}</td>
      <td>${esc(r.walletCode)}</td><td>${esc(r.categoryName)}</td><td>${esc(r.itemDescription)}</td>
      <td>${formatUserBadge(r.postedBy, r.postedByName)}</td>
      <td class="num">${r.quantity}</td><td class="num">${php(r.unitPrice)}</td><td class="num"><strong>${php(r.lineTotal)}</strong></td>
    </tr>
  `).join('') || '<tr><td colspan="10" class="muted">No posted expenses in selected range.</td></tr>';

  document.getElementById('repSummaryMeta').textContent =
    `Total Posted: ${php(sum.totalPostedSpent)} · Excluded Drafts: ${sum.excludedDraftCount} (${php(sum.excludedDraftTotal)})`;
  document.getElementById('repSummaryCatBody').innerHTML = sum.byCategory.map((c) => `
    <tr>
      <td><strong>${esc(c.categoryName)}</strong> <span class="muted">(${esc(c.categoryCode)})</span></td>
      <td class="num">${c.voucherCount}</td><td class="num">${c.itemCount}</td>
      <td class="num">${php(c.monthlyBudget)}</td><td class="num"><strong>${php(c.totalSpent)}</strong></td>
      <td class="num ${Number(c.remainingBudget) < 0 ? 'pill-danger' : ''}">${php(c.remainingBudget)}</td>
      <td>${renderBudgetBar(c.totalSpent, c.monthlyBudget)}</td>
    </tr>
  `).join('');
  document.getElementById('repSummaryWalBody').innerHTML = sum.byWallet.map((w) => `
    <tr>
      <td><strong>${esc(w.walletName)}</strong> <span class="muted">(${esc(w.walletCode)})</span></td>
      <td>${esc(w.walletType)}</td><td class="num">${w.voucherCount}</td>
      <td class="num"><strong>${php(w.totalSpent)}</strong></td><td class="num">${php(w.currentBalance)}</td>
    </tr>
  `).join('');

  document.getElementById('repExcWalBody').innerHTML = exc.lowBalanceWallets.map((w) => `
    <tr>
      <td><code>${esc(w.walletCode)}</code></td><td><strong>${esc(w.walletName)}</strong></td><td>${esc(w.walletType)}</td>
      <td class="num"><strong>${php(w.balance)}</strong></td><td class="num">${php(w.lowBalanceThreshold)}</td>
      <td class="num"><span class="pill pill-danger">${php(w.shortfall)}</span></td>
    </tr>
  `).join('') || '<tr><td colspan="6" class="muted">All active wallets are above their low-balance threshold.</td></tr>';

  document.getElementById('repExcCatBody').innerHTML = exc.overBudgetCategories.map((c) => `
    <tr>
      <td><code>${esc(c.categoryCode)}</code></td><td><strong>${esc(c.categoryName)}</strong></td>
      <td class="num">${php(c.monthlyBudget)}</td><td class="num"><strong>${php(c.totalSpent)}</strong></td>
      <td class="num"><span class="pill pill-danger">+${php(c.overBy)}</span></td>
    </tr>
  `).join('') || '<tr><td colspan="5" class="muted">No categories have exceeded their monthly budget in this period.</td></tr>';
}

async function loadUsers() {
  const data = await api('/api/users');
  document.getElementById('usersTableBody').innerHTML = data.users.map((u) => {
    const statusClass = u.accountStatus === 'ACTIVE' ? 'pill-ok'
      : (u.accountStatus === 'DELETED' ? 'pill-danger' : 'pill-muted');
    const actions = u.userId !== currentUser.userId ? `
      <button class="btn btn-sm btn-secondary" onclick="toggleUserActive(${u.userId}, ${!u.isActive})">${u.isActive ? 'Deactivate' : 'Activate'}</button>
      ${u.accountStatus !== 'DELETED' ? `<button class="btn btn-sm btn-danger" onclick="deleteUserAccount(${u.userId}, '${esc(u.username)}')">Delete</button>` : ''}
    ` : '<span class="muted">Current session</span>';
    return `
      <tr>
        <td>
          <div class="user-row-profile">
            <img src="${esc(avatarSrcFor(u.avatarKey, u.customAvatarPath))}" alt="" class="user-row-avatar">
            <div><strong>${esc(u.displayName || u.fullName)}</strong><div class="muted" style="font-size:11px;">${esc(u.avatarKey)}</div></div>
          </div>
        </td>
        <td><code>${esc(u.username)}</code></td>
        <td><span class="pill ${u.role === 'OWNER' ? 'pill-owner' : 'pill-member'}">${u.role}</span></td>
        <td><span class="pill ${statusClass}">${esc(u.accountStatus || (u.isActive ? 'ACTIVE' : 'DEACTIVATED'))}</span></td>
        <td>${u.showOnLogin ? 'Saved' : 'Hidden'}</td>
        <td>${actions}</td>
      </tr>`;
  }).join('');
}

async function createUser(e) {
  e.preventDefault();
  try {
    await api('/api/users', {
      method: 'POST',
      body: JSON.stringify({
        username: document.getElementById('uUsername').value.trim(),
        fullName: document.getElementById('uFullName').value.trim(),
        password: document.getElementById('uPassword').value,
        role: document.getElementById('uRole').value,
        avatarKey: document.getElementById('uAvatar').value
      })
    });
    showToast('Account created and added to login profiles!');
    document.getElementById('userForm').reset();
    await loadUsers();
  } catch (err) { showToast(err.message, true); }
}

window.toggleUserActive = async (id, active) => {
  try {
    await api(`/api/users/${id}`, { method: 'PUT', body: JSON.stringify({ isActive: active }) });
    showToast(active ? 'Account reactivated.' : 'Account deactivated.');
    await loadUsers();
  } catch (err) { showToast(err.message, true); }
};

window.deleteUserAccount = async (id, username) => {
  if (!confirm(`Delete account '${username}'? It will be removed from the login screen and blocked from signing in.`)) return;
  try {
    await api(`/api/users/${id}`, { method: 'DELETE' });
    showToast(`Account '${username}' deleted.`);
    await loadUsers();
  } catch (err) { showToast(err.message, true); }
};

async function loadAuditLogs() {
  const actionType = document.getElementById('auditFilter').value;
  const params = new URLSearchParams();
  if (actionType) params.set('actionType', actionType);
  const data = await api('/api/audit-logs?' + params.toString());
  document.getElementById('auditTableBody').innerHTML = data.logs.map((l) => `
    <tr>
      <td>${l.auditId}</td>
      <td style="white-space:nowrap;">${esc(l.createdAt.slice(0, 19))}</td>
      <td>${formatUserBadge(l.username, l.fullName)}</td>
      <td><span class="pill ${l.role === 'OWNER' ? 'pill-owner' : 'pill-member'}">${l.role}</span></td>
      <td><code>${esc(l.actionType)}</code></td>
      <td>${esc(l.entityName)}${l.entityId != null ? '#' + l.entityId : ''}</td>
      <td>${esc(l.details)}</td>
    </tr>
  `).join('') || '<tr><td colspan="7" class="muted">No audit logs yet.</td></tr>';
}

function esc(s) {
  return String(s ?? '').replace(/[&<>"']/g, (c) => ({
    '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;'
  }[c]));
}

init();
