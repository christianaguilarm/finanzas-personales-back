package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.dto.CategoriaResponse;
import cl.finanzas.personales.dto.CuentaResponse;
import cl.finanzas.personales.dto.ImportacionAnalisisResponse;
import cl.finanzas.personales.dto.ImportacionAnalisisResponse.CategoriaConteo;
import cl.finanzas.personales.dto.ImportacionAnalisisResponse.MovimientoPropuesto;
import cl.finanzas.personales.dto.ImportacionAnalisisResponse.Resumen;
import cl.finanzas.personales.dto.ImportacionConfirmarResponse;
import cl.finanzas.personales.dto.ImportacionCupoResponse;
import cl.finanzas.personales.dto.ImportacionEstadoResponse;
import cl.finanzas.personales.dto.TransaccionRequest;
import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.repository.TransaccionRepository;
import cl.finanzas.personales.service.CategoriaService;
import cl.finanzas.personales.service.CuentaService;
import cl.finanzas.personales.service.TransaccionService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Importa movimientos desde un archivo: Claude propone, este servicio limpia la propuesta contra
 * los datos reales del usuario y nada se guarda hasta que el usuario confirma la lista revisada.
 */
@Service
@RequiredArgsConstructor
public class ImportacionService {
    static final int MAX_DESCRIPCION = 300;

    private final ArchivoContenidoExtractor extractor;
    private final ImportacionIaClient ia;
    private final ImportacionJobs jobs;
    private final CuentaService cuentaService;
    private final CategoriaService categoriaService;
    private final TransaccionService transaccionService;
    private final TransaccionRepository transaccionRepository;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final ImportacionCupoService cupo;

    /** Lee el archivo y las referencias del usuario dentro del request y deja el análisis corriendo. */
    public UUID iniciarAnalisis(Long userId, MultipartFile archivo) {
        if (!ia.disponible()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "La importación con IA todavía no está configurada");
        }
        ArchivoContenido contenido = extractor.extraer(archivo);
        List<CuentaResponse> cuentas = cuentaService.obtenerCuentasPorUsuario(userId);
        if (cuentas.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Crea una cuenta antes de importar movimientos");
        }
        List<CategoriaResponse> categorias = categoriasImportables(categoriaService.obtenerCategoriasPorUsuario(userId));
        UUID reserva = cupo.reservar(userId, contenido.nombre());
        try {
            return jobs.iniciar(userId, () -> analizar(userId, contenido, cuentas, categorias),
                    () -> cupo.liberar(reserva));
        } catch (RuntimeException e) {
            cupo.liberar(reserva);
            throw e;
        }
    }

    public ImportacionCupoResponse cupo(Long userId) {
        return cupo.consultar(userId);
    }

    public ImportacionEstadoResponse estado(UUID jobId, Long userId) {
        return jobs.estado(jobId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "El análisis no existe o venció. Sube el archivo de nuevo"));
    }

    public void cancelar(UUID jobId, Long userId) {
        jobs.cancelar(jobId, userId);
    }

    ImportacionAnalisisResponse analizar(Long userId, ArchivoContenido archivo,
                                         List<CuentaResponse> cuentas, List<CategoriaResponse> categorias) {
        AnalisisIa analisis = ia.analizar(archivo, contexto(cuentas, categorias));
        return normalizar(userId, archivo.nombre(), analisis, cuentas, categorias);
    }

    /** Todo o nada: si una fila falla se revierte el lote completo y se indica cuál fue. */
    @Transactional
    public ImportacionConfirmarResponse confirmar(Long userId, List<TransaccionRequest> transacciones) {
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < transacciones.size(); i++) {
            TransaccionRequest request = transacciones.get(i);
            try {
                if (request.monto() == null) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indica el monto");
                }
                ids.add(transaccionService.crearTransaccion(userId, request).id());
            } catch (ResponseStatusException e) {
                throw new ResponseStatusException(e.getStatusCode(), "Fila " + (i + 1) + ": " + e.getReason());
            }
        }
        return new ImportacionConfirmarResponse(ids.size(), ids);
    }

    ImportacionAnalisisResponse normalizar(Long userId, String nombreArchivo, AnalisisIa analisis,
                                           List<CuentaResponse> cuentas, List<CategoriaResponse> categorias) {
        Map<Long, CategoriaResponse> porId = categorias.stream()
                .collect(Collectors.toMap(CategoriaResponse::getId, Function.identity(), (a, b) -> a));
        CuentaResponse cuenta = cuentas.stream()
                .filter(c -> c.getId() != null && c.getId() == analisis.cuentaId()).findFirst().orElse(null);
        MedioPago medio = analisis.medio() != null ? analisis.medio() : medioSegunCuenta(cuenta);
        YearMonth periodo = medio == MedioPago.CREDITO ? periodo(analisis.periodoFacturacion()) : null;

        List<String> observaciones = new ArrayList<>();
        if (analisis.observaciones() != null && !analisis.observaciones().isBlank()) {
            observaciones.add(analisis.observaciones().trim());
        }
        int descartados = 0;
        List<MovimientoPropuesto> movimientos = new ArrayList<>();
        for (AnalisisIa.MovimientoIa m : analisis.movimientos() == null ? List.<AnalisisIa.MovimientoIa>of() : analisis.movimientos()) {
            MovimientoPropuesto propuesto = normalizarMovimiento(userId, m, cuenta, medio, porId);
            if (propuesto == null) {
                descartados++;
            } else {
                movimientos.add(propuesto);
            }
        }
        if (descartados > 0) {
            observaciones.add(descartados + " fila(s) sin fecha o monto válidos se omitieron.");
        }
        if (cuenta == null) {
            observaciones.add("No se pudo identificar la cuenta: elígela antes de confirmar.");
        }
        return new ImportacionAnalisisResponse(nombreArchivo,
                cuenta == null ? null : cuenta.getId(),
                cuenta == null ? null : cuenta.getNombre(),
                periodo, medio, String.join(" ", observaciones),
                resumen(movimientos, porId), movimientos);
    }

    private MovimientoPropuesto normalizarMovimiento(Long userId, AnalisisIa.MovimientoIa m, CuentaResponse cuenta,
                                                     MedioPago medio, Map<Long, CategoriaResponse> categorias) {
        LocalDate fecha;
        try {
            fecha = LocalDate.parse(m.fecha().trim());
        } catch (RuntimeException e) {
            return null;
        }
        if (!Double.isFinite(m.monto())) return null;
        BigDecimal monto = BigDecimal.valueOf(Math.abs(m.monto())).setScale(2, RoundingMode.HALF_UP);
        if (monto.signum() == 0 || monto.compareTo(new BigDecimal("999999999999.99")) > 0) return null;

        List<String> advertencias = new ArrayList<>();
        TipoTransaccion tipo = m.tipo();
        if (tipo != TipoTransaccion.INGRESO && tipo != TipoTransaccion.EGRESO) {
            tipo = TipoTransaccion.EGRESO;
            advertencias.add("Revisa el tipo del movimiento");
        }

        // Si la IA eligió una subcategoría como categoría, se reubica bajo su padre.
        CategoriaResponse categoria = valida(categorias.get(m.categoriaId()), tipo);
        CategoriaResponse subcategoria = valida(categorias.get(m.subcategoriaId()), tipo);
        if (categoria != null && categoria.getParentId() != null) {
            subcategoria = categoria;
            categoria = valida(categorias.get(categoria.getParentId()), tipo);
        }
        if (subcategoria != null && (subcategoria.getParentId() == null
                || (categoria != null && !subcategoria.getParentId().equals(categoria.getId())))) {
            subcategoria = null;
        }
        if (subcategoria != null && categoria == null) {
            categoria = valida(categorias.get(subcategoria.getParentId()), tipo);
            if (categoria == null) subcategoria = null;
        }
        if (categoria == null) advertencias.add("Sin categoría sugerida");

        Integer cuotaActual = m.cuotaActual() > 0 ? m.cuotaActual() : null;
        Integer totalCuotas = m.totalCuotas() > 0 ? m.totalCuotas() : null;
        if (medio != MedioPago.CREDITO || cuotaActual == null || totalCuotas == null || cuotaActual > totalCuotas) {
            cuotaActual = null;
            totalCuotas = null;
        }

        boolean duplicado = cuenta != null
                && transaccionRepository.existsByUser_IdAndCuenta_IdAndFechaAndMonto(userId, cuenta.getId(), fecha, monto);
        if (duplicado) advertencias.add("Ya existe un movimiento con la misma fecha y monto en esta cuenta");

        String descripcion = m.descripcion() == null ? "" : m.descripcion().trim();
        if (descripcion.length() > MAX_DESCRIPCION) descripcion = descripcion.substring(0, MAX_DESCRIPCION);

        return new MovimientoPropuesto(fecha, descripcion, monto, tipo,
                categoria == null ? null : categoria.getId(),
                subcategoria == null ? null : subcategoria.getId(),
                cuotaActual, totalCuotas, duplicado, advertencias);
    }

    private static CategoriaResponse valida(CategoriaResponse categoria, TipoTransaccion tipo) {
        return categoria != null && tipo.name().equals(categoria.getTipo()) ? categoria : null;
    }

    private static Resumen resumen(List<MovimientoPropuesto> movimientos, Map<Long, CategoriaResponse> categorias) {
        BigDecimal egresos = BigDecimal.ZERO;
        BigDecimal ingresos = BigDecimal.ZERO;
        Map<Long, CategoriaConteo> conteo = new LinkedHashMap<>();
        for (MovimientoPropuesto m : movimientos) {
            if (m.tipo() == TipoTransaccion.INGRESO) ingresos = ingresos.add(m.monto());
            else egresos = egresos.add(m.monto());
            CategoriaConteo previo = conteo.get(m.categoriaId());
            String nombre = m.categoriaId() == null ? "Sin categoría" : categorias.get(m.categoriaId()).getNombre();
            conteo.put(m.categoriaId(), previo == null
                    ? new CategoriaConteo(m.categoriaId(), nombre, 1, m.monto())
                    : new CategoriaConteo(m.categoriaId(), nombre, previo.cantidad() + 1, previo.total().add(m.monto())));
        }
        return new Resumen(movimientos.size(), egresos, ingresos,
                movimientos.stream().map(MovimientoPropuesto::fecha).min(Comparator.naturalOrder()).orElse(null),
                movimientos.stream().map(MovimientoPropuesto::fecha).max(Comparator.naturalOrder()).orElse(null),
                (int) movimientos.stream().filter(m -> m.categoriaId() == null).count(),
                (int) movimientos.stream().filter(MovimientoPropuesto::posibleDuplicado).count(),
                conteo.values().stream().sorted(Comparator.comparing(CategoriaConteo::total).reversed()).toList());
    }

    /**
     * Las categorías de préstamo exigen datos (persona, devolución) que un archivo no trae, así que
     * no se ofrecen a la IA; esos movimientos se clasifican a mano.
     */
    static List<CategoriaResponse> categoriasImportables(List<CategoriaResponse> categorias) {
        return categorias.stream()
                .filter(c -> c.getCodigoSistema() == null || !c.getCodigoSistema().startsWith("PRESTAMO"))
                .toList();
    }

    private String contexto(List<CuentaResponse> cuentas, List<CategoriaResponse> categorias) {
        Map<String, Object> datos = new LinkedHashMap<>();
        datos.put("hoy", LocalDate.now(clock).toString());
        datos.put("cuentas", cuentas.stream().map(c -> Map.of("id", c.getId(), "nombre", c.getNombre(),
                "tipo", Objects.toString(c.getTipo(), ""))).toList());
        datos.put("categorias", categorias.stream().map(c -> {
            Map<String, Object> fila = new LinkedHashMap<>();
            fila.put("id", c.getId());
            fila.put("nombre", c.getNombre());
            fila.put("tipo", c.getTipo());
            if (c.getParentId() != null) fila.put("padreId", c.getParentId());
            return fila;
        }).toList());
        try {
            return "Analiza el archivo adjunto y devuelve sus movimientos. Cuentas y categorías del usuario:\n"
                    + mapper.writeValueAsString(datos);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("No se pudo preparar el contexto de importación", e);
        }
    }

    private static MedioPago medioSegunCuenta(CuentaResponse cuenta) {
        return cuenta != null && cuenta.getTipo() != null && "CREDITO".equalsIgnoreCase(cuenta.getTipo().trim())
                ? MedioPago.CREDITO : MedioPago.DEBITO;
    }

    private static YearMonth periodo(String valor) {
        if (valor == null || valor.isBlank()) return null;
        try {
            return YearMonth.parse(valor.trim());
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
