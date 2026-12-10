package com.omernaci.miniflow.node.http;

import com.omernaci.miniflow.common.exception.MiniFlowException;
import com.omernaci.miniflow.node.support.Params;
import org.springframework.http.HttpHeaders;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

record HttpPagination(Mode mode, int maxPages, String itemsPath, String pageParam, String nextUrl) {

    private static final int DEFAULT_MAX_PAGES = 10;
    private static final String QUOTED_VALUE = "(?:[^\"\\\\]++|\\\\.)*+";
    private static final Pattern LINK = Pattern.compile("<([^>]*)>((?:[^\",<]++|\"" + QUOTED_VALUE + "\")*+)");
    private static final Pattern LINK_PARAMETER = Pattern.compile(
            ";\\s*([^\\s=;]+)\\s*=\\s*(?:\"(" + QUOTED_VALUE + ")\"|([^\\s;]+))");

    enum Mode { LINK_HEADER, NEXT_URL, PAGE }

    static HttpPagination from(Map<String, Object> options) {
        String modeName = Params.required(options, "mode");
        Mode mode = switch (modeName) {
            case "link-header" -> Mode.LINK_HEADER;
            case "next-url" -> Mode.NEXT_URL;
            case "page" -> Mode.PAGE;
            default -> throw new MiniFlowException("error.http.pagination.mode", modeName);
        };
        int maxPages = Params.integer(options, "maxPages", DEFAULT_MAX_PAGES);
        if (maxPages < 1) {
            throw new MiniFlowException("error.http.pagination.maxPages");
        }
        String nextUrl = mode == Mode.NEXT_URL ? Params.required(options, "nextUrl") : null;
        return new HttpPagination(mode, maxPages, Params.str(options, "itemsPath", "body"),
                Params.str(options, "pageParam", "page"), nextUrl);
    }

    URI numberedPage(URI uri, int number) {
        String encodedParam = UriUtils.encodeQueryParam(pageParam, StandardCharsets.UTF_8);
        return UriComponentsBuilder.fromUri(uri).replaceQueryParam(encodedParam, number).build(true).toUri();
    }

    List<?> items(Map<String, Object> response) {
        if (response.get("body") == null) {
            return List.of();
        }
        Object value = response;
        for (String key : itemsPath.split("\\.", -1)) {
            value = value instanceof Map<?, ?> map ? map.get(key) : null;
        }
        if (!(value instanceof List<?> list)) {
            throw new MiniFlowException("error.http.pagination.itemsPath", itemsPath);
        }
        return list;
    }

    static String linkTarget(HttpHeaders headers) {
        for (String header : headers.getOrEmpty(HttpHeaders.LINK)) {
            Matcher links = LINK.matcher(header);
            while (links.find()) {
                Matcher parameters = LINK_PARAMETER.matcher(links.group(2));
                while (parameters.find()) {
                    String relation = parameters.group(2) != null ? parameters.group(2) : parameters.group(3);
                    if ("rel".equalsIgnoreCase(parameters.group(1))
                            && Arrays.stream(relation.split("\\s+")).anyMatch("next"::equalsIgnoreCase)) {
                        return links.group(1);
                    }
                }
            }
        }
        return null;
    }

    static URI resolveTarget(URI current, Object target) {
        if (target == null) {
            return null;
        }
        if (!(target instanceof String url)) {
            throw new MiniFlowException("error.http.pagination.nextUrl");
        }
        String reference = url.trim();
        if (reference.isEmpty()) {
            return null;
        }
        // URI.resolve treats query-only references as relative to the parent directory.
        return reference.startsWith("?")
                ? URI.create(current.toString().split("[?#]", 2)[0] + reference)
                : current.resolve(reference);
    }
}
