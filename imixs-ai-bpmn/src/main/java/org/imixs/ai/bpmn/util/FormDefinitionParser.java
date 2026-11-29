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
package org.imixs.ai.bpmn.util;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;

import org.imixs.ai.bpmn.skill.ItemSkill;
import org.imixs.workflow.util.XMLParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

/**
 * The FormDefinitionParser parses an &lt;imixs-form&gt; definition into a list
 * of {@link ItemSkill} objects. It is the single place where form definitions
 * are parsed within the AI BPMN layer (e.g. BPMNSkillTreeCache,
 * BPMNFormPromptHandler).
 * <p>
 * The parser deliberately returns raw data only:
 * <ul>
 * <li>All attribute values are returned as-is (no trimming).</li>
 * <li>No type mapping is applied - the raw form type is returned.</li>
 * <li>No filtering is applied except skipping items without a name. Readonly
 * items and item filters must be handled by the consumer.</li>
 * <li>Items are returned in document order. Layout information (sections,
 * columns) is ignored, except for resolving the cascading 'readonly'
 * state.</li>
 * </ul>
 * External entities are disabled to prevent XXE attacks, since the form
 * definition may originate from a shared/imported BPMN model.
 *
 * @author rsoika
 */
public final class FormDefinitionParser {

    private static final Logger logger = Logger.getLogger(FormDefinitionParser.class.getName());

    private FormDefinitionParser() {
        // static utility class
    }

    /**
     * Parses an imixs-form XML definition and extracts all item descriptors.
     *
     * @param formXml the raw XML string of the form definition, may be null or
     *                blank
     * @return list of ItemSkill objects in document order, empty if formXml is
     *         null/blank/invalid (never null)
     */
    public static List<ItemSkill> parse(String formXml) {
        List<ItemSkill> fields = new ArrayList<>();

        if (formXml == null || formXml.isBlank()) {
            return fields;
        }

        try {
            DocumentBuilder builder = XMLParser.getSecureDocumentBuilder();
            // Note: the XML is parsed from its UTF-8 bytes (not from a Reader) to keep
            // the behavior identical to the former BPMNSkillTreeCache implementation.
            Document doc = builder.parse(new ByteArrayInputStream(formXml.getBytes(StandardCharsets.UTF_8)));

            NodeList items = doc.getElementsByTagName("item");
            for (int i = 0; i < items.getLength(); i++) {
                Element item = (Element) items.item(i);
                String name = item.getAttribute("name");
                if (name.isBlank()) {
                    continue;
                }
                fields.add(new ItemSkill(
                        name,
                        item.getAttribute("type"),
                        item.getAttribute("label"),
                        item.getAttribute("description"),
                        item.getAttribute("options"),
                        "true".equalsIgnoreCase(item.getAttribute("required")),
                        isReadonly(item)));
            }
        } catch (IOException | ParserConfigurationException | SAXException e) {
            logger.warning("Failed to parse form definition: " + e.getMessage());
        }

        return fields;
    }

    /**
     * Resolves the effective 'readonly' state of an item, applying the cascading
     * rule from the Imixs Form Specification: an item-level 'readonly' attribute
     * overrides the enclosing section's default.
     */
    private static boolean isReadonly(Element itemElement) {
        String itemValue = itemElement.getAttribute("readonly");
        if (!itemValue.isBlank()) {
            return "true".equalsIgnoreCase(itemValue);
        }
        Node parent = itemElement.getParentNode();
        if (parent instanceof Element) {
            String sectionValue = ((Element) parent).getAttribute("readonly");
            return "true".equalsIgnoreCase(sectionValue);
        }
        return false;
    }
}