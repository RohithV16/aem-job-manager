# Dispatcher protection for AEM Job Manager

The console is an **author-tier operations tool**. Its reads are Sling Models exporters
(`…/jcr:content/api/*.model.json`) and its writes are resource-type servlets on the same tree. None
of that belongs on a CDN.

This module ships one dispatcher filter fragment that denies the console subtree, so an enterprise
that installs the console cannot accidentally publish its job data, topic names, KPI counters or
audit trail.

## Why it is needed

The stock AEMaaCS filter set allows exactly the shape this API uses:

```
/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }
```

With that rule in place — and it is in `dispatcher/src/conf.dispatcher.d/filters/filters.any` of a
default AEMaaCS project — an unauthenticated `GET /content/aem-job-manager/…/api/list.model.json`
is answered by the dispatcher cache. The application's own `/apps` ACL deny does not help there,
because the request never reaches the publish instance.

## How to install it

1. Copy `src/conf.dispatcher.d/filters/ajm_filters.any` into your dispatcher configuration.
2. Include it **first** in `filters.any`, before `./default_filters.any`:

```apache
$include "./ajm_filters.any"
$include "./default_filters.any"
$include "./filters.any"
```

Rules are evaluated in order and the first match wins, so a deny that appears after the allow is
dead configuration. Including this file first is the whole point.

3. If your console is mounted outside `/content/aem-job-manager`, adjust rule `/0001`. The other
   three rules are path-independent safety nets.

## How to verify it

From a network that reaches the CDN (no AEM session, no VPN):

```bash
# must NOT return JSON — expect 403, or a redirect to a login page
curl -sS -o /dev/null -w '%{http_code}\n' \
  "https://www.example.com/content/aem-job-manager/dashboard/jcr:content/api/list.model.json"
```

The console does **not** perform this check itself: an Author JVM behind IMS, a VPN or egress rules
cannot reach its own public URL, so the answer would mean nothing. Run the curl above from CI or a
synthetic check outside AEM; a `2xx` means the filters are wrong and the API is reachable, and an
unreachable URL is not the same as protected.

## Notes

- Dispatcher configuration is **pipeline code** on AEMaaCS. It cannot be edited on a running
  instance, so the check has to run against the deployed configuration.
- `Cache-Control: no-store, private` is set on every API response as well. That header protects
  users from a shared cache; it is not a substitute for the deny rules, because a cache-less
  dispatcher would still forward the request.
- The fragment is not part of the AEM content package. It is deployed by the customer's Cloud
  Manager pipeline, which is the only supported path for `dispatcher/` on AEMaaCS.
