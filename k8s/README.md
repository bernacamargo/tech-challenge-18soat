# Manifestos Kubernetes — Fase 2

Recursos mínimos para subir a API da oficina no cluster provisionado por [`infra/`](../infra/) (ADR 0025).

## Conteúdo

| Arquivo | Recurso |
|---|---|
| `namespace.yaml` | Namespace `oficina` |
| `configmap.yaml` | `OAUTH2_*` (issuer com placeholder `KEYCLOAK_PUBLIC_URL`, JWKS interno), flags de notificação (sem `DB_*`) |
| `secret.yaml` | Placeholder de `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` (não usar em produção) |
| `deployment.yaml` | App (imagem GHCR), probes `/actuator/health/liveness|readiness` |
| `service.yaml` | LoadBalancer na porta 80 → 8080 |
| `hpa.yaml` | HPA por **CPU e memória** (enunciado Fase 2) |
| `keycloak-configmap.yaml` | `KC_HOSTNAME` (placeholder `KEYCLOAK_PUBLIC_URL`), schema/role `keycloak`, pool de conexões |
| `keycloak-deployment.yaml` | Keycloak `26.8.1-1` em modo `start --import-realm`, 1 réplica, probes na porta 9000 |
| `keycloak-service.yaml` | LoadBalancer na porta 80 → 8080 (endereço público = issuer) |

O Keycloak roda no cluster e usa o schema `keycloak` do mesmo RDS ([ADR 0028](../docs/adr/0028-keycloak-no-eks.md)). Os Secrets `keycloak-secrets` e o ConfigMap `keycloak-realm` não ficam no Git: o `deploy.yml` cria os dois (o realm sai de `keycloak/realm-oficina.json`).

## Antes do apply

1. Issuer: `configmap.yaml` e `keycloak-configmap.yaml` usam o placeholder `KEYCLOAK_PUBLIC_URL`, trocado pelo endereço público do Keycloak (esquema + host, sem barra final). O `deploy.yml` faz isso sozinho; no apply manual, veja [Keycloak no apply manual](#keycloak-no-apply-manual).
2. Crie o Secret real (não use `CHANGE_ME`). `DB_URL` vem do `terraform output jdbc_url_template` (já com `sslmode=require`):

```bash
JDBC=$(cd infra && terraform output -raw jdbc_url_template)
kubectl -n oficina create secret generic oficina-secrets \
  --from-literal=DB_URL="$JDBC" \
  --from-literal=DB_USERNAME=oficina_app \
  --from-literal=DB_PASSWORD='...' \
  --dry-run=client -o yaml | kubectl apply -f -
```

3. Ajuste a tag da imagem em `deployment.yaml` (ou deixe o `deploy.yml` fazer `kubectl set image`).
4. Confirme que o addon `metrics-server` do Terraform está ativo — sem ele o HPA sobe e fica `FailedGetResourceMetric`.

## Apply

```bash
aws eks update-kubeconfig --name <eks_cluster_name> --region <aws_region>
# Namespace e demais recursos; o Secret real já deve existir (passo 2).
kubectl apply -f k8s/namespace.yaml -f k8s/configmap.yaml \
  -f k8s/deployment.yaml -f k8s/service.yaml -f k8s/hpa.yaml
kubectl -n oficina get pods,svc,hpa
```

O `deploy.yml` aplica os mesmos YAML (exceto `secret.yaml`) e sobrescreve o Secret a partir do Environment `aws`. Aplicar `k8s/secret.yaml` do Git em produção volta a senha para `CHANGE_ME`.

As roles `oficina_app` e `keycloak` ainda não existem depois do `terraform apply` — o Job de bootstrap do `deploy.yml` cria as duas (e o schema `keycloak`) antes do Keycloak, do Flyway e do rollout.

## Keycloak no apply manual

O `deploy.yml` faz estes passos sozinho. À mão, com as roles já criadas pelo bootstrap:

```bash
kubectl apply -f k8s/namespace.yaml -f k8s/keycloak-service.yaml
HOST=$(kubectl -n oficina get svc keycloak -o jsonpath='{.status.loadBalancer.ingress[0].hostname}')
KEYCLOAK_URL="http://$HOST"   # ou https://seu-dominio, se houver DNS/TLS

kubectl -n oficina create secret generic keycloak-secrets \
  --from-literal=KC_DB_URL="$JDBC" \
  --from-literal=KC_DB_PASSWORD='...' \
  --from-literal=KC_BOOTSTRAP_ADMIN_USERNAME=admin \
  --from-literal=KC_BOOTSTRAP_ADMIN_PASSWORD='...' \
  --dry-run=client -o yaml | kubectl apply -f -
# Em HTTP o realm precisa de sslRequired=none (ADR 0028); em HTTPS use o arquivo como está.
jq '.sslRequired = "none"' keycloak/realm-oficina.json > /tmp/realm-oficina.json
kubectl -n oficina create configmap keycloak-realm \
  --from-file=realm-oficina.json=/tmp/realm-oficina.json --dry-run=client -o yaml | kubectl apply -f -

sed "s|KEYCLOAK_PUBLIC_URL|$KEYCLOAK_URL|g" k8s/keycloak-configmap.yaml | kubectl apply -f -
sed "s|KEYCLOAK_PUBLIC_URL|$KEYCLOAK_URL|g" k8s/configmap.yaml | kubectl apply -f -
kubectl apply -f k8s/keycloak-deployment.yaml
kubectl -n oficina rollout status deployment/keycloak --timeout=900s
```

Conferência (o `issuer` precisa ser igual ao `OAUTH2_ISSUER_URI` da API):

```bash
curl -s "$KEYCLOAK_URL/realms/oficina/.well-known/openid-configuration" | jq -r .issuer
kubectl -n oficina get configmap oficina-config -o jsonpath='{.data.OAUTH2_ISSUER_URI}'
```

O token sai de `$KEYCLOAK_URL/realms/oficina/protocol/openid-connect/token`, com os mesmos usuários de demonstração do README; o Swagger da API mostra essa URL na descrição do Authorize. Se o Service `keycloak` for recriado, o hostname do LoadBalancer muda: repita os `sed` e reinicie Keycloak e API (`kubectl -n oficina rollout restart deployment/keycloak deployment/oficina`); o `deploy.yml` detecta e faz isso sozinho.

Desvios aceitos para a demonstração (HTTP sem TLS, console de administração no endereço público, uma réplica) estão no [ADR 0028](../docs/adr/0028-keycloak-no-eks.md).

## Probes e segurança

O `SecurityConfig` libera `/actuator/health` e `/actuator/health/**` para liveness/readiness sem JWT. O teste `ActuatorHealthProbesIntegrationTest` cobre GET anônimo nesses caminhos.
