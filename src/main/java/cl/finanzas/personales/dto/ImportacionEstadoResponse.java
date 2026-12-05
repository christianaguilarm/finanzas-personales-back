package cl.finanzas.personales.dto;

import java.util.UUID;

/** Estado de un análisis en curso: PENDIENTE, LISTO (con resultado) o ERROR (con mensaje). */
public record ImportacionEstadoResponse(
        UUID jobId,
        Estado estado,
        ImportacionAnalisisResponse resultado,
        String error
) {
    public enum Estado { PENDIENTE, LISTO, ERROR }
}
