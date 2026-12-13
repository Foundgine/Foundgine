using System.Text.Json.Nodes;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

/// <summary>The C# canonical IR must match the shared golden files byte for byte.</summary>
public sealed class FoundgineCanonicalIrTests
{
    [Fact]
    public void MatchesTheSharedGoldenFiles()
    {
        var corpus = Corpus();
        var cases = JsonNode.Parse(File.ReadAllText(Path.Combine(corpus, "ir", "cases.json")))!["cases"]!.AsArray();
        Assert.NotEmpty(cases);

        foreach (var item in cases)
        {
            var name = item!["name"]!.GetValue<string>();
            var source = Path.GetFullPath(Path.Combine(corpus, item["source"]!.GetValue<string>()));
            var compilation = FoundgineYamlConfigurationCompiler.CompileFile(source);
            var actual = FoundgineCanonicalIr.Compile(compilation.Document, compilation.Fingerprint) + "\n";
            var golden = File.ReadAllText(Path.Combine(corpus, "ir", name + ".ir.json")).Replace("\r\n", "\n");
            Assert.Equal(golden, actual);
        }
    }

    [Fact]
    public void SchemaVersionThreeIsRejected() =>
        Assert.Throws<FoundgineYamlConfigurationException>(() =>
            FoundgineYamlConfigurationCompiler.CompileFile(Path.Combine(Corpus(), "invalid", "unsupported-schema-version.yaml")));

    private static string Corpus()
    {
        for (var dir = new DirectoryInfo(AppContext.BaseDirectory); dir is not null; dir = dir.Parent)
        {
            var candidate = Path.Combine(dir.FullName, "src", "conformance", "configuration");
            if (File.Exists(Path.Combine(candidate, "ir", "cases.json"))) return candidate;
        }

        throw new DirectoryNotFoundException("src/conformance/configuration was not found above the test output.");
    }
}
