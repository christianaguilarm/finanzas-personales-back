package cl.finanzas.personales.dto;

import com.fasterxml.jackson.annotation.JsonFormat;

import java.time.LocalDate;

/** Análisis de archivos disponibles en la semana en curso (lunes a domingo, hora de Chile). */
public record ImportacionCupoResponse(
        int limite,
        int usados,
        int restantes,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate renuevaEl
) {
}
