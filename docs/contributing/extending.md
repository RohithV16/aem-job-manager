---
title: "Extending the console"
description: "Recipes for adding an API endpoint, OSGi service, store path, configuration key or scheduled job or listener, and the shared guardrails the build enforces."
category: "Contributing"
order: 2
---
# Extending the console

Start from the recipe that matches the change you are making. The recipes cover the code and tests
for each change and all of them rely on the shared contracts in the
[extending reference](./extending/reference.md).

## Choose a recipe

| Change | Guide |
| --- | --- |
| Add a read exporter or write servlet | [Add an API endpoint](./extending/adding-an-api-endpoint.md) |
| Add an interface + `*Impl` service | [Add an OSGi service](./extending/adding-an-osgi-service.md) |
| Add a new repository store and its ACLs | [Add a store path](./extending/adding-a-store-path.md) |
| Add an OSGi configuration key | [Add a configuration key](./extending/adding-a-configuration-key.md) |
| Add a scheduled Sling job or listener | [Add scheduled work](./extending/scheduled-work.md) |
| Check authorization order, error codes, test harnesses and architecture rules | [Extending reference](./extending/reference.md) |

## Before you start

- **Respect the layer allowlist.** Imports between the top-level `api`, `audit`, `config`,
  `security`, `service` and `util` layers are frozen by `ArchitectureRulesTest` (both added edges
  and stale allowlist entries fail the build); see the
  [layer rules](./extending/reference.md#layer-rules-and-exported-packages).
- **Keep service resolvers in the service tier.** Repository access uses the four subservice roles
  — `read`, `write`, `audit` and `retention` (default names `aem-job-manager-*`).
  `ArchitectureRulesTest` currently enforces the `ResourceResolver` ban on the top-level `config`
  and `util` packages (keep `model` resolver-free too — its check in
  `repository_access_stays_in_the_service_tier` is currently skipped because `model` is not in
  `LAYERS`); Sling models under `api/model` may use the request resolver, and `DiagnosticsModel`
  opens the four service resolvers only for permission probes. Write resolver exceptions are under
  the [resolver rules](./extending/reference.md#resolver-rules).
- **Write the failure contract first.** New service methods state what `null`, `false` and exceptions
  mean, and degradation paths are covered by tests.
- **Update the docs with the code.** Apply the affected `docs/` pages and add a `CHANGELOG.md`
  (`## Unreleased`) entry as required by [`CONTRIBUTING.md`](../../CONTRIBUTING.md); the API
  endpoint recipe lists the pages it touches.
