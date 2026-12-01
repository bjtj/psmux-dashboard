// The server pushes HTML status fragments; mutations remain CSRF-protected HTTP POSTs.
(() => {
  if (!document.getElementById("service-list")) return;
  let socket = null;
  let retryTimer = null;
  let watchdog = null;
  let attempt = 0;
  let stopped = false;
  let connected = false;

  function connectionState(ready) {
    if (connected !== ready) logConnectionState(ready);
    connected = ready;
    const status = document.getElementById("service-stream-status");
    if (status) {
      status.textContent = ready ? "" : "Reconnecting to live status…";
      status.classList.toggle("hidden", ready);
    }
    if (!ready) document.querySelectorAll("[data-service-control] button")
      .forEach(button => { button.disabled = true; });
  }

  function armWatchdog(current) {
    clearTimeout(watchdog);
    watchdog = setTimeout(() => {
      if (socket === current) current.close();
    }, 45000);
  }

  function retry() {
    if (stopped || retryTimer !== null) return;
    const delay = Math.min(30000, 1000 * 2 ** Math.min(attempt++, 5));
    retryTimer = setTimeout(() => { retryTimer = null; connect(); }, delay);
  }

  async function checkSession(current) {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 5000);
    try {
      const response = await fetch("/service-stream/auth", {
        cache: "no-store", credentials: "same-origin", signal: controller.signal,
      });
      if (socket !== current || stopped) return;
      if (response.status === 401) {
        stopped = true;
        window.location.assign("/login");
        return;
      }
    } catch { /* Retry once the server or network becomes available. */ }
    finally { clearTimeout(timeout); }
    if (socket === current) retry();
  }

  function connect() {
    if (stopped || !document.getElementById("service-list")) return;
    connectionState(false);
    const url = new URL("/service-stream", window.location.href);
    url.protocol = url.protocol === "https:" ? "wss:" : "ws:";
    let current;
    try { current = new WebSocket(url); } catch { retry(); return; }
    socket = current;
    armWatchdog(current);
    current.onopen = () => {
      if (socket === current && !stopped) current.send(logSubscriptionMessage());
    };
    current.onmessage = event => {
      if (socket !== current || stopped) return;
      armWatchdog(current);
      if (event.data === "heartbeat") return;
      if (event.data.startsWith("log:")) { receiveServiceLogs(event.data); return; }
      const target = document.getElementById("service-list");
      if (!target) return;
      htmx.swap(target, event.data, { swapStyle: "none" });
      connectionState(true);
      attempt = 0;
    };
    current.onerror = () => current.close();
    current.onclose = event => {
      if (socket !== current || stopped) return;
      clearTimeout(watchdog);
      connectionState(false);
      if (event.code === 1008) {
        stopped = true;
        window.location.assign("/login");
      } else checkSession(current);
    };
  }

  document.addEventListener("htmx:afterSwap", event => {
    if (event.detail.target?.id !== "service-list" || !event.detail.xhr) return;
    connectionState(connected);
    if (socket?.readyState === WebSocket.OPEN) socket.send("refresh");
  });
  document.addEventListener("service-log-subscription", () => {
    if (socket?.readyState === WebSocket.OPEN) socket.send(logSubscriptionMessage());
  });
  window.addEventListener("pagehide", () => {
    stopped = true;
    clearTimeout(retryTimer);
    clearTimeout(watchdog);
    retryTimer = null;
    socket?.close();
  });
  window.addEventListener("pageshow", event => {
    if (event.persisted) { stopped = false; connect(); }
  });
  connect();
})();
