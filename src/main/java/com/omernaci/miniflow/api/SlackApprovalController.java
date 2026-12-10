package com.omernaci.miniflow.api;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.execution.ExecutionService;
import com.omernaci.miniflow.node.notify.ApprovalRequest;
import com.omernaci.miniflow.node.notify.SlackApproval;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.regex.Pattern;

@RestController
public class SlackApprovalController {

    public static final String CALLBACK_PATH = "/api/approvals/slack";
    private static final int MAX_BODY_BYTES = 1_048_576;
    private static final Pattern BUTTON_VALUE = Pattern.compile(
            "(?<token>(?<credential>[A-Za-z0-9_-]{1,100})\\.(?<execution>[a-f0-9-]{36})\\.(?<approval>[a-f0-9-]{36}))"
                    + "\\.(?<signature>[a-f0-9]{64})");

    private final ExecutionService executions;
    private final SlackApproval slack;
    private final ObjectMapper mapper;

    public SlackApprovalController(ExecutionService executions, SlackApproval slack, ObjectMapper mapper) {
        this.executions = executions;
        this.slack = slack;
        this.mapper = mapper;
    }

    @PostMapping(path = CALLBACK_PATH, consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    @ResponseStatus(HttpStatus.OK)
    public void decide(HttpServletRequest request,
                       @RequestHeader(value = "X-Slack-Request-Timestamp", required = false) String timestamp,
                       @RequestHeader(value = "X-Slack-Signature", required = false) String signature) throws IOException {
        Instant now = Instant.now();
        if (timestamp == null || !timestamp.matches("[0-9]{1,12}") || signature == null
                || Math.abs(now.getEpochSecond() - Long.parseLong(timestamp)) > 300) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        JsonNode payload = parsePayload(body);
        JsonNode actions = payload.path("actions");
        if (!"block_actions".equals(payload.path("type").asString()) || !actions.isArray() || actions.size() != 1) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        JsonNode action = actions.get(0);
        String branch = switch (action.path("action_id").asString("")) {
            case "miniflow_approved" -> ApprovalRequest.APPROVED;
            case "miniflow_rejected" -> ApprovalRequest.REJECTED;
            default -> null;
        };
        if (branch == null) {
            return;
        }
        var token = BUTTON_VALUE.matcher(action.path("value").asString(""));
        if (!"button".equals(action.path("type").asString()) || !token.matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }

        String credential = token.group("credential");
        String secret;
        try {
            secret = slack.credential(credential).get("signingSecret");
        } catch (MiniFlowException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!SlackApproval.matches(SlackApproval.requestSignature(timestamp, body, secret), signature)
                || !SlackApproval.matches(SlackApproval.tokenSignature(token.group("token"), branch, secret), token.group("signature"))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }

        String executionId = token.group("execution");
        String approvalId = token.group("approval");
        // Slack can retry a click after the execution has already moved on.
        ApprovalRequest approval = executions.pendingApproval(executionId, approvalId).orElse(null);
        if (approval == null) {
            return;
        }
        String userId = payload.path("user").path("id").asString("");
        if (!credential.equals(approval.credential())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        if (!approval.approvers().contains(userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        executions.recordApproval(executionId, approvalId, branch, userId, now);
    }

    private JsonNode parsePayload(byte[] body) {
        String form = new String(body, StandardCharsets.UTF_8);
        if (form.startsWith("payload=")) {
            try {
                return mapper.readTree(URLDecoder.decode(form.substring("payload=".length()), StandardCharsets.UTF_8));
            } catch (IllegalArgumentException | JacksonException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
            }
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
}
