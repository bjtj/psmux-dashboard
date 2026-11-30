const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

function setup(clipboard, fallbackResult = true) {
  let click;
  let open;
  let fallback = 0;
  const field = { value: '', focus() {}, select() {} };
  const status = { textContent: '' };
  const elements = {
    'attach-command': field, 'attach-copy-status': status,
    'attach-service-name': {}, 'service-attach': {},
    'attach-copy': { addEventListener(name, fn) { click = fn; } },
  };
  const context = vm.createContext({
    navigator: { clipboard }, openSideDrawer() {},
    document: {
      getElementById: id => elements[id],
      addEventListener(name, fn) { open = fn; },
      execCommand(name) { assert.equal(name, 'copy'); fallback++; return fallbackResult; },
    },
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('// Attach commands'),
    source.indexOf('// Assign filesystem')), context);
  open({ target: { closest: () => ({
    dataset: { serviceAttach: "& 'psmux' -L 'team' attach -t 'svc-4'", serviceName: '<test>' },
  }) } });
  return { click, field, status, elements, fallback: () => fallback };
}

test('copies the exact attach command with the Clipboard API', async () => {
  let copied;
  const ui = setup({ writeText: async value => { copied = value; } });
  await ui.click();
  assert.equal(copied, ui.field.value);
  assert.equal(ui.elements['attach-service-name'].textContent, '<test>');
  assert.equal(ui.status.textContent, 'Copied.');
  assert.equal(ui.fallback(), 0);
});

test('LAN HTTP and denied permissions fall back to selection-based copying', async () => {
  for (const clipboard of [undefined, { writeText: async () => { throw Error('Denied'); } }]) {
    const ui = setup(clipboard);
    await ui.click();
    assert.equal(ui.fallback(), 1);
    assert.equal(ui.status.textContent, 'Copied.');
  }
});

test('copy failure is reported without losing the selectable command', async () => {
  const ui = setup(undefined, false);
  const command = ui.field.value;
  await ui.click();
  assert.match(ui.status.textContent, /Copy failed/);
  assert.equal(ui.field.value, command);
});
