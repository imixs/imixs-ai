# How to Model BPMN AI Agents

<p class="lead">An AI Agent is modelled exactly like a human participant in a BPMN process. The difference is that the participant reasons with an LLM and interacts with the workflow through Tool Calls instead of a graphical user interface.</p>

That single idea explains most of what follows: everything you would normally do to make a task understandable to a _person_ — a clear description, a well-labelled form, meaningful event names — is exactly what makes it understandable to the _agent_. You're not configuring an AI feature; you're describing a role.

This page shows how to write that description in practice: the system prompt, the BPMN documentation fields the agent reads, the form definitions it uses to know what data to collect, and the events that end an agent run. See [AI Agents](index.md) for the underlying concept and for the Tool Calls an agent can use, and [Working with Skills](skills.md) for how to give an agent domain-specific knowledge.

---

## System Prompt

The system prompt is where you tell the agent what its role is, what it should achieve, and what data it's allowed to touch. It's attached directly to the task in the BPMN model and is only loaded once, at the start of the conversation.

### Describe the Goal, Not the Steps

A prompt for an agent is different from a prompt for a single answer. An agent works in a loop: it decides on its own which tool to call next, sees the result, and decides again.

The most common mistake is to write the prompt as a **script**: _"Analyse the document. Then call update_workitem. Then call link_workitem. Then call task_complete."_ This works as long as every case fits the script. As soon as a document doesn't fit, the agent gets lost — it skips steps, calls tools in the wrong order, or invents an outcome you never planned for.

Instead, describe the **situation** and the **goal**, and leave the path to the agent. A good agent prompt consists of five building blocks:

| Building Block             | What it says                                                    | Why it matters                                                                             |
| -------------------------- | --------------------------------------------------------------- | ------------------------------------------------------------------------------------------ |
| **Role and context**       | Who is the agent, for whom does it work, what is the situation? | With context the agent can judge cases nobody thought of.                                  |
| **Goal states**            | When is the work done? What are the possible outcomes?          | The agent knows when to stop — and that there is no other way to stop.                     |
| **Definitions**            | Which fields exist and what do they mean?                       | Fields are data, not work steps. Goals and rules can refer to them.                        |
| **Rules with reasons**     | A few clear constraints, each with a short "because".           | A model that knows _why_ a rule exists can apply it to cases you didn't foresee.           |
| **What the tools are for** | Which tool serves which purpose in _this_ task.                 | How a tool works is described by the tool itself. The prompt only connects it to the goal. |

You don't need to ask the agent to report what it did. Every tool call automatically carries a short explanation of the agent, which is written to the workflow history (see [Tracing an Agent Run](#tracing-an-agent-run)).

### Example

A prompt that extracts the data of a traffic fine and links it to the matching leasing contract:

```xml
<?xml version="1.0" encoding="UTF-8"?>
<PromptDefinition>
  <options>{"n_predict": 4096, "temperature": 0 }</options>
  <tools>update_workitem,link_workitem</tools>
  <prompt role="system"><![CDATA[
You are the assistant of the fleet management of a car rental company.
A new traffic fine has been received for one of our vehicles. You capture the
fine and link it to the leasing contract of the vehicle, so the fine can be
forwarded to the right customer.

## GOAL

Your work is done when one of these two states is reached:

A) LINKED: The FINE DATA is saved, the fine is linked to exactly one leasing
   contract, and you have called `task_complete` with a one-sentence summary.

B) REVIEW: The FINE DATA is saved, but no unique leasing contract was found.
   You answer with a short note that a manager needs to review the case.
   Do NOT call `task_complete` - a manager decides how to continue.

Every fine ends in exactly one of these two states. There is no other outcome.

## FINE DATA

Save the following fields with `update_workitem`:

 - "fine.id" (string) - the allotted fine/case ID
 - "fine.plate.number" (string) - the plate number, exactly as it appears in the document
 - "fine.violation.date" (date) - the day of the violation
 - "payment.amount" (double) - the amount to pay
 - "payment.duedate" (date) - the date by which the amount must be paid

## CONTRACT LINK

Use `link_workitem` to find the leasing contract by the plate number and link it
in one step. Pass the plate number as "id" and the fixed value "Contract" as
"$workflowgroup" in the criteria, and "contract.ref" as the refField. Example:

{"criteria": {"id": "M-AH-4524", "$workflowgroup": "Contract"}, "refField": "contract.ref"}

The result reports how many contracts were linked (linkedCount). Only
linkedCount 1 means a unique contract - state A. Any other value means state B.

## RULES

- Save only the fields listed in FINE DATA.
- Do not invent values. Only include fields for which you actually found data.
  A wrong amount or date causes more trouble than a missing one.
- Call exactly one tool per answer and wait for its result.
- Call `task_complete` only after all values were saved and the contract was linked.
]]>
</prompt>
<prompt role="user"><itemvalue>fine.summary</itemvalue></prompt>
</PromptDefinition>
```

Notice what the prompt does _not_ contain: no numbered sequence of tool calls, no instructions on how `update_workitem` works, no request to summarise each step. The agent finds the order itself — and if the contract search fails, it knows from the goal states what to do.

### Lessons Learned

These lessons come from real agent runs. Most of them apply to every prompt you write:

- **Show, don't just describe.** A tool's schema alone is rarely enough — include a concrete example of the exact argument structure, including parameters that don't vary. Smaller models tend to drop optional-looking parameters otherwise.
- **Let the tool decide, not the model's guess.** Base decisions (e.g. state A or B) on a value the tool result actually reports — such as `linkedCount` — rather than something the agent would have to count or infer itself.
- **Keep field names consistent.** The names you tell the agent to search or write must match what's actually indexed on the target process exactly — a mismatched workflow group or a differently formatted plate number won't error, it will just silently return zero matches.
- **Close the list of outcomes.** Always add _"There is no other outcome."_ Without it, an agent may invent its own — e.g. _"internal document, no further processing needed"_ — and complete the task without the data the workflow needs.
- **Avoid contradicting rules.** _"The company name of the sender (not our own company)"_ fails for a document our own company sent — the agent has to break one of the two rules, and it's unpredictable which one. Choose a neutral term that fits all cases, e.g. _"the business partner: the external company this case is about"_.
- **Give every rule a way out.** _"Our own e-mail addresses are never the sender — search further down"_ doesn't say what to do if nothing is found, and the agent takes the only address it has. Always state the result for the case the rule doesn't cover: _"If you find none, leave the field empty."_
- **Explain lists that are not meant to be filled.** If the prompt contains field lists for another purpose — like the form fields shown in the workflow list of a skill — the agent tends to fill them. Say what the list is for: _"These fields are filled by later processing steps — do not set them yourself."_
- **The prompt is a guideline, not a guarantee.** An LLM may still ignore a rule. Everything the workflow technically depends on is enforced by the workflow engine anyway. If the engine rejects a step, the agent is told the error and can correct itself — the prompt only has to make such detours rare, not impossible.

### Item Values in the System Prompt

The system prompt can contain item values of the workitem, e.g. `<itemvalue format="yyyy-MM-dd">$modified</itemvalue>`. Keep in mind that the system prompt is only loaded **once**, at the start of the conversation. Item values are resolved at that moment and don't change during the conversation. This also means: if you change the prompt in the model, conversations that are already running keep the old prompt.

---

## BPMN Descriptions

An AI Agent understands your business process the way it understands anything else — through language. Before every agent run, the platform assembles a plain-text overview of your accessible processes from their descriptions, and the LLM matches the user's request against it. This works across languages and phrasings — a user typing _"Ich brauche Urlaub"_ reliably triggers a process whose initial task is described as _"A new vacation request has been submitted by an employee"_, because the model recognizes the meaning, not just the words.

This means: **your descriptions are the agent's knowledge base.** There is no other source of truth.

BPMN models carry documentation at three levels, each serving a different purpose for the agent:

| Level                        | Location in BPMN                                      | Purpose for the Agent                                     |
| ---------------------------- | ----------------------------------------------------- | --------------------------------------------------------- |
| **Model Documentation**      | Top-level documentation of the entire `.bpmn` file    | Defines the domain — _"what area does this model cover?"_ |
| **Process Documentation**    | Documentation on the Pool or the main Process element | Describes the business purpose of a specific process      |
| **Initial Task Description** | Description field of the first Task in the process    | Describes what happens at the point of initiation         |

Think of it as a funnel: Model Documentation sets the domain, Process Documentation narrows it to a specific process, and the Initial Task Description anchors it to the concrete starting situation.

**Model Documentation** — a plain-language summary of what the model covers:

```
This model covers all HR-related processes for employees and managers,
including leave requests, expense reports, onboarding workflows
and internal approvals.
```

**Process Documentation** — describes the process in business terms, not technical steps:

```
The vacation request process handles all types of employee leave,
from standard annual leave to special occasions.
It ensures compliance with company policy and provides
a transparent approval trail.
```

**Initial Task Description** — the most specific layer. It should tell the agent _what_ the process is about, _who_ typically initiates it, and _what happens_ as a result.

Too vague:

```
Initial task for the HR department.
```

Good:

```
A new vacation request has been submitted by an employee.
The request needs to be reviewed and approved by the manager.
```

Also good — more detail helps with ambiguous cases:

```
An employee submits a request for annual leave or special leave.
The request includes the desired dates and a reason.
It is forwarded to the responsible manager for approval
and triggers a notification to HR once a decision is made.
```

The language of the description doesn't need to match the language of the user — the model resolves that automatically.

**Describe how to tell similar processes apart.** If two processes are easy to confuse — e.g. a customer _request_ and a customer _order_ — say in each description what distinguishes it from the other: _"An order usually refers to a previous offer and carries an offer or order number."_ The agent compares descriptions with each other, so the differences matter more than the similarities.

### Event Descriptions

Each event on the initial task is also visible to the agent. Event descriptions are not just labels — they are **instructions** that tell the agent when to use which event.

The agent uses these descriptions to decide between two scenarios:

- **Draft / save** — use this event when required form fields are still missing. The workitem is persisted in an intermediate state and the agent asks the user for the remaining data.
- **Submit / approval** — use this event only when all required form fields are filled. The workitem is forwarded for processing.

Write event descriptions accordingly:

**Draft event:**

```
Save as draft. Use this event when required fields are still missing.
The process is saved but not yet submitted for approval.
```

**Submit event:**

```
Submit for approval. Use this event only when ALL required fields are filled.
The request will be forwarded to the manager for review.
```

A description like `"Initial Submit used by AI Agent only"` or no description at all gives the agent no signal to work with. Always write the event description as a rule that the agent can follow.

### What Happens Without Descriptions

If descriptions are missing or too generic, the agent's behaviour becomes unpredictable:

- It may ask the user clarifying questions instead of acting directly
- It may pick the wrong process when multiple processes have similar names
- It may fail to match at all and return a text response explaining that no suitable process was found
- It may pick the wrong event (draft vs. submit) because the event descriptions provide no guidance

None of these are failures of the agent — they are failures of the model documentation. The agent can only be as good as the information it is given.

---

## Forms

If the initial task has an Imixs Form definition attached, the agent automatically reads all field definitions and includes them in the skill headers. This tells the agent which data fields belong to the process.

The agent extracts:

- **Field name** (`name`) — used as the item key when writing data to the workitem
- **Field type** (`type`) — tells the agent how to format the value (e.g. `html5date` → ISO date format)
- **Label** (`label`) — the human-readable field name shown to the user
- **Required** (`required`) — whether the field must be filled before the agent can submit

A minimal form definition looks like this:

```xml
<imixs-form>
  <imixs-form-section columns="2" label="Vacation Data">
    <item name="vacation.date" type="html5date" label="From:" required="true" />
    <item name="vacation.due"  type="html5date" label="To:"   required="true" />
  </imixs-form-section>
  <imixs-form-section columns="1" label="">
    <item name="employee.department"  type="text"     label="Department"   required="true" />
    <item name="vacation.description" type="textarea" label="Description"  required="true" />
  </imixs-form-section>
</imixs-form>
```

Layout information (columns, sections) is ignored by the agent — only the field metadata is used. The agent will extract values it already knows from the conversation and ask only for fields that are marked as `required` but not yet known.

**Tell the agent whether it should fill the form.** In a conversation where the user starts a new process, filling the form is exactly the agent's job. But if the agent only _routes_ documents to a process — e.g. an inbox agent that assigns incoming mail — the form fields of the target process are filled later by other steps. In this case, say so in the system prompt. Otherwise the agent sees the field list and starts filling it with guessed values.

---

## Ending an Agent Run

Every agent run ends with one of three BPMN events, which you configure on the event that starts the agent:

| Event                   | When it is triggered                                                                                                   | Typical target task |
| ----------------------- | ---------------------------------------------------------------------------------------------------------------------- | ------------------- |
| `agent.event.completed` | The agent called `task_complete` and the workflow accepted the completion.                                             | Completed           |
| `agent.event.callback`  | The agent answered with a text, e.g. a question to the user.                                                           | Asking / Callback   |
| `agent.event.error`     | The agent run failed — e.g. the LLM was not reachable or did not finish within the configured time or number of steps. | Error               |

```xml
<agent.event.completed>200</agent.event.completed>
<agent.event.callback>210</agent.event.callback>
<agent.event.error>300</agent.event.error>
```

### The Completion Is Checked by the Workflow

When the agent calls `task_complete`, it only _requests_ the completion. The completion event is then processed like any other workflow event — with all plugins, validations and model rules. If the workflow rejects it, the agent is told the error message and gets another chance: it can correct its data or ask the user instead.

For you as a modeller this means: you can rely on the workflow rules. If the completion event requires a field, the agent cannot bypass it by mistake — at worst it needs an extra step.

### Always Model an Error Event

Model an error event and an error task for every agent. If no error event is configured, a failed agent run leaves the workitem in its current task — without any visible hint for the user.

The error message is available in the items `agent.error_message` and `agent.error_code`. Use it in the history text of the error event, so the error is visible without access to the server log:

```
AI agent failed: <itemvalue>agent.error_message</itemvalue>
```

---

## Tracing an Agent Run

Every tool call of the agent is written to the workflow history — together with a short explanation of _why_ the agent made this call and the result of the call. A typical history looks like this (newest entry first):

```
♻ task_complete: Document data and workflow assignment saved.
✓ Completion requested
♻ update_workitem: Assigned the offer of Polystanz AG to the workflow 'Offer'.
✓ 3 data fields updated, 0 skipped.
✗ task_complete: Error
Invalid model tag in event 200
♻ task_complete: Document data saved, no further processing required.
✓ Completion requested
♻ update_workitem: Saved the document data of the offer to Polystanz AG.
✓ 9 data fields updated, 0 skipped.
```

Read from bottom to top, this history tells a complete story: the agent saved the document data, tried to complete without assigning a workflow, was stopped by the workflow engine (`✗`), assigned the workflow and completed successfully.

The history is your most important tool for improving a prompt. If the agent takes detours, the explanations usually show _why_ — in the example above, the agent believed an offer of its own company needed no further processing. That is a hint that the prompt should state: _"Every document ends in exactly one of these states — including documents created by ourselves."_

---

## Summary: Modelling Checklist

Before deploying a BPMN model that the AI Agent should work with, verify the following:

**System Prompt**

- [ ] The prompt describes the **role** and the **situation** of the agent
- [ ] All possible **outcomes** are described as goal states, followed by _"There is no other outcome."_
- [ ] Fields are listed in their own section with name, type and meaning
- [ ] Every rule that forbids something also says what to do instead
- [ ] The prompt contains no contradicting rules
- [ ] Tool calls with structured arguments are shown with a concrete example
- [ ] Decisions are based on values the tools report, not on the agent's guess
- [ ] Lists that the agent must not fill (e.g. form fields of other processes) are explained
- [ ] The `tools` tag lists only the tools the agent needs

**BPMN Descriptions and Forms**

- [ ] The **Model Documentation** describes the domain covered by the model
- [ ] The **Process Documentation** is filled in with a business-level summary for each process
- [ ] The **Initial Task Description** clearly states what the process is, who starts it, and what it achieves
- [ ] Descriptions of similar processes say what distinguishes them from each other
- [ ] All **Event Descriptions** on the initial task clearly state when the agent should use that event
- [ ] The **draft event** description instructs the agent to use it when required fields are missing
- [ ] The **submit event** description instructs the agent to use it only when all required fields are filled
- [ ] A **Form Definition** is attached to the initial task if the process requires structured data input
- [ ] All form fields that must be filled before submission are marked as `required="true"`
- [ ] All descriptions are written in full sentences, not labels or identifiers
- [ ] Descriptions are consistent across all processes in a model to avoid ambiguity

**Agent Events**

- [ ] `agent.event.completed`, `agent.event.callback` and `agent.event.error` are configured
- [ ] An **error task** exists, and the history text of the error event shows `agent.error_message`
- [ ] A test run was traced in the workflow history and the explanations of the agent make sense
