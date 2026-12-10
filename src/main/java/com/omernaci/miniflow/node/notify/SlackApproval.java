package com.omernaci.miniflow.node.notify;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.credential.CredentialService;
import com.omernaci.miniflow.node.support.HttpSupport;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Component
public class SlackApproval {

    private final CredentialService credentials;
    private final RestClient client;

    public SlackApproval(CredentialService credentials, RestClient.Builder builder) {
        this.credentials = credentials;
        this.client = HttpSupport.client(builder, Duration.ofSeconds(10));
    }

    public Map<String, String> credential(String name) {
        Map<String, String> credential = credentials.require(name, "slack");
        if (!StringUtils.hasText(credential.get("signingSecret"))) {
            throw new MiniFlowException("error.approval.signingSecret", name);
        }
        return credential;
    }

    public void send(String executionId, String approvalId, ApprovalRequest request) {
        Map<String, String> credential = credential(request.credential());
        String secret = credential.get("signingSecret");
        var body = Map.of("text", request.text(), "blocks", List.of(
                Map.of("type", "section", "text", Map.of("type", "plain_text", "text", request.text())),
                Map.of("type", "actions", "elements", List.of(
                        button("Approve", ApprovalRequest.APPROVED, "primary", request.credential(), executionId, approvalId, secret),
                        button("Reject", ApprovalRequest.REJECTED, "danger", request.credential(), executionId, approvalId, secret)))));
        HttpSupport.Response response = HttpSupport.postJson(client, credential.get("webhookUrl"), body, h -> { });
        if (!response.ok()) {
            throw new MiniFlowException("error.approval.delivery", response.status());
        }
    }

    private static Map<String, Object> button(String label, String action, String style, String credential,
                                              String executionId, String approvalId, String secret) {
        String token = credential + "." + executionId + "." + approvalId;
        return Map.of("type", "button", "text", Map.of("type", "plain_text", "text", label),
                "action_id", "miniflow_" + action, "style", style,
                "value", token + "." + tokenSignature(token, action, secret));
    }

    public static String tokenSignature(String token, String action, String secret) {
        return sign(secret, "miniflow-approval:" + token + ":" + action, new byte[0]);
    }

    public static String requestSignature(String timestamp, byte[] body, String secret) {
        return "v0=" + sign(secret, "v0:" + timestamp + ":", body);
    }

    public static boolean matches(String expected, String actual) {
        return actual != null && MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static String sign(String secret, String prefix, byte[] body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            mac.update(prefix.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(mac.doFinal(body));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
