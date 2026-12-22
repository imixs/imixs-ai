package org.imixs.ai.api;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.StringReader;

import org.imixs.ai.toolcall.ToolCallResult;
import org.imixs.workflow.exceptions.AdapterException;
import org.junit.jupiter.api.Test;

import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;

/**
 * Tests how the OpenAIAPIService reads the parts of an assistant message with
 * tool calls. Servers differ: the text ('content') can be missing, null, empty
 * or a text; tool call arguments can be a JSON string or a JSON object.
 */
public class TestToolCallParsing {

    private static final String TOOL_CALLS = "\"tool_calls\":[{\"id\":\"c1\",\"type\":\"function\","
            + "\"function\":{\"name\":\"build_model\",\"arguments\":\"{\\\"model\\\":{}}\"}}]";

    @Test
    public void testContentWithText() {
        JsonObject message = json("{\"role\":\"assistant\",\"content\":\"  Ich habe das Modell erstellt. \","
                + TOOL_CALLS + "}");
        assertEquals("Ich habe das Modell erstellt.", OpenAIAPIService.readContent(message));
        assertEquals("29 chars", OpenAIAPIService.describeContent(message));
        assertEquals(1, OpenAIAPIService.readToolCalls(message).size());
    }

    @Test
    public void testContentNullMissingOrEmpty() {
        JsonObject withNull = json("{\"role\":\"assistant\",\"content\":null," + TOOL_CALLS + "}");
        JsonObject missing = json("{\"role\":\"assistant\"," + TOOL_CALLS + "}");
        JsonObject empty = json("{\"role\":\"assistant\",\"content\":\"\"," + TOOL_CALLS + "}");

        assertEquals("", OpenAIAPIService.readContent(withNull));
        assertEquals("", OpenAIAPIService.readContent(missing));
        assertEquals("", OpenAIAPIService.readContent(empty));
        assertEquals("", OpenAIAPIService.readContent(null));

        assertEquals("(null)", OpenAIAPIService.describeContent(withNull));
        assertEquals("(missing)", OpenAIAPIService.describeContent(missing));
        assertEquals("(empty)", OpenAIAPIService.describeContent(empty));
    }

    @Test
    public void testNoToolCalls() {
        assertTrue(OpenAIAPIService.readToolCalls(json("{\"content\":\"Hallo\"}")).isEmpty());
        assertTrue(OpenAIAPIService.readToolCalls(json("{\"tool_calls\":null}")).isEmpty());
        assertTrue(OpenAIAPIService.readToolCalls(null).isEmpty());
    }

    @Test
    public void testArgumentsAsStringOrObject() throws AdapterException {
        // OpenAI: JSON in JSON
        JsonObject asString = json("{\"name\":\"t\",\"arguments\":\"{\\\"a\\\":1}\"}");
        assertEquals(1, OpenAIAPIService.readArguments("t", asString).getInt("a"));
        // Ollama: JSON object
        JsonObject asObject = json("{\"name\":\"t\",\"arguments\":{\"a\":2}}");
        assertEquals(2, OpenAIAPIService.readArguments("t", asObject).getInt("a"));
        // missing or empty arguments
        assertTrue(OpenAIAPIService.readArguments("t", json("{\"name\":\"t\"}")).isEmpty());
        assertTrue(OpenAIAPIService.readArguments("t", json("{\"name\":\"t\",\"arguments\":\"\"}")).isEmpty());
    }

    @Test
    public void testInvalidArguments() {
        JsonObject invalid = json("{\"name\":\"t\",\"arguments\":\"{model: kaputt\"}");
        assertThrows(AdapterException.class, () -> OpenAIAPIService.readArguments("t", invalid));
        JsonObject array = json("{\"name\":\"t\",\"arguments\":\"[1,2]\"}");
        assertThrows(AdapterException.class, () -> OpenAIAPIService.readArguments("t", array));
    }

    /** A plain text answer is no tool call, also with finish_reason=tool_calls. */
    @Test
    public void testTextAnswerIsNoToolCall() throws AdapterException {
        OpenAIAPIService service = new OpenAIAPIService();
        ImixsAIContextHandler context = new ImixsAIContextHandler();
        context.setDebug(true);
        assertNull(service.processToolCallResult("{\"choices\":[{\"finish_reason\":\"stop\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"Hallo\"}}]}", context, null));
        assertNull(service.processToolCallResult("{\"choices\":[{\"finish_reason\":\"tool_calls\","
                + "\"message\":{\"role\":\"assistant\",\"content\":\"Hallo\"}}]}", context, null));
        assertNull(service.processToolCallResult("{\"content\":\"llama.cpp\"}", context, null));
    }

    @Test
    public void testToolCallResultContentNeverNull() {
        assertEquals("", new ToolCallResult(true, false, null, null).getContent());
        assertEquals("", new ToolCallResult(true, false, null, null, null).getContent());
        assertEquals("Text", new ToolCallResult(true, false, null, null, "Text").getContent());
    }

    private static JsonObject json(String text) {
        try (JsonReader reader = Json.createReader(new StringReader(text))) {
            return reader.readObject();
        }
    }
}
