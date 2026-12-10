package com.omernaci.miniflow;

import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static com.omernaci.miniflow.TestAuthentication.bearer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@AutoConfigureMetrics
class MonitoringTest {

    @Autowired MockMvc mvc;
    @Autowired ExecutionService executions;

    @Test
    void scrapeContainsTheMetricsUsedByTheProvisionedDashboard() throws Exception {
        String example = Files.readString(Path.of("examples/workflows/monitoring-orders.json"));
        mvc.perform(post("/api/workflows/import").with(bearer()).contentType(MediaType.APPLICATION_JSON).content(example))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.imported").value(1));
        mvc.perform(post("/api/workflows/monitoring-orders/run").with(bearer()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"pending\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"));

        Workflow failing = new Workflow("monitoring-failure", "Missing trigger",
                List.of(new NodeDef("log", "log", Map.of())), List.of());
        assertThat(executions.run(failing, Map.of(), "manual").status()).isEqualTo("ERROR");

        String scrape = mvc.perform(get("/actuator/prometheus").with(bearer()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(scrape).contains(
                "miniflow_executions_total{mode=\"manual\",status=\"success\",workflow=\"monitoring-orders\"} 1.0",
                "miniflow_executions_total{mode=\"manual\",status=\"error\",workflow=\"monitoring-failure\"} 1.0",
                "miniflow_execution_duration_seconds_bucket{mode=\"manual\",status=\"success\",workflow=\"monitoring-orders\",le=\"+Inf\"} 1",
                "miniflow_orders_total{status=\"pending\"} 1.0");
    }
}
