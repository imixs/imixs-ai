# Tool Call Handler: `aggregate_dataview`

## 1. Purpose

In a BPMN-modeled business processes you may require an aggregate figure computed over a
predefined DataView. The DataView defines a query, sort order, and a presentation identifie by its name.

`aggregate_dataview` exposes this as a **generic tool call** for an Imixs-AI Agent, so
a reporting step can be driven by a BPMN prompt definition against an existing
DataView, without the agent needing to describe search criteria itself like in the generic tool_call `aggreate_workitems`.

## 2. Design Principle: The LLM Never Computes

- LLMs are unreliable at exact arithmetic over many rows, and returning raw workitem
  data to the LLM just to have it sum a field is slow, expensive in tokens, and
  unacceptable for figures that feed billing or reporting.
- The LLM's role is limited to **deciding which aggregation to run** (which DataView,
  which filter, which field, which function) — never to perform the calculation
  itself.
- All filtering and math (sum, count, average, min, max) is executed deterministically
  in Java. Individual field values of the matched workitems are never returned to the
  LLM — only the computed scalar and bookkeeping metadata.
- Any subsequent ratio or deviation calculation (e.g. "hours booked vs. hours
  contracted") is likewise not LLM work. It belongs in a classic scripted
  adapter/event driven from the BPMN model, not inside the tool call or the prompt.

## 3. How the Workitem Set Is Obtained

Unlike a criteria-based search tool, `aggregate_dataview` takes only a `dataView`
name. The platform's `DataViewService` resolves the DataView's stored query
definition against the **current workitem** itself
(`dataViewService.parseQuery(dataViewDefinition, currentWorkitem)`), so this tool
needs no `criteria` parameter and no item-reference syntax at all — any binding to the
current workitem the DataView requires is already handled by the DataView definition,
transparently to this tool and to the LLM.

An unknown `dataView` name fails the call with a clear `QueryException` rather than
silently returning zero matches. This is a deliberate departure from some existing UI
code paths, which treat a missing DataView definition as "no data" and continue with
an empty result. A stale or misspelled DataView name in a prompt must never surface as
a silently wrong (zero) aggregate — it must be an obvious, loud failure the modeler
can fix.

Sort order (`sort.by`/`sort.reverse`) configured on the DataView is intentionally
ignored — an aggregate is order-independent, and applying sort would only cost
performance without changing the result.

## 4. The `filter` Parameter

`filter` narrows the DataView's results further, for conditions the DataView itself
does not already encode — most commonly a business field. It uses the platform's
`WorkitemHelper.matches(workitem, filter)` regex mechanism
(`(fieldname:pattern)`, combined blocks), applied **per matched workitem, after** the
DataView's query has run.

```json
"filter": "(service.billable:true)"
```

**`filter` is a required schema field, even though it is empty in most calls.** This
is a deliberate choice, not an oversight, and it is the origin of a finding later
ported to the sibling `aggregate_workitems` tool as well: in live testing against a
locally hosted model (a 14B, quantized model, at `temperature: 0`), a genuinely
optional `filter` argument was reproducibly dropped by the model in one of two
otherwise near-identical calls within the same completion — not randomly, but
consistently for that call shape, across several independent test runs. Making the
field structurally required, with an empty value meaning "no filter", removed the
failure mode entirely in subsequent testing. The working theory is that a
grammar-constrained tool-call generator (as used by llama.cpp-based inference) treats
`required` schema fields as structurally enforced, while optional fields depend
entirely on the model's own token sampling — and sampling is measurably less reliable
for the one field that changes between two very similar calls than for fields that
stay constant.

`WorkitemHelper.matches(workitem, null_or_blank)` already treats an empty filter as
"everything matches", so no handler logic needed to change for this — only the schema
and its description.

## 5. Parameters

| Parameter        | Type   | Required | Description                                                                                                                                                         |
| ---------------- | ------ | -------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `dataView`       | string | yes      | Name of the DataView to use, exactly as given in the task instructions.                                                                                             |
| `filter`         | string | yes      | Post-search condition, or an empty value if not needed. See §4. Required for reliability reasons, not because it is usually meaningful.                             |
| `aggregateField` | string | yes\*    | Name of the numeric field to aggregate (e.g. `service.hours`). \*Not required when `function` is `count`.                                                           |
| `function`       | enum   | yes      | One of `sum`, `count`, `avg`, `min`, `max`.                                                                                                                         |
| `targetField`    | string | no       | If given, the computed scalar result is written into this field on the **current** workitem. If omitted, the result is only returned to the LLM, not persisted.     |
| `matchIdsField`  | string | no       | If given, the list of `$uniqueid`s of all matched workitems is written into this field on the **current** workitem, for traceability. Independent of `targetField`. |

## 6. Write Semantics

`targetField` and `matchIdsField` are always **overwritten** on every call, never
appended to. `aggregate_dataview` represents a snapshot of a re-runnable report, not a
user-curated reference list — an accumulating list would silently grow incorrect over
repeated reporting runs.

## 7. Result Truncation and the Fast-Count Path

Like `aggregate_workitems`, the aggregate scalar is always computed over **all**
matches; only the persisted match id list (`matchIdsField`) is capped, at 500 entries
(`truncated: true` when this happens).

**Fast path for plain counts:** when `function` is `count`, `filter` is empty, and
`matchIdsField` is not requested, the handler answers directly from
`documentService.count(query)` instead of paging through and loading every matched
workitem. This is a meaningful performance optimization for large result sets, since
it avoids materializing any `ItemCollection` at all. The moment either a `filter` or a
match id list is needed, the full item-by-item path is required, since both depend on
inspecting the actual workitems — the search engine's own count has no way to know
about either.

## 8. Example Call

```json
{
  "dataView": "mandatsrapportierung-by-period",
  "filter": "(service.billable:ja)",
  "aggregateField": "service.hours",
  "function": "sum",
  "targetField": "billing.hours.billed",
  "matchIdsField": "billing.hours.billed_ids"
}
```

## 9. Example Result (`toolMessage`)

```json
{
  "function": "sum",
  "dataView": "mandatsrapportierung-by-period",
  "matchCount": 5,
  "value": 23.0,
  "aggregateField": "service.hours",
  "targetField": "billing.hours.billed",
  "matchIdsField": "billing.hours.billed_ids",
  "matchIdsStored": 5,
  "truncated": false
}
```

No individual field values of the matched workitems are ever included — only the
scalar and bookkeeping metadata.

## 10. Handler Responsibilities

1. Validate that `dataView` and `function` are present, `function` is one of the five
   supported values, and `aggregateField` is present unless `function` is `count`;
   reject with `event.setError(...)` otherwise.
2. Load the DataView definition by name; fail hard with a `QueryException` if it does
   not exist (see §3) — never fall back to an empty result silently.
3. Resolve the DataView's query against the current workitem via
   `DataViewService.parseQuery`.
4. If `function` is `count` and no `filter`/`matchIdsField` is requested, use the
   fast-count path (§7); otherwise page through the full result set in fixed-size
   batches via `DocumentService.find(query, pageSize, pageIndex)`.
5. Apply `filter` (`WorkitemHelper.matches`) per raw item, before counting or
   aggregating it — a non-matching item is skipped entirely, and this never affects
   the raw-page-size-based pagination decision.
6. Aggregate the resolved `aggregateField` values in Java (`BigDecimal`, not
   `double`) over the full filtered match set.
7. Skip non-numeric or missing field values with a warning; one bad row must not fail
   the whole aggregation.
8. If the match count exceeds the id-list cap, truncate the stored list and set
   `truncated: true`.
9. **Overwrite** `targetField`/`matchIdsField` if set — never append (§6).
10. Build the `toolMessage` result containing only the scalar and bookkeeping
    metadata — never individual field values of the matched workitems.

## 11. Guidance for BPMN Modelers

- **Name the DataView exactly as configured on the platform.** The modeler can look
  this up in the DataView admin tooling / index schema tables; the LLM has no way to
  discover or verify DataView names on its own and must never guess one.
- **Give the DataView credit for what it already selects.** If the DataView already
  restricts to the current mandate, period, and released status, say so in the prompt
  so the modeler (and, incidentally, the model) understands why no `criteria`
  parameter is needed here.
- **The exact `filter` expression**, spelled out completely, with an explicit
  instruction to pass it through unchanged — never left to the model to construct.
  Always include the `filter` key even when empty, since it is a required parameter.
- **Whether to persist the result**, and under which field name.
- **What happens after the aggregation** — ratio/deviation calculations against a
  budget or contracted value belong in a subsequent BPMN script step, not in the
  prompt or the LLM's reasoning.

For prompts that need several very similar calls (e.g. billable vs. non-billable
hours of the same period), give each call as one complete, copy-ready parameter set
rather than describing only what differs — see §4 for why this matters in practice.

### Example Prompt Fragment

```
Aggregate billable and non-billable service hours for the current mandate and period.
The DataView 'mandatsrapportierung-by-period' selects service entries for the
current mandate and reporting period.
Execute two tool calls, each exactly once, in this order.

1. Billable hours of the reporting period
   - dataView: "mandatsrapportierung-by-period"
   - filter: "(service.billable:ja)"
   - aggregateField: "service.hours"
   - function: "sum"
   - targetField: "billing.hours.billed"
   - matchIdsField: "billing.hours.billed_ids"

2. Non-billable hours of the reporting period
   - dataView: "mandatsrapportierung-by-period"
   - filter: "(service.billable:nein)"
   - aggregateField: "service.hours"
   - function: "sum"
   - targetField: "billing.hours.notbilled"
   - matchIdsField: "billing.hours.notbilled_ids"
```

## 12. Open Points for Discussion

- The `filter`-required finding (§4) is currently based on testing against one
  specific locally hosted model family. Whether it generalizes to other model
  providers used on the platform is untested; the safest current stance is to keep
  `filter` required everywhere it exists, since a required-but-empty field costs
  nothing when it works fine anyway.
- Whether `dataView` should also support `<item>itemname</item>`-style references
  (e.g. selecting the DataView name itself dynamically) has not come up in practice
  and is not currently supported — DataView names are expected to be fixed, known
  values a modeler chooses at prompt-authoring time, not values extracted at runtime.
- Precision/rounding for `avg` uses the same fixed 4-decimal, `HALF_UP` convention as
  `aggregate_workitems`, kept in sync manually since the two modules do not share
  code — worth a periodic check that this hasn't silently diverged.
