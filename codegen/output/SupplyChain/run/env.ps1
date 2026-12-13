# Generated. Dot-source it:  . ./env.ps1   (a variable you already set wins). Development credentials only.
if (-not $env:FOUNDGINE_DEFINITION_SET) { $env:FOUNDGINE_DEFINITION_SET = "SupplyChain" }
if (-not $env:FOUNDGINE_SECRET_KAFKA_BOOTSTRAP) { $env:FOUNDGINE_SECRET_KAFKA_BOOTSTRAP = "127.0.0.1:59851" }
if (-not $env:FOUNDGINE_OPERATOR_TOKEN) { $env:FOUNDGINE_OPERATOR_TOKEN = "dev-operator-token" }
if (-not $env:FOUNDGINE_TEMPORAL) { $env:FOUNDGINE_TEMPORAL = "localhost:7851" }
if (-not $env:FOUNDGINE_SECRET_PROCUREMENT_POSTGRES) { $env:FOUNDGINE_SECRET_PROCUREMENT_POSTGRES = "jdbc:postgresql://127.0.0.1:54851/procurement?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_LOGISTICS_POSTGRES) { $env:FOUNDGINE_SECRET_LOGISTICS_POSTGRES = "jdbc:postgresql://127.0.0.1:54851/logistics?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_COMPLIANCE_POSTGRES) { $env:FOUNDGINE_SECRET_COMPLIANCE_POSTGRES = "jdbc:postgresql://127.0.0.1:54851/compliance?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_SUPPLIER_HEALTH_POSTGRES) { $env:FOUNDGINE_SECRET_SUPPLIER_HEALTH_POSTGRES = "jdbc:postgresql://127.0.0.1:54851/supplier_health?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_PROCUREMENT_API) { $env:FOUNDGINE_PROCUREMENT_API = "http://localhost:4861" }
if (-not $env:FOUNDGINE_LOGISTICS_API) { $env:FOUNDGINE_LOGISTICS_API = "http://localhost:4862" }
if (-not $env:FOUNDGINE_COMPLIANCE_API) { $env:FOUNDGINE_COMPLIANCE_API = "http://localhost:4863" }
