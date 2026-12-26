# Changelog

All notable changes to this SDK. Format: [Keep a Changelog](https://keepachangelog.com/en/1.1.0/); versions follow [semver](https://semver.org/) (see STABILITY.md).

## [Unreleased]

### Removed

- **Breaking:** feature flags and experiments: `Flags`, `flag`, `flagValue`, `flagDecision`, `refreshFlags` and `Builder.flagsTtl`. The SDK no longer calls `GET /v1/flags` or sends `$exposure` by itself.

### Migration

- Read flags with your flag service's SDK or OpenFeature, using the account id (else the anonymous id) as the distinct id. `track` still accepts `$exposure`.

## [0.5.0] - 2026-12-22

The deprecation-notice period and the release-candidate week were waived for this pre-1.0 release; see Migration.

### Added

- Identifier helpers (shared vectors, `identifierHelpers`): `com.bivrotha.Identifiers`: `normalizeEmail`, `normalizePhone`, `hashIdentifier`, `scrubPii`.
- Signed envelopes (IN-P22): `Envelopes.sendEnvelopes(ingestUrl, secret, envelopes)` posts 1 to 100 envelopes (an object for one, an array for more) to a connector source, signed like a webhook (`X-Bivrotha-Signature: t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">`), and returns one result per envelope in request order; a refused request throws `BivrothaException` (`too_many` for an empty or oversized batch, without a request). `Webhooks.signWebhook` and `Webhooks.verifyWebhook` (constant-time, any `v1` of a rotated header, 300 s tolerance) are the signature helpers. No new dependency.
- Management methods for the rest of the ops the shared conformance file names: region moves (`regionMovesPlan`, `regionMovesCancel`), sandbox seed and clear, network agreement and reports, market licenses, ledger and statements, billing profile, portal, plan change, estimate and usage export, org get and update, `propertiesPromote`, interest settings and aspect coverage. `Builder.environment` (`dev` or `staging`) now also picks the data space of management calls, sent as `?environment=` (OP-12).

### Fixed

- A track with no properties sends `attributes: {}` like the other SDKs.
- Flag rules: the `known` and `unknown` condition operators (MK-20) match like `exists` and `not_exists`; the shared vectors pin them.

- Exposure epoch (AJ-83): a flag's `epoch` (raised each time an experiment on it starts or resumes) is part of the exposure memory's key, so a new epoch sends each `$exposure` again.
- `SizeEntry` and `setSizes(subject, sizes)` write the `sizes` preference (PF-72, PF-P40): an entry per garment domain and sizing system; null `system`, `scale`, `width` and `length` are left out.
- `catalogChanges(catalog, kind, after, limit)` (`GET /v1/catalogs/changes`), `catalogImport(options)`, `catalogDelete(ids, catalog, reason)` and an `effects` argument on `catalogUpsert` (`profile_only` or `none` for a history load; `all` sends nothing); reason `sold` logs a delete as a sale (MK-44).
- Every management operation of the shared conformance file as a client method (about 100: `dsr*`, `rights*`, `limits*`, `logDrains*`, `properties*`, `propertyGroups*`, `operatorAccess*`, `connectors*`, `interests*`, `requests*`, `members*`, `recommendBulk*`, `profilesExport`, `profilesAt`, ...), generated from `sdk/go/gen/mgmt_ops.json` into the `AdminGen` interface that `Bivrotha` implements; `recommendBulkDownload`, `installVocabulary(version, merge, pack)`, `aspects().get(key, depth, types, minWeight)`.
- `QuotaExceededException` (429 `quota_exceeded`, OP-45): never retried, even when the body lacks
  `retryable:false`; exposes `meter()`, `scope()`, `limit()`, `used()`, `resetsAt()` and `upgradeUrl()`.
- `jobs()`: `list(query)`, `get(id)`, `cancel(id)` and `wait(id, timeoutMs, intervalMs)` for the
  management jobs routes; `wait` throws code `job_wait_timeout` (status 0) when the time is up.
- `getConsent(subject)`: `GET /v1/consent/{subject}`, the stored consent of the person the subject
  belongs to (all linked ids).
- `getTombstone(subject)` and `liftTombstone(subject, reason)`.
- `BivrothaException.retryAfter()`: the Retry-After seconds of a 429. `erase_rate_limited` (the key's
  hourly cap on erasures) is thrown at once and is not retryable.
- `aliasBatch(pairs, dryRun, purpose)`: `POST /v1/alias/batch`, 1000 pairs per request, per-pair status,
  `observedAt`, `dryRun`; null (nothing sent) without personalization consent. `alias` now also
  defaults to the personalization purpose.
- `Bivrotha.eventIdFrom(namespace, parts...)`: deterministic UUIDv5 event ids (EV-18).
- `waitProcessed(event, timeoutMs)`: `POST /v1/events?wait=processed`; returns `{fate, reached, waitedMs,
  skipped?, receipts}`.
- `Bivrotha.BatchDefaults` and `batch(events, defaults)`: fields the events share, sent once (EV-20).
- `batchReceipts(events, defaults)` returns the edge receipts; `Bivrotha.replayed(receipts)` and
  `Bivrotha.payloadMismatches(receipts)` read them. A duplicate entry carries `payloadMatches`,
  `duplicateOf` and `firstReceivedAt`.
- W3C trace context (DX-107): `Event.traceparent` and `Bivrotha.requestTraceparent(header)` (a
  try-with-resources scope) attach a valid `traceparent` to the event; `Bivrotha.validTraceparent(v)`
  is the check. An invalid value is never sent. The active OpenTelemetry span is not read.

### Changed

- Warns once when the `apiKey` does not start with `bvk_` (`expected a bvk_ secret key`). The key is never printed.
- A server event with only an account id sends `subject {accountId}` and no `propertyIdScoped`; the
  event id never stands in for a subject.

### Migration

- A new one-time warning appears if the API key does not start with `bvk_`; use a secret key to silence it.
- A server event with only an account id now sends `subject {accountId}`; nothing to change unless you relied on the event id as the subject.

## [0.4.1] - 2026-12-19

### Added

- `org` builder option (default `BIVROTHA_ORG`) sent as `?orgId` on management calls.

## [0.4.0] - 2026-12-18

### Added

- Aspects (management API): `aspects().list(query)`, `aspects().all(query)` (lazy `Stream`),
  `aspects().get(key, depth)`, `aspects().domains()`, `aspects().setOverride(key, override)`,
  `aspects().clearOverride(key)`.
- `paginate(path, query)`: a lazy `Stream<Map<String, Object>>` over any management list; pages are
  fetched as the stream is consumed, following `nextCursor` with the caller's sort kept.
- `billing()` (includes `devLookups {used, limit}`) and `installVocabulary(version, merge)`.
- Typed errors extending `BivrothaException`: `PlanUpgradeRequiredException` (402; `requiredPlan()`,
  `feature()`), `InvalidCursorException` (code `invalid_cursor`), `ForbiddenException` (403, code kept,
  e.g. `server_only`). `BivrothaException` is no longer `final`; `BivrothaException.of(status, body)` builds the typed one.
- Lookalikes: `lookalike(context, options)` (`POST /v1/lookalike`) and `lookalikeScore(seed)`
  (`POST /v1/lookalike/score`). Answers are aggregates over at least 50 neighbours; see
  docs/lookalikes.md. Scoring a known user (`accountId`/`userId`) needs a server secret key.

## [0.3.0] - 2026-12-18

### Added

- `Bivrotha.builder().build()` reads `BIVROTHA_EDGE_URL`, `BIVROTHA_API_KEY` and
  `BIVROTHA_PROPERTY_ID` when unset (`NET_*` still work); `Bivrotha.envDefault(name)`.
- `profile` (include, keys, explain), `get/set/clearPreferences`, `alias` (merge result),
  `eventFate`, `recentEvents`, `changes` and `changeStream` (SSE, `names` = legacy).
- `features` sends `keys=`; routes come from the generated `Routes` class.
- Local flag evaluation (`flag`, `flagValue`, `flagDecision`, `refreshFlags`, `Flags`; ruleset v2, ETag re-reads), `revoke`, an offline outbox (`offlineDir`, `flushOffline`).
- `BivrothaException` parses the API error shape: `code()`, `fields()`, `requestId()`, `docs()`, `retryable()`.
- README documents every method, its edge route, retries and errors; links to the SDK support matrix and stability promise.
- Release workflow publishes to the registry when enabled (see the monorepo `docs/runbooks/sdk-releasing.md`).

### Fixed

- Client credentials go to `tokenUrl` (default `https://app.bivrotha.com/api/oauth/token`), not the edge.

## [0.1.0]

First release.
