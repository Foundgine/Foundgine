using System.Text.Json.Nodes;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

/// <summary>The shared platform corpus, run against C# the same way the Java and Python implementations run it.</summary>
public sealed class FoundgineYamlPlatformConformanceTests
{
    [Fact]
    public void Platform_corpus_matches_the_shared_manifest()
    {
        var root = Path.Combine(AppContext.BaseDirectory, "configuration", "platform");
        var fixtures = JsonNode.Parse(File.ReadAllText(Path.Combine(root, "fixture-manifest.json")))!["fixtures"]!.AsArray();
        Assert.True(fixtures.Count >= 25, "platform corpus is unexpectedly small");

        foreach (var fixture in fixtures)
        {
            var path = fixture!["path"]!.GetValue<string>();
            var yaml = File.ReadAllText(Path.Combine(root, path));
            var schemaValid = fixture["schema"]!.GetValue<string>() == "valid";
            if (schemaValid && fixture["semantic"]!.GetValue<string>() == "valid")
            {
                var compilation = FoundgineYamlConfigurationCompiler.Compile(yaml);
                if (fixture["canonicalFingerprint"] is { } fingerprint)
                    Assert.Equal(fingerprint.GetValue<string>(), compilation.Fingerprint);
                continue;
            }

            var failure = Assert.Throws<FoundgineYamlConfigurationException>(() => FoundgineYamlConfigurationCompiler.Compile(yaml));
            if (schemaValid && fixture["reason"] is { } reason)
                Assert.Contains(failure.Errors, e => e.StartsWith($"[{reason.GetValue<string>()}] ", StringComparison.Ordinal));
        }
    }
}
