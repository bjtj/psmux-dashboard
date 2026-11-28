const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const source = fs.readFileSync('resources/public/theme.js', 'utf8');

function setup(saved, dark = false, blocked = false) {
  const events = {};
  const storageEvents = {};
  const root = { dataset: {}, style: {} };
  const values = new Map([['psmux-dashboard.appearance', saved]]);
  const use = {
    href: '/vendor/lucide/icons.svg?v=123#sun',
    getAttribute() { return this.href; },
    setAttribute(_, value) { this.href = value; },
  };
  const button = {
    querySelector: () => use, setAttribute(key, value) { this[key] = value; },
    addEventListener: (name, callback) => { events[`button:${name}`] = callback; },
  };
  const inputs = ['light', 'dark', 'system'].map(value => ({ value, matches: () => true }));
  const dialog = {
    open: false, showModal() { this.open = true; },
    close() { this.open = false; events['dialog:close'](); },
    addEventListener: (name, callback) => { events[`dialog:${name}`] = callback; },
  };
  const form = {
    querySelector: () => inputs.find(input => input.checked),
    addEventListener: (name, callback) => { events[`form:${name}`] = callback; },
  };
  const elements = { 'appearance-button': button, appearance: dialog, 'appearance-form': form };
  const media = { matches: dark, addEventListener: (_, callback) => { media.change = callback; } };
  let ready = false;
  vm.runInNewContext(source, {
    window: {
      matchMedia: () => media,
      addEventListener: (name, callback) => { storageEvents[name] = callback; },
    },
    document: {
      documentElement: root,
      getElementById: id => ready ? elements[id] : null,
      querySelectorAll: () => ready ? inputs : [],
      addEventListener: (name, callback) => { events[name] = callback; },
    },
    localStorage: {
      getItem: key => { if (blocked) throw Error('Blocked'); return values.get(key); },
      setItem: (key, value) => { if (blocked) throw Error('Blocked'); values.set(key, value); },
    },
  });
  return {
    root, values, use, button, media, storageEvents, inputs, dialog,
    ready() { ready = true; events.DOMContentLoaded(); },
    open() { events['button:click'](); },
    select(mode) { inputs.forEach(input => { input.checked = input.value === mode; }); },
    apply() { events['form:submit']({ preventDefault() {} }); },
  };
}

test('saved theme applies before DOM ready and updates icon and accessible label', () => {
  const page = setup('dark');
  assert.equal(page.root.dataset.theme, 'dark');
  assert.equal(page.root.style.colorScheme, 'dark');
  page.ready();
  assert.equal(page.use.href, '/vendor/lucide/icons.svg?v=123#moon');
  assert.equal(page.button['aria-label'], 'Appearance: Dark');
  assert.ok(page.inputs.find(input => input.value === 'dark').checked);
  page.select('light');
  page.apply();
  assert.equal(page.root.dataset.theme, 'emerald');
  assert.equal(page.values.get('psmux-dashboard.appearance'), 'light');
  page.media.matches = true;
  page.media.change();
  assert.equal(page.root.dataset.theme, 'emerald', 'explicit choice ignores system changes');
});

test('system mode follows live OS changes and choices synchronize across tabs', () => {
  const page = setup('system', true);
  page.ready();
  assert.equal(page.root.dataset.theme, 'dark');
  assert.ok(page.use.href.endsWith('#monitor'));
  page.media.matches = false;
  page.media.change();
  assert.equal(page.root.dataset.theme, 'emerald');
  page.storageEvents.storage({ key: 'psmux-dashboard.appearance', newValue: 'dark' });
  assert.equal(page.root.dataset.theme, 'dark');
  assert.ok(page.use.href.endsWith('#moon'));
  page.storageEvents.storage({ key: null, newValue: null });
  assert.equal(page.root.dataset.theme, 'emerald');
});

test('invalid preferences default to Light and blocked storage does not prevent switching', () => {
  for (const value of [null, 'invalid', '__proto__']) {
    assert.equal(setup(value, true).root.dataset.theme, 'emerald');
  }
  const page = setup('dark', true, true);
  page.ready();
  assert.equal(page.root.dataset.theme, 'emerald');
  page.select('system');
  page.apply();
  assert.equal(page.root.dataset.theme, 'dark');
  assert.ok(page.use.href.endsWith('#monitor'));
});


test('draft selection changes neither the page nor storage until Apply', () => {
  const page = setup('light');
  page.ready();
  page.open();
  page.select('dark');
  assert.equal(page.root.dataset.theme, 'emerald');
  assert.equal(page.values.get('psmux-dashboard.appearance'), 'light');
  assert.ok(page.use.href.endsWith('#sun'));
  page.apply();
  assert.equal(page.root.dataset.theme, 'dark');
  assert.equal(page.values.get('psmux-dashboard.appearance'), 'dark');
  assert.equal(page.dialog.open, false);
});

test('all modal dismissals discard selection and reopening restores the applied mode', () => {
  const page = setup('dark');
  page.ready();
  for (const reason of ['Cancel', 'Close', 'backdrop', 'Escape']) {
    page.open();
    page.select('light');
    page.dialog.close();
    page.open();
    assert.equal(page.root.dataset.theme, 'dark', reason);
    assert.equal(page.values.get('psmux-dashboard.appearance'), 'dark', reason);
    assert.ok(page.inputs.find(input => input.value === 'dark').checked, reason);
  }
});

test('OS changes update applied System mode without overwriting an uncommitted selection', () => {
  const page = setup('system', false);
  page.ready();
  page.open();
  page.select('light');
  page.media.matches = true;
  page.media.change();
  assert.equal(page.root.dataset.theme, 'dark');
  assert.ok(page.inputs.find(input => input.value === 'light').checked);
  page.apply();
  assert.equal(page.root.dataset.theme, 'emerald');
  assert.equal(page.values.get('psmux-dashboard.appearance'), 'light');
});
