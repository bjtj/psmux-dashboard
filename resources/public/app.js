let directoryTarget = "working-dir";

function openSideDrawer(drawer) {
  // Root scrollbar-gutter can reduce even 100vw; innerWidth includes that gutter.
  drawer.style.width = `${window.innerWidth}px`;
  drawer.showModal();
}

window.addEventListener("resize", () => {
  document.querySelectorAll(".side-drawer[open]").forEach((drawer) => {
    drawer.style.width = `${window.innerWidth}px`;
  });
});

// Attach commands are server-quoted PowerShell text, never evaluated in the browser.
document.addEventListener("click", (event) => {
  const button = event.target.closest("[data-service-attach]");
  if (!button) return;
  document.getElementById("attach-service-name").textContent = button.dataset.serviceName;
  document.getElementById("attach-command").value = button.dataset.serviceAttach;
  document.getElementById("attach-copy-status").textContent = "";
  openSideDrawer(document.getElementById("service-attach"));
});

document.getElementById("attach-copy")?.addEventListener("click", async () => {
  const field = document.getElementById("attach-command");
  const command = field.value;
  let copied = false;
  try {
    if (navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(command);
      copied = true;
    }
  } catch { /* LAN HTTP pages and denied clipboard permissions use selection-based copying. */ }
  if (field.value !== command) return;
  if (!copied) {
    const focused = document.activeElement;
    field.focus();
    field.select();
    try { copied = document.execCommand("copy"); } catch { copied = false; }
    focused?.focus();
  }
  document.getElementById("attach-copy-status").textContent =
    copied ? "Copied." : "Copy failed.";
});

// Assign filesystem paths as values, never as executable script or HTML.
document.addEventListener("click", (event) => {
  const browse = event.target.closest("[data-directory-target]");
  if (browse) directoryTarget = browse.dataset.directoryTarget;
  const button = event.target.closest("[data-directory-path]");
  if (!button) return;
  const input = document.getElementById(directoryTarget);
  input.value = button.dataset.directoryPath;
  input.dispatchEvent(new Event("change", { bubbles: true }));
  document.getElementById("directory-picker").close();
});

document.addEventListener("change", (event) => {
  if (event.target.name !== "stop_mode") return;
  const prefix = event.target.id.startsWith("edit-") ? "edit-" : "";
  const input = document.getElementById(`${prefix}stop-command`);
  input.disabled = event.target.value !== "command";
  input.required = !input.disabled;
});

// One shared daisyUI dialog; delegated listeners also cover htmx swaps.
let pendingControlForm = null;

function openControlConfirmation(form) {
  pendingControlForm = form;
  document.getElementById("confirm-message").textContent = form.dataset.confirm;
  const label = document.getElementById("confirm-submit-label");
  label.textContent = form.dataset.controlLabel || "Confirm";
  const icon = form.querySelector("svg use");
  if (icon) {
    document.querySelector("#confirm-submit use").setAttribute("href", icon.getAttribute("href"));
  }
  document.getElementById("confirm-action").showModal();
}
document.addEventListener("submit", (event) => {
  const form = event.target;
  if (!form.dataset.confirm || form.hasAttribute("hx-post")) return;
  if (form.dataset.confirmed === "true") {
    delete form.dataset.confirmed;
    return;
  }
  event.preventDefault();
  openControlConfirmation(form);
});

document.addEventListener("htmx:confirm", (event) => {
  const form = event.detail.elt;
  if (!form.matches("form[data-confirm][hx-post]")) return;
  if (form.dataset.confirmed === "true") {
    delete form.dataset.confirmed;
    return;
  }
  event.preventDefault();
  openControlConfirmation(form);
});

document.getElementById("confirm-submit")?.addEventListener("click", () => {
  let form = pendingControlForm;
  document.getElementById("confirm-action").close();
  // Polling may have replaced the original card while confirmation was open.
  if (form && !form.isConnected) {
    const action = form.action;
    form = Array.from(document.querySelectorAll("form[data-confirm]"))
      .find((item) => item.action === action);
  }
  const submitButton = form?.querySelector("button[type=submit], button:not([type])");
  if (!form?.isConnected || submitButton?.disabled) return;
  form.dataset.confirmed = "true";
  form.requestSubmit();
});
document.getElementById("confirm-action")?.addEventListener("close", () => {
  pendingControlForm = null;
});

document.addEventListener("click", (event) => {
  if (event.target.closest("[data-edit-service]")) {
    const content = document.getElementById("edit-service-content");
    content.textContent = "Loading service settings...";
    document.getElementById("edit-service").showModal();
  }
  const clear = event.target.closest("[data-clear-field]");
  if (clear) {
    const input = document.getElementById(clear.dataset.clearField);
    input.value = "";
    input.dispatchEvent(new Event("change", { bubbles: true }));
    input.focus();
  }

});

document.addEventListener("serviceUpdated", () => {
  document.getElementById("edit-service").close();
});

document.addEventListener("htmx:beforeSwap", (event) => {
  if (event.detail.target?.id !== "edit-service-content") return;
  if (event.detail.xhr.status === 404) {
    event.detail.shouldSwap = true;
    event.detail.isError = false;
  }
});

document.addEventListener("htmx:afterRequest", (event) => {
  const targetId = event.detail.target?.id;
  if (!["edit-service-content", "new-account-content"].includes(targetId)) return;
  if (!event.detail.failed) return;
  if (event.detail.xhr.status === 404) return;
  const content = document.getElementById(targetId);
  const slot = content.querySelector("[data-request-error]");
  if (!slot) { content.textContent = "Unable to load settings."; return; }
  slot.replaceChildren();
  const error = document.createElement("p");
  error.dataset.requestError = "true";
  error.className = "alert alert-error mb-4";
  error.setAttribute("role", "alert");
  error.textContent = targetId === "new-account-content"
    ? "Unable to create account. Check your connection and try again."
    : "Unable to save or load settings. Check your connection and try again.";
  slot.append(error);
});

// Timestamp each new result once; failed requests leave the old result and its age intact.
const statusDisplayTimes = new WeakMap();

function updateStatusAges() {
  const now = Date.now();
  document.querySelectorAll("[data-status-age]").forEach((element) => {
    if (!statusDisplayTimes.has(element)) statusDisplayTimes.set(element, now);
    const seconds = Math.max(0, Math.floor((now - statusDisplayTimes.get(element)) / 1000));
    const text = `${seconds}s`;
    if (element.textContent !== text) element.textContent = text;
  });
}

updateStatusAges();
setInterval(updateStatusAges, 1000);
document.addEventListener("htmx:afterSwap", updateStatusAges);
document.addEventListener("htmx:oobAfterSwap", updateStatusAges);
document.addEventListener("visibilitychange", updateStatusAges);

let logTimer = null;
let logRequest = null;
let logGeneration = 0;
let logScrollTop = 0;

function setLogScrollPosition(output, top) {
  output.scrollTop = top;
  // Ignore scroll events caused by polling or the Auto-scroll checkbox.
  logScrollTop = output.scrollTop;
}

document.getElementById("logs-output")?.addEventListener("scroll", (event) => {
  const output = event.currentTarget;
  if (output.scrollTop === logScrollTop) return;
  logScrollTop = output.scrollTop;
  document.getElementById("logs-follow").checked =
    output.scrollHeight - output.clientHeight - output.scrollTop <= 2;
});

document.getElementById("logs-follow")?.addEventListener("change", (event) => {
  if (!event.currentTarget.checked) return;
  const output = document.getElementById("logs-output");
  setLogScrollPosition(output, output.scrollHeight);
});

function stopLogPolling() {
  logGeneration++;
  clearTimeout(logTimer);
  logRequest?.abort();
  logRequest = null;
}

async function refreshServiceLogs(url, generation) {
  const dialog = document.getElementById("service-logs");
  if (!dialog.open || generation !== logGeneration) return;
  const controller = new AbortController();
  logRequest = controller;
  const timeout = setTimeout(() => controller.abort(), 10000);
  const status = document.getElementById("logs-status");
  try {
    const response = await fetch(url, {
      headers: { "HX-Request": "true" }, signal: controller.signal, cache: "no-store",
    });
    if (generation !== logGeneration || !dialog.open) return;
    if (response.headers.get("HX-Redirect")) {
      stopLogPolling();
      window.location.assign("/login");
      return;
    }
    if (!response.ok) {
      status.textContent = response.status === 403 ? "Administrator access required."
        : response.status === 404 ? "Service not found." : "Unable to read logs. Retrying shortly.";
      if ([403, 404].includes(response.status)) { stopLogPolling(); return; }
    } else {
      const text = await response.text();
      if (generation !== logGeneration || !dialog.open) return;
      const output = document.getElementById("logs-output");
      const scroll = output.scrollTop;
      renderAnsiLog(output, text);
      const follow = document.getElementById("logs-follow").checked;
      setLogScrollPosition(output, follow ? output.scrollHeight : scroll);
      status.textContent = text ? ""
        : "No logs yet.";
    }
  } catch {
    if (dialog.open && generation === logGeneration) {
      status.textContent = "Unable to read logs. Retrying shortly.";
    }
  } finally {
    clearTimeout(timeout);
    if (dialog.open && generation === logGeneration) {
      logTimer = setTimeout(() => refreshServiceLogs(url, generation), 2000);
    }
  }
}

document.addEventListener("click", (event) => {
  const button = event.target.closest("[data-service-logs]");
  if (!button) return;
  stopLogPolling();
  document.getElementById("logs-service-name").textContent = button.dataset.serviceName;
  document.getElementById("logs-output").textContent = "";
  logScrollTop = 0;
  document.getElementById("logs-status").textContent = "Loading logs...";
  document.getElementById("service-logs").show();
  refreshServiceLogs(button.dataset.serviceLogs, logGeneration);
});

// Pointer capture keeps resizing active when the pointer leaves the top border.
(() => {
  const handle = document.getElementById("logs-resize");
  if (!handle) return;
  const panel = document.getElementById("service-logs");
  let drag = null;
  const limits = () => {
    const max = Math.max(0, window.innerHeight - 48);
    return { min: Math.min(240, max), max };
  };
  function resize(height) {
    const { min, max } = limits();
    const value = Math.round(Math.max(min, Math.min(max, height)));
    panel.style.setProperty("--logs-panel-height", `${value}px`);
    handle.setAttribute("aria-valuemin", String(min));
    handle.setAttribute("aria-valuemax", String(max));
    handle.setAttribute("aria-valuenow", String(value));
    const output = document.getElementById("logs-output");
    const follow = document.getElementById("logs-follow").checked;
    setLogScrollPosition(output, follow ? output.scrollHeight : output.scrollTop);
  }
  handle.addEventListener("pointerdown", (event) => {
    if (event.button !== 0 || panel.classList.contains("logs-fullscreen")) return;
    event.preventDefault();
    handle.focus();
    drag = { id: event.pointerId, y: event.clientY, height: panel.getBoundingClientRect().height };
    handle.setPointerCapture(event.pointerId);
  });
  handle.addEventListener("pointermove", (event) => {
    if (!drag || drag.id !== event.pointerId || !panel.open
        || panel.classList.contains("logs-fullscreen")) return;
    resize(drag.height + drag.y - event.clientY);
  });
  function stopDrag() {
    const id = drag?.id;
    drag = null;
    if (id !== undefined && handle.hasPointerCapture(id)) handle.releasePointerCapture(id);
  }
  for (const name of ["pointerup", "pointercancel", "lostpointercapture"]) {
    handle.addEventListener(name, stopDrag);
  }
  panel.addEventListener("close", stopDrag);
  handle.addEventListener("keydown", (event) => {
    if (panel.classList.contains("logs-fullscreen")) return;
    const height = panel.getBoundingClientRect().height;
    const { min, max } = limits();
    const values = { ArrowUp: height + 24, ArrowDown: height - 24, Home: min, End: max };
    if (!(event.key in values)) return;
    event.preventDefault();
    resize(values[event.key]);
  });
  handle.addEventListener("focus", () => resize(panel.getBoundingClientRect().height));
  window.addEventListener("resize", () => {
    if (panel.open && !panel.classList.contains("logs-fullscreen")) {
      resize(panel.getBoundingClientRect().height);
    }
  });
})();

function setLogsFullscreen(fullscreen) {
  const panel = document.getElementById("service-logs");
  panel.classList.toggle("logs-fullscreen", fullscreen);
  const button = document.getElementById("logs-fullscreen");
  button.setAttribute("aria-pressed", String(fullscreen));
  button.querySelector("[data-logs-expand]").hidden = fullscreen;
  button.querySelector("[data-logs-restore]").hidden = !fullscreen;
  document.getElementById("logs-fullscreen-label").textContent =
    fullscreen ? "Restore" : "Full screen";
}

document.getElementById("logs-fullscreen")?.addEventListener("click", () => {
  const panel = document.getElementById("service-logs");
  setLogsFullscreen(!panel.classList.contains("logs-fullscreen"));
});

document.addEventListener("keydown", (event) => {
  const panel = document.getElementById("service-logs");
  if (event.key !== "Escape" || !panel?.open || document.querySelector("dialog:modal")) return;
  event.preventDefault();
  if (panel.classList.contains("logs-fullscreen")) setLogsFullscreen(false);
  else panel.close();
});

document.getElementById("service-logs")?.addEventListener("close", () => {
  stopLogPolling();
  setLogsFullscreen(false);
});


// Keep dismissed job versions hidden across all htmx swaps without hiding later failures.
const dismissedControlFailures = new Set();
let dismissedControlFailureStyle = null;
const dismissedControlFailureKey = "psmux-dismissed-control-failures";
const validControlFailureKey = value => typeof value === "string"
  && /^\d+:(?:\d+|[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})$/.test(value);
try {
  const saved = JSON.parse(localStorage.getItem(dismissedControlFailureKey) || "[]");
  if (Array.isArray(saved)) saved.filter(validControlFailureKey)
    .forEach(value => dismissedControlFailures.add(value));
} catch { /* Storage may be unavailable or contain an invalid value. */ }

function renderDismissedControlFailures() {
  if (!dismissedControlFailures.size) return;
  if (!dismissedControlFailureStyle) {
    dismissedControlFailureStyle = document.createElement("style");
    document.head.append(dismissedControlFailureStyle);
  }
  dismissedControlFailureStyle.textContent = [...dismissedControlFailures]
    .map(value => `[data-control-failure="${value}"] { display: none !important; }`).join("\n");
}

renderDismissedControlFailures();
document.addEventListener("click", (event) => {
  const button = event.target.closest("[data-dismiss-control-failure]");
  const failure = button?.closest("[data-control-failure]");
  const key = failure?.dataset.controlFailure;
  if (!validControlFailureKey(key)) return;
  dismissedControlFailures.add(key);
  try {
    localStorage.setItem(dismissedControlFailureKey, JSON.stringify([...dismissedControlFailures]));
  } catch { /* Dismissal still works for this page when storage is blocked. */ }
  // The selector also applies before a replacement fragment can paint.
  renderDismissedControlFailures();
  const card = failure.closest("[data-service-card]");
  card?.querySelector("[data-service-control] form button:not(:disabled)")?.focus();
});

// Versioned swaps keep older status requests from undoing an accepted control action.
const pendingServiceControls = new Set();
const serviceControlRequests = new WeakMap();

function allowControlSwap(event, incoming, current) {
  if (!incoming || !current) return;
  const sessionVersion = current.querySelector?.(".session-badge")?.dataset?.jobVersion || 0;
  const oldVersion = Math.max(Number(current.dataset.jobVersion || 0), Number(sessionVersion));
  const newVersion = Number(incoming.dataset.jobVersion || 0);
  const controlsId = current.id.replace(
    /^service-(?:control-feedback|session|status)-/, "service-controls-");
  const pending = pendingServiceControls.has(controlsId);
  if (newVersion < oldVersion || (pending && newVersion <= oldVersion)) {
    event.detail.shouldSwap = false;
  }
}

document.addEventListener("htmx:oobBeforeSwap", (event) => {
  const current = event.detail.target;
  allowControlSwap(event, event.detail.fragment?.firstElementChild, current);
});

document.addEventListener("htmx:beforeSwap", (event) => {
  const current = event.detail.target;
  if (!current?.hasAttribute("data-service-control") || event.detail.xhr.status >= 400) return;
  const parsed = new DOMParser().parseFromString(event.detail.serverResponse, "text/html");
  allowControlSwap(event, parsed.getElementById(current.id), current);
});

document.addEventListener("htmx:beforeRequest", (event) => {
  const form = event.detail.elt;
  if (!form.matches("form[hx-post]")) return;
  const controls = form.closest("[data-service-control]");
  if (!controls) return;
  if (pendingServiceControls.has(controls.id)) { event.preventDefault(); return; }
  pendingServiceControls.add(controls.id);
  const xhr = event.detail.xhr;
  serviceControlRequests.set(xhr, controls.id);
  // Also clean up when the originating form and all its ancestors have been replaced.
  xhr.addEventListener("loadend", () => {
    finishControlRequest(xhr, xhr.status === 0 || xhr.status >= 400);
  }, { once: true });
  controls.querySelectorAll("button").forEach(button => { button.disabled = true; });
  const feedback = document.getElementById(
    `service-control-feedback-${controls.dataset.serviceControl}`);
  const error = feedback.querySelector("[data-control-error]");
  error.classList.add("hidden");
});

function finishControlRequest(xhr, failed) {
  const controlsId = serviceControlRequests.get(xhr);
  if (!controlsId) return;
  serviceControlRequests.delete(xhr);
  pendingServiceControls.delete(controlsId);
  const controls = document.getElementById(controlsId);
  if (failed && controls) {
    const feedback = document.getElementById(
      `service-control-feedback-${controls.dataset.serviceControl}`);
    const error = feedback.querySelector("[data-control-error]");
    error.textContent = "Unable to confirm the action. Checking service status…";
    error.classList.remove("hidden");
    // Do not retry a mutation: its response may have been lost after it was accepted.
    htmx.ajax("GET", `/services/${controls.dataset.serviceControl}/control/state`, {
      target: controls, swap: "outerHTML",
    });
  }
}

document.addEventListener("htmx:afterRequest", (event) => {
  const xhr = event.detail.xhr;
  // htmx can dispatch this event from a surviving ancestor instead of the removed form.
  finishControlRequest(xhr, event.detail.failed || xhr?.status === 0);
});
