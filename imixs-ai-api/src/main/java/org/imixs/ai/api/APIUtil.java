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

package org.imixs.ai.api;

import java.util.logging.Logger;

/**
 * The APIUtil provides static values
 * 
 * @author Ralph Soika
 * @version 1.0
 *
 */
public class APIUtil {

    public static final String ERROR_API = "ERROR_API";
    public static final String ERROR_PROMPT = "ERROR_PROMPT";

    public static final String ITEM_PROMPT_TEMPLATE = "prompt-template";

    private static Logger logger = Logger.getLogger(APIUtil.class.getName());

    // Name of the mandatory tool call argument holding the LLM's explanation
    public static final String ARG_EXPLANATION = "explanation";

}