using System;
using System.Collections.Generic;
using System.IO;
using Foundgine.Runtime.Configuration;
using Xunit;

namespace Foundgine.Configuration.Tests;

public sealed class FoundgineYamlIncludeTests
{
    private const string Head = "schemaVersion: 1\ndomain: {name: Demo, namespace: Example.Demo, version: v1}\n";

    [Fact]
    public void SplitFilesCompileToTheSameFingerprintAsOneFile()
    {
        var folder = Path.Combine(AppContext.BaseDirectory, "configuration");
        var single = FoundgineYamlConfigurationCompiler.Compile(File.ReadAllText(Path.Combine(folder, "valid", "customer-integration.yaml")));
        var split = FoundgineYamlConfigurationCompiler.CompileFile(Path.Combine(folder, "split", "customer-integration.yaml"));
        Assert.Equal(single.Fingerprint, split.Fingerprint);
    }

    [Theory]
    [InlineData("../x.yaml")]
    [InlineData("/x.yaml")]
    [InlineData("a/../x.yaml")]
    [InlineData("C:/x.yaml")]
    [InlineData("x.txt")]
    public void UnsafeIncludePathsAreRejected(string path) =>
        AssertError(new() { ["root.yaml"] = Head + $"include: ['{path}']\n" }, "Unsafe");

    [Fact]
    public void MissingRepeatedOrMisplacedContentFailsClosed()
    {
        AssertError(new() { ["root.yaml"] = Head + "include: [a.yaml]\n" }, "not found");
        AssertError(new() { ["root.yaml"] = Head + "include: [a.yaml, a.yaml]\n", ["a.yaml"] = "models: []\n" }, "more than once");
        AssertError(new() { ["root.yaml"] = Head + "include: [a.yaml]\n", ["a.yaml"] = "include: [root.yaml]\n" }, "more than once");
        AssertError(new() { ["root.yaml"] = Head + "include: [a.yaml]\n", ["a.yaml"] = "domain: {name: Other}\n" }, "only allowed in the root file");
    }

    [Theory]
    [InlineData("secrets/main-db", "main-db", true)]
    [InlineData("secrets/main-db", "man-db", false)]
    [InlineData("\"Host=db;Password=x\"", "main-db", false)]
    public void DeclaredAssetsMustSatisfyEveryConnectionReference(string reference, string target, bool valid)
    {
        var yaml = Head + $"assets: [{{id: main-db, kind: postgres, connectionStringRef: {reference}}}]\n"
            + "models:\n  - name: Customer\n    version: v1\n    properties: [{name: Id, type: uuid}]\n"
            + $"integrations:\n  - {{id: customer-v1-db, kind: db, model: 'Customer@v1', db: {{connectionRef: {target}, table: customers}}}}\n";
        var error = Record.Exception(() => FoundgineYamlConfigurationCompiler.Compile(yaml));
        if (valid) Assert.Null(error);
        else Assert.IsType<FoundgineYamlConfigurationException>(error);
    }

    private static void AssertError(Dictionary<string, string> files, string expected)
    {
        var error = Assert.Throws<FoundgineYamlConfigurationException>(() =>
            FoundgineYamlConfigurationCompiler.Compile("root.yaml", path => files.GetValueOrDefault(path)));
        Assert.Contains(expected, error.Message);
    }
}
