package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.configuration.ImportacionProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ImportacionIaClientTest {

    @Test
    void sinClaveResponde503SinLlamarAlProveedor() {
        var client = new ImportacionIaClient(new ImportacionProperties());
        assertThat(client.disponible()).isFalse();
        assertThatThrownBy(() -> client.analizar(
                new ArchivoContenido(ArchivoContenido.Formato.TEXTO, "a.csv", "text/plain", "x"), "{}"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void armaLaSolicitudConEsquemaEstructuradoParaCadaFormato() {
        var properties = new ImportacionProperties();
        properties.setApiKey("clave-de-prueba");
        var client = new ImportacionIaClient(properties);

        for (var formato : ArchivoContenido.Formato.values()) {
            String mediaType = formato == ArchivoContenido.Formato.IMAGEN ? "image/png" : "application/pdf";
            var params = client.construirParametros(
                    new ArchivoContenido(formato, "archivo", mediaType, "QUJD"), "contexto");
            var raw = params.rawParams();
            assertThat(raw.model().asString()).isEqualTo("claude-opus-5-5");
            assertThat(raw.outputConfig()).isPresent();
            assertThat(raw.outputConfig().get().format()).isPresent();
            assertThat(raw._additionalBodyProperties()).containsKey("fallbacks");
            assertThat(raw.messages()).hasSize(1);
        }
    }
}
