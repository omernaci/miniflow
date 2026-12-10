package com.omernaci.miniflow.node;

import com.omernaci.miniflow.engine.ExecutionContext;

import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * A node type. Every implementation is a Spring bean; the engine and the editor
 * discover it automatically, so adding a {@code @Component} is enough to add a node.
 */
public interface NodeExecutor {

    /** Matches the {@code type} of a node in the workflow JSON. */
    String type();

    /**
     * @param params node parameters processed by {@link #resolveParams}
     * @param input  output of the previous node
     * @param ctx    execution context with the outputs of all nodes run so far
     * @return the output or a pause created by {@link NodeResult#suspend()} or
     *         {@link NodeResult#suspendUntil}
     */
    NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx);

    /** Resolves parameters evaluated before execution. Nodes may defer expressions that need runtime data. */
    default Map<String, Object> resolveParams(Map<String, Object> params, UnaryOperator<Map<String, Object>> resolve) {
        return resolve.apply(params);
    }

    default String label() {
        return type();
    }

    default String description() {
        return "";
    }

    default Map<String, Object> defaultParams() {
        return Map.of();
    }

    /** Output branches; {@link NodeResult#branch} must return one of them. */
    default List<String> outputs() {
        return List.of("main");
    }

    default List<String> credentialTypes() {
        return List.of();
    }

    /** Parameters edited by the form in the editor; unknown parameters are kept as-is. */
    default List<ParamField> fields() {
        return List.of();
    }

    default boolean hasInput() {
        return true;
    }
}
