// Minimal stand-in for Microsoft.Extensions.DependencyInjection, used ONLY by the offline
// compile/test harness when NuGet is unreachable. Covers exactly the API surface used by
// Foundgine.Runtime (Hosting, Authorization, ControlPlane tool governance) and
// Foundgine.Semantics.Tests. Last registration wins; singleton lifetime only.
using System.Reflection;
namespace Microsoft.Extensions.DependencyInjection {
  public enum ServiceLifetime { Singleton, Scoped, Transient }
  public class ServiceDescriptor {
    public Type ServiceType { get; } public Type? ImplementationType { get; } public object? ImplementationInstance { get; } public Func<IServiceProvider, object>? ImplementationFactory { get; } public ServiceLifetime Lifetime { get; }
    public ServiceDescriptor(Type s, Type? t, object? i, Func<IServiceProvider, object>? f, ServiceLifetime l) { ServiceType = s; ImplementationType = t; ImplementationInstance = i; ImplementationFactory = f; Lifetime = l; }
    public static ServiceDescriptor Singleton<T>(Func<IServiceProvider, T> f) where T : class => new(typeof(T), null, null, p => f(p), ServiceLifetime.Singleton);
    public static ServiceDescriptor Singleton<T>(T instance) where T : class => new(typeof(T), null, instance, null, ServiceLifetime.Singleton);
    public static ServiceDescriptor Singleton<TS, TI>() where TI : class, TS where TS : class => new(typeof(TS), typeof(TI), null, null, ServiceLifetime.Singleton);
  }
  public interface IServiceCollection : IList<ServiceDescriptor> { }
  public class ServiceCollection : List<ServiceDescriptor>, IServiceCollection { }
  public static class ServiceCollectionContainerBuilderExtensions {
    public static ServiceProvider BuildServiceProvider(this IServiceCollection s) => new(s);
  }
  public sealed class ServiceProvider : IServiceProvider, IDisposable {
    readonly List<ServiceDescriptor> all; readonly Dictionary<ServiceDescriptor, object> cache = new(); readonly List<object> created = new();
    internal ServiceProvider(IEnumerable<ServiceDescriptor> d) { all = d.ToList(); }
    object Make(ServiceDescriptor d) {
      if (cache.TryGetValue(d, out var c)) return c;
      var v = d.ImplementationInstance ?? d.ImplementationFactory?.Invoke(this) ?? Construct(d.ImplementationType ?? d.ServiceType);
      cache[d] = v; created.Add(v); return v;
    }
    object Construct(Type t) {
      foreach (var ctor in t.GetConstructors(BindingFlags.Public | BindingFlags.Instance).OrderByDescending(c => c.GetParameters().Length)) {
        var ps = ctor.GetParameters(); var args = new object?[ps.Length]; var ok = true;
        for (var i = 0; i < ps.Length; i++) { var a = GetService(ps[i].ParameterType); if (a is null) { if (ps[i].HasDefaultValue) a = ps[i].DefaultValue; else if (Nullable.GetUnderlyingType(ps[i].ParameterType) != null || new NullabilityInfoContext().Create(ps[i]).WriteState == NullabilityState.Nullable) a = null; else { ok = false; break; } } args[i] = a; }
        if (ok) return ctor.Invoke(args);
      }
      throw new InvalidOperationException("Unable to resolve a constructor for " + t);
    }
    public object? GetService(Type t) {
      if (t == typeof(IServiceProvider)) return this;
      if (t.IsGenericType && t.GetGenericTypeDefinition() == typeof(IEnumerable<>)) {
        var el = t.GetGenericArguments()[0]; var list = (System.Collections.IList)Activator.CreateInstance(typeof(List<>).MakeGenericType(el))!;
        foreach (var d in all.Where(x => x.ServiceType == el)) list.Add(Make(d)); return list;
      }
      var m = all.LastOrDefault(x => x.ServiceType == t); return m is null ? null : Make(m);
    }
    public void Dispose() { foreach (var v in created.AsEnumerable().Reverse()) (v as IDisposable)?.Dispose(); }
  }
  public static class ServiceProviderServiceExtensions {
    public static T GetRequiredService<T>(this IServiceProvider p) where T : notnull => (T?)p.GetService(typeof(T)) ?? throw new InvalidOperationException("No service for type '" + typeof(T) + "' has been registered.");
    public static T? GetService<T>(this IServiceProvider p) => (T?)p.GetService(typeof(T));
    public static IEnumerable<T> GetServices<T>(this IServiceProvider p) => (IEnumerable<T>)p.GetService(typeof(IEnumerable<T>))!;
  }
  public static class ServiceCollectionServiceExtensions {
    public static IServiceCollection AddSingleton<T>(this IServiceCollection s, T instance) where T : class { s.Add(ServiceDescriptor.Singleton(instance)); return s; }
    public static IServiceCollection AddSingleton<T>(this IServiceCollection s, Func<IServiceProvider, T> f) where T : class { s.Add(ServiceDescriptor.Singleton(f)); return s; }
    public static IServiceCollection AddSingleton<T>(this IServiceCollection s) where T : class { s.Add(ServiceDescriptor.Singleton<T, T>()); return s; }
    public static IServiceCollection AddSingleton<TS, TI>(this IServiceCollection s) where TS : class where TI : class, TS { s.Add(ServiceDescriptor.Singleton<TS, TI>()); return s; }
  }
}
namespace Microsoft.Extensions.DependencyInjection.Extensions {
  public static class ServiceCollectionDescriptorExtensions {
    public static IServiceCollection Replace(this IServiceCollection s, ServiceDescriptor d) { for (var i = s.Count - 1; i >= 0; i--) if (s[i].ServiceType == d.ServiceType) s.RemoveAt(i); s.Add(d); return s; }
    public static void TryAdd(this IServiceCollection s, ServiceDescriptor d) { if (!s.Any(x => x.ServiceType == d.ServiceType)) s.Add(d); }
    public static void TryAddSingleton<T>(this IServiceCollection s) where T : class => s.TryAdd(ServiceDescriptor.Singleton<T, T>());
    public static void TryAddSingleton<TS, TI>(this IServiceCollection s) where TS : class where TI : class, TS => s.TryAdd(ServiceDescriptor.Singleton<TS, TI>());
    public static void TryAddSingleton<T>(this IServiceCollection s, Func<IServiceProvider, T> f) where T : class => s.TryAdd(ServiceDescriptor.Singleton(f));
    public static void TryAddSingleton<T>(this IServiceCollection s, T instance) where T : class => s.TryAdd(ServiceDescriptor.Singleton(instance));
  }
}
