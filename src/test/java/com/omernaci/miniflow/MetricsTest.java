package com.omernaci.miniflow;

import com.omernaci.miniflow.credential.CredentialService;
import com.omernaci.miniflow.execution.ExecutionMetrics;
import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.queue.QueueListenerManager;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.omernaci.miniflow.workflow.WorkflowService;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.allOf;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class MetricsTest {

    @Autowired ExecutionService executions;
    @Autowired WorkflowService workflows;
    @Autowired CredentialService credentials;
    @Autowired QueueListenerManager listeners;
    @Autowired MeterRegistry registry;
    @Autowired MockMvc mvc;

    private static Workflow flow(String id, String nodeType) {
        return new Workflow(id, id, List.of(
                new NodeDef("s", "trigger", Map.of()),
                new NodeDef("n", nodeType, Map.of("message", "hi"))
        ), List.of(new Connection("s", "n", null)));
    }

    private double count(String workflow, String status, String mode) {
        var counter = registry.find(ExecutionMetrics.EXECUTIONS)
                .tags("workflow", workflow, "status", status, "mode", mode).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void countsExecutionsAndRecordsDurationPerWorkflowStatusAndMode() {
        executions.run(flow("metrics-ok", "log"), Map.of(), "manual");
        executions.run(flow("metrics-ok", "log"), Map.of(), "manual");
        executions.run(flow("metrics-ok", "log"), Map.of(), "webhook");
        executions.run(flow("metrics-fail", "no-such-node"), Map.of(), "cron");

        assertThat(count("metrics-ok", "success", "manual")).isEqualTo(2);
        assertThat(count("metrics-ok", "success", "webhook")).isEqualTo(1);
        assertThat(count("metrics-fail", "error", "cron")).isEqualTo(1);
        assertThat(count("metrics-fail", "success", "cron")).isZero();

        Timer timer = registry.find(ExecutionMetrics.DURATION)
                .tags("workflow", "metrics-ok", "status", "success", "mode", "manual").timer();
        assertThat(timer).isNotNull();
        assertThat(timer.count()).isEqualTo(2);
    }

    @Test
    void prometheusEndpointExposesExecutionMetrics() throws Exception {
        executions.run(flow("metrics-prom", "log"), Map.of(), "manual");

        mvc.perform(get("/actuator/prometheus").with(bearer()))
                .andExpect(status().isOk())
                .andExpect(content().string(allOf(
                        containsString("miniflow_executions_total{"),
                        containsString("workflow=\"metrics-prom\""),
                        containsString("status=\"success\""),
                        containsString("mode=\"manual\""),
                        containsString("miniflow_execution_duration_seconds_bucket{"),
                        containsString("miniflow_execution_duration_seconds_count{"),
                        containsString("miniflow_execution_duration_seconds_sum{"))));
    }

    @Test
    void queueListenerStatusGaugeReflectsListenerState() throws Exception {
        String cred = "rabbitmq-" + UUID.randomUUID().toString().substring(0, 8);
        credentials.save(null, cred, "rabbitmq", Map.of("host", "127.0.0.1", "port", "1", "username", "guest",
                "password", "guest", "virtualHost", "/", "ssl", "false"));
        Map<String, Object> listen = Map.of("type", "rabbitmq", "credential", cred, "queue", "orders");
        workflows.save(new Workflow("metrics-listener", "Listener", true, List.of(
                new NodeDef("s", "trigger", Map.of("listen", listen)),
                new NodeDef("l", "log", Map.of("message", "{{ trigger.body }}"))
        ), List.of(new Connection("s", "l", null))));

        Gauge gauge = registry.find(QueueListenerManager.STATUS_GAUGE)
                .tags("workflow", "metrics-listener", "type", "rabbitmq").gauge();
        assertThat(gauge).isNotNull();
        assertThat(gauge.value()).isZero();
        assertThat(listeners.status("metrics-listener")).isZero();

        mvc.perform(get("/actuator/prometheus").with(bearer()))
                .andExpect(content().string(containsString("miniflow_queue_listener_status{")));

        workflows.setActive("metrics-listener", false);
        assertThat(registry.find(QueueListenerManager.STATUS_GAUGE)
                .tags("workflow", "metrics-listener").gauge()).isNull();
        workflows.delete("metrics-listener");
    }
}
