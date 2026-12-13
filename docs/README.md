# Documentation

One index for the docs in this repository. Each entry says what question the document answers, so
you can pick the right one before opening it. The README at the repository root is the product
overview; everything here goes one level deeper.

## Start here

- [development.md](./development.md) — how to build, run a local instance, exercise the frontend on
  its own, and which gates a pull request has to pass before it can merge.
- [Project README](../README.md) — what the product is, which features ship in 1.0.0, what the build
  and deploy commands are, and how to run it against a local SDK.

## Architecture and internals

- [architecture.md](./architecture.md) — how the browser, the Sling Models exporters, the write
  servlets and the split service users fit together, and why reads and writes resolve differently.
- [modules.md](./modules.md) — which of the seven modules ends up inside the deployed package, and
  which three are build-time or pipeline-only and must never be installed.
- [phase-log-format.md](./phase-log-format.md) — what a job must write into its progress log for the
  console to render a phase card, and how a malformed line is treated.
- [console-state.md](./console-state.md) — which console state is allowed in the URL, which lives in
  `localStorage`, and what happens to a link written under the old contract.
- [frontend.md](./frontend.md) — how the React console is organised (data fetching, filter state,
  views, components) and where a new view or control belongs. Motion is the OS query only; the
  240 ms budget is enforced by `motion-budget.test.ts`.

## Security and operations

- [elevation.md](./elevation.md) — per-user break-glass: who may grant, the ticket pattern, the record
  layout, expiry, and why a grant is not instance-wide.
- [topic-permissions.md](./topic-permissions.md) — `prefix|groups` topic scope for operators, what
  administrators bypass, and the `TOPIC_NOT_PERMITTED` refusal.
- [audit-trail.md](./audit-trail.md) — the append-only store, the NDJSON sink as the SIEM path,
  retention, and what was deliberately removed.
- [property-redaction.md](./property-redaction.md) — which job properties are masked before the DTO
  exists, and how to add a pattern.
- [notifications.md](./notifications.md) — the one outbound pipeline: OSGi Slack/Teams URLs, email as
  the default channel, caps, queue behaviour and the refusal codes.
- [bulk-recovery.md](./bulk-recovery.md) — chunked background recovery: endpoint, progress record,
  cancellation and pod-recycle behaviour.
- [shared-views.md](./shared-views.md) — filters in the URL, team views under `/conf`, and the RBAC on
  saving one.
- [orphan-detection.md](./orphan-detection.md) — the instance heartbeat, the `ORPHAN` flag and its
  limits.

## Recipes

- [adding-an-api-endpoint.md](./adding-an-api-endpoint.md) — the checklist for a new read or write
  endpoint: resource type, exporter or servlet, role check, `RequestGuard`, contract fixture, tests.
- [adding-a-service.md](./adding-a-service.md) — how to add an OSGi service: the interface in the
  exported package, the implementation and its registration, the configuration, and which service
  user and ACEs the new code path needs.
- [testing.md](./testing.md) — which test layer proves what (JUnit, wcm.io AEM Mocks, the servlet
  harness, frontend tests), and how to run a single test instead of the whole reactor.

## API and consumers

- [api.md](./api.md) — what each endpoint accepts and returns: parameters, status codes, error
  codes, paging cursors, `207` bulk semantics and the `allowedActions` contract.
- [library-consumers.md](./library-consumers.md) — how another bundle depends on
  `io.github.rohithv16:aem-job-manager.core` and uses the exported `api` package instead of copying
  a format or a DTO.
- [phase-log-format.md](./phase-log-format.md) — the producing side of the phase contract: the
  grammar `PhaseLog.line` writes and `PhaseLog.parse` reads, as a dependency rather than a
  re-implementation.

## Operations

- [operations.md](./operations.md) — how to build, deploy, configure and observe an instance,
  including the scheduled components, metrics sampling, logs, freeze procedure and edge protection.
- [permissions.md](./permissions.md) — who can do what, which three configuration keys grant each
  role, what an empty list means, and what each service user's ACLs allow and deny.
- [vendor.md](./vendor.md) — how to attribute job topics to the one external vendor a deployment
  fronts, and what the owner, contact and SLA fields change in the console.

## Releasing

- [release.md](./release.md) — how a release is versioned, gated, signed and published to Maven
  Central and GitHub Releases, and how to roll one back.
- [release-readiness.md](./release-readiness.md) — what was verified before 1.0.0, with the exact
  commands that were run, and which limitations were observed rather than assumed.

## Conventions

**One document per concern.** A doc owns a question and answers it completely; when two docs touch
the same topic, one links to the other instead of restating it. If you are adding material that does
not fit an existing doc's question, add a doc rather than widening one.

**Implementation depth.** Name the class, the configuration key, the endpoint and the command. A
statement that cannot be traced to code or to a command that was run does not belong in these docs —
if it is unverified, say so or leave it out.

**Diagrams are editable sources.** Every diagram lives as a `.drawio` file under
[`docs/diagrams/`](./diagrams/) (six figures today, generated by `build_diagrams.py`). Edit the source, not an exported
image; an export is a build product and will be regenerated.

**History is append-only.** [`docs/plans/`](./plans/) records what was planned and in what order;
[`docs/reviews/`](./reviews/) records what a review found. Neither is rewritten to match the current
code — a superseded decision gets a new file that says so. `docs/release-drills/` holds dated drill
transcripts for the same reason.

**Links are relative.** Cross-document links use `./name.md` so they resolve in the repository, in a
GitHub render and in any static export.

## Other material

- [roadmap-ideas.md](./roadmap-ideas.md) — the idea catalogue: nothing in it is implemented, and it
  is not a commitment.
- [website-brief.md](./website-brief.md) — the brief for the project site, with the verified feature
  list and the design language.
- [`docs/website-assets/`](./website-assets/) — screenshots used by that brief.
- [`docs/release-drills/`](./release-drills/) — dated release drill transcripts.
