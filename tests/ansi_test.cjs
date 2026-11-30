const { test } = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');

function renderer() {
  const output = {
    textContent: '', children: [], swaps: 0,
    replaceChildren(fragment) {
      this.children = fragment.children;
      this.textContent = this.children.map(child => child.textContent).join('');
      this.swaps++;
    },
  };
  const context = vm.createContext({
    output,
    document: {
      createDocumentFragment: () => ({
        children: [], append(child) { this.children.push(child); },
      }),
      createElement(tag) {
        assert.equal(tag, 'span');
        return { style: {}, textContent: '' };
      },
    },
  });
  vm.runInContext(fs.readFileSync('resources/public/ansi.js', 'utf8'), context);
  return { output, render(text) {
    context.input = text;
    vm.runInContext('renderAnsiLog(output, input)', context);
  } };
}

test('ANSI colors and resets style text without interpreting HTML', () => {
  const { output, render } = renderer();
  render('\x1b[1;31;44m<img src=x onerror=alert(1)>\x1b[0m plain');
  assert.equal(output.textContent, '<img src=x onerror=alert(1)> plain');
  assert.equal(output.children[0].style.fontWeight, 'bold');
  assert.match(output.children[0].style.color, /#b91c1c/);
  assert.match(output.children[0].style.backgroundColor, /#1d4ed8/);
  assert.deepEqual(Object.keys(output.children[1].style), []);
});

test('bright, indexed and true colors support independent foreground/background resets', () => {
  const { output, render } = renderer();
  render('\x1b[92mA\x1b[38;5;196;48;2;1;2;3mB\x1b[39mC\x1b[49mD');
  assert.match(output.children[0].style.color, /#86efac/);
  assert.equal(output.children[1].style.color, 'rgb(255, 0, 0)');
  assert.equal(output.children[1].style.backgroundColor, 'rgb(1, 2, 3)');
  assert.equal(output.children[2].style.color, undefined);
  assert.equal(output.children[2].style.backgroundColor, 'rgb(1, 2, 3)');
  assert.deepEqual(Object.keys(output.children[3].style), []);
  render('\x1b[38;5;255mgray\x1b[38;2;999;0;0m invalid');
  assert.equal(output.children[0].style.color, 'rgb(238, 238, 238)');
  assert.equal(output.children[1].style.color, 'rgb(238, 238, 238)');
});

test('terminal commands, links and incomplete escapes cannot execute or leak into output', () => {
  const { output, render } = renderer();
  render('\x1b]8;;javascript:alert(1)\x07link\x1b]8;;\x1b\\\x1b[2J\nend\x1b[31');
  assert.equal(output.textContent, 'link\nend');
  render('plain\ttext\n\x1b]0;window title');
  assert.equal(output.textContent, 'plain\ttext\n');
});

test('identical polls preserve nodes but color changes and reopening render again', () => {
  const { output, render } = renderer();
  render('\x1b[31mtext');
  const first = output.children;
  render('\x1b[31mtext');
  assert.equal(output.children, first);
  render('\x1b[32mtext');
  assert.equal(output.swaps, 2);
  assert.match(output.children[0].style.color, /#15803d/);
  output.textContent = '';
  render('\x1b[32mtext');
  assert.equal(output.swaps, 3);
});
