package com.omernaci.miniflow;

import com.omernaci.miniflow.credential.CredentialService;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.execution.Execution;
import com.omernaci.miniflow.execution.ExecutionStore;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.restclient.RestClientCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static com.omernaci.miniflow.TestAuthentication.admin;
import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "miniflow.approval-poll-interval=50ms",
        "spring.datasource.url=jdbc:h2:mem:miniflow-approval-test;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApprovalNodeTest {

    private static final String WORKFLOW_ID = "approval-test";
    private static final String MEMBER = "U123TEST";
    private static final String SECRET = "test-slack-signing-secret";
    private static final BlockingQueue<byte[]> MESSAGES = new LinkedBlockingQueue<>();

    @Autowired MockMvc mvc;
    @Autowired CredentialService credentials;
    @Autowired WorkflowService workflows;
    @Autowired ExecutionStore executions;
    @Autowired ObjectMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping routes;

    @TestConfiguration
    static class SlackTransport {
        @Bean
        RestClientCustomizer fakeSlack() {
            return builder -> builder.requestInterceptor((request, body, next) -> {
                assertThat(request.getURI().getHost()).isEqualTo("approval-slack.test");
                if ("/failure".equals(request.getURI().getPath())) {
                    return new MockClientHttpResponse(new byte[0], HttpStatus.INTERNAL_SERVER_ERROR);
                }
                MESSAGES.add(body);
                return new MockClientHttpResponse(new byte[0], HttpStatus.OK);
            });
        }
    }

    @BeforeEach
    void setUp() {
        MESSAGES.clear();
        saveCredential("/post", SECRET, MEMBER);
    }

    @AfterEach
    void cleanUp() {
        workflows.delete(WORKFLOW_ID);
        credentials.delete(WORKFLOW_ID);
    }

    @Test
    void approvalVerifiesTheSlackRequestAndResumesTheSavedWorkflowOnce() throws Exception {
        saveBranches(Map.of());
        String largeValue = "x".repeat(21_000);
        Execution waiting = run(Map.of("amount", 420, "largeValue", largeValue));
        JsonNode message = nextMessage();
        assertThat(message.path("text").asString()).isEqualTo("Refund 420 TL?");
        assertThat(button(message, 0).path("text").path("text").asString()).isEqualTo("Approve");
        assertThat(button(message, 1).path("text").path("text").asString()).isEqualTo("Reject");
        String approve = value(message, 0);
        String reject = value(message, 1);
        assertThat(executions.find(waiting.id()).orElseThrow().steps().getLast().status()).isEqualTo("WAITING");
        assertThat(executions.statsSince(LocalDateTime.now().minusDays(1))).isEmpty();
        mvc.perform(get("/executions/" + waiting.id()).with(admin())).andExpect(status().isOk())
                .andExpect(content().string(containsString("Paused at node approval")));
        mvc.perform(post("/api/executions/" + waiting.id() + "/resume").with(bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(Map.of("waitId", waiting.waiting().id(), "branch", "approved"))))
                .andExpect(status().isConflict());

        long now = Instant.now().getEpochSecond();
        click("approved", approve, MEMBER, "wrong-secret", now).andExpect(status().isUnauthorized());
        click("approved", approve, MEMBER, SECRET, now - 600).andExpect(status().isUnauthorized());
        click("approved", reject, MEMBER, SECRET, now).andExpect(status().isUnauthorized());
        click("approved", approve, "UOUTSIDER", SECRET, now).andExpect(status().isForbidden());
        assertThat(executions.find(waiting.id()).orElseThrow().status()).isEqualTo("WAITING");

        workflows.save(new Workflow(WORKFLOW_ID, "Edited", List.of(new NodeDef("start", "trigger", Map.of())), List.of()));
        click("approved", approve, MEMBER).andExpect(status().isOk());
        click("rejected", reject, MEMBER).andExpect(status().isOk());
        Execution result = completed(waiting.id());
        assertThat(result.steps()).extracting(StepLog::nodeId).containsExactly("start", "approval", "sibling", "approved");
        StepLog approval = result.steps().get(1);
        assertThat(approval.branch()).isEqualTo("approved");
        assertThat(approval.output()).containsEntry("decision", "approved").containsEntry("decidedBy", MEMBER);
        assertThat(Instant.parse((String) approval.output().get("decidedAt"))).isBetween(Instant.ofEpochSecond(now), Instant.now());
        assertThat(result.steps().getLast().output()).containsEntry("fullInput", true);
        assertThat(executions.recentForWorkflow(WORKFLOW_ID, 10)).hasSize(1);
    }

    @Test
    void rejectionUsesTheNodeApproverOverride() throws Exception {
        saveBranches(Map.of("approvers", List.of("WOVERRIDE")));
        Execution waiting = run(Map.of("amount", 100));
        String reject = value(nextMessage(), 1);
        click("rejected", reject, MEMBER).andExpect(status().isForbidden());
        click("rejected", reject, "WOVERRIDE").andExpect(status().isOk());
        Execution result = completed(waiting.id());
        assertThat(result.steps()).extracting(StepLog::nodeId).containsExactly("start", "approval", "sibling", "rejected");
        assertThat(result.steps().get(1).output()).containsEntry("decision", "rejected").containsEntry("decidedBy", "WOVERRIDE");
    }

    @Test
    void timeoutIgnoresLateClicksAndContinuesTheWebhookExecution() throws Exception {
        saveBranches(Map.of());
        String response = mvc.perform(post("/webhook/" + WORKFLOW_ID).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":42}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("WAITING"))
                .andReturn().getResponse().getContentAsString();
        String id = mapper.readTree(response).path("executionId").asString();
        String approve = value(nextMessage(), 0);
        await().atMost(Duration.ofSeconds(5)).until(() -> jdbc.queryForObject(
                "select count(*) from executions where id = ? and approval_ready_at = approval_expires_at", Integer.class, id) == 1);
        jdbc.update("update executions set started_at = ? where id = ?", LocalDateTime.now().minusDays(30), id);
        executions.cleanup();
        assertThat(executions.find(id).orElseThrow().status()).isEqualTo("WAITING");
        Timestamp expired = Timestamp.from(Instant.now().minusSeconds(2));
        jdbc.update("update executions set approval_expires_at = ?, approval_ready_at = ? where id = ?", expired, expired, id);
        click("approved", approve, MEMBER).andExpect(status().isOk());
        Execution result = completed(id);
        assertThat(result.steps()).extracting(StepLog::nodeId).containsExactly("start", "approval", "sibling", "timeout");
        assertThat(result.steps().get(1).output()).containsEntry("decision", "timeout").containsEntry("decidedBy", null);
    }

    @Test
    void theCallbackBypassesTheInterceptorThatParsesFormParameters() throws Exception {
        var request = new MockHttpServletRequest("POST", "/api/approvals/slack");
        request.setContentType(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
        var handler = routes.getHandler(request);
        assertThat(handler).isNotNull();
        assertThat(handler.getInterceptorList()).noneMatch(LocaleChangeInterceptor.class::isInstance);
    }

    @Test
    void aSecondApprovalInALoopKeepsIterationStateAndIgnoresTheFirstButtons() throws Exception {
        workflows.save(new Workflow(WORKFLOW_ID, "Loop approvals", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("loop", "loop", Map.of("items", "{{ trigger.items }}")),
                new NodeDef("approval", "approval", Map.of("credential", WORKFLOW_ID, "text", "Review {{ loop.item }}")),
                set("approved", Map.of("index", "{{ loop.index }}")), set("rejected", Map.of("index", "{{ loop.index }}")),
                set("done", Map.of())), List.of(new Connection("start", "loop", "main"),
                new Connection("loop", "approval", "item"), new Connection("loop", "done", "done"),
                new Connection("approval", "approved", "approved"), new Connection("approval", "rejected", "rejected"))));
        Execution waiting = run(Map.of("items", List.of("one", "two")));
        JsonNode first = nextMessage();
        assertThat(first.path("text").asString()).isEqualTo("Review one");
        click("approved", value(first, 0), MEMBER).andExpect(status().isOk());
        JsonNode second = nextMessage();
        assertThat(second.path("text").asString()).isEqualTo("Review two");
        click("approved", value(first, 0), MEMBER).andExpect(status().isOk());
        click("rejected", value(second, 1), MEMBER).andExpect(status().isOk());

        Execution result = completed(waiting.id());
        assertThat(result.steps()).extracting(StepLog::nodeId)
                .containsExactly("start", "loop", "approval", "approved", "approval", "rejected", "loop", "done");
        assertThat(result.steps().getLast().output()).containsEntry("count", 2);
        assertThat(result.steps().get(3).output()).containsEntry("index", 0).containsEntry("decision", "approved");
        assertThat(result.steps().get(5).output()).containsEntry("index", 1).containsEntry("decision", "rejected");
    }

    @Test
    void aTimedWaitBetweenApprovalsResumesTheSameExecution() throws Exception {
        workflows.save(new Workflow(WORKFLOW_ID, "Approval stages", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("first", "approval", Map.of("credential", WORKFLOW_ID, "text", "First review")),
                new NodeDef("delay", "waitUntil", Map.of("plus", "PT0.5S")),
                new NodeDef("second", "approval", Map.of("credential", WORKFLOW_ID, "text", "Second review"))), List.of(
                new Connection("start", "first", "main"),
                new Connection("first", "delay", "approved"),
                new Connection("delay", "second", "main"))));

        Execution waiting = run(Map.of());
        click("approved", value(nextMessage(), 0), MEMBER).andExpect(status().isOk());
        JsonNode second = nextMessage();
        assertThat(second.path("text").asString()).isEqualTo("Second review");
        click("rejected", value(second, 1), MEMBER).andExpect(status().isOk());

        Execution result = completed(waiting.id());
        assertThat(result.steps()).extracting(StepLog::nodeId).containsExactly("start", "first", "delay", "second");
        assertThat(result.steps().get(2).output()).containsEntry("decision", "approved");
        assertThat(result.steps().getLast().output()).containsEntry("decision", "rejected");
        assertThat(executions.recentForWorkflow(WORKFLOW_ID, 10)).hasSize(1);
    }

    @Test
    void aFailedSlackPostUsesTheApprovalNodesErrorBranch() throws Exception {
        saveCredential("/failure", SECRET, MEMBER);
        workflows.save(new Workflow(WORKFLOW_ID, "Delivery failure", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("approval", "approval", Map.of("credential", WORKFLOW_ID, "text", "Review"),
                        null, null, null, NodeDef.ON_ERROR_BRANCH),
                set("failed", Map.of("reason", "{{ input.error }}"))), List.of(
                new Connection("start", "approval", "main"), new Connection("approval", "failed", "error"))));
        Execution result = completed(run(Map.of()).id());
        assertThat(result.steps()).extracting(StepLog::nodeId).containsExactly("start", "approval", "failed");
        assertThat(result.steps().get(1).branch()).isEqualTo("error");
        assertThat(result.steps().get(1).error()).contains("HTTP 500");
    }

    @Test
    void anApprovalWithoutConfiguredPeopleFailsBeforePosting() throws Exception {
        saveCredential("/post", SECRET, "");
        saveBranches(Map.of());
        mvc.perform(post("/api/workflows/" + WORKFLOW_ID + "/run").with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":42}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ERROR"))
                .andExpect(jsonPath("$.steps[1].error").value("Configure at least one valid Slack member ID as an approver."));
        assertThat(MESSAGES).isEmpty();
    }

    private void saveCredential(String path, String secret, String approvers) {
        String existing = credentials.summary(WORKFLOW_ID).isPresent() ? WORKFLOW_ID : null;
        credentials.save(existing, WORKFLOW_ID, "slack", Map.of("webhookUrl", "https://approval-slack.test" + path,
                "signingSecret", secret, "approvers", approvers));
    }

    private void saveBranches(Map<String, Object> overrides) {
        var params = new LinkedHashMap<String, Object>(Map.of("credential", WORKFLOW_ID,
                "text", "Refund {{ input.amount }} TL?", "timeoutHours", 24));
        params.putAll(overrides);
        workflows.save(new Workflow(WORKFLOW_ID, "Refund", true, List.of(
                new NodeDef("start", "trigger", Map.of("path", WORKFLOW_ID)), new NodeDef("approval", "approval", params),
                set("sibling", Map.of()), set("approved", Map.of("fullInput", "{{ input.largeValue == trigger.largeValue && input.largeValue == nodes.start.largeValue }}")),
                set("rejected", Map.of()), set("timeout", Map.of())), List.of(
                new Connection("start", "approval", "main"), new Connection("start", "sibling", "main"),
                new Connection("approval", "approved", "approved"), new Connection("approval", "rejected", "rejected"),
                new Connection("approval", "timeout", "timeout"))));
    }

    private static NodeDef set(String id, Map<String, Object> values) {
        return new NodeDef(id, "set", Map.of("values", values));
    }

    private Execution run(Map<String, Object> input) throws Exception {
        byte[] response = mvc.perform(post("/api/workflows/" + WORKFLOW_ID + "/run").with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsBytes(input)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("WAITING"))
                .andReturn().getResponse().getContentAsByteArray();
        return mapper.readValue(response, Execution.class);
    }

    private Execution completed(String id) {
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(executions.find(id).orElseThrow().status()).isEqualTo("SUCCESS"));
        return executions.find(id).orElseThrow();
    }

    private JsonNode nextMessage() throws InterruptedException {
        byte[] body = MESSAGES.poll(10, TimeUnit.SECONDS);
        assertThat(body).as("Slack webhook message").isNotNull();
        return mapper.readTree(body);
    }

    private static JsonNode button(JsonNode message, int index) {
        return message.path("blocks").path(1).path("elements").path(index);
    }

    private static String value(JsonNode message, int index) {
        return button(message, index).path("value").asString();
    }

    private ResultActions click(String branch, String token, String user) throws Exception {
        return click(branch, token, user, SECRET, Instant.now().getEpochSecond());
    }

    private ResultActions click(String branch, String token, String user, String secret, long timestamp) throws Exception {
        String payload = mapper.writeValueAsString(Map.of("type", "block_actions", "user", Map.of("id", user),
                "actions", List.of(Map.of("type", "button", "action_id", "miniflow_" + branch, "value", token))));
        String body = "payload=" + URLEncoder.encode(payload, StandardCharsets.UTF_8);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = "v0=" + HexFormat.of().formatHex(mac.doFinal(("v0:" + timestamp + ":" + body).getBytes(StandardCharsets.UTF_8)));
        return mvc.perform(post("/api/approvals/slack").contentType(MediaType.APPLICATION_FORM_URLENCODED).content(body)
                .header("X-Slack-Request-Timestamp", Long.toString(timestamp)).header("X-Slack-Signature", signature));
    }
}
