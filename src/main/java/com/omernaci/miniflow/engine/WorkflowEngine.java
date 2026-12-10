package com.omernaci.miniflow.engine;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.common.i18n.Messages;
import com.omernaci.miniflow.engine.expression.ExpressionResolver;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.NodeTypeInfo;
import com.omernaci.miniflow.node.core.LoopNode;
import com.omernaci.miniflow.workflow.RetryPolicy;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class WorkflowEngine {

    private static final Logger log = LoggerFactory.getLogger(WorkflowEngine.class);
    private static final int MAX_STEPS = 1000;

    private final Map<String, NodeExecutor> executors;
    private final ExpressionResolver expressions;

    public WorkflowEngine(List<NodeExecutor> executorList, ExpressionResolver expressions) {
        this.executors = executorList.stream()
                .collect(Collectors.toMap(NodeExecutor::type, Function.identity()));
        this.expressions = expressions;
        log.info("Registered node types: {}", executors.keySet());
    }

    private static final List<String> PALETTE_ORDER = List.of("trigger", "set", "if", "switch", "loop", "aggregate", "dedupe", "wait", "approval", "respond", "http", "ai",
            "email", "slack", "github", "googleSheets", "database", "spreadsheet", "file", "rss",
            "redis", "rabbitmq", "kafka", "metric", "log");

    public List<NodeTypeInfo> nodeTypes() {
        return executors.values().stream()
                .sorted(Comparator.comparingInt((NodeExecutor e) -> {
                    int i = PALETTE_ORDER.indexOf(e.type());
                    return i < 0 ? Integer.MAX_VALUE : i;
                }).thenComparing(NodeExecutor::type))
                .map(NodeTypeInfo::from)
                .toList();
    }

    public ExecutionContext run(Workflow workflow, Map<String, Object> triggerData) {
        return run(workflow, triggerData, "manual");
    }

    public ExecutionContext run(Workflow workflow, Map<String, Object> triggerData, String mode) {
        return run(workflow, triggerData, mode, UUID.randomUUID().toString());
    }

    public ExecutionContext run(Workflow workflow, Map<String, Object> triggerData, String mode, String executionId) {
        ExecutionContext ctx = new ExecutionContext(executionId, workflow.id(), mode, triggerData);
        Deque<Frame> frames = new ArrayDeque<>();
        Frame root = new Frame(null);
        root.queue.add(new Pending(workflow.startNode().id(), ctx.trigger()));
        frames.add(root);
        drain(workflow, frames, ctx, 0);
        return ctx;
    }

    public boolean hasOutput(Workflow workflow, String nodeId, String branch) {
        return workflow.node(nodeId)
                .map(node -> executors.get(node.type()))
                .filter(executor -> executor.outputs().contains(branch))
                .isPresent();
    }

    // The caller locks the checkpoint. Nodes keep their usual transaction boundaries.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ExecutionContext resume(Workflow workflow, String executionId, String mode, Map<String, Object> trigger,
                                   List<ExecutionContext.StepLog> steps, Continuation continuation,
                                   String branch, Map<String, Object> data) {
        return resume(workflow, executionId, mode, trigger, steps, continuation, branch, data, null);
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ExecutionContext resume(Workflow workflow, String executionId, String mode, Map<String, Object> trigger,
                                   List<ExecutionContext.StepLog> steps, Continuation continuation,
                                   String branch, Map<String, Object> data, String deliveryError) {
        ExecutionContext ctx = new ExecutionContext(executionId, workflow.id(), mode, trigger);
        steps.forEach(ctx::record);
        Deque<Frame> frames = new ArrayDeque<>();
        for (FrameState state : continuation.frames()) {
            frames.addLast(Frame.restore(state));
            if (state.loop() != null) {
                enterLoopItem(state.loop(), ctx);
            }
        }
        Pending paused = continuation.paused();
        Frame current = frames.getLast();
        if (deliveryError == null) {
            Map<String, Object> output = new LinkedHashMap<>();
            if (paused.input() != null) {
                output.putAll(paused.input());
            }
            output.putAll(data);
            ctx.completeWaiting(branch, output);
            enqueue(workflow, current, paused.nodeId(), branch, output);
        } else {
            var waiting = ctx.steps().removeLast();
            NodeDef node = workflow.node(paused.nodeId()).orElseThrow();
            NodeResult result = recordFailure(node, paused.input(), ctx, handlesError(workflow, node),
                    deliveryError, waiting.durationMs(), waiting.attempts());
            if (result == null) {
                current.failed = true;
            } else {
                enqueue(workflow, current, paused.nodeId(), result.branch(), result.output());
            }
        }
        drain(workflow, frames, ctx, continuation.stepCount());
        return ctx;
    }

    private void drain(Workflow workflow, Deque<Frame> frames, ExecutionContext ctx, int stepCount) {
        while (!frames.isEmpty()) {
            Frame current = frames.getLast();
            Pending pending = current.queue.poll();
            if (pending == null) {
                frames.removeLast();
                if (current.loop != null) {
                    finishIteration(workflow, frames, current, ctx);
                }
                continue;
            }
            if (++stepCount > MAX_STEPS) {
                throw new MiniFlowException("error.engine.maxSteps", MAX_STEPS);
            }
            NodeDef node = workflow.node(pending.nodeId())
                    .orElseThrow(() -> new MiniFlowException("error.engine.nodeNotFound", pending.nodeId()));

            NodeResult result = executeNode(node, pending.input(), ctx, handlesError(workflow, node));
            if (result == null) {
                current.failed = true;
            } else if (result.waiting() != null) {
                ctx.suspend(new Continuation(pending, result.waiting(),
                        frames.stream().map(Frame::snapshot).toList(), stepCount));
                return;
            } else if (LoopNode.TYPE.equals(node.type()) && LoopNode.ITEM.equals(result.branch())) {
                LoopIteration loop = new LoopIteration(node.id(), (List<?>) result.output().get("items"),
                        List.of(), System.currentTimeMillis());
                advanceLoop(workflow, frames, loop, ctx);
            } else {
                enqueue(workflow, current, node.id(), result.branch(), result.output());
            }
        }
    }

    private static boolean handlesError(Workflow workflow, NodeDef node) {
        return node.continuesOnError() && !workflow.nextNodes(node.id(), NodeDef.ERROR_BRANCH).isEmpty();
    }

    private static void finishIteration(Workflow workflow, Deque<Frame> frames, Frame iteration, ExecutionContext ctx) {
        LoopIteration loop = iteration.loop;
        ctx.exitLoopItem();
        if (iteration.failed) {
            String error = Messages.get("error.loop.itemFailed", loop.results().size() + 1, loop.items().size());
            ctx.record(new ExecutionContext.StepLog(loop.nodeId(), LoopNode.TYPE, "ERROR", null, null, error,
                    System.currentTimeMillis() - loop.startedAtMillis()));
            frames.getLast().failed = true;
            return;
        }
        loop.results().add(iteration.output == null ? LoopNode.itemInput(loop.item()) : iteration.output);
        advanceLoop(workflow, frames, loop, ctx);
    }

    private static void advanceLoop(Workflow workflow, Deque<Frame> frames, LoopIteration loop, ExecutionContext ctx) {
        if (loop.results().size() < loop.items().size()) {
            enterLoopItem(loop, ctx);
            Frame iteration = new Frame(loop);
            enqueue(workflow, iteration, loop.nodeId(), LoopNode.ITEM, LoopNode.itemInput(loop.item()));
            frames.addLast(iteration);
            return;
        }
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("items", loop.results());
        output.put("count", loop.results().size());
        ctx.record(new ExecutionContext.StepLog(loop.nodeId(), LoopNode.TYPE, "SUCCESS", LoopNode.DONE, output, null,
                System.currentTimeMillis() - loop.startedAtMillis()));
        enqueue(workflow, frames.getLast(), loop.nodeId(), LoopNode.DONE, output);
    }

    private static void enterLoopItem(LoopIteration loop, ExecutionContext ctx) {
        ctx.enterLoopItem(loop.results().size(), loop.items().size(), loop.item());
    }

    private static void enqueue(Workflow workflow, Frame frame, String nodeId, String branch, Map<String, Object> output) {
        frame.output = output;
        for (String next : workflow.nextNodes(nodeId, branch)) {
            frame.queue.add(new Pending(next, output));
        }
    }

    private NodeResult executeNode(NodeDef node, Map<String, Object> input, ExecutionContext ctx,
                                   boolean errorHandled) {
        long start = System.currentTimeMillis();
        NodeExecutor executor = executors.get(node.type());
        if (executor == null) {
            String error = Messages.get("error.engine.unknownNodeType", node.type());
            ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), "ERROR", null, null, error, 0, 1));
            return null;
        }
        RetryPolicy retry = node.retry();
        int maxAttempts = retry == null ? 1 : retry.times() + 1;
        for (int attempt = 1; ; attempt++) {
            try {
                Map<String, Object> params = executor.resolveParams(node.params(), p -> expressions.resolve(p, input, ctx));
                NodeResult result = executor.execute(params, input, ctx);
                NodeResult.Wait wait = result.waiting();
                if (wait != null && wait.resumeAt() != null && !executor.outputs().contains(wait.timerBranch())) {
                    throw new MiniFlowException("error.execution.resumeBranch", wait.timerBranch());
                }
                ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), wait == null ? "SUCCESS" : "WAITING", result.branch(),
                        result.output(), null, System.currentTimeMillis() - start, attempt));
                return result;
            } catch (Exception e) {
                if (attempt < maxAttempts && sleepBeforeRetry(node, retry, attempt, e)) {
                    continue;
                }
                log.warn("Node '{}' failed after {} attempt(s): {}", node.id(), attempt, e.getMessage());
                return recordFailure(node, input, ctx, errorHandled, e.getMessage(),
                        System.currentTimeMillis() - start, attempt);
            }
        }
    }

    private static NodeResult recordFailure(NodeDef node, Map<String, Object> input, ExecutionContext ctx,
                                            boolean handled, String message, long durationMs, int attempt) {
        if (handled) {
            Map<String, Object> error = new LinkedHashMap<>();
            error.put("error", message);
            error.put("nodeId", node.id());
            error.put("type", node.type());
            error.put("attempts", attempt);
            error.put("input", input);
            ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), "ERROR", NodeDef.ERROR_BRANCH,
                    error, message, durationMs, attempt));
            return NodeResult.branch(error, NodeDef.ERROR_BRANCH);
        }
        ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), "ERROR", null, null,
                message, durationMs, attempt));
        return null;
    }

    private static boolean sleepBeforeRetry(NodeDef node, RetryPolicy retry, int attempt, Exception error) {
        long delay = retry.delayBeforeRetry(attempt);
        log.info("Node '{}' failed (attempt {}), retrying in {} ms: {}", node.id(), attempt, delay, error.getMessage());
        try {
            Thread.sleep(delay);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public record Continuation(Pending paused, NodeResult.Wait waiting, List<FrameState> frames, int stepCount) {
    }

    public record Pending(String nodeId, Map<String, Object> input) {
    }

    /** One queue for the root run or the current iteration of an enclosing loop. */
    public record FrameState(List<Pending> queue, Map<String, Object> output, boolean failed, LoopIteration loop) {
    }

    public record LoopIteration(String nodeId, List<?> items, List<Map<String, Object>> results, long startedAtMillis) {
        public LoopIteration {
            results = new ArrayList<>(results);
        }

        Object item() {
            return items.get(results.size());
        }
    }

    private static final class Frame {
        private final Deque<Pending> queue = new ArrayDeque<>();
        private final LoopIteration loop;
        private Map<String, Object> output;
        private boolean failed;

        private Frame(LoopIteration loop) {
            this.loop = loop;
        }

        private static Frame restore(FrameState state) {
            Frame frame = new Frame(state.loop());
            frame.queue.addAll(state.queue());
            frame.output = state.output();
            frame.failed = state.failed();
            return frame;
        }

        private FrameState snapshot() {
            return new FrameState(List.copyOf(queue), output, failed, loop);
        }
    }
}
