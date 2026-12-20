package org.imixs.ai.bpmn.util;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.imixs.workflow.bpmn.BPMNUtil;
import org.openbpmn.bpmn.BPMNModel;
import org.openbpmn.bpmn.BPMNTypes;
import org.openbpmn.bpmn.elements.Activity;
import org.openbpmn.bpmn.elements.BPMNProcess;
import org.openbpmn.bpmn.elements.Event;
import org.openbpmn.bpmn.elements.Message;
import org.openbpmn.bpmn.elements.Participant;
import org.openbpmn.bpmn.elements.SequenceFlow;
import org.openbpmn.bpmn.elements.core.BPMNElementNode;
import org.openbpmn.bpmn.exceptions.BPMNModelException;
import org.w3c.dom.Element;

/**
 * Describes the public interface of a core process for meta workflow modeling.
 * <p>
 * A meta model refers to the messages of a core process by the name
 * {@code <workflow group>:<message>}. In the core model itself the messages
 * have no group prefix. This builder collects:
 * <ul>
 * <li>start messages: message start events - a meta model can start a new core
 * process with them</li>
 * <li>select messages: message catch events without an Imixs activityid leading
 * to a task - a meta model can select an existing core process in this task as
 * its context</li>
 * <li>published messages: message throw events following a task - sent while
 * the core process is running</li>
 * <li>completion messages: names of tasks followed by an end event - sent when
 * the core process reaches the end task</li>
 * </ul>
 * The messages are listed in this order. The name of a message is free and
 * describes its business meaning - a select message is recognized by its
 * structure, not by its name.
 * <p>
 * Only workflow groups with at least one start or select message are described:
 * a meta workflow only receives messages from core processes it started or
 * selected.
 * <p>
 * The result of this builder is a Markdown section used as a skill in LLM
 * prompts.
 */
public class BPMNTemplateBuilderMetaWorkflow {

    private static final Logger logger = Logger.getLogger(BPMNTemplateBuilderMetaWorkflow.class.getName());

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    private BPMNTemplateBuilderMetaWorkflow() {
    }

    /**
     * Returns the Markdown description of a workflow group, or an empty string if
     * the group can not be used in meta models: the process is missing, has no
     * documentation, is marked with the ignore tag or has neither a message start
     * event nor a select event.
     *
     * @param group         - name of the workflow group (the BPMN process)
     * @param documentation - documentation of the workflow group, as provided by
     *                      the Imixs ModelManager
     * @param model         - the core model containing the workflow group
     */
    public static String describe(String group, String documentation, BPMNModel model) throws BPMNModelException {
        if (isIgnored(documentation)) {
            logger.fine("│   │   ├── ⚠️ documentation contains the ignore tag");
            return "";
        }
        String text = toText(documentation);
        if (text.isBlank()) {
            logger.fine("│   │   ├── ⚠️ workflow group has no documentation");
            return "";
        }
        BPMNProcess process = model.findProcessByName(group);
        if (process == null) {
            logger.info("│   │   ├── ⚠️ no process named '" + group + "' - processes in model: "
                    + getProcessNames(model) + ", pools: " + getPoolNames(model));
            return "";
        }
        logger.fine("│   │   ├── process found: id=" + process.getId() + ", name=" + process.getName());

        Map<String, String> messageNames = new HashMap<>();
        for (Message message : model.getMessages()) {
            messageNames.put(message.getId(), message.getName());
        }

        // message name -> documentation
        Map<String, String> startMessages = new LinkedHashMap<>();
        Map<String, String> selectMessages = new LinkedHashMap<>();
        Map<String, String> publishedMessages = new LinkedHashMap<>();
        Map<String, String> completionMessages = new LinkedHashMap<>();

        for (Event event : process.getEvents()) {
            if (isIgnored(event.getDocumentation())) {
                continue;
            }
            if (BPMNTypes.START_EVENT.equals(event.getType())) {
                for (String name : getMessageNames(event, messageNames)) {
                    startMessages.put(name, toText(event.getDocumentation()));
                }
            } else if (BPMNTypes.CATCH_EVENT.equals(event.getType()) && isSelectEvent(event)) {
                for (String name : getMessageNames(event, messageNames)) {
                    selectMessages.put(name, toText(event.getDocumentation()));
                }
            } else if (BPMNTypes.THROW_EVENT.equals(event.getType()) && followsTask(event)) {
                for (String name : getMessageNames(event, messageNames)) {
                    publishedMessages.put(name, toText(event.getDocumentation()));
                }
            }
        }
        for (Activity task : process.getActivities()) {
            if (!isIgnored(task.getDocumentation()) && isEndTask(task)) {
                completionMessages.put(task.getName(), toText(task.getDocumentation()));
            }
        }

        logger.fine("│   │   ├── start messages: " + startMessages.keySet());
        logger.fine("│   │   ├── select messages: " + selectMessages.keySet());
        logger.fine("│   │   ├── published messages: " + publishedMessages.keySet());
        logger.fine("│   │   ├── completion messages: " + completionMessages.keySet());
        if (startMessages.isEmpty() && selectMessages.isEmpty()) {
            // a meta workflow only receives messages from core processes it started or
            // selected
            logger.fine("│   │   ├── ⚠️ process has neither a message start event nor a select event");
            return "";
        }

        StringBuilder result = new StringBuilder();
        result.append("## Workflow group: ").append(group).append("\n");
        result.append(text).append("\n\n");
        appendMessages(result, "Start messages (start a new ", group, " process):", startMessages);
        appendMessages(result, "Select messages (select an existing ", group, " process as context):",
                selectMessages);
        appendMessages(result, "Messages sent while the ", group, " process is running:", publishedMessages);
        appendMessages(result, "Completion messages (sent when the ", group, " process ends):", completionMessages);
        return result.toString();
    }

    /** Names of all processes of the model, for diagnostics. */
    private static List<String> getProcessNames(BPMNModel model) {
        List<String> result = new ArrayList<>();
        for (BPMNProcess process : model.getBpmnProcessList()) {
            result.add(process.getName() + " (" + process.getId() + ")");
        }
        return result;
    }

    /** Names of all pools (participants) of the model, for diagnostics. */
    private static List<String> getPoolNames(BPMNModel model) {
        List<String> result = new ArrayList<>();
        if (model.isCollaborationDiagram()) {
            for (Participant participant : model.getParticipants()) {
                result.add(participant.getName() + " (" + participant.getId() + ")");
            }
        }
        return result;
    }

    /** Returns true if the documentation contains the skill ignore tag. */
    public static boolean isIgnored(String documentation) {
        return documentation != null && BPMNSkillCache.SKILL_IGNORE_PATTERN.matcher(documentation).find();
    }

    private static void appendMessages(StringBuilder result, String prefix, String group, String suffix,
            Map<String, String> messages) {
        if (messages.isEmpty()) {
            return;
        }
        result.append(prefix).append(group).append(suffix).append("\n");
        for (Map.Entry<String, String> message : messages.entrySet()) {
            result.append("- `").append(group).append(':').append(message.getKey()).append('`');
            if (!message.getValue().isBlank()) {
                result.append(" - ").append(message.getValue());
            }
            result.append("\n");
        }
        result.append("\n");
    }

    /** Names of the messages referred by the message definitions of an event. */
    private static List<String> getMessageNames(Event event, Map<String, String> messageNames) {
        List<String> result = new ArrayList<>();
        for (Element definition : event.getEventDefinitionsByType(BPMNTypes.EVENT_DEFINITION_MESSAGE)) {
            String name = messageNames.get(definition.getAttribute("messageRef"));
            if (name != null && !name.isBlank()) {
                result.add(name.trim());
            }
        }
        return result;
    }

    /** A published message is a throw event reached from a task. */
    private static boolean followsTask(Event event) {
        for (SequenceFlow flow : event.getIngoingSequenceFlows()) {
            BPMNElementNode source = flow.getSourceElement();
            if (source instanceof Activity) {
                return true;
            }
        }
        return false;
    }

    /**
     * A select event is a message catch event without an Imixs activityid leading
     * to a task. Imixs events (with an activityid) are processing events and never
     * select events.
     */
    private static boolean isSelectEvent(Event event) {
        if (BPMNUtil.isImixsEventElement(event)) {
            return false;
        }
        for (SequenceFlow flow : event.getOutgoingSequenceFlows()) {
            if (flow.getTargetElement() instanceof Activity) {
                return true;
            }
        }
        return false;
    }

    /** An end task is a task followed by an end event. */
    private static boolean isEndTask(Activity task) {
        for (SequenceFlow flow : task.getOutgoingSequenceFlows()) {
            BPMNElementNode target = flow.getTargetElement();
            if (target != null && BPMNTypes.END_EVENT.equals(target.getType())) {
                return true;
            }
        }
        return false;
    }

    /** Converts a documentation (often HTML) into a single line of plain text. */
    private static String toText(String documentation) {
        if (documentation == null) {
            return "";
        }
        String text = HTML_TAG_PATTERN.matcher(documentation).replaceAll(" ");
        text = text.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        return text.replaceAll("\\s+", " ").trim();
    }
}