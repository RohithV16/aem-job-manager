/*
 * Marks what is actually live in a layout mockup: rows, counters and progress tracks.
 *
 * The five mockups are written independently and do not share class names, so this reads the row's
 * status cell instead of guessing at their markup. Every rule here is about meaning:
 * a pulse means "running now", a slow breathe means "waiting", nothing else moves.
 */
(function () {
  'use strict';

  var STATE_PATTERNS = [
    { state: 'ACTIVE', re: /^(active|running|in progress|processing|executing)$/i },
    { state: 'QUEUED', re: /^(queued|waiting|scheduled|pending)\b/i },
    { state: 'FAILED', re: /^(failed|error|given up|dropped|exhausted)\b/i },
    { state: 'SUCCEEDED', re: /^(succeeded|success|completed|done)\b/i },
    { state: 'STOPPED', re: /^(stopped|stopping|cancelled|canceled)\b/i }
  ];

  function stateOf(cellText) {
    var text = (cellText || '').replace(/\s+/g, ' ').trim();
    for (var i = 0; i < STATE_PATTERNS.length; i++) {
      if (STATE_PATTERNS[i].re.test(text)) { return STATE_PATTERNS[i].state; }
    }
    /* "GIVEN UP" and "DROPPED" are raw states of a FAILED job — they read the same. */
    if (/given up|dropped/i.test(text)) { return 'FAILED'; }
    return null;
  }

  function rowLabel(row) {
    /* The status is the first cell in every mockup; fall back to the row text. */
    var first = row.querySelector('td, th');
    var fromCell = first ? first.textContent : '';
    var state = stateOf(fromCell);
    if (state) { return state; }
    /* Some layouts put a pill inside a later cell. Scan the first two cells only: a topic or a
       result message can contain the word "failed" without the row being failed today. */
    var cells = row.querySelectorAll('td, th');
    for (var i = 0; i < Math.min(2, cells.length); i++) {
      state = stateOf(cells[i].textContent);
      if (state) { return state; }
    }
    return null;
  }

  /**
   * The element that holds the first visible text. A counter is often a flex column (label over
   * number), so inserting the dot into the container stacks it above the label; inserting it into
   * the text's own parent keeps it inline everywhere.
   */
  function textLeaf(node) {
    var walker = document.createTreeWalker(node, NodeFilter.SHOW_TEXT, null);
    var current = walker.nextNode();
    while (current && !current.nodeValue.trim()) { current = walker.nextNode(); }
    return current && current.parentNode ? current.parentNode : node;
  }

  function dot() {
    var span = document.createElement('span');
    span.className = 'ajm-live-dot';
    span.setAttribute('aria-hidden', 'true');
    return span;
  }

  function markRows() {
    var rows = document.querySelectorAll('tbody tr');
    Array.prototype.forEach.call(rows, function (row) {
      if (row.querySelector('th')) { return; }
      var state = rowLabel(row);
      if (!state) { return; }
      row.setAttribute('data-ajm-state', state);
      if (state !== 'ACTIVE' && state !== 'QUEUED') { return; }

      var cell = row.querySelector('td, th');
      if (!cell) { return; }
      if (!cell.querySelector('.ajm-live-dot')) {
        var pill = cell.querySelector('[class*="pill"], [class*="badge"], [class*="status"]');
        var target = pill || cell;
        /* Inside a pill the dot sits with the label; in a bare cell it leads the text. */
        var holder = textLeaf(pill || cell);
        holder.insertBefore(dot(), holder.firstChild);
        if (pill) { pill.classList.add('ajm-live-target'); }
      }
    });
  }

  function markTracks() {
    var rows = document.querySelectorAll('tr[data-ajm-state="ACTIVE"]');
    Array.prototype.forEach.call(rows, function (row) {
      var candidates = row.querySelectorAll(
        '[class*="progress"], [class*="track"], [class*="meter"], [class*="bar"], [role="progressbar"]');
      Array.prototype.forEach.call(candidates, function (node) {
        node.classList.add('ajm-live-track');
        /* A track that already has a width is determinate: the sweep must not imply more than it knows. */
        if (node.querySelector('[style*="width"]')) {
          node.classList.add('ajm-live-track--solid');
        }
      });
    });
  }

  function markCounters() {
    /* "1 in progress", "Running 1", "· 1 active" — a live count, wherever a layout put it. */
    var candidates = document.querySelectorAll('body *');
    Array.prototype.forEach.call(candidates, function (node) {
      /* A counter is a short phrase, sometimes split into label + number spans (a preset button is
         exactly that). The child and length caps keep this off section containers and page headers;
         row cells are handled by markRows. */
      if (node.children.length > 5) { return; }
      if (node.closest('tbody')) { return; }
      if (node.closest('script, style, .ajm-modal')) { return; }
      var text = (node.textContent || '').replace(/\s+/g, ' ').trim();
      if (text.length > 24) { return; }
      /* Anchored: the phrase has to be the label, not a fragment of a list of presets. "Needs triage
         25 Running now 1" contains a live count but is not itself a live counter. */
      if (!/^(\d+\s*(in progress|active|running))\b/i.test(text) &&
          !/^((in progress|active|running)\s*[:·]?\s*\d+)\b/i.test(text)) {
        return;
      }
      /* Exactly one dot per phrase: a preset button and the span inside it carry the same text, and
         marking both stacks two dots. */
      if (node.querySelector('.ajm-live-dot') || node.closest('.ajm-state')) { return; }
      if (node.closest('.ajm-live-counter')) { return; }
      if (node.querySelector('.ajm-live-counter')) { return; }
      var holder = textLeaf(node);
      var display = window.getComputedStyle(holder).display;
      if (/flex|grid/.test(display) && holder !== node) {
        /* A flex container turns an inserted span into another flex item: it stacks above the
           label. Fall back to a corner marker that takes no space in that layout. */
        node.appendChild(dot());
        node.classList.add('ajm-live-counter', 'ajm-live-counter--badge');
      } else {
        holder.insertBefore(dot(), holder.firstChild);
        node.classList.add('ajm-live-counter');
      }
    });
  }

  function pauseWhenHidden() {
    var root = document.documentElement;
    document.addEventListener('visibilitychange', function () {
      if (document.hidden) {
        root.setAttribute('data-ajm-paused', '');
      } else {
        root.removeAttribute('data-ajm-paused');
      }
    });
  }

  var scheduled = null;
  function refresh() {
    markRows();
    markTracks();
    markCounters();
  }

  function observe() {
    /* The layouts filter and re-sort their own rows; a mark that disappears on the first click is a
       bug in the demo, not in the idea. Debounced, because one filter pass touches many nodes. */
    var observer = new MutationObserver(function () {
      if (scheduled) { return; }
      scheduled = requestAnimationFrame(function () {
        scheduled = null;
        refresh();
      });
    });
    observer.observe(document.body, { childList: true, subtree: true });
  }

  function start() {
    refresh();
    pauseWhenHidden();
    observe();
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', start);
  } else {
    start();
  }
})();
