package cl.finanzas.personales.configuration;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** Configuración del análisis de archivos con Claude para importar movimientos. */
@Component
@ConfigurationProperties(prefix = "app.importacion")
@Getter
@Setter
public class ImportacionProperties {
    private boolean enabled = true;
    private String apiKey = "";
    private String model = "claude-opus-5-5";
    /** Archivos que cada usuario puede analizar por semana (lunes a domingo). */
    private int limiteSemanal = 5;

    public boolean disponible() {
        return enabled && apiKey != null && !apiKey.isBlank();
    }
}
