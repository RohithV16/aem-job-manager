(function () {
  const themeStorageKey = 'starlight-theme';
  const root = document.documentElement;
  const themeToggle = document.querySelector('[data-theme-toggle]');
  const themeMeta = document.getElementById('ajm-theme-color');
  const isMac = /Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent);
  const copyShortcut = isMac ? '⌘C' : 'Ctrl+C';
  const themeOrder = ['auto', 'light', 'dark'];
  const themeLabels = {
    auto: 'Auto (system)',
    light: 'Light',
    dark: 'Dark',
  };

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
    return 'auto';
  }

  function applyTheme(mode, persist) {
    const nextMode = themeOrder.includes(mode) ? mode : 'auto';
    const next = nextMode === 'auto' ? preferredTheme() : nextMode;
    root.dataset.theme = next;
    root.dataset.themeMode = nextMode;
    if (themeMeta) themeMeta.setAttribute('content', next === 'light' ? '#E7EEE7' : '#0B1B17');
    if (themeToggle) {
      const nextModeName = themeOrder[(themeOrder.indexOf(nextMode) + 1) % themeOrder.length];
      const label = `Theme: ${themeLabels[nextMode]} — switch to ${themeLabels[nextModeName]}`;
      themeToggle.setAttribute('aria-label', label);
      themeToggle.setAttribute('title', label);
      const modeLabel = themeToggle.querySelector('[data-theme-label]');
      if (modeLabel) modeLabel.textContent = nextMode === 'auto' ? 'Auto' : themeLabels[nextMode];
    }
    if (persist) {
      try {
        if (nextMode === 'auto') localStorage.removeItem(themeStorageKey);
        else localStorage.setItem(themeStorageKey, nextMode);
      } catch (error) {
        // Ignore storage failures; the in-page theme still changes.
      }
    }
  }

  applyTheme(root.dataset.themeMode || storedTheme(), false);

  if (themeToggle) {
    themeToggle.addEventListener('click', () => {
      const current = root.dataset.themeMode || storedTheme();
      applyTheme(themeOrder[(themeOrder.indexOf(current) + 1) % themeOrder.length], true);
    });
  }

  window.matchMedia('(prefers-color-scheme: light)').addEventListener('change', () => {
    const mode = storedTheme();
    root.dataset.themeMode = mode;
    if (mode === 'auto') applyTheme('auto', false);
  });

  // Starlight's ThemeSelect on docs pages also writes `data-theme` and the shared storage key.
  // Keep this page's theme-mode state synchronized when it changes outside landing.js.
  if ('MutationObserver' in window) {
    new MutationObserver(() => {
      const mode = storedTheme();
      if (root.dataset.themeMode !== mode) {
        root.dataset.themeMode = mode;
        applyTheme(mode, false);
    }
    }).observe(root, { attributes: true, attributeFilter: ['data-theme'] });
  }

  // In-page search modal backed by Pagefind (no redirect to /docs/).
  const searchTrigger = document.querySelector('[data-open-search]');
  const searchDialog = document.getElementById('ajm-landing-search');
  if (searchTrigger && searchDialog) {
    const shortcut = searchTrigger.querySelector('[data-search-kbd]');
    if (shortcut && !isMac) shortcut.textContent = 'Ctrl K';

    const searchInput = searchDialog.querySelector('[data-search-input]');
    const searchStatus = searchDialog.querySelector('[data-search-status]');
    const searchResults = searchDialog.querySelector('[data-search-results]');
    const closeBtn = searchDialog.querySelector('[data-close-search]');
    const pagefindUrl = searchDialog.getAttribute('data-pagefind-url') || '/pagefind/pagefind.js';
    const rawDocsUrl = searchDialog.getAttribute('data-docs-url') || '/docs/';
    const docsUrl = (() => {
      try {
        const parsed = new URL(rawDocsUrl, window.location.origin);
        return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? parsed.href : '/docs/';
      } catch (error) {
        return '/docs/';
      }
    })();
    let pagefindPromise = null;
    let searchSeq = 0;
    let debounceTimer = null;
    let activeIndex = -1;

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

    const setActive = (index) => {
      if (!searchResults) return;
      const links = Array.from(searchResults.querySelectorAll('a'));
      if (!links.length) return;
      activeIndex = (index + links.length) % links.length;
      links.forEach((link, i) => {
        link.classList.toggle('is-active', i === activeIndex);
        link.setAttribute('aria-selected', String(i === activeIndex));
      });
      links[activeIndex].scrollIntoView({ block: 'nearest' });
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
      if (searchInput) {
        searchInput.setAttribute('aria-expanded', 'false');
        searchInput.setAttribute('aria-activedescendant', '');
      }
    };

    const runSearch = async (query) => {
      const seq = ++searchSeq;
      const trimmed = query.trim();
      activeIndex = -1;
      if (searchInput) {
        searchInput.setAttribute('aria-activedescendant', '');
        searchInput.setAttribute('aria-expanded', 'false');
      }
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
        const link = document.createElement('a');
        link.href = docsUrl;
        link.textContent = 'Browse the docs';
        searchStatus.replaceChildren('Search is temporarily unavailable. ', link, '.');
        return;
      }
      const response = await pf.search(trimmed);
      if (seq !== searchSeq) return;
      const items = await Promise.all(response.results.slice(0, 12).map((item) => item.data()));
      if (seq !== searchSeq) return;
      if (!items.length) {
        searchResults.innerHTML = '';
        const code = document.createElement('code');
        code.textContent = 'readOnlyMode';
        const link = document.createElement('a');
        link.href = docsUrl;
        link.textContent = 'browse all docs';
        searchStatus.replaceChildren(
          `No results for "${trimmed}" — try a key like `,
          code,
          ' or ',
          link,
          '.'
        );
        return;
      }
      searchStatus.textContent = `${response.results.length} result${response.results.length === 1 ? '' : 's'}${response.results.length > 12 ? ' (showing top 12)' : ''} · ↑↓ to choose, Enter to open`;
      searchResults.innerHTML = '';
      for (const item of items) {
        const li = document.createElement('li');
        li.setAttribute('role', 'presentation');
        const link = document.createElement('a');
        link.id = `ajm-search-result-${searchResults.children.length}`;
        link.setAttribute('role', 'option');
        link.setAttribute('aria-selected', 'false');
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
      if (searchInput) searchInput.setAttribute('aria-expanded', 'true');
    };

    searchTrigger.addEventListener('click', openSearch);
    if (closeBtn) closeBtn.addEventListener('click', closeSearch);
    searchDialog.addEventListener('click', (event) => {
      if (event.target === searchDialog) closeSearch();
    });
    // Native Esc dismissal closes the dialog without invoking closeSearch().
    searchDialog.addEventListener('close', () => {
      if (searchInput) {
        searchInput.setAttribute('aria-expanded', 'false');
        searchInput.setAttribute('aria-activedescendant', '');
      }
      if (searchTrigger) searchTrigger.setAttribute('aria-expanded', 'false');
    });
    if (searchInput) {
      searchInput.addEventListener('input', () => {
        window.clearTimeout(debounceTimer);
        debounceTimer = window.setTimeout(() => runSearch(searchInput.value), 120);
      });
      searchInput.addEventListener('keydown', (event) => {
        const links = Array.from(searchResults ? searchResults.querySelectorAll('a') : []);
        if (!links.length) return;
        if (event.key === 'ArrowDown') {
          event.preventDefault();
          setActive(activeIndex + 1);
          if (searchInput) searchInput.setAttribute('aria-activedescendant', links[activeIndex].id);
        } else if (event.key === 'ArrowUp') {
          event.preventDefault();
          setActive(activeIndex - 1);
          if (searchInput) searchInput.setAttribute('aria-activedescendant', links[activeIndex].id);
        } else if (event.key === 'Enter' && activeIndex >= 0) {
          event.preventDefault();
          links[activeIndex].click();
        }
      });
    }

    document.addEventListener('keydown', (event) => {
      if ((event.metaKey || event.ctrlKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        if (searchDialog.open) closeSearch();
        else openSearch();
      }
    });
  }

  // Keep anchor jumps below the sticky header at every viewport width.
  const landingHeader = document.querySelector('.landing-top');
  if (landingHeader) {
    const syncHeaderHeight = () => {
      root.style.setProperty('--landing-header-height', `${Math.ceil(landingHeader.getBoundingClientRect().height)}px`);
    };
    syncHeaderHeight();
    if ('ResizeObserver' in window) new ResizeObserver(syncHeaderHeight).observe(landingHeader);
    else window.addEventListener('resize', syncHeaderHeight);
  }

  // Landing mobile nav: show edge fades only when the link row actually overflows.
  const nav = document.querySelector('.landing-nav');
  if (nav) {
    const updateNavEdges = () => {
      const maxScroll = nav.scrollWidth - nav.clientWidth;
      const overflowing = maxScroll > 1 && getComputedStyle(nav).overflowX !== 'visible';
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
  const copyFallback = window.ajmCopyFallback;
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
          const selected = typeof copyFallback === 'function' ? copyFallback(button) : false;
          const recovery = selected ? `Select & press ${copyShortcut}` : 'Copy failed';
          const message = selected
            ? `Clipboard access was blocked. The command is selected — press ${copyShortcut} to copy.`
            : 'Copy failed. Select the command manually to copy.';
          if (label) label.textContent = recovery;
          if (typeof announce === 'function') announce(message);
          window.setTimeout(() => {
            if (label) label.textContent = original;
          }, 4000);
        }
      });
    });
  }
})();
