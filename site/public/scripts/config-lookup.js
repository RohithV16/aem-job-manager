(function () {
  const root = document.querySelector('.config-lookup');
  if (!root) return;
  const input = root.querySelector('[data-config-filter]');
  const count = root.querySelector('[data-config-count]');
  const reset = root.querySelector('[data-config-reset]');
  if (!input) return;

  const tables = Array.from(document.querySelectorAll('.sl-markdown-content table')).filter((table) =>
    table.querySelector('code.config-key')
  );
  if (!tables.length) return;

  const keyCodes = Array.from(document.querySelectorAll('.sl-markdown-content code.config-key'));
  const total = keyCodes.length;
  count.textContent = `${total} keys`;

  function apply() {
    const query = input.value.trim().toLowerCase();
    let visibleTotal = 0;
    for (const table of tables) {
      const rows = Array.from(table.querySelectorAll('tbody tr')).filter((row) => row.querySelector('code.config-key'));
      let visibleRows = 0;
      for (const row of rows) {
        const key = row.querySelector('code.config-key');
        const haystack = `${key.textContent} ${row.textContent}`.toLowerCase();
        const match = !query || haystack.includes(query);
        row.hidden = !match;
        if (match) {
          visibleRows += 1;
          visibleTotal += 1;
        }
      }
      table.hidden = visibleRows === 0;
      const scrollWrapper = table.closest('.table-scroll');
      if (scrollWrapper) scrollWrapper.hidden = visibleRows === 0;
      const heading = (scrollWrapper || table).previousElementSibling;
      if (heading && heading.tagName === 'H2') heading.classList.toggle('config-section-empty', Boolean(query) && visibleRows === 0);
    }
    count.textContent = query ? `${visibleTotal} of ${total} keys` : `${total} keys`;
    reset.hidden = !query;
  }

  input.addEventListener('input', apply);
  reset?.addEventListener('click', () => {
    input.value = '';
    input.focus();
    apply();
  });
  input.addEventListener('keydown', (event) => {
    if (event.key === 'Escape') {
      input.value = '';
      apply();
    }
  });
  apply();
})();
