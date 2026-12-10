package com.omernaci.miniflow.node;

import com.omernaci.miniflow.node.notify.ApprovalRequest;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

public record NodeResult(Map<String, Object> output, String branch, Wait waiting) {

    public NodeResult(Map<String, Object> output, String branch) {
        this(output, branch, null);
    }

    public static NodeResult of(Map<String, Object> output) {
        return new NodeResult(output, "main");
    }

    public static NodeResult branch(Map<String, Object> output, String branch) {
        return new NodeResult(output, branch);
    }

    /** Pauses until a caller supplies the output branch and resume data. */
    public static NodeResult suspend() {
        return new NodeResult(null, null, new Wait(UUID.randomUUID().toString(), null, null));
    }

    /** Also allows a timer to resume the node on the given branch using the original input. */
    public static NodeResult suspendUntil(Instant resumeAt, String timerBranch) {
        return new NodeResult(null, null, new Wait(UUID.randomUUID().toString(),
                Objects.requireNonNull(resumeAt), Objects.requireNonNull(timerBranch)));
    }

    public static NodeResult awaitApproval(ApprovalRequest request) {
        Instant deadline = Instant.now().plus(request.timeoutHours(), ChronoUnit.HOURS);
        return new NodeResult(null, null, new Wait(UUID.randomUUID().toString(), deadline,
                ApprovalRequest.TIMEOUT, request));
    }

    public record Wait(String id, Instant resumeAt, String timerBranch, ApprovalRequest approval) {

        public Wait(String id, Instant resumeAt, String timerBranch) {
            this(id, resumeAt, timerBranch, null);
        }
    }
}
