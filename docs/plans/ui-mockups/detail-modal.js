/*
 * Job detail popup — shared by the layout mockups.
 *
 * Master view (the table) → popup (this file) → dedicated page (`job-detail.html?job=…`, opened in a
 * new tab from the popup's own link, or in place from "Open full view").
 *
 * Plain DOM, no framework. The popup renders the same detail model as the dedicated page, so the
 * two cannot disagree.
 */
(function () {
  'use strict';

  var MOCK = window.AJM_MOCK;
  var DETAIL_PAGE = 'job-detail.html';
  var lastFocus = null;
  var openPanel = null;

  /* ------------------------------------------------------------------ helpers */

  function el(tag, className, text) {
    var node = document.createElement(tag);
    if (className) { node.className = className; }
    if (text !== undefined && text !== null) { node.textContent = String(text); }
    return node;
  }

  function field(key, value, mono) {
    var wrap = el('div', 'ajm-field');
    wrap.appendChild(el('span', 'ajm-field__key', key));
    var v = el('span', 'ajm-field__value' + (mono ? ' ajm-field__value--mono' : ''), value || '—');
    v.title = value || '';
    wrap.appendChild(v);
    return wrap;
  }

  

  var SVG_NS = 'http://www.w3.org/2000/svg';
  var ICONS = {
    COMPLETED: ['M2 6.2 4.6 8.8 10 3'],
    FAILED: ['M3 3l6 6', 'M9 3l-6 6'],
    SKIPPED: ['M2.5 6h7'],
    IN_PROGRESS: ['M9.4 3.4A4.8 4.8 0 1 1 6 1.2'],
    PENDING: ['M6 1.2a4.8 4.8 0 1 0 0 9.6 4.8 4.8 0 0 0 0-9.6']
  };

  /** A 12px stroke icon: the status has to survive a colour-blind reader and a greyscale print. */
  function statusIcon(status) {
    var svg = document.createElementNS(SVG_NS, 'svg');
    svg.setAttribute('viewBox', '0 0 12 12');
    svg.setAttribute('fill', 'none');
    svg.setAttribute('stroke', 'currentColor');
    svg.setAttribute('stroke-width', '1.6');
    svg.setAttribute('stroke-linecap', 'round');
    svg.setAttribute('stroke-linejoin', 'round');
    svg.setAttribute('aria-hidden', 'true');
    (ICONS[status] || ICONS.PENDING).forEach(function (d) {
      var path = document.createElementNS(SVG_NS, 'path');
      path.setAttribute('d', d);
      svg.appendChild(path);
    });
    return svg;
  }

  /** "4 of 10 steps complete · step 4 running / failed at step 1". */
  function timelineLegend(job) {
    var done = job.phases.filter(function (p) { return p.status === 'COMPLETED'; }).length;
    var failed = job.phases.filter(function (p) { return p.status === 'FAILED'; })[0];
    var running = job.phases.filter(function (p) { return p.status === 'IN_PROGRESS'; })[0];
    var skipped = job.phases.filter(function (p) { return p.status === 'SKIPPED'; }).length;
    var parts = [done + ' of ' + job.phases.length + ' steps complete'];
    if (failed) { parts.push('failed at step ' + failed.n); }
    else if (running) { parts.push('step ' + running.n + ' running'); }
    else if (skipped) { parts.push(skipped + ' not run'); }
    return parts.join(' · ');
  }

  function timeline(job) {
    var wrap = el('div', 'ajm-timeline');
    wrap.setAttribute('role', 'img');
    wrap.setAttribute('aria-label', timelineLegend(job));
    job.phases.forEach(function (phase) {
      var seg = el('span', 'ajm-timeline__seg ajm-timeline__seg--' + phase.status);
      seg.title = phase.n + '. ' + (phase.text || '') + ' — ' + phaseLabel(phase.status);
      wrap.appendChild(seg);
    });
    return wrap;
  }

  function cardMeta(phase) {
    var parts = [];
    if (phase.duration) { parts.push(phase.duration); }
    if (phase.attempts) { parts.push(phase.attempts + ' attempts'); }
    return parts.join(' · ');
  }

  /** One span per line, coloured by what it says. Order and text stay untouched. */
  function logLines(lines) {
    var wrap = el('pre', 'ajm-log');
    if (!lines.length) {
      wrap.appendChild(el('span', 'ajm-log__line ajm-log__empty', 'No progress has been written yet.'));
      return wrap;
    }
    lines.forEach(function (line) {
      var cls = 'ajm-log__line';
      if (/exception|error|failed|caused by/i.test(line)) { cls += ' ajm-log__line--error'; }
      else if (/warn/i.test(line)) { cls += ' ajm-log__line--warn'; }
      else if (/^\d{2}:\d{2}:\d{2}\s+phase/i.test(line)) { cls += ' ajm-log__line--phase'; }
      wrap.appendChild(el('span', cls, line));
    });
    return wrap;
  }

  /**
   * Values whose key looks like a credential are shown as length, not content: the panel is for an
   * operator, and an operator does not need the token.
   */
  function displayValue(key, value) {
    if (/key|secret|token|password/i.test(key) && value && String(value).length > 6) {
      return '••••••••';
    }
    return value;
  }

  function phaseCard(phase) {
    var card = el('li', 'ajm-phase-card ajm-phase-card--' + phase.status);

    var head = el('div', 'ajm-phase-card__head');
    var icon = el('span', 'ajm-phase-card__icon');
    icon.appendChild(statusIcon(phase.status));
    head.appendChild(icon);
    head.appendChild(el('span', 'ajm-phase-card__n', (phase.n < 10 ? '0' : '') + phase.n));

    var state = el('span', 'ajm-phase-card__state');
    if (phase.status === 'IN_PROGRESS') {
      state.appendChild(el('span', 'ajm-phase-card__dot'));
    }
    state.appendChild(document.createTextNode(phaseLabel(phase.status)));
    head.appendChild(state);
    card.appendChild(head);

    card.appendChild(el('span', 'ajm-phase-card__text', phase.text || 'Step ' + phase.n));

    var meta = cardMeta(phase);
    if (meta) { card.appendChild(el('span', 'ajm-phase-card__meta', meta)); }
    if (phase.error) {
      card.appendChild(el('span', 'ajm-phase-card__error', phase.error));
      card.lastChild.title = phase.error;
    }
    if (phase.status === 'IN_PROGRESS' && phase.progress) {
      var bar = el('span', 'ajm-phase-card__bar');
      var fill = el('i');
      fill.style.width = Math.max(4, phase.progress) + '%';
      bar.appendChild(fill);
      card.appendChild(bar);
    }
    return card;
  }

  function phaseLabel(status) {
    return { COMPLETED: 'Completed', IN_PROGRESS: 'In progress', FAILED: 'Failed',
      SKIPPED: 'Skipped', PENDING: 'Pending' }[status] || status;
  }

  function statePill(job) {
    var pill = el('span', 'ajm-state ajm-state--' + job.state, job.state);
    if (job.slingState && job.slingState !== job.state) {
      pill.title = 'Raw Sling state: ' + job.slingState;
    }
    return pill;
  }

  function section(title) {
    var wrap = el('section', 'ajm-section');
    wrap.appendChild(el('h3', 'ajm-section__title', title));
    return wrap;
  }

  function detailUrl(job) {
    return DETAIL_PAGE + '?job=' + encodeURIComponent(job.shortId);
  }

  /**
   * The line worth showing above the fold: the exception for a failure, the operator's reason for a
   * stop. Null when the job is healthy, so a green row gets no banner at all.
   */
  function failureLine(job) {
    if (job.state !== 'FAILED' && job.state !== 'STOPPED') { return null; }
    /* The root cause beats the summary: a trailing "failed after N attempts" says nothing the
       log below does not, while the exception is the reason the operator opened this job. */
    var causes = job.log.filter(function (line) { return /exception|Caused by/i.test(line); });
    var others = job.log.filter(function (line) { return /failed|stopped/i.test(line); });
    var line = causes.length ? causes[causes.length - 1]
      : others.length ? others[others.length - 1]
      : job.log[job.log.length - 1];
    if (!line) { return null; }
    /* Drop the timestamp prefix: it is already in the log below. */
    return line.replace(/^\d{2}:\d{2}:\d{2}\s+/, '');
  }

  /* ------------------------------------------------------------------ markup */

  function build(job) {
    var backdrop = el('div', 'ajm-modal-backdrop');
    backdrop.setAttribute('role', 'presentation');

    var panel = el('div', 'ajm-modal');
    panel.setAttribute('role', 'dialog');
    panel.setAttribute('aria-modal', 'true');
    panel.setAttribute('aria-labelledby', 'ajm-modal-title');

    /* header */
    var head = el('div', 'ajm-modal__head');
    var title = el('div', 'ajm-modal__title');
    var label = el('h2', 'ajm-modal__label', job.label);
    label.id = 'ajm-modal-title';
    title.appendChild(label);

    var sub = el('div', 'ajm-modal__sub');
    sub.appendChild(statePill(job));
    var idChip = el('button', 'ajm-modal__id', job.id);
    idChip.type = 'button';
    idChip.title = 'Copy the job id';
    idChip.setAttribute('aria-label', 'Copy job id ' + job.id);
    idChip.addEventListener('click', function () {
      copy(job.id, idChip);
    });
    sub.appendChild(idChip);
    sub.appendChild(el('span', null, '·'));
    sub.appendChild(el('span', null, job.topic));
    title.appendChild(sub);
    head.appendChild(title);

    var headActions = el('div', 'ajm-modal__head-actions');
    var newTab = el('a', 'ajm-btn ajm-btn--page', 'Full page ↗');
    newTab.href = detailUrl(job);
    newTab.target = '_blank';
    newTab.rel = 'noopener';
    newTab.title = 'The same detail as a dedicated page, at its own URL';
    headActions.appendChild(newTab);
    var close = el('button', 'ajm-btn', 'Close');
    close.type = 'button';
    close.setAttribute('aria-label', 'Close the job detail');
    close.addEventListener('click', hide);
    headActions.appendChild(close);
    head.appendChild(headActions);

    /* body: two columns so the diagnosis (phases, log) sits beside the facts, not below them */
    var body = el('div', 'ajm-modal__body');
    var left = el('div', 'ajm-col');
    var right = el('div', 'ajm-col');
    var wide = el('div', 'ajm-col ajm-col--wide');

    var overview = section('Run');
    var grid = el('div', 'ajm-grid');
    grid.appendChild(field('Topic', job.topic, true));
    grid.appendChild(field('Queue', job.queue, true));
    grid.appendChild(field('Created', job.created));
    grid.appendChild(field('Started', job.started));
    grid.appendChild(field('Finished', job.finished));
    grid.appendChild(field('Duration', job.duration));
    grid.appendChild(field('Retries', job.retries + ' / ' + job.maxRetries));
    grid.appendChild(field('Created on', job.createdInstance, true));
    grid.appendChild(field('Target', job.targetInstance, true));
    overview.appendChild(grid);
    left.appendChild(overview);

    /* No overall progress bar here either: the phase timeline carries the step count, and a second
       bar saying "3 of 10" beside it is the same sentence in a different font. */

    var actionsSection = section('Allowed actions');
    var actions = el('div', 'ajm-actions');
    job.actions.forEach(function (action) {
      var button = el('button', 'ajm-btn' + (action.primary ? ' ajm-btn--primary' : ''), action.name);
      button.type = 'button';
      if (!action.enabled) {
        button.disabled = true;
        button.title = 'Blocked: ' + action.reason;
      }
      actions.appendChild(button);
    });
    actionsSection.appendChild(actions);

    var blocked = job.actions.filter(function (action) { return !action.enabled; });
    if (blocked.length) {
      var reasons = el('ul', 'ajm-blocked');
      blocked.forEach(function (action) {
        var item = el('li');
        item.appendChild(el('span', null, action.name + ' —'));
        item.appendChild(el('code', null, action.reason));
        reasons.appendChild(item);
      });
      actionsSection.appendChild(reasons);
    }
    left.appendChild(actionsSection);

    var phasesSection = section('Phases');
    phasesSection.appendChild(timeline(job));
    var legend = el('p', 'ajm-timeline__legend');
    legend.appendChild(el('b', null, String(job.phases.length) + ' steps'));
    legend.appendChild(el('span', null, ' · ' + timelineLegend(job)));
    phasesSection.appendChild(legend);
    var list = el('ol', 'ajm-phases');
    job.phases.forEach(function (phase) { list.appendChild(phaseCard(phase)); });
    phasesSection.appendChild(list);
    right.appendChild(phasesSection);

    var logSection = section('Progress log');
    logSection.appendChild(logLines(job.log));
    right.appendChild(logSection);

    var auditSection = section('Audit');
    if (!job.audit.length) {
      auditSection.appendChild(el('p', 'ajm-note', 'No console action was taken on this job.'));
    } else {
      var auditList = el('ul', 'ajm-audit');
      job.audit.forEach(function (row) {
        var item = el('li');
        item.appendChild(el('span', 'ajm-audit__at', row.at));
        item.appendChild(el('span', null, row.action + ' · ' + row.actor + ' · ' + row.outcome));
        auditList.appendChild(item);
      });
      auditSection.appendChild(auditList);
    }
    right.appendChild(auditSection);

    var propsSection = section('Properties (allowlisted)');
    var table = el('table', 'ajm-kv');
    var tbody = el('tbody');
    Object.keys(job.properties).forEach(function (key) {
      var row = el('tr');
      row.appendChild(el('th', null, key));
      row.appendChild(el('td', null, displayValue(key, job.properties[key])));
      tbody.appendChild(row);
    });
    table.appendChild(tbody);
    propsSection.appendChild(table);
    wide.appendChild(propsSection);

    if (job.why) {
      var whySection = section('Why it is not running');
      whySection.appendChild(el('p', 'ajm-note ajm-note--warn', job.why));
      wide.appendChild(whySection);
    }

    /* the failure, before anything else: an operator opening a red row wants the reason first */
    var failure = failureLine(job);
    if (failure) {
      var box = el('p', 'ajm-failure');
      box.appendChild(el('span', 'ajm-failure__label', job.state === 'STOPPED'
        ? 'Stopped' : 'Last error'));
      box.appendChild(document.createTextNode(failure));
      body.appendChild(box);
    }

    body.appendChild(left);
    body.appendChild(right);
    body.appendChild(wide);

    /* footer */
    var foot = el('div', 'ajm-modal__foot');
    foot.appendChild(el('span', 'ajm-modal__hint',
      'Esc closes · “Full page” opens this job at its own URL'));
    foot.appendChild(el('span', 'ajm-spacer'));
    var done = el('button', 'ajm-btn ajm-btn--primary', 'Done');
    done.type = 'button';
    done.addEventListener('click', hide);
    foot.appendChild(done);

    panel.appendChild(head);
    panel.appendChild(body);
    panel.appendChild(foot);
    backdrop.appendChild(panel);

    backdrop.addEventListener('mousedown', function (event) {
      if (event.target === backdrop) { hide(); }
    });

    return { backdrop: backdrop, panel: panel, trigger: close };
  }

  /* ------------------------------------------------------------------ copy */

  function copy(text, node) {
    var done = function () {
      var previous = node.textContent;
      node.textContent = 'Copied';
      setTimeout(function () { node.textContent = previous; }, 900);
    };
    if (navigator.clipboard && navigator.clipboard.writeText) {
      navigator.clipboard.writeText(text).then(done, function () { fallbackCopy(text, done); });
    } else {
      fallbackCopy(text, done);
    }
  }

  function fallbackCopy(text, done) {
    var area = el('textarea');
    area.value = text;
    area.setAttribute('readonly', '');
    area.style.position = 'fixed';
    area.style.top = '-1000px';
    document.body.appendChild(area);
    area.select();
    try { document.execCommand('copy'); done(); } catch (ignored) { /* nothing to do */ }
    document.body.removeChild(area);
  }

  /* ------------------------------------------------------------------ open/close */

  function open(jobKey) {
    var job = MOCK.find(jobKey);
    if (!job) { return; }
    hide();
    lastFocus = document.activeElement;
    var parts = build(job);
    document.body.appendChild(parts.backdrop);
    document.body.style.overflow = 'hidden';
    openPanel = parts;
    parts.trigger.focus();

    if (history.replaceState) {
      history.replaceState(null, '', '#' + job.shortId);
    }
    document.addEventListener('keydown', onKeydown);
  }

  function hide() {
    if (!openPanel) { return; }
    document.removeEventListener('keydown', onKeydown);
    var backdrop = openPanel.backdrop;
    openPanel = null;
    document.body.style.overflow = '';
    if (backdrop && backdrop.parentNode) { backdrop.parentNode.removeChild(backdrop); }
    if (lastFocus && lastFocus.focus) { lastFocus.focus(); }
    if (history.replaceState && location.hash) {
      history.replaceState(null, '', location.pathname + location.search);
    }
  }

  function onKeydown(event) {
    if (event.key === 'Escape') {
      event.preventDefault();
      hide();
      return;
    }
    if (event.key !== 'Tab' || !openPanel) { return; }
    var focusable = openPanel.panel.querySelectorAll(
      'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])');
    if (!focusable.length) { return; }
    var first = focusable[0];
    var last = focusable[focusable.length - 1];
    if (!event.shiftKey && document.activeElement === last) {
      event.preventDefault();
      first.focus();
    } else if (event.shiftKey && document.activeElement === first) {
      event.preventDefault();
      last.focus();
    }
  }

  /* ------------------------------------------------------------------ row binding */

  function resolveJob(row) {
    var explicit = row.getAttribute('data-job') || row.getAttribute('data-id');
    if (explicit) { return MOCK.find(explicit); }
    var text = (row.textContent || '').toLowerCase();
    var hit = null;
    Object.keys(MOCK.jobs).some(function (key) {
      var job = MOCK.jobs[key];
      if (text.indexOf(job.label.toLowerCase()) !== -1 ||
          text.indexOf(job.topic.toLowerCase()) !== -1 ||
          text.indexOf(job.shortId) !== -1) {
        hit = job;
        return true;
      }
      return false;
    });
    return hit;
  }

  function bind() {
    var rows = document.querySelectorAll('tbody tr');
    /* A master/detail mockup already shows the job inline. Clicking a row there must swap the pane,
       not open a dialog on top of it, so the popup gets its own per-row affordance instead. */
    var paneMode = document.body.classList.contains('ajm-master-detail');
    Array.prototype.forEach.call(rows, function (row) {
      if (row.querySelector('th')) { return; }
      var job = resolveJob(row);
      if (!job) { return; }
      row.setAttribute('data-job', job.shortId);

      if (paneMode) {
        var cell = row.lastElementChild;
        if (!cell || cell.querySelector('.ajm-open-popup')) { return; }
        var openButton = el('button', 'ajm-btn ajm-btn--link ajm-open-popup', '⤢');
        openButton.type = 'button';
        openButton.title = 'Open ' + job.label + ' as a popup';
        openButton.setAttribute('aria-label', 'Open ' + job.label + ' as a popup');
        openButton.addEventListener('click', function (event) {
          event.preventDefault();
          event.stopPropagation();
          open(job.shortId);
        });
        cell.appendChild(openButton);
        return;
      }

      row.setAttribute('data-ajm-row', '');
      row.setAttribute('tabindex', '0');
      row.setAttribute('aria-haspopup', 'dialog');
      row.addEventListener('click', function (event) {
        /* A control inside the row (checkbox, action button, link) keeps its own behaviour. */
        if (event.target.closest('button, a, input, select, [role="button"]')) {
          if (!event.target.closest('a.ajm-open-popup')) { return; }
        }
        open(job.shortId);
      });
      row.addEventListener('keydown', function (event) {
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault();
          open(job.shortId);
        }
      });
    });
  }

  window.AJMDetail = {
    open: open,
    close: hide,
    /** A button that opens the popup for a job — used by the master/detail mockup's pane. */
    button: function (job, labelText) {
      var button = el('button', 'ajm-btn ajm-btn--link ajm-open-popup', labelText || 'Open as popup ↗');
      button.type = 'button';
      button.addEventListener('click', function (event) {
        event.preventDefault();
        open(job.shortId || job);
      });
      return button;
    }
  };

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', init);
  } else {
    init();
  }

  /** Bind the rows, then honour `#<jobId>` so the dedicated page can link back to the popup. */
  function init() {
    bind();
    var hash = (location.hash || '').replace(/^#/, '');
    if (hash) {
      var job = MOCK.find(hash);
      if (job && job.shortId === hash) {
        open(hash);
      }
    }
  }
})();
