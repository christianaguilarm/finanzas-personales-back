package cl.finanzas.personales.service;

import cl.finanzas.personales.dto.PrestamoResponse;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.model.Transaccion;
import cl.finanzas.personales.repository.CategoriaRepository;
import cl.finanzas.personales.repository.TransaccionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Préstamos en las dos direcciones:
 * - OTORGADO: egreso con categoría PRESTAMO_EGRESO sin origen (le prestaste a alguien); sus
 *   devoluciones son ingresos PRESTAMO_INGRESO que apuntan a él.
 * - RECIBIDO: ingreso con categoría PRESTAMO_INGRESO sin origen (alguien te prestó); sus
 *   devoluciones son egresos PRESTAMO_EGRESO que apuntan a él.
 * Una transacción con prestamoOrigen es siempre una devolución, nunca un préstamo nuevo. Una
 * devolución puede saldar varios préstamos (prestamosOrigen): lo devuelto se reparte del préstamo
 * más antiguo al más nuevo, y lo que sobra de uno pasa al siguiente.
 */
@Service
@RequiredArgsConstructor
public class PrestamoService {
    public static final String OTORGADO = "OTORGADO";
    public static final String RECIBIDO = "RECIBIDO";

    /** Del préstamo más antiguo al más nuevo; el id desempata los del mismo día. */
    public static final Comparator<Transaccion> POR_ANTIGUEDAD = Comparator
            .comparing(Transaccion::getFecha, Comparator.nullsFirst(Comparator.<LocalDate>naturalOrder()))
            .thenComparing(Transaccion::getId, Comparator.nullsLast(Comparator.<Long>naturalOrder()));

    private final CategoriaRepository categoriaRepository;
    private final TransaccionRepository transaccionRepository;

    @Transactional(readOnly = true)
    public List<PrestamoResponse> obtenerPrestamos(Long userId) {
        boolean visible = categoriaRepository.findByUserId(userId).stream()
                .anyMatch(c -> c.isActivo() && "PRESTAMO_EGRESO".equals(c.getCodigoSistema()));
        if (!visible) return List.of();
        List<Transaccion> otorgados = transaccionRepository.findByUser_IdAndCategoria_CodigoSistemaAndTipo(
                        userId, "PRESTAMO_EGRESO", TipoTransaccion.EGRESO).stream()
                .filter(t -> t.getPrestamoOrigen() == null)
                .toList();
        List<Transaccion> recibidos = transaccionRepository.findByUser_IdAndCategoria_CodigoSistemaAndTipo(
                        userId, "PRESTAMO_INGRESO", TipoTransaccion.INGRESO).stream()
                .filter(t -> t.getPrestamoOrigen() == null)
                .toList();
        Map<Long, BigDecimal> devuelto = devueltoPorPrestamo(
                Stream.concat(otorgados.stream(), recibidos.stream()).toList(),
                transaccionRepository.findByUser_IdAndPrestamoOrigenIsNotNull(userId));
        return Stream.concat(
                otorgados.stream().map(t -> toResponse(t, OTORGADO, devuelto)),
                recibidos.stream().map(t -> toResponse(t, RECIBIDO, devuelto))
        ).toList();
    }

    private PrestamoResponse toResponse(Transaccion origen, String tipo, Map<Long, BigDecimal> devueltoPorPrestamo) {
        BigDecimal devuelto = devueltoPorPrestamo.getOrDefault(origen.getId(), BigDecimal.ZERO);
        return new PrestamoResponse(origen.getId(), tipo,
                origen.getPrestamoPersona() == null ? "Sin indicar" : origen.getPrestamoPersona(), origen.getFecha(),
                origen.getPrestamoFechaDevolucion(), origen.getMonto(), devuelto,
                origen.getMonto().subtract(devuelto));
    }

    /** Préstamos que salda una devolución, del más antiguo al más nuevo. */
    public static List<Transaccion> prestamosDe(Transaccion devolucion) {
        Set<Transaccion> varios = devolucion.getPrestamosOrigen();
        List<Transaccion> prestamos = varios != null && !varios.isEmpty()
                ? new ArrayList<>(varios)
                : devolucion.getPrestamoOrigen() == null ? new ArrayList<>() : new ArrayList<>(List.of(devolucion.getPrestamoOrigen()));
        prestamos.sort(POR_ANTIGUEDAD);
        return prestamos;
    }

    /**
     * Cuánto quedó devuelto de cada préstamo, nunca más que el préstamo. Las devoluciones se
     * aplican en orden (fecha, id) y cada una llena sus préstamos del más antiguo al más nuevo.
     */
    public static Map<Long, BigDecimal> devueltoPorPrestamo(List<Transaccion> prestamos, List<Transaccion> devoluciones) {
        Map<Long, BigDecimal> montos = new HashMap<>();
        for (Transaccion prestamo : prestamos) {
            if (prestamo.getId() != null && prestamo.getMonto() != null) montos.put(prestamo.getId(), prestamo.getMonto());
        }
        Map<Long, BigDecimal> pendiente = repartir(montos, devoluciones,
                d -> prestamosDe(d).stream().map(Transaccion::getId).filter(Objects::nonNull).toList());
        Map<Long, BigDecimal> devuelto = new HashMap<>();
        montos.forEach((id, monto) -> devuelto.put(id, monto.subtract(pendiente.get(id))));
        return devuelto;
    }

    /**
     * Lo devuelto de un único préstamo por un conjunto de devoluciones que lo apuntan solo a él.
     * Una devolución en cuotas (totalCuotas > 1) guarda el valor de cada cuota. Si indica
     * prestamoMontoDevuelto, aporta exactamente eso (el resto del plan son intereses). Si no,
     * el préstamo se saldó al pagarlo con la tarjeta: aporta cuota × totalCuotas. Si eso supera el préstamo, el
     * exceso son intereses de la tarjeta y no cuenta. Un saldo menor que una unidad por cuota
     * (166.666 × 3 contra 500.000) es redondeo de la división y se da por pagado.
     * Las filas del mismo plan (cuota 1/12, 2/12... de montos equivalentes) se cuentan una vez.
     */
    public static BigDecimal devueltoAplicado(BigDecimal montoPrestamo, List<Transaccion> devoluciones) {
        Map<Long, BigDecimal> pendiente = repartir(Map.of(0L, montoPrestamo), devoluciones, d -> List.of(0L));
        return montoPrestamo.subtract(pendiente.get(0L));
    }

    /**
     * Saldo pendiente de cada préstamo después de aplicar las devoluciones. {@code prestamosDe}
     * entrega los préstamos de cada devolución ya ordenados del más antiguo al más nuevo.
     */
    static Map<Long, BigDecimal> repartir(Map<Long, BigDecimal> montos, List<Transaccion> devoluciones,
                                          Function<Transaccion, List<Long>> prestamosDe) {
        Map<Long, BigDecimal> pendiente = new HashMap<>(montos);
        List<Transaccion> ordenadas = devoluciones.stream()
                .filter(d -> d.getMonto() != null)
                .sorted(POR_ANTIGUEDAD)
                .toList();
        List<Transaccion> planes = new ArrayList<>();
        for (Transaccion devolucion : ordenadas) {
            List<Long> destino = prestamosDe.apply(devolucion).stream().filter(pendiente::containsKey).toList();
            if (destino.isEmpty()) continue;
            BigDecimal aplicar;
            int toleranciaRedondeo = 0;
            if (!esEnCuotas(devolucion)) {
                aplicar = devolucion.getMonto();
            } else {
                if (planes.stream().anyMatch(plan -> mismoPlan(plan, devolucion)
                        && prestamosDe.apply(plan).equals(prestamosDe.apply(devolucion)))) continue;
                planes.add(devolucion);
                BigDecimal montoDeclarado = montoDevueltoDelPlan(devolucion, ordenadas, prestamosDe);
                if (montoDeclarado != null) {
                    // El usuario indicó cuánto del préstamo salda el plan; el resto son intereses.
                    aplicar = montoDeclarado;
                } else {
                    aplicar = devolucion.getMonto().multiply(BigDecimal.valueOf(devolucion.getTotalCuotas()));
                    toleranciaRedondeo = devolucion.getTotalCuotas();
                }
            }
            for (Long prestamoId : destino) {
                BigDecimal saldo = pendiente.get(prestamoId);
                BigDecimal abono = aplicar.min(saldo);
                saldo = saldo.subtract(abono);
                aplicar = aplicar.subtract(abono);
                if (saldo.signum() > 0 && saldo.compareTo(BigDecimal.valueOf(toleranciaRedondeo)) < 0) {
                    saldo = BigDecimal.ZERO;
                }
                pendiente.put(prestamoId, saldo);
            }
        }
        return pendiente;
    }

    /** El monto devuelto declarado en cualquier fila del plan, o null si ninguna lo indica. */
    private static BigDecimal montoDevueltoDelPlan(Transaccion ancla, List<Transaccion> devoluciones,
                                                   Function<Transaccion, List<Long>> prestamosDe) {
        return devoluciones.stream()
                .filter(d -> d.getPrestamoMontoDevuelto() != null && mismoPlan(ancla, d)
                        && prestamosDe.apply(d).equals(prestamosDe.apply(ancla)))
                .map(Transaccion::getPrestamoMontoDevuelto)
                .findFirst().orElse(null);
    }

    public static boolean esEnCuotas(Transaccion transaccion) {
        return transaccion.getTotalCuotas() != null && transaccion.getTotalCuotas() > 1;
    }

    /** Misma cantidad de cuotas y montos equivalentes (absorbe ajustes de tasa entre cuotas). */
    public static boolean mismoPlan(Transaccion primera, Transaccion segunda) {
        return esEnCuotas(primera) && esEnCuotas(segunda)
                && primera.getTotalCuotas().equals(segunda.getTotalCuotas())
                && primera.getMonto().subtract(segunda.getMonto()).abs().compareTo(BigDecimal.TEN) <= 0;
    }

    /** Ids de los préstamos de una devolución, para comparar conjuntos. */
    public static Set<Long> idsPrestamos(Transaccion devolucion) {
        return prestamosDe(devolucion).stream().map(Transaccion::getId).collect(Collectors.toSet());
    }
}
