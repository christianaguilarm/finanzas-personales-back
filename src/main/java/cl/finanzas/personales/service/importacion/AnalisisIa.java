package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.util.List;

/**
 * Respuesta estructurada que se le pide a Claude. "Sin valor" se expresa con 0 o cadena vacía en
 * vez de null para que el esquema sea simple; {@link ImportacionService} los normaliza después.
 */
public record AnalisisIa(
        @JsonPropertyDescription("Id de la cuenta del usuario a la que corresponde el archivo, tomado de la lista entregada; 0 si no es claro")
        long cuentaId,
        @JsonPropertyDescription("Período facturado yyyy-MM si es un estado de cuenta de tarjeta de crédito; cadena vacía si no aplica")
        String periodoFacturacion,
        @JsonPropertyDescription("Medio de pago de los movimientos del archivo")
        MedioPago medio,
        @JsonPropertyDescription("Observaciones breves en español para el usuario: qué documento es, qué se omitió y por qué. Máximo 3 frases")
        String observaciones,
        @JsonPropertyDescription("Movimientos reales del archivo, en el orden en que aparecen")
        List<MovimientoIa> movimientos
) {
    public record MovimientoIa(
            @JsonPropertyDescription("Fecha de la operación en formato yyyy-MM-dd")
            String fecha,
            @JsonPropertyDescription("Descripción o comercio tal como aparece, sin el sufijo de cuotas")
            String descripcion,
            @JsonPropertyDescription("Monto positivo del movimiento (o de la cuota del mes si es en cuotas), en la moneda del documento")
            double monto,
            @JsonPropertyDescription("INGRESO para abonos y depósitos; EGRESO para cargos, compras y giros")
            TipoTransaccion tipo,
            @JsonPropertyDescription("Id de la categoría de la lista entregada, del mismo tipo, que mejor calza; 0 si ninguna calza claramente")
            long categoriaId,
            @JsonPropertyDescription("Id de la subcategoría hija de categoriaId que mejor calza; 0 si no hay")
            long subcategoriaId,
            @JsonPropertyDescription("Número de la cuota actual si es una compra en cuotas (03/12 -> 3); 0 si no es en cuotas")
            int cuotaActual,
            @JsonPropertyDescription("Total de cuotas si es una compra en cuotas (03/12 -> 12); 0 si no es en cuotas")
            int totalCuotas
    ) {
    }
}
