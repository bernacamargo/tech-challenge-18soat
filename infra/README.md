# Infraestrutura AWS (Terraform) — Fase 2

O enunciado da Fase 2 aceita cluster Kubernetes **local ou cloud**. O time escolheu **AWS**: EKS (Kubernetes gerenciado) + RDS PostgreSQL 17, alinhado ao ADR 0025 e à imagem já publicada no GHCR.

Este diretório **só entrega o código IaC**. Não há apply automático neste ciclo; o provisionamento é manual quando houver conta e credenciais.

## Recursos criados

| Recurso | Descrição |
|---|---|
| VPC + 2 AZs | Subnets públicas (IGW) e privadas (**NAT único** — custo contínuo) |
| EKS | Control plane `1.35` + node group gerenciado (`t3.medium`, desired 2) |
| Addon `metrics-server` | Métricas de CPU/memória para o HPA dos manifests em `/k8s` |
| RDS PostgreSQL `17.12` | Instância pequena em subnet privada; SG só aceita o cluster EKS |
| IAM | Roles do control plane e dos nodes (EKS + CNI + ECR read-only) |
| Access entry (opcional) | Role OIDC do GitHub Actions (`deploy_principal_arn`) com admin no cluster |

## Pré-requisitos

- Terraform >= 1.5
- AWS CLI autenticado (`aws sts get-caller-identity`)
- Permissões para VPC, EKS, EC2, RDS, IAM e EIP/NAT
- Senha do RDS via `TF_VAR_rds_password` ou `terraform.tfvars` **local** (não versionado)

```bash
cp terraform.tfvars.example terraform.tfvars
# edite rds_password
# opcional: deploy_principal_arn = "arn:aws:iam::ACCOUNT:role/github-actions-deploy"
```

## Apply

```bash
cd infra
terraform init
terraform plan
terraform apply
```

Outputs úteis:

- `eks_cluster_name` → `aws eks update-kubeconfig --name <nome> --region <região>`
- `jdbc_url_template` → Secret do diretório `/k8s` e Jobs do `deploy.yml` (já inclui `sslmode=require`)
- `rds_address` / `rds_port` / `rds_master_username` → bootstrap da role no workflow de deploy

### Depois do apply: a role `oficina_app` ainda não existe

O RDS nasce só com o usuário master (`oficina_admin` por padrão). A aplicação e o Flyway usam a role `oficina_app` (ADR 0020). Quem roda o Terraform **não alcança** a porta 5432 (subnet privada + SG só dos nodes), então este stack **não** cria a role.

O Job de bootstrap do workflow `deploy.yml` (dentro do cluster) cria `oficina_app` e entrega o schema `public` a ela. Até esse Job rodar, a API não sobe saudável.

## Destroy (evitar custo esquecido)

NAT Gateway, EKS e RDS geram custo contínuo. Quando terminar a demo:

```bash
cd infra
terraform destroy
```

Confirme que não restam EIPs, load balancers ou volumes órfãos no console AWS.

## Relação com o restante do repo

1. `terraform apply` provisiona cluster + banco (+ metrics-server; access entry se `deploy_principal_arn` estiver preenchido).
2. Manifestos em `/k8s` sobem a aplicação (imagem `ghcr.io/bernacamargo/tech-challenge-18soat:<versão>`).
3. Workflow `deploy.yml` cria as roles `oficina_app` e `keycloak`, sobe o Keycloak no cluster, aplica migrations (Flyway) e `kubectl apply` (quando OIDC/secrets existirem).

O Keycloak não tem recurso próprio no Terraform: roda no EKS (manifestos em `/k8s`) e usa o schema `keycloak` deste RDS ([ADR 0028](../docs/adr/0028-keycloak-no-eks.md)). SMTP continua fora (variáveis `NOTIFICACOES_*` nos manifests).
