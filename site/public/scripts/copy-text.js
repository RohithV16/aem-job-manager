(function () {
  let liveRegion;

  function ensureLiveRegion() {
    if (liveRegion && document.body.contains(liveRegion)) return liveRegion;
    liveRegion = document.getElementById('ajm-copy-live');
    if (!liveRegion) {
      liveRegion = document.createElement('div');
      liveRegion.id = 'ajm-copy-live';
      liveRegion.className = 'sr-only';
      liveRegion.setAttribute('role', 'status');
      liveRegion.setAttribute('aria-live', 'polite');
      liveRegion.setAttribute('aria-atomic', 'true');
      document.body.appendChild(liveRegion);
    }
    return liveRegion;
  }

  function announce(message) {
    const region = ensureLiveRegion();
    region.textContent = '';
    window.setTimeout(() => {
      region.textContent = message;
    }, 40);
  }

  async function copyText(text) {
    if (navigator.clipboard && window.isSecureContext && document.hasFocus()) {
      try {
        await navigator.clipboard.writeText(text);
        return true;
      } catch (error) {
        // Fall through to the legacy copy path when clipboard permissions are denied.
      }
    }
    const helper = document.createElement('textarea');
    helper.value = text;
    helper.setAttribute('readonly', '');
    helper.style.position = 'fixed';
    helper.style.top = '-9999px';
    helper.style.opacity = '0';
    document.body.appendChild(helper);
    helper.select();
    let copied = false;
    try {
      copied = document.execCommand('copy');
    } catch (error) {
      copied = false;
    }
    helper.remove();
    return copied;
  }

  function selectCopySource(button) {
    if (!button || typeof button.closest !== 'function') return false;
    const scope = button.closest('.hero-code, .install-card-code') || button.parentElement;
    const code = scope ? scope.querySelector('code, pre') : null;
    if (!code) return false;
    const range = document.createRange();
    range.selectNodeContents(code);
    const selection = window.getSelection();
    if (!selection) return false;
    selection.removeAllRanges();
    selection.addRange(range);
    return true;
  }

  window.ajmCopyText = copyText;
  window.ajmAnnounce = announce;
  window.ajmCopyFallback = selectCopySource;
})();
