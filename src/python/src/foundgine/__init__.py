"""Python SDK for Foundgine (transport only). API aligned with @foundgine/typescript."""

from .client import DEFAULT_TIMEOUT, FoundgineClient, Tool, ToolResult
from .errors import (
    FoundgineAbortError,
    FoundgineError,
    FoundgineHttpError,
    FoundgineResyncRequiredError,
    FoundgineRpcError,
    FoundgineSessionExpiredError,
    FoundgineWatchTimeoutError,
)
from .gateway import GatewayClient, GraphQLClient
from .http import TokenProvider
from .mcp import DEFAULT_PROTOCOL_VERSION, McpSession
from .sse import SseEvent, SseParser
from .sync import FoundgineSyncClient, SyncGatewayClient, SyncGraphQLClient, SyncWorkflowClient
from .workflows import (
    StartAndWatch,
    WorkflowClient,
    WorkflowProcessDescription,
    WorkflowStartResult,
    WorkflowStatus,
    WorkflowStepDescription,
    WorkflowWatch,
)

__version__ = "3.4.11"

__all__ = [
    "DEFAULT_PROTOCOL_VERSION",
    "DEFAULT_TIMEOUT",
    "FoundgineAbortError",
    "FoundgineClient",
    "FoundgineError",
    "FoundgineHttpError",
    "FoundgineResyncRequiredError",
    "FoundgineRpcError",
    "FoundgineSessionExpiredError",
    "FoundgineSyncClient",
    "FoundgineWatchTimeoutError",
    "GatewayClient",
    "GraphQLClient",
    "McpSession",
    "SseEvent",
    "SseParser",
    "StartAndWatch",
    "SyncGatewayClient",
    "SyncGraphQLClient",
    "SyncWorkflowClient",
    "TokenProvider",
    "Tool",
    "ToolResult",
    "WorkflowClient",
    "WorkflowProcessDescription",
    "WorkflowStartResult",
    "WorkflowStatus",
    "WorkflowStepDescription",
    "WorkflowWatch",
    "__version__",
]
