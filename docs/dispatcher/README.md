---
title: "Dispatcher protection for AEM Job Manager"
description: "The deny fragment for Dispatcher-fronted installs, how to include it last, and how to verify the API is not served."
category: "Configuration and operations"
order: 3
---
# Dispatcher protection for AEM Job Manager

The console is an **author-tier operations tool**. The package installs it under
`/apps/aem-job-manager/content/dashboard`; its JSON reads are Sling Models exporters
(`…/jcr:content/api/*.model.json`), and its writes and some reads (exports, quarantine, views,
attestation, trigger) are resource-type servlets on the same tree. None of that belongs on a CDN.

On a standard AEM as a Cloud Service project the `all` package declares
`<cloudManagerTarget>author</cloudManagerTarget>`, so it installs on Author, which is not fronted by
the publish Dispatcher. The deny fragment is still useful as defense-in-depth when you install the
console on a Dispatcher/CDN-fronted tier (a non-standard deployment) or when your project's
Dispatcher filters add broad `.model.json` or `/apps/*` allows.

This folder contains one dispatcher filter fragment (`ajm_filters.any`, beside this README). It is
documentation for the customer's own dispatcher configuration, not a Maven module and not part of
the `all` package.

## How to install it

> **Critical ordering:** include the deny fragment **last** in `filters.any`, after
> `default_filters.any` and after all project allow rules. Dispatcher evaluates rules top-to-bottom
> and the **last matching rule wins**; an allow placed after a deny overrides it.

1. Copy `ajm_filters.any` (beside this README) into your dispatcher configuration.
2. Include it after the existing `$include "./default_filters.any"` and any project allow rules:

```apache
$include "./default_filters.any"
# existing project allow rules
$include "./ajm_filters.any"
```

3. Keep rule `/9001` for the default mount and, if the console is mounted at another path, **add** a
   separate deny rule for it. Rules `/9002`–`/9004` only cover mounts under `/apps/*`
   (`/apps/*/aem-job-manager*`, `/apps/*/jcr:content/api*` and `/apps/*/_jcr_content/api*`); `/9005`
   and `/9006` cover `/conf/aem-job-manager*` and `/var/aem-job-manager*`. For a custom mount outside
   `/apps/*` (for example `/content/acme/jobs/dashboard`), add an explicit deny rule covering the
   custom page root and its `jcr:content/api` and `_jcr_content/api` subtrees, for example:
   `/9007 { /type "deny" /path "/content/acme/jobs/dashboard*" }`.

> **Proxied clientlibs note:** Because `jobmanager-dashboard` sets `allowProxy=true`, static JS/CSS
> bundles are served under `/etc.clientlibs/aem-job-manager*`. The default `ajm_filters.any` does
> not deny that path so author proxies keep working; while no job data is exposed there, the bundle
> does contain internal API paths and refusal codes. If you want the entire console footprint denied
> at the edge, add `/9008 { /type "deny" /path "/etc.clientlibs/aem-job-manager*" }`.

## How to verify it

From a network that reaches the tier where the console is installed (no AEM session, no VPN), run
this and inspect the status, Content-Type and body: a pass is any non-JSON response (typically
`403`, `404` or a login redirect); a `2xx` that returns JSON is a failure.

```bash
# must NOT return JSON — expect 403/404, or a redirect to a login page
curl -sS -D /tmp/ajm-probe.headers -o /tmp/ajm-probe.body -w '%{http_code} %{content_type}\n' \
  "https://www.example.com/apps/aem-job-manager/content/dashboard/jcr:content/api/list.model.json"
```

The console does **not** perform this check itself: an AEM JVM behind IMS or a VPN, or restricted by
egress rules, cannot reach its own public URL, so the answer would mean nothing. Run the curl above
from CI or a synthetic check outside AEM; an unreachable URL is not the same as protected. On a
standard author-only install there is no publish CDN to probe; verify the author URL requires
authentication instead.

## Why it is needed

Stock AEMaaCS filters generally deny unrouted `/apps/*` paths, but project `filters.any` files can
add broad allows that change that. The AEM archetype's editable sample, for example, permits
`.model.json` under `/content/*`:

```
/0101 { /type "allow" /extension "json" /selectors "model" /path "/content/*" }
```

That rule does not match `/apps/aem-job-manager/...` by itself, but it would expose a console mounted
under `/content/...`, and custom `/apps/*` allows can expose the default mount. The fragment keeps
the console and its API denied even if a later project rule or custom mount would otherwise allow
it.

## Notes

- Dispatcher configuration is **pipeline code** on AEMaaCS. It cannot be edited on a running
  instance, so the check has to run against the deployed configuration.
- `Cache-Control: no-store, private` is set on every API response as well. That header protects
  users from a shared cache; it is not a substitute for the deny rules, because a cache-less
  dispatcher would still forward the request.
- The fragment is not part of the AEM content package. It is deployed by the customer's Cloud
  Manager pipeline, which is the only supported path for dispatcher configuration on AEMaaCS.
