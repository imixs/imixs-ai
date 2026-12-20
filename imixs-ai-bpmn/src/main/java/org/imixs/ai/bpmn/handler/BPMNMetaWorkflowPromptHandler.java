package org.imixs.ai.bpmn.handler;

import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.imixs.ai.api.ImixsAIPromptEvent;
import org.imixs.ai.bpmn.util.BPMNSkillCache;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;

/**
 * The MetaWorkflowPromptHandler replaces the workflow skill placeholders in a
 * prompt template:
 * <ul>
 * <li>{@code <skill.coreworkflows/>} - description of all core processes
 * (models created by Open-BPMN)</li>
 * <li>{@code <skill.metaworkflows/>} - description of all meta processes
 * (models created by Imixs-Diagram)</li>
 * </ul>
 *
 * @see BPMNSkillCache#getCoreWorkflowSkill()
 * @see BPMNSkillCache#getMetaWorkflowSkill()
 */
@ApplicationScoped
public class BPMNMetaWorkflowPromptHandler {

    private static final Logger logger = Logger.getLogger(BPMNMetaWorkflowPromptHandler.class.getName());

    /** Matches: <skill.coreworkflows/> <SKILL.COREWORKFLOWS /> etc. */
    private static final Pattern CORE_PLACEHOLDER_PATTERN = Pattern.compile("<\\s*skill\\.coreworkflows\\s*/>",
            Pattern.CASE_INSENSITIVE);

    /** Matches: <skill.metaworkflows/> <SKILL.METAWORKFLOWS /> etc. */
    private static final Pattern META_PLACEHOLDER_PATTERN = Pattern.compile("<\\s*skill\\.metaworkflows\\s*/>",
            Pattern.CASE_INSENSITIVE);

    @Inject
    BPMNSkillCache skillCache;

    public void onEvent(@Observes ImixsAIPromptEvent event) {
        if (event == null || event.getPromptTemplate() == null) {
            return;
        }

        // resolve <skill.coreworkflows/>
        Matcher coreMatcher = CORE_PLACEHOLDER_PATTERN.matcher(event.getPromptTemplate());
        if (coreMatcher.find()) {
            logger.info("├── MetaWorkflowPromptHandler: resolving <skill.coreworkflows/>...");
            String skill = skillCache.getCoreWorkflowSkill();
            if (skill.isBlank()) {
                skill = "No core processes are available.";
            }
            event.setPromptTemplate(coreMatcher.replaceAll(Matcher.quoteReplacement(skill)));
            logger.info("└── ✅ core workflow skills injected into prompt.");
        }

        // resolve <skill.metaworkflows/>
        Matcher metaMatcher = META_PLACEHOLDER_PATTERN.matcher(event.getPromptTemplate());
        if (metaMatcher.find()) {
            logger.info("├── MetaWorkflowPromptHandler: resolving <skill.metaworkflows/>...");
            String skill = skillCache.getMetaWorkflowSkill();
            if (skill.isBlank()) {
                skill = "No meta workflows are available.";
            }
            event.setPromptTemplate(metaMatcher.replaceAll(Matcher.quoteReplacement(skill)));
            logger.info("└── ✅ meta workflow skills injected into prompt.");
        }
    }
}