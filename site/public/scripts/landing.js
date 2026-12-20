(function () {
  const themeStorageKey = 'starlight-theme';
  const root = document.documentElement;
  const themeToggle = document.querySelector('[data-theme-toggle]');
  const themeMeta = document.getElementById('ajm-theme-color');

  function preferredTheme() {
    return window.matchMedia('(prefers-color-scheme: light)').matches ? 'light' : 'dark';
  }

  function storedTheme() {
    try {
      if (localStorage.getItem(themeStorageKey) === 'light') return 'light';
      if (localStorage.getItem(themeStorageKey) === 'dark') return 'dark';
    } catch (error) {
      // Ignore storage failures; fall back to the system preference.
    }
    return preferredTheme();
  }

  function applyTheme(theme, persist) {
    const next = theme === 'light' ? 'light' : 'dark';
    root.dataset.theme = next;
    if (themeMeta) themeMeta.setAttribute('content', next === 'light' ? '#E7EEE7' : '#0B1B17');
    if (themeToggle) {
      const label = next === 'dark' ? 'Switch to light theme' : 'Switch to dark theme';
      themeToggle.setAttribute('aria-label', label);
      themeToggle.setAttribute('title', label);
    }
    if (persist) {
      try {
        localStorage.setItem(themeStorageKey, next);
      } catch (error) {
        // Ignore storage failures; the in-page theme still changes.
      }
    }
  }

  applyTheme(root.dataset.theme || storedTheme(), false);

  if (themeToggle) {
    themeToggle.addEventListener('click', () => {
      applyTheme(root.dataset.theme === 'dark' ? 'light' : 'dark', true);
    });
  }

  window.matchMedia('(prefers-color-scheme: light)').addEventListener('change', () => {
    let saved = '';
    try {
      saved = localStorage.getItem(themeStorageKey) || '';
    } catch (error) {
      saved = '';
    }
    if (saved !== 'light' && saved !== 'dark') applyTheme(preferredTheme(), false);
  });

  // In-page search modal backed by Pagefind (no redirect to /docs/).
  const searchTrigger = document.querySelector('[data-open-search]');
  const searchDialog = document.getElementById('ajm-landing-search');
  if (searchTrigger && searchDialog) {
    const shortcut = searchTrigger.querySelector('[data-search-kbd]');
    if (shortcut && !/Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      shortcut.textContent = 'Ctrl K';
    }

    const searchInput = searchDialog.querySelector('[data-search-input]');
    const searchStatus = searchDialog.querySelector('[data-search-status]');
    const searchResults = searchDialog.querySelector('[data-search-results]');
    const closeBtn = searchDialog.querySelector('[data-close-search]');
    const pagefindUrl = searchDialog.getAttribute('data-pagefind-url') || '/pagefind/pagefind.js';
    const docsUrl = searchDialog.getAttribute('data-docs-url') || '/docs/';
    let pagefindPromise = null;
    let searchSeq = 0;
    let debounceTimer = null;

    const loadPagefind = () => {
      if (!pagefindPromise) {
        pagefindPromise = import(pagefindUrl)
          .then(async (mod) => {
            if (typeof mod.init === 'function') await mod.init();
            return mod;
          })
          .catch(() => null);
      }
      return pagefindPromise;
    };

    const openSearch = () => {
      if (typeof searchDialog.showModal === 'function') {
        if (!searchDialog.open) searchDialog.showModal();
      } else {
        searchDialog.setAttribute('open', '');
      }
      loadPagefind();
      if (searchInput) {
        searchInput.focus();
        searchInput.select();
      }
    };

    const closeSearch = () => {
      if (typeof searchDialog.close === 'function' && searchDialog.open) {
        searchDialog.close();
      } else {
        searchDialog.removeAttribute('open');
      }
    };

    const runSearch = async (query) => {
      const seq = ++searchSeq;
      const trimmed = query.trim();
      if (!searchResults || !searchStatus) return;
      if (!trimmed) {
        searchResults.innerHTML = '';
        searchStatus.textContent = 'Type to search all documentation pages.';
        return;
      }
      searchStatus.textContent = 'Searching…';
      const pf = await loadPagefind();
      if (seq !== searchSeq) return;
      if (!pf) {
        searchResults.innerHTML = '';
        searchStatus.innerHTML = `Search index is built with <code>npm run build</code>. <a href="${docsUrl}">Browse docs</a>.`;
        return;
      }
      const response = await pf.search(trimmed);
      if (seq !== searchSeq) return;
      const items = await Promise.all(response.results.slice(0, 12).map((item) => item.data()));
      if (seq !== searchSeq) return;
      if (!items.length) {
        searchResults.innerHTML = '';
        searchStatus.textContent = `No results for "${trimmed}".`;
        return;
      }
      searchStatus.textContent = `${response.results.length} result${response.results.length === 1 ? '' : 's'}${response.results.length > 12 ? ' (showing top 12)' : ''}`;
      searchResults.innerHTML = '';
      for (const item of items) {
        const li = document.createElement('li');
        const link = document.createElement('a');
        link.href = item.url;
        const title = document.createElement('strong');
        title.textContent = (item.meta && item.meta.title) || item.url;
        const excerpt = document.createElement('span');
        excerpt.innerHTML = item.excerpt || '';
        link.append(title, excerpt);
        link.addEventListener('click', () => closeSearch());
        li.appendChild(link);
        searchResults.appendChild(li);
      }
    };

    searchTrigger.addEventListener('click', openSearch);
    if (closeBtn) closeBtn.addEventListener('click', closeSearch);
    searchDialog.addEventListener('click', (event) => {
      if (event.target === searchDialog) closeSearch();
    });
    if (searchInput) {
      searchInput.addEventListener('input', () => {
        window.clearTimeout(debounceTimer);
        debounceTimer = window.setTimeout(() => runSearch(searchInput.value), 120);
      });
    }

    document.addEventListener('keydown', (event) => {
      if ((event.metaKey || event.ctrlKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        if (searchDialog.open) {
          closeSearch();
        } else {
          openSearch();
        }
      }
    });
  }

  // Landing mobile nav: show edge fades only when the link row actually overflows.
  const nav = document.querySelector('.landing-nav');
  if (nav) {
    const updateNavEdges = () => {
      const maxScroll = nav.scrollWidth - nav.clientWidth;
      const overflowing = maxScroll > 1;
      nav.classList.toggle('can-scroll-left', overflowing && nav.scrollLeft > 1);
      nav.classList.toggle('can-scroll-right', overflowing && nav.scrollLeft < maxScroll - 1);
    };
    nav.addEventListener('scroll', updateNavEdges, { passive: true });
    window.addEventListener('resize', updateNavEdges);
    updateNavEdges();
  }

  // Copy quick-install / Maven snippets using the shared clipboard helper.
  const copyText = window.ajmCopyText;
  const announce = window.ajmAnnounce;
  if (typeof copyText === 'function') {
    document.querySelectorAll('[data-copy-text]').forEach((button) => {
      button.addEventListener('click', async () => {
        const label = button.querySelector('[data-copy-label]');
        const value = button.getAttribute('data-copy-text') || '';
        const original = label ? label.textContent : '';
        const successMessage = button.getAttribute('data-copy-announce') || 'Copied to clipboard';
        try {
          const copied = await copyText(value);
          if (!copied) throw new Error('Clipboard unavailable');
          button.classList.add('is-copied');
          if (label) label.textContent = 'Copied';
          if (typeof announce === 'function') announce(successMessage);
          window.setTimeout(() => {
            button.classList.remove('is-copied');
            if (label) label.textContent = original;
          }, 1800);
        } catch (error) {
          if (label) label.textContent = 'Copy failed';
          if (typeof announce === 'function') announce('Copy failed');
          window.setTimeout(() => {
            if (label) label.textContent = original;
          }, 1800);
        }
      });
    });
  }
})();
