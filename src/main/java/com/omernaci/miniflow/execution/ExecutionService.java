package com.omernaci.miniflow.execution;

import com.omernaci.miniflow.config.MiniFlowProperties;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);

    private final WorkflowEngine engine;
    private final ExecutionStore store;
    private final WorkflowService workflows;
    private final MiniFlowProperties props;
    private final ExecutionMetrics metrics;

    public ExecutionService(WorkflowEngine engine, ExecutionStore store, WorkflowService workflows,
                            MiniFlowProperties props, ExecutionMetrics metrics) {
        this.engine = engine;
        this.store = store;
        this.workflows = workflows;
        this.props = props;
        this.metrics = metrics;
    }

    public Execution run(Workflow wf, Map<String, Object> data, String mode) {
        return run(wf, data, mode, true);
    }

    private Execution run(Workflow wf, Map<String, Object> data, String mode, boolean dispatchErrors) {
        Map<String, Object> trigger = data == null ? Map.of() : data;
        LocalDateTime startedAt = LocalDateTime.now();
        long t0 = System.nanoTime();

        List<StepLog> steps;
        try {
            ExecutionContext ctx = engine.run(wf, trigger, mode);
            steps = List.copyOf(ctx.steps());
        } catch (Exception e) {
            steps = List.of(new StepLog("-", "engine", "ERROR", null, null, e.getMessage(), 0));
        }

        long elapsed = System.nanoTime() - t0;
        StepLog failure = steps.stream().filter(StepLog::failed).findFirst().orElse(null);
        String status = failure != null ? "ERROR" : "SUCCESS";
        metrics.record(wf.id(), status, mode, elapsed);
        Execution execution = new Execution(UUID.randomUUID().toString(), wf.id(), wf.name(), mode,
                status, startedAt, elapsed / 1_000_000, trigger, steps);
        store.add(execution);
        if (dispatchErrors && failure != null) {
            runErrorWorkflow(wf, execution, failure);
        }
        return execution;
    }

    private void runErrorWorkflow(Workflow workflow, Execution source, StepLog failure) {
        String configured = StringUtils.hasText(workflow.errorWorkflow())
                ? workflow.errorWorkflow() : props.errorWorkflow();
        if (!StringUtils.hasText(configured)) {
            return;
        }
        String handlerId = configured.trim();
        if (handlerId.equals(workflow.id())) {
            log.warn("Workflow '{}' is configured as its own error workflow", handlerId);
            return;
        }

        try {
            Workflow handler = workflows.find(handlerId).orElse(null);
            if (handler == null) {
                log.warn("Error workflow '{}' for execution '{}' was not found", handlerId, source.id());
                return;
            }
            Map<String, Object> trigger = new LinkedHashMap<>();
            trigger.put("workflowId", source.workflowId());
            trigger.put("workflowName", source.workflowName());
            trigger.put("executionId", source.id());
            trigger.put("nodeId", failure.nodeId());
            trigger.put("error", failure.error());
            run(handler, trigger, "error", false);
        } catch (Exception e) {
            log.warn("Could not run error workflow '{}' for execution '{}'", handlerId, source.id(), e);
        }
    }
}
