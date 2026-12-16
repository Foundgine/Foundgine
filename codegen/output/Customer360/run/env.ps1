# Generated. Dot-source it:  . ./env.ps1   (a variable you already set wins). Development credentials only.
if (-not $env:FOUNDGINE_DEFINITION_SET) { $env:FOUNDGINE_DEFINITION_SET = "Customer360" }
if (-not $env:FOUNDGINE_SECRET_KAFKA_BOOTSTRAP) { $env:FOUNDGINE_SECRET_KAFKA_BOOTSTRAP = "127.0.0.1:59801" }
if (-not $env:FOUNDGINE_OPERATOR_TOKEN) { $env:FOUNDGINE_OPERATOR_TOKEN = "dev-operator-token" }
if (-not $env:FOUNDGINE_TEMPORAL) { $env:FOUNDGINE_TEMPORAL = "localhost:7801" }
if (-not $env:FOUNDGINE_SECRET_CRM_POSTGRES) { $env:FOUNDGINE_SECRET_CRM_POSTGRES = "jdbc:postgresql://127.0.0.1:54801/crm?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_FINANCE_POSTGRES) { $env:FOUNDGINE_SECRET_FINANCE_POSTGRES = "jdbc:postgresql://127.0.0.1:54801/finance?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_COMMERCE_POSTGRES) { $env:FOUNDGINE_SECRET_COMMERCE_POSTGRES = "jdbc:postgresql://127.0.0.1:54801/commerce?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_SUPPORT_POSTGRES) { $env:FOUNDGINE_SECRET_SUPPORT_POSTGRES = "jdbc:postgresql://127.0.0.1:54801/support?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_SECRET_CUSTOMER_HEALTH_POSTGRES) { $env:FOUNDGINE_SECRET_CUSTOMER_HEALTH_POSTGRES = "jdbc:postgresql://127.0.0.1:54801/customer_health?user=foundgine&password=foundgine" }
if (-not $env:FOUNDGINE_CRM_API) { $env:FOUNDGINE_CRM_API = "http://localhost:4811" }
if (-not $env:FOUNDGINE_FINANCE_API) { $env:FOUNDGINE_FINANCE_API = "http://localhost:4812" }
if (-not $env:FOUNDGINE_COMMERCE_API) { $env:FOUNDGINE_COMMERCE_API = "http://localhost:4814" }
if (-not $env:FOUNDGINE_SUPPORT_API) { $env:FOUNDGINE_SUPPORT_API = "http://localhost:4813" }
