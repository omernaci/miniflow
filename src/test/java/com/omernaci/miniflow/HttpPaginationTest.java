package com.omernaci.miniflow;

import com.omernaci.miniflow.engine.ExecutionContext.StepLog;
import com.omernaci.miniflow.engine.WorkflowEngine;
import com.omernaci.miniflow.workflow.Workflow;
import com.omernaci.miniflow.workflow.Workflow.Connection;
import com.omernaci.miniflow.workflow.Workflow.NodeDef;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
class HttpPaginationTest {

    @Autowired
    WorkflowEngine engine;

    private HttpServer server;

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void followsNextLinkAcrossHeaderValuesAndPreservesEncodedTargets() throws IOException {
        var requests = new ConcurrentLinkedQueue<String>();
        var auth = new ConcurrentLinkedQueue<String>();
        String url = serve(exchange -> {
            requests.add(exchange.getRequestURI().toString());
            auth.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            if (exchange.getRequestURI().getRawQuery() == null) {
                exchange.getResponseHeaders().add("Link", "</unused>; rel=\"prev\"");
                exchange.getResponseHeaders().add("Link",
                        "<?cursor=a%2Fb,c>; title=\"next, results\"; rel=\"alternate next\", </unused>; rel=\"last\"");
                json(exchange, 200, "[\"a\"]");
            } else {
                json(exchange, 200, "[\"b\"]");
            }
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url,
                "headers", Map.of("Authorization", "Bearer example"),
                "pagination", Map.of("mode", "link-header", "maxPages", 10, "itemsPath", "body")));

        assertThat(output).containsEntry("items", List.of("a", "b")).containsEntry("body", List.of("b"));
        assertThat(requests).containsExactly("/items", "/items?cursor=a%2Fb,c");
        assertThat(auth).containsExactly("Bearer example", "Bearer example");
    }

    @Test
    void evaluatesNextUrlAgainstEveryResponseAndReadsNestedItems() throws IOException {
        var requests = new ConcurrentLinkedQueue<String>();
        String url = serve(exchange -> {
            String path = exchange.getRequestURI().toString();
            requests.add(path);
            switch (path) {
                case "/items" -> json(exchange, 200, "{\"data\":{\"items\":[1]},\"nextUrl\":\"/items?cursor=two\"}");
                case "/items?cursor=two" -> json(exchange, 200,
                        "{\"data\":{\"items\":[2]},\"nextUrl\":\"/items?cursor=three\"}");
                case "/items?cursor=three" -> json(exchange, 200, "{\"data\":{\"items\":[3]}}");
                default -> json(exchange, 400, "{\"error\":\"unexpected query\"}");
            }
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url, "pagination", Map.of(
                "mode", "next-url", "itemsPath", "body.data.items",
                "nextUrl", "{{ response.status == 200 ? response.body.nextUrl : null }}")));

        assertThat(output).containsEntry("items", List.of(1, 2, 3));
        assertThat(requests).containsExactly("/items", "/items?cursor=two", "/items?cursor=three");
    }

    @Test
    void incrementsCustomPageParameterAndStopsOnAnEmptyPage() throws IOException {
        var queries = new ConcurrentLinkedQueue<String>();
        String url = serve(exchange -> {
            String query = exchange.getRequestURI().getRawQuery();
            queries.add(query);
            switch (query) {
                case "filter=a%2Bb&p=1" -> json(exchange, 200, "[1, 2]");
                case "filter=a%2Bb&p=2" -> json(exchange, 200, "[3]");
                case "filter=a%2Bb&p=3" -> json(exchange, 200, "[]");
                default -> json(exchange, 400, "{\"error\":\"unexpected query\"}");
            }
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url + "?filter=a%2Bb&p=99",
                "pagination", Map.of("mode", "page", "pageParam", "p")));

        assertThat(output).containsEntry("items", List.of(1, 2, 3)).containsEntry("body", List.of());
        assertThat(queries).containsExactly("filter=a%2Bb&p=1", "filter=a%2Bb&p=2", "filter=a%2Bb&p=3");
    }

    @Test
    void stopsAtMaxPagesWhenTheServerKeepsSendingNextLinks() throws IOException {
        var calls = new AtomicInteger();
        String url = serve(exchange -> {
            exchange.getResponseHeaders().add("Link", "</items>; rel=next");
            json(exchange, 200, "[" + calls.incrementAndGet() + "]");
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url,
                "pagination", Map.of("mode", "link-header", "maxPages", 2)));

        assertThat(output).containsEntry("items", List.of(1, 2));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void returnsEarlierItemsOnAnHttpErrorWhenFailOnErrorIsOff() throws IOException {
        var calls = new AtomicInteger();
        String url = serve(exchange -> {
            if (calls.incrementAndGet() == 1) {
                json(exchange, 200, "[1]");
            } else {
                json(exchange, 503, "{\"error\":\"unavailable\"}");
            }
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url, "failOnError", false,
                "pagination", Map.of("mode", "page")));

        assertThat(output).containsEntry("items", List.of(1)).containsEntry("ok", false)
                .containsEntry("status", 503).containsEntry("body", Map.of("error", "unavailable"));
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void fetchesOnlyOneResponseWhenPaginationIsOmitted() throws IOException {
        var calls = new AtomicInteger();
        String url = serve(exchange -> {
            calls.incrementAndGet();
            exchange.getResponseHeaders().add("Link", "</items>; rel=next");
            json(exchange, 200, "[1]");
        });

        Map<String, Object> output = successfulOutput(Map.of("url", url));

        assertThat(output).isEqualTo(Map.of("status", 200, "ok", true, "body", List.of(1)));
        assertThat(calls.get()).isEqualTo(1);
    }

    private String serve(HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/items", handler);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/items";
    }

    private static void json(HttpExchange exchange, int status, String body) throws IOException {
        try (exchange) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    private Map<String, Object> successfulOutput(Map<String, Object> params) {
        Workflow workflow = new Workflow("pagination", "pagination", List.of(
                new NodeDef("start", "trigger", Map.of()),
                new NodeDef("fetch", "http", params)
        ), List.of(new Connection("start", "fetch", null)));
        StepLog step = engine.run(workflow, Map.of()).steps().getLast();
        assertThat(step.status()).withFailMessage("HTTP node failed with %s", step.error()).isEqualTo("SUCCESS");
        return step.output();
    }
}
