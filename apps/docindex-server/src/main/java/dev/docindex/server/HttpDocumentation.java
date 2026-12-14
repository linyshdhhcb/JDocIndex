package dev.docindex.server;

import com.sun.net.httpserver.HttpExchange;

import java.io.IOException;

/** Only these static, credential-free resources are available without a bearer token. */
final class HttpDocumentation {
    private static final String UI = "/META-INF/resources/webjars/swagger-ui/5.27.1/";

    private HttpDocumentation() {}

    static boolean serve(HttpExchange exchange, String route) throws IOException {
        return switch (route) {
            case "GET /openapi.json" -> send(exchange, "/http/openapi.json", "application/json");
            case "GET /swagger-ui", "GET /swagger-ui/", "GET /swagger-ui/index.html" ->
                    send(exchange, "/http/index.html", "text/html");
            case "GET /swagger-ui/init.js" -> send(exchange, "/http/init.js", "text/javascript");
            case "GET /swagger-ui/swagger-ui.css" -> send(exchange, UI + "swagger-ui.css", "text/css");
            case "GET /swagger-ui/swagger-ui-bundle.js" ->
                    send(exchange, UI + "swagger-ui-bundle.js", "text/javascript");
            default -> false;
        };
    }

    private static boolean send(HttpExchange exchange, String resource, String type) throws IOException {
        try (var stream = HttpDocumentation.class.getResourceAsStream(resource)) {
            if (stream == null) throw new IOException("Missing documentation resource");
            var headers = exchange.getResponseHeaders();
            headers.set("Content-Type", type + "; charset=utf-8");
            headers.set("X-Content-Type-Options", "nosniff");
            headers.set("Content-Security-Policy", "default-src 'none'; script-src 'self'; connect-src 'self'; "
                    + "style-src 'self' 'unsafe-inline'; img-src 'self' data:; frame-ancestors 'none'; base-uri 'none'");
            exchange.sendResponseHeaders(200, 0);
            stream.transferTo(exchange.getResponseBody());
            return true;
        }
    }
}
