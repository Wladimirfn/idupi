import { createIcon, installIcons } from "./icons.mjs";
import { adjacentPanelTab, mergeTerminalLines, nextUnreadCount, normalizePanelTab, relativeTimeLabel, resumeSummary, scrollFollowState, sortNotifications, terminalState, updatesCount, visiblePanelTab, visualState } from "./ui-state.mjs";
import { applyTheme, DEFAULT_APP_SETTINGS, mergeAppSettings, normalizeAppSettings, PRESET_COLORS } from "./theme.mjs";
import { filterModels, modelEffort, modelsForProvider, providersWithActiveKeys, shouldRefetchCatalog } from "./agent-catalog.mjs";
import { createWaterAnimation } from "./water.mjs";
import { planTurnSpeech, sanitizeForSpeech, shouldPreempt, speechChunkEnd, SPEECH_PRIORITY, toggleMessagePlayback } from "./voice.mjs";
import { QUICK_SUGGESTIONS, captureFileName, captureKeyAction, imagePoint, normalizeSelection, screenRectToImage } from "./capture.mjs";
import { beginDictation, dictationBusy, dictationFail, dictationFinal, dictationHoldClear, dictationHoldFinal, dictationPartial, dictationPermission, dictationStop, initialDictation } from "./dictation.mjs";
import { LIVE, initialLive, liveApprovalPending, liveApprovalResolved, liveBargeIn, liveFinal, liveListening, liveSpeechEnded, liveTurnFinished, startLive, stopLive } from "./live.mjs";

/*
 * IDUPI Desk: a thin, streaming client with a liquid-glass shell.
 *
 * Thin client: the server owns the turns, approvals, attachments and phone
 * notifications. This page renders them and sends the owner's actions.
 *
 * Token handling copies /terminal: it arrives in the URL fragment (#token=...),
 * which browsers never send to the server; it moves to sessionStorage and the
 * fragment is stripped from the address bar. It is only ever used in the
 * Authorization header, never in a request URL and never logged.
 */
(function () {
  "use strict";

  // The Go shell hosts this page in WebView2. In a plain browser the same page
  // paints its own dark pool so it still reads as a panel, never as white.
  var WEBVIEW = Boolean(
    window.chrome && window.chrome.webview && typeof window.chrome.webview.postMessage === "function"
  );
  document.documentElement.dataset.shell = WEBVIEW ? "webview" : "browser";

  var TOKEN_KEY = "idupi.desk.token";
  // The composer's unsent text survives a reload the shell forces (a server
  // restart or a load watchdog retry) without persisting anything else.
  var DRAFT_KEY = "idupi.desk.draft";
  var RECONNECT_MIN_MS = 800;
  var RECONNECT_MAX_MS = 8000;
  var STALL_MS = 60 * 1000;
  var STALL_TICK_MS = 5000;
  var MAX_FILE_BYTES = 50 * 1024 * 1024;

  // --- elements -----------------------------------------------------------

  var tokenView = document.getElementById("token-view");
  var tokenForm = document.getElementById("token-form");
  var tokenInput = document.getElementById("token-input");
  var tokenError = document.getElementById("token-error");
  var appView = document.getElementById("app-view");
  var drawerEl = document.getElementById("terminal-drawer");
  var drawerBackdrop = document.getElementById("terminal-drawer-backdrop");
  var drawerClose = document.getElementById("drawer-close");
  var drawerBody = document.querySelector(".terminal-drawer-body");
  var tabBar = document.querySelector(".tabbar");
  var drawerToggle = document.getElementById("drawer-toggle");
  var drawerToggleLight = document.getElementById("drawer-toggle-light");
  var drawerToggleCount = document.getElementById("drawer-toggle-count");
  var terminalsEl = document.getElementById("terminals");
  var terminalsEmpty = document.getElementById("terminals-empty");
  var maximizeButton = document.getElementById("maximize");
  var connectionEl = document.getElementById("connection");
  var trustToggle = document.getElementById("trust-toggle");
  var trustUntil = document.getElementById("trust-until");
  var trustForever = document.getElementById("trust-forever");
  var logoutButton = document.getElementById("logout");
  var notificationsEl = document.getElementById("notifications");
  var notificationsEmpty = document.getElementById("notifications-empty");
  var projectsEl = document.getElementById("projects");
  var projectsEmpty = document.getElementById("projects-empty");
  var messagesEl = document.getElementById("messages");
  var chatEmpty = document.getElementById("chat-empty");
  var followBar = document.getElementById("terminal-follow-bar");
  var followView = document.getElementById("terminal-follow-view");
  var followTitle = document.getElementById("terminal-follow-title");
  var followDot = document.getElementById("terminal-follow-dot");
  var terminalOutput = document.getElementById("terminal-output");
  var jumpLatestButton = document.getElementById("jump-latest");
  var jumpLatestBadge = document.getElementById("jump-latest-badge");
  var terminalExit = document.getElementById("terminal-exit");
  var terminalComposerContext = document.getElementById("terminal-composer-context");
  var terminalComposerTitle = document.getElementById("terminal-composer-title");
  var terminalComposerDot = document.getElementById("terminal-composer-dot");
  var approvalsEl = document.getElementById("approvals");
  var selectionEl = document.getElementById("selection");
  var selectionName = document.getElementById("selection-name");
  var selectionClear = document.getElementById("selection-clear");
  var attachmentsEl = document.getElementById("attachments");
  var quickSuggestions = document.getElementById("quick-suggestions");
  var captureButton = document.getElementById("capture-button");
  var captureOverlay = document.getElementById("capture-overlay");
  var captureStage = document.getElementById("capture-stage");
  var captureImage = document.getElementById("capture-image");
  var captureSelection = document.getElementById("capture-selection");
  var slashMenu = document.getElementById("slash-menu");
  var dictationButton = document.getElementById("dictation-button");
  var liveButton = document.getElementById("live-button");
  var composer = document.getElementById("composer");
  var inputEl = document.getElementById("input");
  var sendButton = document.getElementById("send");
  var dropzone = document.getElementById("dropzone");
  var noticeEl = document.getElementById("notice");
  var computerEl = document.getElementById("computer");
  var computerLabel = document.getElementById("computer-label");
  var computerStop = document.getElementById("computer-stop");
  var computerStopSettings = document.getElementById("computer-stop-settings");
  var computerKeep = document.getElementById("computer-keep");
  var computerStatus = document.getElementById("computer-status");
  var computerTrust = document.getElementById("computer-trust");
  var presenceTitle = document.getElementById("presence-title");
  var agentChipModel = document.getElementById("agent-chip-model");
  var agentChipTerminal = document.getElementById("agent-chip-terminal");
  var agentProvider = document.getElementById("agent-provider");
  var agentModel = document.getElementById("agent-model");
  var agentModelValue = document.getElementById("agent-model-value");
  var agentModelPicker = document.getElementById("agent-model-picker");
  var agentModelMenu = document.getElementById("agent-model-menu");
  var agentModelFilter = document.getElementById("agent-model-filter");
  var agentModelList = document.getElementById("agent-model-list");
  var agentModelEmpty = document.getElementById("agent-model-empty");
  var agentEffort = document.getElementById("agent-effort");
  var agentEffortField = document.getElementById("agent-effort-field");
  var agentEffortEmpty = document.getElementById("agent-effort-empty");
  var agentTerminal = document.getElementById("agent-terminal");
  var agentTerminalNote = document.getElementById("agent-terminal-note");
  var agentCatalogFields = document.getElementById("agent-catalog-fields");
  var agentSettingsCard = document.getElementById("agent-settings");
  var agentCatalogSkeleton = document.getElementById("agent-catalog-skeleton");
  var agentCatalogWarning = document.getElementById("agent-catalog-warning");
  var agentCatalogWarningText = document.getElementById("agent-catalog-warning-text");
  var agentCatalogRetry = document.getElementById("agent-catalog-retry");
  var themeMode = document.getElementById("theme-mode");
  var themePreset = document.getElementById("theme-preset");
  var settingsRevision = document.getElementById("settings-revision");
  var settingsConnection = document.getElementById("settings-connection");
  var noticesBadge = document.getElementById("notices-badge");
  var noticesTab = document.getElementById("tab-notices");
  var noticesCount = document.getElementById("notices-count");
  var noticesClear = document.getElementById("notifications-clear");
  var noticesClearConfirm = document.getElementById("notifications-clear-confirm");
  var noticesClearConfirmButton = document.getElementById("notifications-clear-confirm-button");
  var updatesTab = document.getElementById("tab-updates");
  var updatesBadge = document.getElementById("updates-badge");
  var updatesList = document.getElementById("updates-list");
  var updatesCountEl = document.getElementById("updates-count");
  var updatesEmpty = document.getElementById("updates-empty");
  var updatesError = document.getElementById("updates-error");
  var updatesStatus = document.getElementById("updates-status");
  var updatesRefresh = document.getElementById("updates-refresh");
  var updatesAuto = document.getElementById("updates-auto");
  var updatesBulk = document.getElementById("updates-bulk");
  var updatesApplySelected = document.getElementById("updates-apply-selected");
  var updatesJobEl = document.getElementById("updates-job");
  var updatesJobTitle = document.getElementById("updates-job-title");
  var updatesJobStatus = document.getElementById("updates-job-status");
  var updatesJobItems = document.getElementById("updates-job-items");
  var projectsCount = document.getElementById("projects-count");
  var projectExistingToggle = document.getElementById("project-existing-toggle");
  var projectCreateToggle = document.getElementById("project-create-toggle");
  var projectExistingForm = document.getElementById("project-existing-form");
  var projectCreateForm = document.getElementById("project-create-form");
  var projectPath = document.getElementById("project-path");
  var projectName = document.getElementById("project-name");
  var projectExistingError = document.getElementById("project-existing-error");
  var projectCreateError = document.getElementById("project-create-error");
  var projectBrowseToggle = document.getElementById("project-browse-toggle");
  var projectBrowser = document.getElementById("project-browser");
  var projectBrowserPath = document.getElementById("project-browser-path");
  var projectBrowserList = document.getElementById("project-browser-list");
  var projectBrowserUp = document.getElementById("project-browser-up");
  var fileInput = document.getElementById("file-input");
  var tabButtons = Array.from(document.querySelectorAll('[role="tab"]'));
  var panelEls = Array.from(document.querySelectorAll('[role="tabpanel"]'));
  var TAB_KEY = "idupi.desk.tab";
  var activeTab = "chat";
  var connectionState = "unavailable";
  var resumeCache = new Map();
  var projectAgents = new Map();
  var availableAgents = [
    { id: "claude", label: "Claude" },
    { id: "opencode", label: "OpenCode" },
    { id: "codex", label: "Codex" },
    { id: "qwen", label: "Qwen" },
    { id: "pi", label: "Pi" }
  ];
  var agentsLoaded = false;

  // --- state --------------------------------------------------------------

  var token = "";
  var trust = { enabled: false, expiresAt: null };
  var computer = { active: false, keepScreenshots: false };
  var projects = [];
  var selectedProjectId = null;
  var approvals = new Map();
  var notifications = new Map();
  var turns = new Map(); // id -> turn record from the server
  // Chat sessions (like the phone): every turn belongs to one conversation;
  // the legacy single feed is "desk". The panel only renders the current one.
  var CONVERSATION_KEY = "idupi-desk-conversation";
  var conversations = [];
  var currentConversationId = (function () {
    try {
      var saved = window.localStorage.getItem(CONVERSATION_KEY);
      return typeof saved === "string" && /^[A-Za-z0-9-]{1,64}$/.test(saved.trim()) ? saved.trim() : "desk";
    } catch {
      return "desk";
    }
  })();
  var streamText = new Map(); // id -> live assistant text
  // One spoken sequence at a time; the id is the turn (or approval) it reads.
  // pending counts queued utterances so Live can speak an answer sentence by
  // sentence as it streams and only reopen the mic when the last one ends.
  var speech = {
    supported: typeof window !== "undefined" && "speechSynthesis" in window,
    utterance: null,
    id: null,
    priority: null,
    pending: 0,
    gen: 0,
    onDrained: null
  };
  var lastTurnStatus = new Map();
  // Set by dictation (or window.idupiSetDictated) so the next turn carries
  // dictated: true and WP-07 reads the answer aloud.
  var composerDictated = false;
  var dictation = initialDictation();
  var dictationBase = "";
  // Live conversation: one finished phrase is sent, the answer is spoken,
  // and only then does the microphone reopen (see live.mjs).
  var live = initialLive();
  var liveReopenTimer = null;
  // After the answer stops speaking, ignore echo for a short guard window.
  var liveListenAfter = 0;
  // Streaming speech for the live turn: deltas are spoken sentence by sentence.
  var liveStream = { turnId: null, text: "", spoken: 0, queued: false, done: false };

  function resetLiveStream() {
    liveStream = { turnId: null, text: "", spoken: 0, queued: false, done: false };
  }
  var attachments = [];
  var streamGeneration = 0;
  var streamAbort = null;
  var reconnectTimer = null;
  var reconnectDelay = RECONNECT_MIN_MS;
  // Load handshake: the shell expects `ready` after every navigation to /desk
  // and compares the boot id with the server's to reload a stale document.
  var serverBootId = "";
  var readySent = false;
  var noticeTimer = null;
  var stallBase = new Map(); // id -> ms of last observed activity
  var uploading = false;
  var appSettings = normalizeAppSettings(DEFAULT_APP_SETTINGS);
  var settingsLoaded = false;
  var settingsEdit = 0;
  var waterAnimation = null;
  var terminals = [];
  var drawerOpen = false;
  var followedTerminalId = null;
  var terminalLines = [];
  var chatScroll = { following: true, unread: 0, jumping: false };
  var terminalScroll = { following: true, unread: 0, jumping: false };
  var terminalStreamGeneration = 0;
  var terminalStreamAbort = null;
  var terminalReconnectTimer = null;
  var terminalReconnectDelay = RECONNECT_MIN_MS;
  var browseState = { currentPath: "", parentPath: null };
  var fetchedCatalogs = {};
  var catalogReadErrors = {};
  var catalogFetchGeneration = 0;
  var catalogFetchInFlight = false;
  var modelMenuOpen = false;
  var modelFilterText = "";
  var activeModelId = "";
  var UPDATE_POLL_MS = 2000;
  var updates = { items: [], tracked: 0, refreshedAt: null, refreshing: false, error: null };
  var updatesBadgeCount = 0;
  var updatesLoaded = false;
  var updatesLoadInFlight = false;
  var updatesReloadQueued = false;
  var updatesSelection = new Set();
  var updatesExpanded = new Set();
  var updatesNotes = new Map(); // id -> releases[{version, body}]
  var updatesSummaries = new Map(); // id -> {status, text, error}
  var updatesSummaryTimers = new Map();
  var updatesSettingsLoaded = false;
  var updatesJob = null;
  var updatesJobTimer = null;

  // --- helpers ------------------------------------------------------------

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined && text !== null) node.textContent = String(text);
    return node;
  }

  function clear(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }

  function showNotice(text, kind) {
    noticeEl.textContent = text;
    noticeEl.dataset.kind = kind || "info";
    noticeEl.hidden = false;
    if (noticeTimer) clearTimeout(noticeTimer);
    noticeTimer = setTimeout(function () {
      noticeTimer = null;
      noticeEl.hidden = true;
    }, 4500);
  }

  function setConnection(state, text) {
    connectionState = state;
    connectionEl.dataset.state = state;
    connectionEl.replaceChildren(el("span", "status-dot"), document.createTextNode(text));
    settingsConnection.dataset.state = state;
    settingsConnection.replaceChildren(el("span", "status-dot"), document.createTextNode(text));
    updatePresence();
  }

  function timeLabel(iso) {
    var date = new Date(iso || "");
    if (!Number.isFinite(date.getTime())) return "";
    return date.toLocaleTimeString("es", { hour: "2-digit", minute: "2-digit" });
  }

  function trustLabel() {
    if (!trust.enabled) {
      trustUntil.textContent = "";
      return;
    }
    if (trust.forever) {
      trustUntil.textContent = "hasta que lo apagues";
      return;
    }
    var date = new Date(trust.expiresAt || "");
    trustUntil.textContent = Number.isFinite(date.getTime())
      ? "hasta " + date.toLocaleTimeString("es", { hour: "2-digit", minute: "2-digit" })
      : "";
  }

  function selectedProject() {
    if (!selectedProjectId) return null;
    for (var i = 0; i < projects.length; i += 1) {
      if (projects[i].id === selectedProjectId) return projects[i];
    }
    return null;
  }

  // --- follow position, unread arrivals and jump-to-latest ----------------

  function reducedMotionPreferred() {
    return Boolean(window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches);
  }

  function restoreScrollPosition(node, state, previousTop, forceLatest) {
    if (forceLatest) {
      state.following = true;
      state.jumping = false;
    }
    if (state.following) {
      state.unread = 0;
      node.scrollTop = node.scrollHeight;
    } else {
      var maxTop = Math.max(0, node.scrollHeight - node.clientHeight);
      node.scrollTop = Math.min(previousTop, maxTop);
    }
    updateJumpLatest();
  }

  function updateJumpLatest() {
    var terminalMode = Boolean(followedTerminalId);
    var node = terminalMode ? terminalOutput : messagesEl;
    var state = terminalMode ? terminalScroll : chatScroll;
    var position = scrollFollowState(node);
    var visible = activeTab === "chat" && position.showJump;
    var count = state.unread;
    jumpLatestButton.hidden = !visible;
    jumpLatestBadge.hidden = count === 0;
    jumpLatestBadge.textContent = count > 99 ? "99+" : String(count);
    var label = terminalMode ? "Reanudar el desplazamiento de la terminal" : "Ir a lo más reciente";
    if (count > 0) {
      label += terminalMode
        ? ", " + count + (count === 1 ? " línea nueva" : " líneas nuevas")
        : ", " + count + (count === 1 ? " mensaje nuevo" : " mensajes nuevos");
    }
    jumpLatestButton.dataset.mode = terminalMode ? "terminal" : "chat";
    jumpLatestButton.setAttribute("aria-label", label);
    jumpLatestButton.title = label;
  }

  function handleFollowingScroll(node, state) {
    var position = scrollFollowState(node);
    if (position.atBottom) {
      state.following = true;
      state.jumping = false;
      state.unread = 0;
    } else if (!state.jumping) {
      state.following = false;
    }
    updateJumpLatest();
  }

  function jumpToLatest() {
    var node = followedTerminalId ? terminalOutput : messagesEl;
    var state = followedTerminalId ? terminalScroll : chatScroll;
    var reducedMotion = reducedMotionPreferred();
    state.following = true;
    state.unread = 0;
    state.jumping = !reducedMotion;
    if (typeof node.scrollTo === "function") {
      node.scrollTo({ top: node.scrollHeight, behavior: reducedMotion ? "auto" : "smooth" });
    } else {
      node.scrollTop = node.scrollHeight;
    }
    updateJumpLatest();
  }

  function cancelSmoothJump(state) {
    state.jumping = false;
  }

  messagesEl.addEventListener("scroll", function () { handleFollowingScroll(messagesEl, chatScroll); });
  messagesEl.addEventListener("wheel", function () { cancelSmoothJump(chatScroll); }, { passive: true });
  messagesEl.addEventListener("touchstart", function () { cancelSmoothJump(chatScroll); }, { passive: true });
  terminalOutput.addEventListener("scroll", function () { handleFollowingScroll(terminalOutput, terminalScroll); });
  terminalOutput.addEventListener("wheel", function () { cancelSmoothJump(terminalScroll); }, { passive: true });
  terminalOutput.addEventListener("touchstart", function () { cancelSmoothJump(terminalScroll); }, { passive: true });
  jumpLatestButton.addEventListener("click", jumpToLatest);
  window.addEventListener("resize", positionDrawerBody);
  window.addEventListener("resize", updateJumpLatest);
  window.addEventListener("resize", positionModelMenu);
  document.getElementById("panel-settings").addEventListener("scroll", positionModelMenu, { passive: true });

  // --- accessible tabs and water state ------------------------------------

  function storeTab() {
    try { window.localStorage.setItem(TAB_KEY, activeTab); } catch { /* optional */ }
  }

  function selectTab(value, focus) {
    if (drawerOpen) setDrawerOpen(false);
    activeTab = visiblePanelTab(value, updatesBadgeCount);
    tabButtons.forEach(function (button) {
      var active = button.dataset.tab === activeTab;
      button.setAttribute("aria-selected", String(active));
      button.tabIndex = active ? 0 : -1;
      if (active && focus) button.focus();
    });
    panelEls.forEach(function (panel) {
      panel.hidden = panel.id !== "panel-" + activeTab;
    });
    composer.hidden = activeTab !== "chat";
    updateApprovalVisibility();
    dropzone.hidden = true;
    appView.dataset.currentTab = activeTab;
    if (activeTab === "chat") {
      restoreScrollPosition(followedTerminalId ? terminalOutput : messagesEl, followedTerminalId ? terminalScroll : chatScroll, 0, true);
    }
    updateJumpLatest();
    storeTab();
    if (activeTab === "updates") {
      void loadUpdates();
      void loadUpdatesSettings();
    }
  }

  function hiddenTab(tab) {
    return tab === "updates" && updatesBadgeCount === 0;
  }

  function badgeValue(button, badge, count, name) {
    var label = name || "Avisos";
    badge.hidden = count === 0;
    badge.textContent = count > 0 ? String(count) : "";
    button.setAttribute("aria-label", count > 0 ? label + ", " + count : label);
  }

  function countText(count, singular, plural) {
    if (count === 0) return "";
    return count + " " + (count === 1 ? singular : plural);
  }

  function updatePresence() {
    var state = visualState({
      connected: Boolean(token) && connectionState === "live",
      approvals: Array.from(approvals.values()),
      notifications: Array.from(notifications.values()),
      turns: Array.from(turns.values()),
      computer: computer.active === true
    });
    appView.dataset.state = state.id;
    presenceTitle.textContent = state.title;
    badgeValue(noticesTab, noticesBadge, notifications.size, "Avisos");
    badgeValue(updatesTab, updatesBadge, updatesBadgeCount, "Actualizaciones");
    noticesClear.hidden = notifications.size === 0 || !noticesClearConfirm.hidden;
    if (notifications.size === 0) noticesClearConfirm.hidden = true;
    noticesCount.textContent = notifications.size > 0
      ? countText(notifications.size, "aviso", "avisos")
      : "Al día";
    projectsCount.textContent = countText(projects.length, "registrado", "registrados");
  }

  function openChat(text) {
    stopTerminalFollow();
    selectTab("chat");
    if (text) inputEl.value = text;
    autosize();
    inputEl.focus();
  }

  tabButtons.forEach(function (button) {
    button.addEventListener("click", function () { selectTab(button.dataset.tab); });
    button.addEventListener("keydown", function (event) {
      var destination = null;
      if (event.key === "ArrowRight") destination = adjacentPanelTab(activeTab, 1, hiddenTab);
      if (event.key === "ArrowLeft") destination = adjacentPanelTab(activeTab, -1, hiddenTab);
      if (event.key === "Home") destination = "chat";
      if (event.key === "End") destination = "settings";
      if (destination) { event.preventDefault(); selectTab(destination, true); return; }
      if (event.key === "ArrowDown") {
        event.preventDefault();
        document.getElementById("panel-" + activeTab).focus();
      }
    });
  });

  document.querySelectorAll("[data-prompt]").forEach(function (button) {
    button.addEventListener("click", function () {
      inputEl.value = button.dataset.prompt;
      autosize();
      inputEl.focus();
    });
  });

  function hidePanel() {
    if (WEBVIEW) {
      window.chrome.webview.postMessage({ type: "hide" });
      return;
    }
    // In a browser, hiding the entire UI would leave a blank page. Keep the
    // panel open and explain only this shell-specific control's availability.
    showNotice("La ventana se oculta desde el shell de IDUPI.");
  }
  document.getElementById("minimize").addEventListener("click", hidePanel);
  document.getElementById("close-window").addEventListener("click", hidePanel);
  maximizeButton.hidden = !WEBVIEW;
  maximizeButton.addEventListener("click", function () {
    if (WEBVIEW) window.chrome.webview.postMessage({ type: "maximize" });
  });

  // --- token gate ---------------------------------------------------------

  function tokenFromHash() {
    var raw = window.location.hash || "";
    if (raw.length < 2) return "";
    var params = new URLSearchParams(raw.slice(1));
    return (params.get("token") || "").trim();
  }

  function turnFromHash() {
    var raw = window.location.hash || "";
    if (raw.length < 2) return "";
    var params = new URLSearchParams(raw.slice(1));
    return (params.get("turn") || "").trim();
  }

  function storedToken() {
    try {
      return (window.sessionStorage.getItem(TOKEN_KEY) || "").trim();
    } catch {
      return "";
    }
  }

  function persistToken(value) {
    try {
      window.sessionStorage.setItem(TOKEN_KEY, value);
    } catch {
      /* storage disabled: keep it in memory for this page only */
    }
  }

  function clearStoredToken() {
    try {
      window.sessionStorage.removeItem(TOKEN_KEY);
    } catch {
      /* nothing persisted to remove */
    }
  }

  function showTokenForm(message) {
    appView.hidden = true;
    tokenView.hidden = false;
    tokenError.hidden = !message;
    tokenError.textContent = message || "";
    tokenInput.focus();
  }

  function forgetToken(message) {
    token = "";
    clearStoredToken();
    stopTerminalFollow();
    terminals = [];
    renderTerminals();
    setDrawerOpen(false);
    stopStream();
    approvals.clear();
    notifications.clear();
    turns.clear();
    streamText.clear();
    setConnection("unavailable", "Sin conexión");
    showTokenForm(message);
  }

  // --- API ----------------------------------------------------------------

  async function api(path, options) {
    var opts = options || {};
    var headers = {};
    var key;
    for (key in opts.headers || {}) headers[key] = opts.headers[key];
    headers.Authorization = "Bearer " + token;
    var res = await fetch(path, {
      cache: "no-store",
      method: opts.method || "GET",
      headers: headers,
      body: opts.body,
      signal: opts.signal
    });
    if (res.status === 401) {
      forgetToken("Token rechazado. Intenta de nuevo.");
      throw new Error("unauthorized");
    }
    return res;
  }

  async function readCode(res) {
    try {
      var body = await res.json();
      return body && body.code ? body.code : "";
    } catch {
      return "";
    }
  }

  // --- shared phone + desk settings --------------------------------------

  function optionLabel(entries, id, fallback) {
    var list = Array.isArray(entries) ? entries : [];
    for (var i = 0; i < list.length; i += 1) {
      if (list[i] && list[i].id === id) return list[i].label || list[i].id;
    }
    return fallback || id || "";
  }

  function fillSelect(select, entries, selected, keepUnknown) {
    clear(select);
    var values = entries.map(function (entry) { return entry.value; });
    if (keepUnknown !== false && selected && !values.includes(selected)) {
      entries.unshift({ value: selected, label: selected, disabled: false });
      values.unshift(selected);
    }
    entries.forEach(function (entry) {
      var option = el("option", "", entry.label);
      option.value = entry.value;
      option.disabled = entry.disabled === true;
      select.appendChild(option);
    });
    select.value = values.includes(selected) ? selected : (entries[0] && entries[0].value) || "";
    select.disabled = entries.length === 0;
  }

  function terminalAgentIdValue() {
    return appSettings.agent.terminalAgentId || appSettings.agent.agent || "claude";
  }

  function hasCatalogEntry(agentId) {
    var stored = appSettings.options.agentCatalogs;
    return Boolean(fetchedCatalogs[agentId] || (stored && stored[agentId]));
  }

  // The agent whose catalog "Modelo del chat" edits: the terminal agent when
  // the server has a catalog for it, otherwise the turn agent (Claude), which
  // is the one that actually answers the chat (e.g. Command Code, Gemini).
  function selectedAgentId() {
    var terminal = terminalAgentIdValue();
    if (hasCatalogEntry(terminal)) return terminal;
    var stored = appSettings.options.agentCatalogs;
    var catalogKnown = Object.keys(fetchedCatalogs).length > 0
      || Boolean(stored && Object.keys(stored).length > 0);
    return catalogKnown ? (appSettings.agent.agent || "claude") : terminal;
  }

  function bindingFor(agentId) {
    var agent = appSettings.agent;
    var bindings = agent.bindings && typeof agent.bindings === "object" ? agent.bindings : {};
    if (bindings[agentId] && typeof bindings[agentId] === "object") return bindings[agentId];
    if (agentId === agent.agent) {
      return { provider: agent.provider || "", model: agent.model || "", effort: agent.effort || "" };
    }
    return { provider: "", model: "", effort: "" };
  }

  function agentDefinition(agentId) {
    var agents = Array.isArray(appSettings.options.agents) ? appSettings.options.agents : [];
    var definition = agents.find(function (entry) { return entry && entry.id === agentId; });
    if (definition) return definition;
    return appSettings.options.terminalAgents.find(function (entry) { return entry && entry.id === agentId; }) || null;
  }

  function agentLabel(agentId) {
    var stored = appSettings.options.agentCatalogs && appSettings.options.agentCatalogs[agentId];
    var fetched = fetchedCatalogs[agentId];
    var definition = agentDefinition(agentId);
    return (fetched && fetched.label) || (stored && stored.label) || (definition && definition.label) || agentId;
  }

  function catalogFor(agentId) {
    var options = appSettings.options;
    var stored = options.agentCatalogs && options.agentCatalogs[agentId];
    var entry = fetchedCatalogs[agentId] || stored;
    if (!entry) {
      var providerIds = Array.isArray(options.providers[agentId]) ? options.providers[agentId] : [];
      var modelIds = Array.isArray(options.models[agentId]) ? options.models[agentId] : [];
      if (providerIds.length > 0 || modelIds.length > 0) {
        entry = {
          id: agentId,
          label: agentLabel(agentId),
          status: "ok",
          providers: providerIds.map(function (id) { return { id: id, label: id, keyActive: true }; }),
          models: modelIds.map(function (id) {
            var provider = providerIds.find(function (candidate) { return id.indexOf(candidate + "/") === 0; }) || providerIds[0] || "";
            return { id: id, provider: provider, label: id, efforts: options.efforts.slice() };
          })
        };
      }
    }
    entry = entry || { id: agentId, label: agentLabel(agentId), status: "loading", providers: [], models: [] };
    if (catalogReadErrors[agentId]) return Object.assign({}, entry, { status: "error" });
    return entry;
  }

  function effortLabel(id) {
    return ({ low: "Bajo", medium: "Medio", high: "Alto", max: "Máximo" })[id] || id;
  }

  function positionModelMenu() {
    if (!modelMenuOpen || agentModelMenu.hidden || agentModelMenu.offsetParent === null) return;
    var panel = document.getElementById("panel-settings");
    var panelRect = panel.getBoundingClientRect();
    var triggerRect = agentModel.getBoundingClientRect();
    var topEdge = Math.max(8, panelRect.top + 8);
    var bottomEdge = Math.min(window.innerHeight - 8, panelRect.bottom - 8);

    agentModelMenu.style.maxHeight = "none";
    agentModelMenu.dataset.placement = "down";
    var desiredHeight = agentModelMenu.scrollHeight;
    var below = Math.max(0, Math.floor(bottomEdge - triggerRect.bottom - 5));
    var above = Math.max(0, Math.floor(triggerRect.top - topEdge - 5));
    var flip = desiredHeight > below && above > below;
    var available = Math.min(desiredHeight, flip ? above : below);

    agentModelMenu.dataset.placement = flip ? "up" : "down";
    agentModelMenu.style.maxHeight = Math.max(0, available) + "px";
  }

  function focusModelOption(modelId) {
    var options = Array.from(agentModelList.querySelectorAll(".model-picker-option"));
    var target = options.find(function (option) { return option.dataset.modelId === modelId; }) || options[0];
    if (!target) return;
    activeModelId = target.dataset.modelId;
    options.forEach(function (option) {
      var active = option === target;
      option.dataset.active = String(active);
      option.tabIndex = active ? 0 : -1;
    });
    agentModelList.setAttribute("aria-activedescendant", target.id);
    target.focus();
  }

  function renderModelOptions(models, selectedId) {
    var restoreFocus = agentModelList.contains(document.activeElement);
    var filtered = filterModels(models, modelFilterText);
    var selectedVisible = filtered.some(function (model) { return model.id === activeModelId; });
    if (!selectedVisible) {
      var selected = filtered.find(function (model) { return model.id === selectedId; });
      activeModelId = (selected && selected.id) || (filtered[0] && filtered[0].id) || "";
    }
    clear(agentModelList);
    filtered.forEach(function (model, index) {
      var option = el("button", "model-picker-option");
      option.type = "button";
      option.id = "agent-model-option-" + index;
      option.dataset.modelId = model.id;
      option.setAttribute("role", "option");
      option.setAttribute("aria-selected", String(model.id === selectedId));
      option.setAttribute("aria-label", model.label && model.label !== model.id ? model.label + ", " + model.id : model.id);
      option.dataset.active = String(model.id === activeModelId);
      option.tabIndex = model.id === activeModelId ? 0 : -1;
      option.appendChild(el("strong", "", model.label || model.id));
      if (model.label && model.label !== model.id) option.appendChild(el("small", "", model.id));
      option.addEventListener("click", function () { chooseModel(model.id); });
      agentModelList.appendChild(option);
    });
    agentModelEmpty.hidden = filtered.length > 0;
    agentModelList.hidden = filtered.length === 0;
    if (modelFilterText !== agentModelFilter.value) agentModelFilter.value = modelFilterText;
    if (activeModelId) agentModelList.setAttribute("aria-activedescendant", "agent-model-option-" + filtered.findIndex(function (model) { return model.id === activeModelId; }));
    else agentModelList.removeAttribute("aria-activedescendant");
    if (restoreFocus && activeModelId) focusModelOption(activeModelId);
    if (modelMenuOpen) positionModelMenu();
  }

  function renderAgentSettings() {
    var agentId = selectedAgentId();
    var agent = appSettings.agent;
    var options = appSettings.options;
    var binding = bindingFor(agentId);
    var catalog = catalogFor(agentId);
    var loading = catalog.status === "loading";
    var warning = catalog.status === "degraded" || catalog.status === "error";
    var label = agentLabel(agentId);

    fillSelect(agentTerminal, options.terminalAgents.map(function (entry) {
      return { value: entry.id, label: entry.label || entry.id, disabled: entry.available === false };
    }), agent.terminalAgentId);

    var terminalId = terminalAgentIdValue();
    var definition = agentDefinition(terminalId);
    var terminalOnly = Boolean(definition && definition.turnSupportedBySurface && definition.turnSupportedBySurface.desk === false);
    agentTerminalNote.hidden = !terminalOnly;
    agentTerminalNote.textContent = terminalOnly ? "El chat usa Claude; " + agentLabel(terminalId) + " trabaja en su terminal." : "";
    agentCatalogSkeleton.hidden = !loading;
    agentCatalogFields.hidden = loading;
    agentCatalogWarning.hidden = !warning;
    agentCatalogWarningText.textContent = warning ? "No pude leer los modelos de " + label + ", muestro los últimos conocidos" : "";
    agentCatalogRetry.disabled = catalogFetchInFlight;

    var providers = providersWithActiveKeys(catalog);
    fillSelect(agentProvider, providers.map(function (provider) {
      return { value: provider.id, label: provider.label || provider.id, disabled: false };
    }), binding.provider, false);
    var providerId = agentProvider.value;
    var models = modelsForProvider(catalog, providerId);
    var selectedModel = catalog.models && catalog.models.find(function (model) { return model && model.id === binding.model; });
    var modelName = binding.model || (models.length === 0 ? "No hay modelos disponibles" : "Elige un modelo");
    agentModelValue.textContent = modelName;
    agentModelValue.title = binding.model || "";
    agentModel.value = binding.model || "";
    agentModel.disabled = models.length === 0;
    agentModelFilter.disabled = models.length === 0;
    agentModelMenu.hidden = !modelMenuOpen;
    agentModel.setAttribute("aria-expanded", String(modelMenuOpen));
    agentSettingsCard.classList.toggle("model-menu-open", modelMenuOpen);
    renderModelOptions(models, binding.model);

    var efforts = selectedModel && Array.isArray(selectedModel.efforts) ? selectedModel.efforts : [];
    var noEffort = efforts.length === 0;
    agentEffortField.hidden = noEffort;
    agentEffortEmpty.hidden = !noEffort;
    fillSelect(agentEffort, efforts.map(function (id) {
      return { value: id, label: effortLabel(id), disabled: false };
    }), modelEffort(selectedModel, binding.effort), false);

    var runner = bindingFor(agent.agent);
    var runnerText = runner.model || "Sin modelo";
    if (runner.effort) runnerText += " · " + runner.effort;
    agentChipModel.textContent = runnerText;
    agentChipTerminal.textContent = "Terminal: " + optionLabel(options.terminalAgents, agent.terminalAgentId, agent.terminalAgentId);
    document.getElementById("agent-shortcut").title = runnerText + " · Terminal: "
      + optionLabel(options.terminalAgents, agent.terminalAgentId, agent.terminalAgentId);
    settingsRevision.textContent = appSettings.revision > 0 ? "Rev. " + appSettings.revision : "";
  }

  function setModelMenuOpen(open, focusTarget) {
    var opening = open === true && !modelMenuOpen;
    if (opening) {
      modelFilterText = "";
      activeModelId = "";
    }
    modelMenuOpen = open === true;
    if (modelMenuOpen) {
      renderAgentSettings();
    } else {
      agentModelMenu.hidden = true;
      agentModelMenu.style.maxHeight = "";
      agentModel.setAttribute("aria-expanded", "false");
      agentSettingsCard.classList.remove("model-menu-open");
    }
    if (!modelMenuOpen && focusTarget === "toggle") agentModel.focus();
    if (modelMenuOpen && focusTarget === "filter") agentModelFilter.focus();
    if (modelMenuOpen && focusTarget === "option") focusModelOption(activeModelId);
  }

  function saveAgentBinding(patch) {
    var bindings = {};
    bindings[selectedAgentId()] = patch;
    return saveSharedSettings("agent", { bindings: bindings });
  }

  function chooseModel(modelId) {
    var catalog = catalogFor(selectedAgentId());
    var model = (Array.isArray(catalog.models) ? catalog.models : []).find(function (entry) {
      return entry && entry.id === modelId && entry.provider === agentProvider.value;
    });
    if (!model) return;
    var binding = bindingFor(selectedAgentId());
    var patch = { provider: model.provider, model: model.id };
    var effort = modelEffort(model, binding.effort);
    if (effort) patch.effort = effort;
    activeModelId = model.id;
    setModelMenuOpen(false, "toggle");
    void saveAgentBinding(patch);
  }

  function changeAgentProvider() {
    var agentId = selectedAgentId();
    var catalog = catalogFor(agentId);
    var binding = bindingFor(agentId);
    var models = modelsForProvider(catalog, agentProvider.value);
    var model = models.find(function (entry) { return entry.id === binding.model; }) || models[0];
    if (!model) {
      void saveAgentBinding({ provider: agentProvider.value });
      return;
    }
    var patch = { provider: agentProvider.value, model: model.id };
    var effort = modelEffort(model, binding.effort);
    if (effort) patch.effort = effort;
    modelFilterText = "";
    activeModelId = model.id;
    setModelMenuOpen(false);
    void saveAgentBinding(patch);
  }

  function focusSiblingModelOption(event) {
    var options = Array.from(agentModelList.querySelectorAll(".model-picker-option"));
    if (options.length === 0) return;
    var current = options.findIndex(function (option) { return option.dataset.modelId === activeModelId; });
    var next = current;
    if (event.key === "ArrowDown") next = Math.min(options.length - 1, current + 1);
    if (event.key === "ArrowUp") next = Math.max(0, current - 1);
    if (event.key === "Home") next = 0;
    if (event.key === "End") next = options.length - 1;
    event.preventDefault();
    focusModelOption(options[next].dataset.modelId);
  }

  async function loadAgentCatalog() {
    if (!token) return;
    var generation = ++catalogFetchGeneration;
    catalogFetchInFlight = true;
    renderAgentSettings();
    try {
      var res = await api("/api/v1/agent-catalog");
      if (res.status === 404) return;
      if (!res.ok) throw new Error("catalog-not-loaded");
      var body = await res.json();
      if (generation !== catalogFetchGeneration) return;
      var catalogs = {};
      (Array.isArray(body.agents) ? body.agents : []).forEach(function (entry) {
        if (entry && typeof entry.id === "string") catalogs[entry.id] = entry;
      });
      fetchedCatalogs = catalogs;
      catalogReadErrors = {};
      if (Number.isFinite(body.catalogRevision)) appSettings.catalogRevision = body.catalogRevision;
    } catch (err) {
      if (String(err.message) === "unauthorized") return;
      if (generation === catalogFetchGeneration) catalogReadErrors[selectedAgentId()] = true;
    } finally {
      if (generation === catalogFetchGeneration) {
        catalogFetchInFlight = false;
        renderAgentSettings();
      }
    }
  }

  function renderThemeSettings() {
    var modeLabels = { DARK: "Oscuro", LIGHT: "Claro", CUSTOM: "Personalizado" };
    fillSelect(themeMode, appSettings.options.modes.map(function (mode) {
      return { value: mode, label: modeLabels[mode] || mode, disabled: false };
    }), appSettings.theme.mode);
    fillSelect(themePreset, appSettings.options.presets.map(function (preset) {
      return { value: preset, label: (PRESET_COLORS[preset] && PRESET_COLORS[preset].label) || preset, disabled: false };
    }), appSettings.theme.preset);
  }

  function renderSharedSettings() {
    applyTheme(appSettings.theme);
    renderAgentSettings();
    renderThemeSettings();
  }

  function applyAppSettings(value, external) {
    var next = normalizeAppSettings(value);
    if (external && settingsLoaded && next.revision > 0 && next.revision < appSettings.revision) return;
    var refreshCatalog = settingsLoaded && shouldRefetchCatalog(appSettings.catalogRevision, next.catalogRevision);
    appSettings = next;
    settingsLoaded = true;
    if (external) settingsEdit += 1; // an SSE update is newer server truth
    if (refreshCatalog) fetchedCatalogs = {};
    renderSharedSettings();
    if (refreshCatalog) void loadAgentCatalog();
  }

  async function loadAppSettings() {
    try {
      var res = await api("/api/v1/app-settings");
      if (res.status === 404) {
        // Older servers have no shared endpoint. Keep the phone's default theme
        // without showing an error or changing any existing desk behaviour.
        if (!settingsLoaded) applyAppSettings(DEFAULT_APP_SETTINGS, false);
        return;
      }
      if (!res.ok) return;
      var body = await res.json();
      applyAppSettings(body, true);
    } catch {
      if (!settingsLoaded) applyAppSettings(DEFAULT_APP_SETTINGS, false);
    }
    void loadAgentCatalog();
  }

  async function saveSharedSettings(section, patch) {
    var previous = appSettings;
    var revision = ++settingsEdit;
    appSettings = mergeAppSettings(appSettings, section, patch);
    renderSharedSettings(); // optimistic: theme, chip and selects move together
    try {
      var request = {};
      request[section] = patch;
      if (previous.revision > 0) request.baseRevision = previous.revision;
      var res = await api("/api/v1/app-settings", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(request)
      });
      if (!res.ok) throw new Error("settings-not-saved");
      var body = await res.json();
      if (revision === settingsEdit) applyAppSettings(body, false);
    } catch (err) {
      if (String(err.message) === "unauthorized") return;
      if (revision === settingsEdit) {
        appSettings = previous;
        renderSharedSettings();
        showNotice("No se pudo guardar el cambio. Se restauró la configuración anterior.", "error");
      }
    }
  }

  agentProvider.addEventListener("change", changeAgentProvider);
  agentEffort.addEventListener("change", function () {
    void saveAgentBinding({ effort: agentEffort.value });
  });
  agentTerminal.addEventListener("change", function () {
    modelFilterText = "";
    activeModelId = "";
    setModelMenuOpen(false);
    void saveSharedSettings("agent", { terminalAgentId: agentTerminal.value });
    void loadAgentCatalog();
  });
  agentModel.addEventListener("click", function () {
    if (modelMenuOpen) setModelMenuOpen(false);
    else setModelMenuOpen(true, "filter");
  });
  agentModel.addEventListener("keydown", function (event) {
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault();
      setModelMenuOpen(true, "option");
      return;
    }
    if (event.key === "Escape" && modelMenuOpen) {
      event.preventDefault();
      setModelMenuOpen(false, "toggle");
    }
  });
  agentModelFilter.addEventListener("input", function () {
    modelFilterText = agentModelFilter.value;
    activeModelId = "";
    var catalog = catalogFor(selectedAgentId());
    renderModelOptions(modelsForProvider(catalog, agentProvider.value), bindingFor(selectedAgentId()).model);
  });
  agentModelFilter.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      event.preventDefault();
      event.stopPropagation();
      setModelMenuOpen(false, "toggle");
      return;
    }
    if (event.key === "ArrowDown") {
      event.preventDefault();
      event.stopPropagation();
      focusModelOption(activeModelId);
      return;
    }
    if (event.key === "Enter" && activeModelId) {
      event.preventDefault();
      event.stopPropagation();
      chooseModel(activeModelId);
    }
  });
  agentModelMenu.addEventListener("keydown", function (event) {
    if (event.key === "Escape") {
      event.preventDefault();
      setModelMenuOpen(false, "toggle");
      return;
    }
    if (event.key === "Tab") {
      event.preventDefault();
      var destination = event.shiftKey ? agentModel : (agentEffortField.hidden ? themeMode : agentEffort);
      setModelMenuOpen(false);
      destination.focus();
      return;
    }
    if (["ArrowDown", "ArrowUp", "Home", "End"].includes(event.key)) {
      focusSiblingModelOption(event);
      return;
    }
    if ((event.key === "Enter" || event.key === " ") && event.target.classList.contains("model-picker-option")) {
      event.preventDefault();
      chooseModel(event.target.dataset.modelId);
    }
  });
  agentModelMenu.addEventListener("focusin", function (event) {
    if (event.target.classList.contains("model-picker-option")) {
      activeModelId = event.target.dataset.modelId;
    }
  });
  document.addEventListener("click", function (event) {
    if (modelMenuOpen && !agentModelPicker.contains(event.target)) setModelMenuOpen(false);
  });
  agentCatalogRetry.addEventListener("click", function () { void loadAgentCatalog(); });

  document.querySelectorAll("[data-theme-field]").forEach(function (select) {
    select.addEventListener("change", function () {
      var patch = {};
      patch[select.dataset.themeField] = select.value;
      void saveSharedSettings("theme", patch);
    });
  });
  document.getElementById("agent-shortcut").addEventListener("click", function () {
    selectTab("settings");
    agentTerminal.focus();
  });

  // --- adding and creating projects ---------------------------------------

  function setFormError(node, message) {
    node.textContent = message || "";
    node.hidden = !message;
  }

  function hideProjectForms() {
    projectExistingForm.hidden = true;
    projectCreateForm.hidden = true;
    projectBrowser.hidden = true;
    projectExistingToggle.setAttribute("aria-expanded", "false");
    projectCreateToggle.setAttribute("aria-expanded", "false");
    projectBrowseToggle.setAttribute("aria-expanded", "false");
    setFormError(projectExistingError, "");
    setFormError(projectCreateError, "");
  }

  function toggleProjectForm(kind) {
    var showExisting = kind === "existing" && projectExistingForm.hidden;
    var showCreate = kind === "create" && projectCreateForm.hidden;
    hideProjectForms();
    projectExistingForm.hidden = !showExisting;
    projectCreateForm.hidden = !showCreate;
    projectExistingToggle.setAttribute("aria-expanded", String(showExisting));
    projectCreateToggle.setAttribute("aria-expanded", String(showCreate));
    if (showExisting) projectPath.focus();
    if (showCreate) projectName.focus();
  }

  async function apiError(res, fallback) {
    try {
      var body = await res.json();
      return body.message || body.error || fallback;
    } catch {
      return fallback;
    }
  }

  function acceptProject(project) {
    if (!project || !project.id) return;
    var index = projects.findIndex(function (entry) {
      return entry.id === project.id || (project.path && entry.path && entry.path.toLowerCase() === project.path.toLowerCase());
    });
    if (index >= 0) projects[index] = Object.assign({}, projects[index], project);
    else projects.push(project);
    selectedProjectId = project.id;
    renderProjects();
    renderSelection();
  }

  async function submitExistingProject() {
    var path = projectPath.value.trim();
    if (!path) {
      setFormError(projectExistingError, "Escribe o elige una carpeta.");
      return;
    }
    var button = projectExistingForm.querySelector('[type="submit"]');
    button.disabled = true;
    setFormError(projectExistingError, "");
    try {
      var res = await api("/api/v1/projects/add", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ path: path })
      });
      if (res.status === 404) return;
      if (!res.ok) {
        setFormError(projectExistingError, await apiError(res, "No se pudo agregar la carpeta."));
        return;
      }
      var body = await res.json();
      acceptProject(body.project);
      projectPath.value = "";
      hideProjectForms();
    } catch (err) {
      if (String(err.message) !== "unauthorized") setFormError(projectExistingError, "No se pudo agregar la carpeta.");
    } finally {
      button.disabled = false;
    }
  }

  async function submitNewProject() {
    var name = projectName.value.trim();
    if (!name) {
      setFormError(projectCreateError, "Escribe un nombre para el proyecto.");
      return;
    }
    var button = projectCreateForm.querySelector('[type="submit"]');
    button.disabled = true;
    setFormError(projectCreateError, "");
    try {
      var res = await api("/api/v1/projects/create", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ name: name })
      });
      if (res.status === 404) return;
      if (!res.ok) {
        setFormError(projectCreateError, await apiError(res, "No se pudo crear el proyecto."));
        return;
      }
      var body = await res.json();
      acceptProject(body.project);
      projectName.value = "";
      hideProjectForms();
    } catch (err) {
      if (String(err.message) !== "unauthorized") setFormError(projectCreateError, "No se pudo crear el proyecto.");
    } finally {
      button.disabled = false;
    }
  }

  async function loadProjectBrowse(path) {
    try {
      var res = await api("/api/v1/fs/browse?path=" + encodeURIComponent(path || ""));
      if (res.status === 404) {
        projectBrowser.hidden = true;
        projectBrowseToggle.setAttribute("aria-expanded", "false");
        return;
      }
      if (!res.ok) {
        setFormError(projectExistingError, await apiError(res, "No se pudo explorar esa carpeta."));
        return;
      }
      var body = await res.json();
      browseState = { currentPath: body.currentPath || "", parentPath: body.parentPath };
      projectBrowserPath.textContent = browseState.currentPath || "Unidades disponibles";
      projectBrowserUp.disabled = !browseState.currentPath;
      clear(projectBrowserList);
      (Array.isArray(body.directories) ? body.directories : []).forEach(function (entry) {
        var button = el("button", "project-folder", entry.name + (entry.projectType ? " · " + entry.projectType : ""));
        button.type = "button";
        button.addEventListener("click", function () {
          projectPath.value = entry.path;
          void loadProjectBrowse(entry.path);
        });
        projectBrowserList.appendChild(button);
      });
      setFormError(projectExistingError, "");
      projectBrowser.hidden = false;
      projectBrowseToggle.setAttribute("aria-expanded", "true");
    } catch (err) {
      if (String(err.message) !== "unauthorized") setFormError(projectExistingError, "No se pudo explorar esa carpeta.");
    }
  }

  projectExistingToggle.addEventListener("click", function () { toggleProjectForm("existing"); });
  projectCreateToggle.addEventListener("click", function () { toggleProjectForm("create"); });
  projectExistingForm.addEventListener("submit", function (event) {
    event.preventDefault();
    void submitExistingProject();
  });
  projectCreateForm.addEventListener("submit", function (event) {
    event.preventDefault();
    void submitNewProject();
  });
  projectBrowseToggle.addEventListener("click", function () {
    if (!projectBrowser.hidden) {
      projectBrowser.hidden = true;
      projectBrowseToggle.setAttribute("aria-expanded", "false");
      return;
    }
    void loadProjectBrowse(projectPath.value.trim());
  });
  projectBrowserUp.addEventListener("click", function () {
    if (browseState.currentPath) void loadProjectBrowse(browseState.parentPath || "");
  });
  document.getElementById("project-browser-use").addEventListener("click", function () {
    if (!browseState.currentPath) return;
    projectPath.value = browseState.currentPath;
    projectBrowser.hidden = true;
    projectBrowseToggle.setAttribute("aria-expanded", "false");
  });

  // --- rendering: projects ------------------------------------------------

  function agentFor(projectId) {
    var chosen = projectAgents.get(projectId);
    for (var i = 0; i < availableAgents.length; i += 1) {
      if (availableAgents[i].id === chosen) return chosen;
    }
    return availableAgents.length > 0 ? availableAgents[0].id : "claude";
  }

  function renderProjects() {
    clear(projectsEl);
    projectsEmpty.hidden = projects.length > 0;
    updatePresence();
    projects.forEach(function (project) {
      var chip = el("article", "project" + (project.id === selectedProjectId ? " selected" : ""));
      var top = el("div", "project-top");
      var symbol = el("span", "project-symbol", "");
      symbol.appendChild(createIcon("folder"));
      var info = el("div", "project-info");
      var name = el("h3", "project-name", project.name || project.id);
      if (project.isActive === true) name.appendChild(el("span", "project-active", "Activo"));
      info.appendChild(name);
      info.appendChild(el("p", "project-path", project.path || project.id));
      var select = el("button", "project-select", project.id === selectedProjectId ? "En chat" : "Usar en chat");
      select.type = "button";
      select.setAttribute("aria-pressed", String(project.id === selectedProjectId));
      select.setAttribute("aria-label", (project.id === selectedProjectId ? "Quitar del chat: " : "Usar en el chat: ") + (project.name || project.id));
      select.addEventListener("click", function () {
        selectedProjectId = selectedProjectId === project.id ? null : project.id;
        renderProjects();
        renderSelection();
      });
      top.appendChild(symbol);
      top.appendChild(info);
      top.appendChild(select);
      chip.appendChild(top);

      var cached = resumeCache.get(project.id);
      if (cached && cached.summary) {
        var resume = el("p", "project-resume" + (cached.available ? "" : " muted"), cached.summary);
        chip.appendChild(resume);
      }

      var actions = el("div", "project-actions");
      var agent = el("select", "agent-select");
      agent.setAttribute("aria-label", "Agente para " + (project.name || project.id));
      availableAgents.forEach(function (entry) {
        var option = el("option", "", entry.label || entry.id);
        option.value = entry.id;
        agent.appendChild(option);
      });
      agent.value = agentFor(project.id);
      agent.addEventListener("change", function () {
        projectAgents.set(project.id, agent.value);
      });
      var continueButton = el("button", "text-button", "Continuar");
      continueButton.type = "button";
      continueButton.setAttribute("aria-label", "Continuar " + (project.name || project.id));
      continueButton.addEventListener("click", function () {
        void continueProject(project, agent.value, continueButton);
      });
      var terminal = el("button", "secondary-button", "Terminal");
      terminal.type = "button";
      terminal.title = "Abrir una terminal en este proyecto";
      terminal.setAttribute("aria-label", "Abrir terminal en " + (project.name || project.id));
      terminal.addEventListener("click", function () { void openProjectTerminal(project, agent.value); });
      actions.appendChild(agent);
      actions.appendChild(continueButton);
      actions.appendChild(terminal);
      chip.appendChild(actions);
      projectsEl.appendChild(chip);
      void loadResume(project);
    });
  }

  async function loadAgents() {
    if (agentsLoaded) return;
    agentsLoaded = true;
    try {
      var res = await api("/api/v1/agents");
      if (!res.ok) return;
      var body = await res.json();
      var list = (Array.isArray(body.agents) ? body.agents : [])
        .filter(function (entry) { return entry && typeof entry.id === "string" && entry.available !== false; })
        .map(function (entry) { return { id: entry.id, label: entry.label || entry.id }; });
      if (list.length > 0) {
        availableAgents = list;
        renderProjects();
      }
    } catch {
      /* the static fallback list keeps the picker usable */
    }
  }

  function renderSelection() {
    var project = selectedProject();
    if (!project) {
      selectionEl.hidden = true;
      return;
    }
    selectionName.textContent = project.name || project.id;
    selectionEl.hidden = false;
  }

  async function loadResume(project) {
    if (resumeCache.has(project.id)) return;
    resumeCache.set(project.id, { loading: true, summary: "", available: false });
    try {
      var res = await api("/api/v1/projects/" + encodeURIComponent(project.id) + "/resume");
      var brief = res.ok ? await res.json() : null;
      resumeCache.set(project.id, {
        summary: resumeSummary(brief),
        available: brief !== null && brief.available === true
      });
    } catch {
      resumeCache.set(project.id, { summary: "El resumen no está disponible ahora.", available: false });
    }
    renderProjects();
  }

  function recentConversation() {
    var items = [];
    sortedTurns().slice(-8).forEach(function (turn) {
      if (turn.text) items.push({ role: "user", text: turn.text });
      if (turn.answer) items.push({ role: "assistant", text: turn.answer });
    });
    return items.slice(-10);
  }

  async function continueProject(project, agentId, button) {
    button.disabled = true;
    button.textContent = "Abriendo…";
    try {
      var res = await api("/api/v1/projects/" + encodeURIComponent(project.id) + "/resume");
      var brief = res.ok ? await res.json() : null;
      var handoff = await api("/api/v1/projects/" + encodeURIComponent(project.id) + "/handoff", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          agentId: agentId || agentIdFor(project.id),
          request: "Continúa el trabajo de este proyecto.",
          target: "pc",
          conversation: recentConversation()
        })
      });
      if (brief && brief.available === true) {
        resumeCache.set(project.id, { summary: resumeSummary(brief), available: true });
      }
      if (handoff.status === 200) {
        showNotice("Terminal abierta en " + (project.name || project.id) + ".");
      } else {
        var result = await handoff.json().catch(function () { return {}; });
        showNotice(result.message || "No se pudo continuar el proyecto.", "error");
      }
      renderProjects();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo continuar el proyecto.", "error");
    } finally {
      button.disabled = false;
      button.textContent = "Continuar";
    }
  }

  async function openProjectTerminal(project, agentId) {
    try {
      var res = await api("/api/v1/desk/actions/open-terminal", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ projectId: project.id, agentId: agentId || undefined })
      });
      if (res.status !== 200) {
        showNotice("No se pudo abrir la terminal.", "error");
        return;
      }
      var body = await res.json();
      showNotice("Terminal abierta en " + ((body.project && body.project.name) || project.name) + ".");
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo abrir la terminal.", "error");
    }
  }

  // --- rendering: notifications ------------------------------------------

  var clearNotificationsButton = document.getElementById("clear-notifications");

  function renderNotifications() {
    clear(notificationsEl);
    var list = sortNotifications(Array.from(notifications.values()));
    notificationsEmpty.hidden = list.length > 0;
    if (clearNotificationsButton) clearNotificationsButton.disabled = list.length === 0;
    updatePresence();
    list.forEach(function (item) {
      var card = el("article", "notification");
      var head = el("div", "notification-head");
      head.appendChild(el("span", "notification-app", item.appLabel || item.app || "Notificación"));
      head.appendChild(el("span", "notification-sender", item.sender || item.conversation || ""));
      card.appendChild(head);
      var meta = el("div", "notification-meta");
      meta.appendChild(el("span", "", timeLabel(item.receivedAt)));
      meta.appendChild(el("span", "", "Importante"));
      card.appendChild(meta);
      card.appendChild(el("p", "", item.text || ""));
      if (item.suggestedReply) {
        card.appendChild(el("p", "suggested-reply", item.suggestedReply));
      }

      var actions = el("div", "notification-actions");
      var reply = el("button", "text-button", "Responder");
      reply.type = "button";
      reply.addEventListener("click", function () {
        void replyNotification(item, reply);
      });
      var open = el("button", "text-button", "Abrir en el teléfono");
      open.type = "button";
      open.addEventListener("click", function () {
        void openNotification(item, open);
      });
      var ask = el("button", "text-button", "Pedir al agente");
      ask.type = "button";
      ask.addEventListener("click", function () {
        var prefix = "Sobre la notificación de " + (item.appLabel || item.app || "la app") +
          (item.sender ? " de " + item.sender : "") + ":\n" + (item.text || "") + "\n\n";
        stopTerminalFollow();
        inputEl.value = (inputEl.value.trim() ? inputEl.value.replace(/\s+$/, "") + "\n\n" : "") + prefix;
        openChat("");
      });
      var remove = el("button", "text-button destructive-chip notification-delete");
      remove.type = "button";
      remove.title = "Borrar aviso";
      remove.setAttribute("aria-label", "Borrar aviso de " + (item.appLabel || item.app || "la aplicación"));
      remove.appendChild(createIcon("trash"));
      remove.appendChild(document.createTextNode("Borrar"));
      remove.addEventListener("click", function () { void deleteNotification(item, remove); });
      actions.appendChild(reply);
      actions.appendChild(open);
      actions.appendChild(ask);
      actions.appendChild(remove);
      card.appendChild(actions);
      notificationsEl.appendChild(card);
    });
  }

  async function deleteNotification(item, button) {
    button.disabled = true;
    try {
      var res = await api("/api/v1/inbox/" + encodeURIComponent(item.id), { method: "DELETE" });
      if (res.status === 404) return;
      if (!res.ok) {
        showNotice("No se pudo borrar el aviso.", "error");
        return;
      }
      notifications.delete(item.id);
      renderNotifications();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo borrar el aviso.", "error");
    } finally {
      button.disabled = false;
    }
  }

  noticesClear.addEventListener("click", function () {
    noticesClearConfirm.hidden = false;
    noticesClear.hidden = true;
    noticesClearConfirmButton.focus();
  });
  document.getElementById("notifications-clear-cancel").addEventListener("click", function () {
    noticesClearConfirm.hidden = true;
    noticesClear.hidden = notifications.size === 0 || !noticesClearConfirm.hidden;
    noticesClear.focus();
  });
  async function clearAllNotifications() {
    try {
      var res = await api("/api/v1/inbox", { method: "DELETE" });
      if (res.status === 404) return;
      if (!res.ok) {
        showNotice("No se pudieron borrar los avisos.", "error");
        return;
      }
      notifications.clear();
      noticesClearConfirm.hidden = true;
      renderNotifications();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudieron borrar los avisos.", "error");
    }
  }

  noticesClearConfirmButton.addEventListener("click", async function () {
    noticesClearConfirmButton.disabled = true;
    try {
      await clearAllNotifications();
    } finally {
      noticesClearConfirmButton.disabled = false;
    }
  });

  // Header trash (next to minimize): one tap clears every accumulated
  // notification without opening the Avisos tab or its confirm step.
  if (clearNotificationsButton) {
    clearNotificationsButton.addEventListener("click", function () {
      void clearAllNotifications();
    });
  }

  // --- updates (S6/S8/S9) --------------------------------------------------

  function setUpdatesError(message) {
    updatesError.textContent = message || "";
    updatesError.hidden = !message;
  }

  function setUpdatesBadge(count, options) {
    var next = Number.isFinite(count) ? Math.max(0, Math.floor(count)) : 0;
    var reload = options && options.reload === true;
    updatesBadgeCount = next;
    updatesTab.hidden = next === 0;
    if (next === 0) {
      updates.items = [];
      updatesLoaded = false;
      updatesSelection.clear();
      setUpdatesError("");
    }
    if (activeTab === "updates" && next === 0) selectTab("chat");
    updatePresence();
    renderUpdates();
    if (next > 0 && (reload || !updatesLoaded)) void loadUpdates();
  }

  function applyUpdatesFeed(feed) {
    updates = {
      items: Array.isArray(feed.items) ? feed.items : [],
      tracked: Number.isFinite(feed.tracked) ? feed.tracked : 0,
      refreshedAt: typeof feed.refreshedAt === "string" ? feed.refreshedAt : null,
      refreshing: feed.refreshing === true,
      error: feed.error && typeof feed.error === "object" ? feed.error : null
    };
    updatesLoaded = true;
    var present = new Set(updates.items.map(function (item) { return item && item.id; }));
    Array.from(updatesSelection).forEach(function (id) {
      if (!present.has(id)) updatesSelection.delete(id);
    });
    setUpdatesBadge(updatesCount(updates), { reload: false });
    setUpdatesError(updates.error
      ? "No se pudieron buscar actualizaciones. Revisa que idu-pi funcione en tu PC."
      : "");
    renderUpdates();
  }

  async function loadUpdates() {
    if (!token) return;
    if (updatesLoadInFlight) {
      updatesReloadQueued = true;
      return;
    }
    updatesLoadInFlight = true;
    try {
      var res = await api("/api/v1/updates");
      if (res.status === 404) return;
      if (!res.ok) {
        setUpdatesError("No se pudieron leer las actualizaciones.");
        return;
      }
      applyUpdatesFeed(await res.json());
    } catch (err) {
      if (String(err.message) !== "unauthorized") setUpdatesError("No se pudieron leer las actualizaciones.");
    } finally {
      updatesLoadInFlight = false;
      if (updatesReloadQueued) {
        updatesReloadQueued = false;
        void loadUpdates();
      }
    }
  }

  async function loadUpdatesSettings() {
    if (!token || updatesSettingsLoaded) return;
    try {
      var res = await api("/api/v1/updates/settings");
      if (!res.ok) return;
      var data = await res.json();
      updatesAuto.checked = data.autoUpdate === true;
      updatesSettingsLoaded = true;
    } catch (err) {
      if (String(err.message) !== "unauthorized") updatesSettingsLoaded = false;
    }
  }

  function updateStatusLabel(status) {
    switch (status) {
      case "previewing": return "Comprobando";
      case "queued": return "En cola";
      case "applying": return "Instalando";
      case "applied": return "Actualizado";
      case "failed": return "Falló";
      case "manual": return "Manual";
      case "skipped": return "Omitida";
      case "awaiting_confirmation": return "Espera confirmación";
      default: return status || "";
    }
  }

  function updateVerdictLabel(verdict) {
    switch (verdict) {
      case "compatible": return "Compatible";
      case "review": return "Revisar";
      case "unchecked": return "Sin comprobar";
      default: return verdict || "Sin comprobar";
    }
  }

  function fillUpdateReleases(node, id) {
    if (!updatesNotes.has(id)) {
      node.appendChild(el("p", "update-release-empty", "Cargando novedades…"));
      return;
    }
    var releases = updatesNotes.get(id);
    if (!Array.isArray(releases) || releases.length === 0) {
      node.appendChild(el("p", "update-release-empty", "Sin novedades publicadas."));
      return;
    }
    releases.forEach(function (release) {
      var block = el("section", "update-release");
      block.appendChild(el("h4", "", "v" + (release.version || "")));
      block.appendChild(el("p", "update-release-body", release.body || ""));
      node.appendChild(block);
    });
  }

  function renderUpdates() {
    clear(updatesList);
    // S8: the inbox lists what needs attention; an updated item loses
    // updateAvailable and leaves the list on the next feed read.
    var items = (Array.isArray(updates.items) ? updates.items : []).filter(function (item) {
      return item && item.id && (item.updateAvailable === true || item.status === "broken");
    });
    var pending = updatesCount(updates);
    updatesEmpty.hidden = items.length > 0;
    updatesCountEl.textContent = pending > 0 ? countText(pending, "pendiente", "pendientes") : "Al día";
    updatesStatus.hidden = !updates.refreshing && !updates.refreshedAt;
    updatesStatus.textContent = updates.refreshing
      ? "Buscando actualizaciones…"
      : "Revisado " + relativeTimeLabel(updates.refreshedAt);
    renderUpdatesBulk();
    items.forEach(function (item) {
      if (!item || !item.id) return;
      var card = el("article", "update-card");
      card.dataset.state = item.status || "";
      var top = el("div", "update-top");
      var select = document.createElement("input");
      select.type = "checkbox";
      select.className = "update-select";
      select.checked = updatesSelection.has(item.id);
      select.setAttribute("aria-label", "Seleccionar " + (item.name || item.id));
      select.addEventListener("change", function () {
        if (select.checked) updatesSelection.add(item.id);
        else updatesSelection.delete(item.id);
        renderUpdatesBulk();
      });
      top.appendChild(select);

      var info = el("div", "update-info");
      var nameRow = el("p", "update-name");
      nameRow.appendChild(el("strong", "", item.name || item.id));
      if (item.kind) nameRow.appendChild(el("span", "update-kind", item.kind));
      info.appendChild(nameRow);
      info.appendChild(el("p", "update-version",
        String(item.installed || "?") + " → " + String(item.latest || item.installed || "?")));
      var usedBy = Array.isArray(item.usedBy) ? item.usedBy.filter(Boolean) : [];
      if (usedBy.length > 0) info.appendChild(el("p", "update-usedby", "Lo usa: " + usedBy.join(", ")));
      top.appendChild(info);
      if (item.status === "broken") top.appendChild(el("span", "update-broken", "Roto"));
      card.appendChild(top);

      var notes = Array.isArray(item.notes)
        ? item.notes.filter(function (note) { return typeof note === "string" && note.trim().length > 0; })
        : [];
      if (notes.length > 0 && item.status === "broken") {
        card.appendChild(el("p", "update-note", notes.join(" ")));
      }

      var actions = el("div", "update-actions");
      var notesButton = el("button", "text-button", "Ver novedades");
      notesButton.type = "button";
      notesButton.addEventListener("click", function () { void toggleUpdateNotes(item); });
      actions.appendChild(notesButton);
      var summaryButton = el("button", "text-button", "Resumir");
      summaryButton.type = "button";
      summaryButton.addEventListener("click", function () { void requestUpdateSummary(item); });
      actions.appendChild(summaryButton);
      if (item.update) {
        var applyButton = el("button", "text-button approve", "Aplicar");
        applyButton.type = "button";
        applyButton.addEventListener("click", function () { void applyUpdates([item.id], applyButton); });
        actions.appendChild(applyButton);
      } else {
        card.appendChild(el("p", "update-manual",
          "Actualización manual" + (notes.length > 0 ? ": " + notes.join(" ") : ".")));
      }
      card.appendChild(actions);

      var releases = el("div", "update-releases");
      var expanded = updatesExpanded.has(item.id);
      releases.hidden = !expanded;
      if (expanded) fillUpdateReleases(releases, item.id);
      card.appendChild(releases);

      var summary = updatesSummaries.get(item.id);
      if (summary && summary.status !== "none") {
        var text = summary.status === "ready"
          ? summary.text
          : summary.status === "pending"
            ? "Preparando el resumen…"
            : "No se pudo resumir: " + (summary.error || "error");
        card.appendChild(el("p", "update-summary", text));
      }
      updatesList.appendChild(card);
    });
  }

  function renderUpdatesBulk() {
    var count = updatesSelection.size;
    updatesBulk.hidden = count === 0;
    updatesApplySelected.disabled = count === 0;
    updatesApplySelected.textContent = count > 0 ? "Aplicar seleccionadas (" + count + ")" : "Aplicar seleccionadas";
  }

  async function toggleUpdateNotes(item) {
    if (updatesExpanded.has(item.id)) {
      updatesExpanded.delete(item.id);
      renderUpdates();
      return;
    }
    updatesExpanded.add(item.id);
    renderUpdates();
    if (updatesNotes.has(item.id)) return;
    try {
      var res = await api("/api/v1/updates/" + encodeURIComponent(item.id) + "/notes");
      if (!res.ok) {
        showNotice("No se pudieron leer las novedades.", "error");
        updatesExpanded.delete(item.id);
        renderUpdates();
        return;
      }
      var data = await res.json();
      updatesNotes.set(item.id, Array.isArray(data.releases) ? data.releases : []);
      if (updatesExpanded.has(item.id)) renderUpdates();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudieron leer las novedades.", "error");
      updatesExpanded.delete(item.id);
      renderUpdates();
    }
  }

  async function requestUpdateSummary(item) {
    if (!token) return;
    updatesSummaries.set(item.id, { status: "pending", text: "", error: null });
    renderUpdates();
    try {
      var res = await api("/api/v1/updates/" + encodeURIComponent(item.id) + "/summary", { method: "POST" });
      if (!res.ok) {
        updatesSummaries.set(item.id, { status: "failed", text: "", error: "no disponible" });
        renderUpdates();
        return;
      }
      pollUpdateSummary(item.id);
    } catch (err) {
      if (String(err.message) !== "unauthorized") {
        updatesSummaries.set(item.id, { status: "failed", text: "", error: "no disponible" });
        renderUpdates();
      }
    }
  }

  function pollUpdateSummary(id) {
    if (updatesSummaryTimers.has(id)) clearTimeout(updatesSummaryTimers.get(id));
    updatesSummaryTimers.set(id, setTimeout(async function () {
      updatesSummaryTimers.delete(id);
      try {
        var res = await api("/api/v1/updates/" + encodeURIComponent(id) + "/summary");
        if (!res.ok) {
          updatesSummaries.set(id, { status: "failed", text: "", error: "no disponible" });
          renderUpdates();
          return;
        }
        var data = await res.json();
        var status = data.status === "ready" || data.status === "failed" ? data.status : "pending";
        updatesSummaries.set(id, {
          status: status,
          text: typeof data.text === "string" ? data.text : "",
          error: data.error || null
        });
        renderUpdates();
        if (status === "pending") pollUpdateSummary(id);
      } catch (err) {
        if (String(err.message) === "unauthorized") return;
        updatesSummaries.set(id, { status: "failed", text: "", error: "no disponible" });
        renderUpdates();
      }
    }, UPDATE_POLL_MS));
  }

  async function applyUpdates(ids, button) {
    if (!token || !Array.isArray(ids) || ids.length === 0) return;
    if (button) button.disabled = true;
    setUpdatesError("");
    try {
      var res = await api("/api/v1/updates/apply", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ids: ids })
      });
      if (res.status === 202) {
        var data = await res.json();
        updatesSelection.clear();
        renderUpdatesBulk();
        startUpdatesJob(data.jobId);
        return;
      }
      var code = await readCode(res);
      if (res.status === 409 || code === "UPDATES_ALREADY_ACTIVE") {
        setUpdatesError("Ya hay una actualización en curso. Espera a que termine.");
      } else if (res.status === 429 || code === "UPDATES_TOO_MANY_JOBS") {
        setUpdatesError("Hay demasiados trabajos de actualización abiertos. Espera unos minutos.");
      } else if (res.status === 404) {
        setUpdatesError("Ese elemento ya no está en la lista.");
        void loadUpdates();
      } else {
        setUpdatesError("No se pudo iniciar la actualización.");
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") setUpdatesError("No se pudo iniciar la actualización.");
    } finally {
      if (button) button.disabled = false;
    }
  }

  function renderUpdatesJob() {
    clear(updatesJobItems);
    var job = updatesJob;
    if (!job || !Array.isArray(job.items)) {
      updatesJobEl.hidden = true;
      return;
    }
    updatesJobEl.hidden = false;
    updatesJobTitle.textContent = job.status === "done" ? "Última actualización" : "Actualización en curso";
    updatesJobStatus.textContent = job.status === "done"
      ? "Terminada"
      : job.status === "awaiting_confirmation"
        ? "Espera tu confirmación"
        : "En curso";
    job.items.forEach(function (item) {
      var row = el("article", "update-job-item");
      row.dataset.state = item.status || "";
      var head = el("div", "update-job-head");
      head.appendChild(el("strong", "", item.name || item.id));
      head.appendChild(el("span", "update-job-status", updateStatusLabel(item.status)));
      row.appendChild(head);
      row.appendChild(el("p", "update-job-meta",
        String(item.from || "?") + " → " + String(item.to || "?") + " · " + updateVerdictLabel(item.verdict)));
      if (item.note || item.code) row.appendChild(el("p", "update-job-note", item.note || item.code));
      if (item.outputTail) {
        var tail = el("pre", "update-job-output", String(item.outputTail).slice(-800));
        row.appendChild(tail);
      }
      if (item.status === "awaiting_confirmation") {
        var confirm = el("button", "text-button approve", "Confirmar");
        confirm.type = "button";
        confirm.addEventListener("click", function () { void confirmUpdates([item.id]); });
        row.appendChild(confirm);
      }
      updatesJobItems.appendChild(row);
    });
  }

  function pollUpdatesJob(jobId) {
    if (updatesJobTimer) clearTimeout(updatesJobTimer);
    updatesJobTimer = setTimeout(async function () {
      updatesJobTimer = null;
      if (!updatesJob || updatesJob.id !== jobId) return;
      try {
        var res = await api("/api/v1/updates/jobs/" + encodeURIComponent(jobId));
        if (res.status === 404) {
          updatesJob = null;
          renderUpdatesJob();
          setUpdatesError("El trabajo de actualización ya no está disponible.");
          return;
        }
        if (!res.ok) {
          pollUpdatesJob(jobId);
          return;
        }
        updatesJob = await res.json();
        renderUpdatesJob();
        if (updatesJob.status === "done") {
          await loadUpdates();
          return;
        }
        // "running" is the only state that changes on its own; an owner
        // confirmation restarts the poll from confirmUpdates().
        if (updatesJob.status === "running") pollUpdatesJob(jobId);
      } catch (err) {
        if (String(err.message) === "unauthorized") return;
        pollUpdatesJob(jobId);
      }
    }, UPDATE_POLL_MS);
  }

  function startUpdatesJob(jobId) {
    if (!jobId) return;
    updatesJob = { id: jobId, status: "running", items: [] };
    renderUpdatesJob();
    pollUpdatesJob(jobId);
  }

  async function confirmUpdates(ids) {
    if (!token || !updatesJob || !updatesJob.id) return;
    try {
      var res = await api("/api/v1/updates/jobs/" + encodeURIComponent(updatesJob.id) + "/confirm", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ ids: ids })
      });
      if (!res.ok) {
        setUpdatesError("No se pudo confirmar la actualización.");
        return;
      }
      updatesJob = await res.json();
      renderUpdatesJob();
      if (updatesJob.status !== "done") pollUpdatesJob(updatesJob.id);
      else await loadUpdates();
    } catch (err) {
      if (String(err.message) !== "unauthorized") setUpdatesError("No se pudo confirmar la actualización.");
    }
  }

  async function refreshUpdates() {
    if (!token) return;
    updatesRefresh.disabled = true;
    updates.refreshing = true;
    renderUpdates();
    try {
      var res = await api("/api/v1/updates/refresh", { method: "POST" });
      if (!res.ok) {
        setUpdatesError("No se pudieron buscar actualizaciones.");
        return;
      }
      applyUpdatesFeed(await res.json());
    } catch (err) {
      if (String(err.message) !== "unauthorized") setUpdatesError("No se pudieron buscar actualizaciones.");
    } finally {
      updatesRefresh.disabled = false;
      updates.refreshing = false;
      renderUpdates();
    }
  }

  updatesRefresh.addEventListener("click", function () { void refreshUpdates(); });
  updatesApplySelected.addEventListener("click", function () {
    void applyUpdates(Array.from(updatesSelection), updatesApplySelected);
  });
  updatesAuto.addEventListener("change", async function () {
    var desired = updatesAuto.checked;
    updatesAuto.disabled = true;
    try {
      var res = await api("/api/v1/updates/settings", {
        method: "PUT",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ autoUpdate: desired })
      });
      if (!res.ok) {
        updatesAuto.checked = !desired;
        setUpdatesError("No se pudo guardar la preferencia.");
      } else {
        updatesSettingsLoaded = true;
      }
    } catch (err) {
      updatesAuto.checked = !desired;
      if (String(err.message) !== "unauthorized") setUpdatesError("No se pudo guardar la preferencia.");
    } finally {
      updatesAuto.disabled = false;
    }
  });

  async function replyNotification(item, button) {
    button.disabled = true;
    try {
      var res = await api("/api/v1/desk/notifications/" + encodeURIComponent(item.id) + "/reply", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}"
      });
      if (res.status === 201) {
        showNotice("Respuesta enviada al teléfono; la app la envía al aprobarla si hace falta.");
      } else {
        var code = await readCode(res);
        showNotice(
          code === "NO_REPLY"
            ? "Esta notificación no tiene respuesta sugerida."
            : "No se pudo responder.",
          "error"
        );
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo responder.", "error");
    }
    button.disabled = false;
  }

  async function openNotification(item, button) {
    button.disabled = true;
    try {
      var res = await api("/api/v1/desk/notifications/" + encodeURIComponent(item.id) + "/open", {
        method: "POST"
      });
      if (res.status === 201) showNotice("Se lo pedí al teléfono.");
      else showNotice("No se pudo abrir en el teléfono.", "error");
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo abrir en el teléfono.", "error");
    }
    button.disabled = false;
  }

  // --- rendering: trust ---------------------------------------------------

  function renderComputer() {
    computerEl.dataset.active = computer.active === true ? "true" : "false";
    computerLabel.textContent = computer.active === true
      ? "IDUPI está controlando la PC"
      : "Control del PC: inactivo";
    computerEl.hidden = computer.active !== true;
    computerStatus.textContent = computer.active === true ? "Activo" : "sin uso";
    computerStopSettings.disabled = computer.active !== true;
    computerKeep.checked = computer.keepScreenshots === true;
    updatePresence();
  }

  function renderTrust() {
    trustToggle.checked = trust.enabled === true;
    trustForever.checked = trust.enabled === true && trust.forever === true;
    trustForever.disabled = trust.enabled !== true;
    computerTrust.hidden = trust.enabled !== true;
    trustLabel();
  }

  // --- rendering: turns ---------------------------------------------------

  function turnConversationId(turn) {
    return turn && typeof turn.conversationId === "string" && turn.conversationId.trim().length > 0
      ? turn.conversationId.trim()
      : "desk";
  }

  function currentConversationTitle() {
    var found = conversations.find(function (entry) { return entry && entry.id === currentConversationId; });
    if (found && found.title) return found.title;
    var own = Array.from(turns.values())
      .filter(function (turn) { return turnConversationId(turn) === currentConversationId; })
      .sort(function (a, b) { return String(a.createdAt || "").localeCompare(String(b.createdAt || "")); })[0];
    return own && own.text ? String(own.text).replace(/\s+/g, " ").trim().slice(0, 70) : "Nueva sesión";
  }

  // `/sesiones`: an in-chat picker (OpenCode /resume style). It is appended
  // to the feed, so the next renderTurns clears it; picking a row switches.
  function showSessionPicker() {
    var existing = messagesEl.querySelector(".session-picker");
    if (existing) {
      existing.remove();
      return;
    }
    var picker = el("div", "session-picker glass");
    picker.appendChild(el("strong", "session-picker-title", "Sesiones"));
    var entries = conversations.slice();
    if (!entries.some(function (entry) { return entry && entry.id === currentConversationId; })) {
      entries.unshift({ id: currentConversationId, title: currentConversationTitle(), updatedAt: new Date().toISOString() });
    }
    if (entries.length === 0) {
      picker.appendChild(el("p", "session-menu-empty", "Sin sesiones todavía."));
    }
    entries.forEach(function (entry) {
      if (!entry || !entry.id) return;
      var item = el("button", "session-menu-item");
      item.type = "button";
      item.setAttribute("aria-current", String(entry.id === currentConversationId));
      item.title = entry.title || entry.id;
      item.appendChild(el("span", "session-menu-title", entry.title || entry.id));
      item.appendChild(el("span", "session-menu-time", relativeTimeLabel(entry.updatedAt || entry.createdAt)));
      item.addEventListener("click", function () { switchConversation(entry.id); });
      picker.appendChild(item);
    });
    messagesEl.appendChild(picker);
    picker.scrollIntoView({ block: "nearest" });
  }

  function switchConversation(id) {
    if (typeof id !== "string" || !/^[A-Za-z0-9-]{1,64}$/.test(id.trim())) return;
    currentConversationId = id.trim();
    try { window.localStorage.setItem(CONVERSATION_KEY, currentConversationId); } catch { /* private mode */ }
    renderTurns({ forceLatest: true });
  }

  function startNewConversation() {
    var stamp = Date.now().toString(36);
    var suffix = Math.random().toString(36).slice(2, 6);
    switchConversation("s-" + stamp + "-" + suffix);
  }

  // Slash commands (OpenCode style): typing "/" opens a filtered menu,
  // arrows move, Tab completes, Enter runs. Handled locally, never sent.
  var SLASH_COMMANDS = [
    { name: "nueva", aliases: ["nuevo", "new"], description: "Sesión nueva y limpia" },
    { name: "sesiones", aliases: ["reanudar", "resume", "sessions"], description: "Ver y cambiar de sesión" },
    { name: "ayuda", aliases: ["help", "comandos"], description: "Mostrar los comandos disponibles" },
  ];
  var slashMatches = [];
  var slashIndex = 0;
  var slashOpen = false;

  function matchSlashCommand(text) {
    var word = String(text || "").trim().toLowerCase();
    if (!word.startsWith("/")) return null;
    var name = word.slice(1);
    for (var i = 0; i < SLASH_COMMANDS.length; i += 1) {
      var cmd = SLASH_COMMANDS[i];
      if (cmd.name === name || cmd.aliases.indexOf(name) !== -1) return cmd.name;
    }
    return null;
  }

  function runSlashCommand(canonical) {
    hideSlashMenu();
    inputEl.value = "";
    autosize();
    saveDraft();
    if (canonical === "nueva") {
      startNewConversation();
      showNotice("Sesión nueva y limpia.");
    } else if (canonical === "sesiones") {
      showSessionPicker();
    } else if (canonical === "ayuda") {
      showNotice("Comandos: /nueva (sesión limpia) · /sesiones (ver y cambiar de sesión).");
    }
  }

  function hideSlashMenu() {
    if (slashMenu) slashMenu.hidden = true;
    slashOpen = false;
    slashMatches = [];
    slashIndex = 0;
  }

  function renderSlashMenu() {
    if (!slashMenu) return;
    clear(slashMenu);
    slashMatches.forEach(function (cmd, index) {
      var item = el("button", "slash-item" + (index === slashIndex ? " selected" : ""));
      item.type = "button";
      item.setAttribute("role", "option");
      item.setAttribute("aria-selected", String(index === slashIndex));
      item.appendChild(el("strong", "slash-item-name", "/" + cmd.name));
      item.appendChild(el("span", "slash-item-desc", cmd.description));
      item.addEventListener("mousedown", function (event) {
        event.preventDefault();
        runSlashCommand(cmd.name);
      });
      slashMenu.appendChild(item);
    });
    slashMenu.hidden = false;
    slashOpen = true;
  }

  function updateSlashMenu() {
    if (!slashMenu) return;
    var text = inputEl.value;
    if (followedTerminalId || !text.startsWith("/") || text.indexOf(" ") !== -1 || text.indexOf("\n") !== -1) {
      hideSlashMenu();
      return;
    }
    var prefix = text.slice(1).toLowerCase();
    slashMatches = SLASH_COMMANDS.filter(function (cmd) {
      return cmd.name.indexOf(prefix) === 0
        || cmd.aliases.some(function (alias) { return alias.indexOf(prefix) === 0; });
    });
    if (slashMatches.length === 0) {
      hideSlashMenu();
      return;
    }
    if (slashIndex >= slashMatches.length) slashIndex = 0;
    renderSlashMenu();
  }

  function sortedTurns() {
    return Array.from(turns.values())
      .filter(function (turn) { return turnConversationId(turn) === currentConversationId; })
      .sort(function (a, b) {
        return String(a.createdAt || "").localeCompare(String(b.createdAt || ""));
      });
  }

  function bubbleText(turn) {
    if (turn.status === "running" || turn.status === "queued") {
      var live = streamText.get(turn.id) || "";
      if (live.length > 0) return live;
      return turn.status === "queued" ? "En cola…" : "Pensando…";
    }
    if (turn.status === "failed") return turn.error || "No se pudo completar.";
    if (turn.status === "cancelled") return turn.answer || "Cancelado.";
    return turn.answer || "(sin respuesta)";
  }

  function stateLabel(turn) {
    if (turn.status === "queued") return "En cola";
    if (turn.status === "running") return "Trabajando";
    if (turn.status === "failed") return "Error";
    if (turn.status === "cancelled") return "Cancelado";
    return "Listo";
  }

  function stateCode(turn) {
    if (turn.status === "running" || turn.status === "queued") return "working";
    if (turn.status === "failed") return "error";
    return "ok";
  }

  // --- speech (TTS parity with the phone) ---------------------------------

  function updateSpeechButtons() {
    Array.from(messagesEl.querySelectorAll("[data-speak-id]")).forEach(function (button) {
      var active = speech.id !== null && button.dataset.speakId === speech.id;
      button.replaceChildren(createIcon(active ? "stop" : "speaker"));
      button.setAttribute("aria-label", active ? "Detener lectura" : "Escuchar respuesta");
      button.title = active ? "Detener lectura" : "Escuchar respuesta";
    });
  }

  function stopSpeech() {
    if (!speech.supported) return;
    window.speechSynthesis.cancel();
    speech.gen += 1;
    speech.utterance = null;
    speech.id = null;
    speech.priority = null;
    speech.pending = 0;
    speech.onDrained = null;
    updateSpeechButtons();
  }

  /** Stops only an answer reading: an approval voice keeps going. */
  function stopAnswerSpeech() {
    if (speech.priority === SPEECH_PRIORITY.ANSWER) stopSpeech();
  }

  // Queues one utterance behind the ones already speaking. A cancel bumps the
  // generation, so stale onend callbacks from the cancelled queue are ignored.
  function enqueueSpeech(text, id, priority, onDrained) {
    if (!speech.supported || !text) return false;
    if (speech.pending === 0) {
      speech.id = id;
      speech.priority = priority;
      speech.onDrained = onDrained || null;
    }
    speech.pending += 1;
    var gen = speech.gen;
    var utterance = new SpeechSynthesisUtterance(text);
    utterance.lang = "es-419";
    var finished = false;
    var finish = function () {
      if (finished || gen !== speech.gen) return;
      finished = true;
      speech.pending = Math.max(0, speech.pending - 1);
      if (speech.pending > 0) return;
      var drained = speech.onDrained;
      speech.utterance = null;
      speech.id = null;
      speech.priority = null;
      speech.onDrained = null;
      updateSpeechButtons();
      if (drained) drained();
    };
    utterance.onend = finish;
    utterance.onerror = finish;
    if (speech.utterance === null) speech.utterance = utterance;
    window.speechSynthesis.speak(utterance);
    updateSpeechButtons();
    return true;
  }

  function speakNow(text, id, priority) {
    if (!speech.supported || !text) return false;
    if (!shouldPreempt(speech.priority, priority)) return false;
    window.speechSynthesis.cancel();
    speech.gen += 1;
    speech.utterance = null;
    speech.id = null;
    speech.priority = null;
    speech.pending = 0;
    speech.onDrained = null;
    return enqueueSpeech(text, id, priority, function () {
      live = liveSpeechEnded(live);
      renderLiveButton();
      if (liveListening(live)) {
        // The microphone stays open during speech; ignore its echo briefly.
        liveListenAfter = Date.now() + 500;
        scheduleLiveListen(250);
      }
    });
  }

  function toggleTurnSpeech(turn) {
    var result = toggleMessagePlayback({
      speakingId: speech.id,
      tappedId: turn.id,
      messageText: bubbleText(turn)
    });
    if (result.action === "stop") {
      stopSpeech();
    } else if (result.action === "speak") {
      speakNow(result.speechText, turn.id, SPEECH_PRIORITY.ANSWER);
    }
  }

  function renderTurns({ incoming = false, forceLatest = false } = {}) {
    var previousTop = messagesEl.scrollTop;
    if (!forceLatest) chatScroll.unread = nextUnreadCount(chatScroll.unread, chatScroll.following, incoming ? 1 : 0);
    clear(messagesEl);
    sortedTurns().forEach(function (turn) {
      var article = el("article", "message owner");
      article.dataset.turnId = turn.id;
      article.appendChild(el("div", "bubble", turn.text));

      var answer = el("article", "message assistant");
      answer.dataset.answerId = turn.id;
      var bubble = el("div", "bubble");
      bubble.dataset.bubble = "assistant";
      if (turn.status === "queued" || turn.status === "running") bubble.classList.add("pending");
      if (turn.status === "failed") bubble.classList.add("failed");
      bubble.textContent = bubbleText(turn);
      answer.appendChild(bubble);

      var meta = el("div", "message-meta");
      var state = el("span", "", stateLabel(turn));
      state.dataset.state = stateCode(turn);
      meta.appendChild(state);
      if (turn.createdAt) meta.appendChild(el("span", "", timeLabel(turn.createdAt)));
      if (speech.supported && bubbleText(turn).trim().length > 0) {
        var active = speech.id === turn.id;
        var speak = el("button", "text-button");
        speak.type = "button";
        speak.dataset.speakId = turn.id;
        speak.title = active ? "Detener lectura" : "Escuchar respuesta";
        speak.setAttribute("aria-label", speak.title);
        speak.appendChild(createIcon(active ? "stop" : "speaker"));
        speak.addEventListener("click", function () { toggleTurnSpeech(turn); });
        meta.appendChild(speak);
      }
      if (turn.status === "running") {
        var cancel = el("button", "text-button", "Cancelar");
        cancel.type = "button";
        cancel.addEventListener("click", function () {
          void cancelTurn(turn.id);
        });
        meta.appendChild(cancel);
      }
      answer.appendChild(meta);

      messagesEl.appendChild(article);
      messagesEl.appendChild(answer);
    });
    restoreScrollPosition(messagesEl, chatScroll, previousTop, forceLatest);
  }

  function updateTurnDom(turn, forceLatest) {
    var previousTop = messagesEl.scrollTop;
    var bubble = messagesEl.querySelector('[data-answer-id="' + turn.id + '"] [data-bubble="assistant"]');
    if (!bubble) {
      renderTurns({ forceLatest: forceLatest === true });
      return;
    }
    var pending = turn.status === "queued" || turn.status === "running";
    bubble.classList.toggle("pending", pending);
    bubble.classList.toggle("failed", turn.status === "failed");
    bubble.textContent = bubbleText(turn);
    var meta = bubble.parentElement.querySelector(".message-meta");
    if (meta) {
      var state = meta.querySelector("[data-state]");
      if (state) {
        state.textContent = stateLabel(turn);
        state.dataset.state = stateCode(turn);
      }
    }
    restoreScrollPosition(messagesEl, chatScroll, previousTop, forceLatest === true);
  }

  function touchTurn(turnId) {
    stallBase.set(turnId, Date.now());
  }

  function applyTurn(turn, { resetLive = false, forceLatest = false } = {}) {
    if (!turn || !turn.id) return;
    if (resetLive) streamText.delete(turn.id);
    var previous = turns.get(turn.id);
    turns.set(turn.id, turn);
    touchTurn(turn.id);
    if (!previous) renderTurns({ incoming: true, forceLatest: forceLatest });
    else updateTurnDom(turn, forceLatest);
    updateStall();
    updatePresence();
  }

  // The 60 s liveness rule the phone uses: the panel says the agent went quiet
  // when no activity was observed for a minute; it does not kill the turn.
  function updateStall() {
    var now = Date.now();
    turns.forEach(function (turn) {
      if (turn.status !== "running") return;
      var last = stallBase.get(turn.id) || Date.parse(turn.lastActivityAt || "") || 0;
      var meta = messagesEl.querySelector('[data-answer-id="' + turn.id + '"] .message-meta [data-state]');
      if (!meta) return;
      var stalled = last > 0 && now - last > STALL_MS;
      meta.textContent = stalled ? "Sin señales del agente (60 s)" : "Trabajando";
      meta.dataset.state = stalled ? "error" : "working";
    });
  }

  async function cancelTurn(id) {
    stopSpeech();
    stopDictation();
    endLive();
    try {
      await api("/api/v1/desk/turns/" + encodeURIComponent(id) + "/cancel", { method: "POST" });
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo cancelar.", "error");
    }
  }

  // --- rendering: approvals ----------------------------------------------

  function updateApprovalVisibility() {
    approvalsEl.hidden = activeTab !== "chat" || approvals.size === 0;
  }

  function renderApprovals() {
    clear(approvalsEl);
    updateApprovalVisibility();
    updatePresence();
    Array.from(approvals.values()).forEach(function (approval) {
      var card = el("article", "approval");
      // The server owns the card title: "Ejecutar comando", "IDUPI quiere usar
      // tu PC" or "Acción riesgosa".
      card.appendChild(el("h3", "", approval.title || "Permiso para ejecutar en la PC"));
      if (approval.suspicious) {
        card.appendChild(el("p", "approval-warning", "El comando contiene caracteres ocultos"));
      }
      card.appendChild(el("pre", "", approval.detail || ""));
      var actions = el("div", "approval-actions");
      var approve = el("button", "approve", "Aprobar");
      approve.type = "button";
      approve.addEventListener("click", function () {
        void decideApproval(approval, "approve", actions);
      });
      var reject = el("button", "reject", "Rechazar");
      reject.type = "button";
      reject.addEventListener("click", function () {
        void decideApproval(approval, "reject", actions);
      });
      actions.appendChild(approve);
      actions.appendChild(reject);
      card.appendChild(actions);
      approvalsEl.appendChild(card);
    });
  }

  async function decideApproval(approval, decision, actions) {
    var buttons = actions.querySelectorAll("button");
    var i;
    for (i = 0; i < buttons.length; i += 1) buttons[i].disabled = true;
    try {
      var res = await api("/api/v1/desk/approvals/" + encodeURIComponent(approval.id), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ decision: decision })
      });
      if (res.status !== 200) {
        showNotice("No se pudo registrar la decisión.", "error");
        for (i = 0; i < buttons.length; i += 1) buttons[i].disabled = false;
        return;
      }
      approvals.delete(approval.id);
      renderApprovals();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo registrar la decisión.", "error");
      for (i = 0; i < buttons.length; i += 1) buttons[i].disabled = false;
    }
  }

  // --- terminal drawer + follow-in-chat -----------------------------------

  function updateDrawerToggle() {
    var count = terminals.length;
    drawerToggleCount.hidden = count === 0;
    drawerToggleCount.textContent = count > 0 ? String(count) : "";
    var label = (drawerOpen ? "Ocultar terminales" : "Mostrar terminales")
      + (count > 0 ? ", " + count + (count === 1 ? " abierta" : " abiertas") : "");
    drawerToggle.setAttribute("aria-label", label);
    drawerToggle.title = label;
  }

  function positionDrawerBody() {
    if (!drawerOpen) return;
    // Keep the persistent tab bar clear of the list without moving the sheet.
    drawerBody.style.paddingTop = "0px";
    var bodyTop = drawerBody.getBoundingClientRect().top;
    var clearance = Math.max(0, Math.ceil(tabBar.getBoundingClientRect().bottom + 8 - bodyTop));
    drawerBody.style.paddingTop = clearance + "px";
  }

  function setDrawerOpen(open) {
    var wasOpen = drawerOpen;
    drawerOpen = open === true;
    document.documentElement.dataset.drawer = drawerOpen ? "open" : "closed";
    drawerBackdrop.hidden = !drawerOpen;
    drawerEl.hidden = !drawerOpen;
    drawerToggle.setAttribute("aria-expanded", String(drawerOpen));
    updateDrawerToggle();
    positionDrawerBody();
    if (drawerOpen && !wasOpen) drawerClose.focus();
    if (!drawerOpen && wasOpen) drawerToggle.focus();
  }

  function followedTerminal() {
    return terminals.find(function (entry) { return entry && entry.id === followedTerminalId; }) || null;
  }

  function terminalContext(terminal) {
    var context = terminal && terminal.context && typeof terminal.context === "object" ? terminal.context : {};
    var project = terminal.project || context.project || context.projectName || "";
    if (project && typeof project === "object") project = project.name || "";
    var branch = terminal.branch || context.branch || context.gitBranch || "";
    return [project, branch].filter(Boolean).join(" · ");
  }

  function aggregateTerminalState() {
    var states = terminals.map(function (entry) { return terminalState(entry); });
    if (states.includes("crashed")) return "crashed";
    if (states.includes("working")) return "working";
    if (states.includes("finished")) return "finished";
    return "idle";
  }

  function renderFollowIdentity() {
    var terminal = followedTerminal();
    if (!terminal) return;
    var title = terminal.title || terminal.id;
    var state = terminalState(terminal);
    followTitle.textContent = title;
    followDot.dataset.state = state;
    terminalComposerTitle.textContent = title;
    terminalComposerDot.dataset.state = state;
  }

  function renderTerminals() {
    clear(terminalsEl);
    terminalsEmpty.hidden = terminals.length > 0;
    drawerToggleLight.dataset.state = aggregateTerminalState();
    updateDrawerToggle();
    terminals.forEach(function (terminal) {
      if (!terminal || !terminal.id) return;
      var state = terminalState(terminal);
      var title = terminal.title || terminal.id;
      var item = el("div", "terminal-item" + (terminal.id === followedTerminalId ? " following" : ""));
      item.dataset.terminalId = terminal.id;
      item.dataset.state = state;
      item.setAttribute("role", "button");
      item.tabIndex = 0;
      item.setAttribute("aria-pressed", String(terminal.id === followedTerminalId));
      item.setAttribute("aria-label", "Seguir terminal " + title);
      var head = el("span", "terminal-item-head");
      head.appendChild(el("span", "terminal-dot"));
      head.appendChild(el("strong", "terminal-item-title", title));
      var activity = el("span", "terminal-item-time", relativeTimeLabel(terminal.lastActivityAt));
      activity.dataset.terminalTime = terminal.id;
      head.appendChild(activity);
      var kill = el("button", "terminal-kill", "×");
      kill.type = "button";
      kill.title = "Cerrar terminal";
      kill.setAttribute("aria-label", "Cerrar terminal " + title);
      kill.addEventListener("click", function (event) {
        event.stopPropagation();
        void killTerminalById(terminal.id);
      });
      head.appendChild(kill);
      item.appendChild(head);
      var context = terminalContext(terminal);
      if (context) item.appendChild(el("span", "terminal-item-context", context));
      item.addEventListener("click", function () { followTerminalById(terminal.id); });
      item.addEventListener("keydown", function (event) {
        if (event.key === "Enter" || event.key === " ") {
          event.preventDefault();
          followTerminalById(terminal.id);
        }
      });
      terminalsEl.appendChild(item);
    });
    renderFollowIdentity();
  }

  async function killTerminalById(id) {
    var terminal = terminals.find(function (entry) { return entry && entry.id === id; });
    var title = terminal ? (terminal.title || terminal.id) : id;
    try {
      var res = await api("/api/v1/pty/" + encodeURIComponent(id), { method: "DELETE" });
      if (res.status === 404) {
        // Already gone on the server: drop the stale row the same way.
      } else if (!res.ok) {
        showNotice("No se pudo cerrar la terminal.", "error");
        return;
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") {
        showNotice("No se pudo cerrar la terminal.", "error");
        return;
      }
      return;
    }
    if (followedTerminalId === id) stopTerminalFollow();
    terminals = terminals.filter(function (entry) { return !entry || entry.id !== id; });
    renderTerminals();
    showNotice("Terminal cerrada: " + title + ".");
  }

  function updateTerminalTimes() {
    terminals.forEach(function (terminal) {
      var node = terminalsEl.querySelector('[data-terminal-time="' + terminal.id + '"]');
      if (node) node.textContent = relativeTimeLabel(terminal.lastActivityAt);
    });
  }

  function stopTerminalTextStream() {
    terminalStreamGeneration += 1;
    if (terminalReconnectTimer) {
      clearTimeout(terminalReconnectTimer);
      terminalReconnectTimer = null;
    }
    if (terminalStreamAbort) {
      try { terminalStreamAbort.abort(); } catch { /* already closed */ }
      terminalStreamAbort = null;
    }
  }

  function renderTerminalOutput({ forceLatest = false, added = 0 } = {}) {
    var previousTop = terminalOutput.scrollTop;
    if (!forceLatest) terminalScroll.unread = nextUnreadCount(terminalScroll.unread, terminalScroll.following, added);
    terminalOutput.textContent = terminalLines.join("\n");
    if (forceLatest) terminalScroll.unread = 0;
    restoreScrollPosition(terminalOutput, terminalScroll, previousTop, forceLatest);
  }

  function followTerminalById(id) {
    if (!terminals.some(function (entry) { return entry && entry.id === id; })) return;
    stopTerminalTextStream();
    followedTerminalId = id;
    terminalLines = [];
    terminalReconnectDelay = RECONNECT_MIN_MS;
    terminalExit.hidden = true;
    terminalExit.textContent = "";
    messagesEl.hidden = true;
    chatEmpty.hidden = true;
    followBar.hidden = false;
    followView.hidden = false;
    composer.dataset.mode = "terminal";
    terminalComposerContext.hidden = false;
    attachmentsEl.hidden = true;
    selectionEl.hidden = true;
    inputEl.placeholder = "Escribe en la terminal";
    inputEl.setAttribute("aria-label", "Entrada de la terminal");
    sendButton.setAttribute("aria-label", "Enviar a la terminal");
    selectTab("chat");
    renderTerminals();
    renderFollowIdentity();
    renderTerminalOutput();
    void runTerminalTextStream(id, terminalStreamGeneration);
    inputEl.focus();
  }

  function stopTerminalFollow() {
    stopTerminalTextStream();
    followedTerminalId = null;
    terminalLines = [];
    followBar.hidden = true;
    followView.hidden = true;
    messagesEl.hidden = false;
    chatEmpty.hidden = false;
    composer.dataset.mode = "chat";
    terminalComposerContext.hidden = true;
    attachmentsEl.hidden = false;
    inputEl.placeholder = "¿Qué necesitas?";
    inputEl.setAttribute("aria-label", "Mensaje");
    sendButton.setAttribute("aria-label", "Enviar mensaje");
    renderSelection();
    terminalScroll.following = true;
    terminalScroll.jumping = false;
    terminalScroll.unread = 0;
    renderTurns({ forceLatest: true });
    renderTerminals();
    updateJumpLatest();
  }

  function handleTerminalTextEvent(id, generation, event, data) {
    if (generation !== terminalStreamGeneration || id !== followedTerminalId) return;
    if (event === "tail") {
      terminalLines = mergeTerminalLines([], data && data.lines, true);
      renderTerminalOutput();
      return;
    }
    if (event === "lines") {
      var lines = Array.isArray(data && data.lines) ? data.lines : [];
      terminalLines = mergeTerminalLines(terminalLines, lines);
      renderTerminalOutput({ added: lines.length });
      return;
    }
    if (event === "exit") {
      var code = data && typeof data.exitCode === "number" ? data.exitCode : null;
      terminalExit.textContent = code === null
        ? "La terminal finalizó."
        : code === 0
          ? "La terminal finalizó correctamente."
          : "La terminal finalizó con código " + code + ".";
      terminalExit.hidden = false;
      terminals = terminals.map(function (entry) {
        return entry && entry.id === id
          ? Object.assign({}, entry, { alive: false, exitCode: code, state: code === 0 ? "finished" : "crashed" })
          : entry;
      });
      renderTerminals();
      restoreScrollPosition(terminalOutput, terminalScroll, terminalOutput.scrollTop, false);
    }
  }

  function scheduleTerminalReconnect(id, generation) {
    if (generation !== terminalStreamGeneration || id !== followedTerminalId || !terminalExit.hidden) return;
    var delay = terminalReconnectDelay;
    terminalReconnectDelay = Math.min(terminalReconnectDelay * 2, RECONNECT_MAX_MS);
    if (terminalReconnectTimer) clearTimeout(terminalReconnectTimer);
    terminalReconnectTimer = setTimeout(function () {
      terminalReconnectTimer = null;
      void runTerminalTextStream(id, generation);
    }, delay);
  }

  async function runTerminalTextStream(id, generation) {
    if (generation !== terminalStreamGeneration || id !== followedTerminalId) return;
    var controller = new AbortController();
    terminalStreamAbort = controller;
    var res;
    try {
      res = await api("/api/v1/pty/" + encodeURIComponent(id) + "/text", { signal: controller.signal });
    } catch {
      if (generation === terminalStreamGeneration && !controller.signal.aborted) scheduleTerminalReconnect(id, generation);
      return;
    }
    if (generation !== terminalStreamGeneration || id !== followedTerminalId) return;
    if (res.status === 404) return;
    if (!res.ok || !res.body) {
      scheduleTerminalReconnect(id, generation);
      return;
    }
    terminalReconnectDelay = RECONNECT_MIN_MS;
    var reader = res.body.getReader();
    var decoder = new TextDecoder("utf-8");
    var buffer = "";
    try {
      for (;;) {
        var step = await reader.read();
        if (generation !== terminalStreamGeneration || id !== followedTerminalId) {
          try { await reader.cancel(); } catch { /* already closed */ }
          return;
        }
        if (step.done) break;
        buffer += decoder.decode(step.value, { stream: true }).replace(/\r\n/g, "\n");
        var index;
        while ((index = buffer.indexOf("\n\n")) >= 0) {
          var block = buffer.slice(0, index);
          buffer = buffer.slice(index + 2);
          if (block.trim()) parseBlocks(block, function (event, data) {
            handleTerminalTextEvent(id, generation, event, data);
          });
        }
      }
    } catch {
      /* a dropped stream reconnects below; an intentional abort does not */
    }
    scheduleTerminalReconnect(id, generation);
  }

  async function sendTerminalInput() {
    var id = followedTerminalId;
    if (!id) return;
    var text = inputEl.value;
    sendButton.disabled = true;
    try {
      var res = await api("/api/v1/pty/" + encodeURIComponent(id) + "/input", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ data: text + "\r" })
      });
      if (res.status === 404) return;
      if (!res.ok) {
        showNotice("No se pudo escribir en la terminal.", "error");
        return;
      }
      inputEl.value = "";
      autosize();
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo escribir en la terminal.", "error");
    } finally {
      sendButton.disabled = false;
    }
  }

  document.getElementById("terminal-return").addEventListener("click", stopTerminalFollow);
  drawerToggle.addEventListener("click", function () { setDrawerOpen(!drawerOpen); });
  drawerClose.addEventListener("click", function () { setDrawerOpen(false); });
  drawerBackdrop.addEventListener("click", function (event) {
    if (event.target === drawerBackdrop) setDrawerOpen(false);
  });
  document.addEventListener("keydown", function (event) {
    if (!drawerOpen || event.key !== "Escape" || event.defaultPrevented) return;
    event.preventDefault();
    event.stopPropagation();
    setDrawerOpen(false);
  });
  window.addEventListener("message", function (event) {
    var data = event.data;
    if (!data || data.type !== "drawer") return;
    setDrawerOpen(data.open === true);
  });
  setDrawerOpen(false);

  // --- dictation (WP-07B) -------------------------------------------------

  function updateDictationButton() {
    if (!dictationButton) return;
    var busy = dictationBusy(dictation);
    dictationButton.replaceChildren(createIcon(busy ? "stop" : "mic"));
    dictationButton.setAttribute("aria-label", busy ? "Detener dictado" : "Dictar");
    dictationButton.title = busy ? "Detener dictado (Ctrl+Shift+D)" : "Dictar (Ctrl+Shift+D)";
  }

  function applyDictationText() {
    inputEl.value = (dictationBase ? dictationBase + " " : "") + dictation.partial;
    autosize();
    updateSlashMenu();
  }

  /** Starts listening; any spoken answer stops at once. */
  function startDictation() {
    if (dictationBusy(dictation)) return;
    stopSpeech();
    dictationBase = inputEl.value.trim();
    // The shell's local recognizer needs no page permission prompt; the
    // machine is the permission boundary.
    dictation = dictationPermission(beginDictation(dictation), true);
    sendPanelControl("dictate_start", { continuous: live.active });
    updateDictationButton();
  }

  function stopDictation() {
    if (!dictationBusy(dictation)) return;
    dictation = dictationStop(dictation);
    sendPanelControl("dictate_stop");
    updateDictationButton();
  }

  function toggleDictation() {
    if (live.active) {
      // In Live the recognizer stays open; pressing the mic while the answer
      // is being spoken cuts the voice and listens again.
      if (live.phase === LIVE.SPEAKING) {
        stopSpeech();
        resetLiveStream();
        live = liveBargeIn(live);
        liveListenAfter = Date.now() + 250;
        renderLiveButton();
        if (dictationBusy(dictation)) sendPanelControl("dictate_resume");
        else startDictation();
        return;
      }
      // While Live is listening or thinking, the mic button stops the loop.
      endLive();
      return;
    }
    if (dictationBusy(dictation)) {
      stopDictation();
      return;
    }
    startDictation();
  }

  // --- Live conversation (WP-07C) ----------------------------------------

  function renderLiveButton() {
    if (!liveButton) return;
    liveButton.classList.toggle("active", live.active);
    liveButton.setAttribute("aria-pressed", live.active ? "true" : "false");
    liveButton.setAttribute(
      "aria-label",
      live.active ? "Detener conversación continua" : "Conversación continua"
    );
    liveButton.title = live.active
      ? "Detener conversación continua (Ctrl+Shift+L)"
      : "Conversación continua (Ctrl+Shift+L)";
  }

  /** Reopens the microphone after the answer, never while it still speaks. */
  function scheduleLiveListen(delay) {
    cancelLiveListen();
    if (!liveListening(live)) return;
    liveReopenTimer = window.setTimeout(function () {
      liveReopenTimer = null;
      if (!liveListening(live) || approvals.size > 0 || speech.utterance !== null) return;
      // In continuous Live the recognizer is still open, paused while the
      // answer was prepared and spoken; resume it now.
      if (dictationBusy(dictation)) sendPanelControl("dictate_resume");
      else startDictation();
    }, delay);
  }

  function cancelLiveListen() {
    if (liveReopenTimer === null) return;
    window.clearTimeout(liveReopenTimer);
    liveReopenTimer = null;
  }

  function endLive() {
    if (!live.active) return;
    live = stopLive(live);
    cancelLiveListen();
    stopSpeech();
    resetLiveStream();
    if (dictationBusy(dictation)) stopDictation();
    renderLiveButton();
  }

  function toggleLive() {
    if (live.active) {
      endLive();
      return;
    }
    resetLiveStream();
    live = startLive(live);
    if (dictationBusy(dictation)) {
      // An open one-shot dictation upgrades to continuous for Live.
      sendPanelControl("dictate_start", { continuous: true });
    } else {
      startDictation();
    }
    renderLiveButton();
  }

  // --- Live streaming speech ----------------------------------------------
  // While the agent streams an answer in Live, completed sentences are spoken
  // as they arrive instead of waiting for the whole turn.

  function liveSpeechDrained() {
    if (!live.active || !liveStream.done) return;
    live = liveSpeechEnded(live);
    renderLiveButton();
    if (liveListening(live)) {
      liveListenAfter = Date.now() + 500;
      scheduleLiveListen(250);
    }
  }

  function queueLiveSpeech(turnId, text) {
    var piece = sanitizeForSpeech(text);
    if (!piece) return false;
    return enqueueSpeech(piece, turnId, SPEECH_PRIORITY.ANSWER, liveSpeechDrained);
  }

  function liveStreamChunks(turnId) {
    if (!live.active || live.phase !== LIVE.THINKING) return;
    if (liveStream.turnId === null) liveStream.turnId = turnId;
    if (liveStream.turnId !== turnId) return;
    var cut;
    while ((cut = speechChunkEnd(liveStream.text, liveStream.spoken)) !== -1) {
      var piece = liveStream.text.slice(liveStream.spoken, cut);
      liveStream.spoken = cut;
      if (queueLiveSpeech(turnId, piece)) liveStream.queued = true;
    }
  }

  function liveStreamDelta(turnId, chunk) {
    if (!live.active || live.phase !== LIVE.THINKING) return;
    if (liveStream.turnId === null) liveStream.turnId = turnId;
    if (liveStream.turnId !== turnId) return;
    liveStream.text += chunk;
    liveStreamChunks(turnId);
  }

  function liveStreamFinish(turn) {
    var full = bubbleText(turn);
    if (full && liveStream.text.length === 0) {
      liveStream.text = full;
    } else if (full && full.length > liveStream.text.length && full.indexOf(liveStream.text) === 0) {
      liveStream.text = full;
    }
    liveStreamChunks(turn.id);
    var tail = liveStream.text.slice(liveStream.spoken);
    if (tail.trim().length > 0) {
      liveStream.spoken = liveStream.text.length;
      if (queueLiveSpeech(turn.id, tail)) liveStream.queued = true;
    }
    liveStream.done = true;
    var speaking = speech.pending > 0;
    live = liveTurnFinished(live, {
      willSpeak: speaking,
      approvalActive: approvals.size > 0
    });
    renderLiveButton();
    if (liveListening(live)) {
      liveListenAfter = Date.now() + 500;
      scheduleLiveListen(300);
    }
  }

  // The shell streams the local recognizer here: partials only fill the
  // composer, a final keeps the text, and an error is readable.
  window.idupiDictation = function (payload) {
    if (!payload || typeof payload !== "object") return;
    switch (payload.kind) {
      case "partial":
        // While Live is thinking or speaking the open recognizer hears the
        // answer; its echo must never touch the composer.
        if (live.active && (live.phase !== LIVE.LISTENING || Date.now() < liveListenAfter)) return;
        dictation = dictationPartial(dictation, payload.text);
        applyDictationText();
        break;
      case "final": {
        if (live.active) {
          if (live.phase !== LIVE.LISTENING || Date.now() < liveListenAfter) return;
          var spoken = String(payload.text || "").trim();
          if (!spoken) return;
          dictation = dictationHoldFinal(dictation, spoken);
          applyDictationText();
          composerDictated = true;
          saveDraft();
          var decision = liveFinal(live, spoken);
          live = decision.live;
          renderLiveButton();
          if (decision.send) {
            resetLiveStream();
            // Pause the recognizer while the agent thinks and the answer is
            // spoken, so it never transcribes the TTS from the speakers.
            sendPanelControl("dictate_pause");
            void sendMessage();
            // The recognizer keeps running; the next phrase starts clean.
            dictation = dictationHoldClear(dictation);
            dictationBase = "";
          }
          break;
        }
        dictation = dictationFinal(dictation, payload.text);
        applyDictationText();
        composerDictated = dictation.partial.length > 0;
        saveDraft();
        break;
      }
      case "error":
        dictation = dictationFail(dictation, payload.text);
        // A real recognizer failure ends the loop instead of retrying forever.
        live = stopLive(live);
        cancelLiveListen();
        renderLiveButton();
        showNotice("No pude dictar: " + dictation.error, "error");
        break;
      case "stopped":
        dictation = dictationStop(dictation);
        break;
    }
    updateDictationButton();
  };

  // --- capture overlay (WP-08B) ------------------------------------------

  var captureState = { bounds: { width: 0, height: 0 }, start: null, selection: null, preview: null };

  function panelBridge() {
    return typeof window.idupiPanelMessage === "function";
  }

  /** Pauses the page's animations while the shell keeps the window hidden. */
  function setPanelVisible(visible) {
    var shown = visible !== false;
    document.documentElement.classList.toggle("panel-hidden", !shown);
    if (waterAnimation && typeof waterAnimation.setActive === "function") {
      waterAnimation.setActive(shown);
    }
  }

  window.idupiPanelVisibility = setPanelVisible;

  /** One panel message; the bridge is optional in a plain browser. */
  function sendPanelControl(kind, extra) {
    if (!panelBridge()) return;
    try {
      window.idupiPanelMessage(JSON.stringify(Object.assign({ type: kind }, extra || {})));
    } catch {
      /* the bridge is optional */
    }
    if (kind === "hide") setPanelVisible(false);
    else if (kind === "show") setPanelVisible(true);
  }

  function wait(ms) {
    return new Promise(function (resolve) { window.setTimeout(resolve, ms); });
  }

  /**
   * Hides the panel so it never appears in its own capture, takes the frozen
   * image (nothing is stored yet), and brings the panel back with the overlay.
   * A blocked window restores the panel with a clear notice and no capture.
   */
  async function requestCapture() {
    if (!captureOverlay) return;
    sendPanelControl("hide");
    // Longer than the shell's reveal/hide animation.
    await wait(700);
    try {
      var res = await api("/api/v1/desk/capture", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ preview: true })
      });
      if (res.status === 403) {
        var blocked = await res.json().catch(function () { return {}; });
        sendPanelControl("show");
        showNotice(
          blocked && blocked.error ? blocked.error : "No puedo capturar: hay una ventana protegida al frente.",
          "error"
        );
        return;
      }
      if (!res.ok) {
        sendPanelControl("show");
        showNotice("No pude tomar la captura.", "error");
        return;
      }
      var body = await res.json();
      var preview = body && body.preview ? body.preview : {};
      if (panelBridge() && preview.imagePath) {
        // The shell paints the selection over the real screen from the file,
        // so the frozen image is never shrunk into the panel. The panel stays
        // hidden until idupiCaptureResult answers.
        captureState = {
          bounds: { width: preview.width || 0, height: preview.height || 0 },
          start: null,
          selection: null,
          preview: preview
        };
        sendPanelControl("capture_overlay", { path: preview.imagePath });
        return;
      }
      openCapture(preview);
    } catch (err) {
      sendPanelControl("show");
      showNotice("No pude tomar la captura.", "error");
    }
  }

  function openCapture(preview) {
    if (!preview.image) {
      sendPanelControl("show");
      showNotice("No pude tomar la captura.", "error");
      return;
    }
    captureState = {
      bounds: { width: preview.width || 0, height: preview.height || 0 },
      start: null,
      selection: null,
      preview: preview
    };
    captureSelection.hidden = true;
    captureImage.onload = function () {
      if (!captureState.bounds.width || !captureState.bounds.height) {
        captureState.bounds = {
          width: captureImage.naturalWidth,
          height: captureImage.naturalHeight
        };
      }
      captureOverlay.hidden = false;
      captureOverlay.focus();
      // The in-panel overlay reads the frozen image best on a full monitor;
      // a no-op in a plain browser and when the panel is already maximized.
      sendPanelControl("capture_begin");
      sendPanelControl("show");
    };
    captureImage.onerror = function () {
      sendPanelControl("show");
      closeCapture();
      showNotice("No pude mostrar la captura.", "error");
    };
    captureImage.src = "data:" + (preview.contentType || "image/png") + ";base64," + preview.image;
  }

  /** Discards the frozen capture: no attachment and no server temporary. */
  function closeCapture() {
    captureOverlay.hidden = true;
    captureImage.removeAttribute("src");
    captureState = { bounds: { width: 0, height: 0 }, start: null, selection: null, preview: null };
    captureSelection.hidden = true;
    // Back to the owner's layout (a no-op unless the capture expanded it).
    sendPanelControl("capture_end");
  }

  /** Crops the frozen preview (or all of it) into a PNG file for the composer. */
  function cropPreview(preview, selection) {
    return new Promise(function (resolve) {
      if (!preview || !preview.image) {
        resolve(null);
        return;
      }
      var img = new Image();
      img.onload = function () {
        var bounds = { width: img.naturalWidth, height: img.naturalHeight };
        var sel = selection
          ? normalizeSelection(
            { x: selection.x, y: selection.y },
            { x: selection.x + selection.width, y: selection.y + selection.height },
            bounds
          )
          : null;
        var width = sel ? sel.width : bounds.width;
        var height = sel ? sel.height : bounds.height;
        var canvas = document.createElement("canvas");
        canvas.width = width;
        canvas.height = height;
        var context = canvas.getContext("2d");
        if (!context) {
          resolve(null);
          return;
        }
        context.drawImage(
          img,
          sel ? sel.x : 0,
          sel ? sel.y : 0,
          width,
          height,
          0,
          0,
          width,
          height
        );
        canvas.toBlob(function (blob) {
          resolve(blob
            ? new File([blob], captureFileName(sel, Date.now()), { type: "image/png" })
            : null);
        }, "image/png");
      };
      img.onerror = function () { resolve(null); };
      img.src = "data:" + (preview.contentType || "image/png") + ";base64," + preview.image;
    });
  }

  // The native full-screen overlay (desk shell) answers here with the chosen
  // screen rectangle; the frozen preview turns it into image pixels.
  window.idupiCaptureResult = async function (result) {
    var preview = captureState.preview;
    sendPanelControl("show");
    if (!result || result.cancelled || !preview || !preview.image) return;
    var source = preview.source || {
      x: 0,
      y: 0,
      width: preview.width,
      height: preview.height
    };
    var selection = screenRectToImage(
      result,
      source,
      { width: preview.width, height: preview.height }
    );
    if (!selection) return;
    var file = await cropPreview(preview, selection);
    if (!file) {
      showNotice("No pude procesar la captura.", "error");
      return;
    }
    await attachFiles([file]);
  };

  /** Pointer position in frozen-image pixels (the image is usually scaled). */
  function stagePoint(event) {
    return imagePoint(
      event.clientX,
      event.clientY,
      captureImage.getBoundingClientRect(),
      captureState.bounds
    );
  }

  function renderCaptureSelection() {
    var selection = captureState.selection;
    if (!selection) {
      captureSelection.hidden = true;
      return;
    }
    var stage = captureStage.getBoundingClientRect();
    var image = captureImage.getBoundingClientRect();
    captureSelection.hidden = false;
    captureSelection.style.left = (image.left - stage.left + selection.x) + "px";
    captureSelection.style.top = (image.top - stage.top + selection.y) + "px";
    captureSelection.style.width = selection.width + "px";
    captureSelection.style.height = selection.height + "px";
  }

  /** Crops the frozen image (or uses all of it) and uploads the PNG only. */
  async function confirmCapture(selection) {
    var preview = captureState.preview;
    if (!preview) return;
    var file = await cropPreview(preview, selection);
    closeCapture();
    if (!file) {
      showNotice("No pude procesar la captura.", "error");
      return;
    }
    await attachFiles([file]);
  }

  /** Chips for the attached capture: they fill the composer, never send it. */
  function renderQuickSuggestions() {
    if (!quickSuggestions) return;
    clear(quickSuggestions);
    var visible = attachments.length > 0;
    quickSuggestions.hidden = !visible;
    if (!visible) return;
    QUICK_SUGGESTIONS.forEach(function (suggestion) {
      var chip = el("button", "text-button quick-suggestion", suggestion.label);
      chip.type = "button";
      chip.addEventListener("click", function () {
        var current = inputEl.value.trim();
        inputEl.value = current.length > 0 ? current + " " + suggestion.text : suggestion.text;
        autosize();
        saveDraft();
        inputEl.focus();
      });
      quickSuggestions.appendChild(chip);
    });
  }

  // --- rendering: attachments --------------------------------------------

  function renderAttachments() {
    clear(attachmentsEl);
    attachments.forEach(function (attachment, index) {
      var chip = el("span", "attachment");
      chip.appendChild(el("span", "", attachment.name));
      var remove = el("button", "", "×");
      remove.type = "button";
      remove.title = "Quitar";
      remove.addEventListener("click", function () {
        attachments.splice(index, 1);
        renderAttachments();
      });
      chip.appendChild(remove);
      attachmentsEl.appendChild(chip);
    });
    renderQuickSuggestions();
  }

  // --- snapshot / SSE -----------------------------------------------------

  // sendPanelReady tells the shell the page rendered real state. The shell
  // waits for it after every navigation to /desk and reloads the document when
  // it never arrives. The boot id is the server process this document rendered
  // against; the shell compares it with later stream snapshots.
  function sendPanelReady() {
    if (readySent || typeof window.idupiPanelMessage !== "function") return;
    try {
      window.idupiPanelMessage(JSON.stringify({ type: "ready", boot: serverBootId }));
      readySent = true;
    } catch {
      /* the bridge is optional: a plain browser has no shell */
    }
  }

  function applySnapshot(snapshot) {
    var data = snapshot || {};
    serverBootId = typeof data.bootId === "string" ? data.bootId : "";
    if (data.settings) applyAppSettings(data.settings, true);
    trust = data.trust || { enabled: false, expiresAt: null };
    computer = data.computer && typeof data.computer === "object"
      ? data.computer
      : { active: false, keepScreenshots: false };
    setUpdatesBadge(
      data.updates && Number.isFinite(data.updates.count) ? data.updates.count : 0,
      { reload: false }
    );
    projects = Array.isArray(data.projects) ? data.projects : [];
    terminals = Array.isArray(data.terminals) ? data.terminals.filter(function (entry) { return entry && entry.id; }) : [];
    if (followedTerminalId && !followedTerminal()) stopTerminalFollow();
    approvals.clear();
    (Array.isArray(data.approvals) ? data.approvals : []).forEach(function (approval) {
      approvals.set(approval.id, approval);
    });
    notifications.clear();
    (Array.isArray(data.notifications) ? data.notifications : []).forEach(function (item) {
      notifications.set(item.id, item);
    });
    conversations = Array.isArray(data.conversations) ? data.conversations : conversations;
    turns.clear();
    (Array.isArray(data.recentTurns) ? data.recentTurns : []).forEach(function (turn) {
      if (turn && turn.id) turns.set(turn.id, turn);
    });
    if (data.activeTurn && data.activeTurn.id) {
      turns.set(data.activeTurn.id, data.activeTurn);
    }
    stallBase.clear();
    turns.forEach(function (turn, id) {
      stallBase.set(id, Date.parse(turn.lastActivityAt || turn.createdAt || "") || Date.now());
    });
    if (selectedProjectId && !selectedProject()) selectedProjectId = null;
    resumeCache.clear();
    renderTrust();
    renderComputer();
    renderProjects();
    renderSelection();
    renderNotifications();
    renderApprovals();
    renderTerminals();
    renderAttachments();
    renderTurns({ forceLatest: true });
    void loadAgents();
    // The first snapshot proves the page fetched and rendered real state: this
    // is the ready handshake the shell's load watchdog waits for.
    sendPanelReady();
  }

  function handleEvent(event, data) {
    if (event === "snapshot") {
      applySnapshot(data);
      return;
    }
    if (event === "settings" && data) {
      applyAppSettings(data, true);
      return;
    }
    if (event === "turn" && data && data.turn) {
      lastTurnStatus.set(data.turn.id, data.turn.status);
      if (data.turn.status === "queued" || data.turn.status === "running") {
        stopAnswerSpeech();
        // Live keeps its continuous recognizer open; other modes stop here.
        if (!live.active) stopDictation();
        if (live.active && live.phase === LIVE.THINKING && liveStream.turnId === null) {
          liveStream.turnId = data.turn.id;
        }
      }
      applyTurn(data.turn);
      return;
    }
    if (event === "turn_delta" && data && data.turnId) {
      var deltaText = String(data.text || "");
      streamText.set(data.turnId, (streamText.get(data.turnId) || "") + deltaText);
      touchTurn(data.turnId);
      if (live.active) liveStreamDelta(data.turnId, deltaText);
      var current = turns.get(data.turnId);
      if (current) {
        current.lastActivityAt = new Date().toISOString();
        updateTurnDom(current);
        updatePresence();
      }
      return;
    }
    if (event === "turn_finished" && data && data.turn) {
      var previousStatus = lastTurnStatus.get(data.turn.id) || null;
      lastTurnStatus.set(data.turn.id, data.turn.status);
      streamText.delete(data.turn.id);
      applyTurn(data.turn, { resetLive: true });
      updateStall();
      if (live.active && live.phase === LIVE.THINKING &&
          (liveStream.turnId === null || liveStream.turnId === data.turn.id)) {
        liveStreamFinish(data.turn);
        return;
      }
      if (live.active && liveStream.turnId !== null && liveStream.turnId !== data.turn.id) {
        // An older turn finished while Live already owns a newer one.
        return;
      }
      var speechPlan = planTurnSpeech({
        previousStatus: previousStatus,
        status: data.turn.status,
        origin: data.turn.origin,
        answer: bubbleText(data.turn),
        approvalActive: approvals.size > 0
      });
      var willSpeak = speechPlan
        ? speakNow(speechPlan.speechText, data.turn.id, SPEECH_PRIORITY.ANSWER)
        : false;
      // Another answer may still be speaking: the mic waits for its end too.
      live = liveTurnFinished(live, {
        willSpeak: willSpeak || speech.utterance !== null,
        approvalActive: approvals.size > 0
      });
      renderLiveButton();
      if (liveListening(live)) {
        liveListenAfter = Date.now() + 400;
        scheduleLiveListen(300);
      }
      return;
    }
    if (event === "approval" && data) {
      approvals.set(data.id, data);
      renderApprovals();
      live = liveApprovalPending(live);
      renderLiveButton();
      // The approval voice outranks an answer, and it never reads the command.
      speakNow("Tienes una aprobación pendiente en IDUPI.", "approval:" + data.id, SPEECH_PRIORITY.APPROVAL);
      return;
    }
    if (event === "approval_resolved" && data && data.id) {
      if (speech.id === "approval:" + data.id) stopSpeech();
      approvals.delete(data.id);
      renderApprovals();
      live = liveApprovalResolved(live);
      renderLiveButton();
      if (liveListening(live) && speech.utterance === null) {
        liveListenAfter = Date.now() + 400;
        scheduleLiveListen(300);
      }
      return;
    }
    if (event === "notification" && data && data.id) {
      notifications.set(data.id, data);
      renderNotifications();
      return;
    }
    if (event === "notification_removed" && data && data.id) {
      notifications.delete(data.id);
      renderNotifications();
      return;
    }
    if (event === "updates" && data && Number.isFinite(data.count)) {
      setUpdatesBadge(data.count, { reload: true });
      return;
    }
    if (event === "terminals" && data) {
      terminals = Array.isArray(data.terminals) ? data.terminals.filter(function (entry) { return entry && entry.id; }) : [];
      if (followedTerminalId && !followedTerminal()) stopTerminalFollow();
      renderTerminals();
      return;
    }
    if (event === "trust" && data && data.trust) {
      trust = data.trust;
      renderTrust();
      return;
    }
    if (event === "computer" && data) {
      computer = Object.assign({}, computer, {
        active: data.active === true,
        keepScreenshots: typeof data.keepScreenshots === "boolean" ? data.keepScreenshots : computer.keepScreenshots
      });
      renderComputer();
      return;
    }
  }

  function parseBlocks(block, handler) {
    var lines = block.split("\n");
    var event = "message";
    var dataLines = [];
    lines.forEach(function (line) {
      if (line.length === 0 || line.charAt(0) === ":") return;
      var colon = line.indexOf(":");
      var field = colon >= 0 ? line.slice(0, colon) : line;
      var value = colon >= 0 ? line.slice(colon + 1) : "";
      if (value.charAt(0) === " ") value = value.slice(1);
      if (field === "event") event = value;
      else if (field === "data") dataLines.push(value);
    });
    if (dataLines.length === 0) return;
    var payload = dataLines.join("\n");
    var parsed = null;
    try {
      parsed = JSON.parse(payload);
    } catch {
      return;
    }
    (handler || handleEvent)(event, parsed);
  }

  function stopStream() {
    streamGeneration += 1;
    if (reconnectTimer) {
      clearTimeout(reconnectTimer);
      reconnectTimer = null;
    }
    if (streamAbort) {
      try {
        streamAbort.abort();
      } catch {
        /* already aborted */
      }
      streamAbort = null;
    }
  }

  function startStream() {
    stopStream();
    if (token) setConnection("connecting", "Conectando");
    var generation = streamGeneration;
    void runStream(generation);
  }

  async function runStream(generation) {
    if (generation !== streamGeneration) return;
    var controller = new AbortController();
    streamAbort = controller;
    var res;
    try {
      res = await fetch("/api/v1/desk/stream", {
        cache: "no-store",
        headers: { Authorization: "Bearer " + token },
        signal: controller.signal
      });
    } catch (err) {
      if (generation !== streamGeneration || controller.signal.aborted) return;
      scheduleReconnect(generation);
      return;
    }
    if (generation !== streamGeneration) return;
    if (res.status === 401) {
      forgetToken("Token rechazado. Intenta de nuevo.");
      return;
    }
    if (!res.ok || !res.body) {
      scheduleReconnect(generation);
      return;
    }

    reconnectDelay = RECONNECT_MIN_MS;
    setConnection("live", "En vivo");
    var reader = res.body.getReader();
    var decoder = new TextDecoder("utf-8");
    var buffer = "";
    try {
      for (;;) {
        var step = await reader.read();
        if (generation !== streamGeneration) {
          try {
            await reader.cancel();
          } catch {
            /* the abort already closed it */
          }
          return;
        }
        if (step.done) break;
        buffer += decoder.decode(step.value, { stream: true }).replace(/\r\n/g, "\n");
        var index;
        while ((index = buffer.indexOf("\n\n")) >= 0) {
          var block = buffer.slice(0, index);
          buffer = buffer.slice(index + 2);
          if (block.trim().length > 0) parseBlocks(block);
        }
      }
    } catch {
      /* aborted or the connection dropped: decided below */
    }
    if (generation !== streamGeneration) return;
    scheduleReconnect(generation);
  }

  function scheduleReconnect(generation) {
    if (generation !== streamGeneration) return;
    setConnection("connecting", "Reconectando");
    var delay = reconnectDelay;
    reconnectDelay = Math.min(reconnectDelay * 2, RECONNECT_MAX_MS);
    if (reconnectTimer) clearTimeout(reconnectTimer);
    reconnectTimer = setTimeout(function () {
      reconnectTimer = null;
      void runStream(generation);
    }, delay);
  }

  // --- actions ------------------------------------------------------------

  function autosize() {
    inputEl.style.height = "auto";
    inputEl.style.height = Math.min(inputEl.scrollHeight, 160) + "px";
  }

  // The shell may force a reload while the panel is open (a restarted server,
  // a load-watchdog retry). Only the composer's unsent text survives, in
  // sessionStorage for this document, and only until the message is sent.
  function saveDraft() {
    try {
      var text = inputEl.value;
      if (text) window.sessionStorage.setItem(DRAFT_KEY, text);
      else window.sessionStorage.removeItem(DRAFT_KEY);
    } catch {
      /* storage is optional */
    }
  }

  function clearDraft() {
    try {
      window.sessionStorage.removeItem(DRAFT_KEY);
    } catch {
      /* storage is optional */
    }
  }

  function restoreDraft() {
    try {
      var text = window.sessionStorage.getItem(DRAFT_KEY);
      if (typeof text === "string" && text.length > 0) {
        inputEl.value = text;
        autosize();
      }
    } catch {
      /* storage is optional */
    }
  }

  async function uploadFile(file) {
    if (file.size > MAX_FILE_BYTES) {
      showNotice("El archivo supera los 50 MB.", "error");
      return null;
    }
    var path = "/api/v1/desk/attachments?name=" + encodeURIComponent(file.name || "archivo");
    try {
      var res = await api(path, {
        method: "POST",
        headers: {
          "Content-Type": file.type || "application/octet-stream"
        },
        body: file
      });
      if (res.status !== 201) {
        showNotice(
          res.status === 413 ? "El archivo supera los 50 MB." : "No se pudo subir el archivo.",
          "error"
        );
        return null;
      }
      var body = await res.json();
      return body.attachment || null;
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo subir el archivo.", "error");
      return null;
    }
  }

  async function attachFiles(fileList) {
    if (uploading || followedTerminalId) return;
    var files = Array.from(fileList || []);
    if (files.length === 0) return;
    uploading = true;
    sendButton.disabled = true;
    try {
      for (var i = 0; i < files.length; i += 1) {
        var info = await uploadFile(files[i]);
        if (info) {
          attachments.push(info);
          renderAttachments();
        }
      }
    } finally {
      uploading = false;
      sendButton.disabled = false;
    }
  }

  async function sendMessage() {
    if (followedTerminalId) {
      await sendTerminalInput();
      return;
    }
    var text = inputEl.value.trim();
    // Session slash commands (OpenCode style), handled locally and never sent
    // as a turn: /nueva starts a clean session, /sesiones lists them to switch.
    var slashCanonical = matchSlashCommand(text);
    if (slashCanonical) {
      runSlashCommand(slashCanonical);
      return;
    }
    var project = selectedProject();
    if (text.length === 0 && attachments.length === 0) return;
    if (text.length === 0) {
      showNotice("Escribe qué quieres que haga.");
      return;
    }
    sendButton.disabled = true;
    stopSpeech();
    var dictated = composerDictated || dictation.partial.length > 0;
    composerDictated = false;
    // Live keeps its continuous recognizer open across turns.
    if (dictationBusy(dictation) && !live.active) stopDictation();
    try {
      var res = await api("/api/v1/desk/turns", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          text: text,
          attachmentIds: attachments.map(function (attachment) { return attachment.id; }),
          projectId: project ? project.id : null,
          dictated: dictated,
          live: live.active,
          conversationId: currentConversationId
        })
      });
      if (res.status !== 202) {
        // The phrase never became a turn: keep the text, end the loop.
        endLive();
        showNotice(
          res.status === 503 ? "El agente del escritorio no está disponible." : "No se pudo enviar el pedido.",
          "error"
        );
        return;
      }
      var body = await res.json();
      inputEl.value = "";
      clearDraft();
      attachments = [];
      renderAttachments();
      autosize();
      if (body && body.turn) applyTurn(body.turn, { forceLatest: true });
    } catch (err) {
      endLive();
      if (String(err.message) !== "unauthorized") showNotice("No se pudo enviar el pedido.", "error");
    } finally {
      sendButton.disabled = false;
    }
  }

  async function stopComputer() {
    stopSpeech();
    stopDictation();
    endLive();
    computerStop.disabled = true;
    computerStopSettings.disabled = true;
    try {
      var res = await api("/api/v1/desk/computer/stop", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}"
      });
      if (res.status === 200) {
        computer = Object.assign({}, computer, { active: false });
        renderComputer();
        showNotice("Control de la PC detenido.");
      } else {
        showNotice("No se pudo detener el control.", "error");
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo detener el control.", "error");
    }
    computerStop.disabled = false;
    renderComputer();
  }

  async function toggleKeepScreenshots() {
    var wanted = computerKeep.checked;
    try {
      var res = await api("/api/v1/desk/computer/keep", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ enabled: wanted })
      });
      if (res.status === 200) {
        var body = await res.json();
        computer.keepScreenshots = body.keepScreenshots === true;
        showNotice(computer.keepScreenshots
          ? "Las capturas de pantalla se conservarán al terminar el pedido."
          : "Las capturas de pantalla se borrarán al terminar el pedido.");
      } else {
        showNotice("No se pudo guardar esa preferencia.", "error");
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo guardar esa preferencia.", "error");
    }
    renderComputer();
  }

  async function toggleTrust() {
    var wanted = trustToggle.checked;
    trustToggle.disabled = true;
    try {
      var res = await api("/api/v1/desk/trust", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ enabled: wanted, forever: trustForever.checked })
      });
      if (res.status !== 200) {
        showNotice("No se pudo cambiar el modo confianza.", "error");
        renderTrust();
        return;
      }
      var body = await res.json();
      trust = body.trust || { enabled: wanted, expiresAt: null };
      renderTrust();
      showNotice(!trust.enabled
        ? "Modo confianza desactivado."
        : trust.forever
          ? "Modo confianza activo hasta que lo apagues: el agente ejecuta comandos y abre programas sin pedir permiso."
          : "Modo confianza activo por 2 horas: el agente ejecuta comandos y abre programas sin pedir permiso.");
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo cambiar el modo confianza.", "error");
      renderTrust();
    } finally {
      trustToggle.disabled = false;
    }
  }

  // --- drag and drop ------------------------------------------------------

  var dragDepth = 0;

  function hasFiles(event) {
    var types = event.dataTransfer && event.dataTransfer.types;
    if (!types) return false;
    for (var i = 0; i < types.length; i += 1) {
      if (types[i] === "Files") return true;
    }
    return false;
  }

  appView.addEventListener("dragenter", function (event) {
    if (!hasFiles(event)) return;
    event.preventDefault();
    dragDepth += 1;
    dropzone.hidden = false;
  });

  appView.addEventListener("dragover", function (event) {
    // Always prevent the browser's own drop handling; the overlay is only for
    // file drags and a text drag must reach the textarea below.
    event.preventDefault();
    if (hasFiles(event)) event.dataTransfer.dropEffect = "copy";
  });

  appView.addEventListener("dragleave", function () {
    dragDepth = Math.max(0, dragDepth - 1);
    if (dragDepth === 0) dropzone.hidden = true;
  });

  appView.addEventListener("drop", function (event) {
    event.preventDefault();
    dragDepth = 0;
    dropzone.hidden = true;
    if (event.dataTransfer && event.dataTransfer.files && event.dataTransfer.files.length > 0) {
      selectTab("chat");
      void attachFiles(event.dataTransfer.files);
      return;
    }
    var text = event.dataTransfer ? event.dataTransfer.getData("text/plain") : "";
    if (text) {
      selectTab("chat");
      inputEl.value = (inputEl.value ? inputEl.value + "\n" : "") + text;
      inputEl.focus();
      autosize();
    }
  });

  composer.addEventListener("paste", function (event) {
    var items = event.clipboardData ? event.clipboardData.items : null;
    if (!items) return;
    var files = [];
    for (var i = 0; i < items.length; i += 1) {
      if (items[i].kind === "file") {
        var file = items[i].getAsFile();
        if (file) files.push(file);
      }
    }
    if (files.length > 0) {
      event.preventDefault();
      void attachFiles(files);
    }
  });

  // --- wiring -------------------------------------------------------------

  tokenForm.addEventListener("submit", function (event) {
    event.preventDefault();
    var value = tokenInput.value.trim();
    if (!value) return;
    token = value;
    persistToken(value);
    tokenInput.value = "";
    tokenError.hidden = true;
    showApp();
  });

  composer.addEventListener("submit", function (event) {
    event.preventDefault();
    void sendMessage();
  });

  inputEl.addEventListener("input", function () {
    autosize();
    saveDraft();
    updateSlashMenu();
  });
  inputEl.addEventListener("blur", hideSlashMenu);
  fileInput.addEventListener("change", function () {
    void attachFiles(fileInput.files);
    fileInput.value = "";
  });
  captureButton.addEventListener("click", function () {
    void requestCapture();
  });
  dictationButton.addEventListener("click", toggleDictation);
  if (liveButton) liveButton.addEventListener("click", toggleLive);
  // Ctrl+Shift+S captures; Ctrl+Shift+D dictates; Ctrl+Shift+L toggles Live.
  window.addEventListener("keydown", function (event) {
    if (!event.ctrlKey || !event.shiftKey) return;
    var key = String(event.key).toLowerCase();
    if (key === "s") {
      event.preventDefault();
      void requestCapture();
    } else if (key === "d") {
      event.preventDefault();
      toggleDictation();
    } else if (key === "l") {
      event.preventDefault();
      toggleLive();
    }
  });
  captureStage.addEventListener("pointerdown", function (event) {
    if (captureOverlay.hidden) return;
    var point = stagePoint(event);
    if (
      point.x < 0 || point.y < 0 ||
      point.x > captureState.bounds.width || point.y > captureState.bounds.height
    ) return;
    captureState.start = point;
    captureState.selection = null;
    renderCaptureSelection();
    try {
      captureStage.setPointerCapture(event.pointerId);
    } catch {
      /* optional pointer capture */
    }
  });
  captureStage.addEventListener("pointermove", function (event) {
    if (!captureState.start) return;
    captureState.selection = normalizeSelection(
      captureState.start,
      stagePoint(event),
      captureState.bounds
    );
    renderCaptureSelection();
  });
  captureStage.addEventListener("pointerup", function () {
    captureState.start = null;
  });
  captureOverlay.addEventListener("keydown", function (event) {
    var action = captureKeyAction(event.key, captureState.selection !== null);
    if (action === "ignore") return;
    event.preventDefault();
    if (action === "cancel") {
      closeCapture();
      return;
    }
    void confirmCapture(action === "confirm" ? captureState.selection : null);
  });
  inputEl.addEventListener("keydown", function (event) {
    if (slashOpen && !followedTerminalId && slashMatches.length > 0) {
      if (event.key === "ArrowDown") {
        event.preventDefault();
        slashIndex = (slashIndex + 1) % slashMatches.length;
        renderSlashMenu();
        return;
      }
      if (event.key === "ArrowUp") {
        event.preventDefault();
        slashIndex = (slashIndex - 1 + slashMatches.length) % slashMatches.length;
        renderSlashMenu();
        return;
      }
      if (event.key === "Tab") {
        event.preventDefault();
        inputEl.value = "/" + slashMatches[slashIndex].name;
        autosize();
        updateSlashMenu();
        return;
      }
      if (event.key === "Enter" && !event.shiftKey) {
        event.preventDefault();
        runSlashCommand(slashMatches[slashIndex].name);
        return;
      }
      if (event.key === "Escape") {
        hideSlashMenu();
        return;
      }
    }
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      void sendMessage();
    }
  });

  // A forced reload must not lose the owner's draft: keep only the composer
  // text, and only until the message is sent.
  window.addEventListener("beforeunload", saveDraft);
  window.addEventListener("pagehide", saveDraft);

  trustForever.addEventListener("change", function () {
    // Switching the duration while trust is on re-applies it.
    if (trustToggle.checked) toggleTrust();
  });
  trustToggle.addEventListener("change", function () {
    void toggleTrust();
  });

  computerStop.addEventListener("click", function () {
    void stopComputer();
  });

  computerStopSettings.addEventListener("click", function () {
    void stopComputer();
  });

  computerStopSettings.addEventListener("click", function () {
    void stopComputer();
  });

  computerKeep.addEventListener("change", function () {
    void toggleKeepScreenshots();
  });

  selectionClear.addEventListener("click", function () {
    selectedProjectId = null;
    renderProjects();
    renderSelection();
  });

  logoutButton.addEventListener("click", function () {
    forgetToken("");
  });

  window.addEventListener("online", function () {
    if (token) startStream();
  });

  window.addEventListener("offline", function () {
    if (token) setConnection("unavailable", "Sin conexión");
  });

  document.addEventListener("visibilitychange", function () {
    if (!document.hidden && token) startStream();
  });

  function tickPanel() {
    updateStall();
    updateTerminalTimes();
    // The server expires trust mode too; reflect it without a reload.
    if (trust.enabled && trust.expiresAt && Date.parse(trust.expiresAt) <= Date.now()) {
      trust = { enabled: false, enabledAt: null, expiresAt: null };
      renderTrust();
    }
  }

  setInterval(tickPanel, STALL_TICK_MS);

  function showApp() {
    tokenView.hidden = true;
    appView.hidden = false;
    resumeCache.clear();
    agentsLoaded = false;
    if (connectionState !== "live") setConnection("connecting", "Conectando");
    void loadAppSettings();
    startStream();
  }

  function focusTurnWhenReady(turnId, attempts) {
    if (!turnId) return;
    var target = Array.from(document.querySelectorAll("article[data-turn-id]")).find(function (node) {
      return node.dataset.turnId === turnId;
    });
    if (target) {
      target.scrollIntoView({block: "center"});
      target.setAttribute("tabindex", "-1");
      target.focus({preventScroll: true});
      return;
    }
    if (attempts <= 0) return;
    window.setTimeout(function () { focusTurnWhenReady(turnId, attempts - 1); }, 250);
  }

  function boot() {
    installIcons();
    renderSharedSettings();
    waterAnimation = createWaterAnimation({
      canvas: document.getElementById("water-canvas"),
      stateElement: appView,
      orbs: Array.from(document.querySelectorAll(".water-orb"))
    });
    try { activeTab = normalizePanelTab(window.localStorage.getItem(TAB_KEY)); } catch { activeTab = "chat"; }
    selectTab(activeTab);
    // A forced reload keeps what the owner had typed but had not sent.
    restoreDraft();
    var focusTurnId = turnFromHash();
    var fromHash = tokenFromHash();
    if (fromHash) {
      token = fromHash;
      persistToken(token);
    } else {
      token = storedToken();
    }
    if (window.location.hash) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
    if (token) {
      showApp();
      if (focusTurnId) focusTurnWhenReady(focusTurnId, 12);
    } else showTokenForm("");
  }

  // The panel stays loaded when the shell hides it with swHide. A later
  // balloon click only changes the fragment, so boot() does not run again.
  window.addEventListener("hashchange", function () {
    var turnId = turnFromHash();
    if (turnId && token) focusTurnWhenReady(turnId, 12);
    if (window.location.hash) {
      window.history.replaceState(null, "", window.location.pathname + window.location.search);
    }
  });

  // Hooks the shell and a future dictation input use. The shell calls the
  // first on panic stop; the second marks the next request as dictated so its
  // answer may be read aloud.
  window.idupiStopSpeech = stopSpeech;
  window.idupiSetDictated = function (value) {
    composerDictated = value === true;
  };

  boot();
})();
