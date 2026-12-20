/****************************************************************************
 * Copyright (c) 2022-2025 Imixs Software Solutions GmbH and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0
 *
 * This Source Code may also be made available under the terms of the
 * GNU General Public License, version 2 or later (GPL-2.0-or-later),
 * which is available at https://www.gnu.org/licenses/old-licenses/gpl-2.0.html
 *
 * SPDX-License-Identifier: EPL-2.0 OR GPL-2.0-or-later
 ****************************************************************************/

package org.imixs.ai.bpmn.rest;

import java.io.Serializable;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.imixs.ai.bpmn.util.AIModelManager;
import org.imixs.ai.bpmn.util.BPMNSkillCache;
import org.imixs.ai.bpmn.util.BPMNTemplateBuilder;
import org.imixs.workflow.ModelManager;
import org.imixs.workflow.engine.WorkflowService;
import org.imixs.workflow.exceptions.ModelException;
import org.openbpmn.bpmn.BPMNModel;
import org.openbpmn.bpmn.exceptions.BPMNValidationException;

import jakarta.enterprise.context.RequestScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;

/**
 * The BPMNSkillRestService provides read-only endpoints to inspect the skill
 * texts generated from the BPMN models, exactly as they are injected into
 * prompt templates. It is mainly intended for testing and debugging.
 * <ul>
 * <li>GET /ai/bpmn/skills - BPMN skill tree (&lt;skill.bpmn/&gt;)</li>
 * <li>GET /ai/bpmn/skills/metaworkflows - meta workflow skill
 * (&lt;skill.metaworkflow/&gt;)</li>
 * <li>GET /ai/bpmn/skills/coreworkflows - meta workflow skill
 * (&lt;skill.coreworkflow/&gt;)</li>
 * <li>GET /ai/bpmn/template/model/version/{version} - process flow of a single
 * model version</li>
 * </ul>
 *
 * @author rsoika
 */
@Named
@RequestScoped
@Path("/ai/bpmn/")
@Produces({ MediaType.APPLICATION_JSON, MediaType.TEXT_PLAIN })
public class BPMNSkillRestService implements Serializable {

    private static final long serialVersionUID = 1L;
    private static Logger logger = Logger.getLogger(BPMNSkillRestService.class.getSimpleName());

    @Inject
    WorkflowService workflowService;

    @Inject
    AIModelManager sharedModelManager;

    @Inject
    BPMNSkillCache skillCache;

    /**
     * Returns the BPMN skill tree of all models, as injected by the
     * &lt;skill.bpmn/&gt; tag.
     */
    @GET
    @Path("/skills")
    @Produces({ MediaType.TEXT_PLAIN })
    public Response buildSkillTree() {
        String skillSnapshot = skillCache.getBPMNSkillTree();
        return Response.ok(skillSnapshot).build();
    }

    /**
     * Returns the meta workflow skill describing all meta processes available for
     * meta workflow modeling, as injected by the &lt;skill.metaworkflow/&gt; tag.
     * <p>
     * Note: the raw skill is returned. If it is empty, the prompt handler replaces
     * it with a fallback text - this endpoint returns an empty body instead, so an
     * empty skill can be recognized.
     */
    @GET
    @Path("/skills/metaworkflows")
    @Produces({ MediaType.TEXT_PLAIN })
    public Response buildMetaWorkflowSkill() {
        String skill = skillCache.getMetaWorkflowSkill();
        return Response.ok(skill).build();
    }

    /**
     * Returns the core workflow skill describing all core processes available for
     * meta workflow modeling, as injected by the &lt;skill.metaworkflow/&gt; tag.
     * <p>
     * Note: the raw skill is returned. If it is empty, the prompt handler replaces
     * it with a fallback text - this endpoint returns an empty body instead, so an
     * empty skill can be recognized.
     */
    @GET
    @Path("/skills/coreworkflows")
    @Produces({ MediaType.TEXT_PLAIN })
    public Response buildCoreWorkflowSkill() {
        String skill = skillCache.getCoreWorkflowSkill();
        return Response.ok(skill).build();
    }

    /**
     * Translate a BPMN model in structured text
     */
    @GET
    @Path("/template/model/version/{version}")
    @Produces({ MediaType.TEXT_PLAIN })
    public Response buildPromptTemplate(@PathParam("version") String version) {

        // validate input
        if (version == null || version.trim().isEmpty()) {
            logger.warning("Version parameter is null or empty");
            return Response.status(Response.Status.BAD_REQUEST)
                    .entity("Version parameter is required")
                    .build();
        }
        BPMNModel model;
        try {
            model = workflowService.fetchModel(version);

            ModelManager modelManager = sharedModelManager.getModelManager();
            String template = BPMNTemplateBuilder.buildPromptTemplate(model, modelManager);
            // verify template result
            if (template == null || template.trim().isEmpty()) {
                logger.warning("Template generation failed for version: " + version);
                return Response.status(Response.Status.INTERNAL_SERVER_ERROR)
                        .entity("Template generation failed")
                        .build();
            }

            logger.fine("Successfully built template for version: " + version);
            return Response.ok(template).build();
        } catch (ModelException | BPMNValidationException e) {
            logger.log(Level.SEVERE, "ModelException for version: " + version, e);
            return Response.status(Response.Status.NOT_FOUND)
                    .entity("Model error: " + e.getMessage())
                    .build();
        }
    }
}