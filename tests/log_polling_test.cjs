const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

test('logs remain text and polling stops when the modal closes', async () => {
  const elements = {
    'service-logs': { open: true, addEventListener() {} },
    'logs-status': {},
    'logs-output': { textContent: '', scrollTop: 10, scrollHeight: 100 },
    'logs-follow': { checked: false },
  };
  const timers = new Map();
  let nextTimer = 0;
  let resolveResponse;
  const context = vm.createContext({
    document: { getElementById: id => elements[id], addEventListener() {} },
    AbortController,
    setTimeout: (fn, delay) => { timers.set(++nextTimer, { fn, delay }); return nextTimer; },
    clearTimeout: id => timers.delete(id),
    fetch: () => new Promise(resolve => { resolveResponse = resolve; }),
  });
  const source = fs.readFileSync('resources/public/app.js', 'utf8');
  vm.runInContext(source.slice(source.indexOf('let logTimer =')), context);
  const request = vm.runInContext('refreshServiceLogs("/logs", 0)', context);
  resolveResponse({ ok: true, headers: new Map(), text: async () => '<script>test</script>' });
  await request;
  assert.equal(elements['logs-output'].textContent, '<script>test</script>');
  assert.equal(elements['logs-output'].scrollTop, 10);
  assert.deepEqual([...timers.values()].map(item => item.delay), [2000]);
  const pending = vm.runInContext('refreshServiceLogs("/logs", 0)', context);
  elements['service-logs'].open = false;
  vm.runInContext('stopLogPolling()', context);
  resolveResponse({ ok: true, headers: new Map(), text: async () => 'stale response' });
  await pending;
  assert.equal(elements['logs-output'].textContent, '<script>test</script>');
  assert.equal(timers.size, 0);
});
