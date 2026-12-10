# Manifestos Kubernetes — Fase 2

Recursos mínimos para subir a API da oficina no cluster provisionado por [`infra/`](../infra/) (ADR 0025).

## Conteúdo

| Arquivo | Recurso |
|---|---|
| `namespace.yaml` | Namespace `oficina` |
| `configmap.yaml` | `OAUTH2_*`, flags de notificação (sem `DB_*`) |
| `secret.yaml` | Placeholder de `DB_URL` / `DB_USERNAME` / `DB_PASSWORD` (não usar em produção) |
| `deployment.yaml` | App (imagem GHCR), probes `/actuator/health/liveness|readiness` |
| `service.yaml` | LoadBalancer na porta 80 → 8080 |
| `hpa.yaml` | HPA por **CPU e memória** (enunciado Fase 2) |

## Antes do apply

1. Preencha `configmap.yaml` com o issuer/JWKS do Keycloak do ambiente (#115).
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

A role `oficina_app` ainda não existe depois do `terraform apply` — o Job de bootstrap do `deploy.yml` a cria antes do Flyway e do rollout.

## Probes e segurança

O `SecurityConfig` libera `/actuator/health` e `/actuator/health/**` para liveness/readiness sem JWT. O teste `ActuatorHealthProbesIntegrationTest` cobre GET anônimo nesses caminhos.
