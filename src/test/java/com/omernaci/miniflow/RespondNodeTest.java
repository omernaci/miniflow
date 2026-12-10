package com.omernaci.miniflow;

import com.omernaci.miniflow.node.NodeTypeInfo;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.notNullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class RespondNodeTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    WorkflowService store;

    @Autowired
    WorkflowEngine engine;

    @AfterEach
    void cleanUp() {
        store.delete("respond-test");
    }

    private void hook(Map<String, Object> respondParams) {
        store.save(new Workflow("respond-test", "Respond", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", "respond-test")),
                new NodeDef("reply", "respond", respondParams)
        ), List.of(new Connection("start", "reply", null))));
    }

    @Test
    void setsStatusHeadersAndJsonBody() throws Exception {
        hook(Map.of("status", 201,
                "headers", Map.of("Location", "/orders/{{ input.id }}"),
                "body", "{{ input }}"));

        mvc.perform(post("/webhook/respond-test").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"id\":42,\"item\":\"book\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/orders/42"))
                .andExpect(header().string("X-MiniFlow-Execution-Id", notNullValue()))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.item").value("book"))
                .andExpect(jsonPath("$.executionId").doesNotExist());
    }

    @Test
    void textBodyIsSentAsPlainText() throws Exception {
        hook(Map.of("status", "202", "body", "Hello {{ input.name }}"));

        mvc.perform(get("/webhook/respond-test").param("name", "Ali"))
                .andExpect(status().isAccepted())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("Hello Ali"));
    }

    @Test
    void contentTypeHeaderWins() throws Exception {
        hook(Map.of("headers", Map.of("Content-Type", "application/xml"), "body", "<ok>{{ input.name }}</ok>"));

        mvc.perform(get("/webhook/respond-test").param("name", "Ali"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_XML))
                .andExpect(content().string("<ok>Ali</ok>"));
    }

    @Test
    void noBodyGivesAnEmptyResponse() throws Exception {
        hook(Map.of("status", 204));

        mvc.perform(get("/webhook/respond-test"))
                .andExpect(status().isNoContent())
                .andExpect(content().string(""));
    }

    @Test
    void respondNodeCanBeOnAnErrorBranch() throws Exception {
        store.save(new Workflow("respond-test", "Respond", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", "respond-test")),
                new NodeDef("fail", "respond", Map.<String, Object>of("status", 99), null, null, null, NodeDef.ON_ERROR_BRANCH),
                new NodeDef("ok", "respond", Map.of("status", 200, "body", "ok")),
                new NodeDef("failed", "respond", Map.of("status", 502, "body", Map.of("error", "{{ input.nodeId }}")))
        ), List.of(
                new Connection("start", "fail", null),
                new Connection("fail", "ok", null),
                new Connection("fail", "failed", NodeDef.ERROR_BRANCH))));

        mvc.perform(get("/webhook/respond-test"))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.error").value("fail"));
    }

    @Test
    void failedExecutionKeepsTheDefaultErrorResponse() throws Exception {
        store.save(new Workflow("respond-test", "Respond", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", "respond-test")),
                new NodeDef("reply", "respond", Map.of("status", 201, "body", "created")),
                new NodeDef("boom", "respond", Map.of("status", 1000))
        ), List.of(
                new Connection("start", "reply", null),
                new Connection("reply", "boom", null))));

        mvc.perform(get("/webhook/respond-test"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value("ERROR"));
    }

    @Test
    void invalidStatusOrHeaderFailsTheNode() throws Exception {
        hook(Map.of("status", 99, "body", "x"));
        mvc.perform(get("/webhook/respond-test"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value("ERROR"));

        hook(Map.of("headers", Map.of("X-Evil", "a\r\nSet-Cookie: x=1"), "body", "x"));
        mvc.perform(get("/webhook/respond-test"))
                .andExpect(status().isInternalServerError())
                .andExpect(header().doesNotExist("Set-Cookie"));
    }

    @Test
    void defaultResponseUnchangedWithoutRespondNode() throws Exception {
        store.save(new Workflow("respond-test", "Respond", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", "respond-test")),
                new NodeDef("reply", "set", Map.of("keepInput", false, "values", Map.of("hello", "{{ input.name }}")))
        ), List.of(new Connection("start", "reply", null))));

        mvc.perform(get("/webhook/respond-test").param("name", "Ali"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.executionId").exists())
                .andExpect(jsonPath("$.data.hello").value("Ali"));
    }

    @Test
    void isListedForTheEditor() {
        NodeTypeInfo info = engine.nodeTypes().stream().filter(t -> t.type().equals("respond")).findFirst().orElseThrow();
        assertThat(info.fields()).extracting(f -> f.name()).containsExactly("status", "headers", "body");
    }
}
