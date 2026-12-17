# ADR-0028: Keycloak no EKS com o schema `keycloak` do RDS

- **Status**: Proposto
- **Data**: 2026-12-10
- **Participantes**: Grupo 117 (proposto por Caio Crevelaro, issue #115)
- **Complementa**: [ADR 0006](0006-keycloak-autenticacao-autorizacao.md), [ADR 0020](0020-isolamento-dados-identidade.md), [ADR 0021](0021-politica-seguranca-identidade.md) e [ADR 0025](0025-aws-eks-rds.md) (item 4)

## Contexto

A API valida o access token do Keycloak comparando o claim `iss` com `OAUTH2_ISSUER_URI` e buscando as chaves em `OAUTH2_JWK_SET_URI` (ADR 0019). Na Fase 1 os dois apontam para o Keycloak do compose (`http://localhost:8081`). O ADR 0025 deixou o Keycloak fora do Terraform mínimo da Fase 2, e o `k8s/configmap.yaml` tinha só um placeholder (`keycloak.example.local`): no EKS nenhum token seria aceito e toda rota administrativa responderia 401.

O Keycloak precisa estar no ar no ambiente AWS, com um endereço público estável (o cliente pede o token por fora do cluster e esse endereço vira o `iss`) e acessível pelos pods da API (JWKS).

## Decisão

Rodar o Keycloak **dentro do EKS**, no namespace `oficina`, usando o **mesmo RDS** no schema `keycloak` com a role `keycloak`, repetindo no cluster o desenho do compose (ADR 0020).

1. **Manifestos** em `k8s/`: `keycloak-deployment.yaml` (imagem `quay.io/keycloak/keycloak:26.8.1-1`, `start --import-realm`, 1 réplica, `Recreate`, cache local, probes na porta de management 9000), `keycloak-service.yaml` (`LoadBalancer` 80 → 8080) e `keycloak-configmap.yaml`. Segredos (`KC_DB_URL`, `KC_DB_PASSWORD`, admin de bootstrap) só no Secret `keycloak-secrets`, criado pelo `deploy.yml` a partir do Environment `aws`.
2. **Realm**: fonte única continua `keycloak/realm-oficina.json`. O `deploy.yml` gera o ConfigMap `keycloak-realm` a partir dele; o import só acontece na primeira subida.
3. **Issuer e JWKS**:
   - o endereço público é a var `KEYCLOAK_PUBLIC_URL` do Environment `aws` (quando o time tiver DNS/HTTPS) ou, se vazia, `http://<hostname do LoadBalancer>`, lido pelo `deploy.yml` depois de aplicar o Service;
   - esse endereço entra no `KC_HOSTNAME` do Keycloak e no `OAUTH2_ISSUER_URI` da API pelo mesmo placeholder (`KEYCLOAK_PUBLIC_URL`), então os dois não divergem;
   - o JWKS usa o DNS interno (`http://keycloak.oficina.svc.cluster.local/...`), como o compose faz com `keycloak:8080`;
   - se o endereço mudar entre deploys, o workflow reinicia Keycloak e API.
4. **Bootstrap do banco**: o Job de bootstrap passa a criar também a role e o schema `keycloak` e revoga o `public` de `PUBLIC`, com o mesmo isolamento do `keycloak/postgres-init.sql`. O SQL foi ajustado para o master do RDS, que não é superusuário: as roles nascem sem citar `NOSUPERUSER`/`NOREPLICATION`/`NOBYPASSRLS` (só superusuário pode citá-los) e o master recebe `SET ROLE` nas roles antes de transferir schemas (exigência do PostgreSQL 16+). Sem esses ajustes o bootstrap anterior falhava no RDS.
5. **Swagger**: a URL do token na descrição do esquema Bearer deriva do issuer configurado, sem `localhost` fixo.

## Consequências

- Positivas:
  - a API no EKS valida tokens do Keycloak do próprio ambiente, sem valor fixo de localhost;
  - nenhum recurso pago novo além de um LoadBalancer: usa os nós e o RDS existentes;
  - mesmo desenho de dados da Fase 1 (banco único, schemas e roles separados), com o mesmo realm versionado.
- Negativas / trade-offs aceitos (desvios conhecidos, aceitáveis para a demonstração acadêmica):
  - **HTTP sem TLS** no LoadBalancer do Keycloak: o Terraform mínimo não tem domínio nem certificado. Com URL `http://`, o `deploy.yml` importa o realm com `sslRequired=none` (no compose segue `external`). Senha e token trafegam em claro; em produção, `KEYCLOAK_PUBLIC_URL` em HTTPS (ACM + Load Balancer Controller ou ingress), e o realm vai como está;
  - **console de administração exposto** no mesmo endereço público (no compose fica só em `127.0.0.1`); a mitigação é a senha forte do admin vinda do Environment `aws` e a proteção contra força bruta do realm. Restringir por `loadBalancerSourceRanges` ou separar o admin com `KC_HOSTNAME_ADMIN` fica para depois;
  - **usuários de demonstração** do realm (senhas públicas no README) passam a existir num endereço da internet; o password grant continua habilitado só para demonstração (ADR 0021);
  - **uma réplica** do Keycloak: queda do pod interrompe a emissão de tokens novos (tokens já emitidos continuam válidos até expirar);
  - **conexões do RDS**: `db.t4g.micro` aceita cerca de 80 conexões; a API usa até 6 réplicas × 10 (Hikari) e o Keycloak fica limitado a 10 (`KC_DB_POOL_MAX_SIZE`);
  - **memória**: o Keycloak reserva 768 MiB nos nós `t3.medium`; o HPA da API continua com espaço, mas no limite superior pode exigir o 3º nó;
  - sem MailPit no cluster: e-mails de ação de conta do Keycloak não saem (as notificações da API já estão desligadas no ConfigMap).
- Alternativas consideradas e por que foram descartadas:
  - **Keycloak no EKS com banco próprio** (outro RDS ou Postgres com volume): mais custo ou volume persistente, e contradiz o banco único do ADR 0020;
  - **Keycloak fora do cluster** (EC2 ou outro serviço): mais Terraform e custo, e foge do escopo da #115 (Keycloak no k8s);
  - **só deixar configurável e documentar**: cumpre a configuração, mas a API no cluster continuaria sem Keycloak para validar tokens.

6. **Jobs do deploy**: o heredoc dos Jobs de bootstrap e Flyway passava por um `sed` que tirava 10 espaços de cada linha; como o bloco `run:` já chega sem a indentação do workflow, o `sed` quebrava o aninhamento do manifesto (`yaml: mapping values are not allowed`). O `sed` saiu.

## Validação

Sem conta AWS neste ciclo (ADR 0025), a validação foi local, num cluster **kind** (Kubernetes 1.37) com `cloud-provider-kind` dando IP aos Services `LoadBalancer` e `metrics-server`:

- **RDS simulado** no cluster: PostgreSQL 17 que só aceita SSL (`hostssl`, como `rds.force_ssl=1`), `max_connections=85` e master só com `CREATEROLE`/`CREATEDB`;
- **o próprio `deploy.yml`**: os passos `run:` executados em ordem por um script local, pulando só OIDC, `setup-kubectl` e `update-kubeconfig`, com a imagem da API construída do `Dockerfile`;
- **resultado**:
  - deploy completo (bootstrap, Keycloak, Flyway, API com 2 réplicas);
  - token pedido de fora do cluster no IP do LoadBalancer do Keycloak, com `iss` igual ao `OAUTH2_ISSUER_URI`;
  - pela API pública, 200 com token de `ATENDENTE`, 401 sem token e 403 com token de `MECANICO`;
  - Swagger com a URL do token do ambiente;
  - schemas `public` (dono `oficina_app`) e `keycloak` (dono `keycloak`, 101 tabelas) e todas as conexões em SSL;
  - Keycloak com cerca de 520 MiB em uso;
  - segunda execução sem reiniciar pods;
  - troca do endereço (var definida e depois removida) reiniciando Keycloak e API, com o token novo aceito;
  - var com barra final recusada na conferência.

Não validado localmente: OIDC do GitHub, access entry do EKS, o LoadBalancer da AWS (hostname `*.elb.amazonaws.com`) e o RDS real.

## Diagramas

- [C4 de Container do cluster](../diagramas/c4-container-cluster.md): issuer público e JWKS pelo Service interno.
- [C4 de Implantação na AWS](../diagramas/c4-implantacao-aws.md): LoadBalancer e pod do Keycloak no namespace `oficina`.
