package org.imixs.ai.api;

import java.io.IOException;
import java.io.Serializable;
import java.io.StringReader;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerException;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.imixs.ai.toolcall.ToolCallHandler;
import org.imixs.workflow.ItemCollection;
import org.imixs.workflow.exceptions.AdapterException;
import org.imixs.workflow.exceptions.PluginException;
import org.imixs.workflow.util.XMLParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.SAXException;

import jakarta.enterprise.event.Event;
import jakarta.enterprise.event.ObserverException;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import jakarta.json.Json;
import jakarta.json.JsonArrayBuilder;
import jakarta.json.JsonObject;
import jakarta.json.JsonObjectBuilder;
import jakarta.json.JsonReader;
import jakarta.json.JsonValue;

/**
 * The ImixsAIContextHandler is a mutable builder class for conversations with
 * an LLM. The class holds the context for a conversation based on a history of
 * system, user and assistant messages. The context is stored in a List of
 * ItemCollection instances that can be persisted and managed by the
 * Imixs-Workflow engine.
 * <p>
 * The class supports methods to add system messages, user questions with
 * metadata, and assistant answers.
 * <p>
 * In addition the ImixsAIContextHandler provides method to convert a
 * conversation into a OpenAI API-compatible message format.
 */
@Named
public class ImixsAIContextHandler implements Serializable {

    private static final Logger logger = Logger.getLogger(ImixsAIContextHandler.class.getName());

    public static final String ERROR_PROMPT_TEMPLATE = "ERROR_LLM_PROMPT_TEMPLATE";
    public static final String ERROR_INVALID_PARAMETER = "ERROR_INVALID_PARAMETER";
    public static final String ERROR_UNDEFINED = "ERROR_UNDEFINED";

    public static final String ITEM_ROLE = "chat.role";
    public static final String ITEM_MESSAGE = "chat.message";
    public static final String ITEM_DATE = "chat.date";
    public static final String ITEM_USERID = "chat.userid";
    public static final String ITEM_TOOL_CALL_ID = "chat.tool_call_id";

    public static final String ROLE_SYSTEM = "system";
    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";
    public static final String ROLE_TOOL = "tool";

    private ItemCollection workItem = null;
    private String itemNameContext;
    private boolean toolCallsEnabled = false;
    private boolean debug;

    private String ragEndpoint = null;

    @Inject
    private Event<ImixsAIPromptEvent> llmPromptEventObservers = null;

    @Inject
    @Any
    private Instance<ToolCallHandler> toolCallHandlers;

    // Message container for API
    private List<ItemCollection> context = null;
    // Functions container for API
    private List<JsonObject> functions = new ArrayList<>();

    // Tracked workitem references collected during the agent loop
    private List<String> workitemRefs = new ArrayList<>();

    private String promptTemplate = null;
    private String promptOptions = null;
    private String promptTools = null;

    private LLMOptions llmOptions;

    private boolean stream = false;

    private String toolChoice = "auto"; // default

    /**
     * Default constructor
     */
    public ImixsAIContextHandler() {
        init();
    }

    // reset context
    public void init() {
        context = new ArrayList<ItemCollection>();
        functions = new ArrayList<JsonObject>();
        workitemRefs = new ArrayList<>();
        toolChoice = "auto";
        this.llmOptions = new LLMOptions();
        promptTemplate = null;
        promptOptions = null;
        promptTools = null;
    }

    /**
     * The the workitem context
     * 
     * @param workItem
     */
    public void setWorkItem(ItemCollection workItem) {
        this.workItem = workItem;
    }

    public ItemCollection getWorkItem() {
        return workItem;
    }

    public void disableToolCalls() {
        this.toolCallsEnabled = false;
    }

    public void enableToolCalls() {
        this.toolCallsEnabled = true;
    }

    public boolean isDebug() {
        return debug;
    }

    public void setDebug(boolean debug) {
        this.debug = debug;
    }

    /**
     * Custom log method that respects the configured logLevel. Always uses
     * logger.info() but checks the desired level first.
     */
    public void log(String message) {
        if (debug) {
            logger.info(message);
        }
    }

    public boolean isStream() {
        return stream;
    }

    public void setStream(boolean stream) {
        this.stream = stream;
    }

    public String getRagEndpoint() {
        return ragEndpoint;
    }

    public void setRagEndpoint(String ragEndpoint) {
        this.ragEndpoint = ragEndpoint;
    }

    /**
     * Sets the tool_choice parameter for the request. Possible values: "auto",
     * "none", "required"
     */
    public ImixsAIContextHandler setToolChoice(String toolChoice) {
        this.toolChoice = toolChoice;
        return this;
    }

    /**
     * Add a message and role to the conversation
     * <p>
     * If the message is a SYSTEM message, the context will be cleared before. Not
     * two system messages are allowed in one context!
     * 
     * @throws PluginException
     */
    public ImixsAIContextHandler addMessage(String role, String content, String userId, Date timestamp)
            throws PluginException {
        ItemCollection message = new ItemCollection();

        if (!ROLE_ASSISTANT.equals(role) && !ROLE_SYSTEM.equals(role) && !ROLE_USER.equals(role)) {
            throw new PluginException(
                    ImixsAIContextHandler.class.getSimpleName(),
                    ImixsAIContextHandler.ERROR_INVALID_PARAMETER,
                    "Missing Role parameter - system|user|assistant required!");
        }

        // reset context?
        if (ROLE_SYSTEM.equals(role)) {
            resetContext();
        }

        message.setItemValue(ITEM_ROLE, role);

        // Fire Prompt Event if EventObservers available...
        if (llmPromptEventObservers != null) {
            ImixsAIPromptEvent llmPromptEvent = new ImixsAIPromptEvent(content, workItem);
            try {
                llmPromptEventObservers.fire(llmPromptEvent);
            } catch (ObserverException e) {
                // Check for AdapterException in cause chain
                if (e.getCause() instanceof AdapterException) {
                    AdapterException ae = (AdapterException) e.getCause();
                    throw new PluginException(ae);
                }
                // Re-throw unexpected causes with original error message
                throw new PluginException(ImixsAIContextHandler.class.getSimpleName(),
                        ImixsAIContextHandler.ERROR_UNDEFINED,
                        e.getCause() != null ? e.getCause().getMessage() : e.getMessage(), e);
            }
            content = llmPromptEvent.getPromptTemplate();
        }
        message.setItemValue(ITEM_MESSAGE, content);

        if (timestamp != null) {
            message.setItemValue(ITEM_DATE, timestamp);
        }
        if (userId != null) {
            message.setItemValue(ITEM_USERID, userId);

        }

        context.add(message);
        return this;
    }

    /**
     * Add a tool result message to the conversation. The toolCallId must match the
     * id from the assistant's tool_call response.
     */
    public ImixsAIContextHandler addToolResult(String toolCallId, String content) {
        ItemCollection message = new ItemCollection();
        message.setItemValue(ITEM_ROLE, ROLE_TOOL);
        message.setItemValue(ITEM_MESSAGE, content);
        message.setItemValue(ITEM_TOOL_CALL_ID, toolCallId);
        context.add(message);
        return this;
    }

    /**
     * Adds the raw assistant tool_call message to the context. This is required so
     * the LLM knows what it requested in the next round.
     */
    public ImixsAIContextHandler addToolCallAssistantMessage(String rawMessageJson) {
        ItemCollection message = new ItemCollection();
        message.setItemValue(ITEM_ROLE, ROLE_ASSISTANT);
        message.setItemValue(ITEM_MESSAGE, rawMessageJson);
        message.setItemValue("chat.is_tool_call", true);
        context.add(message);
        return this;
    }

    /**
     * Replaces the content of an existing tool result message. Used to report an
     * error that occurred after a tool call was executed (e.g. a failed workflow
     * completion) without adding a new message. Chat templates require that a tool
     * result is followed by an assistant message, so appending a user message at
     * this point would break the request.
     *
     * @return true if the tool result was found and updated
     */
    public boolean updateToolResult(String toolCallId, String content) {
        if (toolCallId == null || context == null) {
            return false;
        }
        for (int i = context.size() - 1; i >= 0; i--) {
            ItemCollection message = context.get(i);
            if (ROLE_TOOL.equals(message.getItemValueString(ITEM_ROLE))
                    && toolCallId.equals(message.getItemValueString(ITEM_TOOL_CALL_ID))) {
                message.setItemValue(ITEM_MESSAGE, content);
                return true;
            }
        }
        return false;
    }

    /**
     * This method reset the current context.
     */
    public void resetContext() {
        context = new ArrayList<ItemCollection>();
    }

    /**
     * Add a system message to the conversation (for LLM context only, not shown in
     * chat history)
     * 
     * @throws PluginException
     */
    public ImixsAIContextHandler addSystemMessage(String content) throws PluginException {
        return addMessage(ROLE_SYSTEM, content, null, null);
    }

    /**
     * Returns true if the current context already contains a system message. Used
     * to avoid overwriting an existing system prompt on subsequent agent calls.
     */
    public boolean hasSystemMessage() {
        return context.stream()
                .anyMatch(m -> ROLE_SYSTEM.equals(m.getItemValueString(ITEM_ROLE)));
    }

    /**
     * Add a user question (starts new chat history entry)
     * 
     * @throws PluginException
     */
    public ImixsAIContextHandler addQuestion(String content, String userId, Date timestamp) throws PluginException {
        return addMessage(ROLE_USER, content, userId, timestamp);
    }

    /**
     * Add assistant answer (completes current chat history entry)
     * 
     * @throws PluginException
     */
    public ImixsAIContextHandler addAnswer(String content) throws PluginException {
        return addMessage(ROLE_ASSISTANT, content, null, null);
    }

    /**
     * Adds a function/tool definition to the request. Functions are not persisted -
     * they are set by the agent before each request.
     * <p>
     * Each function schema is extended by a mandatory 'explanation' parameter, so
     * the LLM documents every single tool call. The explanation can be evaluated by
     * ToolCallEvent observers, e.g. to write a workflow history entry.
     *
     * @param name           - function name, e.g. "load_skill"
     * @param description    - description for the LLM when to call this function
     * @param parametersJson - JSON schema of the parameters, e.g.
     *                       {"type":"object","properties":{"process_id":{"type":"string"}}}
     */
    public ImixsAIContextHandler addFunction(String name, String description, String parametersJson) {
        JsonObject parameters;
        try (JsonReader reader = Json.createReader(new StringReader(parametersJson))) {
            parameters = reader.readObject();
        }
        parameters = addExplanationParameter(parameters);

        JsonObjectBuilder functionBuilder = Json.createObjectBuilder()
                .add("type", "function")
                .add("function", Json.createObjectBuilder()
                        .add("name", name)
                        .add("description", description)
                        .add("parameters", parameters));
        functions.add(functionBuilder.build());
        return this;
    }

    /**
     * Adds a mandatory 'explanation' parameter to a tool parameter schema. The
     * parameter is inserted as the FIRST property, so the LLM writes its
     * explanation before generating the actual tool arguments. If the schema
     * already defines an 'explanation' property, it is returned unchanged.
     */
    private JsonObject addExplanationParameter(JsonObject schema) {
        JsonObject properties = schema.containsKey("properties")
                ? schema.getJsonObject("properties")
                : JsonValue.EMPTY_JSON_OBJECT;
        if (properties.containsKey(APIUtil.ARG_EXPLANATION)) {
            return schema;
        }

        // Build new properties with 'explanation' first, followed by the original ones
        JsonObjectBuilder newProperties = Json.createObjectBuilder()
                .add(APIUtil.ARG_EXPLANATION, Json.createObjectBuilder()
                        .add("type", "string")
                        .add("description",
                                "One short sentence for the workflow protocol: what you are doing with this "
                                        + "call and why. Write it in the language of the task instructions."));
        properties.forEach((key, value) -> newProperties.add(key, value));

        // Mark 'explanation' as required, keep existing required entries
        JsonArrayBuilder required = Json.createArrayBuilder().add(APIUtil.ARG_EXPLANATION);
        if (schema.containsKey("required")) {
            schema.getJsonArray("required").forEach(value -> required.add(value));
        }

        return Json.createObjectBuilder(schema)
                .add("properties", newProperties)
                .add("required", required)
                .build();
    }

    /**
     * This method reads an Imixs PromptDefinition and builds as a new message entry
     * list into the current context. The method evaluates the attribute 'role' from
     * the tag prompt containing the template.
     * <p>
     * The method fires a prompt event to all registered PromptEvent Observer
     * classes. This allows adaptors to customize the final prompt.
     * <p>
     * If the prompt definition contains options or tools, the method updates the
     * current Context.
     * 
     * 
     * @param promptTemplate - a imixs-ai prompt XML-Template
     * @param workitem       - the workitem to be processed
     * @throws PluginException
     * @throws AdapterException
     */
    public ImixsAIContextHandler loadPromptDefinition(String promptTemplate)
            throws PluginException, AdapterException {

        if (workItem == null) {
            throw new PluginException(
                    ImixsAIContextHandler.class.getSimpleName(),
                    ERROR_INVALID_PARAMETER,
                    "Workitem is not set - call importContext or set workitem!");
        }

        if (promptTemplate == null || promptTemplate.isBlank()) {
            throw new PluginException(
                    ImixsAIContextHandler.class.getSimpleName(),
                    ERROR_INVALID_PARAMETER,
                    "No prompt template defined - check BPMN configuration!");
        }

        this.promptTemplate = promptTemplate;

        String prompt = null;
        String role = null;
        // Extract Meta Information from XML....
        try {
            DocumentBuilder builder = XMLParser.getSecureDocumentBuilder();
            Document doc = builder.parse(new java.io.ByteArrayInputStream(this.promptTemplate.getBytes()));

            log("├── addPromptDefinition...");

            // check prompt options
            promptOptions = "";
            NodeList optionNodes = doc.getElementsByTagName("options");
            if (optionNodes.getLength() > 0) {
                Node modelNode = optionNodes.item(0);
                promptOptions = modelNode.getTextContent();
            }
            // support deprecated prompt_options
            if (promptOptions.isBlank()) {
                optionNodes = doc.getElementsByTagName("prompt_options");
                if (optionNodes.getLength() > 0) {
                    logger.warning("Deprecated promptDefinition - use 'options' instead of 'prompt_options'!");
                    Node modelNode = optionNodes.item(0);
                    promptOptions = modelNode.getTextContent();
                }
            }
            if (!promptOptions.isBlank()) {
                log("│   ├── merge PromptOptions: " + promptOptions);
                this.addOptions(promptOptions); // <-- Merge auf Layer 1+2 drauf
            }

            // check tools
            if (toolCallsEnabled && toolCallHandlers != null) {
                NodeList toolNodes = doc.getElementsByTagName("tools");
                if (toolNodes.getLength() > 0) {
                    Node modelNode = toolNodes.item(0);
                    promptTools = modelNode.getTextContent();
                    log("│   ├── init tools: " + promptTools);
                }
            }

            // extract each prompt and role
            NodeList promptNodes = doc.getElementsByTagName("prompt");
            for (int i = 0; i < promptNodes.getLength(); i++) {

                Element modelNode = (Element) promptNodes.item(i);
                // prompt = modelNode.getTextContent();
                prompt = getElementContent(modelNode); // Handles all cases
                role = modelNode.getAttribute("role");
                if (role.isBlank()) {
                    role = ROLE_USER;
                }
                addMessage(role, prompt, null, null);
            }

        } catch (IOException | ParserConfigurationException | SAXException | TransformerException e) {
            throw new PluginException(
                    ImixsAIContextHandler.class.getSimpleName(),
                    ImixsAIContextHandler.ERROR_PROMPT_TEMPLATE,
                    "Unable to extract meta data from prompt template: " + e.getMessage(), e);
        }

        return this;
    }

    /**
     * Register toolCall Handler: if toolCallsEnabled are enabled and prompt_tools
     * are defined only allowed tool calls will be added
     * 
     * @throws PluginException
     */
    public void registerTools() throws PluginException {
        if (toolCallsEnabled && toolCallHandlers != null) {
            List<String> allowedToolCalls = new ArrayList<>();
            if (promptTools != null && !promptTools.isBlank()) {
                String[] toolList = promptTools.split(",");
                for (String toolCall : toolList) {
                    allowedToolCalls.add(toolCall.trim());
                }
                // add default toolCall 'task_complete' if not yet added!
                if (allowedToolCalls.size() > 0 && !allowedToolCalls.contains("task_complete")) {
                    allowedToolCalls.add("task_complete");
                }
            }

            for (ToolCallHandler handler : toolCallHandlers) {
                String toolName = handler.getToolName();
                // if no toolCalls are defined, all toolCallhandler can be registered
                if (allowedToolCalls.isEmpty()) {
                    log("│   ├── register tool: '" + toolName + "'");
                    handler.register(this);
                } else {
                    // register the toolCall only if the name is listed
                    if (allowedToolCalls.contains(toolName)) {
                        log("│   ├── register tool: '" + toolName + "'");
                        handler.register(this);
                    }
                }
            }
        }
    }

    /**
     * Returns the content of an element - handles both plain text/CDATA and child
     * elements
     **/
    public static String getElementContent(Element element) throws TransformerException {
        // Check if element contains any child elements
        NodeList children = element.getChildNodes();
        boolean hasChildElements = false;

        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i).getNodeType() == Node.ELEMENT_NODE) {
                hasChildElements = true;
                break;
            }
        }

        if (hasChildElements) {
            // Serialize child nodes to preserve XML structure
            return getInnerXml(element);
        } else {
            // Plain text or CDATA - getTextContent() works perfectly
            return element.getTextContent();
        }
    }

    /** Returns the inner XML of an element (all child nodes serialized) */
    public static String getInnerXml(Element element) throws TransformerException {
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.OMIT_XML_DECLARATION, "yes");

        StringWriter writer = new StringWriter();
        NodeList children = element.getChildNodes();

        for (int i = 0; i < children.getLength(); i++) {
            transformer.transform(new DOMSource(children.item(i)), new StreamResult(writer));
        }

        return writer.toString();
    }

    /**
     * Update list of processed workitems
     * 
     * @param uniqueId
     */
    public void addWorkitemRef(String uniqueId) {
        if (uniqueId != null && !uniqueId.isBlank() && !workitemRefs.contains(uniqueId)) {
            workitemRefs.add(uniqueId);
        }
    }

    /**
     * Return list of processed workitems.
     * 
     * @return
     */
    public List<String> getWorkitemRefs() {
        return workitemRefs;
    }

    /**
     * Replaces the current options with the given LLMOptions. Used to seed the
     * handler with endpoint defaults and BPMN-event overrides before the prompt
     * definition is added.
     */
    public ImixsAIContextHandler setLlmOptions(LLMOptions options) {
        this.llmOptions = (options != null) ? options : new LLMOptions();
        return this;
    }

    /**
     * Replaces the current options from a JSON string. Convenience overload.
     */
    public ImixsAIContextHandler setOptions(String optionsJson) {
        this.llmOptions = new LLMOptions(optionsJson);
        return this;
    }

    /**
     * Merges additional options on top of the current options. Existing keys are
     * overridden by matching keys in the new options. Used to apply prompt-level
     * overrides on top of seeded defaults.
     */
    public ImixsAIContextHandler addOptions(String optionsJson) {
        this.llmOptions.merge(optionsJson);
        return this;
    }

    /**
     * Merges additional options on top of the current options.
     */
    public ImixsAIContextHandler addOptions(LLMOptions other) {
        this.llmOptions.merge(other);
        return this;
    }

    /**
     * Merges the given options as the BASE layer underneath whatever is already set
     * in the current llmOptions (e.g. restored BPMN options or freshly parsed
     * prompt-level options). Existing keys in llmOptions take precedence over the
     * base layer - this lets the endpoint act as a fallback default, never
     * overriding an explicit BPMN-level override.
     */
    public ImixsAIContextHandler mergeBaseOptions(LLMOptions baseOptions) {
        if (baseOptions != null && !baseOptions.isEmpty()) {
            LLMOptions combined = new LLMOptions(baseOptions.toJson());
            combined.merge(this.llmOptions); // current (higher-priority) options win
            this.llmOptions = combined;
        }
        return this;
    }

    /**
     * Returns a JSON Object presenting an OpenAI API Message request object
     */
    public JsonObject getOpenAIMessageObject() {
        JsonObjectBuilder builder = Json.createObjectBuilder();

        // Build messages array
        JsonArrayBuilder messagesArray = Json.createArrayBuilder();
        for (ItemCollection message : context) {

            // Tool call assistant message? - embed as native JSON object
            if (message.getItemValueBoolean("chat.is_tool_call")) {
                String rawJson = message.getItemValueString(ITEM_MESSAGE);
                try (JsonReader reader = Json.createReader(new StringReader(rawJson))) {
                    messagesArray.add(reader.readObject()); // directly embedded, not wrapped!
                }
                continue;
            }

            // normal message
            JsonObjectBuilder messageBuilder = Json.createObjectBuilder();
            messageBuilder.add("role", message.getItemValueString(ITEM_ROLE));
            messageBuilder.add("content", message.getItemValueString(ITEM_MESSAGE));
            // Add tool_call_id if role is "tool"
            if (ROLE_TOOL.equals(message.getItemValueString(ITEM_ROLE))) {
                messageBuilder.add("tool_call_id",
                        message.getItemValueString(ITEM_TOOL_CALL_ID));
            }
            messagesArray.add(messageBuilder);
        }
        builder.add("messages", messagesArray);

        // Add tools array if functions are defined
        if (!functions.isEmpty()) {
            JsonArrayBuilder toolsArray = Json.createArrayBuilder();
            for (JsonObject function : functions) {
                toolsArray.add(function);
            }
            builder.add("tools", toolsArray);
            builder.add("tool_choice", toolChoice);
        }

        // Merge all resolved options into the request body
        JsonObject opts = llmOptions.toJson();
        for (String key : opts.keySet()) {
            builder.add(key, opts.get(key));
        }

        if (stream) {
            builder.add("stream", true);
        }
        JsonObject result = builder.build();
        logger.fine("│   ├── generated JSON: " + result.toString());
        return result;
    }

    /**
     * Converts the current Message Object into JSON string
     */
    @Override
    public String toString() {
        return getOpenAIMessageObject().toString();
    }

    /**
     * Get chat history for UI display
     */
    public List<ItemCollection> getContext() {
        if (context == null) {
            context = new ArrayList<ItemCollection>();
        }
        return context;
    }

    /**
     * Returns the last message object in the context
     * 
     * @return
     */
    public ItemCollection getLastMessage() {
        if (context == null) {
            return null;
        }
        return context.get(context.size() - 1);
    }

    /**
     * Returns the content of the last message by role. If no role is defined, the
     * method returns the last Assistent Message. Tool-call messages (raw JSON) are
     * skipped, since they don't represent a plain text answer.
     *
     * @return the last message content, or null if none exists
     */
    public String getLastMessage(String role) {
        if (context == null) {
            return null;
        }
        if (role == null || role.isBlank()) {
            role = ROLE_ASSISTANT;
        }
        for (int i = context.size() - 1; i >= 0; i--) {
            ItemCollection message = context.get(i);
            boolean isToolCall = message.getItemValueBoolean("chat.is_tool_call");
            if (role.equals(message.getItemValueString(ITEM_ROLE)) && !isToolCall) {
                return message.getItemValueString(ITEM_MESSAGE);
            }
        }
        return null;
    }

    /**
     * converts the Map List of a workitem into a List of ItemCollections
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    public void importContext(ItemCollection workitem, String itemNameContext) {
        this.init();
        this.workItem = workitem;
        this.itemNameContext = itemNameContext;
        context = new ArrayList<ItemCollection>();

        List<Object> mapOrderItems = workitem.getItemValue(itemNameContext);
        for (Object mapOderItem : mapOrderItems) {
            if (mapOderItem instanceof Map) {
                ItemCollection itemCol = new ItemCollection((Map) mapOderItem);
                context.add(itemCol);
            }
        }

        // restore prompt options
        this.promptOptions = workitem.getItemValueString(itemNameContext + ".options");
        if (this.promptOptions != null && !this.promptOptions.isBlank()) {
            this.addOptions(this.promptOptions);
        }

        // restore tools
        this.promptTools = workitem.getItemValueString(itemNameContext + ".tools");

    }

    /**
     * This method stores all messages back into the workitem.
     * 
     * @param workitem
     */
    @SuppressWarnings({ "rawtypes" })
    public void storeContext() {
        List<Map> messages = new ArrayList<Map>();
        // convert the child ItemCollection elements into a List of Map
        if (context != null) {
            // iterate over all message items..
            for (ItemCollection messageItem : context) {
                messages.add(messageItem.getAllItems());
            }
            // Update the workitem
            logger.fine("...store " + messages.size() + " messages back into " + itemNameContext);
            workItem.replaceItemValue(itemNameContext, messages);
        }

        // store current options and tools
        workItem.replaceItemValue(this.itemNameContext + ".options", promptOptions);
        workItem.replaceItemValue(this.itemNameContext + ".tools", promptTools);
    }
}