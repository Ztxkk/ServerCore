package dev.servercore.admin;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import dev.servercore.api.ServerCoreException;
import dev.servercore.common.Json;
import java.io.IOException;
import java.net.InetAddress;
import java.net.URLDecoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The parts of a request and an answer that the administration service uses. */
final class Http {

    private static final int MAX_BODY = 16 * 1024;

    private Http() {
    }

    /** No name contains them. PostgreSQL cannot store the null character, and a line break could forge a line in the log. */
    private static String withoutControlCharacters(String text) {
        if (text.chars().anyMatch(Character::isISOControl)) {
            throw new HttpFailure(400, "INVALID", "The address contains control characters");
        }
        return text;
    }

    record Response(int status, String contentType, byte[] body, Map<String, String> headers) {

        static Response json(Object value) {
            return json(200, value, Map.of());
        }

        static Response json(int status, Object value, Map<String, String> headers) {
            return new Response(status, "application/json", Json.write(value).getBytes(StandardCharsets.UTF_8), headers);
        }

        static Response text(String contentType, String text) {
            return new Response(200, contentType, text.getBytes(StandardCharsets.UTF_8), Map.of());
        }
    }

    record Request(HttpExchange exchange) {

        String method() {
            return exchange.getRequestMethod();
        }

        String path() {
            return withoutControlCharacters(exchange.getRequestURI().getPath());
        }

        Optional<String> header(String name) {
            return Optional.ofNullable(exchange.getRequestHeaders().getFirst(name));
        }

        Optional<String> cookie(String name) {
            for (String header : exchange.getRequestHeaders().getOrDefault("Cookie", List.of())) {
                for (String cookie : header.split(";")) {
                    if (cookie.strip().startsWith(name + "=")) {
                        return Optional.of(cookie.strip().substring(name.length() + 1));
                    }
                }
            }
            return Optional.empty();
        }

        String bearerToken() {
            return header("Authorization").filter(value -> value.startsWith("Bearer ")).map(value -> value.substring(7)).orElse("");
        }

        /** Query parameters without empty values. */
        Map<String, String> query() {
            Map<String, String> values = new HashMap<>();
            String query = exchange.getRequestURI().getRawQuery();
            for (String part : query == null ? new String[0] : query.split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length == 2 && !pair[1].isEmpty()) {
                    try {
                        values.put(pair[0], withoutControlCharacters(URLDecoder.decode(pair[1], StandardCharsets.UTF_8)));
                    } catch (IllegalArgumentException e) {
                        throw new HttpFailure(400, "INVALID", "The query is not encoded correctly");
                    }
                }
            }
            return values;
        }

        <T> T body(Class<T> type) throws IOException {
            return body(type, MAX_BODY);
        }

        <T> T body(Class<T> type, int maxBytes) throws IOException {
            // Forms of other sites cannot send this content type.
            if (!header("Content-Type").orElse("").split(";")[0].strip().equalsIgnoreCase("application/json")) {
                throw new HttpFailure(415, "INVALID", "The body must be application/json");
            }
            byte[] body = exchange.getRequestBody().readNBytes(maxBytes + 1);
            if (body.length > maxBytes) {
                throw new HttpFailure(413, "INVALID", "The body is too large");
            }
            try {
                return Json.read(new String(body, StandardCharsets.UTF_8), type);
            } catch (ServerCoreException e) {
                throw new HttpFailure(400, "INVALID", "The body is not the expected JSON");
            }
        }

        /** Address of the client. Behind a proxy it is the last forwarded address, because clients can forge the others. */
        InetAddress client(boolean behindProxy) {
            InetAddress peer = exchange.getRemoteAddress().getAddress();
            List<String> forwarded = exchange.getRequestHeaders().getOrDefault("X-Forwarded-For", List.of());
            if (!behindProxy || forwarded.isEmpty()) {
                return peer;
            }
            String list = forwarded.getLast();
            String last = list.substring(list.lastIndexOf(',') + 1).strip();
            try {
                // Only a literal address, so that no name is looked up.
                return last.matches("[0-9.]{7,15}|[0-9a-fA-F:.]*:[0-9a-fA-F:.]*") ? InetAddress.getByName(last) : peer;
            } catch (UnknownHostException e) {
                return peer;
            }
        }

        void send(Response response) throws IOException {
            Headers headers = exchange.getResponseHeaders();
            headers.set("Content-Type", response.contentType());
            headers.set("Cache-Control", "no-store");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Referrer-Policy", "no-referrer");
            headers.set("Cross-Origin-Opener-Policy", "same-origin");
            headers.set("Cross-Origin-Resource-Policy", "same-origin");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; "
                    + "connect-src 'self'; base-uri 'none'; form-action 'self'; frame-ancestors 'none'");
            response.headers().forEach(headers::set);
            boolean empty = method().equals("HEAD") || response.status() == 304 || response.body().length == 0;
            exchange.sendResponseHeaders(response.status(), empty ? -1 : response.body().length);
            if (!empty) {
                exchange.getResponseBody().write(response.body());
            }
        }
    }
}
