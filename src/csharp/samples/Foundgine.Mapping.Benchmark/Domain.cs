namespace Mapping.Benchmark;
// Customer, Order, OrderLine, Payment, Category, Product and Address are generated from
// codegen/input/mapping-benchmark (target `domain`). Only what the YAML cannot express is written here.
public partial class Customer { public string DisplayName => Name + " <" + Email + ">"; }
public partial class Product { public List<Category> Categories { get; set; } = []; }

// Hand-written fixtures for scenarios outside the model: projections and inheritance.
public class CustomerSummary { public int Id { get; set; } public string TenantId { get; set; } = ""; public string Name { get; set; } = ""; }
public class Vehicle { public int Id { get; set; } public string TenantId { get; set; } = ""; public string Plate { get; set; } = ""; }
public class Car : Vehicle { public int Doors { get; set; } }
public class Truck : Vehicle { public decimal PayloadKg { get; set; } }
// Equivalence fixture: separate domain and persistence classes, no inheritance between them.
public class Cust { public int Id { get; set; } public string Name { get; set; } = ""; public string Email { get; set; } = ""; }
public class CustRow { public int CustId { get; set; } public string FullName { get; set; } = ""; public string EmailAddr { get; set; } = ""; }
