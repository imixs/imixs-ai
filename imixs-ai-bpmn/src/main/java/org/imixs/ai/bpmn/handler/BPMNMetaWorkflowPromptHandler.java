package org.imixs.ai.bpmn.handler;

import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.imixs.ai.api.ImixsAIPromptEvent;
import org.imixs.ai.bpmn.util.BPMNSkillCache;
import org.imixs.ai.bpmn.util.MetaWorkflowSkillBuilder;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

/**
 * The MetaWorkflowPromptHandler replaces the placeholder
 * {@code <skill.metaworkflow/>} in a prompt template with the description of
 * all core processes available for meta workflow modeling.
 *
 * @see BPMNSkillCache#getMetaWorkflowSkill()
 * @see MetaWorkflowSkillBuilder
 */
@ApplicationScoped
public class BPMNMetaWorkflowPromptHandler {

    private static final Logger logger = Logger.getLogger(BPMNMetaWorkflowPromptHandler.class.getName());

    /** Matches: <skill.metaworkflow/> <SKILL.METAWORKFLOW /> etc. */
    private static final Pattern PLACEHOLDER_PATTERN = Pattern.compile("<\\s*skill\\.metaworkflow\\s*/>",
            Pattern.CASE_INSENSITIVE);

    @Inject
    BPMNSkillCache skillCache;

    public void onEvent(@Observes ImixsAIPromptEvent event) {
        if (event == null || event.getPromptTemplate() == null) {
            return;
        }
        Matcher matcher = PLACEHOLDER_PATTERN.matcher(event.getPromptTemplate());
        if (matcher.find()) {
            logger.info("├── MetaWorkflowPromptHandler: resolving <skill.metaworkflow/>...");
            String skill = skillCache.getMetaWorkflowSkill();
            if (skill.isBlank()) {
                skill = "No core processes are available for meta workflows.";
            }
            event.setPromptTemplate(matcher.replaceAll(Matcher.quoteReplacement(skill)));
            logger.info("└── ✅ meta workflow skills injected into prompt.");
        }
    }
}