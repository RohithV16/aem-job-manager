# ![AEM Job Manager mark](./website-assets/brand/icon.svg) Documentation

One index for the docs in this repository. Each entry says what question the document answers, so
you can pick the right one before opening it. The README at the repository root is the product
overview; everything here goes one level deeper.

```mermaid
flowchart TD
    R[README] --> GS[getting-started/]
    R --> AR[architecture/]
    R --> SE[security/]
    R --> OP[operations/]
    R --> RE[reference/]
    R --> CO[contributing/]
    GS --> install.md
    GS --> development.md
    AR --> architecture.md
    AR --> modules.md
    AR --> frontend.md
    AR --> phase-log-format.md
    SE --> access-control.md
    SE --> audit-trail.md
    OP --> operations.md
    OP --> notifications.md
    OP --> dispatcher/README.md
    RE --> api.md
    RE --> library-consumers.md
    CO --> extending.md
    CO --> testing.md
    CO --> release.md
    CO --> roadmap.md
```

## getting-started/

- [install.md](./getting-started/install.md) — requirements, installing the `all` package, first-run
  configuration (groups, topic prefixes, read-only mode), the dispatcher fragment, the empty-table
  check and log troubleshooting.
- [development.md](./getting-started/development.md) — how to build, run a local instance, exercise
  the frontend on its own, and which gates a pull request has to pass before it can merge.

## architecture/

- [architecture.md](./architecture/architecture.md) — how the browser, the Sling Models exporters,
  the write servlets and the split service users fit together, and why reads and writes resolve
  differently.
- [modules.md](./architecture/modules.md) — which modules end up inside the deployed package, and
  which are build-time or pipeline-only and must never be installed.
- [frontend.md](./architecture/frontend.md) — how the React console is organised, where a new view
  or control belongs, the URL/`localStorage` console-state contract, shared views and job links, and
  styling rules.
- [phase-log-format.md](./architecture/phase-log-format.md) — what a job must write into its
  progress log for the console to render a phase card, and how a malformed line is treated.

## security/

- [access-control.md](./security/access-control.md) — who can do what: the three configured group
  lists, empty-list behaviour, the four-way service-user split, repoinit ACLs, read-only mode,
  out-of-the-box topic protection, IMS binding, **topic-scoped permissions** and **break-glass
  elevation**.
- [audit-trail.md](./security/audit-trail.md) — the append-only store, the NDJSON sink as the SIEM
  path, retention, **property redaction** (configured globs + built-in credential floor), and what
  was deliberately removed.

## operations/

- [operations.md](./operations/operations.md) — how to build, deploy, configure and observe an
  instance: scheduled components, metrics sampling, logs, freeze procedure, edge protection,
  **orphaned jobs** and **vendor mapping**.
- [notifications.md](./operations/notifications.md) — the one outbound pipeline: OSGi Slack/Teams
  URLs, email as the default channel, caps, queue behaviour and the refusal codes.
- [dispatcher/README.md](./dispatcher/README.md) — the deny fragment to include before
  the stock filter rules, and how to verify the CDN no longer serves the API.

## reference/

- [api.md](./reference/api.md) — what each endpoint accepts and returns: parameters, status codes,
  error codes, paging cursors, single-job request semantics and the `allowedActions` contract.
- [library-consumers.md](./reference/library-consumers.md) — how another bundle depends on
  `io.github.rohithv16:aem-job-manager.core` from Maven Central (or JitPack) and uses the exported
  `api` package instead of copying a format or a DTO.

## contributing/

- [extending.md](./contributing/extending.md) — the two recipes: add an API endpoint, add an OSGi
  service, plus the guardrails the build enforces.
- [testing.md](./contributing/testing.md) — which test layer proves what (JUnit, wcm.io AEM Mocks,
  the servlet harness, frontend tests, Playwright projects), and how to run a single test.
- [release.md](./contributing/release.md) — how a release is versioned, gated, signed and published
  to Maven Central and GitHub Releases, how to roll one back, and the 1.0.0 **release readiness**
  record.
- [roadmap.md](./contributing/roadmap.md) — the idea catalogue: nothing in it is implemented, and
  it is not a commitment.

## Diagrams

Mermaid figures are inline in the relevant guides: the [documentation map](#documentation) above,
[architecture](./architecture/architecture.md), [modules](./architecture/modules.md),
[frontend data flow](./architecture/frontend.md), [access control](./security/access-control.md),
[audit trail](./security/audit-trail.md), [notifications](./operations/notifications.md),
[install](./getting-started/install.md) and [extending](./contributing/extending.md). The five
detailed figures remain editable drawio sources under [`diagrams/`](./diagrams/) (generated by
`docs/diagrams/build_diagrams.py`); edit the source, not an exported image.

## Conventions

**One document per concern.** A doc owns a question and answers it completely; when two docs touch
the same topic, one links to the other instead of restating it. If you are adding material that does
not fit an existing doc's question, add a doc rather than widening one.

**Code is the source of truth.** Docs describe what the code does today. When the two disagree, fix
the doc (or the code) in the same change; never document a workflow, path or gate that does not
exist in the repository.

**Implementation depth.** Name the class, the configuration key, the endpoint and the command. A
statement that cannot be traced to code or to a command that was run does not belong in these docs —
if it is unverified, say so or leave it out.

**Links are relative.** Cross-document links use `./name.md` or `../folder/name.md` so they resolve
in the repository, in a GitHub render and in any static export.

**History lives in git.** `CHANGELOG.md` and the pull-request history carry the record;
`release-drills/` holds dated drill transcripts; `website-assets/brand/README.md` documents the brand
pack and dashboard screenshots live in [`website-assets/`](./website-assets/).
