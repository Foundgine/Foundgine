//! Request builders for the gateway HTTP routes and a GraphQL endpoint. Mirrors `gateway.ts`.
//! Data changes only through an approval; for two-person approval use two clients with different tokens.

use serde_json::{json, Map, Value};

use crate::http::{bearer_header, encode_path_segment, join_url};
use crate::mcp::HttpRequest;

#[derive(Debug, Clone)]
pub struct GatewayRoutes {
    gateway_url: String,
    graphql_url: String,
}

impl GatewayRoutes {
    /// Paths default to `/foundgine` and `/graphql`.
    pub fn new(base_url: &str, gateway_path: Option<&str>, graphql_path: Option<&str>) -> Self {
        GatewayRoutes {
            gateway_url: join_url(base_url, gateway_path.unwrap_or("/foundgine")),
            graphql_url: join_url(base_url, graphql_path.unwrap_or("/graphql")),
        }
    }

    fn build(method: &'static str, url: String, body: Option<Value>, token: Option<&str>) -> HttpRequest {
        let mut headers = vec![("Accept".to_string(), "application/json".to_string())];
        if let Some(auth) = bearer_header(token) {
            headers.push(("Authorization".to_string(), auth));
        }
        if body.is_some() {
            headers.push(("Content-Type".to_string(), "application/json".to_string()));
        }
        HttpRequest { method, url, headers, body: body.map(|b| b.to_string()) }
    }

    fn post(&self, path: &str, body: Option<Value>, token: Option<&str>) -> HttpRequest {
        Self::build("POST", format!("{}{path}", self.gateway_url), body, token)
    }

    pub fn read_request(&self, request: Value, token: Option<&str>) -> HttpRequest {
        self.post("/read", Some(request), token)
    }

    pub fn dry_run_request(&self, operations: Value, token: Option<&str>) -> HttpRequest {
        self.post("/mutations/dry-run", Some(json!({ "operations": operations })), token)
    }

    pub fn approval_request(&self, operations: Value, token: Option<&str>) -> HttpRequest {
        self.post("/mutations/approvals", Some(json!({ "operations": operations })), token)
    }

    pub fn execute_request(&self, handle: &str, token: Option<&str>) -> HttpRequest {
        self.post(&format!("/mutations/approvals/{}/execute", encode_path_segment(handle)), None, token)
    }

    pub fn revoke_request(&self, handle: &str, token: Option<&str>) -> HttpRequest {
        let url = format!("{}/mutations/approvals/{}", self.gateway_url, encode_path_segment(handle));
        Self::build("DELETE", url, None, token)
    }

    pub fn graphql_request(&self, query: &str, variables: Option<Value>, operation_name: Option<&str>, token: Option<&str>) -> HttpRequest {
        let mut body = Map::new();
        body.insert("query".into(), json!(query));
        if let Some(v) = variables {
            body.insert("variables".into(), v);
        }
        if let Some(n) = operation_name {
            body.insert("operationName".into(), json!(n));
        }
        Self::build("POST", self.graphql_url.clone(), Some(Value::Object(body)), token)
    }
}
