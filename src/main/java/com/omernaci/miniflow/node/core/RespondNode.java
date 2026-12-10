package com.omernaci.miniflow.node.core;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Defines the HTTP response of a webhook call: {@code status}, {@code headers} and {@code body}. A text body is
 * sent as {@code text/plain}, anything else as JSON, unless a {@code Content-Type} header is given. The output
 * is the response itself; the webhook uses the last {@code respond} node that ran. Outside webhooks it only
 * records the response.
 */
@Component
public class RespondNode implements NodeExecutor {

    public static final String TYPE = "respond";
    public static final int DEFAULT_STATUS = 200;

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public String label() {
        return "Respond to webhook";
    }

    @Override
    public String description() {
        return "Sets the status code, headers and body of the webhook response.";
    }

    @Override
    public Map<String, Object> defaultParams() {
        return Map.of("status", DEFAULT_STATUS, "body", "{{ input }}");
    }

    @Override
    public List<ParamField> fields() {
        return List.of(
                ParamField.number("status").placeholder(String.valueOf(DEFAULT_STATUS)),
                ParamField.keyValue("headers"),
                ParamField.json("body").placeholder("{{ input }}"));
    }

    @Override
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        int status = Params.integer(params, "status", DEFAULT_STATUS);
        if (status < 100 || status > 599) {
            throw new MiniFlowException("error.respond.status", status);
        }
        Map<String, Object> headers = new LinkedHashMap<>();
        if (params.get("headers") instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                String name = k == null ? "" : String.valueOf(k).trim();
                if (name.isEmpty() || v == null) {
                    return;
                }
                String value = String.valueOf(v);
                if (!name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || value.indexOf('\r') >= 0
                        || value.indexOf('\n') >= 0) {
                    throw new MiniFlowException("error.respond.header", name);
                }
                headers.put(name, value);
            });
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", status);
        out.put("headers", headers);
        out.put("body", params.get("body"));
        return NodeResult.of(out);
    }
}
