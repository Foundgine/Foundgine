// ===========================================================================================
// Compiled and run on .NET 8 via run-semantics.sh. OFFLINE HARNESS ONLY.
// Tiny xunit-style runner. Usage:  dotnet <harness>.dll [substringFilter]
// Discovers [Fact]/[Theory] in the executing assembly (test sources are compiled into it),
// one fresh instance per test case, IDisposable honoured, Task-returning tests awaited.
// Exit code 0 = all passed, 1 = failures, 2 = nothing ran.
// ===========================================================================================
#nullable enable
using System.Diagnostics;
using System.Reflection;
using Xunit;

internal static class HarnessMain
{
    private static int Main(string[] args)
    {
        var filter = args.Length > 0 ? args[0] : null;
        int passed = 0, failed = 0, skipped = 0;
        var failures = new List<string>();
        var clock = Stopwatch.StartNew();

        const BindingFlags All = BindingFlags.Public | BindingFlags.NonPublic | BindingFlags.Static | BindingFlags.Instance | BindingFlags.FlattenHierarchy;

        foreach (var type in Assembly.GetExecutingAssembly().GetTypes().Where(t => t.IsClass && !t.IsAbstract).OrderBy(t => t.FullName, StringComparer.Ordinal))
        {
            foreach (var method in type.GetMethods(BindingFlags.Public | BindingFlags.Instance | BindingFlags.Static | BindingFlags.DeclaredOnly).OrderBy(m => m.Name, StringComparer.Ordinal))
            {
                var fact = method.GetCustomAttribute<FactAttribute>();
                if (fact is null) continue;

                var rows = new List<object?[]>();
                if (fact is TheoryAttribute)
                {
                    foreach (var inline in method.GetCustomAttributes<InlineDataAttribute>()) rows.Add(inline.Data);
                    foreach (var md in method.GetCustomAttributes<MemberDataAttribute>())
                    {
                        var owner = md.MemberType ?? type;
                        object? source = owner.GetProperty(md.MemberName, All)?.GetValue(null)
                                         ?? owner.GetField(md.MemberName, All)?.GetValue(null)
                                         ?? owner.GetMethod(md.MemberName, All)?.Invoke(null, md.Arguments);
                        if (source is null) { failed++; failures.Add($"{type.Name}.{method.Name}: MemberData source '{md.MemberName}' not found"); continue; }
                        foreach (var row in (System.Collections.IEnumerable)source) rows.Add((object?[])row);
                    }
                    if (rows.Count == 0) { failed++; failures.Add($"{type.Name}.{method.Name}: theory has no data"); continue; }
                }
                else rows.Add(Array.Empty<object?>());

                foreach (var row in rows)
                {
                    var name = $"{type.FullName}.{method.Name}" + (row.Length > 0 ? "(" + string.Join(", ", row.Select(d => d?.ToString())) + ")" : "");
                    if (filter is not null && !name.Contains(filter, StringComparison.Ordinal)) continue;
                    if (fact.Skip is not null) { skipped++; continue; }

                    object? instance = null;
                    try
                    {
                        instance = method.IsStatic ? null : Activator.CreateInstance(type, nonPublic: true);
                        var ps = method.GetParameters();
                        var args2 = new object?[ps.Length];
                        for (var i = 0; i < ps.Length; i++)
                        {
                            var v = i < row.Length ? row[i] : null;
                            var target = Nullable.GetUnderlyingType(ps[i].ParameterType) ?? ps[i].ParameterType;
                            args2[i] = v is not null && !target.IsInstanceOfType(v) && v is IConvertible
                                ? Convert.ChangeType(v, target, System.Globalization.CultureInfo.InvariantCulture) : v;
                        }
                        var result = method.Invoke(instance, args2);
                        if (result is Task task) task.GetAwaiter().GetResult();
                        passed++;
                    }
                    catch (Exception ex)
                    {
                        var inner = ex is TargetInvocationException { InnerException: not null } t ? t.InnerException! : ex;
                        failed++;
                        failures.Add($"FAIL {name}{Environment.NewLine}  {inner.GetType().Name}: {inner.Message.ReplaceLineEndings(Environment.NewLine + "  ")}");
                    }
                    finally { (instance as IDisposable)?.Dispose(); }
                }
            }
        }

        foreach (var f in failures) Console.Error.WriteLine(f);
        Console.WriteLine($"Passed: {passed}  Failed: {failed}  Skipped: {skipped}  ({clock.Elapsed.TotalSeconds:F1}s)");
        return failed > 0 ? 1 : passed == 0 ? 2 : 0;
    }
}
