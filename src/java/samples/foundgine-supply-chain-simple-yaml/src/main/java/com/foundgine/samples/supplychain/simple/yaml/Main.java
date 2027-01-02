package com.foundgine.samples.supplychain.simple.yaml;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.execution.ExecutionContext;
import com.foundgine.core.semantic.authorization.ISemanticAuthorizationPolicy;
import com.foundgine.core.semantic.metadata.MetadataRegistry;
import com.foundgine.providers.storage.orm.jpa.FoundgineOrm;
import com.foundgine.providers.storage.orm.jpa.JpaOrmProvider;
import com.foundgine.providers.storage.sql.mutation.postgres.PostgresBatchedMutationExecutionProvider;
import com.foundgine.samples.supplychain.simple.yaml.generated.GeneratedJpaModels;
import com.foundgine.samples.supplychain.simple.yaml.generated.GeneratedOrmMaps;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.persistence.Persistence;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.function.BiFunction;

/** Thin host: connect the database, open two HTTP endpoints. Reads use JPA, writes the PostgreSQL writer. */
public final class Main {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Main() {}

    public static void main(String[] args) throws IOException {
        var url = require("SUPPLYCHAIN_JDBC_URL");
        var user = require("SUPPLYCHAIN_DB_USER");
        var password = require("SUPPLYCHAIN_DB_PASSWORD");
        var metadata = OpenIntentService.buildMetadata();

        // The ORM needs an authorization binding for its own direct reads. This host never uses those: every
        // read goes through the Foundgine engine, which applies the YAML permissions. So this one denies.
        var orm = FoundgineOrm.<Void>configure()
                .metadata(metadata)
                .entities(GeneratedOrmMaps.entityTypes())
                .generatedModels(GeneratedJpaModels.create())
                .attributeNaming(FoundgineOrm.AttributeNaming.CAMEL_CASE)
                .authorization(new FoundgineOrm.Authorization<Void>() {
                    @Override public ISemanticAuthorizationPolicy policy(Void caller, MetadataRegistry registry) {
                        throw new SecurityException("Direct ORM access is not used by this host.");
                    }
                    @Override public ExecutionContext executionContext(Void caller) {
                        throw new SecurityException("Direct ORM access is not used by this host.");
                    }
                })
                .build();
        var emf = Persistence.createEntityManagerFactory("supply-chain-simple", Map.of(
                "jakarta.persistence.jdbc.url", url,
                "jakarta.persistence.jdbc.user", user,
                "jakarta.persistence.jdbc.password", password));

        var service = new OpenIntentService(
                JpaOrmProvider.compiler(orm.registry()),
                JpaOrmProvider.execution(orm.registry(), emf),
                () -> {
                    try {
                        var connection = DriverManager.getConnection(url, user, password);
                        return new OpenIntentService.WriteSession(
                                new PostgresBatchedMutationExecutionProvider(connection, metadata), connection);
                    } catch (SQLException e) {
                        throw new IllegalStateException("Cannot open a database connection.", e);
                    }
                },
                metadata);

        // DEMO SIGN-IN ONLY, on the local machine. Replace with your identity provider.
        var token = require("SUPPLYCHAIN_DEMO_SALES_TOKEN");
        var sales = new OpenIntentService.Caller("sam", "acme", "Sales");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 4792), 0);
        server.createContext("/intent/read", x -> handle(x, token, sales, service::read));
        server.createContext("/intent/write", x -> handle(x, token, sales,
                (caller, body) -> Map.of("changed", service.write(caller, body))));
        server.start();
        System.out.println("Listening on http://127.0.0.1:4792");
    }

    private static void handle(HttpExchange exchange, String token, OpenIntentService.Caller caller,
            BiFunction<OpenIntentService.Caller, String, Object> run) throws IOException {
        try (exchange) {
            if (!exchange.getRequestMethod().equals("POST")) { exchange.sendResponseHeaders(405, -1); return; }
            if (!("Bearer " + token).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                exchange.sendResponseHeaders(401, -1);
                return;
            }
            var bytes = exchange.getRequestBody().readNBytes(65_537);
            if (bytes.length > 65_536) { exchange.sendResponseHeaders(413, -1); return; }
            int status = 200;
            Object answer;
            try {
                answer = run.apply(caller, new String(bytes, StandardCharsets.UTF_8));
            } catch (InvalidIntentException e) {
                status = 400;
                answer = Map.of("error", e.getMessage());
            } catch (SecurityException e) {
                status = 403;
                answer = Map.of("error", "Not allowed.");
            } catch (RuntimeException e) {
                // Logged, not returned: internal messages can reveal the model to a caller.
                System.err.println("Rejected intent: " + e);
                status = 400;
                answer = Map.of("error", "The request was rejected.");
            }
            var out = JSON.writeValueAsBytes(answer);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
        }
    }

    private static String require(String name) {
        var value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Set " + name + ".");
        return value;
    }
}
