package com.omernaci.miniflow.execution;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record Execution(String id, String workflowId, String workflowName, String mode, String status,
                        LocalDateTime startedAt, long durationMs,
                        Map<String, Object> trigger, List<StepLog> steps,
                        @JsonInclude(JsonInclude.Include.NON_NULL) Waiting waiting) {

    public static final String WAITING = "WAITING";

    public record Waiting(String id, String nodeId, Instant resumeAt) {
    }
}
