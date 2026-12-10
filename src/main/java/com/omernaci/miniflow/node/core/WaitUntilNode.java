package com.omernaci.miniflow.node.core;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.stereotype.Component;

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.List;
import java.util.Map;

@Component
public class WaitUntilNode implements NodeExecutor {

    @Override
    public String type() {
        return "waitUntil";
    }

    @Override
    public String label() {
        return "Wait until";
    }

    @Override
    public List<ParamField> fields() {
        return List.of(ParamField.text("at").placeholder("{{ trigger.createdAt }}"),
                ParamField.text("plus").placeholder("P3D"));
    }

    @Override
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        String at = Params.str(params, "at", null);
        String plus = Params.str(params, "plus", null);
        if (at == null && plus == null) {
            throw new MiniFlowException("error.waitUntil.required");
        }

        Instant now = Instant.now();
        Instant target = at == null ? now : parseTime(at.trim());
        if (plus != null) {
            try {
                target = target.plus(Duration.parse(plus.trim()));
            } catch (DateTimeException | ArithmeticException e) {
                throw new MiniFlowException(e, "error.waitUntil.duration", plus);
            }
        }
        return target.isAfter(now) ? NodeResult.suspendUntil(target, "main") : NodeResult.of(input);
    }

    private static Instant parseTime(String value) {
        try {
            TemporalAccessor time = DateTimeFormatter.ISO_DATE_TIME.parse(value);
            return time.isSupported(ChronoField.INSTANT_SECONDS) ? Instant.from(time)
                    : LocalDateTime.from(time).atZone(ZoneId.systemDefault()).toInstant();
        } catch (DateTimeException e) {
            throw new MiniFlowException(e, "error.waitUntil.time", value);
        }
    }
}
