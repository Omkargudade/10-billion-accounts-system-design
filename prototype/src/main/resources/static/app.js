(() => {
  "use strict";

  // Strictly relative API paths (same-origin, zero CORS issues).
  const API = Object.freeze({
    USERNAME_AVAILABILITY: "/api/v1/availability/username",
    EMAIL_AVAILABILITY: "/api/v1/availability/email",
    DEV_SESSION: "/api/v1/dev/signup-session",
    REGISTER: "/api/v1/register"
  });

  const LOCAL_HOSTS = new Set(["localhost", "127.0.0.1", "::1", "[::1]"]);
  const USERNAME_DEBOUNCE_MS = 450;
  const EMAIL_DEBOUNCE_MS = 600;
  const SESSION_EXPIRY_SKEW_MS = 5000;
  const MAX_HISTORY = 10;

  const DEMO_STEPS = [
    { id: "checkUsername", title: "1. Check new username availability", defaultDetail: "Expects HTTP 200 · Available" },
    { id: "devSession", title: "2. Create test-only signup session", defaultDetail: "Expects HTTP 200 · Token kept in memory" },
    { id: "checkEmail", title: "3. Check new email availability", defaultDetail: "Expects HTTP 200 · Available" },
    { id: "registerNew", title: "4. Register brand-new account", defaultDetail: "Expects HTTP 201 · Account saved" },
    { id: "dupUsername", title: "5. Reject duplicate username (fresh email)", defaultDetail: "Expects HTTP 409 · Case-insensitive block" },
    { id: "dupEmail", title: "6. Reject duplicate email (fresh username)", defaultDetail: "Expects HTTP 409 · Atomic rollback" },
    { id: "rollbackCheck", title: "7. Confirm rejected username stayed free", defaultDetail: "Expects HTTP 200 · Still available" },
    { id: "safeRetry", title: "8. Safe retry returns same account", defaultDetail: "Expects HTTP 200 · Replayed, no duplicate" }
  ];

  // Private in-memory state ONLY — never written to localStorage, sessionStorage, or cookies.
  const state = {
    isLocalEnv: LOCAL_HOSTS.has(window.location.hostname),
    actionInFlight: false,
    // In-memory signup session (strictly cleared when email changes or New Sample is clicked).
    sessionAuthHeader: null,
    sessionEmail: null,         // canonical email from backend (domain lowercased, local preserved)
    sessionExpiresAtMs: 0,
    sessionExpiresAtLabel: "",
    // Sequence counters prevent stale auto-check responses from overwriting newer inputs.
    usernameTimer: null,
    emailTimer: null,
    usernameSeq: 0,
    emailSeq: 0,
    // Idempotency key tracking (hidden from normal users; preserved on ambiguous 503/network failures).
    activeIdempotencyKey: generateUuid(),
    pendingRetry: null,         // { username, email, idempotencyKey, authHeader } when outcome was ambiguous
    lastRegistration: null,     // { username, email, idempotencyKey, authHeader, accountId }
    committedAccount: null,     // { username, email } for Advanced duplicate conflict buttons
    demoResults: DEMO_STEPS.map((s) => ({ status: "pending", detail: s.defaultDetail, httpCode: null, ms: null })),
    history: []
  };

  const el = {
    envBanner: document.getElementById("envBanner"),
    signupForm: document.getElementById("signupForm"),
    usernameInput: document.getElementById("usernameInput"),
    emailInput: document.getElementById("emailInput"),
    usernameStatusBadge: document.getElementById("usernameStatusBadge"),
    emailStatusBadge: document.getElementById("emailStatusBadge"),
    usernameFeedback: document.getElementById("usernameFeedback"),
    emailFeedback: document.getElementById("emailFeedback"),
    sessionInfoLine: document.getElementById("sessionInfoLine"),
    btnNewSample: document.getElementById("btnNewSample"),
    btnRegister: document.getElementById("btnRegister"),
    btnSafeRetry: document.getElementById("btnSafeRetry"),
    signupResult: document.getElementById("signupResult"),
    signupResultTitle: document.getElementById("signupResultTitle"),
    signupResultMessage: document.getElementById("signupResultMessage"),
    signupResultMeta: document.getElementById("signupResultMeta"),
    btnRunAllTests: document.getElementById("btnRunAllTests"),
    demoSummaryBadge: document.getElementById("demoSummaryBadge"),
    demoTestList: document.getElementById("demoTestList"),
    // Advanced Testing controls
    idempotencyKeyDisplay: document.getElementById("idempotencyKeyDisplay"),
    idempotencyHintBadge: document.getElementById("idempotencyHintBadge"),
    btnCheckUsername: document.getElementById("btnCheckUsername"),
    btnDevSession: document.getElementById("btnDevSession"),
    btnCheckEmail: document.getElementById("btnCheckEmail"),
    btnClearSession: document.getElementById("btnClearSession"),
    btnRetryIdempotent: document.getElementById("btnRetryIdempotent"),
    btnDemoDupUsername: document.getElementById("btnDemoDupUsername"),
    btnDemoDupEmail: document.getElementById("btnDemoDupEmail"),
    respEndpoint: document.getElementById("respEndpoint"),
    respHttpStatus: document.getElementById("respHttpStatus"),
    respOutcome: document.getElementById("respOutcome"),
    respDuration: document.getElementById("respDuration"),
    respNotice: document.getElementById("respNotice"),
    respTimestamp: document.getElementById("respTimestamp"),
    respJson: document.getElementById("respJson"),
    historyList: document.getElementById("historyList")
  };

  function generateUuid() {
    if (window.crypto && typeof window.crypto.randomUUID === "function") {
      return window.crypto.randomUUID();
    }
    const bytes = new Uint8Array(16);
    window.crypto.getRandomValues(bytes);
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    const hex = Array.from(bytes, (b) => b.toString(16).padStart(2, "0"));
    return [
      hex.slice(0, 4).join(""),
      hex.slice(4, 6).join(""),
      hex.slice(6, 8).join(""),
      hex.slice(8, 10).join(""),
      hex.slice(10, 16).join("")
    ].join("-");
  }

  function randomTag() {
    const bytes = new Uint8Array(3);
    window.crypto.getRandomValues(bytes);
    return Array.from(bytes, (b) => b.toString(16).padStart(2, "0")).join("");
  }

  // Matches backend Policy v1 email canonicalization (preserve local-part case, lowercase domain).
  function canonicalizeEmail(raw) {
    const trimmed = (raw || "").trim();
    const at = trimmed.lastIndexOf("@");
    if (at <= 0 || at === trimmed.length - 1) {
      return trimmed;
    }
    return trimmed.slice(0, at) + "@" + trimmed.slice(at + 1).toLowerCase();
  }

  function isSyntheticExampleEmail(raw) {
    const trimmed = (raw || "").trim();
    const at = trimmed.lastIndexOf("@");
    if (at <= 0 || at === trimmed.length - 1) {
      return false;
    }
    return trimmed.slice(at + 1).toLowerCase() === "example.com";
  }

  function isSessionValidFor(rawEmail) {
    if (!state.sessionAuthHeader || !state.sessionEmail) {
      return false;
    }
    if (Date.now() >= state.sessionExpiresAtMs - SESSION_EXPIRY_SKEW_MS) {
      return false;
    }
    return canonicalizeEmail(rawEmail) === state.sessionEmail;
  }

  function isSessionExpired() {
    return Boolean(state.sessionAuthHeader && Date.now() >= state.sessionExpiresAtMs - SESSION_EXPIRY_SKEW_MS);
  }

  function clearSession() {
    state.sessionAuthHeader = null;
    state.sessionEmail = null;
    state.sessionExpiresAtMs = 0;
    state.sessionExpiresAtLabel = "";
  }

  function cancelPendingAutoChecks() {
    if (state.usernameTimer) {
      clearTimeout(state.usernameTimer);
      state.usernameTimer = null;
    }
    if (state.emailTimer) {
      clearTimeout(state.emailTimer);
      state.emailTimer = null;
    }
    state.usernameSeq++;
    state.emailSeq++;
  }

  function setBadge(target, text, variant) {
    target.textContent = text;
    target.className = "badge badge-" + variant;
    target.classList.remove("hidden");
  }

  function hideBadge(target) {
    target.classList.add("hidden");
    target.textContent = "";
  }

  function setHint(target, text, tone) {
    target.textContent = text;
    target.className = "hint" + (tone ? " hint-" + tone : "");
  }

  function createBadge(text, variant, extraClass) {
    const span = document.createElement("span");
    span.className = "badge badge-" + variant + (extraClass ? " " + extraClass : "");
    span.textContent = text;
    return span;
  }

  function showSignupResult(variant, title, message, meta) {
    el.signupResult.className = "result-box result-" + variant;
    el.signupResultTitle.textContent = title;
    el.signupResultMessage.textContent = message;
    if (meta) {
      el.signupResultMeta.textContent = meta;
      el.signupResultMeta.classList.remove("hidden");
    } else {
      el.signupResultMeta.textContent = "";
      el.signupResultMeta.classList.add("hidden");
    }
  }

  function hideSignupResult() {
    el.signupResult.className = "result-box hidden";
    el.signupResultTitle.textContent = "";
    el.signupResultMessage.textContent = "";
    el.signupResultMeta.textContent = "";
  }

  function redactResponseForDisplay(path, body) {
    if (!body || typeof body !== "object" || Array.isArray(body) || path !== API.DEV_SESSION) {
      return { redacted: false, displayBody: body };
    }
    const copy = Object.assign({}, body);
    let redacted = false;
    if (Object.prototype.hasOwnProperty.call(copy, "token")) {
      copy.token = "[redacted — held in JS memory only]";
      redacted = true;
    }
    if (Object.prototype.hasOwnProperty.call(copy, "authorizationHeader")) {
      copy.authorizationHeader = "[redacted — held in JS memory only]";
      redacted = true;
    }
    return { redacted, displayBody: copy };
  }

  function httpStatusVariant(status) {
    if (status === 201) return "green";
    if (status === 200) return "blue";
    if (status === 429 || status === 503 || status === 0) return "amber";
    return "red";
  }

  function outcomeForResponse(result) {
    const body = result.body;
    const statusLabel = body && typeof body === "object" ? body.status : null;
    if (result.status === 0 || result.status === 503 || statusLabel === "UNKNOWN") {
      return { text: "UNKNOWN", variant: "amber" };
    }
    if (result.status === 429) return { text: "RATE_LIMITED", variant: "amber" };
    if (statusLabel === "AVAILABLE") return { text: "AVAILABLE", variant: "green" };
    if (statusLabel === "TAKEN") return { text: "TAKEN", variant: "red" };
    if (statusLabel === "REGISTERED") {
      return body.replayed
        ? { text: "REPLAYED", variant: "blue" }
        : { text: "REGISTERED", variant: "green" };
    }
    if (result.path === API.DEV_SESSION && result.ok) {
      return { text: "SESSION_READY", variant: "blue" };
    }
    if (statusLabel) {
      return { text: String(statusLabel), variant: "red" };
    }
    return result.ok
      ? { text: "OK", variant: "green" }
      : { text: "ERROR", variant: "red" };
  }

  function renderSessionLine() {
    if (isSessionExpired()) {
      const prevEmail = state.sessionEmail;
      clearSession();
      el.sessionInfoLine.textContent = "Test session for " + prevEmail + " expired. A new one will be created automatically.";
      el.sessionInfoLine.className = "session-line expired";
      return;
    }
    if (state.sessionAuthHeader && state.sessionEmail) {
      const remainingMin = Math.max(0, Math.round((state.sessionExpiresAtMs - Date.now()) / 60000));
      const timeLeft = remainingMin >= 60
        ? "about " + Math.round(remainingMin / 60) + "h left"
        : remainingMin > 0 ? remainingMin + " min left" : "expiring soon";
      el.sessionInfoLine.textContent =
        "TEST-ONLY session ready for " + state.sessionEmail + " · expires at " + state.sessionExpiresAtLabel + " (" + timeLeft + ")";
      el.sessionInfoLine.className = "session-line";
    } else {
      el.sessionInfoLine.textContent = "";
      el.sessionInfoLine.className = "session-line hidden";
    }
  }

  function renderResponse(entry) {
    el.respEndpoint.textContent = entry.method + " " + entry.path;

    el.respHttpStatus.textContent = "";
    el.respHttpStatus.appendChild(
      createBadge(entry.status === 0 ? "NETWORK ERROR" : entry.status + (entry.statusText ? " " + entry.statusText : ""), httpStatusVariant(entry.status))
    );

    el.respOutcome.textContent = "";
    el.respOutcome.appendChild(createBadge(entry.outcome.text, entry.outcome.variant));

    el.respDuration.textContent = entry.durationMs.toFixed(1) + " ms";
    el.respTimestamp.textContent = entry.timestamp;

    if (entry.notice) {
      el.respNotice.textContent = entry.notice;
      el.respNotice.classList.remove("hidden");
    } else {
      el.respNotice.textContent = "";
      el.respNotice.classList.add("hidden");
    }

    el.respJson.textContent = typeof entry.displayBody === "string"
      ? entry.displayBody
      : JSON.stringify(entry.displayBody, null, 2);
  }

  function renderHistory() {
    el.historyList.textContent = "";
    if (state.history.length === 0) {
      const li = document.createElement("li");
      li.className = "history-empty";
      li.textContent = "No API calls recorded yet.";
      el.historyList.appendChild(li);
      return;
    }

    state.history.forEach((entry) => {
      const li = document.createElement("li");
      const btn = document.createElement("button");
      btn.type = "button";
      btn.className = "history-item";
      btn.addEventListener("click", () => renderResponse(entry));

      const left = document.createElement("span");
      left.className = "history-left";
      left.appendChild(createBadge(String(entry.status || "ERR"), httpStatusVariant(entry.status), "badge-xs"));

      const pathSpan = document.createElement("span");
      pathSpan.className = "history-path";
      pathSpan.textContent = entry.method + " " + entry.path;
      left.appendChild(pathSpan);

      const right = document.createElement("span");
      right.className = "history-right tabular";
      right.appendChild(createBadge(entry.outcome.text, entry.outcome.variant, "badge-xs"));
      const msSpan = document.createElement("span");
      msSpan.textContent = entry.durationMs.toFixed(0) + " ms";
      right.appendChild(msSpan);

      btn.appendChild(left);
      btn.appendChild(right);
      li.appendChild(btn);
      el.historyList.appendChild(li);
    });
  }

  function renderDemoTests() {
    el.demoTestList.textContent = "";
    DEMO_STEPS.forEach((step, idx) => {
      const res = state.demoResults[idx];
      const li = document.createElement("li");
      li.className = "test-row " + res.status;

      const main = document.createElement("div");
      main.className = "test-row-main";

      const title = document.createElement("div");
      title.className = "test-row-title";
      title.textContent = step.title;
      main.appendChild(title);

      const detail = document.createElement("div");
      detail.className = "test-row-detail";
      detail.textContent = res.detail;
      main.appendChild(detail);

      const right = document.createElement("div");
      right.className = "test-row-right tabular";

      if (res.httpCode !== null && res.httpCode !== undefined) {
        right.appendChild(createBadge(res.httpCode === 0 ? "ERR" : String(res.httpCode), httpStatusVariant(res.httpCode), "badge-xs"));
      }
      if (res.ms !== null && res.ms !== undefined) {
        const ms = document.createElement("span");
        ms.className = "test-ms";
        ms.textContent = res.ms.toFixed(0) + " ms";
        right.appendChild(ms);
      }

      if (res.status === "passed") {
        right.appendChild(createBadge("Passed", "green"));
      } else if (res.status === "failed") {
        right.appendChild(createBadge("Failed", "red"));
      } else if (res.status === "running") {
        right.appendChild(createBadge("Running…", "blue"));
      } else {
        right.appendChild(createBadge("Pending", "muted"));
      }

      li.appendChild(main);
      li.appendChild(right);
      el.demoTestList.appendChild(li);
    });
  }

  function syncUiState(activeButton) {
    const busy = state.actionInFlight;
    const lockedOut = !state.isLocalEnv;

    const allButtons = [
      el.btnNewSample,
      el.btnRegister,
      el.btnSafeRetry,
      el.btnRunAllTests,
      el.btnCheckUsername,
      el.btnDevSession,
      el.btnCheckEmail,
      el.btnClearSession,
      el.btnRetryIdempotent,
      el.btnDemoDupUsername,
      el.btnDemoDupEmail
    ];

    allButtons.forEach((btn) => {
      const spinner = btn.querySelector(".spinner");
      if (spinner) {
        spinner.classList.toggle("hidden", !(busy && btn === activeButton));
      }
      btn.disabled = busy || lockedOut;
    });

    el.usernameInput.disabled = busy || lockedOut;
    el.emailInput.disabled = busy || lockedOut;
    el.btnSafeRetry.classList.toggle("hidden", !state.pendingRetry);
    el.idempotencyKeyDisplay.value = state.activeIdempotencyKey;

    if (!busy && !lockedOut) {
      el.btnClearSession.disabled = !state.sessionAuthHeader;
      el.btnRetryIdempotent.disabled = !state.lastRegistration;
      el.btnDemoDupUsername.disabled = !state.committedAccount;
      el.btnDemoDupEmail.disabled = !state.committedAccount;
    }

    renderSessionLine();
  }

  async function callApi(method, path, payload, extraHeaders) {
    const headers = Object.assign({ "Content-Type": "application/json" }, extraHeaders || {});
    const started = performance.now();
    let status = 0;
    let statusText = "";
    let ok = false;
    let body = null;

    try {
      const response = await fetch(path, {
        method,
        headers,
        body: payload !== undefined ? JSON.stringify(payload) : undefined,
        cache: "no-store",
        credentials: "same-origin"
      });
      status = response.status;
      statusText = response.statusText || "";
      ok = response.ok;
      const text = await response.text();
      if (text) {
        try {
          body = JSON.parse(text);
        } catch (_err) {
          body = text;
        }
      } else {
        body = { message: "(empty response body)" };
      }
    } catch (err) {
      status = 0;
      statusText = "Network Error";
      ok = false;
      body = {
        status: "UNKNOWN",
        code: "NETWORK_ERROR",
        message: "Could not reach the server. Your request can be retried safely with the same key.",
        retryable: true
      };
    }

    const durationMs = performance.now() - started;
    const { redacted, displayBody } = redactResponseForDisplay(path, body);
    const outcome = outcomeForResponse({ path, status, ok, body });

    const entry = {
      method,
      path,
      status,
      statusText,
      ok,
      durationMs,
      outcome,
      displayBody,
      timestamp: new Date().toLocaleTimeString(),
      notice: redacted
        ? "Sensitive fields (token, authorizationHeader) were redacted and held strictly in JavaScript memory."
        : null
    };

    state.history.unshift(entry);
    if (state.history.length > MAX_HISTORY) {
      state.history.length = MAX_HISTORY;
    }
    renderResponse(entry);
    renderHistory();

    return { status, ok, body, outcome, durationMs };
  }

  async function runExclusive(button, taskFn) {
    if (!state.isLocalEnv || state.actionInFlight) {
      return;
    }
    state.actionInFlight = true;
    syncUiState(button);
    try {
      await taskFn();
    } finally {
      state.actionInFlight = false;
      syncUiState(null);
    }
  }

  function applySessionFromResponse(res, fallbackEmail) {
    if (res.ok && res.body && res.body.authorizationHeader) {
      state.sessionAuthHeader = res.body.authorizationHeader;
      state.sessionEmail = res.body.verifiedEmail || canonicalizeEmail(fallbackEmail);
      const parsedExp = res.body.expiresAt ? Date.parse(res.body.expiresAt) : NaN;
      state.sessionExpiresAtMs = Number.isFinite(parsedExp) ? parsedExp : Date.now() + 24 * 60 * 60 * 1000;
      state.sessionExpiresAtLabel = new Date(state.sessionExpiresAtMs).toLocaleTimeString();
      return true;
    }
    return false;
  }

  async function ensureSessionForEmail(email) {
    if (isSessionValidFor(email)) {
      return { ok: true, authHeader: state.sessionAuthHeader };
    }
    if (state.sessionAuthHeader) {
      clearSession();
    }
    const res = await callApi("POST", API.DEV_SESSION, { email });
    if (applySessionFromResponse(res, email)) {
      renderSessionLine();
      return { ok: true, authHeader: state.sessionAuthHeader };
    }
    return { ok: false, res };
  }

  // --- AUTOMATIC AVAILABILITY CHECKS ---

  async function autoCheckUsername(rawUsername, seq) {
    const username = rawUsername.trim();
    if (!username) {
      hideBadge(el.usernameStatusBadge);
      setHint(el.usernameFeedback, "3–30 characters: letters, numbers, or underscore (_).");
      return;
    }
    setBadge(el.usernameStatusBadge, "Checking…", "neutral");
    const res = await callApi("POST", API.USERNAME_AVAILABILITY, { username });
    if (seq !== state.usernameSeq) {
      return;
    }
    if (res.outcome.text === "AVAILABLE") {
      setBadge(el.usernameStatusBadge, "Available", "green");
      setHint(el.usernameFeedback, "This username is available.", "ok");
    } else if (res.outcome.text === "TAKEN") {
      setBadge(el.usernameStatusBadge, "Taken", "red");
      setHint(el.usernameFeedback, "That username is already taken (case-insensitive). Try another.", "error");
    } else if (res.status === 400) {
      setBadge(el.usernameStatusBadge, "Invalid", "red");
      setHint(el.usernameFeedback, (res.body && res.body.message) || "Use 3–30 letters, numbers, or underscores.", "error");
    } else {
      setBadge(el.usernameStatusBadge, "Unknown", "amber");
      setHint(el.usernameFeedback, "Could not verify username right now. Please try again.", "warn");
    }
  }

  async function autoCheckEmail(rawEmail, seq) {
    const email = rawEmail.trim();
    if (!email) {
      clearSession();
      hideBadge(el.emailStatusBadge);
      setHint(el.emailFeedback, "Use a fake @example.com address for this demo.");
      renderSessionLine();
      return;
    }
    if (!isSyntheticExampleEmail(email)) {
      clearSession();
      setBadge(el.emailStatusBadge, "Invalid", "amber");
      setHint(el.emailFeedback, "Please use a fake @example.com address (for example: alice@example.com).", "warn");
      renderSessionLine();
      return;
    }

    setBadge(el.emailStatusBadge, "Checking…", "neutral");
    setHint(el.emailFeedback, "Creating a test-only session and checking availability…");

    const session = await ensureSessionForEmail(email);
    if (seq !== state.emailSeq) {
      return;
    }
    if (!session.ok) {
      const msg = (session.res.body && session.res.body.message) || "Could not create a test session.";
      setBadge(el.emailStatusBadge, session.res.status === 400 ? "Invalid" : "Unknown", session.res.status === 400 ? "red" : "amber");
      setHint(el.emailFeedback, msg, session.res.status === 400 ? "error" : "warn");
      return;
    }

    const res = await callApi("POST", API.EMAIL_AVAILABILITY, { email }, { Authorization: session.authHeader });
    if (seq !== state.emailSeq) {
      return;
    }
    if (res.outcome.text === "AVAILABLE") {
      setBadge(el.emailStatusBadge, "Available", "green");
      setHint(el.emailFeedback, "This email is available.", "ok");
    } else if (res.outcome.text === "TAKEN") {
      setBadge(el.emailStatusBadge, "Taken", "red");
      setHint(el.emailFeedback, "That email is already registered.", "error");
    } else if (res.status === 400) {
      setBadge(el.emailStatusBadge, "Invalid", "red");
      setHint(el.emailFeedback, (res.body && res.body.message) || "Enter a valid @example.com email.", "error");
    } else {
      setBadge(el.emailStatusBadge, "Unknown", "amber");
      setHint(el.emailFeedback, "Could not verify email right now. Please try again.", "warn");
    }
    renderSessionLine();
  }

  function scheduleUsernameCheck() {
    if (!state.isLocalEnv || state.actionInFlight) return;
    if (state.usernameTimer) clearTimeout(state.usernameTimer);
    const seq = ++state.usernameSeq;
    hideSignupResult();
    state.pendingRetry = null;
    state.activeIdempotencyKey = generateUuid();
    el.idempotencyKeyDisplay.value = state.activeIdempotencyKey;
    el.idempotencyHintBadge.textContent = "Fresh per attempt";
    el.btnSafeRetry.classList.add("hidden");

    const val = el.usernameInput.value;
    if (!val.trim()) {
      hideBadge(el.usernameStatusBadge);
      setHint(el.usernameFeedback, "3–30 characters: letters, numbers, or underscore (_).");
      return;
    }
    setBadge(el.usernameStatusBadge, "Checking…", "neutral");
    setHint(el.usernameFeedback, "Checking availability…");
    state.usernameTimer = setTimeout(() => autoCheckUsername(val, seq), USERNAME_DEBOUNCE_MS);
  }

  function scheduleEmailCheck() {
    if (!state.isLocalEnv || state.actionInFlight) return;
    if (state.emailTimer) clearTimeout(state.emailTimer);
    const seq = ++state.emailSeq;
    hideSignupResult();
    state.pendingRetry = null;
    state.activeIdempotencyKey = generateUuid();
    el.idempotencyKeyDisplay.value = state.activeIdempotencyKey;
    el.idempotencyHintBadge.textContent = "Fresh per attempt";
    el.btnSafeRetry.classList.add("hidden");

    const val = el.emailInput.value;
    // Immediately invalidate stale session if the email no longer matches it.
    if (!isSessionValidFor(val)) {
      clearSession();
      renderSessionLine();
    }
    if (!val.trim()) {
      hideBadge(el.emailStatusBadge);
      setHint(el.emailFeedback, "Use a fake @example.com address for this demo.");
      return;
    }
    if (!isSyntheticExampleEmail(val)) {
      setBadge(el.emailStatusBadge, "Invalid", "amber");
      setHint(el.emailFeedback, "Please use a fake @example.com address (for example: alice@example.com).", "warn");
      return;
    }
    setBadge(el.emailStatusBadge, "Checking…", "neutral");
    setHint(el.emailFeedback, "Checking availability…");
    state.emailTimer = setTimeout(() => autoCheckEmail(val, seq), EMAIL_DEBOUNCE_MS);
  }

  // --- REGISTRATION & SAFE RETRY ---

  async function submitRegistration({ username, email, idempotencyKey, authHeader }) {
    const res = await callApi(
      "POST",
      API.REGISTER,
      { username, email },
      {
        Authorization: authHeader,
        "Idempotency-Key": idempotencyKey
      }
    );

    if (res.status === 201 && res.body && res.body.accountId) {
      state.pendingRetry = null;
      state.lastRegistration = { username, email, idempotencyKey, authHeader, accountId: res.body.accountId };
      state.committedAccount = { username, email };
      setBadge(el.usernameStatusBadge, "Taken", "red");
      setHint(el.usernameFeedback, "Registered to your new account.", "ok");
      setBadge(el.emailStatusBadge, "Taken", "red");
      setHint(el.emailFeedback, "Registered to your new account.", "ok");
      el.idempotencyHintBadge.textContent = "Saved for replay";
      showSignupResult(
        "green",
        "Account created (201 Created)",
        "Your username and email were saved together in one atomic database transaction.",
        "Account ID: " + res.body.accountId
      );
      return;
    }

    if (res.status === 200 && res.body && res.body.replayed) {
      state.pendingRetry = null;
      state.lastRegistration = { username, email, idempotencyKey, authHeader, accountId: res.body.accountId };
      el.idempotencyHintBadge.textContent = "Replayed safely";
      showSignupResult(
        "blue",
        "Already registered — no duplicate created (200 OK)",
        "Because we reused the same request ID, the server returned your existing account instead of creating a duplicate.",
        "Account ID: " + res.body.accountId
      );
      return;
    }

    if (res.status === 409) {
      state.pendingRetry = null;
      const msg = (res.body && res.body.code === "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH")
        ? "That request ID was already used with different account details."
        : "That username or email is already taken. Choose a different one (nothing was partially saved).";
      showSignupResult("red", "Could not register (409 Conflict)", msg);
      return;
    }

    if (res.status === 400) {
      state.pendingRetry = null;
      showSignupResult(
        "red",
        "Please check your details (400 Bad Request)",
        (res.body && res.body.message) || "Username or email format is invalid."
      );
      return;
    }

    if (res.status === 401) {
      state.pendingRetry = null;
      clearSession();
      showSignupResult(
        "amber",
        "Session expired or missing (401 Unauthorized)",
        "Click Register Account again to automatically start a fresh test session."
      );
      return;
    }

    if (res.status === 503 || res.status === 0) {
      // Preserve the EXACT same idempotency key so the user can retry safely without risking duplicates.
      state.pendingRetry = { username, email, idempotencyKey, authHeader };
      el.idempotencyHintBadge.textContent = "Same key preserved for safe retry";
      showSignupResult(
        "amber",
        res.status === 0 ? "Connection interrupted" : "Temporary server issue (503)",
        "We kept the same request ID so you can click 'Try Again Safely' without accidentally creating a duplicate account."
      );
      return;
    }

    showSignupResult(
      "red",
      "Unexpected response (" + res.status + ")",
      (res.body && res.body.message) || "Please try again."
    );
  }

  async function handleRegisterClick() {
    cancelPendingAutoChecks();
    const username = el.usernameInput.value.trim();
    const email = el.emailInput.value.trim();

    if (!isSyntheticExampleEmail(email)) {
      setBadge(el.emailStatusBadge, "Invalid", "amber");
      setHint(el.emailFeedback, "Please use a fake @example.com address (for example: alice@example.com).", "warn");
      showSignupResult("amber", "Use a fake @example.com email", "This local demo only accepts synthetic @example.com addresses.");
      el.emailInput.focus();
      return;
    }

    const session = await ensureSessionForEmail(email);
    if (!session.ok) {
      showSignupResult(
        session.res.status === 400 ? "red" : "amber",
        "Could not start test session",
        (session.res.body && session.res.body.message) || "Please try again."
      );
      return;
    }

    // Fresh idempotency key for every new registration attempt.
    const idempotencyKey = generateUuid();
    state.activeIdempotencyKey = idempotencyKey;
    el.idempotencyKeyDisplay.value = idempotencyKey;
    el.idempotencyHintBadge.textContent = "Key sent";

    await submitRegistration({ username, email, idempotencyKey, authHeader: session.authHeader });
  }

  async function handleSafeRetryClick() {
    if (!state.pendingRetry) return;
    cancelPendingAutoChecks();
    const retry = state.pendingRetry;
    state.activeIdempotencyKey = retry.idempotencyKey;
    el.idempotencyKeyDisplay.value = retry.idempotencyKey;
    el.idempotencyHintBadge.textContent = "Retrying same key";
    await submitRegistration(retry);
  }

  // --- RUN ALL DEMO TESTS (REAL BACKEND CALLS) ---

  function updateDemoStep(index, status, detail, httpCode, ms) {
    state.demoResults[index] = { status, detail, httpCode, ms };
    renderDemoTests();
  }

  async function handleRunAllDemoTests() {
    state.demoResults = DEMO_STEPS.map((s) => ({ status: "pending", detail: s.defaultDetail, httpCode: null, ms: null }));
    renderDemoTests();
    setBadge(el.demoSummaryBadge, "Running…", "blue");

    const tag = randomTag();
    const demoUsername = "demo_t_" + tag;
    const demoEmail = "demo_t_" + tag + "@example.com";
    const otherEmail = "demo_o_" + tag + "@example.com";
    const rolledBackUsername = "demo_rb_" + tag;
    const idemKey = generateUuid();
    let auth1 = null;
    let auth2 = null;
    let createdAccountId = null;

    const record = (idx, passed, detail, res) => {
      updateDemoStep(idx, passed ? "passed" : "failed", detail, res ? res.status : null, res ? res.durationMs : null);
      return passed;
    };

    try {
      // 1. Check new username
      updateDemoStep(0, "running", "Checking '" + demoUsername + "'…", null, null);
      const r1 = await callApi("POST", API.USERNAME_AVAILABILITY, { username: demoUsername });
      record(0, r1.status === 200 && r1.body && r1.body.status === "AVAILABLE",
        r1.status === 200 && r1.body && r1.body.status === "AVAILABLE"
          ? "'" + demoUsername + "' is available."
          : "Unexpected response: " + ((r1.body && (r1.body.status || r1.body.message)) || r1.status),
        r1);

      // 2. Create test-only session
      updateDemoStep(1, "running", "Requesting test session for " + demoEmail + "…", null, null);
      const r2 = await callApi("POST", API.DEV_SESSION, { email: demoEmail });
      auth1 = r2.ok && r2.body ? r2.body.authorizationHeader : null;
      record(1, r2.status === 200 && Boolean(auth1),
        auth1 ? "Session created in memory (token hidden)." : "Could not create test session.",
        r2);

      // 3. Check new email
      updateDemoStep(2, "running", "Checking '" + demoEmail + "'…", null, null);
      const r3 = auth1
        ? await callApi("POST", API.EMAIL_AVAILABILITY, { email: demoEmail }, { Authorization: auth1 })
        : { status: 0, body: { message: "Skipped because session step failed." }, durationMs: 0 };
      record(2, r3.status === 200 && r3.body && r3.body.status === "AVAILABLE",
        r3.status === 200 && r3.body && r3.body.status === "AVAILABLE"
          ? "'" + demoEmail + "' is available."
          : "Unexpected response: " + ((r3.body && (r3.body.status || r3.body.message)) || r3.status),
        r3);

      // 4. Register account
      updateDemoStep(3, "running", "Saving new account…", null, null);
      const r4 = auth1
        ? await callApi("POST", API.REGISTER, { username: demoUsername, email: demoEmail }, { Authorization: auth1, "Idempotency-Key": idemKey })
        : { status: 0, body: { message: "Skipped because session step failed." }, durationMs: 0 };
      createdAccountId = r4.body && r4.body.accountId ? r4.body.accountId : null;
      const regOk = r4.status === 201 && r4.body && r4.body.status === "REGISTERED" && r4.body.replayed === false && Boolean(createdAccountId);
      record(3, regOk,
        regOk ? "Account created (201 Created)." : "Expected 201 Created, got " + r4.status + ".",
        r4);

      // 5. Duplicate username (fresh email)
      updateDemoStep(4, "running", "Testing uppercase duplicate username with a fresh email…", null, null);
      const s2 = await callApi("POST", API.DEV_SESSION, { email: otherEmail });
      auth2 = s2.ok && s2.body ? s2.body.authorizationHeader : null;
      const r5 = auth2
        ? await callApi("POST", API.REGISTER, { username: demoUsername.toUpperCase(), email: otherEmail }, { Authorization: auth2, "Idempotency-Key": generateUuid() })
        : { status: 0, body: { message: "Could not create second test session." }, durationMs: 0 };
      record(4, r5.status === 409 && r5.body && r5.body.code === "IDENTIFIER_CONFLICT",
        r5.status === 409 ? "Blocked duplicate username (409 Conflict)." : "Expected 409 Conflict, got " + r5.status + ".",
        r5);

      // 6. Duplicate email (fresh username, uppercase domain)
      updateDemoStep(5, "running", "Testing duplicate email with a fresh username…", null, null);
      const upperDomainEmail = demoEmail.replace("@example.com", "@EXAMPLE.COM");
      const r6 = auth1
        ? await callApi("POST", API.REGISTER, { username: rolledBackUsername, email: upperDomainEmail }, { Authorization: auth1, "Idempotency-Key": generateUuid() })
        : { status: 0, body: { message: "Skipped because session step failed." }, durationMs: 0 };
      record(5, r6.status === 409 && r6.body && r6.body.code === "IDENTIFIER_CONFLICT",
        r6.status === 409 ? "Blocked duplicate email (409 Conflict)." : "Expected 409 Conflict, got " + r6.status + ".",
        r6);

      // 7. Rollback check
      updateDemoStep(6, "running", "Checking '" + rolledBackUsername + "' stayed free…", null, null);
      const r7 = await callApi("POST", API.USERNAME_AVAILABILITY, { username: rolledBackUsername });
      record(6, r7.status === 200 && r7.body && r7.body.status === "AVAILABLE",
        r7.status === 200 && r7.body && r7.body.status === "AVAILABLE"
          ? "Rejected username remained available (atomic rollback worked)."
          : "Unexpected response: " + ((r7.body && (r7.body.status || r7.body.message)) || r7.status),
        r7);

      // 8. Safe idempotent retry
      updateDemoStep(7, "running", "Retrying original registration with the same key…", null, null);
      const r8 = auth1
        ? await callApi("POST", API.REGISTER, { username: demoUsername, email: demoEmail }, { Authorization: auth1, "Idempotency-Key": idemKey })
        : { status: 0, body: { message: "Skipped because session step failed." }, durationMs: 0 };
      const retryOk = r8.status === 200 && r8.body && r8.body.replayed === true && Boolean(createdAccountId) && r8.body.accountId === createdAccountId;
      record(7, retryOk,
        retryOk ? "Returned same account ID safely (200 OK, no duplicate)." : "Expected 200 OK replay with matching accountId, got " + r8.status + ".",
        r8);
    } finally {
      const passedCount = state.demoResults.filter((r) => r.status === "passed").length;
      const total = state.demoResults.length;
      if (passedCount === total) {
        setBadge(el.demoSummaryBadge, passedCount + " / " + total + " Passed", "green");
      } else {
        setBadge(el.demoSummaryBadge, passedCount + " / " + total + " Passed", "red");
      }
    }
  }

  // --- ADVANCED MANUAL CONTROLS ---

  async function advCheckUsername() {
    cancelPendingAutoChecks();
    const seq = ++state.usernameSeq;
    await autoCheckUsername(el.usernameInput.value, seq);
  }

  async function advGenerateSession() {
    cancelPendingAutoChecks();
    const email = el.emailInput.value.trim();
    if (!isSyntheticExampleEmail(email)) {
      setHint(el.emailFeedback, "Please use a fake @example.com address.", "warn");
      return;
    }
    const res = await callApi("POST", API.DEV_SESSION, { email });
    if (applySessionFromResponse(res, email)) {
      renderSessionLine();
    }
  }

  async function advCheckEmail() {
    cancelPendingAutoChecks();
    const email = el.emailInput.value.trim();
    if (!isSyntheticExampleEmail(email)) {
      setHint(el.emailFeedback, "Please use a fake @example.com address.", "warn");
      return;
    }
    const headers = state.sessionAuthHeader ? { Authorization: state.sessionAuthHeader } : {};
    const res = await callApi("POST", API.EMAIL_AVAILABILITY, { email }, headers);
    if (res.outcome.text === "AVAILABLE") {
      setBadge(el.emailStatusBadge, "Available", "green");
      setHint(el.emailFeedback, "This email is available.", "ok");
    } else if (res.outcome.text === "TAKEN") {
      setBadge(el.emailStatusBadge, "Taken", "red");
      setHint(el.emailFeedback, "That email is already registered.", "error");
    } else if (res.status === 401) {
      setBadge(el.emailStatusBadge, "No session", "amber");
      setHint(el.emailFeedback, "Generate a test session first (401 Unauthorized).", "warn");
    } else {
      setBadge(el.emailStatusBadge, "Unknown", "amber");
    }
  }

  async function advRetryLastRegistration() {
    if (!state.lastRegistration) return;
    cancelPendingAutoChecks();
    const prev = state.lastRegistration;
    state.activeIdempotencyKey = prev.idempotencyKey;
    el.idempotencyKeyDisplay.value = prev.idempotencyKey;
    el.idempotencyHintBadge.textContent = "Reusing previous key";
    await submitRegistration(prev);
  }

  async function advDuplicateUsername() {
    if (!state.committedAccount) return;
    const freshEmail = "dup_u_" + randomTag() + "@example.com";
    const s = await callApi("POST", API.DEV_SESSION, { email: freshEmail });
    if (!s.ok || !s.body || !s.body.authorizationHeader) return;
    const key = generateUuid();
    state.activeIdempotencyKey = key;
    el.idempotencyKeyDisplay.value = key;
    await callApi("POST", API.REGISTER,
      { username: state.committedAccount.username.toUpperCase(), email: freshEmail },
      { Authorization: s.body.authorizationHeader, "Idempotency-Key": key });
  }

  async function advDuplicateEmail() {
    if (!state.committedAccount) return;
    const email = state.committedAccount.email;
    const session = await ensureSessionForEmail(email);
    if (!session.ok) return;
    const key = generateUuid();
    state.activeIdempotencyKey = key;
    el.idempotencyKeyDisplay.value = key;
    const at = email.lastIndexOf("@");
    const upperEmail = email.slice(0, at) + "@" + email.slice(at + 1).toUpperCase();
    await callApi("POST", API.REGISTER,
      { username: "dup_e_" + randomTag(), email: upperEmail },
      { Authorization: session.authHeader, "Idempotency-Key": key });
  }

  // --- SAMPLE RESET ---

  function applyFreshSample() {
    cancelPendingAutoChecks();
    clearSession();
    state.pendingRetry = null;
    state.activeIdempotencyKey = generateUuid();
    el.idempotencyHintBadge.textContent = "Fresh per attempt";
    hideSignupResult();
    hideBadge(el.usernameStatusBadge);
    hideBadge(el.emailStatusBadge);

    const tag = randomTag();
    el.usernameInput.value = "demo_" + tag;
    el.emailInput.value = "demo_" + tag + "@example.com";

    syncUiState(null);

    if (state.isLocalEnv) {
      const uSeq = ++state.usernameSeq;
      const eSeq = ++state.emailSeq;
      autoCheckUsername(el.usernameInput.value, uSeq);
      autoCheckEmail(el.emailInput.value, eSeq);
    }
  }

  // --- EVENT BINDINGS ---

  el.signupForm.addEventListener("submit", (event) => {
    event.preventDefault();
    runExclusive(el.btnRegister, handleRegisterClick);
  });

  el.usernameInput.addEventListener("input", scheduleUsernameCheck);
  el.emailInput.addEventListener("input", scheduleEmailCheck);

  el.btnNewSample.addEventListener("click", () => {
    if (!state.actionInFlight && state.isLocalEnv) {
      applyFreshSample();
    }
  });
  el.btnSafeRetry.addEventListener("click", () => runExclusive(el.btnSafeRetry, handleSafeRetryClick));
  el.btnRunAllTests.addEventListener("click", () => runExclusive(el.btnRunAllTests, handleRunAllDemoTests));

  // Advanced controls
  el.btnCheckUsername.addEventListener("click", () => runExclusive(el.btnCheckUsername, advCheckUsername));
  el.btnDevSession.addEventListener("click", () => runExclusive(el.btnDevSession, advGenerateSession));
  el.btnCheckEmail.addEventListener("click", () => runExclusive(el.btnCheckEmail, advCheckEmail));
  el.btnClearSession.addEventListener("click", () => {
    if (!state.actionInFlight && state.isLocalEnv) {
      clearSession();
      hideBadge(el.emailStatusBadge);
      setHint(el.emailFeedback, "Session cleared. Availability will re-check on your next edit.");
      syncUiState(null);
    }
  });
  el.btnRetryIdempotent.addEventListener("click", () => runExclusive(el.btnRetryIdempotent, advRetryLastRegistration));
  el.btnDemoDupUsername.addEventListener("click", () => runExclusive(el.btnDemoDupUsername, advDuplicateUsername));
  el.btnDemoDupEmail.addEventListener("click", () => runExclusive(el.btnDemoDupEmail, advDuplicateEmail));

  // Refresh session expiry indicator periodically without making any API call.
  setInterval(renderSessionLine, 30000);

  // Initial load.
  if (!state.isLocalEnv) {
    el.envBanner.classList.remove("hidden");
  }
  renderDemoTests();
  renderHistory();
  applyFreshSample();
})();
