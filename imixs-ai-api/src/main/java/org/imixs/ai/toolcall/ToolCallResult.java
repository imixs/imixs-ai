package org.imixs.ai.toolcall;

/**
 * The ToolCallResult is used by the OpenAIAPIService to indicate a successful
 * tool call, processed by the method processToolCallResult.
 * <p>
 * Business result values (ImixsAIResultEvent) are still dispatched directly
 * within processToolCallResult for each individual tool call, independent of
 * this class - that dispatch only happens when an agent.result.type is
 * configured. This class additionally carries the raw resultValue set by any
 * tool call in this completion (if any), regardless of resultType, so the
 * calling AIAgentOperator can use it directly - e.g. to write a task_complete
 * summary into a comment field - without depending on the ImixsAIResultEvent
 * mechanism being configured at all. If several tool calls in the same
 * completion set a resultValue, this carries the last one set, in tool call
 * order.
 * <p>
 * This class only signals whether the agent loop may be terminated, plus this
 * one additional piece of data - it does not replace or duplicate the
 * ImixsAIResultEvent dispatch.
 */
public class ToolCallResult {
    private final boolean wasToolCall;
    private final boolean taskComplete;
    private final String resultValue;
    // Id of the task_complete tool call (if any), used to update its tool result
    // later
    private String taskCompleteToolCallId;

    // public static final String ITEM_PROMPT_DEFINITION = "prompt.definition";
    public static final String ITEM_PROMPT_TEMPLATE = "prompt-template";

    // public ToolCallResult(boolean wasToolCall, boolean taskComplete, String
    // resultValue) {
    // this.wasToolCall = wasToolCall;
    // this.taskComplete = taskComplete;
    // this.resultValue = resultValue;
    // }

    // free text the LLM sent besides the tool calls, never null
    private final String content;

    public ToolCallResult(boolean wasToolCall, boolean taskComplete, String resultValue,
            String taskCompleteToolCallId) {
        this(wasToolCall, taskComplete, resultValue, taskCompleteToolCallId, "");
    }

    /**
     * @param content - the free text of the assistant message besides the tool
     *                calls; null is stored as an empty string
     */
    public ToolCallResult(boolean wasToolCall, boolean taskComplete, String resultValue,
            String taskCompleteToolCallId, String content) {
        this.wasToolCall = wasToolCall;
        this.taskComplete = taskComplete;
        this.resultValue = resultValue;
        this.taskCompleteToolCallId = taskCompleteToolCallId;
        this.content = content == null ? "" : content;
    }

    /**
     * The free text the LLM sent in the same message as the tool calls (the
     * 'content' of the assistant message), e.g. an explanation for the user.
     * Returns an empty string if the LLM sent no text - depending on the server
     * the field is missing, null or empty in this case.
     */
    public String getContent() {
        return content;
    }

    public String getTaskCompleteToolCallId() {
        return taskCompleteToolCallId;
    }

    public boolean wasToolCall() {
        return wasToolCall;
    }

    public boolean isTaskComplete() {
        return taskComplete;
    }

    /**
     * The resultValue set by the last tool call in this completion that set one
     * (via event.setResultValue(...)), or {@code null} if no tool call in this
     * completion set one. Independent of whether agent.result.type is configured -
     * this is the raw value regardless of ImixsAIResultEvent dispatch.
     */
    public String getResultValue() {
        return resultValue;
    }
}