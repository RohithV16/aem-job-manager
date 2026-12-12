# Vendor mapping

## What a vendor is

A deployment fronts **one** vendor: the external system whose work runs through Sling jobs on this
AEM instance. The vendor is part of the main
`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig` configuration (PID
`io.github.rohithv16.aem.jobmanager.config.JobManagerConfig`), not a factory configuration, and it
only answers three questions:

- which Sling job topics belong to this vendor
- who owns the integration
- what end-to-end SLA applies

There is no vendor console tab, no `/vendors` endpoint and no gateway probing. The mapping feeds the
job list and detail views directly: `topicLabel`, `vendorId`, the vendor column, a vendor chip on the
detail header and the `vendor:<id>` scope in the Jobs filter. `vendorSlaMinutes` is published in
`/meta` for other tools, but this build does not render it as a row warning. With `vendorEnabled`
off (the shipped default) every topic is treated as vendor-less and the scope chip does not appear.

## Configure the vendor

1. Open **Tools → Operations → Web Console → OSGi → Configuration**.
2. Open **AEM Job Manager** (single configuration, not a factory).
3. Set **Vendor enabled**, **Vendor id** (for example `oag`) and **Vendor name**.
4. Set **Vendor topic patterns**, business owner, support contact and SLA minutes.
5. Save. `VendorRegistry` rebuilds its definition on the next request — no restart.

The same values live in `ui.config/.../JobManagerConfig.cfg.json`, so the mapping is versioned with
the repository and survives a Cloud Manager config pipeline.

## Configuration fields

| Field | Meaning |
| --- | --- |
| `vendorEnabled` | Attribute topics to the vendor at all |
| `vendorId` | Stable lowercase id used in the `vendor:<id>` scope, `topicMappings` and audit records |
| `vendorName` | Display name, defaults to the formatted id |
| `vendorTopicPatterns` | Exact topics or prefixes ending in `*` (`com/mandg/oag/*`) |
| `vendorOwner` | Business or engineering owner |
| `vendorContact` | Support contact |
| `vendorSlaMinutes` | Expected end-to-end runtime, published in `/meta`; `0` disables it. Not rendered as a row warning in this build |

## Topic matching

Patterns are matched against the full Sling topic:

- `com/mandg/oag/import` matches the exact topic.
- `com/mandg/oag/*` matches every topic under that prefix.
- `com/mandg/*` is broad; prefer the narrowest pattern that covers the integration.

Topics that match no pattern fall back to a formatted label and no vendor. Per-topic overrides are
still available through `topicMappings` (`topic|Label|vendorId`); the mapping wins over the pattern.

## Where it shows up

| Surface | Effect |
| --- | --- |
| Job table | Vendor column: `vendorId`, or `Internal` when the topic maps to no vendor |
| Job detail | Vendor chip on the job detail header |
| Jobs filter | `vendor:<id>` scope chip listing only this vendor's topics |
| `/meta` and list exporter | `vendors` array with one entry (id, name, owner, contact, SLA, patterns) |

## Not included

Gateway health checks, credential environment variables and per-vendor enable/disable were removed
with the vendor tab. A deployment that needs to know whether an outbound gateway is reachable should
monitor it outside this console.

## Security checklist

- [ ] `vendorTopicPatterns` do not overlap unrelated platform topics.
- [ ] `vendorOwner` and `vendorContact` name a real team, not an individual's mailbox.
- [ ] The vendor mapping is changed through a config pipeline, not by hand on production.
