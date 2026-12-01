const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

function setup(authStatus = 204) {
  const sockets = [];
  const swaps = [];
  const logs = [];
  const timers = new Map();
  const handlers = {};
  const button = { disabled: false };
  const status = { textContent: '', classList: { toggle() {} } };
  const target = { id: 'service-list' };
  const redirects = [];
  let nextTimer = 0;
  let probes = 0;
  class Socket {
    static OPEN = 1;
    constructor(url) { this.url = String(url); this.readyState = 1; sockets.push(this); }
    close() { this.readyState = 3; this.onclose?.({ code: 1006 }); }
    send(value) { this.sent = value; }
  }
  const context = vm.createContext({
    WebSocket: Socket, URL, AbortController,
    logConnectionState() {}, logSubscriptionMessage: () => 'logs:2:3',
    receiveServiceLogs: message => logs.push(message),
    setTimeout(fn, delay) { const id = ++nextTimer; timers.set(id, { fn, delay }); return id; },
    clearTimeout: id => timers.delete(id),
    fetch: async () => { probes++; return { status: authStatus }; },
    htmx: { swap: (...args) => swaps.push(args) },
    document: {
      getElementById: id => id === 'service-list' ? target : status,
      querySelectorAll: () => [button],
      addEventListener(name, fn) { handlers[name] = fn; },
    },
    window: {
      location: { href: 'https://dashboard.test/', assign: url => redirects.push(url) },
      addEventListener(name, fn) { handlers[name] = fn; },
    },
  });
  vm.runInContext(fs.readFileSync('resources/public/service-stream.js', 'utf8'), context);
  return { sockets, swaps, logs, timers, handlers, button, status, redirects,
    probes: () => probes };
}

test('WebSocket delivers HTML fragments without periodic HTTP status requests', () => {
  const ui = setup();
  assert.equal(ui.sockets[0].url, 'wss://dashboard.test/service-stream');
  assert.equal(ui.button.disabled, true);
  ui.sockets[0].onmessage({ data: '<div hx-swap-oob="outerHTML">status</div>' });
  assert.equal(ui.swaps.length, 1);
  assert.equal(ui.swaps[0][2].swapStyle, 'none');
  assert.equal(ui.status.textContent, '');
  ui.sockets[0].onmessage({ data: 'heartbeat' });
  assert.equal(ui.swaps.length, 1);
  assert.equal(ui.probes(), 0);
  ui.handlers['htmx:afterSwap']({ detail: { target: { id: 'service-list' } } });
  assert.equal(ui.sockets[0].sent, undefined, 'Push swaps must not request another push');
  ui.handlers['htmx:afterSwap']({ detail: { target: { id: 'service-list' }, xhr: {} } });
  assert.equal(ui.sockets[0].sent, 'refresh');
});

test('disconnect reconnects, ignores stale sockets and cleans up on page exit', async () => {
  const ui = setup();
  const first = ui.sockets[0];
  first.close();
  await new Promise(setImmediate);
  assert.equal(ui.probes(), 1);
  const retry = [...ui.timers.values()].find(timer => timer.delay === 1000);
  assert.ok(retry);
  retry.fn();
  assert.equal(ui.sockets.length, 2);
  first.onmessage({ data: 'stale' });
  assert.equal(ui.swaps.length, 0);
  ui.sockets[1].onmessage({ data: 'fresh' });
  assert.equal(ui.swaps.length, 1);
  ui.handlers.pagehide();
  const count = ui.sockets.length;
  ui.sockets[1].onmessage({ data: 'after close' });
  assert.equal(ui.swaps.length, 1);
  ui.handlers.pageshow({ persisted: true });
  assert.equal(ui.sockets.length, count + 1);
});

test('expired sessions return to login and watchdog detects silent disconnects', async () => {
  const ui = setup(401);
  [...ui.timers.values()].find(timer => timer.delay === 45000).fn();
  await new Promise(setImmediate);
  assert.deepEqual(ui.redirects, ['/login']);
  assert.equal([...ui.timers.values()].some(timer => timer.delay === 1000), false);
  const revoked = setup();
  revoked.sockets[0].onclose({ code: 1008 });
  assert.deepEqual(revoked.redirects, ['/login']);
});

test('log subscription resumes on reconnect and log frames bypass HTML swaps', () => {
  const ui = setup();
  ui.sockets[0].onopen();
  assert.equal(ui.sockets[0].sent, 'logs:2:3');
  ui.sockets[0].onmessage({ data: 'log:3:2\ndata\n<script>text</script>' });
  assert.equal(ui.swaps.length, 0);
  assert.equal(ui.logs.length, 1);
  ui.handlers['service-log-subscription']();
  assert.equal(ui.sockets[0].sent, 'logs:2:3');
});
