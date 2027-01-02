package com.foundgine.samples.supplychain.advanced.yaml.mcp;

import com.foundgine.samples.supplychain.advanced.yaml.graphql.AdvancedGraphQLIntentEndpoint;
import com.foundgine.samples.supplychain.advanced.yaml.authorization.Authorization;
import com.foundgine.samples.supplychain.advanced.yaml.data.SupplyChainData;
import com.foundgine.samples.supplychain.advanced.yaml.mutation.AdvancedMcpFacade;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Objects;
import java.util.Set;

/**
 * Combined HTTP, GraphQL intent and MCP (Model Context Protocol) server for the Advanced Supply Chain
 * sample.
 *
 * <p>This is the Java implementation for the corresponding Foundgine database-backed benchmark MCP host: it hosts the same
 * transport-neutral {@link AdvancedMcpFacade} behind a JSON-RPC-over-HTTP endpoint at {@code /mcp},
 * so that an external MCP client (see {@link AdvancedMcpClientDemo}, or any standard MCP client)
 * can call {@code tools/call} against it.
 *
 * <p>The two generic tools exposed by {@link AdvancedMcpFacade}, plus one hand-registered demo
 * capability, are wired up:
 *
 * <ul>
 *   <li>{@code foundgine_query} — arguments: {@code {"intentJson": "..."}}
 *   <li>{@code foundgine_mutation} — arguments: {@code {"mutationJson": "..."}}; the mutation
 *       JSON supports {@code execute}, {@code dry_run}, {@code approve} and {@code execute_approved}
 *       modes, with opaque one-time approval handles.
 *   <li>{@code foundgine_intent} — arguments: {@code {"intent": {...}, "mode":
 *       "execute|explain|capabilities"}}. The canonical read intent run through a real Foundgine
 *       engine as the caller given by the {@code X-Foundgine-Tenant}/{@code X-Foundgine-Role}
 *       headers; also served directly at {@code /intent} and as a GraphQL field at {@code /graphql}.
 *   <li>{@code find_top_supplier_overdue_orders} — arguments: {@code {"actor": "...", "state":
 *       "...", "supplierName": "..." (optional)}}. Backed directly by Postgres via {@link
 *       com.foundgine.samples.supplychain.advanced.yaml.ambiguity.TopSupplierOverdueOrdersService}, not
 *       by {@link AdvancedMcpFacade} — see {@link AdvancedMcpEndpoint}.
 * </ul>
 *
 * <p>Uses the JDK's built-in {@code com.sun.net.httpserver.HttpServer}; Jackson handles JSON and
 * graphql-java powers the focused GraphQL intent endpoint. The same runtime intent handler is
 * mounted behind {@code /intent}, {@code /intent/mutation}, {@code /graphql} and both Foundgine MCP
 * intent tools.
 */
public final class AdvancedMcpServer {
    public static final String DEFAULT_HOST = "localhost";
    public static final int DEFAULT_PORT = 4783;
    public static final String MCP_PATH = "/mcp";

    private final AdvancedMcpFacade facade;
    private final AdvancedIntentEndpoint intentEndpoint;
    private final HttpServer httpServer;

    public AdvancedMcpServer(AdvancedMcpFacade facade, String host, int port) throws IOException {
        this.facade = Objects.requireNonNull(facade, "facade");
        this.httpServer = HttpServer.create(new InetSocketAddress(host, port), 0);
        this.intentEndpoint = new AdvancedIntentEndpoint(facade.intentService(), facade.intentHandler(), (json, caller, correlationId) -> facade.dispatchMutation(json, caller, correlationId));
        var mcpEndpoint = new AdvancedMcpEndpoint(facade, this.intentEndpoint);
        this.httpServer.createContext(MCP_PATH, mcpEndpoint::handleMcp);
        this.intentEndpoint.register(httpServer);
        new AdvancedGraphQLIntentEndpoint(this.intentEndpoint).register(httpServer);
        this.httpServer.createContext("/health", exchange -> {
            byte[] body = "{\"status\":\"ok\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (var output = exchange.getResponseBody()) { output.write(body); }
        });
    }

    public int port() {
        return httpServer.getAddress().getPort();
    }

    public void start() {
        httpServer.start();
    }

    public void stop() {
        httpServer.stop(0);
    }

    /**
     * Product contract version the demo server serves: environment variable {@code SUPPLYCHAIN_MODEL_VERSION}
     * (1 or 2). Unset means 1, the contract served before versions existed.
     */
    static int modelVersion() {
        String value = System.getenv("SUPPLYCHAIN_MODEL_VERSION");
        return value == null || value.isBlank() ? 1 : Integer.parseInt(value.trim());
    }

    /** Runs the demo server against the seeded sample data set. */
    public static void main(String[] args) throws IOException {
        var data = SupplyChainData.seed();
        var auth =
                new Authorization.Context(
                        "tenant-a", Set.of(1, 2), Authorization.Role.SUPPLY_CHAIN_MANAGER, false);
        var facade = new AdvancedMcpFacade(data, auth, modelVersion());

        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        var server = new AdvancedMcpServer(facade, DEFAULT_HOST, port);
        server.start();

        System.out.println("Foundgine Advanced Supply Chain — HTTP, GraphQL and MCP server");
        System.out.println("=============================================");
        System.out.println("Listening on http://" + DEFAULT_HOST + ":" + server.port() + MCP_PATH);
        System.out.println(
                "Health check: http://" + DEFAULT_HOST + ":" + server.port() + "/health");
        System.out.println("GraphQL intent: POST http://" + DEFAULT_HOST + ":" + server.port() + AdvancedGraphQLIntentEndpoint.PATH);
        System.out.println(
                "Canonical intent: POST http://"
                        + DEFAULT_HOST
                        + ":"
                        + server.port()
                        + AdvancedIntentEndpoint.PATH
                        + "  (also /explain, /capabilities; headers X-Foundgine-Tenant, X-Foundgine-Role)");
    }
}
