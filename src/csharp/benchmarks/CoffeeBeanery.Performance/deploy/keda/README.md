# CoffeeBeanery on Kubernetes with KEDA

Both CoffeeBeanery APIs scale horizontally here: the Hot Chocolate arm (`coffeebeanery-hotchocolate`, endpoint `/graphql`) and the
Foundgine arm (`coffeebeanery-foundgine`, endpoint `/graphql/warm`). Each has a Deployment, Service, PodDisruptionBudget and a
KEDA `ScaledObject` (cpu trigger at 60 percent, 2 to 10 replicas, fast scale-up, slow scale-down). KEDA creates and drives the
HorizontalPodAutoscaler.

## One Keycloak for both arms

`keycloak-config.yaml` is the single place that names the Keycloak realm. Both Deployments take `Keycloak__Authority`,
`Keycloak__Audience` and `Keycloak__RequireHttpsMetadata` from that ConfigMap through `envFrom`, so the two arms always validate
the same issuer and audience of the same Keycloak instance. Change the Authority there, never in a Deployment.

* The realm is `coffeebeanery`, audience `coffeebeanery-api`. Generate it with
  `python3 tools/foundgine-perf/keycloak/gen_coffeebeanery_realm.py` and import it into your Keycloak.
* Authority must equal the `iss` claim of the tokens, so give Keycloak a fixed hostname (`KC_HOSTNAME`) equal to the base URL used here.
* `/health` and `/health/ready` stay anonymous, so probes need no token. Only the GraphQL endpoints require a bearer token.

## Apply

```bash
# 1. KEDA (https://keda.sh) and metrics-server must be installed in the cluster.
# 2. Create the database Secret (see db-secret.example.yaml) and run CoffeeBeanery.Database once.
# 3. Replace the placeholder image names in the two *-deployment.yaml files.
kubectl apply -k src/csharp/benchmarks/CoffeeBeanery.Performance/deploy/keda
```

## Notes

* Both APIs are stateless, so no session affinity is needed. The Foundgine warm plan cache is per pod and fills independently on each replica.
* Every replica opens its own PostgreSQL connections. Keep `maxReplicaCount` times the pool size below PostgreSQL `max_connections`
  (the example connection string sets `Maximum Pool Size=20`).
* Scaling comparisons are only fair with the same limits, the same trigger and the same replica bounds on both arms, as set here.
* Not run: these manifests were validated as YAML only, not applied to a cluster.
