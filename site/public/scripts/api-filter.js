(function () {
  const bar = document.querySelector('.api-filter-bar');
  if (!bar || typeof bar.querySelectorAll !== 'function') return;
  const chips = Array.from(bar.querySelectorAll('[data-api-filter]'));
  const cards = Array.from(document.querySelectorAll('.api-card[data-api-group]'));
  const groups = Array.from(document.querySelectorAll('.api-group[data-api-group]'));
  const status = document.querySelector('[data-api-filter-status]');
  if (!chips.length || !cards.length) return;

  function apply(filter) {
    let visible = 0;
    for (const card of cards) {
      const group = card.getAttribute('data-api-group') || '';
      const show = filter === 'all'
        || (filter === 'other' ? !['reads', 'writes'].includes(group) : group === filter);
      card.hidden = !show;
      if (show) visible += 1;
    }
    for (const group of groups) {
      const id = group.getAttribute('data-api-group');
      group.hidden = !Array.from(group.querySelectorAll('.api-card')).some((card) => !card.hidden);
    }
    for (const chip of chips) {
      chip.setAttribute('aria-pressed', String(chip.getAttribute('data-api-filter') === filter));
    }
    if (status) status.textContent = `Showing ${visible} of ${cards.length} endpoints.`;
  }

  for (const chip of chips) {
    chip.addEventListener('click', () => apply(chip.getAttribute('data-api-filter') || 'all'));
  }
  apply('all');
})();
