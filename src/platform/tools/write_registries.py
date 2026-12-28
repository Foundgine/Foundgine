#!/usr/bin/env python3
"""Writes the baseline registries (kinds, capabilities, protocols, extensions, provider catalogue) as YAML contracts.

adapters.yaml is hand-written: every adapter points at code in this repository and is not generated.
Catalogue entries are registrations only (status: registered). A provider moves to adapter-implemented only when an
Adapter contract for it exists; the compiler enforces that, so this script cannot overstate implementation status.
"""

import re
from pathlib import Path

import yaml

ROOT = Path(__file__).resolve().parents[1] / "registries"


def doc(kind, name, spec, **meta):
    metadata = {"name": name, "version": "1.0.0"}
    metadata.update(meta)
    return {
        "apiVersion": "foundgine.io/v1",
        "kind": kind,
        "metadata": metadata,
        "spec": spec,
    }


def dump(relative, docs, header):
    path = ROOT / relative
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8") as f:
        f.write(header)
        f.write(
            yaml.safe_dump_all(docs, sort_keys=False, explicit_start=True, width=120)
        )
    return len(docs)


def slug(text):
    return re.sub(
        r"[^a-z0-9]+", "-", text.lower().replace("&", "and").replace("+", "-plus")
    ).strip("-")


# ---------------- integration kinds (spec 3.2) ----------------
KINDS = [
    (
        "database",
        "Database",
        ["IFoundgineAdapter", "IDatabaseAdapter"],
        "column",
        ["database"],
    ),
    ("api", "API", ["IFoundgineAdapter", "IApiAdapter"], "requestField", ["api"]),
    (
        "messaging",
        "Messaging",
        ["IFoundgineAdapter", "IMessageAdapter"],
        "messageField",
        ["messaging"],
    ),
    (
        "event-streaming",
        "Event Streaming",
        ["IFoundgineAdapter", "IMessageAdapter"],
        "messageField",
        ["messaging"],
    ),
    (
        "workflow",
        "Workflow",
        ["IFoundgineAdapter", "IWorkflowAdapter"],
        "modelProperty",
        ["workflow"],
    ),
    (
        "file",
        "File",
        ["IFoundgineAdapter", "IStorageAdapter"],
        "fileColumn",
        ["storage"],
    ),
    (
        "storage",
        "Storage",
        ["IFoundgineAdapter", "IStorageAdapter"],
        "objectProperty",
        ["storage"],
    ),
    (
        "search",
        "Search",
        ["IFoundgineAdapter", "ISearchAdapter"],
        "indexField",
        ["search", "grounding"],
    ),
    (
        "cache",
        "Cache",
        ["IFoundgineAdapter", "IDatabaseAdapter"],
        "column",
        ["database"],
    ),
    (
        "identity",
        "Identity",
        ["IFoundgineAdapter", "IIdentityAdapter"],
        "modelProperty",
        ["identity"],
    ),
    (
        "analytics",
        "Analytics",
        ["IFoundgineAdapter", "IAnalyticsAdapter"],
        "column",
        ["analytics", "database"],
    ),
    (
        "data-integration",
        "Data Integration",
        ["IFoundgineAdapter", "IApiAdapter"],
        "modelProperty",
        ["api"],
    ),
    (
        "ai-ml",
        "AI and Machine Learning",
        ["IFoundgineAdapter", "IAIAdapter"],
        "requestField",
        ["ai"],
    ),
    (
        "observability",
        "Observability",
        ["IFoundgineAdapter"],
        "messageField",
        ["observability"],
    ),
    (
        "communication",
        "Communication",
        ["IFoundgineAdapter", "IApiAdapter"],
        "requestField",
        ["api"],
    ),
    (
        "grounding",
        "Grounding and Knowledge Access",
        ["IFoundgineAdapter", "IGroundingAdapter"],
        "indexField",
        ["grounding", "search", "semantic"],
    ),
]

# ---------------- capabilities (spec 6) ----------------
CAPS = [
    # id, family, interface, operation, implies, securitySensitive
    ("query", "database", "IDatabaseAdapter", "query", [], False),
    ("mutation", "database", "IDatabaseAdapter", "mutate", [], False),
    ("transaction", "database", "IDatabaseAdapter", "transact", [], False),
    ("batch", "database", "IDatabaseAdapter", "batch", [], False),
    ("request", "api", "IApiAdapter", "request", [], False),
    ("paginate", "api", "IApiAdapter", "paginate", ["request"], False),
    ("publish", "messaging", "IMessageAdapter", "publish", [], False),
    ("consume", "messaging", "IMessageAdapter", "consume", [], False),
    ("acknowledge", "messaging", "IMessageAdapter", "acknowledge", [], False),
    ("dispatch", "workflow", "IWorkflowAdapter", "dispatch", [], False),
    ("monitor", "workflow", "IWorkflowAdapter", "monitor", [], False),
    ("complete", "workflow", "IWorkflowAdapter", "complete", [], False),
    ("upload", "storage", "IStorageAdapter", "upload", [], False),
    ("download", "storage", "IStorageAdapter", "download", [], False),
    ("object_metadata", "storage", "IStorageAdapter", "metadata", [], False),
    ("authenticate", "identity", "IIdentityAdapter", "authenticate", [], True),
    ("authorize", "identity", "IIdentityAdapter", "authorize", [], True),
    ("resolve_identity", "identity", "IIdentityAdapter", "resolveIdentity", [], True),
    ("index", "search", "ISearchAdapter", "index", [], False),
    ("search_query", "search", "ISearchAdapter", "query", [], False),
    ("rank", "search", "ISearchAdapter", "rank", [], False),
    (
        "lexical_search",
        "grounding",
        "ILexicalRetrievalAdapter",
        "lexicalSearch",
        [],
        False,
    ),
    (
        "vector_search",
        "grounding",
        "IVectorRetrievalAdapter",
        "vectorSearch",
        [],
        False,
    ),
    (
        "hybrid_search",
        "grounding",
        "IHybridRetrievalAdapter",
        "hybridSearch",
        ["lexical_search", "vector_search"],
        False,
    ),
    ("graph_search", "grounding", "IGraphRetrievalAdapter", "graphSearch", [], False),
    (
        "structured_query",
        "grounding",
        "IStructuredRetrievalAdapter",
        "structuredQuery",
        [],
        False,
    ),
    (
        "semantic_search",
        "grounding",
        "ISemanticRetrievalAdapter",
        "semanticSearch",
        [],
        False,
    ),
    ("aggregate", "analytics", "IAnalyticsAdapter", "aggregate", [], False),
    ("generate", "ai", "IAIAdapter", "generate", [], False),
    ("embed", "ai", "IAIAdapter", "embed", [], False),
    ("classify", "ai", "IAIAdapter", "classify", [], False),
    ("vocabulary", "semantic", "ISemanticRetrievalAdapter", "vocabulary", [], False),
    (
        "relationship_resolution",
        "semantic",
        "ISemanticRetrievalAdapter",
        "resolveRelationships",
        [],
        False,
    ),
    ("metrics", "observability", "IFoundgineAdapter", "metrics", [], False),
    ("logging", "observability", "IFoundgineAdapter", "log", [], False),
    ("tracing", "observability", "IFoundgineAdapter", "trace", [], False),
]

# ---------------- protocols (spec 5.1) ----------------
DB_T, API_T, MSG_T = (
    ["column", "vectorMetadata", "graphProperty"],
    ["requestField", "responseField"],
    ["messageField"],
)
PROTOCOLS = [
    # name, category, kinds, versions, targets, auth, capabilities
    (
        "postgresql-wire",
        "database",
        ["database", "cache", "analytics", "grounding"],
        ["3.0"],
        DB_T,
        [
            "basic",
            "client-certificate",
            "mtls",
            "aws-iam",
            "azure-managed-identity",
            "sasl-scram",
        ],
        [
            "query",
            "mutation",
            "transaction",
            "batch",
            "structured_query",
            "lexical_search",
            "vector_search",
            "graph_search",
        ],
    ),
    (
        "mysql-wire",
        "database",
        ["database", "analytics", "grounding"],
        ["10"],
        ["column"],
        ["basic", "mtls"],
        ["query", "mutation", "transaction", "batch", "structured_query"],
    ),
    (
        "tds",
        "database",
        ["database", "analytics", "grounding"],
        ["7.4", "8.0"],
        ["column"],
        ["basic", "kerberos", "azure-managed-identity"],
        ["query", "mutation", "transaction", "batch", "structured_query"],
    ),
    (
        "oracle-net",
        "database",
        ["database", "grounding"],
        ["19c", "23ai"],
        ["column"],
        ["basic", "kerberos"],
        ["query", "mutation", "transaction", "structured_query"],
    ),
    (
        "jdbc",
        "database",
        ["database", "analytics", "grounding"],
        ["4.3"],
        ["column"],
        ["basic"],
        ["query", "mutation", "transaction", "batch", "structured_query"],
    ),
    (
        "odbc",
        "database",
        ["database", "analytics"],
        ["3.8"],
        ["column"],
        ["basic"],
        ["query", "mutation", "transaction"],
    ),
    (
        "rest",
        "api",
        ["api", "data-integration", "communication", "ai-ml", "search"],
        ["1"],
        API_T,
        ["api-key", "basic", "oauth2", "oidc", "jwt", "mtls", "signed-request"],
        ["request", "paginate"],
    ),
    (
        "graphql",
        "api",
        ["api"],
        ["2021", "2025"],
        API_T,
        ["api-key", "oauth2", "oidc", "jwt"],
        ["request", "paginate"],
    ),
    (
        "grpc",
        "api",
        ["api", "ai-ml"],
        ["1"],
        API_T,
        ["mtls", "oauth2", "jwt"],
        ["request"],
    ),
    (
        "soap",
        "api",
        ["api"],
        ["1.1", "1.2"],
        API_T,
        ["basic", "client-certificate", "saml"],
        ["request"],
    ),
    (
        "odata",
        "api",
        ["api"],
        ["4.0", "4.01"],
        API_T,
        ["oauth2", "basic"],
        ["request", "paginate"],
    ),
    (
        "kafka",
        "messaging",
        ["messaging", "event-streaming"],
        ["3", "4"],
        MSG_T,
        ["sasl-scram", "mtls", "oauth2"],
        ["publish", "consume", "acknowledge"],
    ),
    (
        "amqp",
        "messaging",
        ["messaging"],
        ["0.9.1", "1.0"],
        MSG_T,
        ["basic", "mtls"],
        ["publish", "consume", "acknowledge"],
    ),
    (
        "mqtt",
        "messaging",
        ["messaging"],
        ["3.1.1", "5"],
        MSG_T,
        ["basic", "mtls"],
        ["publish", "consume"],
    ),
    (
        "nats",
        "messaging",
        ["messaging", "event-streaming"],
        ["2"],
        MSG_T,
        ["jwt", "mtls"],
        ["publish", "consume", "acknowledge"],
    ),
    (
        "jms",
        "messaging",
        ["messaging"],
        ["2.0", "3.1"],
        MSG_T,
        ["basic"],
        ["publish", "consume", "acknowledge"],
    ),
    (
        "pulsar",
        "messaging",
        ["messaging", "event-streaming"],
        ["3", "4"],
        MSG_T,
        ["jwt", "mtls", "oauth2"],
        ["publish", "consume", "acknowledge"],
    ),
    (
        "temporal",
        "workflow",
        ["workflow"],
        ["1"],
        ["modelProperty"],
        ["mtls", "api-key"],
        ["dispatch", "monitor", "complete"],
    ),
    (
        "bpmn",
        "workflow",
        ["workflow"],
        ["2.0"],
        ["modelProperty"],
        ["oauth2", "basic"],
        ["dispatch", "monitor", "complete"],
    ),
    (
        "sftp",
        "file",
        ["file"],
        ["3"],
        ["fileColumn"],
        ["ssh-key", "basic"],
        ["upload", "download", "object_metadata"],
    ),
    ("ftp", "file", ["file"], ["1"], ["fileColumn"], ["basic"], ["upload", "download"]),
    (
        "smb",
        "file",
        ["file"],
        ["3"],
        ["fileColumn"],
        ["kerberos", "basic"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "nfs",
        "file",
        ["file"],
        ["4"],
        ["fileColumn"],
        ["kerberos"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "s3",
        "storage",
        ["storage", "file"],
        ["2006-03-01"],
        ["objectProperty", "fileColumn"],
        ["aws-iam", "signed-request"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "azure-blob",
        "storage",
        ["storage", "file"],
        ["2024-11-04"],
        ["objectProperty", "fileColumn"],
        ["azure-managed-identity", "signed-request"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "gcs",
        "storage",
        ["storage", "file"],
        ["v1"],
        ["objectProperty", "fileColumn"],
        ["google-service-account"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "swift",
        "storage",
        ["storage"],
        ["1"],
        ["objectProperty"],
        ["api-key"],
        ["upload", "download", "object_metadata"],
    ),
    (
        "elasticsearch-rest",
        "search",
        ["search", "grounding"],
        ["7", "8", "9"],
        ["indexField", "vectorMetadata"],
        ["api-key", "basic", "oidc"],
        [
            "index",
            "search_query",
            "rank",
            "lexical_search",
            "vector_search",
            "hybrid_search",
        ],
    ),
    (
        "opensearch-rest",
        "search",
        ["search", "grounding"],
        ["2"],
        ["indexField", "vectorMetadata"],
        ["basic", "aws-iam", "signed-request"],
        [
            "index",
            "search_query",
            "rank",
            "lexical_search",
            "vector_search",
            "hybrid_search",
        ],
    ),
    (
        "oauth2",
        "identity",
        ["identity"],
        ["2.0", "2.1"],
        ["modelProperty"],
        ["oauth2"],
        ["authenticate", "authorize"],
    ),
    (
        "oidc",
        "identity",
        ["identity"],
        ["1.0"],
        ["modelProperty"],
        ["oidc"],
        ["authenticate", "authorize", "resolve_identity"],
    ),
    (
        "saml",
        "identity",
        ["identity"],
        ["2.0"],
        ["modelProperty"],
        ["saml"],
        ["authenticate", "resolve_identity"],
    ),
    (
        "ldap",
        "identity",
        ["identity"],
        ["3"],
        ["modelProperty"],
        ["ldap", "kerberos"],
        ["authenticate", "resolve_identity"],
    ),
    (
        "kerberos",
        "identity",
        ["identity"],
        ["5"],
        ["modelProperty"],
        ["kerberos"],
        ["authenticate"],
    ),
    (
        "websockets",
        "streaming",
        ["messaging", "api"],
        ["13"],
        MSG_T,
        ["jwt", "oauth2"],
        ["publish", "consume"],
    ),
    (
        "webhooks",
        "streaming",
        ["messaging", "api"],
        ["1"],
        MSG_T,
        ["signed-request", "api-key"],
        ["consume", "request"],
    ),
    (
        "cdc",
        "streaming",
        ["event-streaming", "data-integration"],
        ["1"],
        MSG_T,
        ["basic", "sasl-scram"],
        ["consume"],
    ),
    (
        "sparql",
        "semantic",
        ["grounding"],
        ["1.1"],
        ["graphProperty"],
        ["basic", "oauth2"],
        ["semantic_search", "vocabulary", "relationship_resolution"],
    ),
    (
        "bolt",
        "database",
        ["database", "grounding"],
        ["5"],
        ["graphProperty"],
        ["basic"],
        ["query", "mutation", "transaction", "graph_search"],
    ),
]

# ---------------- extensions (spec 8) ----------------
FORMATS = [
    "json",
    "json-schema",
    "json-lines",
    "xml",
    "yaml",
    "csv",
    "tsv",
    "avro",
    "parquet",
    "orc",
    "protobuf",
    "flatbuffers",
    "messagepack",
    "cbor",
    "bson",
    "edi-x12",
    "edifact",
    "excel",
    "pdf",
    "fixed-width",
]
AUTHS = [
    "api-key",
    "basic",
    "oauth2",
    "oidc",
    "saml",
    "jwt",
    "mtls",
    "client-certificate",
    "kerberos",
    "ldap",
    "aws-iam",
    "azure-managed-identity",
    "google-service-account",
    "workload-identity-federation",
    "signed-request",
    "sasl-scram",
    "ssh-key",
]
TRANSFORMS = [
    "unicode-normalization",
    "case-normalization",
    "datetime-conversion",
    "numeric-conversion",
    "currency-conversion",
    "unit-conversion",
    "enum-translation",
    "address-normalization",
    "telephone-normalization",
    "email-normalization",
    "identifier-translation",
    "composite-property",
    "nested-transformation",
    "lookup-mapping",
    "reference-resolution",
]
TRANSFORM_PREVIEW = {"unicode-normalization", "case-normalization", "enum-translation"}

# ---------------- provider catalogue (spec 5.2, 20 families) ----------------
FAMILIES = {
    "relational-databases": (
        "database",
        "PostgreSQL, MySQL, MariaDB, SQL Server, Oracle, SQLite, CockroachDB, "
        "YugabyteDB, Aurora, Cloud SQL, Azure SQL, Db2, SAP HANA, TiDB, SingleStore, OceanBase, "
        "Firebird, H2",
    ),
    "nosql-databases": (
        "database",
        "MongoDB, DynamoDB, Cassandra, ScyllaDB, Couchbase, CouchDB, Cosmos DB, Firestore, "
        "Bigtable, Redis, Valkey, Aerospike, ArangoDB, Neo4j, Memgraph, SurrealDB, RavenDB, "
        "FoundationDB, Fauna",
    ),
    "analytics-warehouses": (
        "analytics",
        "Snowflake, Databricks, BigQuery, Redshift, Synapse, ClickHouse, DuckDB, "
        "Druid, Pinot, Trino, Presto, Hive, Vertica, Teradata, Firebolt, StarRocks, Apache Doris",
    ),
    "cloud-platforms": (
        "api",
        "AWS, Microsoft Azure, Google Cloud, Oracle Cloud, IBM Cloud, Alibaba Cloud, Cloudflare, "
        "DigitalOcean, OVHcloud, Huawei Cloud, Kubernetes, OpenStack",
    ),
    "crm": (
        "api",
        "Salesforce, Dynamics 365, HubSpot, Zoho CRM, SAP Sales Cloud, Oracle CX, SugarCRM, Pipedrive, "
        "Freshsales, Creatio, Zendesk, Intercom, Copper, Close",
    ),
    "erp": (
        "api",
        "SAP S/4HANA, SAP Business One, SAP Business ByDesign, Oracle Fusion ERP, NetSuite, "
        "Dynamics 365 Finance, Business Central, Infor, Sage, Odoo, Epicor, IFS, Acumatica, "
        "Workday Financial Management, Unit4, JD Edwards, PeopleSoft, SYSPRO, Priority",
    ),
    "hr-workforce": (
        "api",
        "Workday HCM, SuccessFactors, Oracle HCM, UKG, ADP, BambooHR, HiBob, Rippling, Gusto, Deel, "
        "Personio, Greenhouse, Lever, Ashby, iCIMS, Cornerstone, Dayforce",
    ),
    "finance-accounting": (
        "api",
        "Xero, QuickBooks, MYOB, Sage Accounting, FreshBooks, Stripe, Adyen, PayPal, Square, "
        "Braintree, GoCardless, Plaid, Wise, Airwallex, Ramp, Brex, Expensify, Bill.com, "
        "Avalara, Vertex",
    ),
    "ecommerce": (
        "api",
        "Shopify, Shopify Plus, WooCommerce, Adobe Commerce, Magento, BigCommerce, commercetools, "
        "Salesforce Commerce Cloud, SAP Commerce Cloud, Oracle Commerce, VTEX, Wix, Squarespace, "
        "PrestaShop, Shopware, Amazon Marketplace, eBay, Etsy",
    ),
    "messaging-events": (
        "messaging",
        "Apache Kafka, Confluent Cloud, Redpanda, Pulsar, RabbitMQ, ActiveMQ, Amazon SQS, "
        "Amazon SNS, Amazon EventBridge, Amazon Kinesis, Azure Service Bus, Event Hubs, "
        "Google Pub/Sub, NATS, HiveMQ, EMQX, Solace, IBM MQ, Redis Streams",
    ),
    "workflow-orchestration": (
        "workflow",
        "Temporal, Camunda, Flowable, Zeebe, Airflow, Prefect, Dagster, "
        "Argo Workflows, Netflix Conductor, AWS Step Functions, Azure Logic Apps, "
        "Google Workflows, n8n, Activepieces, Windmill, Power Automate, Zapier, Make",
    ),
    "file-document": ("file", "Local filesystem, SFTP, FTP, FTPS, SMB, NFS"),
    "object-storage": (
        "storage",
        "Amazon S3, Azure Blob, Google Cloud Storage, Cloudflare R2, MinIO, Backblaze B2, "
        "Wasabi, DigitalOcean Spaces, Oracle Object Storage, IBM COS, OpenStack Swift, "
        "SharePoint, OneDrive, Google Drive, Dropbox, Box, Egnyte",
    ),
    "search-indexing": (
        "search",
        "Elasticsearch, OpenSearch, Solr, Algolia, Typesense, Meilisearch, Vespa, "
        "Azure AI Search, Amazon OpenSearch Service, Vertex AI Search",
    ),
    "identity-secrets": (
        "identity",
        "Microsoft Entra ID, Okta, Auth0, Keycloak, AWS IAM Identity Center, "
        "Google Cloud Identity, Ping Identity, OneLogin, ForgeRock, JumpCloud, Duo, LDAP, "
        "Active Directory, FreeIPA, Vault, CyberArk, 1Password Secrets Automation, Doppler",
    ),
    "data-integration": (
        "data-integration",
        "Fivetran, Airbyte, Meltano, dbt, Informatica, Talend, Qlik, Matillion, "
        "Hevo, Rivery, Apache NiFi, StreamSets, Estuary, Debezium, AWS DMS, "
        "Azure Data Factory, Google Dataflow",
    ),
    "business-intelligence": (
        "analytics",
        "Power BI, Tableau, Looker, Qlik Sense, Metabase, Superset, Grafana, "
        "QuickSight, ThoughtSpot, Sigma, Mode, Redash, Lightdash",
    ),
    "ai-ml-vector": (
        "ai-ml",
        "OpenAI, Azure OpenAI, Vertex AI, Bedrock, Anthropic, Cohere, Mistral, Hugging Face, "
        "NVIDIA NIM, Ollama, vLLM, MLflow, Weights & Biases, Mosaic AI, Replicate, Together AI, "
        "Groq, Pinecone, Weaviate, Qdrant, Milvus, Chroma, Zilliz",
    ),
    "observability": (
        "observability",
        "OpenTelemetry, Prometheus, Grafana, Datadog, New Relic, Dynatrace, Splunk, "
        "Elastic Observability, Sentry, Honeycomb, Jaeger, Zipkin, PagerDuty, Opsgenie",
    ),
    "communication": (
        "communication",
        "Microsoft Teams, Slack, Discord, Twilio, SendGrid, Amazon SES, Mailgun, "
        "Postmark, Exchange, Gmail, Google Workspace, Zoom, Webex, Vonage, "
        "WhatsApp Business Platform",
    ),
}
# Cloud services have their own provider identities (spec 5.2, cloud platforms).
CLOUD_SERVICES = {
    "aws": [
        "S3",
        "SQS",
        "SNS",
        "DynamoDB",
        "EventBridge",
        "Kinesis",
        "Lambda",
        "Bedrock",
    ],
    "microsoft-azure": [
        "Blob Storage",
        "Service Bus",
        "Event Hubs",
        "Cosmos DB",
        "Functions",
    ],
    "google-cloud": ["Cloud Storage", "Pub/Sub", "BigQuery", "Firestore", "Cloud Run"],
}
ALIASES = {
    "amazon-sqs": "aws-sqs",
    "amazon-sns": "aws-sns",
    "amazon-eventbridge": "aws-eventbridge",
    "amazon-kinesis": "aws-kinesis",
    "amazon-s3": "aws-s3",
    "dynamodb": "aws-dynamodb",
    "apache-kafka": "kafka",
    "sql-server": "sqlserver",
    "bedrock": "aws-bedrock",
}
SERVICE_KINDS = {
    "s3": ["storage", "file"],
    "sqs": ["messaging"],
    "sns": ["messaging"],
    "dynamodb": ["database"],
    "eventbridge": ["event-streaming", "messaging"],
    "kinesis": ["event-streaming"],
    "lambda": ["api"],
    "bedrock": ["ai-ml"],
    "blob-storage": ["storage", "file"],
    "service-bus": ["messaging"],
    "event-hubs": ["event-streaming"],
    "cosmos-db": ["database"],
    "functions": ["api"],
    "cloud-storage": ["storage", "file"],
    "pub-sub": ["messaging"],
    "bigquery": ["analytics"],
    "firestore": ["database"],
    "cloud-run": ["api"],
}
# Provider-specific protocol and capability targets. Targets are architectural intent (spec 9.7), not claims.
PROVIDER_DETAILS = {
    "postgresql": (
        ["database", "grounding", "analytics"],
        ["postgresql-wire", "jdbc", "odbc"],
        [
            "query",
            "mutation",
            "transaction",
            "batch",
            "structured_query",
            "lexical_search",
            "vector_search",
            "hybrid_search",
            "graph_search",
        ],
    ),
    "mysql": (
        ["database", "grounding"],
        ["mysql-wire", "jdbc"],
        ["query", "mutation", "transaction", "structured_query"],
    ),
    "mariadb": (
        ["database"],
        ["mysql-wire", "jdbc"],
        ["query", "mutation", "transaction"],
    ),
    "sqlserver": (
        ["database", "grounding"],
        ["tds", "jdbc", "odbc"],
        ["query", "mutation", "transaction", "structured_query"],
    ),
    "oracle": (
        ["database", "grounding"],
        ["oracle-net", "jdbc"],
        ["query", "mutation", "transaction", "structured_query"],
    ),
    "elasticsearch": (
        ["search", "grounding"],
        ["elasticsearch-rest"],
        [
            "index",
            "search_query",
            "rank",
            "lexical_search",
            "vector_search",
            "hybrid_search",
        ],
    ),
    "opensearch": (
        ["search", "grounding"],
        ["opensearch-rest"],
        [
            "index",
            "search_query",
            "rank",
            "lexical_search",
            "vector_search",
            "hybrid_search",
        ],
    ),
    "solr": (
        ["search", "grounding"],
        ["rest"],
        ["index", "search_query", "lexical_search"],
    ),
    "neo4j": (
        ["database", "grounding"],
        ["bolt"],
        ["query", "graph_search", "structured_query"],
    ),
    "memgraph": (["database", "grounding"], ["bolt"], ["query", "graph_search"]),
    "kafka": (
        ["messaging", "event-streaming"],
        ["kafka"],
        ["publish", "consume", "acknowledge"],
    ),
    "rabbitmq": (
        ["messaging"],
        ["amqp", "mqtt"],
        ["publish", "consume", "acknowledge"],
    ),
    "temporal": (["workflow"], ["temporal"], ["dispatch", "monitor", "complete"]),
    "keycloak": (
        ["identity"],
        ["oidc", "oauth2", "saml"],
        ["authenticate", "authorize", "resolve_identity"],
    ),
    "microsoft-entra-id": (
        ["identity"],
        ["oidc", "oauth2", "saml"],
        ["authenticate", "authorize", "resolve_identity"],
    ),
    "salesforce": (["api"], ["rest", "soap", "graphql"], ["request", "paginate"]),
    "redis": (
        ["cache", "database", "grounding"],
        [],
        ["query", "mutation", "vector_search"],
    ),
    "aws-s3": (["storage", "file"], ["s3"], ["upload", "download", "object_metadata"]),
    "qdrant": (["grounding"], ["rest", "grpc"], ["vector_search", "hybrid_search"]),
    "pinecone": (["grounding"], ["rest"], ["vector_search"]),
    "weaviate": (
        ["grounding"],
        ["rest", "graphql", "grpc"],
        ["vector_search", "hybrid_search"],
    ),
    "milvus": (["grounding"], ["grpc"], ["vector_search"]),
    "chroma": (["grounding"], ["rest"], ["vector_search"]),
    "zilliz": (["grounding"], ["grpc", "rest"], ["vector_search"]),
    "azure-ai-search": (
        ["search", "grounding"],
        ["rest"],
        ["index", "lexical_search", "vector_search", "hybrid_search"],
    ),
    "graphdb": (["grounding"], ["sparql"], ["semantic_search", "vocabulary"]),
    "stardog": (
        ["grounding"],
        ["sparql"],
        ["semantic_search", "vocabulary", "relationship_resolution"],
    ),
    "arangodb": (["database", "grounding"], ["rest"], ["query", "graph_search"]),
}
EXTRA_PROVIDERS = [
    ("graphdb", "GraphDB", "nosql-databases"),
    ("stardog", "Stardog", "nosql-databases"),
]
NOT_PROVIDERS = {
    "pgvector"
}  # registered as a PostgreSQL extension, not as a provider (spec 9.4 for AGE likewise)
FAMILY_DEFAULT_PROTOCOLS = {
    "api": ["rest"],
    "messaging": [],
    "workflow": [],
    "file": [],
    "storage": [],
    "search": ["rest"],
    "identity": ["oidc"],
    "data-integration": ["rest"],
    "analytics": ["jdbc"],
    "ai-ml": ["rest"],
    "observability": [],
    "communication": ["rest"],
    "database": [],
}

PREVIEW_PROVIDERS = {
    "postgresql",
    "elasticsearch",
    "temporal",
    "keycloak",
}  # backed by adapters.yaml


def build_catalogue():
    providers = {}

    def add(name, display, family, kinds, protocols, targets, parent=None):
        if name in NOT_PROVIDERS:
            return
        if name in providers:
            spec = providers[name]["spec"]
            if family != spec["family"] and family not in spec.setdefault(
                "additionalFamilies", []
            ):
                spec["additionalFamilies"].append(family)
            return
        spec = {"family": family, "integrationKinds": kinds}
        if protocols:
            spec["protocols"] = protocols
        if targets:
            spec["capabilityTargets"] = targets
        if parent:
            spec["parent"] = parent
        implemented = name in PREVIEW_PROVIDERS
        spec["status"] = "adapter-implemented" if implemented else "registered"
        spec["lifecycle"] = "preview" if implemented else "experimental"
        if implemented:
            spec["tier"] = "official"
        providers[name] = doc("Provider", name, spec, displayName=display)

    for family, (kind, names) in FAMILIES.items():
        for display in [n.strip() for n in names.split(",")]:
            name = ALIASES.get(slug(display), slug(display))
            kinds, protocols, targets = PROVIDER_DETAILS.get(
                name, ([kind], FAMILY_DEFAULT_PROTOCOLS.get(kind, []), [])
            )
            add(name, display, family, kinds, protocols, targets)
            if name in CLOUD_SERVICES:
                for service in CLOUD_SERVICES[name]:
                    child = (
                        {"microsoft-azure": "azure", "google-cloud": "gcp"}.get(
                            name, name
                        )
                        + "-"
                        + slug(service)
                    )
                    kinds2, protocols2, targets2 = PROVIDER_DETAILS.get(
                        child, (SERVICE_KINDS[slug(service)], [], [])
                    )
                    add(
                        child,
                        f"{display} {service}",
                        family,
                        kinds2,
                        protocols2,
                        targets2,
                        parent=name,
                    )
    for name, display, family in EXTRA_PROVIDERS:
        kinds, protocols, targets = PROVIDER_DETAILS[name]
        add(name, display, family, kinds, protocols, targets)
    return [providers[k] for k in sorted(providers)]


def main():
    counts = {}
    counts["kinds"] = dump(
        "integration-kinds.yaml",
        [
            doc(
                "IntegrationKind",
                k,
                {
                    "requiredInterfaces": i,
                    "defaultMappingTarget": t,
                    "capabilityFamilies": f,
                },
                displayName=d,
            )
            for k, d, i, t, f in KINDS
        ],
        "# Integration Kind Registry (spec 3.2). Generated by tools/write_registries.py.\n",
    )
    counts["capabilities"] = dump(
        "capabilities.yaml",
        [
            doc(
                "Capability",
                c.replace("_", "-"),
                {
                    "id": c,
                    "family": fam,
                    "interface": iface,
                    "operation": op,
                    **({"implies": imp} if imp else {}),
                    **({"securitySensitive": True} if sec else {}),
                    "conformanceSuite": f"{fam}-{c.replace('_', '-')}",
                },
            )
            for c, fam, iface, op, imp, sec in CAPS
        ],
        "# Capability Registry (spec 6). Generated by tools/write_registries.py.\n",
    )
    counts["protocols"] = dump(
        "protocols.yaml",
        [
            doc(
                "Protocol",
                n,
                {
                    "category": cat,
                    "integrationKinds": kinds,
                    "versions": vers,
                    "mappingTargets": tgt,
                    "authentication": auth,
                    "capabilities": caps,
                },
            )
            for n, cat, kinds, vers, tgt, auth, caps in PROTOCOLS
        ],
        "# Protocol Registry (spec 5.1). Generated by tools/write_registries.py.\n",
    )
    ext = [
        doc(
            "Extension",
            "pgvector",
            {
                "family": "provider-extension",
                "appliesTo": ["postgresql"],
                "enablesCapabilities": ["vector_search"],
                "versions": ["0.7", "0.8"],
                "lifecycle": "preview",
                "tier": "official",
            },
            displayName="pgvector",
        ),
        doc(
            "Extension",
            "postgresql-fts",
            {
                "family": "provider-extension",
                "appliesTo": ["postgresql"],
                "enablesCapabilities": ["lexical_search"],
                "versions": ["builtin"],
                "lifecycle": "experimental",
            },
            displayName="PostgreSQL full-text search",
        ),
        doc(
            "Extension",
            "apache-age",
            {
                "family": "provider-extension",
                "appliesTo": ["postgresql"],
                "enablesCapabilities": ["graph_search"],
                "versions": ["1.5"],
                "lifecycle": "experimental",
            },
            displayName="Apache AGE",
            description="Graph capability installed into PostgreSQL; registered as a PostgreSQL extension with "
            "explicit dependency metadata, not as a separate database protocol.",
        ),
        doc(
            "Extension",
            "pgvectorscale",
            {
                "family": "provider-extension",
                "appliesTo": ["postgresql"],
                "requires": ["pgvector"],
                "enablesCapabilities": ["vector_search"],
                "versions": ["0.5"],
                "lifecycle": "experimental",
            },
            displayName="pgvectorscale (needs pgvector)",
        ),
    ]
    ext += [
        doc(
            "Extension",
            f"format-{f}",
            {
                "family": "data-format",
                "lifecycle": "preview"
                if f in ("json", "yaml", "csv")
                else "experimental",
            },
        )
        for f in FORMATS
    ]
    ext += [
        doc(
            "Extension",
            a,
            {
                "family": "authentication",
                "securitySensitive": True,
                "lifecycle": "preview"
                if a in ("oauth2", "oidc", "jwt", "api-key")
                else "experimental",
            },
        )
        for a in AUTHS
    ]
    ext += [
        doc(
            "Extension",
            f"authz-{a}",
            {
                "family": "authorization",
                "securitySensitive": True,
                "lifecycle": "preview" if a == "rbac" else "experimental",
            },
        )
        for a in ("rbac", "abac", "rebac")
    ]
    ext += [
        doc(
            "Extension",
            f"transform-{t}",
            {
                "family": "transformation",
                "lifecycle": "preview" if t in TRANSFORM_PREVIEW else "experimental",
            },
        )
        for t in TRANSFORMS
    ]
    ext += [
        doc("Extension", n, {"family": fam, "lifecycle": "experimental"})
        for n, fam in (
            ("validation-data-quality", "validation"),
            ("execution-retry", "execution"),
            ("execution-batching", "execution"),
            ("execution-pooling", "execution"),
            ("execution-streaming", "execution"),
            ("observability-opentelemetry", "observability"),
            ("semantic-json-ld", "semantic"),
            ("semantic-rdf-owl", "semantic"),
            ("compiler-openapi-import", "compiler"),
            ("compiler-asyncapi-import", "compiler"),
            ("compiler-protobuf-import", "compiler"),
            ("compiler-xml-schema-import", "compiler"),
        )
    ]
    counts["extensions"] = dump(
        "extensions.yaml",
        ext,
        "# Extension Registry (spec 8). Generated by tools/write_registries.py.\n",
    )
    counts["providers"] = dump(
        "providers/catalogue.yaml",
        build_catalogue(),
        "# Provider Registry baseline catalogue (spec 5.2). Generated by tools/write_registries.py."
        "\n# Entries are registrations, not implementations (spec 5.3).\n",
    )
    print(counts)


if __name__ == "__main__":
    main()
