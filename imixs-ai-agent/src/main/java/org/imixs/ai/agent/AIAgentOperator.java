/****************************************************************************
 * Copyright (c) 2025 Dynamixs Software Solutions GmbH and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 ****************************************************************************/
package org.imixs.ai.agent;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.imixs.ai.agent.handler.ToolCallHandlerTaskComplete;
import org.imixs.ai.api.ImixsAIContextHandler;
import org.imixs.ai.api.LLMConfigService;
import org.imixs.ai.api.OpenAIAPIService;
import org.imixs.ai.toolcall.ToolCallEvent;
import org.imixs.ai.toolcall.ToolCallFunction;
import org.imixs.ai.toolcall.ToolCallResult;
import org.imixs.ai.workflow.ImixsAIPromptService;
import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.ModelManager;
import org.imixs.workflow.engine.EventLogService;
import org.imixs.workflow.engine.WorkflowService;
import org.imixs.workflow.engine.jpa.EventLog;
import org.imixs.workflow.exceptions.AccessDeniedException;
import org.imixs.workflow.exceptions.ModelException;
import org.imixs.workflow.exceptions.PluginException;
import org.imixs.workflow.exceptions.ProcessingErrorException;
import org.imixs.workflow.exceptions.WorkflowException;
import org.openbpmn.bpmn.BPMNModel;

import jakarta.annotation.Resource;
import jakarta.annotation.security.DeclareRoles;
import jakarta.annotation.security.RunAs;
import jakarta.ejb.EJBException;
import jakarta.ejb.LocalBean;
import jakarta.ejb.SessionContext;
import jakarta.ejb.Stateless;
import jakarta.ejb.TransactionAttribute;
import jakarta.ejb.TransactionAttributeType;
import jakarta.enterprise.event.Event;
import jakarta.inject.Inject;
import jakarta.json.JsonValue;
import jakarta.persistence.OptimisticLockException;

/**
 * The AIAgentOperator processes EventLog entries with the topic
 * "ai.agent.process" and "ai.agent.start" in an asynchronous transactional
 * batch process.
 * <p>
 * For each EventLog entry the operator:
 * <ol>
 * <li>Locks the entry to prevent concurrent processing</li>
 * <li>Creates or loads the corresponding workitem</li>
 * <li>Reads the agent configuration from the EventLog data field</li>
 * <li>Restores the conversation context from the workitem</li>
 * <li>Runs the agent loop against the configured LLM endpoint</li>
 * <li>Writes progress updates into the workitem during processing</li>
 * <li>Persists the full conversation context back into the workitem</li>
 * <li>Triggers the configured success or error event on the workitem</li>
 * <li>Removes the EventLog entry</li>
 * </ol>
 * <p>
 * The AIAgentOperator distinguish two event topics.
 * <ul>
 * <li>ai.agent.process</li>
 * <li>ai.agent.start</li>
 * </ul>
 * For the topic "ai.agent.process" the operator starts the AgentLoop for an
 * existing Agent Workitem. For the topic "ai.agent.start" the operator creates
 * a new agent workitem. The 'start' mode is typically used to start a new agent
 * task from a compliance workflow. The 'process' mode is used within an agent
 * ai workflow.
 * <p>
 * The operator runs with MANAGER access since no user session is available in a
 * scheduled context.
 *
 * @author rsoika
 */
@DeclareRoles({ "org.imixs.ACCESSLEVEL.MANAGERACCESS" })
@RunAs("org.imixs.ACCESSLEVEL.MANAGERACCESS")
@Stateless
@LocalBean
public class AIAgentOperator {

    public static final String AGENT_TOPIC_PROCESS = "ai.agent.process";

    public static final String ITEM_AGENT_STATUS = "agent.status";
    public static final String ITEM_AGENT_WORKITEM_REF = "agent.workitem.ref";

    public static final String AGENT_STATUS_WAITING = "WAITING";
    private static final String AGENT_STATUS_RUNNING = "RUNNING";
    public static final String AGENT_STATUS_PENDING = "PENDING";
    public static final String AGENT_STATUS_DONE = "DONE";
    public static final String AGENT_STATUS_ERROR = "ERROR";
    public static final String AGENT_STATUS_UNDEFINED = "UNDEFINED";

    // Agent configuration keys read from the EventLog data field
    public static final String AGENT_CONFIG_CONTEXT_ITEM = "agent.context.item";
    public static final String AGENT_CONFIG_MODEL = "agent.model";
    public static final String AGENT_CONFIG_INIT_TASK = "agent.init.task";
    public static final String AGENT_CONFIG_INIT_EVENT = "agent.init.event";
    public static final String AGENT_CONFIG_USER_ITEM = "agent.user.item";
    public static final String AGENT_CONFIG_RESULT_ITEM = "agent.result.item";
    public static final String AGENT_CONFIG_RESULT_TYPE = "agent.result.type";
    public static final String AGENT_CONFIG_ENDPOINT = "agent.endpoint";
    public static final String AGENT_CONFIG_TIMEOUT = "agent.timeout";
    public static final String AGENT_CONFIG_MAX_ITERATIONS = "agent.max-iterations";
    public static final String AGENT_CONFIG_RAG_ENDPOINT = "agent.rag.endpoint";
    public static final String AGENT_CONFIG_DEBUG = "agent.debug";

    // Agent Loop Events
    public static final String AGENT_CONFIG_EVENT_COMPLETED = "agent.event.completed";
    public static final String AGENT_CONFIG_EVENT_ERROR = "agent.event.error";
    public static final String AGENT_CONFIG_EVENT_CALLBACK = "agent.event.callback";

    // Agent Error
    public static final String AGENT_ERROR_CODE = "agent.error_code";
    public static final String AGENT_ERROR_MESSAGE = "agent.error_message";

    public static final String PROMPT_FILECONTEXT = "\n\n<FILECONTEXT>^.+\\.(pdf|PDF|eml|msg)$</FILECONTEXT>";

    public static final int DEFAULT_MAX_ITERATIONS = 10;
    public static final long DEFAULT_TIMEOUT_MS = 120_000L;

    private static final Logger logger = Logger.getLogger(AIAgentOperator.class.getName());

    @Inject
    EventLogService eventLogService;

    @Inject
    WorkflowService workflowService;

    @Inject
    LLMConfigService llmConfigService;

    @Inject
    OpenAIAPIService openAIAPIService;

    @Inject
    ImixsAIPromptService imixsAIPromptService;

    @Inject
    ImixsAIContextHandler contextHandler;

    @Resource
    SessionContext ctx;

    @Inject
    AIAgentEventLogCleanupService cleanupService;

    @Inject
    AIAgentWorkflowService agentWorkflowService;

    @Inject
    Event<ToolCallEvent> toolCallEventObservers;

    /**
     * Looks up EventLog entries for the topic "ai.agent.process" and processes each
     * one in a new transaction. Uses optimistic locking to prevent concurrent
     * handling of the same entry across cluster nodes.
     */
    @TransactionAttribute(value = TransactionAttributeType.REQUIRES_NEW)
    public void processEventLog() {
        long l = System.currentTimeMillis();

        List<EventLog> events = eventLogService.findEventsByTimeout(10, AGENT_TOPIC_PROCESS);
        if (events.isEmpty()) {
            return;
        }

        logger.log(Level.INFO, "├── 🔃 processing {0} AI agent event(s)....", events.size());

        for (EventLog eventLogEntry : events) {
            try {
                logger.log(Level.INFO, "│   ├── Agent event: '" + eventLogEntry.getTopic() + "' ⇢ {0}",
                        eventLogEntry.getRef());

                if (!eventLogService.lock(eventLogEntry)) {
                    continue;
                }
                // Read agent configuration from the EventLog data field.
                // These values were written by the EventLogPlugin from the BPMN model.
                ItemCollection agentConfig = new ItemCollection(eventLogEntry.getData());

                // get Agent Workitem...
                ItemCollection agentWorkitem = null;

                // load agent workitem
                agentWorkitem = workflowService.getWorkItem(eventLogEntry.getRef());
                logger.log(Level.INFO, "│   ├── ☑️ agent workitem loaded: {0}", eventLogEntry.getRef());

                if (agentWorkitem == null) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_CONFIG_ERROR",
                            "⚠️ agent workitem not found - eventLog ref=" + eventLogEntry.getRef());
                }

                // clear defaults
                agentWorkitem.removeItem(AGENT_CONFIG_EVENT_CALLBACK);
                agentWorkitem.removeItem(AGENT_CONFIG_EVENT_ERROR);
                agentWorkitem.removeItem(AGENT_CONFIG_TIMEOUT);
                agentWorkitem.removeItem(AGENT_CONFIG_MAX_ITERATIONS);

                String endpoint = agentConfig.getItemValueString(AGENT_CONFIG_ENDPOINT);
                int completedEvent = agentConfig.getItemValueInteger(AGENT_CONFIG_EVENT_COMPLETED);
                String contextItem = agentConfig.getItemValueString(AGENT_CONFIG_CONTEXT_ITEM);

                if (endpoint.isBlank()) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_CONFIG_ERROR",
                            AGENT_CONFIG_ENDPOINT + " must not be empty! Verify BPMN event configuration.");
                }
                if (contextItem.isBlank()) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_CONFIG_ERROR",
                            AGENT_CONFIG_CONTEXT_ITEM + " must not be empty! Verify BPMN event configuration.");
                }
                if (completedEvent == 0) {
                    // check deprecated config item name
                    completedEvent = agentConfig.getItemValueInteger("agent.event.success");
                    if (completedEvent == 0) {
                        throw new PluginException(AIAgentOperator.class.getSimpleName(),
                                "AGENT_CONFIG_ERROR",
                                AGENT_CONFIG_EVENT_COMPLETED + " must not be 0! Verify BPMN event configuration.");
                    } else {
                        agentConfig.setItemValue(AGENT_CONFIG_EVENT_COMPLETED, completedEvent);
                        logger.warning(
                                "AGENT_CONFIG_ERROR: parameter 'agent.event.success' is deprecated and should be replaced by 'agent.event.completed'.");
                    }
                }

                // copy agent configuration
                agentWorkitem.copy(agentConfig);

                // Run the agent loop
                runAgentLoop(agentWorkitem);

            } catch (OptimisticLockException e) {
                logger.log(Level.INFO, "│   ├── ⚠️ unable to lock agent event: {0}", e.getMessage());
            } catch (Exception e) {
                logger.log(Level.WARNING, "│   ├── ⚠️ agent processing failed: {0}", e.getMessage());
            } finally {
                // Remove the event log entry. If the enclosing transaction has already
                // been marked for rollback (e.g. due to a PluginException from
                // processWorkItem()), a normal removeEvent() call would be rolled back
                // together with everything else - leaving the entry to be picked up
                // again and causing an infinite loop. In that case we remove it in a
                // dedicated, guaranteed-fresh transaction instead.
                if (ctx.getRollbackOnly()) {
                    cleanupService.removeEventInNewTransaction(eventLogEntry.getId());
                } else {
                    eventLogService.removeEvent(eventLogEntry.getId());
                }
            }
        }

        logger.log(Level.INFO, "├── ✅ {0} agent event(s) processed in {1}ms",
                new Object[] { events.size(), System.currentTimeMillis() - l });
    }

    /**
     * This method creates a new Agent Workitem based on a given Agent configuration
     *
     * The method expects an instance of the parent process
     * 
     * <pre>
      {@code
       <imixs-ai name="AGENT">
          <debug>false</debug>  
          <agent.model>ai-agent-calculator-de-1.0</agent.model>
          <agent.init.task>100</agent.init.task>
          <agent.init.event>100</agent.init.event>
       </imixs-ai>
        }
     * </pre>
     * 
     * @param agentConfig
     * @return
     * @throws ModelException
     * @throws PluginException
     * @throws ProcessingErrorException
     * @throws AccessDeniedException
     */
    public ItemCollection createAgent(ItemCollection agentConfig, ItemCollection workitem)
            throws AccessDeniedException, ProcessingErrorException, PluginException, ModelException {

        logger.log(Level.INFO, "├── 🔃 creating new AIAgent....");
        String model = agentConfig.getItemValueString(AIAgentOperator.AGENT_CONFIG_MODEL);
        int initTask = agentConfig.getItemValueInteger(AIAgentOperator.AGENT_CONFIG_INIT_TASK);
        int initEvent = agentConfig.getItemValueInteger(AIAgentOperator.AGENT_CONFIG_INIT_EVENT);
        ItemCollection agentWorkitem = new ItemCollection().model(model).task(initTask).event(initEvent);

        logger.log(Level.INFO, "│   ├── ModelVersion: " + model);
        logger.log(Level.INFO, "│   ├── InitTask: " + initTask);
        logger.log(Level.INFO, "│   ├── InitEvent: " + initEvent);
        logger.log(Level.INFO, "│   ├── Workitem Ref: " + workitem.getUniqueID());

        // set agent.ref
        agentWorkitem.appendItemValueUnique(AIAgentOperator.ITEM_AGENT_WORKITEM_REF, workitem.getUniqueID());
        // set workitem ref
        agentWorkitem.appendItemValueUnique("$workitemref", workitem.getUniqueID());

        // process workitem
        agentWorkitem = workflowService.processWorkItem(agentWorkitem);
        logger.log(Level.INFO, "├── ✅ AI Agent created: {0}", agentWorkitem.getUniqueID());
        return agentWorkitem;
    }

    /**
     * Runs the agent loop for a single workitem.
     * <p>
     * Restores the conversation context from the workitem. If no system message
     * exists yet, the prompt definition from the BPMN task is added as the system
     * message. The user question is then appended and the loop iterates until the
     * LLM produces a plain-text response or the timeout/iteration limit is reached.
     * The full conversation context is persisted back into the workitem on success.
     *
     * @param workitem      the AI-Task workitem
     * @param userInput     item name that holds the user's input text
     * @param endpoint      logical LLM endpoint id from imixs-llm.xml
     * @param timeout       maximum wall-clock time in milliseconds
     * @param maxIterations maximum number of LLM calls
     * @param successEvent  BPMN event ID to trigger on successful completion
     * @param errorEvent    BPMN event ID to trigger on failure or timeout
     * @throws PluginException
     */
    private void runAgentLoop(ItemCollection workitem) throws PluginException {

        String workitemId = workitem.getUniqueID();
        logger.info("├── Starting agent loop for workitem " + workitemId);

        String contextItemName = workitem.getItemValueString(AGENT_CONFIG_CONTEXT_ITEM);
        String userInputInput = workitem.getItemValueString(AGENT_CONFIG_USER_ITEM);
        if (userInputInput.isBlank()) {
            userInputInput = "agent.user.input";
        }
        String agentResultItem = workitem.getItemValueString(AGENT_CONFIG_RESULT_ITEM);
        if (agentResultItem.isBlank()) {
            agentResultItem = "agent.result";
        }

        String endpoint = workitem.getItemValueString(AGENT_CONFIG_ENDPOINT);
        long timeout = workitem.getItemValueLong(AGENT_CONFIG_TIMEOUT);
        int maxIterations = workitem.getItemValueInteger(AGENT_CONFIG_MAX_ITERATIONS);
        int eventCompleted = workitem.getItemValueInteger(AGENT_CONFIG_EVENT_COMPLETED);
        int eventError = workitem.getItemValueInteger(AGENT_CONFIG_EVENT_ERROR);
        int eventCallback = workitem.getItemValueInteger(AGENT_CONFIG_EVENT_CALLBACK);
        String resultType = workitem.getItemValueString(AGENT_CONFIG_RESULT_TYPE);
        boolean debug = workitem.getItemValueBoolean(AGENT_CONFIG_DEBUG);
        String ragEndpoint = workitem.getItemValueString(AGENT_CONFIG_RAG_ENDPOINT);

        // set defaults if param not defined
        if (eventCallback == 0) {
            // test for deprecated config item
            if (workitem.hasItem("agent.event.next")) {
                eventCallback = workitem.getItemValueInteger("agent.event.next");
                logger.warning(
                        "AGENT_CONFIG_ERROR: parameter 'agent.event.next' is deprecated and should be replaced by 'agent.event.callback'.");
            }
            if (eventCallback == 0) { // still not defined
                eventCallback = eventCompleted;
            }
        }

        if (timeout <= 0) {
            timeout = DEFAULT_TIMEOUT_MS;
        }
        if (maxIterations <= 0) {
            maxIterations = DEFAULT_MAX_ITERATIONS;
        }

        contextHandler.setDebug(debug);
        contextHandler.setRagEndpoint(ragEndpoint);

        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_ENDPOINT + "={0}", endpoint);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_CONTEXT_ITEM + "={0}", contextItemName);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_USER_ITEM + "={0}", userInputInput);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_RAG_ENDPOINT + "={0}", ragEndpoint);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_TIMEOUT + "={0}", timeout);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_MAX_ITERATIONS + "={0}", maxIterations);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_EVENT_CALLBACK + "={0}", eventCallback);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_EVENT_COMPLETED + "={0}", eventCompleted);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_EVENT_ERROR + "={0}", eventError);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_RESULT_ITEM + "={0}", agentResultItem);
        logger.log(Level.INFO, "│   ├── " + AGENT_CONFIG_RESULT_TYPE + "={0}", resultType);

        // Mark the workitem as running
        workitem.setItemValue(ITEM_AGENT_STATUS, AGENT_STATUS_RUNNING);
        long deadline = System.currentTimeMillis() + timeout;

        try {
            String userMessage = workitem.getItemValueString(userInputInput);
            // Restore conversation context from workitem.
            // importContext calls init() internally, so functions must be added afterwards.
            contextHandler.importContext(workitem, contextItemName);
            // Explizit enable tool calls
            contextHandler.enableToolCalls();

            // Seed endpoint-level defaults (e.g. required model name for Claude) as the
            // base layer, underneath whatever BPMN-level options are already present
            // (freshly loaded or restored from a previous loop iteration). This must
            // run on EVERY call, since llmOptions is transient and never persisted.
            contextHandler.mergeBaseOptions(llmConfigService.getOptions(endpoint));

            // Only initialize the system prompt on the very first call.
            // On subsequent calls the context already contains the system message
            // and we must not reset it.
            if (!contextHandler.hasSystemMessage()) {
                ModelManager modelManager = new ModelManager(workflowService);
                BPMNModel model = modelManager.getModelByWorkitem(workitem);
                ItemCollection task = modelManager.loadTask(workitem, model);
                if (task == null) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_ERROR", "BPMN Task " + workitem.getTaskID() + " not found in model!");
                }
                String taskPromptTemplate = imixsAIPromptService.loadPromptTemplateByModelElement(task);
                if (taskPromptTemplate == null || taskPromptTemplate.isBlank()) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_ERROR", "BPMN Task " + workitem.getTaskID() + " does not have a prompt definition!");
                }
                contextHandler.loadPromptDefinition(taskPromptTemplate);

            }

            // Append the new user question to the conversation if userMessage is defined in
            // the current loop. Otherwise we assume that the user prompt is part of the
            // prompt definition template
            if (!userMessage.isBlank()) {
                logger.log(Level.INFO, "│   ├── 💥 User question provided - adding user user message...");
                String userPrompt = userMessage;
                // append also an optional file context
                // if (workitem.getFileNames().size() > 0) {
                // userPrompt = userPrompt + PROMPT_FILECONTEXT;
                // }
                contextHandler.addQuestion(userPrompt, workitem.getItemValueString("$creator"), null);
            }

            // do we have user message?
            ItemCollection lastMessage = contextHandler.getLastMessage();
            if (lastMessage == null || !lastMessage.getItemValueString(ImixsAIContextHandler.ITEM_ROLE)
                    .equals(ImixsAIContextHandler.ROLE_USER)) {
                logger.log(Level.WARNING,
                        "│   ├── ⚠️ Context does not finish with Question (chat.role==user) - verify bpmn agent-model !");
            }

            // finally register Tools
            contextHandler.registerTools();

            // Agent loop — iterate until the LLM returns a plain-text response,
            // the timeout is reached, or the maximum number of iterations is exceeded.
            // Reset task_complete flag from previous loop iteration
            // workitem.setItemValue(AIAgentOperator.ITEM_AGENT_TASK_COMPLETE, false);
            int iterations = 0;
            while (iterations < maxIterations) {
                iterations++;

                if (System.currentTimeMillis() > deadline) {
                    throw new PluginException(AIAgentOperator.class.getSimpleName(),
                            "AGENT_TIMEOUT", "Agent timeout after " + timeout + "ms");
                }

                // call LLM
                String response = openAIAPIService.postPromptCompletion(contextHandler, endpoint, debug);

                // evaluate Tool Calls
                ToolCallResult toolCallResult = openAIAPIService.processToolCallResult(response, contextHandler,
                        resultType);

                if (toolCallResult == null || !toolCallResult.wasToolCall()) {
                    // Plain-text response — the agent is done.
                    // Add the answer to the context and persist the full conversation.
                    String agentResponse = openAIAPIService.processPromptResult(response, resultType, workitem);

                    contextHandler.addAnswer(agentResponse);
                    contextHandler.storeContext();
                    // reset user message - save input history
                    workitem.insertItemValue(userInputInput, "");
                    // add comment
                    workitem.setItemValue("comment.user", agentResponse);
                    workitem.setItemValue(agentResultItem, agentResponse);
                    logger.log(Level.INFO,
                            "│   ├── ⏳ awaiting user input — triggering callback event {0}", eventCallback);

                    workitem.setItemValue(ITEM_AGENT_STATUS, AGENT_STATUS_WAITING);
                    String callbackError = tryTriggerWorkflowEvent(workitem, eventCallback);
                    if (callbackError != null) {
                        // Hand over to the central error handling (catch block below)
                        throw new PluginException(AIAgentOperator.class.getSimpleName(),
                                "AGENT_CALLBACK_ERROR",
                                "Callback event " + eventCallback + " failed: " + callbackError);
                    }
                    return;
                } else {
                    logger.log(Level.INFO,
                            "│   ├── 🔁 processing tool calls successful");

                    // The text besides the tool calls is optional - depending on the server
                    // the field 'content' is missing, null or empty if the LLM only called
                    // tools. processPromptResult() is only called for a text, as it throws
                    // an exception without one.
                    String agentResponse = "";
                    if (!toolCallResult.getContent().isEmpty()) {
                        agentResponse = openAIAPIService.processPromptResult(response, resultType, workitem);
                    } else if (debug) {
                        logger.log(Level.INFO, "│   ├── tool calls without text - no agent response");
                    }

                    // Full narrative report (the LLM's free-text content alongside the tool
                    // call), independent of comment.user - for display in the web UI.
                    workitem.setItemValue(agentResultItem, agentResponse);

                    // Prefer the concise result a tool call (typically task_complete) provided
                    // via resultValue as the case comment. Fall back to the full report only
                    // if no tool call in this completion set one.
                    String toolResultValue = toolCallResult.getResultValue();
                    workitem.setItemValue("comment.user",
                            (toolResultValue != null && !toolResultValue.isBlank()) ? toolResultValue : agentResponse);

                    // Update context
                    contextHandler.storeContext();
                    // Check if task_complete was called in this tool call iteration
                    if (toolCallResult.isTaskComplete()) {
                        logger.log(Level.INFO,
                                "│   ├── ✅ task complete via tool call — triggering completion event {0}",
                                eventCompleted);

                        workitem.setItemValue(ITEM_AGENT_STATUS, AGENT_STATUS_DONE);
                        String processingError = tryTriggerWorkflowEvent(workitem, eventCompleted);

                        if (processingError == null) {
                            return;
                        }

                        // The workflow engine rejected the completion - report the error back to
                        // the LLM as a new message and continue the agent loop
                        logger.log(Level.WARNING, "│   ├── ⚠️ completion event {0} failed: {1}",
                                new Object[] { eventCompleted, processingError });

                        // The workflow engine rejected the completion - replace the tool result of
                        // task_complete with the error, so the LLM sees that its call has failed
                        workitem.setItemValue(ITEM_AGENT_STATUS, AGENT_STATUS_RUNNING);
                        // Document the rejected completion (e.g. in the workflow history)
                        fireCompletionFailedEvent(toolCallResult.getTaskCompleteToolCallId(), processingError);
                        contextHandler.updateToolResult(toolCallResult.getTaskCompleteToolCallId(),
                                "task_complete failed - the workflow could not be completed: " + processingError
                                        + "\nThe task is NOT complete. Analyse the error, correct the data with the "
                                        + "available tools, or ask the user a question instead.");
                        contextHandler.storeContext();
                        continue;

                    }

                }
            }

            throw new PluginException(AIAgentOperator.class.getSimpleName(),
                    "AGENT_LOOP_ERROR", "Max iterations reached without result");

        } catch (Exception e) {
            // Any failure of the agent loop (LLM error, timeout, max iterations,
            // configuration error, ...) is handled in one place
            handleAgentError(workitem, eventError, e);
        }
    }

    /**
     * Triggers a workflow event in a separate transaction on a copy of the
     * workitem. Returns null on success, or an error message if the workflow engine
     * rejected the processing.
     */
    private String tryTriggerWorkflowEvent(ItemCollection workitem, int eventId) {
        // Work on a copy, so a failed attempt does not leave partial changes made
        // by plugins in the agent workitem
        ItemCollection copy = (ItemCollection) workitem.clone();
        copy.event(eventId);
        try {
            agentWorkflowService.processWorkItemInNewTransaction(copy);
            logger.info("│   └── ✅ Workflow event " + eventId + " triggered for " + workitem.getUniqueID());
            return null;
        } catch (Exception e) {
            // Unwrap EJBException to get the original error message
            Throwable cause = (e instanceof EJBException && e.getCause() != null) ? e.getCause() : e;
            return cause.getMessage();
        }
    }

    /**
     * Fires a ToolCallEvent of type TOOLCALL_FAILED for a task_complete call that
     * was rejected by the workflow engine, so observers (e.g. a history log) can
     * document the failure in the workitem.
     */
    private void fireCompletionFailedEvent(String toolCallId, String error) {
        ToolCallFunction function = new ToolCallFunction(ToolCallHandlerTaskComplete.TOOL_TASK_COMPLETE,
                JsonValue.EMPTY_JSON_OBJECT, toolCallId, contextHandler);
        function.setError(error);
        toolCallEventObservers.fire(new ToolCallEvent(function, ToolCallEvent.FAILED_TOOLCALL));
    }

    /**
     * Handles a failed agent loop: documents the error in the workitem and triggers
     * the configured error event in a separate transaction. This works even if the
     * current transaction is already marked for rollback, so the workitem always
     * leaves the AI task with a visible error state.
     */
    private void handleAgentError(ItemCollection workitem, int eventError, Exception e) {
        Throwable cause = (e instanceof EJBException && e.getCause() != null) ? e.getCause() : e;
        String errorCode = (cause instanceof WorkflowException)
                ? ((WorkflowException) cause).getErrorCode()
                : "AGENT_ERROR";
        String errorMessage = (cause.getMessage() != null) ? cause.getMessage() : cause.getClass().getSimpleName();
        logger.log(Level.WARNING, "│   ├── ⚠️ Agent loop failed: {0} - {1}", new Object[] { errorCode, errorMessage });

        workitem.setItemValue(ITEM_AGENT_STATUS, AGENT_STATUS_ERROR);
        workitem.setItemValue(AGENT_ERROR_CODE, errorCode);
        workitem.setItemValue(AGENT_ERROR_MESSAGE, errorMessage);

        // Persist the conversation so far - it shows what the agent did before the
        // error
        try {
            contextHandler.storeContext();
        } catch (Exception ex) {
            logger.log(Level.WARNING, "│   ├── ⚠️ Unable to store agent context: {0}", ex.getMessage());
        }

        if (eventError <= 0) {
            logger.severe("│   └── ❌ No error event defined - workitem " + workitem.getUniqueID()
                    + " remains in its current state!");
            return;
        }
        String processingError = tryTriggerWorkflowEvent(workitem, eventError);
        if (processingError != null) {
            logger.log(Level.SEVERE, "│   └── ❌ Failed to trigger error event {0}: {1}",
                    new Object[] { eventError, processingError });

        }
    }
}