package com.omernaci.miniflow.node;

import com.omernaci.miniflow.node.notify.ApprovalRequest;

import java.util.Map;

public record NodeResult(Map<String, Object> output, String branch, ApprovalRequest approval) {

    public NodeResult(Map<String, Object> output, String branch) {
        this(output, branch, null);
    }

    public static NodeResult of(Map<String, Object> output) {
        return new NodeResult(output, "main");
    }

    public static NodeResult branch(Map<String, Object> output, String branch) {
        return new NodeResult(output, branch);
    }

    public static NodeResult awaitApproval(ApprovalRequest approval) {
        return new NodeResult(null, null, approval);
    }
}
