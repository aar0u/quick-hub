// Single keys, because browsers already use Ctrl/Alt + number for their own tabs.
const tabActions = {};
document.querySelectorAll('.nav-links a').forEach((tab, index) => {
  tab.title = `Shortcut: ${index + 1}`;
  tabActions[index + 1] = () => tab.click();
});

// `pageActions` maps a lowercase key name to the page's own handler.
export function registerShortcuts(pageActions) {
  const actions = { ...tabActions, ...pageActions };
  document.addEventListener('keydown', (event) => {
    if (event.ctrlKey || event.altKey || event.metaKey || event.repeat || event.isComposing) return;

    if (event.target.matches('textarea')) {
      if (event.key === 'Escape') event.target.blur();
      return;
    }

    const action = actions[event.key.toLowerCase()];
    if (!action) return;
    event.preventDefault();
    action();
  });
}
