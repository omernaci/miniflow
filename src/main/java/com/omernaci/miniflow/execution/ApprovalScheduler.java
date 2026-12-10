package com.omernaci.miniflow.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
class ApprovalScheduler {

    private static final Logger log = LoggerFactory.getLogger(ApprovalScheduler.class);
    private static final int MAX_IN_FLIGHT = 4;

    private final ExecutionStore store;
    private final ExecutionService executions;
    private final TaskExecutor tasks;
    private final Set<String> inFlight = ConcurrentHashMap.newKeySet();

    ApprovalScheduler(ExecutionStore store, ExecutionService executions,
                      @Qualifier("applicationTaskExecutor") TaskExecutor tasks) {
        this.store = store;
        this.executions = executions;
        this.tasks = tasks;
    }

    @Scheduled(fixedDelayString = "${miniflow.approval-poll-interval:1s}")
    void poll() {
        if (inFlight.size() >= MAX_IN_FLIGHT) {
            return;
        }
        for (String id : store.readyApprovals(MAX_IN_FLIGHT)) {
            if (inFlight.size() >= MAX_IN_FLIGHT) {
                break;
            }
            if (inFlight.add(id)) {
                try {
                    tasks.execute(() -> process(id));
                } catch (RuntimeException e) {
                    inFlight.remove(id);
                    throw e;
                }
            }
        }
    }

    private void process(String id) {
        try {
            executions.processApproval(id);
        } catch (Exception e) {
            log.error("Could not process approval for execution '{}'", id, e);
        } finally {
            inFlight.remove(id);
        }
    }
}
