package cl.finanzas.personales.dto;

import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.FrecuenciaRecurrencia;
import cl.finanzas.personales.model.TipoTransaccion;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Set;

public record TransaccionRequest(
        @NotNull Long cuentaId,
        TipoTransaccion tipo,
        @NotNull @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate fecha,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM") YearMonth periodoFacturacion,
        @DecimalMin(value = "0.01", message = "El monto debe ser mayor que cero")
        BigDecimal monto,
        Long categoriaId,
        Long subcategoriaId,
        @NotNull MedioPago medio,
        Long comercioId,
        @Size(max = 300) String descripcion,
        boolean esRecurrente,
        @Size(max = 100) String nombreRecurrente,
        FrecuenciaRecurrencia frecuenciaRecurrencia,
        @Min(value = 1, message = "El total de cuotas debe ser mayor o igual a 1") Integer totalCuotas,
        @Min(value = 0, message = "La cuota actual debe ser mayor o igual a 0") Integer cuotaActual,
        Set<Long> tagIds,
        @Size(max = 120) String prestamoPersona,
        LocalDate prestamoFechaDevolucion,
        Long prestamoOrigenId,
        @DecimalMin(value = "0.01", message = "El monto devuelto debe ser mayor que cero")
        BigDecimal prestamoMontoDevuelto,
        /** Préstamos que salda la devolución. Si viene vacío se usa prestamoOrigenId. */
        java.util.List<Long> prestamoOrigenIds,
        /** false la deja fuera de los ingresos y egresos del mes; null equivale a true. */
        Boolean incluirEnTotales
) {
    public boolean incluirEnTotalesONoNulo() {
        return incluirEnTotales == null || incluirEnTotales;
    }

    /** Los préstamos seleccionados, sin repetir; vacío si no es una devolución. */
    public java.util.List<Long> prestamosSeleccionados() {
        if (prestamoOrigenIds != null && !prestamoOrigenIds.isEmpty()) {
            return prestamoOrigenIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
        }
        return prestamoOrigenId == null ? java.util.List.of() : java.util.List.of(prestamoOrigenId);
    }
}
