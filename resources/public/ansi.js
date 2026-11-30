// Only SGR styling is interpreted. Log text never becomes HTML or executable links.
const ansiLogCache = new WeakMap();
const ansiPalette = [
  "light-dark(#374151, #9ca3af)", "light-dark(#b91c1c, #f87171)",
  "light-dark(#15803d, #4ade80)", "light-dark(#a16207, #facc15)",
  "light-dark(#1d4ed8, #60a5fa)", "light-dark(#a21caf, #e879f9)",
  "light-dark(#0e7490, #22d3ee)", "light-dark(#4b5563, #d1d5db)",
  "light-dark(#6b7280, #6b7280)", "light-dark(#dc2626, #fca5a5)",
  "light-dark(#16a34a, #86efac)", "light-dark(#ca8a04, #fde047)",
  "light-dark(#2563eb, #93c5fd)", "light-dark(#c026d3, #f0abfc)",
  "light-dark(#0891b2, #67e8f9)", "light-dark(#111827, #f9fafb)",
];

function ansiIndexedColor(index) {
  if (index < 16) return ansiPalette[index];
  if (index >= 232) {
    const gray = 8 + (index - 232) * 10;
    return `rgb(${gray}, ${gray}, ${gray})`;
  }
  const value = index - 16;
  const level = n => n === 0 ? 0 : 55 + n * 40;
  return `rgb(${level(Math.floor(value / 36))}, `
    + `${level(Math.floor(value / 6) % 6)}, ${level(value % 6)})`;
}

function applyAnsiStyle(style, parameters) {
  const codes = parameters.split(";").map(value => value === "" ? 0 : Number(value));
  for (let i = 0; i < codes.length; i++) {
    const code = codes[i];
    if (code === 0) {
      for (const key of Object.keys(style)) delete style[key];
    } else if (code === 1 || code === 22) style.fontWeight = code === 1 ? "bold" : "normal";
    else if (code === 3 || code === 23) style.fontStyle = code === 3 ? "italic" : "normal";
    else if (code === 4 || code === 24) style.textDecoration = code === 4 ? "underline" : "none";
    else if (code === 39) delete style.color;
    else if (code === 49) delete style.backgroundColor;
    else if (code >= 30 && code <= 37) style.color = ansiPalette[code - 30];
    else if (code >= 90 && code <= 97) style.color = ansiPalette[code - 90 + 8];
    else if (code >= 40 && code <= 47) style.backgroundColor = ansiPalette[code - 40];
    else if (code >= 100 && code <= 107) style.backgroundColor = ansiPalette[code - 100 + 8];
    else if (code === 38 || code === 48) {
      const mode = codes[++i];
      const size = mode === 2 ? 3 : mode === 5 ? 1 : 0;
      if (!size) break;
      const values = codes.slice(i + 1, i + 1 + size);
      i += size;
      if (values.length !== size || !values.every(n => Number.isInteger(n) && n >= 0 && n <= 255)) {
        continue;
      }
      style[code === 38 ? "color" : "backgroundColor"] = mode === 2
        ? `rgb(${values.join(", ")})` : ansiIndexedColor(values[0]);
    }
  }
}

function renderAnsiLog(output, text) {
  const cached = ansiLogCache.get(output);
  if (cached?.raw === text && output.textContent === cached.visible) return;
  const style = {};
  const runs = [];
  // Strip OSC (including hyperlinks), CSI commands and unfinished trailing escapes.
  const escapes = new RegExp([
    /\x1b\][^\x07\x1b]*(?:\x07|\x1b\\|$)/.source,
    /\x1b\[[0-?]*[ -/]*[@-~]|\x1b\[[0-?]*[ -/]*$/.source,
    /\x1b[ -/]*[@-Z\\-_]|\x1b$/.source,
  ].join("|"), "g");
  let position = 0;
  const append = value => {
    const clean = value.replace(/[\x00-\x08\x0b-\x1f\x7f]/g, "");
    if (clean) runs.push({ text: clean, style: { ...style } });
  };
  for (const match of text.matchAll(escapes)) {
    append(text.slice(position, match.index));
    if (/^\x1b\[[\d;]*m$/.test(match[0])) applyAnsiStyle(style, match[0].slice(2, -1));
    position = match.index + match[0].length;
  }
  append(text.slice(position));
  const visible = runs.map(run => run.text).join("");
  if (runs.every(run => Object.keys(run.style).length === 0)) output.textContent = visible;
  else {
    const fragment = document.createDocumentFragment();
    for (const run of runs) {
      const span = document.createElement("span");
      span.textContent = run.text;
      Object.assign(span.style, run.style);
      fragment.append(span);
    }
    output.replaceChildren(fragment);
  }
  ansiLogCache.set(output, { raw: text, visible });
}
