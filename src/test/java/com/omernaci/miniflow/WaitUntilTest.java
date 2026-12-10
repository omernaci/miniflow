package com.omernaci.miniflow;

import com.omernaci.miniflow.execution.Execution;
import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.execution.ExecutionStore;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.context.support.GenericWebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static com.omernaci.miniflow.TestAuthentication.admin;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class WaitUntilTest {

    @Autowired ExecutionService executions;
    @Autowired ExecutionStore history;
    @Autowired WorkflowService workflows;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper mapper;

    @Test
    void waitsUntilAnAbsoluteTimeWithAnOffset() {
        OffsetDateTime at = OffsetDateTime.parse("2099-01-15T09:00:00+03:00");
        Execution ex = executions.run(workflow("absolute-wait-test", Map.of("at", at.toString())), Map.of(), "manual");

        assertThat(ex.status()).isEqualTo("WAITING");
        assertThat(ex.waiting().resumeAt()).isEqualTo(at.toInstant());
        assertThat(ex.steps().getLast().status()).isEqualTo("WAITING");
        assertThat(ex.steps()).hasSize(2);
    }

    @Test
    void aPastTimeContinuesImmediatelyWithTheOriginalInput() {
        Map<String, Object> trigger = Map.of("name", "Ada");
        Execution ex = executions.run(workflow("past-wait-test", Map.of("at", "2000-01-01T00:00:00Z")), trigger, "manual");

        assertThat(ex.status()).isEqualTo("SUCCESS");
        assertThat(ex.waiting()).isNull();
        assertThat(ex.steps().get(1).output()).isEqualTo(trigger);
    }

    @Test
    void rejectsMissingAndInvalidValues() {
        for (Map<String, Object> params : List.of(Map.<String, Object>of(),
                Map.<String, Object>of("at", "tomorrow"), Map.<String, Object>of("plus", "3 days"))) {
            Execution ex = executions.run(workflow("invalid-wait-test", params), Map.of(), "manual");
            assertThat(ex.status()).isEqualTo("ERROR");
            assertThat(ex.steps().getLast().nodeId()).isEqualTo("wait");
        }
    }

    @Test
    void acceptsWebhookWithRelativeWaitAndResumesAutomatically() throws Exception {
        Workflow wf = workflows.save(workflow("scheduled-wait-test", Map.of("plus", "PT1S")).withActive(true));
        try {
            Instant before = Instant.now();
            String response = mvc.perform(get("/webhook/{path}", wf.id()).param("name", "Ada"))
                    .andExpect(status().isAccepted())
                    .andExpect(jsonPath("$.status").value("WAITING"))
                    .andReturn().getResponse().getContentAsString();
            String id = mapper.readTree(response).path("executionId").asString();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                Execution done = history.find(id).orElseThrow();
                assertThat(done.status()).isEqualTo("SUCCESS");
                assertThat(done.steps().getLast().output()).containsEntry("name", "Ada");
                assertThat(Instant.now()).isAfterOrEqualTo(before.plusSeconds(1));
            });
        } finally {
            workflows.delete(wf.id());
        }
    }

    @Test
    void waitingHistoryShowsTheResumeTime() throws Exception {
        Execution ex = executions.run(workflow("waiting-history-test", Map.of("plus", "PT3H")), Map.of(), "manual");

        mvc.perform(get("/api/executions/{id}", ex.id()).with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("WAITING"))
                .andExpect(jsonPath("$.waiting.resumeAt").exists());
        mvc.perform(get("/executions/{id}", ex.id()).with(admin()))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Scheduled to resume at")));
    }

    @Test
    void resumesAtTheSavedTimeAfterRestart(@TempDir Path database) {
        Execution waiting;
        Workflow wf = workflow("restart-wait-until-test", Map.of("at", "{{ trigger.createdAt }}", "plus", "P3D"));
        try (var app = start(database)) {
            Instant resumeAt = Instant.now().truncatedTo(ChronoUnit.MILLIS).plusSeconds(4);
            Map<String, Object> input = Map.of("createdAt", resumeAt.minus(3, ChronoUnit.DAYS).toString(), "name", "Ada");
            waiting = app.getBean(ExecutionService.class).run(wf, input, "manual");
            assertThat(waiting.waiting().resumeAt()).isEqualTo(resumeAt);
            assertThat(waiting.status()).isEqualTo("WAITING");
        }
        try (var app = start(database)) {
            ExecutionStore restartedHistory = app.getBean(ExecutionStore.class);
            await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
                Execution done = restartedHistory.find(waiting.id()).orElseThrow();
                assertThat(done.status()).isEqualTo("SUCCESS");
                assertThat(done.waiting()).isNull();
                assertThat(done.steps()).extracting(step -> step.nodeId()).containsExactly("start", "wait", "after");
                assertThat(done.steps().getLast().output()).isEqualTo(waiting.trigger());
                assertThat(Instant.now()).isAfterOrEqualTo(waiting.waiting().resumeAt());
            });
        }
    }

    private static ConfigurableApplicationContext start(Path database) {
        return new SpringApplicationBuilder(MiniFlowApplication.class)
                .contextFactory(type -> new GenericWebApplicationContext(new MockServletContext()))
                .profiles("test").run("--spring.datasource.url=jdbc:h2:file:" + database.resolve("miniflow"));
    }

    private static Workflow workflow(String id, Map<String, Object> params) {
        return new Workflow(id, "Test wait", List.of(new NodeDef("start", "trigger", Map.of("path", id)),
                new NodeDef("wait", "waitUntil", params), new NodeDef("after", "set", Map.of())),
                List.of(new Connection("start", "wait", null), new Connection("wait", "after", null)));
    }
}
