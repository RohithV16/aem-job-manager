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
  const empty = document.createElement('p');
  empty.className = 'config-lookup-empty';
  empty.setAttribute('role', 'status');
  empty.hidden = true;
  root.appendChild(empty);
  if (count) count.textContent = `${total} keys`;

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
      const previous = (scrollWrapper || table).previousElementSibling;
      const heading = previous?.querySelector?.('h2') || (previous?.tagName === 'H2' ? previous : null);
      const headingBlock = heading?.closest('.sl-heading-wrapper') || heading;
      if (headingBlock) headingBlock.classList.toggle('config-section-empty', Boolean(query) && visibleRows === 0);
    }
    if (count) count.textContent = query ? `${visibleTotal} of ${total} keys` : `${total} keys`;
    if (reset) reset.hidden = !query;
    empty.hidden = !(query && visibleTotal === 0);
    if (!empty.hidden) {
      empty.textContent = `No keys match "${query}". Clear the filter to see all ${total} keys.`;
    }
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
