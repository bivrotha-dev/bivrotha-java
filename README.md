# Bivrotha Java SDK

Server-side Java client for Bivrotha: consent-gated events, identify with contact tokenisation, and profile reads. Java 11+, zero dependencies.

## Install

Not on Maven Central yet. Build and install locally from the mirror:

```
git clone https://github.com/bivrotha-dev/bivrotha-java && cd bivrotha-java && gradle publishToMavenLocal
```

Then `implementation("com.bivrotha:bivrotha:0.1.0")` with `mavenLocal()` in your repositories.

## Usage

```java
import com.bivrotha.Bivrotha;
import java.util.List;
import java.util.Map;

Bivrotha bv = Bivrotha.builder()
        .baseUrl("https://edge.bivrotha.com")
        .apiKey(System.getenv("BV_SECRET"))
        .propertyId(System.getenv("BV_PROPERTY"))
        .build();

bv.setConsent("analytics"); // fail-closed: nothing is sent before this
bv.track(new Bivrotha.Event("purchase", Map.of("value", 42), Bivrotha.Subject.account("u1"), "analytics"));
bv.identify(Bivrotha.Subject.account("u1"), new Bivrotha.Contact("a@b.com", null), null, null);
Map<String, Object> f = bv.features("u1", List.of("intent"), "personalization");
```

Failures throw `BivrothaException` with `status()`, `code()`, `fields()`, `requestId()`, `docs()` and
`retryable()`, read from the API error shape `{error, message, fields, requestId, docs}`.

## API

| Method                                                                                                 | Does                                                                                                                              |
| ------------------------------------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------------------------------------- |
| `Bivrotha.builder()`                                                                                   | `baseUrl`, `apiKey`, `propertyId`, `clientCredentials(id, secret)`, `maxRetries`, `httpClient`, `sleep`                           |
| `setConsent(String...)`                                                                                | Granted purposes                                                                                                                  |
| `track(Event)`                                                                                         | `true` if sent                                                                                                                    |
| `batch(List<Event>)`                                                                                   | Number sent                                                                                                                       |
| `identify(Subject, Contact, Map traits, String purpose)`                                               | Links ids, tokenises contacts                                                                                                     |
| `features(subject, patterns, purpose)`                                                                 | Profile features                                                                                                                  |
| `recommend(RecommendRequest)`                                                                          | The one recommend body (`POST /v1/recommend`); `extra` carries `strategy`, `itemId`, `candidateIds`, `filters`, `rules`           |
| `flag(key, subject)`, `flagValue(key, subject, fallback, type)`, `flagDecision(...)`, `refreshFlags()` | Local flag evaluation (ruleset v2, `GET /v1/flags`, ETag re-read every `flagsTtl`); needs the `personalization` purpose           |
| `revoke(subject, purposes, erase)`                                                                     | `POST /v1/consent/revoke`: withdraws purposes (all when null)                                                                     |
| `flushOffline()`                                                                                       | With `offlineDir(path)`, transiently failed sends wait in an outbox and replay in order                                           |
| `tokenUrl(url)`                                                                                        | Client-credentials endpoint, default `https://app.bivrotha.com/api/oauth/token`                                                   |
| `Bivrotha.normalizeContact(Contact)`                                                                   | Email and phone normalisation                                                                                                     |
| `lookalike(context, options)`, `lookalikeScore(seed, options)`                                         | `POST /v1/lookalike`, `POST /v1/lookalike/score`; a known user needs a secret key (else `ForbiddenException`, code `server_only`) |
| `aspects().list/all/get/domains/setOverride/clearOverride`                                             | Aspect catalogue (management API, `/api/v1/aspects`); `all` is a lazy `Stream`                                                    |
| `getConsent(subject)`                                                                                  | `GET /v1/consent/{subject}`: stored consent of the person the subject belongs to (all linked ids)                                 |
| `jobs().list/get/cancel/wait`                                                                          | Management jobs (`/api/v1/jobs`); `wait` polls until the job has ended                                                            |
| `paginate(path, query)`                                                                                | Lazy `Stream` over every item of any management list (`nextCursor` followed, sort kept)                                           |
| `billing()`, `installVocabulary(version, merge)`                                                       | `GET /billing` (with `devLookups`), `POST /schemas/vocabulary`                                                                    |
| `dsrExportLink(id, params)`, `logDrainsCreate(params)`, `operatorAccessApprove(id, null)`, ...         | Every other management operation (about 100: `dsr*`, `rights*`, `limits*`, `logDrains*`, `properties*`, `connectors*`, `interests*`, `recommendBulk*`, ...), named for the Node call. Path ids are arguments; `params` (null is fine) carries the query fields or JSON body; the result is the decoded JSON. `aspectsAllChanges` and `profilesExport` are lazy `Stream`s; `recommendBulkDownload(id)` returns the run's rows. Generated from `sdk/go/gen/mgmt_ops.json` into `AdminGen.java` |

More writes:

- `Envelopes.sendEnvelopes(ingestUrl, secret, envelopes)` (`List<Map>`; `ingestUrl` is the `ingestUrl` of `POST /integrations`): 1 to 100 signed envelopes in one request (one is posted as an object); returns one result map per envelope in request order, `lane: "anonymous"` for a single envelope the consent lane did not profile. Throws `BivrothaException` for a refused request (`bad_signature`, `too_many`). `Webhooks.signWebhook(secret, body, unixSeconds)` and `Webhooks.verifyWebhook(secret, body, header, toleranceSeconds, nowSeconds)` are the `X-Bivrotha-Signature` helpers (`t=<unix>,v1=<hex hmac-sha256 of "<t>.<body>">`; constant-time compare).
- `aliasBatch(pairs, dryRun, purpose)`: `POST /v1/alias/batch`, up to 1000 pairs per request (longer lists are chunked); each pair is a map `{anonymousId, accountId, observedAt?}`; returns `{results, counts, dryRun}`, or null without personalization consent.
- `Bivrotha.eventIdFrom("orders", "shop-1", "o-1")`: the same facts give the same UUIDv5 event id in every SDK (EV-18).
- `waitProcessed(event, timeoutMs)`: sends now with `?wait=processed` and returns `{fate, reached, waitedMs, skipped?, receipts}`; `reached` false means the wait ran out and the event is still queued.
- `batch(events, batchDefaults)` / `batchReceipts(events, batchDefaults)`: `BatchDefaults` (subject, purposes, context, sentAt, consentRef, provenance, test) is sent once. `batchReceipts` returns the edge receipts: read `Bivrotha.replayed(r)` and `Bivrotha.payloadMismatches(r)`; a duplicate entry of `r.get("events")` has `payloadMatches`, `duplicateOf` and `firstReceivedAt`.
- Trace context: `new Event(name, props, subject, purpose, traceparent)` or `try (Bivrotha.Scope s = Bivrotha.requestTraceparent(header)) { ... }` attaches a valid W3C `traceparent` to the events; an invalid one (`Bivrotha.validTraceparent` returns null) is not sent.

Errors: `BivrothaException` (`status()`, `code()`, `fields()`); subtypes `PlanUpgradeRequiredException` (402,
`requiredPlan()`), `QuotaExceededException` (429 `quota_exceeded`, never retried: `meter()`, `scope()`, `limit()`, `used()`, `resetsAt()`, `upgradeUrl()`), `InvalidCursorException` (code `invalid_cursor`: restart without the cursor), `ForbiddenException` (403).

Tests: `gradle test` (JDK 11+).

## Compatibility and support

- Feature support across every SDK: [SDK support matrix](SUPPORT-MATRIX.md). Every SDK runs the one shared conformance file (`sdk/conformance.json`, `testdata/conformance.json` in this repo): consent gating, batching, retries, UUIDv7 ids, purposes.
- Versioning: semver. Before 1.0 a minor release may change the API and says so in `CHANGELOG.md`; see the [stability promise](STABILITY.md).
- This repository is a read-only mirror of the SDK in the Bivrotha monorepo. Open issues [here](https://github.com/bivrotha-dev/bivrotha-java/issues/new?template=sdk.yml); changes land upstream and sync automatically.
