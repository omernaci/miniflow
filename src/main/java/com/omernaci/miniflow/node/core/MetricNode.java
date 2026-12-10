package com.omernaci.miniflow.node.core;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.Params;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.DistributionSummary;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.Tags;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Records a business metric in the Micrometer registry, scraped from {@code /actuator/prometheus}.
 *
 * <p>{@code counter} adds {@code value} (default 1), {@code gauge} sets the current value and
 * {@code histogram} records one observation (count, sum and max, plus {@code buckets} when given).
 * Names get the {@code miniflow_} prefix. All series of one name must use the same type and label keys,
 * and the number of distinct series is capped by {@code miniflow.metric-max-series}.
 */
@Component
public class MetricNode implements NodeExecutor {

    public static final String PREFIX = "miniflow_";
    static final List<String> TYPES = List.of("counter", "gauge", "histogram");
    static final int MAX_LABELS = 10;
    static final int MAX_LABEL_VALUE_LENGTH = 200;

    private static final Pattern NAME = Pattern.compile("[a-zA-Z_][a-zA-Z0-9_]*");
    /** Prometheus reserves {@code __*}; {@code le} and {@code quantile} are used by histograms and summaries. */
    private static final Set<String> RESERVED_LABELS = Set.of("le", "quantile");

    private record Signature(String type, Set<String> labelKeys) {
    }

    private final MeterRegistry registry;
    private final int maxSeries;
    private final Map<String, Signature> signatures = new ConcurrentHashMap<>();
    private final Set<String> series = ConcurrentHashMap.newKeySet();
    private final Map<String, AtomicReference<Double>> gauges = new ConcurrentHashMap<>();

    public MetricNode(MeterRegistry registry, @Value("${miniflow.metric-max-series:1000}") int maxSeries) {
        this.registry = registry;
        this.maxSeries = maxSeries;
    }

    @Override
    public String type() {
        return "metric";
    }

    @Override
    public String label() {
        return "Metric";
    }

    @Override
    public String description() {
        return "Writes a Prometheus counter, gauge or histogram and passes data through.";
    }

    @Override
    public Map<String, Object> defaultParams() {
        return Map.of("metric", "counter", "name", "events_total", "value", 1);
    }

    @Override
    public List<ParamField> fields() {
        return List.of(
                ParamField.select("metric", TYPES.toArray(String[]::new)).mandatory(),
                ParamField.text("name").mandatory().placeholder("orders_total"),
                ParamField.keyValue("labels"),
                ParamField.text("value").placeholder("1"),
                ParamField.list("buckets").when("metric", "histogram"),
                ParamField.text("description"));
    }

    @Override
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        String metric = Params.str(params, "metric", "counter").trim();
        if (!TYPES.contains(metric)) {
            throw new MiniFlowException("error.param.oneOf", "metric", String.join(", ", TYPES));
        }
        String name = metricName(Params.required(params, "name"));
        Map<String, String> labels = labels(params.get("labels"));
        double value = value(params, metric);
        String description = Params.str(params, "description");

        Signature signature = new Signature(metric, labels.keySet());
        Signature existing = signatures.putIfAbsent(name, signature);
        if (existing != null && !existing.equals(signature)) {
            throw new MiniFlowException("error.metric.conflict", name, existing.type(),
                    String.join(", ", existing.labelKeys()));
        }
        String seriesKey = name + labels;
        if (!series.contains(seriesKey)) {
            if (series.size() >= maxSeries) {
                throw new MiniFlowException("error.metric.series", maxSeries, name);
            }
            series.add(seriesKey);
        }

        Tags tags = Tags.of(labels.entrySet().stream().map(e -> Tag.of(e.getKey(), e.getValue())).toList());
        switch (metric) {
            case "counter" -> Counter.builder(name).tags(tags).description(description)
                    .register(registry).increment(value);
            case "gauge" -> gauges.computeIfAbsent(seriesKey, k -> {
                AtomicReference<Double> holder = new AtomicReference<>(0.0);
                Gauge.builder(name, holder, AtomicReference::get).tags(tags).description(description)
                        .strongReference(true).register(registry);
                return holder;
            }).set(value);
            default -> DistributionSummary.builder(name).tags(tags).description(description)
                    .serviceLevelObjectives(buckets(params.get("buckets")))
                    .register(registry).record(value);
        }

        Map<String, Object> out = new LinkedHashMap<>(input == null ? Map.of() : input);
        out.put("metric", Map.of("type", metric, "name", name, "labels", labels, "value", value));
        return NodeResult.of(out);
    }

    static String metricName(String raw) {
        String trimmed = raw.trim();
        String name = trimmed.startsWith(PREFIX) ? trimmed : PREFIX + trimmed;
        if (!NAME.matcher(name).matches()) {
            throw new MiniFlowException("error.metric.name", trimmed);
        }
        return name;
    }

    private static Map<String, String> labels(Object raw) {
        Map<String, String> labels = new TreeMap<>();
        if (raw == null || "".equals(raw)) {
            return labels;
        }
        if (!(raw instanceof Map<?, ?> map)) {
            throw new MiniFlowException("error.metric.labels", raw);
        }
        if (map.size() > MAX_LABELS) {
            throw new MiniFlowException("error.metric.labelCount", MAX_LABELS);
        }
        map.forEach((k, v) -> {
            String key = String.valueOf(k).trim();
            if (!NAME.matcher(key).matches() || key.startsWith("__") || RESERVED_LABELS.contains(key)) {
                throw new MiniFlowException("error.metric.labelName", key);
            }
            String val = v == null ? "" : String.valueOf(v);
            if (val.length() > MAX_LABEL_VALUE_LENGTH) {
                throw new MiniFlowException("error.metric.labelValue", key, MAX_LABEL_VALUE_LENGTH);
            }
            labels.put(key, val);
        });
        return labels;
    }

    private static double value(Map<String, Object> params, String metric) {
        Double v = Params.decimal(params, "value");
        if (v == null) {
            if (!"counter".equals(metric)) {
                throw new MiniFlowException("error.param.required", "value");
            }
            v = 1.0;
        }
        if (v.isNaN() || v.isInfinite() || (v < 0 && !"gauge".equals(metric))) {
            throw new MiniFlowException("error.metric.value", metric, v);
        }
        return v;
    }

    private static double[] buckets(Object raw) {
        List<Double> out = new ArrayList<>();
        for (String item : Params.stringList(raw)) {
            try {
                out.add(Double.parseDouble(item.trim()));
            } catch (NumberFormatException e) {
                throw new MiniFlowException("error.param.number", "buckets", item);
            }
        }
        return out.stream().mapToDouble(Double::doubleValue).toArray();
    }
}
