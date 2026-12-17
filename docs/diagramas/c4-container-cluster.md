# C4 — Container (nível 2), Fase 2: runtime no cluster EKS

Decisões: [ADR 0006](../adr/0006-keycloak-autenticacao-autorizacao.md), [ADR 0020](../adr/0020-isolamento-dados-identidade.md), [ADR 0021](../adr/0021-politica-seguranca-identidade.md), [ADR 0025](../adr/0025-aws-eks-rds.md), [ADR 0028](../adr/0028-keycloak-no-eks.md).

Mesma vista do [C4 de Container local](c4-container.md), agora para o ambiente da AWS. Os módulos
do monólito e as regras de domínio não mudam; muda o que está em volta deles:

- **Issuer e JWKS por caminhos diferentes:** a equipe pega o token no endereço público do Keycloak
  (LoadBalancer), e esse endereço é o `iss` que a API exige. A API busca as chaves pelo Service
  interno, sem sair do cluster.
- **Banco gerenciado:** os dois schemas ficam no RDS, com SSL obrigatório. As roles e as migrations
  são aplicadas por Jobs no deploy, antes da troca de imagem da API, não pela subida do compose.
- **Sem MailPit:** não há SMTP na AWS; as notificações por e-mail ficam desligadas.
- **Escala horizontal:** a API roda com 2 a 6 réplicas controladas pelo HPA; o Keycloak, com 1.

Onde cada container roda (VPC, subnets, nós, RDS) está no [C4 de Implantação](c4-implantacao-aws.md).

```mermaid
flowchart TB
    cliente["<b>Cliente</b><br/>[Pessoa]<br/>Acompanha a OS e decide o orçamento"]
    equipe["<b>Atendente, Mecânico, Administrador</b><br/>[Pessoa]<br/>Equipe da oficina, perfis do realm oficina"]

    subgraph cluster["Sistema Integrado da Oficina: cluster EKS, namespace oficina"]
        subgraph monolito["oficina: monólito Spring Boot 3.5 (Java 21), 2 a 6 pods (HPA)"]
            api["<b>API REST</b><br/>[Módulo: Spring MVC + OAuth2 Resource Server]<br/>Controllers dos contextos e<br/>cadeia de segurança stateless"]
            identidade["<b>identidadeacesso</b><br/>[Módulo: Clean Architecture]<br/>Valida o token: RS256,<br/>iss público e aud=oficina-api"]
            atendimento["<b>atendimento</b><br/>[Módulo: Clean Architecture]<br/>OS, orçamento, cliente e veículo;<br/>notificações desligadas"]
            catalogo["<b>catalogoestoque</b><br/>[Módulo: Clean Architecture]<br/>Serviços, peças, reserva e baixa de estoque"]
        end

        keycloak["<b>Keycloak 26.8.1-1</b><br/>[Container: OIDC, 1 pod]<br/>Realm oficina; KC_HOSTNAME =<br/>endereço público (LoadBalancer<br/>ou var KEYCLOAK_PUBLIC_URL)"]
    end

    subgraph banco["RDS PostgreSQL 17: banco oficina (SSL obrigatório)"]
        schemaPublic[("<b>schema public</b><br/>[Banco: role oficina_app]<br/>Tabelas da oficina, migrations Flyway")]
        schemaKeycloak[("<b>schema keycloak</b><br/>[Banco: role keycloak]<br/>Tabelas do próprio Keycloak")]
    end

    cliente -->|"consulta status e aprova orçamento<br/>HTTP, LoadBalancer oficina"| api
    equipe -->|"chama a API<br/>HTTP, Bearer JWT"| api
    equipe -->|"obtém token<br/>HTTP, LoadBalancer keycloak"| keycloak
    api -->|"autentica o Bearer"| identidade
    api -->|"executa casos de uso"| atendimento
    api -->|"executa casos de uso"| catalogo
    atendimento -->|"consulta catálogo<br/>e reserva estoque"| catalogo
    identidade -->|"busca JWKS<br/>keycloak.oficina.svc"| keycloak
    atendimento -->|"JDBC como oficina_app"| schemaPublic
    catalogo -->|"JDBC como oficina_app"| schemaPublic
    keycloak -->|"JDBC como keycloak"| schemaKeycloak

    classDef pessoa fill:#08427b,stroke:#052e56,color:#ffffff
    classDef modulo fill:#85bbf0,stroke:#5d82a8,color:#000000
    classDef container fill:#438dd5,stroke:#2e6295,color:#ffffff
    classDef banco fill:#438dd5,stroke:#2e6295,color:#ffffff
    class cliente,equipe pessoa
    class api,identidade,atendimento,catalogo modulo
    class keycloak container
    class schemaPublic,schemaKeycloak banco
    style cluster fill:none,stroke:#5d82a8,stroke-dasharray:5 5
    style monolito fill:none,stroke:#438dd5,stroke-width:3px
    style banco fill:none,stroke:#438dd5,stroke-width:2px
```

Legenda (cores do C4):

| Cor ou borda | Tipo de elemento |
|---|---|
| Azul escuro `#08427b` | Pessoa |
| Borda azul grossa | Container `oficina` (monólito Spring Boot) |
| Azul bem claro `#85bbf0` | Módulo do monólito (pacote por bounded context) |
| Azul `#438dd5` | Container do cluster (Keycloak) |
| Azul `#438dd5`, cilindro | Schema do banco `oficina` no RDS |
| Borda azul fina | Banco `oficina` (RDS PostgreSQL 17) com os dois schemas |
| Borda tracejada | Fronteira do sistema (o que roda no cluster) |

No ambiente local o Keycloak aparece como sistema externo (cinza) porque é um serviço do compose ao
lado da app. Aqui ele é um container do sistema, versionado em `k8s/` e implantado pelo mesmo
`deploy.yml` (ADR 0028).

Os Jobs de bootstrap e Flyway ficaram fora do desenho, como o `postgres-init` na Fase 1, para não
poluir; estão na tabela abaixo e no [C4 de Implantação](c4-implantacao-aws.md).

### Relações

| De | Para | Relação | Protocolo |
|---|---|---|---|
| Cliente | API REST | consulta a OS e aprova ou rejeita o orçamento (rotas públicas de `/api/acompanhamento`) | HTTP 80 pelo LoadBalancer `oficina`, sem token |
| Equipe | Keycloak | obtém o access token (client público `oficina-api`) | HTTP 80 pelo LoadBalancer `keycloak`, OIDC (password grant de demonstração) |
| Equipe | API REST | chama as rotas administrativas | HTTP 80, Bearer JWT |
| API REST | identidadeacesso | o Resource Server delega a autenticação ao caso de uso `AutenticarUsuarioAdministrativo` | chamada em processo |
| API REST | atendimento, catalogoestoque | executa os casos de uso dos controllers | chamada em processo |
| atendimento | catalogoestoque | consulta serviços e peças e reserva estoque para a OS ([ADR 0014](../adr/0014-integracao-atendimento-catalogo-estoque.md)) | chamada em processo |
| identidadeacesso | Keycloak | busca as chaves em `OAUTH2_JWK_SET_URI`; o `iss` esperado é `OAUTH2_ISSUER_URI`, o endereço público do Keycloak | HTTP interno, `keycloak.oficina.svc.cluster.local` |
| atendimento, catalogoestoque | schema `public` | lê e grava via JPA | JDBC 5432, `sslmode=require`, `oficina_app` |
| Keycloak | schema `keycloak` | persiste realm, contas e perfis; migra com o Liquibase dele | JDBC 5432, `sslmode=require`, `keycloak` |
| Jobs | banco `oficina` | o bootstrap cria as roles `oficina_app` e `keycloak` e o schema `keycloak`; o Flyway migra o schema `public` | psql e JDBC 5432, SSL |

### O que muda em relação ao local

| Aspecto | Local (Docker Compose) | AWS (EKS + RDS) |
|---|---|---|
| Issuer do token | `http://localhost:8081/realms/oficina` | `http://<LoadBalancer keycloak>/realms/oficina`, descoberto pelo `deploy.yml` ou pela var `KEYCLOAK_PUBLIC_URL` |
| JWKS | `keycloak:8080` na rede do compose (perfil `full`); `localhost:8081` com a app no host (perfil `dev`) | Service `keycloak` no namespace `oficina` |
| Banco | PostgreSQL 17 em container | RDS PostgreSQL 17.12, privado, SSL obrigatório |
| Roles e schema `keycloak` | job `postgres-init` do compose | Job de bootstrap no cluster, com o master do RDS |
| Migrations | Flyway na subida da app | Job Flyway antes da troca de imagem da API; na subida, o Flyway da app roda `migrate`, que normalmente não encontra nada pendente |
| E-mail | MailPit (SMTP 1025) | desligado (`NOTIFICACOES_HABILITADAS=false`) |
| Métricas | Prometheus e Grafana (perfil `observability`) | `metrics-server` só para o HPA |
| Réplicas da API | 1 | 2 a 6 (HPA por CPU 70% e memória 80%) |
