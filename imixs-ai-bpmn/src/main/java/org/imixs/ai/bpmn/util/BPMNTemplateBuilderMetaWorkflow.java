package org.imixs.ai.bpmn.util;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;
import java.util.regex.Pattern;

import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.ModelManager;

/**
 * Describes the public interface of a core process for meta workflow modeling.
 * <p>
 * A meta model refers to the messages of a core process by the name
 * {@code <workflow group>:<message>}. The messages of a core process - start,
 * select, published and completion messages - are resolved by the
 * {@link ModelManager#findMessageInterfaceByGroup(org.openbpmn.bpmn.BPMNModel, String)}.
 * This builder only renders them as a Markdown section used as a skill in LLM
 * prompts.
 * <p>
 * Messages whose documentation contains the skill ignore tag are not described.
 * If no start or select message remains, the workflow group is not described at
 * all: a meta workflow only receives messages from core processes it started or
 * selected.
 */
public class BPMNTemplateBuilderMetaWorkflow {

    private static final Logger logger = Logger.getLogger(BPMNTemplateBuilderMetaWorkflow.class.getName());

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]+>");

    private BPMNTemplateBuilderMetaWorkflow() {
    }

    /**
     * Returns the Markdown description of a workflow group, or an empty string if
     * the group can not be used in meta models: the group has no documentation, is
     * marked with the ignore tag or has neither a start nor a select message.
     *
     * @param group         - name of the workflow group (the BPMN process)
     * @param documentation - documentation of the workflow group, as provided by
     *                      the Imixs ModelManager
     * @param messages      - the message interface of the workflow group, as
     *                      provided by
     *                      {@link ModelManager#findMessageInterfaceByGroup(org.openbpmn.bpmn.BPMNModel, String)}
     */
    public static String describe(String group, String documentation, List<ItemCollection> messages) {
        if (isIgnored(documentation)) {
            logger.fine("│   │   ├── ⚠️ documentation contains the ignore tag");
            return "";
        }
        String text = toText(documentation);
        if (text.isBlank()) {
            logger.fine("│   │   ├── ⚠️ workflow group has no documentation");
            return "";
        }

        List<ItemCollection> startMessages = filter(messages, ModelManager.MESSAGE_TYPE_START);
        List<ItemCollection> selectMessages = filter(messages, ModelManager.MESSAGE_TYPE_SELECT);
        if (startMessages.isEmpty() && selectMessages.isEmpty()) {
            logger.fine("│   │   ├── ⚠️ process has neither a message start event nor a select event");
            return "";
        }

        StringBuilder result = new StringBuilder();
        result.append("## Workflow group: ").append(group).append("\n");
        result.append(text).append("\n\n");
        appendMessages(result, "Start messages (start a new ", group, " process):", startMessages);
        appendMessages(result, "Select messages (select an existing ", group, " process as context):",
                selectMessages);
        appendMessages(result, "Messages sent while the ", group, " process is running:",
                filter(messages, ModelManager.MESSAGE_TYPE_PUBLISHED));
        appendMessages(result, "Completion messages (sent when the ", group, " process ends):",
                filter(messages, ModelManager.MESSAGE_TYPE_COMPLETION));
        return result.toString();
    }

    /** Returns true if the documentation contains the skill ignore tag. */
    public static boolean isIgnored(String documentation) {
        return documentation != null && BPMNSkillCache.SKILL_IGNORE_PATTERN.matcher(documentation).find();
    }

    /**
     * Returns the messages of the given type, without the messages marked with the
     * ignore tag.
     */
    private static List<ItemCollection> filter(List<ItemCollection> messages, String type) {
        List<ItemCollection> result = new ArrayList<>();
        for (ItemCollection message : messages) {
            if (type.equals(message.getItemValueString(ModelManager.MESSAGE_ITEM_TYPE))
                    && !isIgnored(message.getItemValueString(ModelManager.MESSAGE_ITEM_DOCUMENTATION))) {
                result.add(message);
            }
        }
        return result;
    }

    private static void appendMessages(StringBuilder result, String prefix, String group, String suffix,
            List<ItemCollection> messages) {
        if (messages.isEmpty()) {
            return;
        }
        result.append(prefix).append(group).append(suffix).append("\n");
        for (ItemCollection message : messages) {
            result.append("- `").append(group).append(':')
                    .append(message.getItemValueString(ModelManager.MESSAGE_ITEM_NAME)).append('`');
            String text = toText(message.getItemValueString(ModelManager.MESSAGE_ITEM_DOCUMENTATION));
            if (!text.isBlank()) {
                result.append(" - ").append(text);
            }
            result.append("\n");
        }
        result.append("\n");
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
