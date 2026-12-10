# Vendors and OAG

## What a vendor is

A vendor is a factory configuration of
`io.github.rohithv16.aem.jobmanager.config.VendorOagConfig`. It answers:

- which Sling job topics belong to this vendor
- who owns the integration and what SLA applies
- whether the outbound API gateway (OAG) is healthy
- which environment variables hold the gateway credentials

Vendors appear in three places: the Vendors tab, the `vendor:<id>` scope in the Jobs filter, and
the audit metadata (`topic`).

## Create a vendor

1. Open **Tools → Operations → Web Console → OSGi → Configuration**.
2. Find **AEM Job Manager - Vendor / OAG**.
3. Create a factory configuration, for example `oag`.
4. Set the topic patterns, owner, contact and SLA.
5. Enable OAG health checks only when the base URL is reachable from the author instance.
6. Reference credential environment variables; never paste the secret.

A disabled example ships as `ui.config/.../VendorOagConfig~vendor-example.cfg.json`, and a disabled
`oag` template is included as `VendorOagConfig~oag.cfg.json`. Disabled vendors are not listed by
`/vendors`. Enable a template and replace the placeholder topic pattern, owner and endpoint with
your integration values.

## Configuration fields

| Field | Meaning |
| --- | --- |
| `vendorId` | Stable lowercase id used in URLs, scopes and audit records |
| `vendorName` | Display name |
| `topicPatterns` | Exact topics or prefixes ending in `*` (`com/mandg/oag/*`) |
| `enabled` | Include the vendor in listings and scopes |
| `displayOrder` | Sort order in the Vendors tab |
| `owner` | Business or engineering owner |
| `contact` | Support contact |
| `slaMinutes` | Expected end-to-end runtime; `0` disables SLA highlighting |
| `oagEnabled` | Call the gateway health endpoint |
| `oagBaseUrl` | Scheme + host, no trailing slash |
| `oagHealthPath` | Health path, normally `/health` |
| `oagAuthType` | `NONE`, `API_KEY`, `BEARER` or `BASIC` |
| `oagApiKeyHeader` | Header used for API-key auth |
| `oagApiKeyEnv` | Environment variable holding the API key |
| `oagBearerTokenEnv` | Environment variable holding the bearer token |
| `oagUsernameEnv` | Environment variable holding the basic-auth user |
| `oagPasswordEnv` | Environment variable holding the basic-auth password |
| `oagTimeoutMs` | Per-probe timeout |
| `oagCacheSeconds` | Health result cache |

## Credentials

The configuration stores **names**, not values:

```json
{
  "vendorId": "oag",
  "vendorName": "OAG",
  "topicPatterns": ["com/mandg/oag/*"],
  "enabled": true,
  "owner": "Data Engineering",
  "slaMinutes": 120,
  "oagEnabled": true,
  "oagBaseUrl": "https://api.oag.example",
  "oagHealthPath": "/health",
  "oagAuthType": "API_KEY",
  "oagApiKeyHeader": "X-API-Key",
  "oagApiKeyEnv": "OAG_API_KEY",
  "oagBearerTokenEnv": "",
  "oagUsernameEnv": "",
  "oagPasswordEnv": "",
  "oagTimeoutMs": 2000,
  "oagCacheSeconds": 60
}
```

Set `OAG_API_KEY` as a Cloud Manager environment variable (or an OSGi framework property for
local development). At probe time `VendorRegistry` resolves the value from the environment, adds
the header, and never logs it. `/vendors` returns only `credentialsConfigured: true|false`.

## Topic matching

Patterns are matched against the full Sling topic:

- `com/mandg/oag/import` matches the exact topic.
- `com/mandg/oag/*` matches every topic under that prefix.
- `com/mandg/*` is broad; prefer the narrowest pattern that covers the integration.

When two vendors match, the most specific pattern wins (longest literal prefix). Unmatched custom
topics fall back to the job's topic as the label and no vendor.

## Health semantics

`GET /vendors` does not perform a network call. Health is checked lazily from the Vendors tab
through the OAG endpoint and cached for `oagCacheSeconds`.

| Status | Meaning |
| --- | --- |
| `UP` | 2xx response from the health path |
| `DOWN` | Non-2xx, timeout, DNS or TLS failure |
| `UNKNOWN` | OAG disabled, no base URL, or no probe yet |
| `DISABLED` | `enabled` or `oagEnabled` is false |

A failing health probe never blocks the Jobs console. It is diagnostic information, not a circuit
breaker.

## Local development

For a local SDK, put credential values in `crx-quickstart/conf/sling.properties` or start AEM with
the environment variable exported. Do not put them in a `config.author` file; that file is packaged
into the repository and can be replicated.

## Security checklist

- [ ] `oagBaseUrl` uses HTTPS.
- [ ] Credential environment variables are scoped to author, not publish.
- [ ] `oagEnabled` is false in environments without network egress.
- [ ] Vendor `topicPatterns` do not overlap unrelated platform topics.
- [ ] Rotate tokens through Cloud Manager, not through the OSGi console.
