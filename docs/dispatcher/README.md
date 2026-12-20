---
title: "Dispatcher protection for AEM Job Manager"
description: "The deny fragment to include after the stock AEMaaCS filters, and how to verify the CDN no longer serves the API."
category: "Configuration and operations"
order: 3
---
# Dispatcher protection for AEM Job Manager

> **Critical ordering:** include the deny fragment **after** `default_filters.any`. Dispatcher
> evaluates rules top-to-bottom and the **last matching rule wins**; a deny before a stock allow can
> be overridden by that allow.

The console is an **author-tier operations tool**. The package installs it under
`/apps/aem-job-manager/content/dashboard`; its reads are Sling Models exporters
(`…/jcr:content/api/*.model.json`) and its writes are resource-type servlets on the same tree. None
of that belongs on a CDN.

This folder contains one dispatcher filter fragment (`ajm_filters.any`, beside this README) that
denies the installed console subtree (and the legacy `/content` paths), so an enterprise that
installs the console cannot accidentally publish its job data, topic names, KPI counters or
audit trail. It is documentation for the customer's own dispatcher configuration, not a Maven
module and not part of the `all` package.

## How to install it

1. Copy `ajm_filters.any` (beside this README) into your dispatcher configuration.
2. Include it **after** the existing `$include "./default_filters.any"`:

```apache
$include "./default_filters.any"
$include "./ajm_filters.any"
```

3. If your console is mounted at another path, adjust rule `/9001` to cover it. The other rules are
   path-independent safety nets covering `/apps/*/aem-job-manager*`, the API paths under both
   `jcr:content` and `_jcr_content`, the legacy `/content` tree, `/conf/aem-job-manager*`,
   `/var/aem-job-manager*` and `/bin/aem-job-manager/*`.

## How to verify it

From a network that reaches the CDN (no AEM session, no VPN), run these and inspect the status and
body: a pass is any non-JSON response (typically `403` or a login redirect); a `2xx` that returns
JSON is a failure.

```bash
# must NOT return JSON — expect 403, or a redirect to a login page
curl -sS -o /dev/null -w '%{http_code}\n' \
  "https://www.example.com/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json"
# the legacy mount path, if the console was ever served there
curl -sS -o /dev/null -w '%{http_code}\n' \
  "https://www.example.com/content/aem-job-manager/dashboard/jcr:content/api/list.model.json"
```

The console does **not** perform this check itself: an Author JVM behind IMS or a VPN, or restricted
by egress rules, cannot reach its own public URL, so the answer would mean nothing. Run the curl
above from CI or a synthetic check outside AEM; an unreachable URL is not the same as protected.

## Why it is needed

The stock AEMaaCS filter set allows exactly the shape this API uses:

```
/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }
```

With that rule in place — and it is in `default_filters.any` of a default AEMaaCS dispatcher
configuration — an unauthenticated `GET /apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json`
(and the equivalent `/content/...` mount) can be answered by the dispatcher cache. The application's
own ACLs do not help there, because the request never reaches the publish instance.

## Notes

- Dispatcher configuration is **pipeline code** on AEMaaCS. It cannot be edited on a running
  instance, so the check has to run against the deployed configuration.
- `Cache-Control: no-store, private` is set on every API response as well. That header protects
  users from a shared cache; it is not a substitute for the deny rules, because a cache-less
  dispatcher would still forward the request.
- The fragment is not part of the AEM content package. It is deployed by the customer's Cloud
  Manager pipeline, which is the only supported path for dispatcher configuration on AEMaaCS.
