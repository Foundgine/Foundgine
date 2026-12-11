using Testcontainers.PostgreSql;
using Xunit;

namespace Foundgine.Kafka.Tests;

/// <summary>Runs a Docker-backed (Testcontainers) test only when a Docker endpoint is configured; otherwise it is skipped.</summary>
public sealed class DockerFactAttribute : FactAttribute
{
    private static readonly Lazy<bool> Probe = new(() =>
    {
        try { _ = new PostgreSqlBuilder().WithImage("postgres:17.11-alpine").Build(); return true; }
        catch (ArgumentException) { return false; } // "Docker is either not running or misconfigured"
    });

    public static bool DockerAvailable => Probe.Value;

    public DockerFactAttribute()
    {
        if (!DockerAvailable)
            Skip = "Docker is not running or not configured (Testcontainers needs a Docker endpoint); skipping this PostgreSQL container test.";
    }
}
