package com.omernaci.miniflow.execution;

import com.omernaci.miniflow.config.MiniFlowProperties;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.execution.ExecutionStore.Continuation;
import com.omernaci.miniflow.execution.ExecutionStore.Decision;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.notify.ApprovalRequest;
import com.omernaci.miniflow.node.notify.SlackApproval;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

@Service
public class ExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ExecutionService.class);

    private final WorkflowEngine engine;
    private final ExecutionStore store;
    private final WorkflowService workflows;
    private final MiniFlowProperties props;
    private final ExecutionMetrics metrics;
    private final SlackApproval slack;
    private final TransactionTemplate approvalTransaction;
    private final TransactionTemplate outsideTransaction;

    public ExecutionService(WorkflowEngine engine, ExecutionStore store, WorkflowService workflows,
                            MiniFlowProperties props, ExecutionMetrics metrics, SlackApproval slack,
                            PlatformTransactionManager transactions) {
        this.engine = engine;
        this.store = store;
        this.workflows = workflows;
        this.props = props;
        this.metrics = metrics;
        this.slack = slack;
        this.approvalTransaction = new TransactionTemplate(transactions);
        this.outsideTransaction = new TransactionTemplate(transactions);
        outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    public Execution run(Workflow wf, Map<String, Object> data, String mode) {
        return run(wf, data, mode, true);
    }

    private Execution run(Workflow wf, Map<String, Object> data, String mode, boolean dispatchErrors) {
        Map<String, Object> trigger = data == null ? Map.of() : data;
        Execution initial = new Execution(UUID.randomUUID().toString(), wf.id(), wf.name(), mode,
                null, LocalDateTime.now(), 0, trigger, List.of());
        Execution result = runSegment(wf, initial, dispatchErrors, () -> engine.run(wf, trigger, mode));
        finish(wf, result, dispatchErrors);
        return result;
    }

    public Optional<ApprovalRequest> pendingApproval(String executionId, String approvalId) {
        return store.pendingApproval(executionId, approvalId);
    }

    public void recordApproval(String executionId, String approvalId, String branch, String userId, Instant at) {
        store.recordApproval(executionId, approvalId, new Decision(branch, userId, at));
    }

    void processApproval(String executionId) {
        Completion completion = approvalTransaction.execute(status -> {
            Instant now = Instant.now();
            return store.lockReadyApproval(executionId, now)
                    .filter(entity -> !entity.getApprovalReadyAt().isAfter(now))
                    .map(entity -> advanceApproval(entity, Instant.now())).orElse(null);
        });
        if (completion != null) {
            finish(completion.workflow(), completion.execution(), completion.dispatchErrors());
        }
    }

    private Completion advanceApproval(ExecutionEntity entity, Instant now) {
        Continuation state = store.continuation(entity);
        Decision decision = null;
        String deliveryError = null;
        if (entity.getApprovalDecisionJson() != null) {
            decision = store.decision(entity);
        } else if (!entity.getApprovalExpiresAt().isAfter(now)) {
            decision = new Decision(ApprovalRequest.TIMEOUT, null, now);
        } else {
            try {
                outsideTransaction.executeWithoutResult(status -> slack.send(entity.getId(), entity.getApprovalId(),
                        state.suspension().request()));
                entity.markApprovalSent();
                return null;
            } catch (Exception e) {
                deliveryError = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        }

        NodeResult outcome = decision == null ? null : approvalOutcome(state, decision);
        String error = deliveryError;
        Workflow workflow = state.workflow();
        Execution paused = new Execution(entity.getId(), entity.getWorkflowId(), entity.getWorkflowName(),
                entity.getRunMode(), entity.getStatus(), entity.getStartedAt(), entity.getDurationMs(),
                state.trigger(), state.steps());
        // Keep the lock on the execution while nodes use their usual transaction boundaries.
        Execution resumed = runSegment(workflow, paused, state.dispatchErrors(), () ->
                outsideTransaction.execute(status -> engine.resume(workflow, paused.mode(), state.trigger(),
                        state.steps(), state.suspension(), outcome, error)));
        return new Completion(workflow, resumed, state.dispatchErrors());
    }

    private static NodeResult approvalOutcome(Continuation state, Decision decision) {
        Map<String, Object> output = new LinkedHashMap<>(state.suspension().pending().input());
        output.put("decision", decision.branch());
        output.put("decidedBy", decision.userId());
        output.put("decidedAt", decision.at().toString());
        return NodeResult.branch(output, decision.branch());
    }

    private Execution runSegment(Workflow workflow, Execution initial, boolean dispatchErrors,
                                 Supplier<ExecutionContext> runEngine) {
        long t0 = System.nanoTime();
        List<StepLog> steps = initial.steps();
        try {
            ExecutionContext ctx = runEngine.get();
            steps = List.copyOf(ctx.steps());
            if (ctx.suspension() != null) {
                Execution waiting = result(initial, steps, "WAITING", t0);
                store.waitForApproval(waiting, new Continuation(workflow, initial.trigger(), steps,
                        ctx.suspension(), dispatchErrors));
                return waiting;
            }
        } catch (Exception e) {
            steps = new ArrayList<>(steps);
            steps.add(new StepLog("-", "engine", "ERROR", null, null, e.getMessage(), 0));
        }
        String status = steps.stream().anyMatch(StepLog::failed) ? "ERROR" : "SUCCESS";
        Execution execution = result(initial, steps, status, t0);
        store.add(execution);
        return execution;
    }

    private static Execution result(Execution initial, List<StepLog> steps, String status, long t0) {
        long elapsed = initial.durationMs() + (System.nanoTime() - t0) / 1_000_000;
        return new Execution(initial.id(), initial.workflowId(), initial.workflowName(), initial.mode(), status,
                initial.startedAt(), elapsed, initial.trigger(), steps);
    }

    private void finish(Workflow workflow, Execution execution, boolean dispatchErrors) {
        if ("WAITING".equals(execution.status())) {
            return;
        }
        metrics.record(workflow.id(), execution.status(), execution.mode(), execution.durationMs() * 1_000_000);
        if (dispatchErrors) {
            execution.steps().stream().filter(StepLog::failed).findFirst()
                    .ifPresent(failure -> runErrorWorkflow(workflow, execution, failure));
        }
    }

    private record Completion(Workflow workflow, Execution execution, boolean dispatchErrors) {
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
