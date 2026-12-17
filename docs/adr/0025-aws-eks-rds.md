# ADR-0025: Runtime AWS com EKS, RDS e deploy separado do release

- **Status**: Aceito
- **Data**: 2026-11-18
- **Participantes**: Grupo 117 (proposto por Bernardo Camargo)

## Contexto

A Fase 2 exige cluster Kubernetes (local ou cloud), banco, IaC em `/infra`, manifests em `/k8s` e pipeline CI/CD com deploy. A ADR 0019 já fixou a publicação da imagem no GHCR sem deploy. Precisamos escolher o runtime cloud e onde mora o deploy.

## Decisão

1. Provisionar na **AWS** via Terraform em [`infra/`](../../infra/): VPC mínima, **EKS** gerenciado (pin `1.35`, suporte padrão AWS em 2026-11-30) e **RDS PostgreSQL `17.12`** (versão menor; o major sozinho falha no apply).
2. Manter a imagem da aplicação no **GHCR** (ADR 0019); o cluster puxa `ghcr.io/bernacamargo/tech-challenge-18soat:<versão>`.
3. O workflow de **release não ganha passos de hospedagem**. O deploy fica em [`.github/workflows/deploy.yml`](../../.github/workflows/deploy.yml) (`workflow_dispatch`, Environment `aws`), autenticado por **OIDC**, com Jobs no cluster para bootstrap da role `oficina_app` e Flyway, e `kubectl apply` dos manifests de `/k8s`. O mapa do enunciado fica: `ci.yml` (build/testes) + `release.yml` (imagem) + `deploy.yml` (banco + cluster).
4. Keycloak, MailPit e observabilidade **não** entram no Terraform mínimo da Fase 2; issuer/JWKS e SMTP ficam configuráveis por ConfigMap/Secret (issue #115).
5. Addon EKS `metrics-server` no Terraform, para o HPA de `/k8s` ter métricas de CPU/memória.
6. Access entry opcional (`deploy_principal_arn`) para a role OIDC do Actions; sem ele o `kubectl` do deploy responde Unauthorized.
7. JDBC com `sslmode=require` (RDS PostgreSQL 17 força SSL). A role `oficina_app` **não** é criada no `terraform apply` (RDS privado); nasce no Job de bootstrap do deploy.

## Consequências

- Positivas: alinha ao enunciado (IaC + k8s + banco + CI/CD); reutiliza o artefato já versionado no GHCR; destroy documentado reduz risco de custo esquecido; HPA e kubectl do Actions têm o pré-requisito no IaC.
- Negativas / trade-offs aceitos: EKS + NAT têm custo não trivial; sem apply real neste ciclo até existir conta/OIDC; IdP e e-mail ficam fora do provisionamento mínimo; bootstrap da role depende do primeiro deploy.
- Alternativas consideradas e por que foram descartadas:
  - **Cluster local (kind/k3d)**: atende o PDF, mas a entrega do grupo mira cloud AWS e diagramas/HPA no ambiente alvo.
  - **EKS Fargate**: menos nodes para operar, porém menos previsível para demos de HPA com métricas de pod.
  - **Deploy dentro do `release.yml`**: acoplaria corte de versão a credenciais AWS e quebraria o contrato da ADR 0019.
  - **Criar `oficina_app` no Terraform**: o RDS está em subnet privada; o apply (laptop/Actions) não alcança a porta 5432.

## Diagramas

- [C4 de Implantação na AWS](../diagramas/c4-implantacao-aws.md): VPC, EKS, HPA e RDS.
- [C4 de Container do cluster](../diagramas/c4-container-cluster.md): o runtime da Fase 2.
