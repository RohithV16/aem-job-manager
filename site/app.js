/* AEM Job Manager site — one small script: theme toggle + section highlighting.
   No dependencies, no build step, no network calls, no storage beyond the chosen theme. */
(function () {
  'use strict';

  var root = document.documentElement;
  var KEY = 'ajm-site-theme';
  var mq = window.matchMedia('(prefers-color-scheme: dark)');

  function currentTheme() {
    var set = root.getAttribute('data-theme');
    if (set === 'light' || set === 'dark') return set;
    return mq.matches ? 'dark' : 'light';
  }

  var toggle = document.querySelector('[data-theme-toggle]');
  if (toggle) {
    var label = toggle.querySelector('[data-theme-label]');

    var sync = function () {
      var next = currentTheme() === 'dark' ? 'light' : 'dark';
      var word = next.charAt(0).toUpperCase() + next.slice(1);
      toggle.setAttribute('aria-label', 'Switch to ' + next + ' theme');
      toggle.setAttribute('title', 'Switch to ' + next + ' theme');
      if (label) label.textContent = word;
    };

    toggle.addEventListener('click', function () {
      var next = currentTheme() === 'dark' ? 'light' : 'dark';
      root.setAttribute('data-theme', next);
      try { localStorage.setItem(KEY, next); } catch (e) { /* storage blocked */ }
      sync();
    });

    if (mq.addEventListener) mq.addEventListener('change', sync);
    else if (mq.addListener) mq.addListener(sync);
    sync();
  }

  /* Mark the section in view in the header nav. */
  var pairs = Array.prototype.slice.call(document.querySelectorAll('.nav a[href^="#"]'))
    .map(function (link) {
      return { link: link, section: document.querySelector(link.getAttribute('href')) };
    })
    .filter(function (pair) { return pair.section; });

  if ('IntersectionObserver' in window && pairs.length) {
    var spy = new IntersectionObserver(function (entries) {
      entries.forEach(function (entry) {
        if (!entry.isIntersecting) return;
        pairs.forEach(function (pair) {
          if (pair.section === entry.target) pair.link.setAttribute('aria-current', 'true');
          else pair.link.removeAttribute('aria-current');
        });
      });
    }, { rootMargin: '-45% 0px -50% 0px' });
    pairs.forEach(function (pair) { spy.observe(pair.section); });
  }
})();
