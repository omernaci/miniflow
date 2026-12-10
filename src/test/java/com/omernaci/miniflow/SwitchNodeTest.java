package com.omernaci.miniflow;

import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.node.NodeTypeInfo;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class SwitchNodeTest {

    static final List<String> CASES = List.of("billing", "technical", "complaint");

    @Autowired
    WorkflowEngine engine;

    private ExecutionContext route(String category, Map<String, Object> extraParams) {
        Map<String, Object> params = new HashMap<>(Map.of("value", "{{ input.category }}", "cases", CASES));
        params.putAll(extraParams);
        Workflow wf = new Workflow("switch-test", "switch", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("route", "switch", params),
                new NodeDef("billing", "log", Map.of("message", "billing")),
                new NodeDef("technical", "log", Map.of("message", "technical")),
                new NodeDef("complaint", "log", Map.of("message", "complaint")),
                new NodeDef("other", "log", Map.of("message", "other"))
        ), List.of(
                new Connection("start", "route", null),
                new Connection("route", "billing", "billing"),
                new Connection("route", "technical", "technical"),
                new Connection("route", "complaint", "complaint"),
                new Connection("route", "other", "default")));
        return engine.run(wf, Map.of("category", category));
    }

    private static List<String> executed(ExecutionContext ctx) {
        return ctx.steps().stream().map(StepLog::nodeId).toList();
    }

    private static StepLog step(ExecutionContext ctx, String nodeId) {
        return ctx.steps().stream().filter(s -> s.nodeId().equals(nodeId)).findFirst().orElseThrow();
    }

    @Test
    void routesToTheMatchingCase() {
        for (String category : CASES) {
            ExecutionContext ctx = route(category, Map.of());
            assertThat(executed(ctx)).containsExactly("start", "route", category);
            assertThat(step(ctx, "route").branch()).isEqualTo(category);
            assertThat(step(ctx, "route").output()).isEqualTo(Map.of("category", category));
        }
    }

    @Test
    void unknownValueGoesToDefault() {
        ExecutionContext ctx = route("sales", Map.of());
        assertThat(executed(ctx)).containsExactly("start", "route", "other");
        assertThat(step(ctx, "route").branch()).isEqualTo("default");
    }

    @Test
    void comparisonIsCaseSensitiveByDefault() {
        ExecutionContext ctx = route("Billing", Map.of());
        assertThat(executed(ctx)).containsExactly("start", "route", "other");
    }

    @Test
    void ignoreCaseMatchesAndUsesTheCaseAsBranch() {
        ExecutionContext ctx = route("  TECHNICAL ", Map.of("ignoreCase", true));
        assertThat(executed(ctx)).containsExactly("start", "route", "technical");
        assertThat(step(ctx, "route").branch()).isEqualTo("technical");
    }

    @Test
    void casesCanBeACommaSeparatedString() {
        ExecutionContext ctx = route("complaint", Map.of("cases", "billing, technical, complaint"));
        assertThat(executed(ctx)).containsExactly("start", "route", "complaint");
    }

    @Test
    void isListedForTheEditorWithADefaultOutput() {
        NodeTypeInfo info = engine.nodeTypes().stream().filter(t -> t.type().equals("switch")).findFirst().orElseThrow();
        assertThat(info.outputs()).containsExactly("default");
        assertThat(info.fields()).extracting(f -> f.name()).containsExactly("value", "cases", "ignoreCase");
    }
}
