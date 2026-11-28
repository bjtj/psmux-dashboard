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

// Keep commands as text and use one drawer across cards and htmx swaps.
document.addEventListener("click", (event) => {
  const button = event.target.closest("[data-service-commands]");
  if (!button) return;
  const drawer = document.getElementById("service-commands");
  document.getElementById("commands-service-name").textContent = button.dataset.serviceName;
  drawer.querySelectorAll("[data-command-value]").forEach((element) => {
    const value = button.dataset[element.dataset.commandValue];
    element.textContent = value?.trim() ? value : "Not configured";
  });
  openSideDrawer(drawer);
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
      // Treat all process output as text, including HTML, terminal escapes, and user input.
      if (output.textContent !== text) output.textContent = text;
      const follow = document.getElementById("logs-follow").checked;
      output.scrollTop = follow ? output.scrollHeight : scroll;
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
  document.getElementById("logs-status").textContent = "Loading logs...";
  openSideDrawer(document.getElementById("service-logs"));
  refreshServiceLogs(button.dataset.serviceLogs, logGeneration);
});

document.getElementById("service-logs")?.addEventListener("close", stopLogPolling);


// Versioned swaps keep older status requests from undoing an accepted control action.
const pendingServiceControls = new Set();
const serviceControlRequests = new WeakMap();

function allowControlSwap(event, incoming, current) {
  if (!incoming || !current) return;
  const oldVersion = Number(current.dataset.jobVersion || 0);
  const newVersion = Number(incoming.dataset.jobVersion || 0);
  const pending = pendingServiceControls.has(current.id);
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
  const error = controls.querySelector("[data-control-error]");
  error.classList.add("hidden");
});

function finishControlRequest(xhr, failed) {
  const controlsId = serviceControlRequests.get(xhr);
  if (!controlsId) return;
  serviceControlRequests.delete(xhr);
  pendingServiceControls.delete(controlsId);
  const controls = document.getElementById(controlsId);
  if (failed && controls) {
    const error = controls.querySelector("[data-control-error]");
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
