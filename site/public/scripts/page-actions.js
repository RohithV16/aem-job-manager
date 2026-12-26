(function () {
  const copyText = window.ajmCopyText;
  const announce = window.ajmAnnounce;
  const buttons = document.querySelectorAll('[data-copy-page]');

  buttons.forEach((button) => {
    button.addEventListener('click', async () => {
      const url = button.getAttribute('data-copy-page');
      const label = button.querySelector('[data-copy-label]');
      if (!url || typeof copyText !== 'function') return;
      if (button.dataset.copyFailed === 'true') {
        window.open(url, '_blank', 'noopener');
        return;
      }
      const original = label ? label.textContent : '';
      try {
        const response = await fetch(url, { headers: { Accept: 'text/markdown, text/plain;q=0.9' } });
        if (!response.ok) throw new Error(`Copy failed: ${response.status}`);
        const text = await response.text();
        const copied = await copyText(text);
        if (!copied) throw new Error('Copy failed: clipboard unavailable');
        button.classList.add('is-copied');
        if (label) label.textContent = 'Copied';
        if (typeof announce === 'function') announce('Page Markdown copied to clipboard');
        window.setTimeout(() => {
          button.classList.remove('is-copied');
          if (label) label.textContent = original;
        }, 1800);
      } catch (error) {
        button.dataset.copyFailed = 'true';
        if (label) label.textContent = 'Open Markdown';
        if (typeof announce === 'function') announce('Clipboard unavailable. Activate again to open the Markdown source.');
        window.setTimeout(() => {
          delete button.dataset.copyFailed;
          if (label) label.textContent = original;
        }, 4000);
      }
    });
  });
})();
