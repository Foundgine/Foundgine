using System;
using System.IO;
using System.Linq;
using Foundgine.Providers.Aot.Generator;
using Microsoft.CodeAnalysis;
using Microsoft.CodeAnalysis.CSharp;
using Xunit;

namespace Foundgine.Aot.Tests;

/// <summary>
/// The authorization generator must hand Roslyn a value-equatable model, so an edit that does not change any
/// declaration skips source emission instead of regenerating on every keystroke.
/// </summary>
public sealed class AuthorizationGeneratorIncrementalityTests
{
    private const string Source = """
        using System;
        public abstract class FoundgineModel { public abstract void Configure(FoundgineModelBuilder model); }
        public sealed class FoundgineModelBuilder { }
        namespace Sample
        {
            public sealed record Actor(int CustomerId);
            public sealed record Customer(int Id);
            public sealed class ShopModel : FoundgineModel
            {
                public override void Configure(FoundgineModelBuilder model)
                {
                    model.Authorization<Actor>(auth =>
                    {
                        auth.Claim(a => a.CustomerId, "customer_id");
                        auth.Role("customer").Read<Customer>((a, c) => a.CustomerId == c.Id);
                    });
                }
            }
        }
        """;

    private static readonly MetadataReference[] References = ((string)AppContext.GetData("TRUSTED_PLATFORM_ASSEMBLIES")!)
        .Split(Path.PathSeparator)
        .Where(path => Path.GetFileName(path).StartsWith("System.", StringComparison.Ordinal) || Path.GetFileName(path) == "mscorlib.dll")
        .Select(path => (MetadataReference)MetadataReference.CreateFromFile(path))
        .ToArray();

    private static CSharpCompilation Compile(string text) => CSharpCompilation.Create(
        "IncrementalitySample", new[] { CSharpSyntaxTree.ParseText(text) }, References);

    private static GeneratorDriver NewDriver() => CSharpGeneratorDriver.Create(
        new[] { new FoundgineAuthorizationDeclarationGenerator().AsSourceGenerator() },
        driverOptions: new GeneratorDriverOptions(IncrementalGeneratorOutputKind.None, trackIncrementalGeneratorSteps: true));

    private static IncrementalStepRunReason[] OutputReasons(GeneratorDriver driver) =>
        driver.GetRunResult().Results[0].TrackedOutputSteps.Values
            .SelectMany(steps => steps).SelectMany(step => step.Outputs).Select(output => output.Reason).ToArray();

    [Fact]
    public void An_edit_that_does_not_change_a_declaration_skips_emission()
    {
        var first = Compile(Source);
        var driver = NewDriver().RunGenerators(first);
        Assert.Single(driver.GetRunResult().GeneratedTrees);
        Assert.All(OutputReasons(driver), reason => Assert.Equal(IncrementalStepRunReason.New, reason));

        var edited = first.ReplaceSyntaxTree(first.SyntaxTrees.Single(),
            CSharpSyntaxTree.ParseText(Source + "\n// unrelated edit\npublic sealed class Unrelated { public int X; }\n"));
        driver = driver.RunGenerators(edited);

        Assert.NotEmpty(OutputReasons(driver));
        Assert.All(OutputReasons(driver), reason =>
            Assert.True(reason is IncrementalStepRunReason.Cached or IncrementalStepRunReason.Unchanged, $"Emission re-ran: {reason}."));
    }

    [Fact]
    public void An_edit_that_changes_a_declaration_regenerates_the_source()
    {
        var first = Compile(Source);
        var driver = NewDriver().RunGenerators(first);
        var edited = first.ReplaceSyntaxTree(first.SyntaxTrees.Single(),
            CSharpSyntaxTree.ParseText(Source.Replace("Read<Customer>((a, c) => a.CustomerId == c.Id)", "Read<Customer>((a, c) => a.CustomerId == c.Id).Update<Customer>()")));
        driver = driver.RunGenerators(edited);

        Assert.Contains(IncrementalStepRunReason.Modified, OutputReasons(driver));
        Assert.Contains("AuthorizationOperationIr.Update", driver.GetRunResult().GeneratedTrees.Single().GetText().ToString());
    }
}
