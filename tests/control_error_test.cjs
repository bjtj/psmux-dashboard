const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

test('dismissal survives replacement fragments but does not hide other jobs or services', () => {
  let click;
  const styles = [];
  let focused = 0;
  const context = vm.createContext({ document: {
    addEventListener(name, fn) { click = fn; },
    createElement(tag) { assert.equal(tag, 'style'); return { textContent: '' }; },
    head: { append(style) { styles.push(style); } },
  } });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('// Keep dismissed job versions'),
    source.indexOf('// Versioned swaps')), context);
  const fragment = key => ({
    dataset: { controlFailure: key },
    closest: () => ({ querySelector: () => ({ focus() { focused++; } }) }),
  });
  const dismiss = error => click({ target: { closest: () => ({ closest: () => error }) } });
  const hidden = error => styles.some(style => style.textContent.includes(
    `[data-control-failure="${error.dataset.controlFailure}"] { display: none !important; }`));
  dismiss(fragment('4:6'));
  assert.equal(hidden(fragment('4:6')), true, 'the same error stays hidden after a poll');
  assert.equal(hidden(fragment('4:8')), false, 'a later failed action remains visible');
  assert.equal(hidden(fragment('3:6')), false, 'another service remains unaffected');
  dismiss(fragment('4:8'));
  assert.equal(hidden(fragment('4:6')), true, 'a delayed older fragment remains hidden');
  assert.equal(hidden(fragment('4:8')), true);
  assert.equal(styles.length, 1);
  assert.equal(focused, 2);
  const before = styles[0].textContent;
  dismiss(fragment('4:8"] body {display:none}'));
  assert.equal(styles[0].textContent, before, 'invalid keys cannot inject CSS');
});

test('stored dismissals survive reload without hiding a new job after a server restart', () => {
  const saved = new Map();
  const oldKey = '4:11111111-1111-4111-8111-111111111111';
  const newKey = '4:22222222-2222-4222-8222-222222222222';
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  function load(storage) {
    let click;
    const styles = [];
    const context = vm.createContext({ localStorage: storage, document: {
      addEventListener(name, fn) { click = fn; },
      createElement: () => ({ textContent: '' }),
      head: { append(style) { styles.push(style); } },
    } });
    vm.runInContext(source.slice(source.indexOf('// Keep dismissed job versions'),
      source.indexOf('// Versioned swaps')), context);
    return {
      hidden: key => styles.some(style => style.textContent.includes(`"${key}"`)),
      dismiss(key) {
        const failure = { dataset: { controlFailure: key }, closest: () => null };
        click({ target: { closest: () => ({ closest: () => failure }) } });
      },
    };
  }
  const storage = { getItem: key => saved.get(key), setItem: (key, value) => saved.set(key, value) };
  load(storage).dismiss(oldKey);
  const reloaded = load(storage);
  assert.equal(reloaded.hidden(oldKey), true);
  assert.equal(reloaded.hidden(newKey), false);
  saved.set('psmux-dismissed-control-failures', '{bad json');
  assert.equal(load(storage).hidden(oldKey), false);
  const blocked = load({ getItem() { throw Error(); }, setItem() { throw Error(); } });
  blocked.dismiss(newKey);
  assert.equal(blocked.hidden(newKey), true);
});
