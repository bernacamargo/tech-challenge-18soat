# C4 — Implantação (Fase 2): cluster EKS, RDS e HPA na AWS

Decisões: [ADR 0020](../adr/0020-isolamento-dados-identidade.md), [ADR 0025](../adr/0025-aws-eks-rds.md), [ADR 0028](../adr/0028-keycloak-no-eks.md).

Mostra **onde** cada container roda na AWS. O que cada container faz e como eles conversam está no
[C4 de Container do cluster](c4-container-cluster.md). A infraestrutura sai do Terraform de
[`infra/`](../../infra/) e o que roda no cluster sai de [`k8s/`](../../k8s/), aplicado pelo workflow
[`deploy.yml`](../../.github/workflows/deploy.yml). Os valores são os defaults do Terraform
(`infra/variables.tf`).

```mermaid
flowchart TB
    cliente["<b>Cliente</b><br/>[Pessoa]<br/>Acompanha a OS e decide o orçamento"]
    equipe["<b>Atendente, Mecânico, Administrador</b><br/>[Pessoa]<br/>Equipe da oficina, perfis do realm oficina"]
    actions["<b>GitHub Actions</b><br/>[Sistema externo: deploy.yml]<br/>workflow_dispatch, Environment aws;<br/>credenciais AWS por OIDC"]

    subgraph aws["AWS: região us-east-1"]
        subgraph vpc["VPC 10.0.0.0/16, 2 zonas de disponibilidade"]
            subgraph publicas["Subnets públicas (2 AZs)"]
                direction LR
                lbApi["<b>LoadBalancer oficina</b><br/>[Load balancer da AWS, do Service LoadBalancer]<br/>porta 80 para http 8080"]
                lbKc["<b>LoadBalancer keycloak</b><br/>[Load balancer da AWS, do Service LoadBalancer]<br/>porta 80 para http 8080;<br/>endereço = issuer do token,<br/>salvo a var KEYCLOAK_PUBLIC_URL"]
                nat["<b>NAT Gateway</b><br/>[Rede]<br/>Saída dos nós para a internet"]
            end

            subgraph privadas["Subnets privadas (2 AZs)"]
                subgraph nos["Node group default: t3.medium, 1 a 3 nós (2 desejados)"]
                    subgraph ns["namespace oficina"]
                        hpa["<b>HPA oficina</b><br/>[HorizontalPodAutoscaler]<br/>min 2, max 6;<br/>CPU 70% e memória 80%"]
                        podApi["<b>oficina</b><br/>[Container: Spring Boot 3.5, Java 21]<br/>Deployment, 2 a 6 réplicas;<br/>250m/512Mi (limite 1 CPU/1Gi)"]
                        podKc["<b>Keycloak 26.8.1-1</b><br/>[Container: OIDC]<br/>Deployment, 1 réplica, Recreate;<br/>realm oficina importado"]
                        jobs["<b>Jobs de deploy</b><br/>[Container: psql 17 e Flyway 10]<br/>bootstrap das roles e migrations,<br/>antes da troca de imagem da API"]
                    end
                    metrics["<b>metrics-server</b><br/>[Add-on do EKS, namespace kube-system]<br/>CPU e memória dos pods"]
                end
                rds[("<b>Banco oficina</b><br/>[Container: PostgreSQL 17.12 no Amazon RDS]<br/>db.t4g.micro, privado; schemas public<br/>(oficina_app) e keycloak (keycloak)")]
            end
        end
        eksApi["<b>API do EKS 1.35</b><br/>[Plano de controle gerenciado]<br/>Endpoint público e privado;<br/>access entry do papel de deploy<br/>(se deploy_principal_arn informado)"]
    end

    subgraph registros["Registros de imagens"]
        direction LR
        ghcr["<b>GHCR</b><br/>[Sistema externo]<br/>Imagem da API"]
        publicos["<b>quay.io e Docker Hub</b><br/>[Sistema externo]<br/>Keycloak, postgres e Flyway"]
    end

    cliente -->|"consulta status e aprova orçamento<br/>HTTP 80, sem token"| lbApi
    equipe -->|"chama a API<br/>HTTP 80, Bearer JWT"| lbApi
    equipe -->|"obtém token<br/>HTTP 80, OIDC"| lbKc
    actions -->|"kubectl apply, Jobs e rollout<br/>HTTPS"| eksApi
    lbApi -->|"8080"| podApi
    lbKc -->|"8080"| podKc
    hpa -->|"escala 2 a 6"| podApi
    metrics -->|"CPU e memória"| hpa
    podApi -->|"busca JWKS<br/>Service interno"| podKc
    podApi -->|"JDBC 5432, SSL<br/>oficina_app"| rds
    podKc -->|"JDBC 5432, SSL<br/>keycloak"| rds
    jobs -->|"psql e JDBC 5432, SSL"| rds
    registros -.->|"imagens, HTTPS"| nat
    nat -.->|"pull das imagens"| nos

    classDef pessoa fill:#08427b,stroke:#052e56,color:#ffffff
    classDef container fill:#438dd5,stroke:#2e6295,color:#ffffff
    classDef infra fill:#ffffff,stroke:#5d82a8,color:#000000
    classDef banco fill:#438dd5,stroke:#2e6295,color:#ffffff
    classDef externo fill:#999999,stroke:#6b6b6b,color:#ffffff
    class cliente,equipe pessoa
    class podApi,podKc,jobs container
    class lbApi,lbKc,nat,hpa,metrics,eksApi infra
    class rds banco
    class actions,ghcr,publicos externo
    style registros fill:none,stroke:#999999,stroke-dasharray:5 5
    style aws fill:none,stroke:#232f3e,stroke-width:3px
    style vpc fill:none,stroke:#5d82a8,stroke-width:2px
    style publicas fill:none,stroke:#5d82a8,stroke-dasharray:5 5
    style privadas fill:none,stroke:#5d82a8,stroke-dasharray:5 5
    style nos fill:none,stroke:#438dd5,stroke-width:2px
    style ns fill:none,stroke:#438dd5,stroke-dasharray:3 3
```

Legenda (cores do C4, nível de implantação):

| Cor ou borda | Tipo de elemento |
|---|---|
| Azul escuro `#08427b` | Pessoa |
| Azul `#438dd5` | Container que roda no cluster (pods e Jobs) |
| Azul `#438dd5`, cilindro | Banco de dados (RDS) |
| Branco, borda azul `#5d82a8` | Infraestrutura (load balancer, NAT, HPA, add-on, plano de controle) |
| Cinza `#999999` | Sistema externo à AWS |
| Borda escura grossa | Conta AWS, região `us-east-1` |
| Borda `#5d82a8` média | VPC |
| Borda azul `#438dd5` média | Node group do EKS |
| Borda tracejada | Subnets, namespace `oficina` e registros de imagens |

### Nós de implantação

| Nó | O que é | Origem |
|---|---|---|
| VPC | `10.0.0.0/16`, 2 AZs, Internet Gateway para as subnets públicas; subnets públicas `/20` com tag `kubernetes.io/role/elb` e privadas `/20`; um NAT Gateway na primeira subnet pública | `infra/vpc.tf` |
| API do EKS | cluster `oficina-fase2`, versão 1.35, endpoint público e privado; o papel do deploy entra por access entry com `AmazonEKSClusterAdminPolicy` quando `deploy_principal_arn` é informado (o default vazio não cria a entrada e o `kubectl` do deploy responde Unauthorized) | `infra/eks.tf` |
| Node group `default` | `t3.medium`, mínimo 1, desejado 2, máximo 3, nas subnets privadas | `infra/eks.tf` |
| `metrics-server` | add-on gerenciado do EKS; sem ele o HPA não tem métrica | `infra/eks.tf` |
| RDS | PostgreSQL 17.12, `db.t4g.micro`, 20 GiB gp3 (autoscaling até 40 GiB), single-AZ, sem acesso público; o security group só aceita 5432 vindo do security group do cluster EKS (nós gerenciados) | `infra/rds.tf` |

### Containers no namespace `oficina`

| Container | Recurso k8s | Escala | Origem |
|---|---|---|---|
| API da oficina | Deployment `oficina` + Service `oficina` (LoadBalancer 80 → 8080) | HPA de 2 a 6 réplicas por CPU 70% e memória 80% | `k8s/deployment.yaml`, `k8s/service.yaml`, `k8s/hpa.yaml` |
| Keycloak | Deployment `keycloak` + Service `keycloak` (LoadBalancer 80 → 8080; management 9000 só para as probes) | 1 réplica, `Recreate`, cache local; 250m/768Mi (limite 1 CPU/1Gi) | `k8s/keycloak-*.yaml` |
| Bootstrap | Job `postgres:17-alpine` (psql com o master do RDS) | execução única por deploy | `deploy.yml` |
| Migrations | Job `flyway/flyway:10-alpine` com as migrations em ConfigMap | execução única por deploy | `deploy.yml` |
| Configuração | Secrets `oficina-secrets` e `keycloak-secrets`; ConfigMaps `oficina-config`, `keycloak-config`, `keycloak-realm` e `oficina-flyway-sql` (os Secrets do bootstrap são apagados no fim do Job) | não se aplica | `deploy.yml`, `k8s/*configmap.yaml` |

### Relações

| De | Para | Relação | Protocolo |
|---|---|---|---|
| Cliente | LoadBalancer `oficina` | consulta a OS e aprova ou rejeita o orçamento | HTTP 80, sem token |
| Equipe | LoadBalancer `keycloak` | obtém o access token no realm `oficina` | HTTP 80, OIDC (password grant de demonstração) |
| Equipe | LoadBalancer `oficina` | chama as rotas administrativas | HTTP 80, Bearer JWT |
| API | Keycloak | busca as chaves públicas pelo DNS interno `keycloak.oficina.svc.cluster.local`; o `iss` esperado é o endereço público do LoadBalancer do Keycloak | HTTP, dentro do cluster |
| API | RDS | lê e grava no schema `public` | JDBC 5432, `sslmode=require`, role `oficina_app` |
| Keycloak | RDS | persiste realm, contas e perfis no schema `keycloak` | JDBC 5432, `sslmode=require`, role `keycloak` |
| Jobs | RDS | o bootstrap cria as roles `oficina_app` e `keycloak` e o schema `keycloak` com o usuário master; o Flyway migra o schema `public` com o usuário da app (`DB_USERNAME`) | psql e JDBC 5432, SSL |
| metrics-server | HPA | entrega CPU e memória dos pods (Metrics API) | dentro do cluster |
| HPA | Deployment `oficina` | ajusta as réplicas entre 2 e 6 | API do Kubernetes |
| GitHub Actions | API do EKS | `aws eks update-kubeconfig`, aplica os manifestos, roda os Jobs e faz o rollout | HTTPS, credencial AWS por OIDC (`AWS_ROLE_ARN`) |
| Nós | GHCR | baixam a imagem da API na tag escolhida no `workflow_dispatch` | HTTPS, saída pelo NAT |
| Nós | quay.io e Docker Hub | baixam as imagens do Keycloak, do postgres (bootstrap) e do Flyway | HTTPS, saída pelo NAT |

Notas:

- **Ordem do deploy** (`deploy.yml`): endereço público do Keycloak → Secrets e manifestos →
  bootstrap das roles → Keycloak (realm e rollout) → Flyway → imagem e rollout da API. O passo de
  manifestos já aplica o `deployment.yaml` (imagem fixa `0.1.0`); a tag escolhida só entra no
  `set image` do fim, depois dos Jobs.
- **Console do Keycloak exposto:** o mesmo LoadBalancer público serve o console de administração;
  é um risco aceito na demonstração (ADR 0028).
- **Sem TLS:** os LoadBalancers expõem HTTP porque não há domínio nem certificado; por isso o realm
  sobe com `sslRequired=none` quando a URL é `http://` (ADR 0028).
- **Sem e-mail na AWS:** não há MailPit nem relay SMTP; `NOTIFICACOES_HABILITADAS=false` no
  ConfigMap da API.
- **Sem Prometheus e Grafana na AWS:** a vista de [Observabilidade](c4-container-observabilidade.md)
  continua valendo só para o ambiente local.
