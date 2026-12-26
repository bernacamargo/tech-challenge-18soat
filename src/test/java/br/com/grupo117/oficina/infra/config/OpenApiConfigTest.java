package br.com.grupo117.oficina.infra.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** URL do token no Swagger acompanha o issuer configurado, sem localhost fixo no cluster (#115). */
class OpenApiConfigTest {

    @Test
    void urlDoTokenDerivaDoIssuer() {
        assertThat(OpenApiConfig.urlToken("http://keycloak.exemplo.com/realms/oficina"))
                .isEqualTo("http://keycloak.exemplo.com/realms/oficina/protocol/openid-connect/token");
    }

    @Test
    void urlDoTokenIgnoraBarraFinalDoIssuer() {
        assertThat(OpenApiConfig.urlToken("https://auth.exemplo.com/realms/oficina/"))
                .isEqualTo("https://auth.exemplo.com/realms/oficina/protocol/openid-connect/token");
    }

    @Test
    void descricaoDoEsquemaUsaOIssuerDoAmbiente() {
        String issuer = "http://keycloak.exemplo.com/realms/oficina";

        String descricao = new OpenApiConfig().oficinaOpenApi(issuer)
                .getComponents().getSecuritySchemes().get(OpenApiConfig.BEARER_JWT).getDescription();

        assertThat(descricao)
                .contains("curl -s -X POST " + issuer + "/protocol/openid-connect/token")
                .doesNotContain("localhost");
    }
}
