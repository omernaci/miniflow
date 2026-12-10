package com.omernaci.miniflow.node.notify;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Component
public class ApprovalNode implements NodeExecutor {

    private static final int DEFAULT_TIMEOUT_HOURS = 24;

    private final SlackApproval slack;

    public ApprovalNode(SlackApproval slack) {
        this.slack = slack;
    }

    @Override
    public String type() {
        return "approval";
    }

    @Override
    public String label() {
        return "Approval";
    }

    @Override
    public List<String> outputs() {
        return List.of(ApprovalRequest.APPROVED, ApprovalRequest.REJECTED, ApprovalRequest.TIMEOUT);
    }

    @Override
    public List<String> credentialTypes() {
        return List.of("slack");
    }

    @Override
    public Map<String, Object> defaultParams() {
        return Map.of("credential", "", "text", "{{ input.text }}", "timeoutHours", DEFAULT_TIMEOUT_HOURS);
    }

    @Override
    public List<ParamField> fields() {
        return List.of(ParamField.credential(), ParamField.textarea("text").mandatory(),
                ParamField.list("approvers"), ParamField.number("timeoutHours"));
    }

    @Override
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        String credential = Params.required(params, "credential").trim();
        String text = Params.required(params, "text");
        if (text.codePointCount(0, text.length()) > 3000) {
            throw new MiniFlowException("error.approval.textLength");
        }
        int hours;
        try {
            hours = new BigDecimal(Params.str(params, "timeoutHours", String.valueOf(DEFAULT_TIMEOUT_HOURS)).trim())
                    .intValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new MiniFlowException("error.approval.timeout");
        }
        if (hours < 1) {
            throw new MiniFlowException("error.approval.timeout");
        }

        Map<String, String> settings = slack.credential(credential);
        List<String> approvers = Params.stringList(params.getOrDefault("approvers", settings.get("approvers")));
        if (approvers.isEmpty() || approvers.stream().anyMatch(id -> !id.matches("[UW][A-Z0-9]+"))) {
            throw new MiniFlowException("error.approval.approvers");
        }
        return NodeResult.awaitApproval(new ApprovalRequest(credential, text, approvers, hours));
    }
}
