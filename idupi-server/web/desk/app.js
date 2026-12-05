/*
 * IDUPI Desk panel (G4a).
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

  var TOKEN_KEY = "idupi.desk.token";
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
  var approvalsEl = document.getElementById("approvals");
  var selectionEl = document.getElementById("selection");
  var selectionName = document.getElementById("selection-name");
  var selectionClear = document.getElementById("selection-clear");
  var attachmentsEl = document.getElementById("attachments");
  var composer = document.getElementById("composer");
  var inputEl = document.getElementById("input");
  var sendButton = document.getElementById("send");
  var dropzone = document.getElementById("dropzone");
  var noticeEl = document.getElementById("notice");
  var computerEl = document.getElementById("computer");
  var computerLabel = document.getElementById("computer-label");
  var computerStop = document.getElementById("computer-stop");
  var computerKeep = document.getElementById("computer-keep");

  // --- state --------------------------------------------------------------

  var token = "";
  var trust = { enabled: false, expiresAt: null };
  var computer = { active: false, keepScreenshots: false };
  var projects = [];
  var selectedProjectId = null;
  var approvals = new Map();
  var notifications = new Map();
  var turns = new Map(); // id -> turn record from the server
  var streamText = new Map(); // id -> live assistant text
  var attachments = [];
  var streamGeneration = 0;
  var streamAbort = null;
  var reconnectTimer = null;
  var reconnectDelay = RECONNECT_MIN_MS;
  var noticeTimer = null;
  var stallBase = new Map(); // id -> ms of last observed activity
  var uploading = false;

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
    connectionEl.dataset.state = state;
    connectionEl.textContent = text;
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

  // --- token gate ---------------------------------------------------------

  function tokenFromHash() {
    var raw = window.location.hash || "";
    if (raw.length < 2) return "";
    var params = new URLSearchParams(raw.slice(1));
    return (params.get("token") || "").trim();
  }

  function storedToken() {
    try {
      return (window.sessionStorage.getItem(TOKEN_KEY) || "").trim();
    } catch (err) {
      return "";
    }
  }

  function persistToken(value) {
    try {
      window.sessionStorage.setItem(TOKEN_KEY, value);
    } catch (err) {
      /* storage disabled: keep it in memory for this page only */
    }
  }

  function clearStoredToken() {
    try {
      window.sessionStorage.removeItem(TOKEN_KEY);
    } catch (err) {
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
    stopStream();
    approvals.clear();
    notifications.clear();
    turns.clear();
    streamText.clear();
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
      body: opts.body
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
    } catch (err) {
      return "";
    }
  }

  // --- rendering: projects ------------------------------------------------

  function renderProjects() {
    clear(projectsEl);
    projectsEmpty.hidden = projects.length > 0;
    projects.forEach(function (project) {
      var chip = el("span", "project" + (project.id === selectedProjectId ? " selected" : ""));
      var select = el("button", "project-select", project.name || project.id);
      select.type = "button";
      select.title = project.path || project.id;
      select.addEventListener("click", function () {
        selectedProjectId = selectedProjectId === project.id ? null : project.id;
        renderProjects();
        renderSelection();
      });
      var terminal = el("button", "project-term", "Terminal");
      terminal.type = "button";
      terminal.title = "Abrir una terminal en este proyecto";
      terminal.addEventListener("click", function () {
        void openProjectTerminal(project);
      });
      chip.appendChild(select);
      chip.appendChild(terminal);
      projectsEl.appendChild(chip);
    });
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

  async function openProjectTerminal(project) {
    try {
      var res = await api("/api/v1/desk/actions/open-terminal", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ projectId: project.id })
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

  function renderNotifications() {
    clear(notificationsEl);
    var list = Array.from(notifications.values()).sort(function (a, b) {
      return String(b.receivedAt || "").localeCompare(String(a.receivedAt || ""));
    });
    notificationsEmpty.hidden = list.length > 0;
    list.forEach(function (item) {
      var card = el("article", "notification");
      var head = el("div", "notification-head");
      head.appendChild(el("span", "", item.appLabel || item.app || "Notificación"));
      head.appendChild(el("span", "", item.sender || item.conversation || ""));
      card.appendChild(head);
      card.appendChild(el("p", "", item.text || ""));

      var actions = el("div", "notification-actions");
      var reply = el("button", "", "Responder");
      reply.type = "button";
      reply.addEventListener("click", function () {
        void replyNotification(item, reply);
      });
      var open = el("button", "", "Abrir en el teléfono");
      open.type = "button";
      open.addEventListener("click", function () {
        void openNotification(item, open);
      });
      var ask = el("button", "", "Pedir al agente");
      ask.type = "button";
      ask.addEventListener("click", function () {
        var prefix = "Sobre la notificación de " + (item.appLabel || item.app || "la app") +
          (item.sender ? " de " + item.sender : "") + ":\n" + (item.text || "") + "\n\n";
        inputEl.value = (inputEl.value ? inputEl.value + "\n" : "") + prefix;
        inputEl.focus();
        autosize();
      });
      actions.appendChild(reply);
      actions.appendChild(open);
      actions.appendChild(ask);
      card.appendChild(actions);
      notificationsEl.appendChild(card);
    });
  }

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
    computerKeep.checked = computer.keepScreenshots === true;
  }

  function renderTrust() {
    trustToggle.checked = trust.enabled === true;
    if (trust.enabled) trustForever.checked = trust.forever === true;
    trustLabel();
  }

  // --- rendering: turns ---------------------------------------------------

  function sortedTurns() {
    return Array.from(turns.values()).sort(function (a, b) {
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

  function renderTurns() {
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
      if (turn.status === "running") {
        var cancel = el("button", "ghost small", "Cancelar");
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

    // Keep the newest content in view like a chat.
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }

  function updateTurnDom(turn) {
    var bubble = messagesEl.querySelector('[data-answer-id="' + turn.id + '"] [data-bubble="assistant"]');
    if (!bubble) {
      renderTurns();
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
    messagesEl.scrollTop = messagesEl.scrollHeight;
  }

  function touchTurn(turnId) {
    stallBase.set(turnId, Date.now());
  }

  function applyTurn(turn, { resetLive = false } = {}) {
    if (!turn || !turn.id) return;
    if (resetLive) streamText.delete(turn.id);
    var previous = turns.get(turn.id);
    turns.set(turn.id, turn);
    touchTurn(turn.id);
    if (!previous) renderTurns();
    else updateTurnDom(turn);
    updateStall();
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
    try {
      await api("/api/v1/desk/turns/" + encodeURIComponent(id) + "/cancel", { method: "POST" });
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo cancelar.", "error");
    }
  }

  // --- rendering: approvals ----------------------------------------------

  function renderApprovals() {
    clear(approvalsEl);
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
      }
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo registrar la decisión.", "error");
      for (i = 0; i < buttons.length; i += 1) buttons[i].disabled = false;
    }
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
  }

  // --- snapshot / SSE -----------------------------------------------------

  function applySnapshot(snapshot) {
    var data = snapshot || {};
    trust = data.trust || { enabled: false, expiresAt: null };
    computer = data.computer && typeof data.computer === "object"
      ? data.computer
      : { active: false, keepScreenshots: false };
    projects = Array.isArray(data.projects) ? data.projects : [];
    approvals.clear();
    (Array.isArray(data.approvals) ? data.approvals : []).forEach(function (approval) {
      approvals.set(approval.id, approval);
    });
    notifications.clear();
    (Array.isArray(data.notifications) ? data.notifications : []).forEach(function (item) {
      notifications.set(item.id, item);
    });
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
    renderTrust();
    renderComputer();
    renderProjects();
    renderSelection();
    renderNotifications();
    renderApprovals();
    renderAttachments();
    renderTurns();
  }

  function handleEvent(event, data) {
    if (event === "snapshot") {
      applySnapshot(data);
      return;
    }
    if (event === "turn" && data && data.turn) {
      applyTurn(data.turn);
      return;
    }
    if (event === "turn_delta" && data && data.turnId) {
      streamText.set(data.turnId, (streamText.get(data.turnId) || "") + String(data.text || ""));
      touchTurn(data.turnId);
      var current = turns.get(data.turnId);
      if (current) {
        current.lastActivityAt = new Date().toISOString();
        updateTurnDom(current);
      }
      return;
    }
    if (event === "turn_finished" && data && data.turn) {
      streamText.delete(data.turn.id);
      applyTurn(data.turn, { resetLive: true });
      updateStall();
      return;
    }
    if (event === "approval" && data) {
      approvals.set(data.id, data);
      renderApprovals();
      return;
    }
    if (event === "approval_resolved" && data && data.id) {
      approvals.delete(data.id);
      renderApprovals();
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
    if (event === "trust" && data && data.trust) {
      trust = data.trust;
      renderTrust();
      return;
    }
    if (event === "computer" && data) {
      computer.active = data.active === true;
      renderComputer();
      return;
    }
  }

  function parseBlocks(block) {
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
    } catch (err) {
      return;
    }
    handleEvent(event, parsed);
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
      } catch (err) {
        /* already aborted */
      }
      streamAbort = null;
    }
  }

  function startStream() {
    stopStream();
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
          } catch (err) {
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
    } catch (err) {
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
    if (uploading) return;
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
    var text = inputEl.value.trim();
    var project = selectedProject();
    if (text.length === 0 && attachments.length === 0) return;
    if (text.length === 0) {
      showNotice("Escribe qué quieres que haga.");
      return;
    }
    sendButton.disabled = true;
    try {
      var res = await api("/api/v1/desk/turns", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          text: text,
          attachmentIds: attachments.map(function (attachment) { return attachment.id; }),
          projectId: project ? project.id : null
        })
      });
      if (res.status !== 202) {
        showNotice(
          res.status === 503 ? "El agente del escritorio no está disponible." : "No se pudo enviar el pedido.",
          "error"
        );
        return;
      }
      var body = await res.json();
      inputEl.value = "";
      attachments = [];
      renderAttachments();
      autosize();
      if (body && body.turn) applyTurn(body.turn);
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo enviar el pedido.", "error");
    } finally {
      sendButton.disabled = false;
    }
  }

  async function stopComputer() {
    computerStop.disabled = true;
    try {
      var res = await api("/api/v1/desk/computer/stop", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: "{}"
      });
      if (res.status === 200) showNotice("Control de la PC detenido.");
      else showNotice("No se pudo detener el control.", "error");
    } catch (err) {
      if (String(err.message) !== "unauthorized") showNotice("No se pudo detener el control.", "error");
    }
    computerStop.disabled = false;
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
      void attachFiles(event.dataTransfer.files);
      return;
    }
    var text = event.dataTransfer ? event.dataTransfer.getData("text/plain") : "";
    if (text) {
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

  inputEl.addEventListener("input", autosize);
  inputEl.addEventListener("keydown", function (event) {
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault();
      void sendMessage();
    }
  });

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

  document.addEventListener("visibilitychange", function () {
    if (!document.hidden && token) startStream();
  });

  function tickPanel() {
    updateStall();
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
    startStream();
  }

  function boot() {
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
    if (token) showApp();
    else showTokenForm("");
  }

  boot();
})();
