package com.omernaci.miniflow.node.http;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.credential.CredentialService;
import com.omernaci.miniflow.engine.ExecutionContext;
import com.omernaci.miniflow.engine.expression.ExpressionResolver;
import com.omernaci.miniflow.node.NodeExecutor;
import com.omernaci.miniflow.node.NodeResult;
import com.omernaci.miniflow.node.ParamField;
import com.omernaci.miniflow.node.support.HttpSupport;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.DefaultUriBuilderFactory;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

@Component
public class HttpRequestNode implements NodeExecutor {

    private final RestClient restClient;
    private final ObjectMapper mapper;
    private final CredentialService credentials;
    private final ExpressionResolver expressions;
    private final DefaultUriBuilderFactory uriFactory = new DefaultUriBuilderFactory();

    public HttpRequestNode(RestClient.Builder builder, ObjectMapper mapper, CredentialService credentials,
                           ExpressionResolver expressions) {
        this.restClient = HttpSupport.client(builder, Duration.ofSeconds(30));
        this.mapper = mapper;
        this.credentials = credentials;
        this.expressions = expressions;
    }

    @Override
    public String type() {
        return "http";
    }

    @Override
    public String label() {
        return "HTTP Request";
    }

    @Override
    public String description() {
        return "Calls an external service and can combine items from multiple pages.";
    }

    @Override
    public List<String> credentialTypes() {
        return List.of("http-header");
    }

    @Override
    public Map<String, Object> defaultParams() {
        return Map.of("method", "GET", "url", "https://httpbin.org/get", "failOnError", true);
    }

    @Override
    public List<ParamField> fields() {
        return List.of(
                ParamField.select("method", "GET", "POST", "PUT", "PATCH", "DELETE").mandatory(),
                ParamField.text("url").mandatory().placeholder("https://api.example.com/items"),
                ParamField.keyValue("headers"),
                ParamField.json("body").when("method", "POST", "PUT", "PATCH", "DELETE"),
                ParamField.of("credential", "credential"),
                ParamField.json("pagination")
                        .placeholder("{\"mode\": \"link-header\", \"maxPages\": 10, \"itemsPath\": \"body\"}"),
                ParamField.bool("failOnError"));
    }

    @Override
    @SuppressWarnings("unchecked")
    public Map<String, Object> resolveParams(Map<String, Object> params, UnaryOperator<Map<String, Object>> resolve) {
        if (!(params.get("pagination") instanceof Map<?, ?> pagination) || !pagination.containsKey("nextUrl")) {
            return resolve.apply(params);
        }
        Map<Object, Object> options = new LinkedHashMap<>(pagination);
        Object nextUrl = options.remove("nextUrl");
        Map<String, Object> eager = new LinkedHashMap<>(params);
        eager.put("pagination", options);
        Map<String, Object> resolved = resolve.apply(eager);
        ((Map<String, Object>) resolved.get("pagination")).put("nextUrl", nextUrl);
        return resolved;
    }

    @Override
    @SuppressWarnings("unchecked")
    public NodeResult execute(Map<String, Object> params, Map<String, Object> input, ExecutionContext ctx) {
        Object urlParam = params.get("url");
        if (urlParam == null || String.valueOf(urlParam).isBlank()) {
            throw new MiniFlowException("error.param.required", "url");
        }
        String url = String.valueOf(urlParam);
        HttpMethod method = HttpMethod.valueOf(String.valueOf(params.getOrDefault("method", "GET")).toUpperCase());
        boolean failOnError = !Boolean.FALSE.equals(params.get("failOnError"));

        if (params.get("pagination") == null) {
            return NodeResult.of(fetch(restClient.method(method).uri(url), params, failOnError).output());
        }
        if (!(params.get("pagination") instanceof Map<?, ?> options)) {
            throw new MiniFlowException("error.http.pagination.object");
        }
        HttpPagination pagination = HttpPagination.from((Map<String, Object>) options);
        URI initial = paginationUri(url);
        URI current = pagination.mode() == HttpPagination.Mode.PAGE ? pagination.numberedPage(initial, 1) : initial;
        List<Object> items = new ArrayList<>();
        for (int number = 1; ; number++) {
            // A continuation URL may point to another origin. Keep the configured request data on the original origin.
            Map<String, Object> requestParams = sameOrigin(initial, current) ? params : Map.of();
            Page page = fetch(restClient.method(method).uri(current), requestParams, failOnError);
            Map<String, Object> output = page.output();
            if (Boolean.TRUE.equals(output.get("ok"))) {
                List<?> pageItems = pagination.items(output);
                items.addAll(pageItems);
                if (number < pagination.maxPages()) {
                    URI next = switch (pagination.mode()) {
                        case LINK_HEADER -> HttpPagination.resolveTarget(current, HttpPagination.linkTarget(page.headers()));
                        case NEXT_URL -> HttpPagination.resolveTarget(current,
                                expressions.resolve(pagination.nextUrl(), input, ctx, Map.of("response", output)));
                        case PAGE -> pageItems.isEmpty() ? null : pagination.numberedPage(current, number + 1);
                    };
                    if (next != null) {
                        current = next;
                        continue;
                    }
                }
            }
            output.put("items", items);
            return NodeResult.of(output);
        }
    }

    private URI paginationUri(String url) {
        try {
            // Keep existing percent escapes in query filters and cursors.
            return URI.create(URI.create(url).toASCIIString());
        } catch (IllegalArgumentException ex) {
            return uriFactory.expand(url);
        }
    }

    private static boolean sameOrigin(URI initial, URI current) {
        return current.getScheme() != null && current.getScheme().equalsIgnoreCase(initial.getScheme())
                && initial.getHost() != null && initial.getHost().equalsIgnoreCase(current.getHost())
                && port(initial) == port(current);
    }

    private static int port(URI uri) {
        return uri.getPort() == -1 ? ("https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80) : uri.getPort();
    }

    @SuppressWarnings("unchecked")
    private Page fetch(RestClient.RequestBodySpec request, Map<String, Object> params, boolean failOnError) {
        if (params.get("headers") instanceof Map<?, ?> headers) {
            ((Map<String, Object>) headers).forEach((k, v) -> {
                if (v != null && !String.valueOf(v).isBlank()) {
                    request.header(k, String.valueOf(v));
                }
            });
        }
        String credentialName = Params.str(params, "credential");
        if (credentialName != null && !credentialName.isBlank()) {
            Map<String, String> c = credentials.require(credentialName, "http-header");
            request.header(c.get("headerName"), c.get("headerValue"));
        }
        if (params.get("body") != null) {
            request.contentType(MediaType.APPLICATION_JSON).body(params.get("body"));
        }

        RestClient.ResponseSpec spec = request.retrieve();
        if (!failOnError) {
            spec = spec.onStatus(HttpStatusCode::isError, (req, res) -> {  });
        }
        ResponseEntity<String> response;
        try {
            response = spec.toEntity(String.class);
        } catch (RestClientException e) {
            if (failOnError) {
                throw e;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("status", 0);
            out.put("ok", false);
            out.put("body", null);
            Throwable root = e;
            while (root.getCause() != null && root.getCause() != root) {
                root = root.getCause();
            }
            out.put("error", root.getClass().getSimpleName() + (root.getMessage() == null ? "" : ": " + root.getMessage()));
            return new Page(out, HttpHeaders.EMPTY);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", response.getStatusCode().value());
        out.put("ok", response.getStatusCode().is2xxSuccessful());
        out.put("body", parseBody(response.getBody()));
        return new Page(out, response.getHeaders());
    }

    private Object parseBody(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String t = raw.trim();
        if (t.startsWith("{") || t.startsWith("[")) {
            try {
                return mapper.readValue(t, Object.class);
            } catch (Exception ignored) {
            }
        }
        return raw.length() > 5000 ? raw.substring(0, 5000) + "…(truncated)" : raw;
    }

    private record Page(Map<String, Object> output, HttpHeaders headers) {
    }
}
