---
title: "Extending the console"
description: "Recipes for adding an API endpoint, OSGi service, store path, configuration key or scheduled task, and the shared guardrails the build enforces."
category: "Contributing"
order: 2
---
# Extending the console

Start from the recipe that matches the change you are making. Every recipe ends with the tests and
documentation updates it requires, and all of them rely on the shared contracts in the
[extending reference](./extending/reference.md).

## Choose a recipe

| Change | Guide |
| --- | --- |
| Add a read exporter or write servlet | [Add an API endpoint](./extending/adding-an-api-endpoint.md) |
| Add an interface + `*Impl` service | [Add an OSGi service](./extending/adding-an-osgi-service.md) |
| Add a new repository store and its ACLs | [Add a store path](./extending/adding-a-store-path.md) |
| Add an OSGi configuration key | [Add a configuration key](./extending/adding-a-configuration-key.md) |
| Add a scheduler task, whiteboard job or listener | [Add scheduled work](./extending/scheduled-work.md) |
| Check authorization order, error codes, test harnesses and architecture rules | [Extending reference](./extending/reference.md) |

## Before you start

- **Respect the layer allowlist.** The `core` package dependencies are frozen and checked in both
  directions by `ArchitectureRulesTest`; see the
  [layer rules](./extending/reference.md#layer-rules-and-exported-packages).
- **Keep resolvers in the service tier.** Reads use the `read` subservice and writes use `write`; a
  model, config or util class never touches a `ResourceResolver`. The rule and its exceptions are in
  the [resolver rules](./extending/reference.md#resolver-rules).
- **Write the failure contract first.** New service methods state what `null`, `false` and exceptions
  mean, and degradation paths are covered by tests.
- **Update the docs with the code.** Each recipe lists the pages and `CHANGELOG.md` entry it needs.
