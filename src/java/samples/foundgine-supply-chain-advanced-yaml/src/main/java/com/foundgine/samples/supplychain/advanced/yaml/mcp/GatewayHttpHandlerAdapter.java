package com.foundgine.samples.supplychain.advanced.yaml.mcp;

import com.foundgine.providers.gateway.http.GatewayHttpRequest;
import com.foundgine.providers.gateway.http.GatewayHttpResponse;
import com.foundgine.providers.gateway.http.GatewayHttpRouter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Objects;

/** Mounts library gateway routes on the sample's JDK {@code HttpServer}. */
public final class GatewayHttpHandlerAdapter implements HttpHandler {
    private final GatewayHttpRouter router;

    public GatewayHttpHandlerAdapter(GatewayHttpRouter router) {
        this.router = Objects.requireNonNull(router, "router");
    }

    @Override
    public void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = GatewayHttpRequest.builder(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath())
                    .body(exchange.getRequestBody(), -1);
            exchange.getRequestHeaders()
                    .forEach((name, values) -> values.forEach(value -> request.header(name, value)));
            var response = new ExchangeResponse(exchange);
            router.dispatch(request.build(), response);
            if (!response.isCommitted()) exchange.sendResponseHeaders(response.status, -1);
        }
    }

    private static final class ExchangeResponse implements GatewayHttpResponse {
        private final HttpExchange exchange;
        private int status = 200;
        private OutputStream body;

        ExchangeResponse(HttpExchange exchange) {
            this.exchange = exchange;
        }

        @Override
        public void status(int code) {
            status = code;
        }

        @Override
        public void header(String name, String value) {
            if (body == null) exchange.getResponseHeaders().set(name, value);
        }

        @Override
        public boolean isCommitted() {
            return body != null;
        }

        @Override
        public OutputStream body() throws IOException {
            if (body == null) {
                exchange.sendResponseHeaders(status, 0);
                body = exchange.getResponseBody();
            }
            return body;
        }
    }
}
