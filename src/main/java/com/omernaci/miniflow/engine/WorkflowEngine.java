package com.omernaci.miniflow.engine;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.common.i18n.Messages;
import com.omernaci.miniflow.engine.expression.ExpressionResolver;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.NodeTypeInfo;
import com.omernaci.miniflow.node.core.LoopNode;
import com.omernaci.miniflow.node.notify.ApprovalRequest;
import com.omernaci.miniflow.workflow.RetryPolicy;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        ExecutionContext ctx = new ExecutionContext(workflow.id(), mode, triggerData);
        Deque<Frame> frames = new ArrayDeque<>();
        Frame root = new Frame(null);
        root.queue.add(new Pending(workflow.startNode().id(), ctx.trigger()));
        frames.push(root);
        drain(workflow, frames, ctx, 0);
        return ctx;
    }

    public ExecutionContext resume(Workflow workflow, String mode, Map<String, Object> trigger, List<ExecutionContext.StepLog> history,
                                   Suspension suspension, NodeResult outcome, String deliveryError) {
        ExecutionContext ctx = new ExecutionContext(workflow.id(), mode, trigger);
        history.subList(0, history.size() - 1).forEach(ctx::record);
        Deque<Frame> frames = suspension.frames().stream().map(Frame::restore)
                .collect(Collectors.toCollection(ArrayDeque::new));
        frames.descendingIterator().forEachRemaining(frame -> {
            if (frame.loop != null) {
                enterLoopItem(ctx, frame.loop);
            }
        });

        Pending pending = suspension.pending();
        NodeDef node = findNode(workflow, pending);
        ExecutionContext.StepLog waiting = history.getLast();
        NodeResult result = outcome;
        if (deliveryError == null) {
            ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), "SUCCESS", outcome.branch(),
                    outcome.output(), null, waiting.durationMs(), waiting.attempts()));
        } else {
            result = recordError(node, pending.input(), ctx, handlesError(workflow, node), deliveryError,
                    waiting.durationMs(), waiting.attempts());
        }
        frames.peek().accept(workflow, node.id(), result);
        try {
            drain(workflow, frames, ctx, suspension.stepCount());
        } catch (Exception e) {
            ctx.record(new ExecutionContext.StepLog("-", "engine", "ERROR", null, null, e.getMessage(), 0));
        }
        return ctx;
    }

    private void drain(Workflow workflow, Deque<Frame> frames, ExecutionContext ctx, int stepCount) {
        while (!frames.isEmpty()) {
            Frame frame = frames.peek();
            Pending current = frame.queue.poll();
            if (current == null) {
                finishFrame(workflow, frames, ctx);
                continue;
            }
            if (++stepCount > MAX_STEPS) {
                throw new MiniFlowException("error.engine.maxSteps", MAX_STEPS);
            }
            NodeDef node = findNode(workflow, current);
            NodeResult result = executeNode(node, current.input(), ctx, handlesError(workflow, node));
            if (result != null && result.approval() != null) {
                ctx.suspend(new Suspension(result.approval(), current, stepCount,
                        frames.stream().map(Frame::snapshot).toList()));
                return;
            }
            if (result != null && LoopNode.TYPE.equals(node.type()) && LoopNode.ITEM.equals(result.branch())) {
                List<?> items = (List<?>) result.output().get("items");
                LoopRun loop = new LoopRun(node.id(), items, new ArrayList<>(), System.currentTimeMillis());
                if (!items.isEmpty()) {
                    startIteration(workflow, frames, ctx, loop);
                    continue;
                }
                result = completeLoop(loop, ctx);
            }
            frame.accept(workflow, node.id(), result);
        }
    }

    private static NodeDef findNode(Workflow workflow, Pending pending) {
        return workflow.node(pending.nodeId())
                .orElseThrow(() -> new MiniFlowException("error.engine.nodeNotFound", pending.nodeId()));
    }

    private static boolean handlesError(Workflow workflow, NodeDef node) {
        return node.continuesOnError() && !workflow.nextNodes(node.id(), NodeDef.ERROR_BRANCH).isEmpty();
    }

    private static void enterLoopItem(ExecutionContext ctx, LoopRun loop) {
        int index = loop.results().size();
        ctx.enterLoopItem(index, loop.items().size(), loop.items().get(index));
    }

    private static void startIteration(Workflow workflow, Deque<Frame> frames, ExecutionContext ctx, LoopRun loop) {
        enterLoopItem(ctx, loop);
        Frame frame = new Frame(loop);
        Map<String, Object> input = LoopNode.itemInput(loop.items().get(loop.results().size()));
        workflow.nextNodes(loop.nodeId(), LoopNode.ITEM).forEach(next -> frame.queue.add(new Pending(next, input)));
        frames.push(frame);
    }

    private static void finishFrame(Workflow workflow, Deque<Frame> frames, ExecutionContext ctx) {
        Frame iteration = frames.pop();
        LoopRun loop = iteration.loop;
        if (loop == null) {
            return;
        }
        ctx.exitLoopItem();
        int index = loop.results().size();
        if (iteration.failed) {
            String error = Messages.get("error.loop.itemFailed", index + 1, loop.items().size());
            ctx.record(new ExecutionContext.StepLog(loop.nodeId(), LoopNode.TYPE, "ERROR", null, null, error,
                    System.currentTimeMillis() - loop.startedAtMs(), 1));
            frames.peek().failed = true;
            return;
        }
        loop.results().add(iteration.last == null ? LoopNode.itemInput(loop.items().get(index)) : iteration.last);
        if (loop.results().size() < loop.items().size()) {
            startIteration(workflow, frames, ctx, loop);
        } else {
            frames.peek().accept(workflow, loop.nodeId(), completeLoop(loop, ctx));
        }
    }

    private static NodeResult completeLoop(LoopRun loop, ExecutionContext ctx) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", loop.results());
        out.put("count", loop.results().size());
        ctx.record(new ExecutionContext.StepLog(loop.nodeId(), LoopNode.TYPE, "SUCCESS", LoopNode.DONE, out, null,
                System.currentTimeMillis() - loop.startedAtMs(), 1));
        return NodeResult.branch(out, LoopNode.DONE);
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
                String status = result.approval() == null ? "SUCCESS" : "WAITING";
                ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), status, result.branch(),
                        result.output(), null, System.currentTimeMillis() - start, attempt));
                return result;
            } catch (Exception e) {
                if (attempt < maxAttempts && sleepBeforeRetry(node, retry, attempt, e)) {
                    continue;
                }
                log.warn("Node '{}' failed after {} attempt(s): {}", node.id(), attempt, e.getMessage());
                return recordError(node, input, ctx, errorHandled, e.getMessage(), System.currentTimeMillis() - start, attempt);
            }
        }
    }

    private static NodeResult recordError(NodeDef node, Map<String, Object> input, ExecutionContext ctx,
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
        ctx.record(new ExecutionContext.StepLog(node.id(), node.type(), "ERROR", null, null, message, durationMs, attempt));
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

    public record Suspension(ApprovalRequest request, Pending pending, int stepCount, List<FrameState> frames) {
    }

    public record Pending(String nodeId, Map<String, Object> input) {
    }

    public record LoopRun(String nodeId, List<?> items, List<Object> results, long startedAtMs) {
    }

    public record FrameState(List<Pending> queue, LoopRun loop, Map<String, Object> last, boolean failed) {
    }

    private static class Frame {
        private final Deque<Pending> queue = new ArrayDeque<>();
        private final LoopRun loop;
        private Map<String, Object> last;
        private boolean failed;

        Frame(LoopRun loop) {
            this.loop = loop;
        }

        static Frame restore(FrameState state) {
            Frame frame = new Frame(state.loop());
            frame.queue.addAll(state.queue());
            frame.last = state.last();
            frame.failed = state.failed();
            return frame;
        }

        FrameState snapshot() {
            return new FrameState(List.copyOf(queue), loop, last, failed);
        }

        void accept(Workflow workflow, String nodeId, NodeResult result) {
            if (result == null) {
                failed = true;
                return;
            }
            last = result.output();
            workflow.nextNodes(nodeId, result.branch()).forEach(next -> queue.add(new Pending(next, result.output())));
        }
    }
}
