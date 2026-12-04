package cl.finanzas.personales.dto;

import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import com.fasterxml.jackson.annotation.JsonFormat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * Propuesta de importación: nada está guardado todavía. La UI la edita y envía la lista final a
 * {@code POST /importaciones/confirmar}.
 */
public record ImportacionAnalisisResponse(
        String archivo,
        Long cuentaId,
        String cuentaNombre,
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM") YearMonth periodoFacturacion,
        MedioPago medio,
        String observaciones,
        Resumen resumen,
        List<MovimientoPropuesto> movimientos
) {
    public record Resumen(
            int cantidad,
            BigDecimal totalEgresos,
            BigDecimal totalIngresos,
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate fechaDesde,
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate fechaHasta,
            int sinCategoria,
            int posiblesDuplicados,
            List<CategoriaConteo> porCategoria
    ) {
    }

    public record CategoriaConteo(Long categoriaId, String nombre, int cantidad, BigDecimal total) {
    }

    public record MovimientoPropuesto(
            @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd") LocalDate fecha,
            String descripcion,
            BigDecimal monto,
            TipoTransaccion tipo,
            Long categoriaId,
            Long subcategoriaId,
            Integer cuotaActual,
            Integer totalCuotas,
            boolean posibleDuplicado,
            List<String> advertencias
    ) {
    }
}
