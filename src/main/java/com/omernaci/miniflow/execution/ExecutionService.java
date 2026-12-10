package com.omernaci.miniflow.execution;

import com.omernaci.miniflow.common.i18n.Messages;
import com.omernaci.miniflow.config.MiniFlowProperties;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.execution.ExecutionStore.Checkpoint;
import com.omernaci.miniflow.execution.ExecutionStore.Decision;
import com.omernaci.miniflow.node.notify.ApprovalRequest;
import com.omernaci.miniflow.node.notify.SlackApproval;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.WorkflowService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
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
import java.util.concurrent.TimeUnit;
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
    private final TransactionTemplate transaction;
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
        this.transaction = new TransactionTemplate(transactions);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.outsideTransaction = new TransactionTemplate(transactions);
        this.outsideTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    public Execution run(Workflow wf, Map<String, Object> data, String mode) {
        return run(wf, data, mode, true);
    }

    private Execution run(Workflow wf, Map<String, Object> data, String mode, boolean dispatchErrors) {
        Map<String, Object> trigger = data == null ? Map.of() : data;
        String id = UUID.randomUUID().toString();
        Run run = new Run(id, wf, mode, LocalDateTime.now(), 0, trigger, List.of(), dispatchErrors);
        return finish(persist(run, () -> engine.run(wf, trigger, mode, id)));
    }

    public Execution resume(String id, String waitId, String branch, Map<String, Object> data) {
        return resume(id, waitId, StringUtils.hasText(branch) ? branch : "main", data == null ? Map.of() : data, false);
    }

    private Execution resume(String id, String waitId, String branch, Map<String, Object> data, boolean timer) {
        Recorded recorded = transaction.execute(status -> {
            ExecutionEntity entity = store.lock(id)
                    .orElseThrow(() -> new ResumeRejected(ResumeRejection.NOT_FOUND, "error.notFound.execution", id));
            if (!Execution.WAITING.equals(entity.getStatus()) || !entity.getWaitId().equals(waitId)
                    || entity.getApprovalReadyAt() != null) {
                throw new ResumeRejected(ResumeRejection.CONFLICT, "error.execution.waitChanged", id);
            }
            Checkpoint saved = store.readCheckpoint(entity);
            var continuation = saved.continuation();
            var waiting = continuation.waiting();
            // Once the deadline passes, the timer owns this wait even before the next poll.
            boolean due = waiting.resumeAt() != null && !waiting.resumeAt().isAfter(Instant.now());
            if (timer != due) {
                throw new ResumeRejected(ResumeRejection.CONFLICT, "error.execution.waitChanged", id);
            }
            String output = timer ? waiting.timerBranch() : branch;
            if (!engine.hasOutput(saved.workflow(), continuation.paused().nodeId(), output)) {
                throw new ResumeRejected(ResumeRejection.INVALID_BRANCH, "error.execution.resumeBranch", output);
            }
            return continueWait(entity, saved, output, data, null);
        });
        return finish(recorded);
    }

    public Optional<ApprovalRequest> pendingApproval(String id, String waitId) {
        return store.pendingApproval(id, waitId);
    }

    public void recordApproval(String id, String waitId, String branch, String userId, Instant at) {
        store.recordApproval(id, waitId, new Decision(branch, userId, at));
    }

    void processApproval(String id) {
        Recorded recorded = transaction.execute(status -> store.lock(id)
                .filter(entity -> entity.getApprovalReadyAt() != null)
                .map(entity -> advanceApproval(entity, Instant.now()))
                .orElse(null));
        if (recorded != null) {
            finish(recorded);
        }
    }

    private Recorded advanceApproval(ExecutionEntity entity, Instant now) {
        if (entity.getApprovalReadyAt().isAfter(now)) {
            return null;
        }
        Checkpoint saved = store.readCheckpoint(entity);
        var waiting = saved.continuation().waiting();
        Decision decision;
        if (entity.getApprovalDecisionJson() != null) {
            decision = store.decision(entity);
        } else if (!entity.getResumeAt().isAfter(now)) {
            decision = new Decision(waiting.timerBranch(), null, now);
        } else {
            try {
                outsideTransaction.executeWithoutResult(status ->
                        slack.send(entity.getId(), entity.getWaitId(), waiting.approval()));
            } catch (Exception e) {
                String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                return continueWait(entity, saved, null, Map.of(), message);
            }
            entity.markApprovalSent();
            return null;
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("decision", decision.branch());
        data.put("decidedBy", decision.userId());
        data.put("decidedAt", decision.at().toString());
        return continueWait(entity, saved, decision.branch(), data, null);
    }

    private Recorded continueWait(ExecutionEntity entity, Checkpoint saved, String branch,
                                  Map<String, Object> data, String deliveryError) {
        Run run = new Run(entity.getId(), saved.workflow(), entity.getRunMode(), entity.getStartedAt(),
                entity.getDurationMs(), saved.trigger(), saved.steps(), saved.dispatchErrors());
        return persist(run, () -> engine.resume(run.workflow(), run.id(), run.mode(), run.trigger(), run.steps(),
                saved.continuation(), branch, data, deliveryError));
    }

    @Scheduled(fixedDelay = 1000)
    public void resumeDue() {
        for (var wait : store.dueWaits(Instant.now())) {
            try {
                resume(wait.getId(), wait.getWaitId(), null, Map.of(), true);
            } catch (ResumeRejected ignored) {
                // Another worker may already have resumed this wait.
            } catch (Exception e) {
                log.error("Could not resume execution '{}'", wait.getId(), e);
            }
        }
    }

    private Recorded persist(Run run, Supplier<ExecutionContext> execute) {
        long t0 = System.nanoTime();
        List<StepLog> steps = new ArrayList<>(run.steps());
        Execution.Waiting waiting = null;
        String checkpoint = null;
        Instant approvalReadyAt = null;
        try {
            ExecutionContext ctx = execute.get();
            steps = ctx.steps();
            var continuation = ctx.continuation();
            if (continuation != null) {
                checkpoint = store.writeCheckpoint(new Checkpoint(run.workflow(), ctx.trigger(),
                        steps, continuation, run.dispatchErrors()));
                var wait = continuation.waiting();
                waiting = new Execution.Waiting(wait.id(), continuation.paused().nodeId(), wait.resumeAt());
                if (wait.approval() != null) {
                    approvalReadyAt = Instant.now();
                }
            }
        } catch (Exception e) {
            if (!steps.isEmpty() && Execution.WAITING.equals(steps.getLast().status())) {
                steps.removeLast();
            }
            steps.add(new StepLog("-", "engine", "ERROR", null, null, e.getMessage(), 0));
        }

        long elapsed = TimeUnit.MILLISECONDS.toNanos(run.durationMs()) + System.nanoTime() - t0;
        StepLog failure = steps.stream().filter(StepLog::failed).findFirst().orElse(null);
        String status = waiting != null ? Execution.WAITING : failure != null ? "ERROR" : "SUCCESS";
        Execution execution = new Execution(run.id(), run.workflow().id(), run.workflow().name(), run.mode(),
                status, run.startedAt(), TimeUnit.NANOSECONDS.toMillis(elapsed), run.trigger(), List.copyOf(steps), waiting);
        store.add(execution, checkpoint, approvalReadyAt);
        return new Recorded(run, execution, failure, elapsed);
    }

    private Execution finish(Recorded recorded) {
        Execution execution = recorded.execution();
        if (execution.waiting() == null) {
            metrics.record(execution.workflowId(), execution.status(), execution.mode(), recorded.elapsed());
            if (recorded.run().dispatchErrors() && recorded.failure() != null) {
                runErrorWorkflow(recorded.run().workflow(), execution, recorded.failure());
            }
        }
        return execution;
    }

    private record Run(String id, Workflow workflow, String mode, LocalDateTime startedAt, long durationMs,
                       Map<String, Object> trigger, List<StepLog> steps, boolean dispatchErrors) {
    }

    private record Recorded(Run run, Execution execution, StepLog failure, long elapsed) {
    }

    public enum ResumeRejection {
        NOT_FOUND, CONFLICT, INVALID_BRANCH
    }

    public static class ResumeRejected extends RuntimeException {
        private final ResumeRejection reason;

        ResumeRejected(ResumeRejection reason, String message, Object... args) {
            super(Messages.get(message, args));
            this.reason = reason;
        }

        public ResumeRejection reason() {
            return reason;
        }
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
