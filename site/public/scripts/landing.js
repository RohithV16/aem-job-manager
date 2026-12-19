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

  // Search shortcut: mirror the docs search affordance and send the shortcut to the docs search UI.
  const searchLink = document.querySelector('.landing-search');
  if (searchLink) {
    const shortcut = searchLink.querySelector('[data-search-kbd]');
    if (shortcut && !/Mac|iPhone|iPad|iPod/i.test(navigator.platform || navigator.userAgent)) {
      shortcut.textContent = 'Ctrl K';
    }
    document.addEventListener('keydown', (event) => {
      if ((event.metaKey || event.ctrlKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'k') {
        event.preventDefault();
        const target = searchLink.getAttribute('href');
        if (target) window.location.assign(target);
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
