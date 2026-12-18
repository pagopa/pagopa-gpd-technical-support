# GPD Technical Support — API and recovery guide

[Versione italiana](reconciliation-ranges.it.md)

This guide describes the APIs implemented by `pagopa-gpd-technical-support`, the persistent range worker and the Cosmos data used to manage and verify reconciliation. Examples are illustrative: replace dates and identifiers with those required for the intended execution. Timestamps are in UTC.

## 1. Available APIs and access

The following paths are relative to the application root. The default local root is `http://localhost:8080`. Through APIM, prepend the environment's base URL:

| Environment | APIM base URL |
| --- | --- |
| DEV | `https://api.dev.platform.pagopa.it/gpd-technical-support/v1` |
| UAT | `https://api.uat.platform.pagopa.it/gpd-technical-support/v1` |
| PROD | `https://api.platform.pagopa.it/gpd-technical-support/v1` |

| Method and path | Purpose | Successful response | Publication |
| --- | --- | --- | --- |
| `POST /internal/position-status-reconciliation/ranges` | Persist an inclusive range for the worker to process | `202`, range summary | Generated business API contract / APIM |
| `GET /internal/position-status-reconciliation/ranges/{executionId}` | Read progress | `200`, range summary | Generated business API contract / APIM |
| `POST /internal/position-status-reconciliation` | Submit daily reconciliations directly | `202`, acceptance and run references | Generated business API contract / APIM |
| `GET /info` | Application name, version and environment | `200`, application information | Runtime controller; excluded from the current generator's selection |

The range controller requires `reconciliation.cosmos.enabled=true` (the current application default). If disabled, its routes are not registered.

Use the range GET to monitor progress; use authorized Cosmos access for details.

## 2. How range recovery works

1. The range POST validates the request and persists a summary in Cosmos. HTTP `202` means acceptance, not completion.
2. A separate persistent worker discovers `CREATED` and `RUNNING` summaries for its environment.
3. The worker acquires a renewable lease and processes the range one day at a time.
4. It checks for an existing daily run. A valid `DONE` run can be reused; when a new submission is needed, the worker invokes the daily API with `force: false`.
5. The daily reconciler reads APD candidates, searches Biz for positive events, invokes GPD's PAY recovery flow and persists results and reports.
6. The worker associates the daily run with the range and records the completed checkpoint together with summary progress in a single Cosmos transaction.
7. After the last day, the range becomes `COMPLETED` and the lease is released.

The API process and worker are separate Deployments. The worker must be active for a queued range to advance. Each worker process handles one range at a time; leases coordinate ownership of an individual range. They do not provide a global lock across distinct ranges with overlapping dates or services.

## 3. Start a range

### 3.1 Choose dates and services

`from` and `to` are inclusive calendar dates in `YYYY-MM-DD` format, with `from <= to`. The configured minimum delay applies: by default, the most recent allowed day is yesterday according to the application's UTC clock. Supported services are `ACA`, `GPD` and `WISP`; select only those to recover.

The minimum delay is configurable through `RECONCILIATION_MIN_PROCESSING_DELAY_DAYS` (default `1`).

`environment` is determined by the server and must not be included in the request. The range API does not expose `force`. Unlike the direct daily API, the total range duration is not constrained by the maximum daily request window: the worker submits one day at a time.

Recovery can invoke PAY and modify debt position and payment option states. A day without eligible candidates can complete successfully with all counters at zero.

### 3.2 Authentication and idempotency headers

Use the following headers for calls through APIM:

| Header | Usage |
| --- | --- |
| `Ocp-Apim-Subscription-Key` | A valid subscription key for the selected environment; shown as `<SUBKEY>` in the DEV examples |
| `Content-Type: application/json` | POST request body format |
| `Idempotency-Key` | Required on the range POST: 1 to 128 visible ASCII characters, without spaces |

Choose one key per intended operation and retain it with the body. A retry of the same operation must use the same key and parameters; a different key identifies a new range request. The progress GET does not require `Idempotency-Key`.

### 3.3 Submit the request

Request:

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation/ranges HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Idempotency-Key: range-dev-example-001
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"]
}
```

Body fields:

| Field | Meaning |
| --- | --- |
| `from` | First day to process, inclusive, in `YYYY-MM-DD` format |
| `to` | Last day to process, inclusive; must be equal to or later than `from` |
| `serviceTypes` | Services to reconcile: `ACA`, `GPD`, `WISP`; services are normalized by removing duplicates and sorting |

Expected response: **HTTP 202 Accepted**. Example `Location` header: `ranges/11111111-2222-3333-8444-555555555555`.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "CREATED",
  "currentDay": "2026-01-20",
  "totalDays": 2,
  "completedDays": 0,
  "remainingDays": 2,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:00Z",
  "completedAt": null,
  "lastError": {}
}
```

The response includes a relative `Location`, for example `ranges/11111111-2222-3333-8444-555555555555`. The worker may already have advanced the range before the response is returned: `CREATED` is not the only possible state in a successful response.

If the connection times out, repeat **the same request with the same key**. Do not generate a new key just because the response did not arrive.

### 3.4 Check progress

The range UUID returned by the POST is the identifier to use in the GET. It differs from daily run identifiers.

Request, without a body:

```http
GET /gpd-technical-support/v1/internal/position-status-reconciliation/ranges/11111111-2222-3333-8444-555555555555 HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
```

Expected response during processing: **HTTP 200 OK**.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "RUNNING",
  "currentDay": "2026-01-21",
  "totalDays": 2,
  "completedDays": 1,
  "remainingDays": 1,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:10Z",
  "completedAt": null,
  "lastError": {}
}
```

Repeat this GET periodically to read progress. If the state is `CREATED` or `RUNNING`, processing has not finished. Stop automatic monitoring when the state becomes `COMPLETED`, `FAILED` or `BLOCKED` and interpret the outcome using section 4.

Closing the client or a GET timeout does not cancel recovery. Do not repeat the POST to check progress.

### 3.5 Check completion and business results

Repeating the same GET after completion should return **HTTP 200 OK** with the following body:

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "COMPLETED",
  "currentDay": null,
  "totalDays": 2,
  "completedDays": 2,
  "remainingDays": 0,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:20Z",
  "completedAt": "2026-12-16T10:00:20Z",
  "lastError": {}
}
```

Verify the returned identity, environment, dates and services. For `COMPLETED`, expect `completedDays == totalDays`, `remainingDays == 0`, `currentDay == null` and a populated `completedAt`.

For detailed verification, follow each day's Cosmos checkpoint reference to the daily run and reports (section 7). Completion means every day has passed checkpoint validation; it does not mean every candidate has a positive event or requires PAY.

## 4. Response fields and range states

| Field | Meaning |
| --- | --- |
| `executionId` | Range UUID; identifier for the GET and partition key of the range container |
| `environment` | Environment selected by the server (`dev`, `uat`, `prod`) |
| `from`, `to`, `serviceTypes` | Immutable scope; services are deduplicated and sorted |
| `status` | Orchestration state, not the debt position state |
| `currentDay` | Day currently being coordinated; `null` after completion |
| `totalDays` | Inclusive number of calendar days |
| `completedDays` | Days whose checkpoint has been persisted |
| `remainingDays` | Days still without a checkpoint; includes the current day |
| `createdAt`, `updatedAt` | Creation and latest persisted update timestamps, in UTC |
| `completedAt` | Completion timestamp; otherwise `null` |
| `lastError` | `{}` when absent; otherwise details such as `code`, `message`, `day`, `at` |

Range day counters do not represent a percentage of positions processed: a large day may take time without increasing `completedDays`.

| Range state | Meaning | Operational action |
| --- | --- | --- |
| `CREATED` | Request persisted, awaiting acquisition | Monitor; if it remains queued, check the worker |
| `RUNNING` | Range started with days still to complete | Check the current day and run; this state alone does not prove a worker is active |
| `COMPLETED` | Every day has a checkpoint | Verify counters/reports when needed |
| `FAILED` | Daily run failed or the API definitively rejected submission | Inspect `lastError`, daily run errors and logs |
| `BLOCKED` | Cannot safely advance: for example, ambiguous submission, changed run, timeout or invalid counters | Inspect persisted dispatch, run and logs before intervening |

The worker discovers only `CREATED` and `RUNNING` ranges. Repeating the POST does not restart `FAILED`, `BLOCKED` or `COMPLETED` ranges. `STOPPED` is an internal worker result, not a persisted range state.

Example response from the same GET when a daily run has failed: **HTTP 200 OK**. Reading the resource succeeded; processing failure is indicated by `status` and `lastError` in the body.

```json
{
  "executionId": "11111111-2222-3333-8444-555555555555",
  "environment": "dev",
  "from": "2026-01-20",
  "to": "2026-01-21",
  "serviceTypes": ["GPD"],
  "status": "FAILED",
  "currentDay": "2026-01-21",
  "totalDays": 2,
  "completedDays": 1,
  "remainingDays": 1,
  "createdAt": "2026-12-16T10:00:00Z",
  "updatedAt": "2026-12-16T10:00:15Z",
  "completedAt": null,
  "lastError": {
    "code": "DAILY_RUN_FAILED",
    "message": "Inspect the failed daily run",
    "day": "2026-01-21",
    "at": "2026-12-16T10:00:15Z"
  }
}
```

| `lastError` field | Meaning |
| --- | --- |
| `code` | Diagnostic code identifying why processing stopped |
| `message` | Problem description |
| `day` | Affected day |
| `at` | UTC timestamp when the error was recorded |

Other diagnostic codes include `API_REJECTED`, `PREPARED_RUN_NOT_FOUND`, `SUBMISSION_UNKNOWN`, `DAILY_TIMEOUT` and `INVALID_DAILY_RESULT`. `DAILY_TIMEOUT` stops range monitoring of the daily run; it does not cancel a daily reconciliation already in progress.

## 5. Idempotency and expected HTTP responses

| Request | Expected result |
| --- | --- |
| New key and valid parameters | `202`, range persisted |
| Same key, dates and normalized services | `202`, same `executionId` and `createdAt`, current progress |
| Same key, only service order or duplication changes | Same range after normalization |
| Same key, different dates or effective service selection | `409`; existing range parameters remain unchanged |
| Same request after completion or failure | Existing range returned, without reset |
| Different key, same scope | New range; existing daily runs may still be reused |
| Missing/invalid key, invalid dates or unsupported services | `400` |
| GET with unknown UUID or a range from another environment | `404` |
| GET with malformed UUID | `400` |
| Missing/invalid gateway credential | Gateway authentication/authorization error, typically `401` or `403` |
| Infrastructure or unhandled error | Server error; inspect logs and reuse the original key for any retry |

Application errors use `ProblemJson` fields: `title` (problem summary), `status` (HTTP code) and `detail` (specific explanation). Gateway errors may use a different format.

### 5.1 Idempotency key conflict example

After creating the range in section 3, reusing the same key while changing `to` causes a conflict:

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation/ranges HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Idempotency-Key: range-dev-example-001
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-22",
  "serviceTypes": ["GPD"]
}
```

Expected response: **HTTP 409 Conflict**. Illustrative `ProblemJson` body; the actual `title` and `detail` text depends on the error returned by the application:

```json
{
  "title": "Conflict",
  "status": 409,
  "detail": "The idempotency key is already associated with a range with different parameters."
}
```

| Error field | Meaning |
| --- | --- |
| `title` | Problem summary |
| `status` | HTTP error code; distinct from the range state |
| `detail` | Description of the specific cause |

The original range is not modified. To retry the original request, restore the original body and retain the key; to request a new range, use a new key.

Different service combinations produce different daily logical keys: `GPD` and `GPD|WISP` are distinct even on the same day. This does not guarantee disjoint candidates. Avoid overlapping recoveries without first checking existing runs.

## 6. Direct daily reconciliation API

`POST /internal/position-status-reconciliation` starts or evaluates daily runs without creating a range summary or checkpoints. For multiple days with persistent progress tracking, prefer the range POST.

```http
POST /gpd-technical-support/v1/internal/position-status-reconciliation HTTP/1.1
Host: api.dev.platform.pagopa.it
Ocp-Apim-Subscription-Key: <SUBKEY>
Content-Type: application/json

{
  "from": "2026-01-20",
  "to": "2026-01-20",
  "serviceTypes": ["GPD"],
  "force": false
}
```

The body uses `from`, `to` and `serviceTypes` as described in section 3. In addition, `force` requests a new execution for a day already in `DONE`; the default is `false`. It does not replace a run still in `CREATED` or `RUNNING`.

Expected response: **HTTP 202 Accepted**.

```json
{
  "accepted": true,
  "runs": [
    {
      "day": "2026-01-20",
      "serviceTypes": ["GPD"],
      "logicalRunKey": "2026-01-20__GPD",
      "executionId": "2026-01-20__GPD__20261216T100000Z",
      "status": "CREATED"
    }
  ]
}
```

`accepted` confirms that the request was handled. `runs` contains a reference for each included day, not the final results. The direct API can submit multiple days asynchronously and does not provide the range worker's sequential progress management.

| Daily response field | Meaning |
| --- | --- |
| `accepted` | Confirms request handling; does not indicate completion |
| `runs` | Run references for the requested days |
| `runs[].day` | Run day |
| `runs[].serviceTypes` | Normalized services for the run |
| `runs[].logicalRunKey` | Logical key composed of day and services; identifies the current document |
| `runs[].executionId` | Identifier for the individual daily attempt, used to correlate reports and logs; distinct from the range UUID |
| `runs[].status` | Run state or `SKIPPED` outcome when a completed run is reused |

Date validation, supported services and the minimum delay also apply here. The default maximum direct request window is **3 days**, configurable through `RECONCILIATION_MAX_PROCESSING_WINDOW_DAYS`. `force` defaults to `false` when omitted. The 3-day limit is inclusive: `2026-01-20` through `2026-01-22` is 3 days; through `2026-01-23` is 4 days and, with the default limit, the request is rejected with HTTP `400`. This limit does not apply to the total range duration.

| Existing daily run | `force: false` | `force: true` |
| --- | --- | --- |
| None | Create and start a run | Create and start a run |
| `CREATED` / `RUNNING` | Return the existing run; no duplicate start | Return the existing run; no duplicate start |
| `DONE` | Return `SKIPPED` with the existing execution ID | Replace with a new execution and restart |
| `FAILED` | May start a new execution | May start a new execution |

Concurrent requests are arbitrated through conditional Cosmos writes. The losing request may return the current state of the run acquired by the other request. `SKIPPED` is the response outcome for reuse: the persisted successful run document remains `DONE`.

| Daily state | Meaning |
| --- | --- |
| `CREATED` | Run created, awaiting processing |
| `RUNNING` | Daily processing in progress |
| `DONE` | Daily processor finished; counters and reports may still contain errors for individual candidates |
| `FAILED` | Run failed; inspect `errorCode`, `errorMessage` and logs |
| `SKIPPED` | Outcome in the POST response when a `DONE` run is reused; the persisted document remains `DONE` |

The range worker refuses to advance if technical error counters are nonzero and stops if it observes a `FAILED` run.

Repeating the example call with `force: false` after the run becomes `DONE` should return **HTTP 202 Accepted**, with the same daily identifier and `SKIPPED`:

```json
{
  "accepted": true,
  "runs": [
    {
      "day": "2026-01-20",
      "serviceTypes": ["GPD"],
      "logicalRunKey": "2026-01-20__GPD",
      "executionId": "2026-01-20__GPD__20261216T100000Z",
      "status": "SKIPPED"
    }
  ]
}
```

Do not force a daily run referenced by an active range: replacing it changes its identity/ETag and can invalidate the link. Consult the corresponding container for detailed state and results.

## 7. Cosmos containers and identifiers

The following names are project defaults. Check deployed configuration before accessing another environment. The three output containers belong to the **`gpd_db`** database in the configured reconciliation Cosmos account; in DEV the account is `pagopa-d-weu-gps-cosmos-account`.

| Container | Partition key | Contents |
| --- | --- | --- |
| `gpd-reconciliation-range-runs` | `/executionId` | Range summaries, lease/dispatch and completed-day checkpoints |
| `gpd-reconciliation-runs` | `/day` | Current daily run for a day and normalized services, execution identity, state, counters and errors |
| `gpd-reconciliation-reports` | `/pk` | Detailed payment option outcomes associated with a daily run |
| `biz-events` in database `db`, configured Biz account | Defined by the Biz source schema | Input business events searched for positive evidence; not reconciler output |

The Biz account is separate from the reconciliation output account. Endpoint, database and container are configured through `RECONCILIATION_BIZ_COSMOS_*`. The reconciler reads it looking for `eventStatus = "DONE"` and matching creditor/notice identifiers (`creditor.idPA`, `debtorPosition.noticeNumber`): Biz events are not progress records. APD is PostgreSQL, not Cosmos, and provides candidate positions/options. The PAY flow applies recovery to GPD; reports do not replace verification of the final APD state when needed.

### 7.1 Range summaries and checkpoints

Within partition `<range executionId>`:

- `id = "summary"`, `documentType = "RANGE"`: immutable scope, progress, timestamps and `lastError`, plus `ownerId`, `leaseExpiresAt`, `heartbeatAt` and `currentDispatch`.
- `id = "day__2026-01-20"`, `documentType = "DAY"`: completed day, `serviceTypesKey`, `dispatchIntentId`, `dailyRun` reference, a copy of `dailyCounters` and completion timestamp.

`currentDispatch` persists submission intent and the associated daily run. `PREPARED`, `ACKNOWLEDGED` and `OBSERVED` describe dispatch tracking, not the range state. They let the worker compare persisted intent with an existing run after a restart, avoiding blind resubmission.

The checkpoint's `dailyRun` field contains `container`, `partitionKey`, `id`, `executionId` and `etag`. Follow that reference; do not use the range UUID as the daily execution ID. Summary update and checkpoint creation take place in a transactional batch within the same partition. ETags protect concurrent updates and snapshot consistency.

Example checkpoint excerpt:

```json
{
  "id": "day__2026-01-20",
  "documentType": "DAY",
  "executionId": "11111111-2222-3333-8444-555555555555",
  "day": "2026-01-20",
  "serviceTypesKey": "GPD",
  "status": "COMPLETED",
  "dailyRun": {
    "container": "gpd-reconciliation-runs",
    "partitionKey": "2026-01-20",
    "id": "2026-01-20__GPD",
    "executionId": "2026-01-20__GPD__20261216T100000Z",
    "etag": "<COSMOS_ETAG>"
  },
  "dailyCounters": {
    "scanned": 10,
    "positiveEventsFound": 10,
    "reconciliationCases": 10,
    "recovered": 10,
    "notRecovered": 0,
    "manualRequired": 0,
    "technicalFailures": 0,
    "payExecuted": 10,
    "payFailed": 0
  }
}
```

### 7.2 Daily runs

For a day and service set:

- Partition key: `2026-01-20`.
- Document `id` / `logicalRunKey`: `2026-01-20__GPD`, or `2026-01-20__GPD|WISP` for the combined selection.
- Daily `executionId`: for example `2026-01-20__GPD__20261216T100000Z`; it is not a UUID.

The document contains `status`, services, business counters, `createdAt`, `updatedAt`, `startedAt`, `completedAt`, `errorCode` and `errorMessage`. It is the current document for that logical key, not an append-only history of every attempt. An allowed rerun can replace it with a different execution. Retain execution IDs to correlate reports/logs and compare the checkpoint reference before interpreting a changed document.

### 7.3 Reports

`pk = <day>__<serviceType>__<bucket>`, for example `2026-01-20__GPD__3`. The bucket is computed as `CRC32(ec + "__" + nav) % reportPartitionBuckets`; the default number of buckets is 16. The report `id` is `<daily executionId>__<paymentOptionId>`.

Fields include daily `executionId`, `logicalRunKey`, day/service, APD position and option identifiers, `ec`, `nav`, `iuv`, `bizId`, initial `ppStatus`/`poStatus`, `reconciliationStatus`, `outcome`, `payInvoked`, `paySucceeded`, errors and timestamps.

| Report state | Meaning |
| --- | --- |
| `RECOVERED` | PAY recovery succeeded |
| `MANUAL_REQUIRED` | Manual handling category defined by the model; inspect the outcome |
| `TECHNICAL_FAILURE` | Biz lookup or PAY error; inspect error fields |

The current processor invokes PAY for candidates with a positive event, including eligible `INVALID` and `EXPIRED` positions. Typical outcomes include `POSITIVE_EVENT_FOUND_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_INVALID_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_EXPIRED_PAY_EXECUTED`, `POSITIVE_EVENT_FOUND_PAY_FAILED` and `BIZ_LOOKUP_FAILED`.

Candidates without a positive event increase `scanned` but do not produce reconciliation reports. Position/option states in a report describe the candidate read before recovery: a report with `ppStatus = "EXPIRED"` and `RECOVERED` does not prove the final APD position is still expired.

`ec` identifies the creditor, `nav` the notice number, `iuv` the unique payment identifier and `bizId` the source Biz event. `payInvoked` indicates whether PAY was invoked; `paySucceeded` records its outcome. For failures, use `errorCode` and `errorMessage` for diagnosis.

### 7.4 Counters and consistency checks

| Counter | Meaning in the current implementation |
| --- | --- |
| `scanned` | Candidate payment options processed, not necessarily distinct positions |
| `positiveEventsFound` | Candidates with a positive Biz event |
| `reconciliationCases` | `recovered + manualRequired + technicalFailures` |
| `recovered` | Successfully recovered candidates |
| `notRecovered` | `manualRequired + technicalFailures` |
| `manualRequired` | Candidates classified for manual handling |
| `technicalFailures` | Candidates with technical errors, including PAY failures |
| `payExecuted` | Successful PAY recoveries; not the total number of attempted calls |
| `payFailed` | Failed PAY recoveries |

Zero counters during `RUNNING` do not prove that no work has been done: final counters are persisted when the run completes or fails. A successfully completed empty day can have all counters at zero.

Checkpoint validation requires nonnegative counters, `technicalFailures == 0`, `payFailed == 0` and `notRecovered == manualRequired`. Manual cases can therefore coexist with a completed range; technical errors block its progress.

For every completed day, verify: checkpoint `COMPLETED`; referenced run `DONE`; matching daily execution ID and ETag; checkpoint counters equal to run counters. Report searches must use the **daily** execution ID, not the range UUID.

For an illustrative set of 10 eligible options, all with a positive event and successful PAY, expect `scanned = positiveEventsFound = reconciliationCases = recovered = payExecuted = 10` and all error/manual-handling counters at zero. Expect 10 `RECOVERED` reports for that daily run. When checking APD after successful full recovery, verify the expected final position/option states (for example `PAID` / `PO_PAID`), without inferring them from the pre-recovery states recorded in reports. Different datasets may produce different totals.

### 7.5 Read queries

Use authorized Cosmos tools. Populate parameters with actual identifiers. Prefer a point read when partition key and ID are known.

Summary in `gpd-reconciliation-range-runs`, partition = range UUID:

```sql
SELECT * FROM c
WHERE c.id = 'summary' AND c.executionId = @rangeExecutionId
```

Daily checkpoints in the same partition:

```sql
SELECT * FROM c
WHERE c.documentType = 'DAY' AND c.executionId = @rangeExecutionId
```

Daily run in `gpd-reconciliation-runs`, partition = date:

```sql
SELECT * FROM c
WHERE c.day = @day AND c.id = @logicalRunKey
```

Reports in `gpd-reconciliation-reports`:

```sql
SELECT * FROM c WHERE c.executionId = @dailyExecutionId
```

Selecting only by daily execution ID crosses report partitions; a cross-partition query consumes more RUs than targeted partition reads. Do not manually delete summaries, checkpoints or daily runs to retry an operation: they hold the references needed for consistency and reuse.

## 8. Worker operations and diagnosis

If the range GET shows no progress, use authorized operational tools to check worker availability, its Deployment and application logs. This information is not exposed by the reconciliation APIs.

Correlate worker logs with the range UUID and application logs with the daily execution ID / logical key. Retain `X-Request-Id` for HTTP request diagnosis.

| Symptom | Checks |
| --- | --- |
| Range stuck in `CREATED` | Worker replicas/readiness, Cosmos access, matching environment and discovery configuration |
| `RUNNING` range without visible progress | Current run, worker logs, lease owner/expiry and timestamps; the worker may also be stopped awaiting restart |
| `FAILED` | Daily run `errorCode`/`errorMessage`, range `lastError`, application logs |
| `BLOCKED` | Dispatch intent, expected daily execution, ETag/snapshot validation, counters or monitoring timeout |
| Daily run `DONE`, range blocked | Nonzero technical/PAY error counters or invalid completion data |
| No reports but day completed | Candidate and positive event counts; lack of a positive event produces no report |
| `404` through APIM | Base URL/version, operation deployment/publication, then requested ID/environment |
| `409` on range POST | Same key reused with a different scope; retain the original range and correct the intended request |

Graceful worker shutdown releases the lease and preserves the range/checkpoints; the range may remain `RUNNING` without an owner. On the next start, the worker can discover and continue incomplete ranges allowed by discovery. After an abrupt shutdown, it may need to wait for lease expiry. Stopping the worker does not stop daily reconciliation already started in the API process.

Current DEV Helm values specify one worker replica, `Recreate` strategy, discovery every `5s` with page size `10`, daily polling every `5s`, daily timeout `24h`, HTTP connection/request timeouts `3s`/`15s` and shutdown grace `30s` within a pod termination grace of `60s`. Without overrides, the application fallback for daily polling is `30s`. Check deployed configuration rather than assuming these values apply to every environment.

Restoring worker availability resumes discoverable incomplete work, not `FAILED` or `BLOCKED` records. The internal model recognizes `PAUSED` and excludes it from discovery; no pause/resume APIs exist.
