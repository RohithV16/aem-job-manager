(function () {
  const content = document.querySelector('.sl-markdown-content');
  const heading = document.querySelector('h1');
  if (!content || !heading || heading.textContent.trim() !== '404') return;
  if (content.querySelector('.ajm-404-recovery')) return;

  const sitemap = document.querySelector('link[rel="sitemap"]')?.getAttribute('href') || '';
  const base = sitemap.replace(/sitemap-index\.xml$/, '')
    || window.location.pathname.replace(/404(?:\.html|\/)?$/, '');
  const docsBase = `${base.replace(/\/$/, '')}/docs/`;
  const links = [
    { label: 'Back to Docs home', href: docsBase, primary: true },
    { label: 'Install', href: `${docsBase}getting-started/install/` },
    { label: 'Configuration', href: `${docsBase}getting-started/configuration/` },
    { label: 'HTTP API', href: `${docsBase}reference/api/` },
  ];

  const box = document.createElement('div');
  box.className = 'ajm-404-recovery';
  const head = document.createElement('p');
  head.className = 'ajm-404-title mono';
  head.textContent = 'Recovery · Documentation index';
  box.appendChild(head);

  const actions = document.createElement('div');
  actions.className = 'ajm-404-actions';
  for (const item of links) {
    const a = document.createElement('a');
    a.href = item.href;
    a.textContent = item.label;
    if (item.primary) a.className = 'ajm-404-primary';
    actions.appendChild(a);
  }
  box.appendChild(actions);
  content.appendChild(box);
})();
