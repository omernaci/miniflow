package com.omernaci.miniflow;

import com.jayway.jsonpath.JsonPath;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.execution.Execution;
import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.execution.ExecutionStore;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.support.GenericWebApplicationContext;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static com.omernaci.miniflow.TestAuthentication.admin;
import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Import(WaitingExecutionTest.PauseNodes.class)
class WaitingExecutionTest {

    private static final String WORKFLOW_ID = "execution-waiting-test";

    @Autowired MockMvc mvc;
    @Autowired WorkflowService workflows;
    @Autowired ExecutionService executions;
    @Autowired ExecutionStore store;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void cleanUp() {
        workflows.delete(WORKFLOW_ID);
    }

    @Test
    void webhookWaitIsVisibleAndResumesThroughTheApi() throws Exception {
        workflows.save(simpleWorkflow(Map.of()));
        String body = mvc.perform(post("/webhook/" + WORKFLOW_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"order\":42}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andReturn().getResponse().getContentAsString();
        String id = JsonPath.read(body, "$.executionId");
        Execution waiting = store.find(id).orElseThrow();
        String waitId = waiting.waiting().id();

        mvc.perform(get("/executions").with(admin()).param("status", "WAITING").param("workflow", WORKFLOW_ID))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/executions/" + id)))
                .andExpect(content().string(containsString("badge warn")));
        mvc.perform(get("/executions/{id}", id).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Paused at node hold")));
        mvc.perform(get("/api/executions/{id}", id).with(bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.waiting.id").value(waitId))
                .andExpect(jsonPath("$.waiting.nodeId").value("hold"));

        mvc.perform(post("/api/executions/{id}/resume", id).with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"waitId\":\"" + waitId + "\",\"branch\":\"unknown\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/executions/{id}/resume", id).with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"waitId\":\"" + waitId + "\",\"branch\":\"approved\",\"data\":{\"who\":\"Ada\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.waiting").doesNotExist())
                .andExpect(jsonPath("$.steps[2].output.order").value(42))
                .andExpect(jsonPath("$.steps[2].output.who").value("Ada"));
        mvc.perform(post("/api/executions/{id}/resume", id).with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"waitId\":\"" + waitId + "\"}"))
                .andExpect(status().isConflict());
        assertThat(store.recentForWorkflow(WORKFLOW_ID, 10)).singleElement().satisfies(finished ->
                assertThat(finished.startedAt()).isEqualTo(waiting.startedAt()));
    }

    @Test
    void resumesNestedLoopsWithTheirPendingBranchesAndOriginalContext() {
        Workflow workflow = workflows.save(new Workflow(WORKFLOW_ID, "Nested wait", List.of(
                new NodeDef("start", "trigger", Map.of()),
                set("before", Map.of("original", "{{ trigger.large }}")),
                new NodeDef("outer", "loop", Map.of("items", "{{ trigger.groups }}")),
                new NodeDef("inner", "loop", Map.of("items", "{{ loop.item }}")),
                new NodeDef("hold", "testPause", Map.of()),
                set("item", Map.of("number", "{{ loop.number }}", "value", "{{ loop.item }}",
                        "who", "{{ input.who }}", "original", "{{ before.original }}")),
                set("afterInner", Map.of("group", "{{ loop.number }}", "items", "{{ input.items }}")),
                set("sibling", Map.of("lengthCheck", "{{ input.original }}")),
                set("end", Map.of("groups", "{{ input.items }}"))
        ), List.of(link("start", "before"), link("before", "outer"), link("before", "sibling"),
                new Connection("outer", "inner", "item"), new Connection("inner", "hold", "item"),
                new Connection("hold", "item", "approved"), new Connection("inner", "afterInner", "done"),
                new Connection("outer", "end", "done"))));
        String large = "a".repeat(22_000);
        Execution first = executions.run(workflow, Map.of("large", large, "groups", List.of(List.of("a", "b"), List.of("c"))),
                "manual");
        assertThat(store.find(first.id()).orElseThrow().trigger().get("large")).isNotEqualTo(large);

        jdbc.update("update executions set started_at = ? where id = ?", LocalDateTime.now().minusYears(1), first.id());
        store.cleanup();
        assertThat(store.find(first.id())).isPresent();
        workflows.save(simpleWorkflow(Map.of()));

        Execution second = approve(first, "Ada");
        assertThat(second.status()).isEqualTo("WAITING");
        assertThat(second.waiting().id()).isNotEqualTo(first.waiting().id());
        assertThatThrownBy(() -> approve(first, "Duplicate")).isInstanceOfSatisfying(
                ExecutionService.ResumeRejected.class,
                error -> assertThat(error.reason()).isEqualTo(ExecutionService.ResumeRejection.CONFLICT));
        Execution third = approve(second, "Ben");
        Execution finished = approve(third, "Cam");
        assertThat(finished.status()).isEqualTo("SUCCESS");
        assertThat(finished.id()).isEqualTo(first.id());
        assertThat(finished.steps()).filteredOn(s -> s.nodeId().equals("item")).extracting(StepLog::output)
                .containsExactly(
                        Map.of("number", 1, "value", "a", "who", "Ada", "original", large),
                        Map.of("number", 2, "value", "b", "who", "Ben", "original", large),
                        Map.of("number", 1, "value", "c", "who", "Cam", "original", large));
        assertThat(finished.steps()).filteredOn(s -> List.of("start", "before", "sibling", "end").contains(s.nodeId()))
                .extracting(StepLog::nodeId).containsExactly("start", "before", "sibling", "end");
        assertThat(finished.steps()).filteredOn(s -> s.nodeId().equals("afterInner"))
                .extracting(s -> s.output().get("group")).containsExactly(1, 2);
    }

    @Test
    void concurrentSignalsConsumeTheSameWaitOnlyOnce() throws Exception {
        Workflow workflow = workflows.save(simpleWorkflow(Map.of("at", Instant.now().plusSeconds(60).toString())));
        Execution waiting = executions.run(workflow, Map.of(), "manual");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> raceApproval(waiting, start, "Ada"));
            var second = pool.submit(() -> raceApproval(waiting, start, "Ben"));
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                    .containsExactlyInAnyOrder("SUCCESS", "CONFLICT");
        }
        assertThat(store.find(waiting.id()).orElseThrow().steps()).filteredOn(s -> s.nodeId().equals("after")).hasSize(1);
    }

    @Test
    void manualAndTimedWaitsSurviveRestart(@TempDir Path dbDir) {
        String url = "jdbc:h2:file:" + dbDir.resolve("waiting");
        Execution manual;
        Execution timed;
        try (ConfigurableApplicationContext first = start(url)) {
            ExecutionService service = first.getBean(ExecutionService.class);
            manual = service.run(simpleWorkflow(Map.of()), Map.of("order", 42), "manual");
            timed = service.run(simpleWorkflow(Map.of("at", Instant.now().plusSeconds(4).toString())),
                    Map.of("order", 43), "schedule");
            assertThat(manual.status()).isEqualTo("WAITING");
            assertThat(timed.status()).isEqualTo("WAITING");
            assertThat(first.getBean(ExecutionStore.class).find(timed.id()).orElseThrow().status()).isEqualTo("WAITING");
        }
        try (ConfigurableApplicationContext restarted = start(url)) {
            ExecutionStore restartedStore = restarted.getBean(ExecutionStore.class);
            assertThat(restartedStore.find(manual.id()).orElseThrow().waiting()).isEqualTo(manual.waiting());
            Execution finished = restarted.getBean(ExecutionService.class)
                    .resume(manual.id(), manual.waiting().id(), "approved", Map.of("who", "Ada"));
            assertThat(finished.steps().getLast().output()).containsEntry("order", 42).containsEntry("who", "Ada");
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                Execution resumed = restartedStore.find(timed.id()).orElseThrow();
                assertThat(resumed.status()).isEqualTo("SUCCESS");
                assertThat(resumed.waiting()).isNull();
                assertThat(resumed.steps().get(1).branch()).isEqualTo("timeout");
                assertThat(resumed.steps().getLast().output()).containsEntry("order", 43);
            });
        }
    }

    private Execution approve(Execution waiting, String who) {
        return executions.resume(waiting.id(), waiting.waiting().id(), "approved", Map.of("who", who));
    }

    private String raceApproval(Execution waiting, CountDownLatch start, String who) throws InterruptedException {
        start.await();
        try {
            return approve(waiting, who).status();
        } catch (ExecutionService.ResumeRejected error) {
            return error.reason().name();
        }
    }

    private static ConfigurableApplicationContext start(String url) {
        return new SpringApplicationBuilder(MiniFlowApplication.class, PauseNodes.class)
                .profiles("test").web(WebApplicationType.NONE)
                .run("--spring.datasource.url=" + url);
    }

    private static Workflow simpleWorkflow(Map<String, Object> parameters) {
        return new Workflow(WORKFLOW_ID, "Waiting workflow", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", WORKFLOW_ID)),
                new NodeDef("hold", "testPause", parameters),
                new NodeDef("after", "set", Map.of("values", Map.of("resumed", true)))
        ), List.of(link("start", "hold"),
                new Connection("hold", "after", "approved"),
                new Connection("hold", "after", "timeout")));
    }

    private static NodeDef set(String id, Map<String, Object> values) {
        return new NodeDef(id, "set", Map.of("values", values, "keepInput", false));
    }

    private static Connection link(String from, String to) {
        return new Connection(from, to, "main");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PauseNodes {
        @Bean
        NodeExecutor testPause() {
            return new NodeExecutor() {
                @Override
                public String type() {
                    return "testPause";
                }

                @Override
                public List<String> outputs() {
                    return List.of("approved", "timeout");
                }

                @Override
                public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
                    Object at = params.get("at");
                    return at == null ? NodeResult.suspend() : NodeResult.suspendUntil(Instant.parse(at.toString()), "timeout");
                }
            };
        }
    }
}
