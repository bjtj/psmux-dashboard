const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

test('pending actions disable all buttons and stale swaps cannot unlock them', () => {
  const handlers = {};
  const buttons = [{ disabled: false }, { disabled: false }, { disabled: false }];
  const error = { classList: { add() {}, remove() {} } };
  const feedback = { querySelector: () => error };
  const current = {
    id: 'service-controls-1', dataset: { jobVersion: '2', serviceControl: '1' },
    querySelectorAll: () => buttons, querySelector: () => error,
  };
  const form = {
    matches: () => true, closest: () => current,
    getAttribute: () => '#service-controls-1',
  };
  const xhr = { status: 202, addEventListener() {} };
  const requests = [];
  const context = vm.createContext({
    document: {
      addEventListener: (name, callback) => { handlers[name] = callback; },
      getElementById: id => id === 'service-control-feedback-1' ? feedback : current,
    },
    htmx: { ajax: (...args) => requests.push(args) },
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('// Versioned swaps')), context);
  handlers['htmx:beforeRequest']({ detail: { elt: form, xhr } });
  assert.ok(buttons.every(button => button.disabled));
  let prevented = false;
  handlers['htmx:beforeRequest']({
    detail: { elt: form, xhr }, preventDefault: () => { prevented = true; },
  });
  assert.equal(prevented, true);
  function swap(version) {
    const event = { detail: {
      shouldSwap: true, target: current,
      fragment: { firstElementChild: { dataset: { jobVersion: String(version) } } },
    } };
    handlers['htmx:oobBeforeSwap'](event);
    return event.detail.shouldSwap;
  }
  assert.equal(swap(2), false, 'old poll cannot undo immediate request disabling');
  assert.equal(swap(3), true, 'accepted action can replace controls');
  current.dataset.jobVersion = '3';
  handlers['htmx:afterRequest']({ detail: { elt: form, xhr, failed: false } });
  assert.equal(swap(2), false, 'late poll cannot replace newer server state');
  assert.equal(swap(4), true, 'completion can restore normal control rules');
  const delayedStatus = { detail: {
    shouldSwap: true,
    target: {
      id: 'service-status-1', dataset: { jobVersion: '2' },
      querySelector: () => ({ dataset: { jobVersion: '3' } }),
    },
    fragment: { firstElementChild: { dataset: { jobVersion: '2' } } },
  } };
  handlers['htmx:oobBeforeSwap'](delayedStatus);
  assert.equal(delayedStatus.detail.shouldSwap, false,
    'an older status poll cannot overwrite the newly swapped progress badge');
  handlers['htmx:beforeRequest']({ detail: { elt: form, xhr } });
  handlers['htmx:afterRequest']({ detail: { elt: form, xhr, failed: true } });
  assert.equal(requests.length, 1);
  assert.equal(requests[0][0], 'GET', 'lost responses must never retry the mutation');
  assert.equal(requests[0][1], '/services/1/control/state');
  assert.equal(error.textContent, 'Unable to confirm the action. Checking service status…');
});


test('Stop followed by Start works after the form is replaced and on transport failures', () => {
  const handlers = {};
  const controls = {
    id: 'service-controls-1', dataset: { serviceControl: '1' },
    querySelectorAll: () => [{ disabled: false }],
    querySelector: () => ({ classList: { add() {}, remove() {} } }),
  };
  const form = { matches: () => true, closest: () => controls };
  const parent = { matches: () => false };
  const requests = [];
  const context = vm.createContext({
    document: {
      addEventListener: (name, fn) => { handlers[name] = fn; },
      getElementById: () => controls,
    },
    htmx: { ajax: (...args) => requests.push(args) },
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('// Versioned swaps')), context);
  function begin() {
    const xhr = { status: 202, addEventListener: (_, fn) => { xhr.loadend = fn; } };
    let blocked = false;
    handlers['htmx:beforeRequest']({
      detail: { elt: form, xhr }, preventDefault() { blocked = true; },
    });
    return { xhr, blocked };
  }
  const stop = begin();
  assert.equal(stop.blocked, false);
  handlers['htmx:afterRequest']({ detail: { elt: parent, xhr: stop.xhr, failed: false } });
  const start = begin();
  assert.equal(start.blocked, false, 'a new action is accepted after the removed form completes');
  stop.xhr.loadend();
  assert.equal(begin().blocked, true, 'late completion of Stop must not unlock the newer Start');
  start.xhr.loadend();
  for (const status of [0, 500]) {
    const action = begin();
    assert.equal(action.blocked, false);
    action.xhr.status = status;
    action.xhr.loadend();
    action.xhr.loadend();
  }
  assert.equal(requests.length, 2, 'failed and aborted requests trigger one lookup each');
  assert.ok(requests.every(request => request[0] === 'GET'));
  assert.equal(begin().blocked, false, 'transport failures do not leave the service locked');
});

test('confirmation uses the requested action label and icon', () => {
  const handlers = {};
  const elements = {
    'confirm-message': {}, 'confirm-submit-label': {},
    'confirm-action': { showModal() {}, addEventListener() {} },
    'confirm-submit': { addEventListener() {} },
  };
  const icon = { setAttribute(_, value) { this.href = value; } };
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  const nextSection = source.indexOf('  if (event.target.closest("[data-edit-service]"))');
  const end = source.lastIndexOf('document.addEventListener("click"', nextSection);
  vm.runInNewContext(source.slice(source.indexOf('// One shared'), end), {
    document: {
      getElementById: id => elements[id], querySelector: () => icon,
      addEventListener: (name, fn) => { handlers[name] = fn; },
    },
  });
  for (const [label, glyph] of [['Stop', 'square'], ['Restart', 'rotate-cw']]) {
    let prevented = false;
    const form = {
      dataset: { controlLabel: label, confirm: `${label} service demo?` }, matches: () => true,
      querySelector: () => ({ getAttribute: () => `/icons.svg#${glyph}` }),
    };
    handlers['htmx:confirm']({ detail: { elt: form }, preventDefault() { prevented = true; } });
    assert.equal(prevented, true);
    assert.equal(elements['confirm-submit-label'].textContent, label);
    assert.equal(icon.href, `/icons.svg#${glyph}`);
  }
});

// Radio events are delegated so newly swapped settings forms work immediately.
test('stop mode radios preserve input space and command drafts in both forms', () => {
  const handlers = {};
  const inputs = {
    'stop-command': { value: 'exit', disabled: true },
    'edit-stop-command': { value: 'stop-server', disabled: false },
  };
  const context = vm.createContext({ document: {
    addEventListener: (name, callback) => { handlers[name] = callback; },
    getElementById: (id) => {
      assert.ok(inputs[id], 'mode changes only access the existing input');
      return inputs[id];
    },
  } });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  const start = source.indexOf('document.addEventListener("change"');
  vm.runInContext(source.slice(start, source.indexOf('// One shared', start)), context);
  for (const prefix of ['', 'edit-']) {
    const input = inputs[`${prefix}stop-command`];
    const draft = input.value;
    for (const value of ['command', 'interrupt', 'command']) {
      handlers.change({ target: { name: 'stop_mode', id: `${prefix}stop-mode-${value}`, value } });
      assert.equal(input.disabled, value !== 'command');
      assert.equal(input.required, value === 'command');
      assert.equal(input.value, draft);
    }
  }
});
