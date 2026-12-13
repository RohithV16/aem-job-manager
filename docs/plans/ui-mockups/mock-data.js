/*
 * Shared mock data for the layout mockups.
 *
 * One source for the list rows, the popup and the dedicated page, so the three views of a job cannot
 * say different things. Plain data only: no framework, no build step, no network.
 */
(function () {
  'use strict';

  var JOBS = {
    '2026/12/13/14/31/91be4470': {
      id: '2026/12/13/14/31/91be4470-4e1a-4b8c-9d2f-6a0f1c7e5b11_1',
      shortId: '91be4470',
      state: 'ACTIVE',
      slingState: 'ACTIVE',
      label: 'Bulk asset rename',
      topic: 'com/mandg/dam/rename',
      queue: 'dam-bulk',
      created: '2026-12-13 14:31:07',
      started: '2026-12-13 14:31:09',
      finished: null,
      duration: '2m 24s',
      retries: 0,
      maxRetries: 3,
      createdInstance: 'author-a1b2',
      targetInstance: 'author-a1b2',
      progress: { step: 4, steps: 10, percent: 40, phase: 'Renaming 412 of 1 030 assets' },
      actions: [
        { name: 'Stop', enabled: true, primary: false },
        { name: 'Retry', enabled: false, reason: 'STATE_NOT_RETRYABLE' },
        { name: 'Requeue', enabled: false, reason: 'JOB_ACTIVE' },
        { name: 'Remove', enabled: false, reason: 'ROLE_TOO_LOW' }
      ],
      phases: [
        { n: 1, text: 'Validate manifest (1 030 assets)', status: 'COMPLETED', duration: '0.4s' },
        { n: 2, text: 'Resolve source renditions', status: 'COMPLETED', duration: '6.1s' },
        { n: 3, text: 'Acquire write lock on /content/dam/mandg', status: 'COMPLETED', duration: '0.1s' },
        { n: 4, text: 'Renaming 412 of 1 030 assets', status: 'IN_PROGRESS', duration: '2m 17s',
          progress: 40 },
        { n: 5, text: 'Rewrite references', status: 'PENDING' },
        { n: 6, text: 'Flush replication queue', status: 'PENDING' },
        { n: 7, text: 'Emit audit summary', status: 'PENDING' },
        { n: 8, text: 'Release lock', status: 'PENDING' },
        { n: 9, text: 'Notify owner', status: 'PENDING' },
        { n: 10, text: 'Done', status: 'PENDING' }
      ],
      log: [
        '14:31:07 Phase 1: Validate manifest (1 030 assets)',
        '14:31:08 Phase 2: Resolve source renditions',
        '14:31:09 Phase 3: Acquire write lock on /content/dam/mandg',
        '14:31:09 Phase 4: Renaming 412 of 1 030 assets',
        '14:33:31 rename batch 4/10 committed (412 assets, 0 failures)'
      ],
      properties: {
        'event.job.topic': 'com/mandg/dam/rename',
        'manifest.path': '/content/dam/mandg/rename-2026-12-13.json',
        'asset.count': '1030',
        'batch.size': '100',
        'requestedBy': 'jsmith',
        'idempotencyKey': 'rename-2026-12-13-a'
      },
      audit: [
        { at: '14:31:07', action: 'REQUEUE', actor: 'jsmith', outcome: 'OK', requestId: 'r-8f21' }
      ],
      /* A running job has no "not processing now" note: it is processing. The queue banner only
         appears for a job that is waiting. */
      why: null
    },

    '2026/12/13/14/25/8a3d17b2': {
      id: '2026/12/13/14/25/8a3d17b2-7c2d-4a61-b8e0-1f5d9c3a2b47_2',
      shortId: '8a3d17b2',
      state: 'FAILED',
      slingState: 'GIVEN_UP',
      label: 'Vendor sync',
      topic: 'com/mandg/vendor/sync',
      queue: 'vendor-default',
      created: '2026-12-13 14:25:41',
      started: '2026-12-13 14:25:42',
      finished: '2026-12-13 14:25:42',
      duration: '0 ms',
      retries: 3,
      maxRetries: 3,
      createdInstance: 'author-a1b2',
      targetInstance: 'author-a1b2',
      progress: { step: 1, steps: 3, percent: 33, phase: 'Load vendor mapping' },
      actions: [
        { name: 'Stop', enabled: false, reason: 'TERMINAL' },
        { name: 'Retry', enabled: false, reason: 'RETRIES_EXHAUSTED' },
        { name: 'Requeue', enabled: true, primary: true },
        { name: 'Remove', enabled: false, reason: 'ROLE_TOO_LOW' }
      ],
      phases: [
        { n: 1, text: 'Load vendor mapping', status: 'FAILED', duration: '0ms', attempts: '3 / 3',
          error: 'PKIX path building failed' },
        { n: 2, text: 'Push product delta', status: 'SKIPPED' },
        { n: 3, text: 'Confirm receipt', status: 'SKIPPED' }
      ],
      log: [
        '14:25:42 Phase 1: Load vendor mapping',
        '14:25:42 javax.net.ssl.SSLHandshakeException: PKIX path building failed: ' +
          'sun.security.provider.certpath.SunCertPathBuilderException: unable to find valid ' +
          'certification path to requested target',
        '14:25:42 Job failed after 3 attempts (retry delay 0 ms)'
      ],
      properties: {
        'event.job.topic': 'com/mandg/vendor/sync',
        'vendor.id': 'acme',
        'vendor.endpoint': 'https://api.acme.example/v2/products',
        'event.job.retrycount': '3',
        'event.job.retries': '3',
        'payload.size': '184 320'
      },
      audit: [
        { at: '14:26:03', action: 'RETRY', actor: 'rvenat', outcome: 'RETRIES_EXHAUSTED', requestId: 'r-9c07' }
      ],
      why: null
    },

    '2026/12/13/14/27/6f1c2a9e': {
      id: '2026/12/13/14/27/6f1c2a9e-2b8f-41c3-9a4d-77e2b0c9f110_1',
      shortId: '6f1c2a9e',
      state: 'SUCCEEDED',
      slingState: 'SUCCEEDED',
      label: 'Payments import',
      topic: 'com/mandg/payments/import',
      queue: 'default',
      created: '2026-12-13 14:27:12',
      started: '2026-12-13 14:27:13',
      finished: '2026-12-13 14:27:17',
      duration: '4.2 s',
      retries: 0,
      maxRetries: 3,
      createdInstance: 'author-a1b2',
      targetInstance: 'author-a1b2',
      progress: { step: 5, steps: 5, percent: 100, phase: 'Imported 2 918 rows' },
      actions: [
        { name: 'Stop', enabled: false, reason: 'TERMINAL' },
        { name: 'Retry', enabled: false, reason: 'RERUN_NOT_ALLOWED' },
        { name: 'Requeue', enabled: false, reason: 'RERUN_NOT_ALLOWED' },
        { name: 'Remove', enabled: false, reason: 'ROLE_TOO_LOW' }
      ],
      phases: [
        { n: 1, text: 'Read CSV (2 918 rows)', status: 'COMPLETED' },
        { n: 2, text: 'Validate schema', status: 'COMPLETED' },
        { n: 3, text: 'Map payment methods', status: 'COMPLETED' },
        { n: 4, text: 'Commit batches', status: 'COMPLETED' },
        { n: 5, text: 'Imported 2 918 rows', status: 'COMPLETED' }
      ],
      log: [
        '14:27:12 Phase 1: Read CSV (2 918 rows)',
        '14:27:13 Phase 2: Validate schema',
        '14:27:14 Phase 3: Map payment methods',
        '14:27:16 Phase 4: Commit batches',
        '14:27:17 Phase 5: Imported 2 918 rows'
      ],
      properties: {
        'event.job.topic': 'com/mandg/payments/import',
        'source.path': '/content/dam/mandg/feeds/payments-2026-12-13.csv',
        'rows.read': '2918',
        'rows.rejected': '0',
        'requestedBy': 'batch-agent'
      },
      audit: [],
      why: null
    },

    '2026/12/13/14/12/d3aa8c05': {
      id: '2026/12/13/14/12/d3aa8c05-8e0a-4f77-bb21-5c41a9d2e6b3_2',
      shortId: 'd3aa8c05',
      state: 'STOPPED',
      slingState: 'STOPPED',
      label: 'Workflow purge',
      topic: 'com/adobe/granite/workflow/payloadcache/job',
      queue: 'granite-workflow',
      created: '2026-12-13 14:12:55',
      started: '2026-12-13 14:12:56',
      finished: '2026-12-13 14:13:01',
      duration: '5.0 s',
      retries: 0,
      maxRetries: 0,
      createdInstance: 'author-a1b2',
      targetInstance: 'author-a1b2',
      progress: { step: 1, steps: 4, percent: 25, phase: 'Scanning payload cache' },
      actions: [
        { name: 'Stop', enabled: false, reason: 'TERMINAL' },
        { name: 'Retry', enabled: true },
        { name: 'Requeue', enabled: false, reason: 'OOTB_PROTECTED' },
        { name: 'Remove', enabled: false, reason: 'ROLE_TOO_LOW' }
      ],
      phases: [
        { n: 1, text: 'Scanning payload cache', status: 'COMPLETED', duration: '5.0s' },
        { n: 2, text: 'Evicting expired payloads', status: 'FAILED', duration: '0.3s',
          error: 'Stopped by rvenat' },
        { n: 3, text: 'Compact store', status: 'SKIPPED' },
        { n: 4, text: 'Report freed bytes', status: 'SKIPPED' }
      ],
      log: [
        '14:12:55 Phase 1: Scanning payload cache',
        '14:13:01 Phase 2: Evicting expired payloads',
        '14:13:01 Job stopped by rvenat — reason: “purging during business hours, resume tonight”'
      ],
      properties: {
        'event.job.topic': 'com/adobe/granite/workflow/payloadcache/job',
        'slingevent:application': 'granite-workflow',
        'stopped.by': 'rvenat',
        'stop.reason': 'purging during business hours, resume tonight'
      },
      audit: [
        { at: '14:13:01', action: 'STOP', actor: 'rvenat', outcome: 'STOPPED', requestId: 'r-71bd' }
      ],
      why: null
    }
  };

  JOBS['2026/12/13/14/36/b5c81e04'] = {
    id: '2026/12/13/14/36/b5c81e04-1d3c-4c85-9f27-3a8e51b6d0c2_1',
    shortId: 'b5c81e04',
    state: 'QUEUED',
    slingState: 'QUEUED',
    label: 'Report export',
    topic: 'com/mandg/reports/export',
    queue: 'reports',
    created: '2026-12-13 14:36:02',
    started: null,
    finished: null,
    duration: '—',
    retries: 0,
    maxRetries: 3,
    createdInstance: 'author-a1b2',
    targetInstance: 'author-a1b2',
    progress: { step: 0, steps: 4, percent: 0, phase: null },
    actions: [
      { name: 'Stop', enabled: true },
      { name: 'Retry', enabled: false, reason: 'STATE_NOT_RETRYABLE' },
      { name: 'Requeue', enabled: false, reason: 'JOB_QUEUED' },
      { name: 'Remove', enabled: false, reason: 'ROLE_TOO_LOW' }
    ],
    phases: [
      { n: 1, text: 'Collect job rows', status: 'PENDING' },
      { n: 2, text: 'Render CSV', status: 'PENDING' },
      { n: 3, text: 'Hash the export', status: 'PENDING' },
      { n: 4, text: 'Store the artefact', status: 'PENDING' }
    ],
    log: [],
    properties: {
      'event.job.topic': 'com/mandg/reports/export',
      'report.name': 'weekly-jobs',
      'report.range': '2026-12-06..2026-12-13',
      'requestedBy': 'jsmith'
    },
    audit: [],
    why: 'Not processing now: 2 jobs ahead of it in the queue “reports”.'
  };

  /** Order used by the list mockups; also the fallback when a row has no id attribute. */
  var ORDER = [
    '2026/12/13/14/31/91be4470',
    '2026/12/13/14/36/b5c81e04',
    '2026/12/13/14/25/8a3d17b2',
    '2026/12/13/14/27/6f1c2a9e',
    '2026/12/13/14/12/d3aa8c05'
  ];

  window.AJM_MOCK = {
    jobs: JOBS,
    order: ORDER,
    /** Resolve a job id prefix (`?job=` may carry the short or the full id) or a label. */
    find: function (needle) {
      if (!needle) { return JOBS[ORDER[0]]; }
      var value = String(needle).trim();
      var key = Object.keys(JOBS).filter(function (k) {
        var job = JOBS[k];
        return job.id === value || job.shortId === value || job.id.indexOf(value) === 0 ||
          job.label.toLowerCase() === value.toLowerCase();
      })[0];
      return key ? JOBS[key] : JOBS[ORDER[0]];
    }
  };
})();
