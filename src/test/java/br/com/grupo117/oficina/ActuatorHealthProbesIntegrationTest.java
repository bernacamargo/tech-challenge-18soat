package br.com.grupo117.oficina;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/**
 * Probes do kubelet (k8s/deployment.yaml) batem em /actuator/health/liveness e
 * /readiness sem JWT. O SecurityConfig libera /actuator/health/**; este teste
 * garante que a liberacao vale para os caminhos que o HPA/kubelet usam.
 */
class ActuatorHealthProbesIntegrationTest extends AbstractIntegrationTest {

    @Test
    void livenessResponde200SemJwt() {
        ResponseEntity<String> resposta = restTemplate.getForEntity(
                "/actuator/health/liveness", String.class);
        assertThat(resposta.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void readinessResponde200SemJwt() {
        ResponseEntity<String> resposta = restTemplate.getForEntity(
                "/actuator/health/readiness", String.class);
        assertThat(resposta.getStatusCode()).isEqualTo(HttpStatus.OK);
    }
}
