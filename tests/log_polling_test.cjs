const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

test('log pushes remain text and stale subscriptions cannot update the panel', () => {
  const elements = {
    'service-logs': { open: true, addEventListener() {} },
    'logs-status': {},
    'logs-output': { textContent: '', scrollTop: 10, scrollHeight: 100, addEventListener() {} },
    'logs-follow': { checked: false, addEventListener() {} },
  };
  let subscriptions = 0;
  const context = vm.createContext({
    document: {
      getElementById: id => elements[id], addEventListener() {},
      dispatchEvent() { subscriptions++; },
    }, Event,
  });
  vm.runInContext(fs.readFileSync('resources/public/ansi.js', 'utf8'), context);
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('let logSubscription =')), context);
  vm.runInContext('logSubscription = "1"', context);
  vm.runInContext('receiveServiceLogs("log:0:1\\ndata\\n<script>test</script>")',
    context);
  assert.equal(elements['logs-output'].textContent, '<script>test</script>');
  assert.equal(elements['logs-output'].scrollTop, 10);
  vm.runInContext('stopLogStream(); logSubscription = "2"', context);
  vm.runInContext('receiveServiceLogs("log:0:1\\ndata\\nstale response")', context);
  assert.equal(elements['logs-output'].textContent, '<script>test</script>');
  vm.runInContext('receiveServiceLogs("log:1:2\\ndata\\nnew service")', context);
  assert.equal(elements['logs-output'].textContent, 'new service');
  elements['service-logs'].open = false;
  vm.runInContext('receiveServiceLogs("log:1:2\\ndata\\nclosed")', context);
  assert.equal(elements['logs-output'].textContent, 'new service');
  vm.runInContext('stopLogStream()', context);
  assert.equal(vm.runInContext('logSubscriptionMessage()', context), 'logs:stop');
  assert.equal(subscriptions, 2);
});

test('streaming preserves manual scrolling and resumes follow at the bottom', async () => {
  const listeners = {};
  let top = 800;
  const output = {
    textContent: 'logs', scrollHeight: 1000, clientHeight: 200,
    get scrollTop() { return top; },
    set scrollTop(value) { top = Math.max(0, Math.min(value, this.scrollHeight - 200)); },
    addEventListener(name, handler) { listeners[name] = handler; },
  };
  const follow = {
    checked: true,
    addEventListener(name, handler) { listeners[name] = handler; },
  };
  const elements = {
    'logs-output': output, 'logs-follow': follow, 'logs-status': {},
    'service-logs': { open: true, addEventListener() {} },
  };
  const context = vm.createContext({
    document: { getElementById: id => elements[id], addEventListener() {} },
    AbortController, setTimeout() {}, clearTimeout() {},
    fetch: async () => ({ ok: true, headers: new Map(), text: async () => 'updated logs' }),
  });
  vm.runInContext(fs.readFileSync('resources/public/ansi.js', 'utf8'), context);
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('let logSubscription =')), context);
  vm.runInContext('logSubscription = "1"', context);
  const scroll = () => listeners.scroll({ currentTarget: output });
  output.scrollTop = 400;
  scroll();
  assert.equal(follow.checked, false);
  await vm.runInContext('receiveServiceLogs("log:0:1\\ndata\\nupdated logs")', context);
  scroll();
  assert.equal(output.scrollTop, 400);
  assert.equal(follow.checked, false);
  output.scrollTop = 799.5;
  scroll();
  assert.equal(follow.checked, true);
  output.scrollHeight = 1200;
  await vm.runInContext('receiveServiceLogs("log:0:1\\ndata\\nupdated logs")', context);
  scroll();
  assert.equal(output.scrollTop, 1000);
  assert.equal(follow.checked, true);
  follow.checked = false;
  await vm.runInContext('receiveServiceLogs("log:0:1\\ndata\\nupdated logs")', context);
  scroll();
  assert.equal(follow.checked, false);
  output.scrollTop = 300;
  scroll();
  follow.checked = true;
  listeners.change({ currentTarget: follow });
  assert.equal(output.scrollTop, 1000);
  scroll();
  assert.equal(follow.checked, true);
});

test('panel resizing clamps height, preserves follow, and stops after capture is lost', () => {
  const handlers = {};
  const attributes = {};
  let height = 400;
  let capture = null;
  let fullscreen = false;
  const handle = {
    addEventListener(name, handler) { handlers[name] = handler; },
    setAttribute(name, value) { attributes[name] = value; },
    focus() {},
    setPointerCapture(id) { capture = id; },
    hasPointerCapture: id => capture === id,
    releasePointerCapture() { capture = null; },
  };
  const panel = {
    open: true,
    classList: { contains: () => fullscreen },
    getBoundingClientRect: () => ({ height }),
    style: { setProperty(name, value) { height = parseFloat(value); } },
    addEventListener(name, handler) { handlers[name] = handler; },
  };
  const output = { scrollTop: 50, scrollHeight: 1000 };
  const follow = { checked: false };
  const elements = {
    'logs-resize': handle, 'service-logs': panel, 'logs-output': output, 'logs-follow': follow,
  };
  const viewport = {
    innerHeight: 900,
    addEventListener(name, handler) { handlers[name] = handler; },
  };
  const context = vm.createContext({
    document: { getElementById: id => elements[id] }, window: viewport,
    setLogScrollPosition(element, top) { element.scrollTop = top; },
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('// Pointer capture'),
    source.indexOf('function setLogsFullscreen')), context);
  const pointer = (y, button = 0) => ({
    button, pointerId: 1, clientY: y, preventDefault() {},
  });
  handlers.pointerdown(pointer(500, 2));
  assert.equal(capture, null);
  handlers.pointerdown(pointer(500));
  handlers.pointermove(pointer(350));
  assert.equal(height, 550);
  assert.equal(output.scrollTop, 50);
  handlers.pointermove(pointer(1000));
  assert.equal(height, 240);
  follow.checked = true;
  handlers.pointermove(pointer(-500));
  assert.equal(height, 852);
  assert.equal(attributes['aria-valuenow'], '852');
  assert.equal(output.scrollTop, 1000);
  handlers.lostpointercapture();
  handlers.pointermove(pointer(500));
  assert.equal(height, 852);
  fullscreen = true;
  handlers.pointerdown(pointer(500));
  assert.equal(capture, null);
  fullscreen = false;
  handlers.keydown({ key: 'ArrowDown', preventDefault() {} });
  assert.equal(height, 828);
  viewport.innerHeight = 500;
  handlers.resize();
  assert.equal(height, 452);
  handlers.pointerdown(pointer(100));
  handlers.close();
  assert.equal(capture, null);
  handlers.pointermove(pointer(200));
  assert.equal(height, 452);
});

test('fullscreen preserves logs and Escape restores before closing the panel', () => {
  const listeners = {};
  let stopped = 0;
  const classes = new Set();
  const expand = {};
  const restore = {};
  const panel = {
    open: true,
    classList: {
      toggle(name, enabled) { if (enabled) classes.add(name); else classes.delete(name); },
      contains: name => classes.has(name),
    },
    addEventListener(name, handler) { listeners[name] = handler; },
    close() { this.open = false; listeners.close(); },
  };
  const button = {
    addEventListener(name, handler) { listeners[name] = handler; },
    setAttribute(name, value) { this[name] = value; },
    querySelector: selector => selector === '[data-logs-expand]' ? expand : restore,
  };
  const output = { textContent: 'Existing logs', scrollTop: 42 };
  const elements = {
    'service-logs': panel,
    'logs-fullscreen': button,
    'logs-fullscreen-label': {},
    'logs-output': output,
  };
  let modalOpen = false;
  const context = vm.createContext({
    document: {
      getElementById: id => elements[id],
      querySelector: () => modalOpen,
      addEventListener(name, handler) { listeners[name] = handler; },
    },
    stopLogStream() { stopped++; },
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('function setLogsFullscreen'),
    source.indexOf('// Keep dismissed job versions')), context);
  listeners.click();
  assert.equal(button['aria-pressed'], 'true');
  assert.equal(expand.hidden, true);
  assert.equal(restore.hidden, false);
  assert.equal(elements['logs-fullscreen-label'].textContent, 'Restore');
  const escape = { key: 'Escape', preventDefault() {} };
  modalOpen = true;
  listeners.keydown(escape);
  assert.equal(classes.has('logs-fullscreen'), true);
  modalOpen = false;
  listeners.keydown(escape);
  assert.equal(panel.open, true);
  assert.equal(button['aria-pressed'], 'false');
  assert.deepEqual(output, { textContent: 'Existing logs', scrollTop: 42 });
  listeners.keydown(escape);
  assert.equal(panel.open, false);
  assert.equal(stopped, 1);
  panel.open = true;
  listeners.click();
  assert.equal(classes.has('logs-fullscreen'), true);
  panel.close();
  assert.equal(stopped, 2);
  panel.open = true;
  assert.equal(classes.has('logs-fullscreen'), false);
  assert.equal(button['aria-pressed'], 'false');
  assert.equal(elements['logs-fullscreen-label'].textContent, 'Full screen');
  assert.equal(expand.hidden, false);
  assert.equal(restore.hidden, true);
});
