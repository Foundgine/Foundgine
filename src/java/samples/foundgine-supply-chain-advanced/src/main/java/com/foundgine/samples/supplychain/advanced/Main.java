package com.foundgine.samples.supplychain.advanced;

import com.foundgine.samples.supplychain.advanced.mcp.AdvancedMcpServer;
import java.io.IOException;

/**
 * Entry point of the Advanced sample: starts the real HTTP, GraphQL and MCP server ({@link AdvancedMcpServer}) on the
 * seeded in-memory data. An optional first argument is the port. The in-memory walkthrough is {@link InMemoryDemo}.
 */
public final class Main {
    private Main() {}

    public static void main(String[] args) throws IOException {
        AdvancedMcpServer.main(args);
    }
}
