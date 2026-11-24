package org.imixs.ai.agent.handler;

import java.io.Serializable;
import java.util.logging.Logger;

import org.imixs.ai.api.ImixsAIContextHandler;
import org.imixs.ai.toolcall.ToolCallFunction;
import org.imixs.ai.toolcall.ToolCallHandler;

import jakarta.inject.Named;

/**
 * Handles the "task_complete" tool call. Signals the AIAgentOperator that the
 * agent has finished its task and no further user input is required. The
 * operator evaluates this flag after the loop to decide whether to trigger
 * successEvent instead of nextEvent.
 */
@Named
public class ToolCallHandlerTaskComplete implements ToolCallHandler, Serializable {

    private static final long serialVersionUID = 1L;
    public static final String TOOL_TASK_COMPLETE = "task_complete";

    private static final Logger logger = Logger.getLogger(ToolCallHandlerTaskComplete.class.getName());

    @Override
    public String getToolName() {
        return TOOL_TASK_COMPLETE;
    }

    /**
     * Registers the task_complete function definition during the agent tool
     * registration phase.
     */
    @Override
    public void register(ImixsAIContextHandler contextHandler) {
        contextHandler.addFunction(
                TOOL_TASK_COMPLETE,
                "Call this when your task is fully completed and no more user input is needed. "
                        + "Do NOT call this if you still have open questions for the user.",
                """
                        {
                            "type": "object",
                            "properties": {
                                "result": {
                                    "type": "string",
                                    "description": "The final result or summary of the completed task"
                                }
                            },
                            "required": ["result"]
                        }
                        """);
    }

    /**
     * Handles the "task_complete" tool call by setting a flag on the agent
     * workitem. The AIAgentOperator evaluates this flag after the loop to trigger
     * successEvent instead of nextEvent.
     */
    @Override
    public void handle(ToolCallFunction _function) {

        if (!TOOL_TASK_COMPLETE.equals(_function.getToolName())) {
            return;
        }

        String result = _function.getArguments().getString("result");
        logger.info("├── ToolCallHandlerTaskComplete: task_complete - result=" + result);

        // Set the completion flag
        logger.info("│   └── ✅ task_complete flag set for agent: "
                + _function.getContextHandler().getWorkItem().getUniqueID());

        _function.setTaskCompleted(true);
        _function.setResultValue(result);
        _function.setToolMessage("Completion requested");

    }
}