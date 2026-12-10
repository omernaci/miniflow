package com.omernaci.miniflow.node.notify;

import java.util.List;

public record ApprovalRequest(String credential, String text, List<String> approvers, int timeoutHours) {
    public static final String APPROVED = "approved";
    public static final String REJECTED = "rejected";
    public static final String TIMEOUT = "timeout";
}
