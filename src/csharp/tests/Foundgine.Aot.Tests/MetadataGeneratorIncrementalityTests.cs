using System;
using System.IO;
using System.Linq;
using Foundgine.Providers.Aot.Generator;
using Microsoft.CodeAnalysis;
using Microsoft.CodeAnalysis.CSharp;
using Xunit;

namespace Foundgine.Aot.Tests;

/// <summary>
/// The metadata generator reads live symbols, so it emits inside a pipeline step and hands the output step plain
/// values. An edit that changes nothing observable must therefore leave the generated source untouched.
/// </summary>
public sealed class MetadataGeneratorIncrementalityTests
{
    private const string Source = """
        using System;
        namespace Foundgine.Providers.Aot
        {
            [AttributeUsage(AttributeTargets.Class)]
            public sealed class FoundgineEntityAttribute : Attribute
            {
                public FoundgineEntityAttribute(string? name = null) => Name = name;
                public string? Name { get; init; }
                public string? StorageName { get; init; }
                public ulong Id { get; init; }
            }

            [AttributeUsage(AttributeTargets.Property)]
            public sealed class FoundgineFieldAttribute : Attribute
            {
                public string? Name { get; init; }
                public string? StorageName { get; init; }
                public ulong Id { get; init; }
                public bool IsPrimaryKey { get; init; }
            }
        }
        namespace Sample
        {
            using Foundgine.Providers.Aot;

            [FoundgineEntity(Id = 1, StorageName = "customers")]
            public sealed class Customer
            {
                [FoundgineField(Id = 1, StorageName = "id", IsPrimaryKey = true)]
                public int Id { get; init; }
            }
        }
        """;

    private static readonly MetadataReference[] References = ((string)AppContext.GetData("TRUSTED_PLATFORM_ASSEMBLIES")!)
        .Split(Path.PathSeparator)
        .Where(path => Path.GetFileName(path).StartsWith("System.", StringComparison.Ordinal) || Path.GetFileName(path) == "mscorlib.dll")
        .Select(path => (MetadataReference)MetadataReference.CreateFromFile(path))
        .ToArray();

    private static CSharpCompilation Compile(string text) => CSharpCompilation.Create(
        "MetadataIncrementalitySample", new[] { CSharpSyntaxTree.ParseText(text) }, References);

    private static GeneratorDriver NewDriver() => CSharpGeneratorDriver.Create(
        new[] { new FoundgineMetadataGenerator().AsSourceGenerator() },
        driverOptions: new GeneratorDriverOptions(IncrementalGeneratorOutputKind.None, trackIncrementalGeneratorSteps: true));

    private static IncrementalStepRunReason[] OutputReasons(GeneratorDriver driver) =>
        driver.GetRunResult().Results[0].TrackedOutputSteps.Values
            .SelectMany(steps => steps).SelectMany(step => step.Outputs).Select(output => output.Reason).ToArray();

    [Fact]
    public void An_unrelated_edit_does_not_regenerate_the_metadata_source()
    {
        var first = Compile(Source);
        var driver = NewDriver().RunGenerators(first);
        Assert.Single(driver.GetRunResult().GeneratedTrees);

        var edited = first.ReplaceSyntaxTree(first.SyntaxTrees.Single(),
            CSharpSyntaxTree.ParseText(Source + "\n// unrelated edit\npublic sealed class Unrelated { public int X; }\n"));
        driver = driver.RunGenerators(edited);

        Assert.NotEmpty(OutputReasons(driver));
        Assert.All(OutputReasons(driver), reason =>
            Assert.True(reason is IncrementalStepRunReason.Cached or IncrementalStepRunReason.Unchanged, $"Output re-ran: {reason}."));
    }

    [Fact]
    public void A_changed_declaration_regenerates_the_metadata_source()
    {
        var first = Compile(Source);
        var driver = NewDriver().RunGenerators(first);
        var edited = first.ReplaceSyntaxTree(first.SyntaxTrees.Single(),
            CSharpSyntaxTree.ParseText(Source.Replace("customers", "customers_v2")));
        driver = driver.RunGenerators(edited);

        Assert.Contains(IncrementalStepRunReason.Modified, OutputReasons(driver));
        Assert.Contains("customers_v2", driver.GetRunResult().GeneratedTrees.Single().GetText().ToString());
    }
}
