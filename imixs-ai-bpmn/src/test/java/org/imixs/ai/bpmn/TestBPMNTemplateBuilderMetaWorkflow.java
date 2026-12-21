package org.imixs.ai.bpmn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.imixs.ai.bpmn.util.BPMNTemplateBuilderMetaWorkflow;
import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.ModelManager;
import org.junit.jupiter.api.Test;

/**
 * Tests the Markdown rendering of the message interface of a core process.
 */
public class TestBPMNTemplateBuilderMetaWorkflow {

    private static ItemCollection message(String name, String type, String documentation) {
        return new ItemCollection()
                .setItemValue(ModelManager.MESSAGE_ITEM_NAME, name)
                .setItemValue(ModelManager.MESSAGE_ITEM_TYPE, type)
                .setItemValue(ModelManager.MESSAGE_ITEM_DOCUMENTATION, documentation);
    }

    @Test
    public void testDescribe() {
        List<ItemCollection> messages = List.of(
                message("create", ModelManager.MESSAGE_TYPE_START, "<p>Creates a new offer</p>"),
                message("Offer released", ModelManager.MESSAGE_TYPE_PUBLISHED, ""),
                message("Internal", ModelManager.MESSAGE_TYPE_PUBLISHED, "<skill.ignore/>"),
                message("Accepted", ModelManager.MESSAGE_TYPE_COMPLETION, "Offer accepted"));

        String result = BPMNTemplateBuilderMetaWorkflow.describe("Offer", "The offer process", messages);

        assertTrue(result.startsWith("## Workflow group: Offer\nThe offer process\n\n"));
        assertTrue(result.contains("- `Offer:create` - Creates a new offer\n"));
        assertTrue(result.contains("- `Offer:Offer released`\n"));
        assertTrue(result.contains("- `Offer:Accepted` - Offer accepted\n"));
        assertFalse(result.contains("Internal"));
    }

    /**
     * Without documentation, with the ignore tag or without a start or select
     * message the group is not described.
     */
    @Test
    public void testNotDescribed() {
        List<ItemCollection> messages = List.of(message("create", ModelManager.MESSAGE_TYPE_START, ""));
        assertEquals("", BPMNTemplateBuilderMetaWorkflow.describe("Offer", "", messages));
        assertEquals("", BPMNTemplateBuilderMetaWorkflow.describe("Offer", "Offer <skill.ignore/>", messages));

        // the only start message is ignored
        List<ItemCollection> ignored = List.of(
                message("create", ModelManager.MESSAGE_TYPE_START, "<skill.ignore/>"),
                message("Accepted", ModelManager.MESSAGE_TYPE_COMPLETION, ""));
        assertEquals("", BPMNTemplateBuilderMetaWorkflow.describe("Offer", "The offer process", ignored));
    }
}
