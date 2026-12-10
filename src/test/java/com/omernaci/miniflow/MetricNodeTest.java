package com.omernaci.miniflow;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.node.core.MetricNode;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;

import static com.omernaci.miniflow.TestAuthentication.admin;
import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class MetricNodeTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    WorkflowEngine engine;

    private ExecutionContext run(Map<String, Object> params, Map<String, Object> input) {
        Workflow wf = new Workflow("metric-test", "metric", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("m", "metric", params)
        ), List.of(new Connection("start", "m", null)));
        return engine.run(wf, input);
    }

    private static StepLog step(ExecutionContext ctx) {
        return ctx.steps().stream().filter(s -> s.nodeId().equals("m")).findFirst().orElseThrow();
    }

    private String scrape() throws Exception {
        return mvc.perform(get("/actuator/prometheus").with(bearer())).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void counterWithLabelFromInputIsScraped() throws Exception {
        Map<String, Object> params = Map.of("metric", "counter", "name", "orders_total",
                "labels", Map.of("status", "{{ input.status }}"), "value", 1);
        run(params, Map.of("status", "paid"));
        ExecutionContext ctx = run(params, Map.of("status", "paid", "id", 7));
        run(params, Map.of("status", "failed"));

        StepLog s = step(ctx);
        assertThat(s.failed()).isFalse();
        assertThat(s.output()).containsEntry("id", 7);
        assertThat(s.output().get("metric")).isEqualTo(Map.of("type", "counter", "name", "miniflow_orders_total",
                "labels", Map.of("status", "paid"), "value", 1.0));

        String body = scrape();
        assertThat(body).contains("miniflow_orders_total{status=\"paid\"} 2.0");
        assertThat(body).contains("miniflow_orders_total{status=\"failed\"} 1.0");
    }

    @Test
    void counterDefaultsToOneAndKeepsExistingPrefix() throws Exception {
        run(Map.of("metric", "counter", "name", "miniflow_signups_total"), Map.of());
        assertThat(scrape()).contains("miniflow_signups_total 1.0").doesNotContain("miniflow_miniflow_");
    }

    @Test
    void gaugeKeepsTheLastValue() throws Exception {
        Map<String, Object> params = Map.of("metric", "gauge", "name", "queue_depth",
                "labels", Map.of("queue", "orders"), "value", "{{ input.depth }}");
        run(params, Map.of("depth", 12));
        run(params, Map.of("depth", 5));
        assertThat(scrape()).contains("miniflow_queue_depth{queue=\"orders\"} 5.0");
    }

    @Test
    void histogramRecordsCountSumAndBuckets() throws Exception {
        Map<String, Object> params = Map.of("metric", "histogram", "name", "order_amount",
                "value", "{{ input.amount }}", "buckets", List.of(50, 100));
        run(params, Map.of("amount", 40));
        run(params, Map.of("amount", 80));
        String body = scrape();
        assertThat(body).contains("miniflow_order_amount_count 2");
        assertThat(body).contains("miniflow_order_amount_sum 120.0");
        assertThat(body).contains("miniflow_order_amount_bucket{le=\"50.0\"} 1");
        assertThat(body).contains("miniflow_order_amount_bucket{le=\"100.0\"} 2");
    }

    @Test
    void rejectsInvalidNamesLabelsAndValues() {
        assertThat(step(run(Map.of("metric", "counter", "name", "orders-total"), Map.of())).error())
                .contains("Invalid metric name");
        assertThat(step(run(Map.of("metric", "counter", "name", "x_total", "labels", Map.of("bad-key", "v")),
                Map.of())).error()).contains("Invalid label name");
        assertThat(step(run(Map.of("metric", "counter", "name", "x_total", "labels", Map.of("__name__", "v")),
                Map.of())).error()).contains("Invalid label name");
        assertThat(step(run(Map.of("metric", "histogram", "name", "y", "labels", Map.of("le", "1")),
                Map.of())).error()).contains("Invalid label name");
        assertThat(step(run(Map.of("metric", "counter", "name", "x_total", "labels", Map.of("v", "x".repeat(201))),
                Map.of())).error()).contains("longer than 200");
        assertThat(step(run(Map.of("metric", "counter", "name", "x_total", "value", -1), Map.of())).error())
                .contains("Invalid counter value");
        assertThat(step(run(Map.of("metric", "gauge", "name", "g"), Map.of())).error()).contains("\"value\"");
        assertThat(step(run(Map.of("metric", "timer", "name", "t"), Map.of())).error()).contains("must be one of");
    }

    @Test
    void sameNameNeedsSameTypeAndLabelNames() {
        assertThat(step(run(Map.of("metric", "counter", "name", "conflict_total",
                "labels", Map.of("status", "ok")), Map.of())).failed()).isFalse();
        assertThat(step(run(Map.of("metric", "counter", "name", "conflict_total",
                "labels", Map.of("region", "eu")), Map.of())).error()).contains("already used as a counter");
        assertThat(step(run(Map.of("metric", "gauge", "name", "conflict_total", "value", 1,
                "labels", Map.of("status", "ok")), Map.of())).error()).contains("already used as a counter");
    }

    @Test
    void onlyThePrometheusEndpointIsExposed() throws Exception {
        mvc.perform(get("/actuator/health").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/env").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/actuator/metrics").with(admin())).andExpect(status().isNotFound());
        mvc.perform(get("/actuator").with(admin())).andExpect(status().isNotFound());
    }

    @Test
    void stopsCreatingSeriesAtTheLimit() {
        MetricNode node = new MetricNode(new SimpleMeterRegistry(), 2);
        for (String status : List.of("a", "b", "a", "b")) {
            node.execute(Map.of("metric", "counter", "name", "capped_total", "labels", Map.of("s", status)),
                    Map.of(), null);
        }
        assertThatThrownBy(() -> node.execute(Map.of("metric", "counter", "name", "capped_total",
                "labels", Map.of("s", "c")), Map.of(), null))
                .isInstanceOf(MiniFlowException.class)
                .hasMessageContaining("2");
    }
}
