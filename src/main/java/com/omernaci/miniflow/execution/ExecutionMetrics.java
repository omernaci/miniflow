package com.omernaci.miniflow.execution;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;

/**
 * MiniFlow's own execution metrics. With the Prometheus registry they are exported as
 * {@code miniflow_executions_total{workflow,status,mode}} and the
 * {@code miniflow_execution_duration_seconds} histogram.
 */
@Component
public class ExecutionMetrics {

    public static final String EXECUTIONS = "miniflow.executions";
    public static final String DURATION = "miniflow.execution.duration";

    private static final Duration[] BUCKETS = {
            Duration.ofMillis(10), Duration.ofMillis(50), Duration.ofMillis(100), Duration.ofMillis(250),
            Duration.ofMillis(500), Duration.ofSeconds(1), Duration.ofMillis(2500), Duration.ofSeconds(5),
            Duration.ofSeconds(10), Duration.ofSeconds(30), Duration.ofMinutes(1), Duration.ofMinutes(5)
    };

    private final MeterRegistry registry;

    public ExecutionMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void record(String workflowId, String status, String mode, long durationNanos) {
        String workflow = tag(workflowId);
        String st = tag(status).toLowerCase(Locale.ROOT);
        String md = tag(mode);
        Counter.builder(EXECUTIONS)
                .description("Workflow executions")
                .tag("workflow", workflow).tag("status", st).tag("mode", md)
                .register(registry)
                .increment();
        Timer.builder(DURATION)
                .description("Workflow execution duration")
                .tag("workflow", workflow).tag("status", st).tag("mode", md)
                .serviceLevelObjectives(BUCKETS)
                .register(registry)
                .record(Duration.ofNanos(Math.max(durationNanos, 0)));
    }

    private static String tag(String value) {
        return value == null || value.isBlank() ? "unknown" : value;
    }
}
