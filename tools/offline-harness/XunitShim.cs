// ===========================================================================================
// Compiled and run on .NET 8 (584 tests, see run-semantics.sh). OFFLINE HARNESS ONLY: do not reference from a shipped csproj.
// Minimal stand-in for the xunit API used by src/csharp/tests/Foundgine.Semantics.Tests:
//   Assert: Equal, NotEqual, True, False, Null, NotNull, Same, NotSame, Single, Empty, NotEmpty,
//           Contains, DoesNotContain, Throws, ThrowsAny, IsType, All, Matches, Collection
//   Attributes: Fact, Theory, InlineData, MemberData
// ===========================================================================================
#nullable enable
using System.Collections;
using System.Text.RegularExpressions;

namespace Xunit.Sdk
{
    public class XunitException : Exception
    {
        public XunitException(string message) : base(message) { }
    }
}

namespace Xunit
{
    using Xunit.Sdk;

    [AttributeUsage(AttributeTargets.Method)]
    public class FactAttribute : Attribute
    {
        public string? Skip { get; set; }
        public string? DisplayName { get; set; }
    }

    [AttributeUsage(AttributeTargets.Method)]
    public class TheoryAttribute : FactAttribute { }

    [AttributeUsage(AttributeTargets.Method, AllowMultiple = true)]
    public class InlineDataAttribute : Attribute
    {
        public object?[] Data { get; }
        public InlineDataAttribute(params object?[]? data) => Data = data ?? new object?[] { null };
    }

    [AttributeUsage(AttributeTargets.Method, AllowMultiple = true)]
    public class MemberDataAttribute : Attribute
    {
        public string MemberName { get; }
        public object?[] Arguments { get; }
        public Type? MemberType { get; set; }
        public MemberDataAttribute(string memberName, params object?[] arguments) { MemberName = memberName; Arguments = arguments; }
    }

    public static class Assert
    {
        private static string Fmt(object? o) => o switch
        {
            null => "(null)",
            string s => "\"" + s + "\"",
            IEnumerable e => "[" + string.Join(", ", e.Cast<object?>().Select(Fmt)) + "]",
            _ => o.ToString() ?? "(null)",
        };

        private static bool SameValue(object? a, object? b)
        {
            if (ReferenceEquals(a, b)) return true;
            if (a is null || b is null) return false;
            if (a is string || b is string) return Equals(a, b);
            if (a is IEnumerable ea && b is IEnumerable eb)
            {
                var la = ea.Cast<object?>().ToList(); var lb = eb.Cast<object?>().ToList();
                if (la.Count != lb.Count) return false;
                for (var i = 0; i < la.Count; i++) if (!SameValue(la[i], lb[i])) return false;
                return true;
            }
            return Equals(a, b);
        }

        // ---- Equality ----
        public static void Equal<T>(T expected, T actual)
        {
            if (!SameValue(expected, actual))
                throw new XunitException($"Assert.Equal() Failure{Environment.NewLine}Expected: {Fmt(expected)}{Environment.NewLine}Actual:   {Fmt(actual)}");
        }
        public static void Equal<T>(IEnumerable<T>? expected, IEnumerable<T>? actual) => Equal<object?>(expected, actual);
        public static void Equal(string? expected, string? actual) => Equal<object?>(expected, actual);
        public static void Equal(string? expected, string? actual, bool ignoreCase)
        {
            if (!string.Equals(expected, actual, ignoreCase ? StringComparison.OrdinalIgnoreCase : StringComparison.Ordinal))
                throw new XunitException($"Assert.Equal() Failure{Environment.NewLine}Expected: {Fmt(expected)}{Environment.NewLine}Actual:   {Fmt(actual)}");
        }
        public static void Equal(double expected, double actual, int precision)
        {
            if (Math.Round(expected, precision) != Math.Round(actual, precision))
                throw new XunitException($"Assert.Equal() Failure (precision {precision}): expected {expected}, actual {actual}");
        }
        public static void NotEqual<T>(T expected, T actual)
        {
            if (SameValue(expected, actual)) throw new XunitException($"Assert.NotEqual() Failure: both are {Fmt(actual)}");
        }
        public static void NotEqual<T>(IEnumerable<T>? expected, IEnumerable<T>? actual) => NotEqual<object?>(expected, actual);

        // ---- Booleans / null / identity ----
        public static void True(bool? condition, string? userMessage = null)
        { if (condition != true) throw new XunitException(userMessage ?? "Assert.True() Failure: expected True"); }
        public static void False(bool? condition, string? userMessage = null)
        { if (condition != false) throw new XunitException(userMessage ?? "Assert.False() Failure: expected False"); }
        public static void Null(object? value)
        { if (value is not null) throw new XunitException($"Assert.Null() Failure: {Fmt(value)}"); }
        public static void NotNull(object? value)
        { if (value is null) throw new XunitException("Assert.NotNull() Failure"); }
        public static void Same(object? expected, object? actual)
        { if (!ReferenceEquals(expected, actual)) throw new XunitException("Assert.Same() Failure: not the same instance"); }
        public static void NotSame(object? expected, object? actual)
        { if (ReferenceEquals(expected, actual)) throw new XunitException("Assert.NotSame() Failure: same instance"); }

        // ---- Collections ----
        public static T Single<T>(IEnumerable<T> collection)
        {
            var l = collection.ToList();
            if (l.Count != 1) throw new XunitException($"Assert.Single() Failure: the collection contained {l.Count} elements instead of 1");
            return l[0];
        }
        public static T Single<T>(IEnumerable<T> collection, Predicate<T> predicate)
        {
            var l = collection.Where(x => predicate(x)).ToList();
            if (l.Count != 1) throw new XunitException($"Assert.Single() Failure: {l.Count} elements matched instead of 1");
            return l[0];
        }
        public static void Empty(IEnumerable collection)
        {
            var l = collection.Cast<object?>().ToList();
            if (l.Count != 0) throw new XunitException($"Assert.Empty() Failure: collection was not empty: {Fmt(l)}");
        }
        public static void NotEmpty(IEnumerable collection)
        { if (!collection.Cast<object?>().Any()) throw new XunitException("Assert.NotEmpty() Failure: collection was empty"); }
        public static void All<T>(IEnumerable<T> collection, Action<T> action)
        {
            var i = 0;
            foreach (var item in collection)
            {
                try { action(item); }
                catch (Exception e) { throw new XunitException($"Assert.All() Failure: item #{i}: {e.Message}"); }
                i++;
            }
        }
        public static void Collection<T>(IEnumerable<T> collection, params Action<T>[] inspectors)
        {
            var l = collection.ToList();
            if (l.Count != inspectors.Length) throw new XunitException($"Assert.Collection() Failure: {l.Count} items, {inspectors.Length} inspectors");
            for (var i = 0; i < l.Count; i++)
            {
                try { inspectors[i](l[i]); }
                catch (Exception e) { throw new XunitException($"Assert.Collection() Failure: item #{i}: {e.Message}"); }
            }
        }

        // ---- Contains / DoesNotContain ----
        public static void Contains(string expectedSubstring, string? actualString)
            => Contains(expectedSubstring, actualString, StringComparison.Ordinal);
        public static void Contains(string expectedSubstring, string? actualString, StringComparison comparison)
        {
            if (actualString is null || actualString.IndexOf(expectedSubstring, comparison) < 0)
                throw new XunitException($"Assert.Contains() Failure: substring not found{Environment.NewLine}Expected: {Fmt(expectedSubstring)}{Environment.NewLine}In:       {Fmt(actualString)}");
        }
        public static void Contains<T>(T expected, IEnumerable<T> collection)
        {
            if (!collection.Any(x => SameValue(x, expected)))
                throw new XunitException($"Assert.Contains() Failure: item not found{Environment.NewLine}Item: {Fmt(expected)}{Environment.NewLine}In:   {Fmt(collection)}");
        }
        public static void Contains<T>(IEnumerable<T> collection, Predicate<T> filter)
        { if (!collection.Any(x => filter(x))) throw new XunitException("Assert.Contains() Failure: no item matched the filter"); }
        public static void Contains<TKey, TValue>(TKey expected, IDictionary<TKey, TValue> collection)
        { if (!collection.ContainsKey(expected)) throw new XunitException($"Assert.Contains() Failure: key {Fmt(expected)} not found"); }
        public static void Contains<TKey, TValue>(TKey expected, IReadOnlyDictionary<TKey, TValue> collection)
        { if (!collection.ContainsKey(expected)) throw new XunitException($"Assert.Contains() Failure: key {Fmt(expected)} not found"); }

        public static void DoesNotContain(string expectedSubstring, string? actualString)
            => DoesNotContain(expectedSubstring, actualString, StringComparison.Ordinal);
        public static void DoesNotContain(string expectedSubstring, string? actualString, StringComparison comparison)
        {
            if (actualString is not null && actualString.IndexOf(expectedSubstring, comparison) >= 0)
                throw new XunitException($"Assert.DoesNotContain() Failure: substring found: {Fmt(expectedSubstring)} in {Fmt(actualString)}");
        }
        public static void DoesNotContain<T>(T expected, IEnumerable<T> collection)
        {
            if (collection.Any(x => SameValue(x, expected)))
                throw new XunitException($"Assert.DoesNotContain() Failure: item found: {Fmt(expected)}");
        }
        public static void DoesNotContain<T>(IEnumerable<T> collection, Predicate<T> filter)
        { if (collection.Any(x => filter(x))) throw new XunitException("Assert.DoesNotContain() Failure: an item matched the filter"); }

        // ---- Exceptions ----
        public static T Throws<T>(Action testCode) where T : Exception
        {
            try { testCode(); }
            catch (Exception e)
            {
                if (e.GetType() == typeof(T)) return (T)e;
                throw new XunitException($"Assert.Throws() Failure: expected {typeof(T).Name}, got {e.GetType().Name}: {e.Message}");
            }
            throw new XunitException($"Assert.Throws() Failure: no exception, expected {typeof(T).Name}");
        }
        public static T Throws<T>(Func<object?> testCode) where T : Exception => Throws<T>(() => { testCode(); });
        public static async Task<T> ThrowsAsync<T>(Func<Task> testCode) where T : Exception
        {
            try { await testCode(); }
            catch (Exception e)
            {
                if (e.GetType() == typeof(T)) return (T)e;
                throw new XunitException($"Assert.ThrowsAsync() Failure: expected {typeof(T).Name}, got {e.GetType().Name}: {e.Message}");
            }
            throw new XunitException($"Assert.ThrowsAsync() Failure: no exception, expected {typeof(T).Name}");
        }
        public static T ThrowsAny<T>(Action testCode) where T : Exception
        {
            try { testCode(); }
            catch (Exception e)
            {
                if (e is T t) return t;
                throw new XunitException($"Assert.ThrowsAny() Failure: expected {typeof(T).Name} or derived, got {e.GetType().Name}: {e.Message}");
            }
            throw new XunitException($"Assert.ThrowsAny() Failure: no exception, expected {typeof(T).Name}");
        }
        public static T ThrowsAny<T>(Func<object?> testCode) where T : Exception => ThrowsAny<T>(() => { testCode(); });
        public static async Task<T> ThrowsAnyAsync<T>(Func<Task> testCode) where T : Exception
        {
            try { await testCode(); }
            catch (Exception e)
            {
                if (e is T t) return t;
                throw new XunitException($"Assert.ThrowsAnyAsync() Failure: expected {typeof(T).Name} or derived, got {e.GetType().Name}: {e.Message}");
            }
            throw new XunitException($"Assert.ThrowsAnyAsync() Failure: no exception, expected {typeof(T).Name}");
        }

        // ---- Types / regex ----
        public static T IsType<T>(object? @object)
        {
            if (@object is null || @object.GetType() != typeof(T))
                throw new XunitException($"Assert.IsType() Failure: expected {typeof(T).Name}, got {@object?.GetType().Name ?? "(null)"}");
            return (T)@object;
        }
        public static void Matches(string expectedRegexPattern, string? actualString)
        {
            if (actualString is null || !Regex.IsMatch(actualString, expectedRegexPattern))
                throw new XunitException($"Assert.Matches() Failure: pattern {expectedRegexPattern} vs {Fmt(actualString)}");
        }
        public static void StartsWith(string? expectedStart, string? actualString)
        {
            if (actualString is null || expectedStart is null || !actualString.StartsWith(expectedStart, StringComparison.Ordinal))
                throw new XunitException($"Assert.StartsWith() Failure: {Fmt(actualString)} does not start with {Fmt(expectedStart)}");
        }

        public static void EndsWith(string? expectedEnd, string? actualString)
        {
            if (actualString is null || expectedEnd is null || !actualString.EndsWith(expectedEnd, StringComparison.Ordinal))
                throw new XunitException($"Assert.EndsWith() Failure: {Fmt(actualString)} does not end with {Fmt(expectedEnd)}");
        }
    }

    public static class Record
    {
        public static Exception? Exception(Action testCode) { try { testCode(); return null; } catch (Exception e) { return e; } }
        public static Exception? Exception(Func<object?> testCode) { try { testCode(); return null; } catch (Exception e) { return e; } }
        public static async Task<Exception?> ExceptionAsync(Func<Task> testCode) { try { await testCode(); return null; } catch (Exception e) { return e; } }
    }
}
