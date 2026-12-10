package com.omernaci.miniflow.node.core;

import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Like {@code if}, but with one output per entry of {@code cases} plus {@code default}. The branch name is
 * the case as written; the first matching case wins. With {@code ignoreCase} the comparison ignores case.
 */
@Component
public class SwitchNode implements NodeExecutor {

    public static final String DEFAULT = "default";

    @Override
    public String type() {
        return "switch";
    }

    @Override
    public String label() {
        return "Switch";
    }

    @Override
    public String description() {
        return "Continues from the output whose case equals the value, otherwise from default.";
    }

    @Override
    public Map<String, Object> defaultParams() {
        return Map.of("value", "{{ input.category }}", "cases", List.of("a", "b"));
    }

    /** Only {@code default}; the case outputs depend on the node's {@code cases} and are added by the editor. */
    @Override
    public List<String> outputs() {
        return List.of(DEFAULT);
    }

    @Override
    public List<ParamField> fields() {
        return List.of(
                ParamField.text("value").mandatory().placeholder("{{ input.category }}"),
                ParamField.list("cases").mandatory(),
                ParamField.bool("ignoreCase"));
    }

    @Override
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        Object raw = params.get("value");
        String value = raw == null ? "" : String.valueOf(raw).trim();
        boolean ignoreCase = Params.bool(params, "ignoreCase", false);
        for (String c : Params.stringList(params.get("cases"))) {
            if (ignoreCase ? c.equalsIgnoreCase(value) : c.equals(value)) {
                return NodeResult.branch(input, c);
            }
        }
        return NodeResult.branch(input, DEFAULT);
    }
}
