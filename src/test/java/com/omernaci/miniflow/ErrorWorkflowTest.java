package com.omernaci.miniflow;

import com.omernaci.miniflow.execution.Execution;
import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.execution.ExecutionStore;
import com.omernaci.miniflow.workflow.RetryPolicy;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static com.omernaci.miniflow.TestAuthentication.admin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "miniflow.error-workflow=default-error-handler",
        "spring.datasource.url=jdbc:h2:mem:miniflow-error-workflow-test;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles("test")
@AutoConfigureMockMvc
class ErrorWorkflowTest {

    private static final String DEFAULT_HANDLER = "default-error-handler";

    @Autowired
    WorkflowService workflows;

    @Autowired
    ExecutionService executions;

    @Autowired
    ExecutionStore history;

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @BeforeEach
    void saveDefaultHandler() {
        workflows.save(handler(DEFAULT_HANDLER));
    }

    @AfterEach
    void clearDefaultHandler() {
        workflows.delete(DEFAULT_HANDLER);
    }

    @Test
    void workflowOverrideReceivesFailureAfterRetries() {
        String handlerId = "order-error-handler";
        workflows.save(handler(handlerId));
        Workflow source = workflows.save(workflow("failed-order", new NodeDef("fail", "wait", Map.of("seconds", 999),
                null, null, new RetryPolicy(2, 1L, 1.0)), handlerId));

        Execution failed = executions.run(source, Map.of(), "manual");

        assertThat(failed.status()).isEqualTo("ERROR");
        assertThat(history.find(failed.id())).hasValueSatisfying(saved ->
                assertThat(saved.status()).isEqualTo("ERROR"));
        assertThat(failed.steps().getLast().attempts()).isEqualTo(3);
        assertThat(history.recentForWorkflow(DEFAULT_HANDLER, 10)).isEmpty();
        assertThat(history.recentForWorkflow(handlerId, 10)).singleElement().satisfies(handled -> {
            assertThat(handled.mode()).isEqualTo("error");
            assertThat(handled.status()).isEqualTo("SUCCESS");
            assertThat(handled.trigger()).isEqualTo(Map.of(
                    "workflowId", source.id(),
                    "workflowName", source.name(),
                    "executionId", failed.id(),
                    "nodeId", "fail",
                    "error", failed.steps().getLast().error()));
            assertThat(handled.steps().getLast().output()).containsEntry("failedNode", "fail");
        });
    }

    @Test
    void globalDefaultRunsForTerminalFailuresOnly() {
        NodeDef handledNode = new NodeDef("fail", "wait", Map.of("seconds", 999),
                null, null, null, NodeDef.ON_ERROR_BRANCH);
        Workflow recovered = new Workflow("recovered-workflow", "Recovered", List.of(
                new NodeDef("start", "trigger", Map.of()), handledNode, new NodeDef("recover", "set", Map.of())),
                List.of(new Connection("start", "fail", null), new Connection("fail", "recover", "error")));
        assertThat(executions.run(recovered, Map.of(), "manual").status()).isEqualTo("SUCCESS");
        assertThat(executions.run(handler("successful-workflow"), Map.of("nodeId", "sample"), "manual").status())
                .isEqualTo("SUCCESS");

        Execution failed = executions.run(workflow("use-default-handler", failingNode(), null), Map.of(), "schedule");

        assertThat(failed.status()).isEqualTo("ERROR");
        assertThat(history.recentForWorkflow(DEFAULT_HANDLER, 10)).singleElement().satisfies(handled ->
                assertThat(handled.trigger()).containsEntry("executionId", failed.id()));
    }

    @Test
    void failingHandlerDoesNotStartAnotherHandler() {
        String sourceId = "cycle-source";
        String handlerId = "cycle-handler";
        Workflow source = workflows.save(workflow(sourceId, failingNode(), handlerId));
        workflows.save(workflow(handlerId, failingNode(), sourceId));

        Execution failed = executions.run(source, Map.of(), "queue");

        assertThat(failed.status()).isEqualTo("ERROR");
        assertThat(history.recentForWorkflow(sourceId, 10)).extracting(Execution::id).containsExactly(failed.id());
        assertThat(history.recentForWorkflow(handlerId, 10)).singleElement().satisfies(handled -> {
            assertThat(handled.status()).isEqualTo("ERROR");
            assertThat(handled.trigger()).containsEntry("executionId", failed.id());
        });
        assertThat(history.recentForWorkflow(DEFAULT_HANDLER, 10)).isEmpty();
    }

    @Test
    void selfReferenceAndMissingHandlerPreserveOriginalFailure() {
        String selfId = "self-handler";
        Workflow self = workflows.save(workflow(selfId, failingNode(), selfId));
        Execution selfFailure = executions.run(self, Map.of(), "manual");
        Execution missingFailure = executions.run(workflow("missing-handler-source", failingNode(), "missing-handler"),
                Map.of(), "manual");

        assertThat(selfFailure.status()).isEqualTo("ERROR");
        assertThat(history.recentForWorkflow(selfId, 10)).extracting(Execution::id).containsExactly(selfFailure.id());
        assertThat(missingFailure.status()).isEqualTo("ERROR");
        assertThat(history.find(missingFailure.id())).hasValueSatisfying(saved ->
                assertThat(saved.status()).isEqualTo("ERROR"));
        assertThat(history.recentForWorkflow(DEFAULT_HANDLER, 10)).isEmpty();
    }

    @Test
    void errorWorkflowSurvivesImportActivationAndApiSave() throws Exception {
        String id = "error-workflow-roundtrip";
        Workflow imported = workflows.importJson("""
                {"id": "error-workflow-roundtrip", "errorWorkflow": "on-error-notify",
                 "nodes": [{"id": "start", "type": "trigger"}]}
                """, false).getFirst();

        assertThat(imported.errorWorkflow()).isEqualTo("on-error-notify");
        Workflow active = workflows.setActive(id, true).orElseThrow();
        assertThat(active.errorWorkflow()).isEqualTo("on-error-notify");
        mvc.perform(put("/api/workflows/{id}", id).with(admin())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(active)))
                .andExpect(status().isOk());
        mvc.perform(get("/api/workflows/{id}", id).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errorWorkflow").value("on-error-notify"));
        mvc.perform(get("/workflows/{id}/export", id).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.errorWorkflow").value("on-error-notify"));
        mvc.perform(get("/workflows/{id}/edit", id).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("on-error-notify")));
    }

    private Workflow handler(String id) {
        return workflow(id, new NodeDef("capture", "set",
                Map.of("values", Map.of("failedNode", "{{ input.nodeId }}"))), null);
    }

    private NodeDef failingNode() {
        return new NodeDef("fail", "wait", Map.of("seconds", 999));
    }

    private Workflow workflow(String id, NodeDef node, String errorWorkflow) {
        return new Workflow(id, "Workflow " + id, false, List.of(new NodeDef("start", "trigger", Map.of()), node),
                List.of(new Connection("start", node.id(), null)), errorWorkflow);
    }
}
