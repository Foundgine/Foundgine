# Secure agent sample (Python)

A small remote-agent example for a Foundgine host. It demonstrates capability discovery,
server-authorized semantic reads, per-request bearer-token resolution, and safe handling
of tool-level errors.

## Run

From this directory:

```sh
python -m venv .venv
. .venv/bin/activate                 # Windows: .venv\\Scripts\\activate
pip install -e ../../
export FOUNDGINE_BASE_URL=https://your-foundgine-host.example
export FOUNDGINE_TOKEN='your-user-token'
export FOUNDGINE_ROOT_ENTITY=Customer
export FOUNDGINE_SELECT_FIELD=Name
python secure_agent.py
```

The entity and field defaults are illustrative. Set them to values exposed by your host's
`foundgine_capabilities` contract. The sample performs a read only; it does not attempt
to approve or execute a mutation.

## Security notes

- Use a short-lived token issued for the actual caller; never put a privileged service token
  in an agent prompt or source control.
- The SDK sends the token on each request. The host remains authoritative for identity,
  tenant, capability and row-level authorization.
- Capability discovery is informational, not an authorization grant. The server must
  authorize every execution independently.
- `is_error` is a tool result, distinct from transport/protocol exceptions.
