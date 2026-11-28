// Run before CSS loads so the first painted frame uses the selected theme.
(() => {
  const storageKey = "psmux-dashboard.appearance";
  const modes = { light: ["Light", "sun"], dark: ["Dark", "moon"], system: ["System", "monitor"] };
  const validMode = value => Object.hasOwn(modes, value) ? value : "light";
  const systemTheme = window.matchMedia("(prefers-color-scheme: dark)");
  let mode = "light";
  try {
    mode = validMode(localStorage.getItem(storageKey));
  } catch { /* Storage may be blocked. */ }

  function applyTheme() {
    const dark = mode === "dark" || (mode === "system" && systemTheme.matches);
    document.documentElement.dataset.theme = dark ? "dark" : "emerald";
    document.documentElement.style.colorScheme = dark ? "dark" : "light";
    const button = document.getElementById("appearance-button");
    if (button) {
      const [label, icon] = modes[mode];
      button.title = `Appearance: ${label}`;
      button.setAttribute("aria-label", button.title);
      const use = button.querySelector("use");
      use.setAttribute("href", `${use.getAttribute("href").split("#")[0]}#${icon}`);
    }
  }

  function resetSelection() {
    document.querySelectorAll("[data-appearance]").forEach(input => {
      input.checked = input.value === mode;
    });
  }

  applyTheme();
  document.addEventListener("DOMContentLoaded", () => {
    applyTheme();
    resetSelection();
    const dialog = document.getElementById("appearance");
    const form = document.getElementById("appearance-form");
    document.getElementById("appearance-button").addEventListener("click", () => {
      resetSelection();
      dialog.showModal();
    });
    // Cancel, Close, backdrop dismissal, and Escape all discard the draft selection.
    dialog.addEventListener("close", resetSelection);
    form.addEventListener("submit", event => {
      event.preventDefault();
      mode = validMode(form.querySelector("[data-appearance]:checked")?.value);
      try { localStorage.setItem(storageKey, mode); } catch { /* Still apply for this page. */ }
      applyTheme();
      dialog.close();
    });
  });
  systemTheme.addEventListener("change", () => {
    if (mode === "system") applyTheme();
  });
  window.addEventListener("storage", event => {
    if (event.key !== storageKey && event.key !== null) return;
    mode = validMode(event.newValue);
    applyTheme();
  });
})();
