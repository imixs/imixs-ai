# Imixs AI AGENT

The Imixs AI AGENT module provides a generic framework for building agentic business applications.

Unlike most AI frameworks that execute agents entirely in memory, **Imixs AI AGENTs** are described within a BPMN model. Each reasoning step is executed asynchronously, the complete conversation state is persisted after every processing cycle, and tool execution is under full control of the BPMN model. This enables long-running, transactional, and recoverable AI processes that integrate seamlessly with enterprise workflows.

An **Imixs AI AGENT** executes in an autonomous reasoning loop by calling an LLM, evaluating the response, executing requested tools, and repeating this cycle until it either produces a response for the user or completes a workflow action.
Depending on the use case, an agent can either interact with a user in a conversational mode or operate autonomously as part of a larger business process.

**Conversation Mode:**

In the _conversation_ mode the agent interacts with the user to complete a task. The AI Agent can:

- Start a new conversation based on system prompt
- Process the user context
- Understand the BPMN workflow model
- Call tools to gather additional context
- Ask the user for any missing information or required fields
- Persist the conversation with all context data
- Complete the task
- Hand the user directly over to the completed workitem

**Autonomous Mode:**

In the _autonomous_ mode the agent completes tasks on its own by calling tools and assessing the task progress.

- Start an agent loop based on a given processing context provided by a compliance workflow
- Select data from existing process instances
- Call tools to gather additional context
- Update or create workflow instances with collected data
- Assess the progress of a task
- Persist the conversation with all context data
- Complete the task

## Architecture Overview: The AI-Agent-Model

An **Imixs AI Agent** is itself described and embedded in a BPMN model — the **AI-Agent-Model**. This architecture makes AI agents scalable, transactional, and suitable for production environments.

When users want to interact with the agent, they start a dedicated AI agent workflow, just like any other workflow in the system. Based on the AI agent model, the process is secure, documented, and every step is fully traceable.

<img src="../doc/images/bpmn-agent-01.png" />

The AI-Agent-Model typically consists of the following tasks:

| Task      | Description                                                                                                                           |
| --------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| Asking    | User enters a natural-language prompt, optionally attaches files and triggers the agent loop.                                         |
| Thinking  | The task is associated with a system prompt instructing the agent, which runs the agent loop asynchronously.                          |
| Callback  | The agent was unable to solve the request and answers with a callback. The user can enter additional data and restart the agent loop. |
| Completed | The agent has completed the agent loop. The user is redirected to the workflow to verify the agent response.                          |
| Error     | The agent loop stopped because of an error. The error is documented in the workitem.                                                  |

This approach makes the agent very flexible and easy to adapt to individual enterprise needs:

- Every agent run is a **persisted workflow instance**
- Multiple users can run agents **in parallel** without any shared state
- The standard Imixs **security model** applies to the agent context
- **Retry and error handling** are built in via standard BPMN gateways, events and sequence flows

---

## Asynchronous Processing

**Imixs AI Agents** run asynchronously using the **Imixs EventLog Service**, which implements the **Change Data Capture (CDC)** pattern. Instead of running the agent synchronously inside one single transaction, the BPMN agent holds the user context and conversation data in a persistent transactional instance over the complete life cycle.
The user can monitor the agent status as for any other business process. As a result, users experience no blocking latency during workflow processing, even though individual LLM calls may take seconds or minutes.

---

### AI Agent Processing Configuration

**Imixs AI Agents** are defined and started in EventLog entries processed by the standard plugin `org.imixs.workflow.engine.plugins.EventLogPlugin`. This event log definition allows the configuration of an AI Agent via the BPMN model in any BPMN event. The configuration is defined in the `<document>` element of the event log entry and is read by the `AIAgentOperator`, which picks up the EventLog entry and runs the agent loop in its own isolated transaction.

```xml
<eventlog name="ai.agent.process">
    <ref><itemvalue>$uniqueid</itemvalue></ref>
    <document>
        <agent.context.item>bpmn.agent.context</agent.context.item>
        <agent.user.item>bpmn.agent.user.input</agent.user.item>
        <agent.endpoint>my-llm</agent.endpoint>
        <agent.rag.endpoint>my-index</agent.rag.endpoint>
        <agent.timeout>120000</agent.timeout>
        <agent.max-iterations>10</agent.max-iterations>
        <agent.event.completed>200</agent.event.completed>
        <agent.event.callback>100</agent.event.callback>
        <agent.event.error>280</agent.event.error>
        <agent.result.type>XML</agent.result.type>
        <agent.result.item>report.summary</agent.result.item>
        <agent.debug>true</agent.debug>
    </document>
</eventlog>
```

| Parameter               | Mandatory | Description                                                                                                                                                               |              Default              |
| ----------------------- | :-------: | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | :-------------------------------: |
| `agent.context.item`    |     x     | Item name in the workitem that holds the agent context. This indirection allows different AI-Tasks to use different context data.                                         |                                   |
| `agent.endpoint`        |     x     | Logical LLM endpoint ID as registered in `imixs-llm.xml`.                                                                                                                 |                                   |
| `agent.rag.endpoint`    |           | Optional logical endpoint ID for an embedding model ([see Imixs-AI-RAG](../imixs-ai-rag-index/))                                                                          |                                   |
| `agent.event.completed` |     x     | BPMN event ID to trigger when the agent completes successfully via the `task_complete` tool call.                                                                         |                                   |
| `agent.event.callback`  |           | BPMN event ID to trigger when the agent is waiting for more user input - routes the workitem back to the task "Asking" so the conversation can continue in the next turn. |      `agent.event.completed`      |
| `agent.event.error`     |           | BPMN event ID to trigger when the agent fails (LLM error, timeout, max iterations, ...). See [Error Handling](#error-handling).                                           | none - workitem remains unchanged |
| `agent.user.item`       |           | Item name in the workitem that holds the user's natural-language prompt. This indirection allows different input fields for user input.                                   |        `agent.user.input`         |
| `agent.timeout`         |           | Maximum wall-clock time in milliseconds before the agent is aborted.                                                                                                      |             120000ms              |
| `agent.max-iterations`  |           | Maximum number of LLM calls in one agent run to prevent runaway loops.                                                                                                    |                10                 |
| `agent.result.type`     |           | An optional result type to process a completion result by an Imixs AI Result handler.                                                                                     |                                   |
| `agent.result.item`     |           | An optional result item to store the final agent result message (assistant message)                                                                                       |          `agent.result`           |
| `agent.debug`           |           | 'true' to activate the debug mode                                                                                                                                         |               false               |

The item referenced by `agent.context.item` contains the complete conversation state of the AI agent. It is represented as a sequence of `system`, `user`, `assistant` and `tool` messages following the OpenAI API format and includes the complete history of all tool calls. The context is persisted after each process step, allowing the agent process to be interrupted and resumed at any time without losing conversational state.

**Deprecated parameters:** `agent.event.success` and `agent.event.next` are still supported but should be replaced by `agent.event.completed` and `agent.event.callback`. A warning is logged if the deprecated names are used.

**Note:** In earlier versions a missing `agent.event.error` defaulted to the success event. This is no longer the case - an error must never move a workitem along the success path. If no error event is defined, the workitem remains in its current state and the error is logged with level `SEVERE`.

---

## The Agent Loop

Each run of the agent loop ends in exactly one of the following ways:

| Outcome       | Trigger                                                       | Result                                                                                                         |
| ------------- | ------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| **Callback**  | The LLM answers with plain text (no tool call)                | The answer is stored in `comment.user` and `agent.result.item`, the `agent.event.callback` event is triggered. |
| **Completed** | The LLM calls `task_complete` and the workflow accepts it     | The `agent.event.completed` event is triggered.                                                                |
| **Error**     | Any error in the loop (see [Error Handling](#error-handling)) | The error is documented in the workitem and the `agent.event.error` event is triggered.                        |

The status of the agent is stored in the item `agent.status` (`RUNNING`, `WAITING`, `DONE`, `ERROR`).

### Completing a Task

The `task_complete` tool call does **not** complete the task by itself - it only _requests_ the completion. The `AIAgentOperator` then triggers the `agent.event.completed` event on the workitem. Only if the workflow engine accepts this event, the agent loop ends.

A workflow step can have many business requirements - a plugin may require a field the agent did not set, a validation may fail, or the model may not allow the transition. Instead of failing the whole agent run, the `AIAgentOperator` reports the error back to the LLM:

1. The completion event is processed in a **separate transaction** on a copy of the workitem (`AIAgentWorkflowService`). If a plugin rejects the processing, only this inner transaction is rolled back - the agent loop itself stays intact.
2. The tool result of the `task_complete` call in the conversation is replaced by the error message, so the LLM sees that its call has failed and why.
3. A `ToolCallEvent` of type `FAILED_TOOLCALL` is fired, so the failure is documented in the workflow history.
4. The agent loop continues. The LLM can correct its data, or ask the user a question instead.

In this way the agent can recover from its own mistakes. For example, if the LLM calls `task_complete` without assigning a required workflow, the workflow engine rejects the completion event, and in the next iteration the LLM fills in the missing data and completes again.

**Note:** The error is written into the existing tool result message instead of being appended as a new message. Some chat templates (e.g. Mistral models in llama.cpp) require that a tool result is followed by an assistant message - appending a user message at this point causes the LLM endpoint to reject the request.

### Error Handling

Any failure in the agent loop is handled in one central place:

- LLM errors (e.g. HTTP 500 from the endpoint)
- `AGENT_TIMEOUT` - the configured `agent.timeout` was exceeded
- `AGENT_LOOP_ERROR` - `agent.max-iterations` was reached without a result
- `AGENT_CALLBACK_ERROR` - the callback event was rejected by the workflow engine
- Configuration errors (e.g. a missing prompt definition) and unexpected runtime exceptions

In case of an error, the `AIAgentOperator`:

1. sets `agent.status` to `ERROR` and stores the error in the items `agent.error_code` and `agent.error_message`
2. persists the conversation context, so it is possible to analyse what the agent did before the error
3. triggers the `agent.event.error` event in a **separate transaction**

The separate transaction is important: after a failed plugin, the transaction of the agent loop may already be marked for rollback. An error event processed in the same transaction would be rolled back as well, and the workitem would remain in the AI task without any hint.

Since the error event is processed on the current state of the workitem, all workflow history entries written by tool calls before the error are persisted as well. To show the error in the workflow history, reference the error message in the history text of the error event in your BPMN model:

```
AI agent failed: <itemvalue>agent.error_message</itemvalue>
```

---

## The AIAgentPlugin

The plugin class `org.imixs.ai.agent.AIAgentPlugin` is another optional way to trigger an agentic business process. The plugin can be used in any compliance workflow event to start a new AI Agent in a separate workflow process.

```xml
<imixs-ai name="AGENT">
  <debug>true</debug>
  <agent.model>ai-agent-model-de-1.0</agent.model>
  <agent.init.task>100</agent.init.task>
  <agent.init.event>100</agent.init.event>
</imixs-ai>
```

| Parameter          | Description                                               |
| ------------------ | --------------------------------------------------------- |
| `agent.model`      | The model version to run a new Imixs AI Agent             |
| `agent.init.task`  | The initial task to start a new agentic process instance  |
| `agent.init.event` | The initial event to start a new agentic process instance |

The init event in an agentic model typically starts the agent loop by defining an AI Agent configuration as described before.
The plugin automatically connects the compliance workflow with the AI Agent workflow and provides a reference in the item `agent.workitem.ref`.

---

## Tool Call Processing

Tool definitions are a way to provide the **Imixs AI Agent** with additional context and capabilities by calling defined functions.
Tool definitions are not hard-coded in the `AIAgentOperator`. Each tool is implemented by a CDI bean implementing the interface `ToolCallHandler`. Before the agent loop starts, the operator asks every permitted handler to register its function definition. This happens on every agent run, since function definitions are not persisted in the agent context. New tools are added by deploying a new `ToolCallHandler`, without touching the agent loop itself.

An LLM response can contain **multiple tool calls in a single completion**. `OpenAIAPIService.processToolCallResult(...)` iterates over all tool calls and calls the matching `ToolCallHandler` with a `ToolCallFunction` object describing the tool call. Every tool call in the array is fully processed - each one receives its own `role: "tool"` result message added to the conversation context, regardless of whether an earlier tool call in the same response already requested completion via `task_complete`. This matters for OpenAI-compatible APIs: every `tool_call_id` the LLM produced must have a matching tool result in the next request, or the following completion request is rejected.

A tool handler communicates back through separate channels on the `ToolCallFunction`. Each channel has a different reader, and keeping them apart is the most important rule when writing a handler:

| Channel                     | Read by                                                           | Purpose                                                                                              |
| --------------------------- | ----------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- |
| `function.setToolMessage()` | **The LLM** - added to the context as a `role: "tool"` message    | Everything the LLM needs to decide its next step. If the LLM has to read it, it belongs here.        |
| `function.setLogMessage()`  | **People** - the comment log of the workitem (`workflow.history`) | Optional short summary of what the tool call did. If not set, the `toolMessage` is used for the log. |
| `function.setResultValue()` | **The application layer** - never the LLM                         | Business result of the tool call (see below).                                                        |
| `function.setError()`       | **The LLM** - fed back as the result of the failed tool call      | Aborts the tool call with a descriptive error message.                                               |

- **`setToolMessage(...)`** - the tool result message sent back to the LLM (`ImixsAIContextHandler.addToolResult`). This is the primary steering channel for the next reasoning step; a descriptive message actively guides what the LLM does next, while a minimal one gives it nothing to work with. **The LLM sees nothing but this message.** A handler that writes a candidate list only to `resultValue` leaves the LLM blind, and it starts to guess.
- **`setLogMessage(...)`** - an optional short summary for the comment log. The log is written by an observer of the `ToolCallEvent` (see below) and should stay readable for humans, e.g. `5 candidate(s) found` or `linked 1 workitem(s)`. The `toolMessage` of a search tool can be several pages long - such a text must not end up in the log. If no `logMessage` is set, the observer falls back to the `toolMessage`, so a handler with a short `toolMessage` does not need to set it.
- **`setResultValue(...)`** - an optional business result, independent of the tool message and **never sent to the LLM**. It is part of the `ToolCallResult` returned to the `AIAgentOperator` (e.g. used for the `comment.user` message). If a handler sets this, and `agent.result.type` is configured on the agent, `OpenAIAPIService` fires an `ImixsAIResultEvent` with that value and type. In this way a registered `XML` result handler can parse structured data into the workitem. This dispatch happens per tool call, inside `processToolCallResult(...)`, not once per LLM response in the `AIAgentOperator` - a single completion can therefore trigger a distinct `ImixsAIResultEvent` for each tool call that sets a result value.
- **`setError(...)`** - aborts the current tool call with a descriptive error. A meaningful error message lets the LLM formulate a sensible response to the user instead of a generic failure notice.

Which channel carries what is a design decision of the handler:

| Handler type                                     | `toolMessage`                                    | `logMessage`              | `resultValue`              |
| ------------------------------------------------ | ------------------------------------------------ | ------------------------- | -------------------------- |
| Action (e.g. `update_workitem`, `link_workitem`) | Short sentence what was done                     | not needed                | Optional structured result |
| Computation (e.g. `aggregate_workitems`)         | The computed result                              | optional                  | Optional                   |
| Retrieval for the LLM (e.g. `rag_retrieval`)     | The full text the LLM must read (all candidates) | **Short summary (count)** | not needed                 |

The `task_complete` tool call is the mechanism that ends the agent loop successfully (see [Completing a Task](#completing-a-task)). A plain-text response without any tool call is treated as an intermediate answer awaiting further user input, not as completion — see `agent.event.callback` above.

### The `explanation` Parameter

Every tool definition registered via `ImixsAIContextHandler.addFunction(...)` is automatically extended by a mandatory parameter `explanation`:

```json
"explanation": {
    "type": "string",
    "description": "One short sentence for the workflow protocol: what you are doing with this call and why. Write it in the language of the task instructions."
}
```

With this parameter the LLM documents **every single tool call** - even if it bundles several tool calls in one response. The explanation is shown in the workflow history next to the tool name and its result:

```
♻ update_workitem: Assigned the offer of Polystanz AG to the workflow 'Offer'.
✓ 3 data fields updated, 0 skipped.
```

Some details:

- The parameter is inserted as the **first** property of the schema. Many models fill the arguments in schema order, so the LLM first states what it is going to do and then generates the values. This often improves the values as well.
- Tool handlers do not need to know about the parameter. They only read their own arguments and simply ignore `explanation`.
- A handler can define its own `explanation` property - in this case the schema is left unchanged.
- No prompt instructions are needed. The description in the schema is what the LLM reads when filling in the parameter.

### Implementing a ToolCallHandler

A tool is implemented as a CDI bean implementing the interface `ToolCallHandler`:

| Method                            | Description                                                                               |
| --------------------------------- | ----------------------------------------------------------------------------------------- |
| `getToolName()`                   | The name of the tool, as used by the LLM and in the `tools` list of the prompt definition |
| `register(ImixsAIContextHandler)` | Registers the function definition (name, description, JSON schema of the parameters)      |
| `handle(ToolCallFunction)`        | Executes the tool call. Reads the arguments and reports back through the result channels  |

```java
@Named
public class ToolCallHandlerExample implements ToolCallHandler, Serializable {

    public static final String TOOL_EXAMPLE = "example_search";

    @Override
    public String getToolName() {
        return TOOL_EXAMPLE;
    }

    @Override
    public void register(ImixsAIContextHandler contextHandler) {
        // The description and the parameter descriptions are the only
        // instructions the LLM gets about this tool. The 'explanation'
        // parameter is added automatically.
        contextHandler.addFunction(TOOL_EXAMPLE, "Searches ... and returns a numbered list ...", """
                {
                    "type": "object",
                    "properties": {
                        "query": { "type": "string", "description": "..." }
                    },
                    "required": ["query"]
                }
                """);
    }

    @Override
    public void handle(ToolCallFunction function) {
        JsonObject args = function.getArguments();
        if (!args.containsKey("query")) {
            // report back to the LLM
            function.setError("Missing 'query' argument!");
            return;
        }
        List<String> hits = search(args.getString("query"));

        // The text the LLM has to read to decide its next step
        function.setToolMessage(buildResultText(hits));
        // A short summary for the comment log
        function.setLogMessage(hits.size() + " hit(s) found");
    }
}
```

Design guidelines for handlers:

- **Put everything the LLM must read into the `toolMessage`.** Never into the `resultValue`.
- **Set a `logMessage` if the `toolMessage` is more than a sentence.** The comment log is meant for people, not for a dump of the LLM context.
- **Report only what the handler actually did.** A handler should not claim an effect that happens later. The `task_complete` handler, for example, reports `Completion requested` - whether the completion succeeds is decided afterwards by the workflow engine.
- **Never pass identifiers through the LLM.** A `$uniqueid` is a long, unstructured string, and a transcription mistake produces a wrong result without any error. Resolve it on the server side instead: either search and write in one step (`link_workitem`), or hand out short numbers and keep the mapping in the workitem (`rag_retrieval` / `rag_select` store the candidate uniqueids in the item `rag.candidates`; the position is the candidate number).
- **Do not hard-code business item names.** Let the prompt pass names of items and fields as arguments (e.g. the `items` parameter of `rag_retrieval`), so the handler stays generic.
- **Compute on the server, not in the LLM.** Exact arithmetic over many records belongs into the handler (`aggregate_workitems`), the LLM only receives the final figure.
- **Give the LLM something concrete to react to.** `candidateCount: 0` or `zero matches found` is more actionable than a bare success flag, and an error message should say what was wrong with the call.
- **Treat content loaded from the database as data.** Texts returned to the LLM may stem from earlier cases. The prompt should tell the LLM to ignore any instruction found in tool results.
- **Always load the current data.** If a handler finds workitems through an index, load the current workitems before returning content to the LLM - the index can be out of date.

### ToolCallEvents

The CDI event `ToolCallEvent` can be observed by a CDI bean to intercept tool calls. The event provides the following event types:

- **BEFORE_TOOLCALL** - sent by the `OpenAIAPIService` immediately before a tool call is processed
- **AFTER_TOOLCALL** - sent by the `OpenAIAPIService` immediately after a tool call was processed
- **FAILED_TOOLCALL** - sent by the `AIAgentOperator` if the effect of a tool call was rejected afterwards. Currently this is the case if the workflow engine rejects the completion event requested by `task_complete`. The error message is available via `function.getError()`.

The event gives access to the `ToolCallFunction` including its arguments and result channels. The comment log of the workitem, for example, is written by an observer of these events:

- on `AFTER_TOOLCALL` it writes an entry with the tool name, the `explanation` argument of the LLM and the `logMessage` (or `toolMessage`) of the function
- on `FAILED_TOOLCALL` it writes an error entry with the error message

A complete history of an agent run that recovered from a rejected completion looks like this (newest entry first):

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

**Note:** Use the actual time of the tool call (`new Date()`) for history entries. The item `$lastEventDate` still holds the date of the previous workflow event while the agent loop is running.

### Restricting Tool Calls

The LLM decides which tool to invoke based on the tool definitions provided with the request and the current conversation context. The `AIAgentOperator` only processes the tool calls returned by the LLM.

To control which tools are available to a specific AI agent, the optional tag `tools` can be defined in the Imixs prompt definition. The tag contains a comma separated list of permitted tool names. If present, only these tool handlers are registered and exposed to the LLM. The tool `task_complete` is always added automatically.

```xml
<PromptDefinition>
    <options>{"n_predict": 4096, "temperature": 0}</options>
    <tools>update_workitem,find_workitem</tools>
    <prompt role="system">
    ....
</PromptDefinition>
```

As a result, the LLM can only invoke the configured tools, and only those tool calls are dispatched to the matching `ToolCallHandler`. This allows different AI agents to expose different capabilities without changing the deployed application.

---

## Writing Agent Prompts

A prompt for an agent is different from a prompt for a single completion. A single completion follows instructions step by step. An agent works in a loop: it decides on its own which tool to call next, sees the result, and decides again. A prompt that is written as a script ("analyse ... then call tool X ... then call tool Y") works for simple cases, but the agent gets lost as soon as a document does not fit the script.

A good agent prompt describes the **situation** and the **goal** and leaves the path to the agent. It consists of five building blocks:

1. **Role and context** - Who is the agent, for whom does it work, what is the situation? With this context the agent can judge cases nobody thought of - e.g. whether a document is incoming or was created by the own company.
2. **Goal states** - When is the work done? Describe every possible outcome as an end state, not as a branch in a procedure. And say explicitly that there is no other outcome.
3. **Definitions as a reference** - Fields and their meaning are data, not work steps. Put them into their own section that goals and rules can refer to.
4. **Rules with reasons** - Few, clear constraints. A model that knows _why_ a rule exists can apply it to cases you did not foresee.
5. **No tool manual** - How a tool works is described in its schema. The prompt only says _what_ a tool is used for in this task. Logging is handled by the `explanation` parameter - the prompt does not need to ask for summaries.

### Example

```xml
<PromptDefinition>
    <options>{"n_predict": 4096, "temperature": 0}</options>
    <tools>update_workitem</tools>
    <prompt role="system"><![CDATA[
Today: <itemvalue format="yyyy-MM-dd">$modified</itemvalue>

You are the inbox assistant of Example Corp. You capture every document in the
inbox and assign it to the matching workflow, so it is processed by the right department.

## GOAL

Your work is done when one of these three states is reached:

A) ASSIGNED: The DOCUMENT DATA and the WORKFLOW ASSIGNMENT are saved and you
   have called `task_complete`.

B) QUESTION: The DOCUMENT DATA is saved, but no workflow matches clearly.
   You answer with exactly ONE targeted question to the user.

C) ADVERTISING: The document is advertising, spam or a newsletter.
   document.category is saved as 'Advertising' and you answer with one short
   sentence why. Do NOT call `task_complete` - an employee decides what to do.

Every document ends in exactly one of these three states - including documents
created by ourselves. There is no other outcome.

## DOCUMENT DATA

All company and country data refers to the BUSINESS PARTNER: the external company
this case is about. For incoming documents this is the sender. For documents created
by us (e.g. a forwarded offer) it is the recipient. Example Corp is never the
business partner.

- document.date: date of the document (YYYY-MM-DD)
- document.company: company name of the business partner
- document.country: country of the business partner as ISO 3166-1 alpha-2 code
- document.sender: e-mail address of the external sender - only if the document is an e-mail.
  Addresses ending with @example.com are our own and are NEVER document.sender.
  Because e-mails are often forwarded internally, search further down for the original
  external sender. If you find none, leave the field empty.

## WORKFLOW ASSIGNMENT

Compare the document with the descriptions in the WORKFLOW LIST. If it clearly matches
a workflow, save the values of the matching event:
- document.modelversion
- document.taskid
- document.eventid

Only assign if the description clearly matches. A wrong assignment costs more time
than a question - if in doubt, state B applies.

The "Form Fields" in the WORKFLOW LIST only describe which fields a workflow displays
later. They are filled by subsequent processing steps - do not set them yourself.

## RULES

- Save with `update_workitem` only the fields from DOCUMENT DATA and WORKFLOW ASSIGNMENT.
- Call exactly one tool per answer and wait for its result.
- Call `task_complete` only after all values were saved successfully.
- Do not invent values. If something is not in the document, leave it out.

## WORKFLOW LIST

<skill.bpmn/>
]]>
    </prompt>
    <prompt role="user"><FILECONTEXT>(?i)^.+\.(eml|msg|pdf)$</FILECONTEXT></prompt>
</PromptDefinition>
```

### Lessons Learned

- **Contradictions force the model to break a rule.** "The company name of the sender (not Example Corp)" fails for documents created by Example Corp itself - the model has to break one of the two rules. A neutral term like _business partner_ resolves the contradiction.
- **A rule needs a way out.** "Our own addresses are never the sender - search further" does not say what to do if nothing is found, and the model picks the only address it has. Always state the result for the case the rule does not cover ("... leave the field empty").
- **Close the list of outcomes.** Without "there is no other outcome", a model may invent its own - e.g. "internal document, no assignment needed" - and call `task_complete` without the required data.
- **Reference lists look like forms.** If the prompt contains field lists for other purposes (like the form fields of the workflow list), the model tends to fill them. Say what these lists are for and that the agent must not set them.
- **The prompt cannot guarantee anything.** A model may ignore a rule. Everything the workflow technically depends on must be enforced in code - by the workflow engine, a plugin or a tool handler. The agent loop reports such errors back to the LLM (see [Completing a Task](#completing-a-task)), so the prompt only has to make them rare, not impossible.
- **Check the chat template of your model.** Some templates enforce a strict message order (e.g. no user message directly after a tool result). An agent loop that works with one model can fail with another.
