#!/usr/bin/env python3
"""Generate keycloak/coffeebeanery-realm.json: the ONE identity provider shared by the CoffeeBeanery Hot Chocolate arm and the
CoffeeBeanery Foundgine arms (cold, warm).

Same layout as the supply-chain realm (gen_realm.py): the built-in `basic` and `profile` scopes are defined explicitly (Keycloak 26
does not create them when an import defines its own clientScopes), roles are emitted in `realm_access.roles`, and one audience
(`coffeebeanery-api`) is what every arm validates. Every arm validates the same issuer, http://keycloak:8080/realms/coffeebeanery,
which compose/keycloak.yml pins through KC_HOSTNAME.
Dev only: HTTP, known passwords. Run: python3 keycloak/gen_coffeebeanery_realm.py"""

import json, os

from gen_realm import TOKEN, mapper, scope

HERE = os.path.dirname(os.path.abspath(__file__))
REALM, API_AUD, CLIENT = "coffeebeanery", "coffeebeanery-api", "coffeebeanery-bench"
ROLES = ["cb-reader"]
USERS = [  # username, realm roles
    ("bench", ["cb-reader"]),  # the load generator / harness identity
    ("mallory", []),  # authenticated, no role: for authorization vectors
]


def build():
    scopes = [
        scope(
            "basic",
            [
                mapper(
                    "sub",
                    "oidc-sub-mapper",
                    **{
                        "access.token.claim": "true",
                        "introspection.token.claim": "true",
                    },
                )
            ],
        ),
        scope(
            "profile",
            [
                mapper(
                    "username",
                    "oidc-usermodel-attribute-mapper",
                    **{
                        "user.attribute": "username",
                        "claim.name": "preferred_username",
                        "jsonType.label": "String",
                        **TOKEN,
                    },
                )
            ],
            "true",
        ),
        scope(
            "coffeebeanery-claims",
            [
                mapper(
                    "realm-access-roles",
                    "oidc-usermodel-realm-role-mapper",
                    **{
                        **TOKEN,
                        "claim.name": "realm_access.roles",
                        "multivalued": "true",
                        "jsonType.label": "String",
                    },
                )
            ],
        ),
        scope(
            "audience-coffeebeanery-api",
            [
                mapper(
                    "audience-coffeebeanery-api",
                    "oidc-audience-mapper",
                    **{**TOKEN, "included.client.audience": API_AUD},
                )
            ],
        ),
    ]
    client = {
        "clientId": CLIENT,
        "enabled": True,
        "protocol": "openid-connect",
        "publicClient": True,
        "standardFlowEnabled": False,
        "directAccessGrantsEnabled": True,
        "serviceAccountsEnabled": False,
        "fullScopeAllowed": True,
        "defaultClientScopes": [
            "basic",
            "profile",
            "coffeebeanery-claims",
            "audience-coffeebeanery-api",
        ],
    }
    api = {
        "clientId": API_AUD,
        "enabled": True,
        "protocol": "openid-connect",
        "publicClient": False,
        "bearerOnly": True,
    }
    users = [
        {
            "username": n,
            "enabled": True,
            "emailVerified": True,
            "email": f"{n}@example.test",
            "firstName": n.title(),
            "lastName": "Bench",
            "credentials": [
                {"type": "password", "value": "dev-password", "temporary": False}
            ],
            "realmRoles": roles,
        }
        for n, roles in USERS
    ]
    return {
        "realm": REALM,
        "enabled": True,
        "sslRequired": "none",
        "registrationAllowed": False,
        "accessTokenLifespan": 300,
        "clientScopes": scopes,
        "clients": [client, api],
        "roles": {"realm": [{"name": r} for r in ROLES]},
        "users": users,
    }


if __name__ == "__main__":
    out = os.path.join(HERE, "coffeebeanery-realm.json")
    with open(out, "w") as f:
        json.dump(build(), f, indent=2)
    print("wrote", out)
