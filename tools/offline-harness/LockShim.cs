// OFFLINE HARNESS ONLY. System.Threading.Lock is .NET 9; the Runtime only uses it as `lock (_gate)`, so an object is enough on net8.
namespace System.Threading { public sealed class Lock { } }
