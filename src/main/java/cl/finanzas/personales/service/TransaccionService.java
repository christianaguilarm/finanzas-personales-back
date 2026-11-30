package cl.finanzas.personales.service;

import cl.finanzas.personales.dto.CuadreCategoriaResponse;
import cl.finanzas.personales.dto.CuadreGastosResponse;
import cl.finanzas.personales.dto.ProyeccionCategoriaResponse;
import cl.finanzas.personales.dto.ProyeccionResponse;
import cl.finanzas.personales.dto.ProyeccionTransaccionResponse;
import cl.finanzas.personales.dto.TransaccionFiltroQuery;
import cl.finanzas.personales.dto.TransaccionRequest;
import cl.finanzas.personales.dto.TransaccionResponse;
import cl.finanzas.personales.mapper.TransaccionMapper;
import cl.finanzas.personales.model.Categoria;
import cl.finanzas.personales.model.FrecuenciaRecurrencia;
import cl.finanzas.personales.model.Comercio;
import cl.finanzas.personales.model.Cuenta;
import cl.finanzas.personales.model.OcurrenciaRecurrenteOmitida;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.model.Transaccion;
import cl.finanzas.personales.repository.CategoriaRepository;
import cl.finanzas.personales.repository.ComercioRepository;
import cl.finanzas.personales.repository.CuentaRepository;
import cl.finanzas.personales.repository.OcurrenciaRecurrenteOmitidaRepository;
import cl.finanzas.personales.repository.TagRepository;
import cl.finanzas.personales.repository.TransaccionRepository;
import cl.finanzas.personales.repository.specification.TransaccionSpecifications;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Sort.Order;

@Service
@RequiredArgsConstructor
public class TransaccionService {

    /** Absorbe los redondeos entre cuotas del mismo plan (4.995 vs 4.997, 66.206 vs 66.208). */
    private static final BigDecimal TOLERANCIA_MONTO_PLAN = new BigDecimal("10");

    private final TransaccionRepository transaccionRepository;
    private final CategoriaRepository categoriaRepository;
    private final ComercioRepository comercioRepository;
    private final CuentaRepository cuentaRepository;
    private final OcurrenciaRecurrenteOmitidaRepository ocurrenciaRecurrenteOmitidaRepository;
    private final TagRepository tagRepository;
    private final TransaccionMapper mapper;
    private final SaldoService saldoService;
    private final Clock clock;

    /** Alias de columnas de la UI que no coinciden con el nombre del campo. */
    private static final Map<String, String> ORDENES_PERMITIDOS = Map.of(
            "cuotas", "cuotaActual",
            "categoria", "categoria.nombre",
            "cuenta", "cuenta.nombre"
    );

    /** Propiedades por las que el backend admite ordenar, ya resueltas los alias. */
    private static final Set<String> PROPIEDADES_ORDENABLES = Set.of(
            "id", "tipo", "fecha", "periodoFacturacion", "monto", "medio",
            "descripcion", "esRecurrente", "totalCuotas", "cuotaActual", "creadoEn",
            "categoria.nombre", "categoria.id", "cuenta.nombre", "cuenta.id", "comercio.nombre"
    );

    @Transactional
    public TransaccionResponse crearTransaccion(Long userId, TransaccionRequest request) {
        Cuenta cuenta = cuentaRepository.findByUserIdAndActivoIsTrue(userId)
                .stream()
                .filter(c -> c.getId().equals(request.cuentaId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "La cuenta no existe, no pertenece al usuario o está inactiva"
                ));

        TipoTransaccion tipoResuelto = resolverTipoTransaccion(request, cuenta);

        if ((request.totalCuotas() == null) != (request.cuotaActual() == null)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Para compras en cuotas debes enviar totalCuotas y cuotaActual juntos"
            );
        }

        if (request.totalCuotas() != null) {
            if (request.medio() != cl.finanzas.personales.model.MedioPago.CREDITO) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Las cuotas solo aplican para medio CREDITO");
            }

            if (request.cuotaActual() > request.totalCuotas()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "cuotaActual no puede ser mayor que totalCuotas"
                );
            }
        }

        validarReferenciasUsuario(userId, request.categoriaId(), request.subcategoriaId(), request.comercioId());
        validarPrestamo(userId, request, tipoResuelto, null);

        Transaccion transaccion = mapper.toEntity(request, tipoResuelto, userId);
        transaccion.setNombreRecurrente(nombreRecurrenteParaGuardar(request));
        transaccion.setFrecuenciaRecurrencia(request.esRecurrente()
                ? (request.frecuenciaRecurrencia() != null ? request.frecuenciaRecurrencia() : FrecuenciaRecurrencia.MENSUAL) : null);
        transaccion.setCuenta(cuenta);
        asignarPrestamo(transaccion, request);

        // Cargar tags si existen
        if (request.tagIds() != null && !request.tagIds().isEmpty()) {
            var tags = new HashSet<>(tagRepository.findAllById(request.tagIds()));
            transaccion.setTags(tags);
        }

        Transaccion guardada = transaccionRepository.save(transaccion);
        return mapper.toResponse(guardada);
    }

    private TipoTransaccion resolverTipoTransaccion(TransaccionRequest request, Cuenta cuenta) {
        if (request.tipo() != null) {
            return request.tipo();
        }

        String tipoCuenta = cuenta.getTipo();
        if (tipoCuenta == null || tipoCuenta.isBlank()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "La cuenta no tiene un tipo válido para derivar la transacción"
            );
        }

        String tipoNormalizado = tipoCuenta.trim().toUpperCase(Locale.ROOT);

        try {
            return TipoTransaccion.valueOf(tipoNormalizado);
        } catch (IllegalArgumentException ignored) {
            if ("CREDITO".equals(tipoNormalizado)) {
                return TipoTransaccion.EGRESO;
            }

            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "El tipo de la cuenta no coincide con un TipoTransaccion válido"
            );
        }
    }

    @Transactional
    public TransaccionResponse editarTransaccion(Long transaccionId, Long userId, TransaccionRequest request) {
        Transaccion transaccion = transaccionRepository.findById(transaccionId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Transacción no encontrada"
                ));

        if (!transaccion.getUser().getId().equals(userId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "No tienes permiso para editar esta transacción"
            );
        }

        Cuenta cuenta = cuentaRepository.findByUserIdAndActivoIsTrue(userId)
                .stream()
                .filter(c -> c.getId().equals(request.cuentaId()))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "La cuenta no existe, no pertenece al usuario o está inactiva"
                ));

        TipoTransaccion tipoResuelto = resolverTipoTransaccion(request, cuenta);

        if ((request.totalCuotas() == null) != (request.cuotaActual() == null)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Para compras en cuotas debes enviar totalCuotas y cuotaActual juntos"
            );
        }

        if (request.totalCuotas() != null) {
            if (request.medio() != cl.finanzas.personales.model.MedioPago.CREDITO) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Las cuotas solo aplican para medio CREDITO");
            }

            if (request.cuotaActual() > request.totalCuotas()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_REQUEST,
                        "cuotaActual no puede ser mayor que totalCuotas"
                );
            }
        }

        validarReferenciasUsuario(userId, request.categoriaId(), request.subcategoriaId(), request.comercioId());
        validarPrestamo(userId, request, tipoResuelto, transaccionId);

        // Actualizar campos
        transaccion.setCuenta(cuenta);
        transaccion.setTipo(tipoResuelto);
        transaccion.setFecha(request.fecha());
        transaccion.setPeriodoFacturacion(
                request.periodoFacturacion() != null
                        ? request.periodoFacturacion()
                        : java.time.YearMonth.from(request.fecha())
        );
        transaccion.setMonto(request.monto());
        transaccion.setMedio(request.medio());
        transaccion.setDescripcion(request.descripcion());
        transaccion.setEsRecurrente(request.esRecurrente());
        transaccion.setNombreRecurrente(nombreRecurrenteParaGuardar(request));
        transaccion.setFrecuenciaRecurrencia(request.esRecurrente()
                ? (request.frecuenciaRecurrencia() != null ? request.frecuenciaRecurrencia() : FrecuenciaRecurrencia.MENSUAL) : null);
        transaccion.setTotalCuotas(request.totalCuotas());
        transaccion.setCuotaActual(request.cuotaActual());
        transaccion.setIncluirEnTotales(request.incluirEnTotalesONoNulo());
        asignarPrestamo(transaccion, request);

        // Actualizar relaciones opcionales por id (si viene null, limpia la relación)
        transaccion.setCategoria(toCategoriaRef(request.categoriaId()));
        transaccion.setSubcategoria(toCategoriaRef(request.subcategoriaId()));
        transaccion.setComercio(toComercioRef(request.comercioId()));

        // Actualizar tags
        if (request.tagIds() != null) {
            if (request.tagIds().isEmpty()) {
                transaccion.setTags(new HashSet<>());
            } else {
                var tags = new HashSet<>(tagRepository.findAllById(request.tagIds()));
                transaccion.setTags(tags);
            }
        }

        Transaccion actualizada = transaccionRepository.save(transaccion);
        return mapper.toResponse(actualizada);
    }

    @Transactional
    public void eliminarTransaccion(Long transaccionId, Long userId) {
        Transaccion transaccion = transaccionRepository.findById(transaccionId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Transacción no encontrada"
                ));

        if (!transaccion.getUser().getId().equals(userId)) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "No tienes permiso para eliminar esta transacción"
            );
        }

        if (!transaccionRepository.findDistinctByPrestamosOrigen_Id(transaccionId).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El préstamo tiene devoluciones asociadas");
        }
        transaccion.getTags().clear();
        transaccion.getPrestamosOrigen().clear();
        transaccionRepository.delete(transaccion);
    }

    private void validarPrestamo(Long userId, TransaccionRequest request, TipoTransaccion tipo, Long transaccionId) {
        Categoria categoria = request.categoriaId() == null ? null : categoriaRepository.findById(request.categoriaId()).orElse(null);
        boolean esPrestamo = categoria != null && categoria.isActivo() &&
                ("PRESTAMO_EGRESO".equals(categoria.getCodigoSistema()) || "PRESTAMO_INGRESO".equals(categoria.getCodigoSistema()));
        if (!esPrestamo) {
            if (request.prestamoPersona() != null || request.prestamoFechaDevolucion() != null
                    || !request.prestamosSeleccionados().isEmpty() || request.prestamoMontoDevuelto() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Los datos de préstamo requieren la categoría Préstamo");
            }
            if (transaccionId != null && !transaccionRepository.findDistinctByPrestamosOrigen_Id(transaccionId).isEmpty()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El préstamo tiene devoluciones asociadas");
            }
            return;
        }
        String codigoEsperado = tipo == TipoTransaccion.EGRESO ? "PRESTAMO_EGRESO" : "PRESTAMO_INGRESO";
        if (!codigoEsperado.equals(categoria.getCodigoSistema())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La categoría Préstamo no coincide con el tipo de transacción");
        }
        // Sin origen es un préstamo nuevo: egreso = le prestaste a alguien, ingreso = alguien te prestó.
        // Con origen es una devolución del préstamo de la dirección contraria.
        List<Transaccion> devoluciones = transaccionId == null ? List.of() : transaccionRepository.findDistinctByPrestamosOrigen_Id(transaccionId);
        List<Long> seleccionados = request.prestamosSeleccionados();
        if (seleccionados.isEmpty()) {
            if (request.prestamoMontoDevuelto() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El monto devuelto solo aplica a devoluciones en cuotas");
            }
            if (request.prestamoPersona() == null || request.prestamoPersona().isBlank() || request.prestamoFechaDevolucion() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, tipo == TipoTransaccion.EGRESO
                        ? "Indica a quién prestaste y la fecha esperada de devolución"
                        : "Indica quién te prestó y la fecha en que debes devolverlo");
            }
            if (request.prestamoFechaDevolucion().isBefore(request.fecha())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La fecha de devolución no puede ser anterior al préstamo");
            }
            if (devoluciones.stream().anyMatch(d -> d.getTipo() == tipo)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El préstamo tiene devoluciones asociadas");
            }
            // Las devoluciones en cuotas pueden traer intereses de la tarjeta; solo las directas fijan un mínimo.
            BigDecimal devuelto = devoluciones.stream().filter(d -> !PrestamoService.esEnCuotas(d))
                    .map(Transaccion::getMonto).reduce(BigDecimal.ZERO, BigDecimal::add);
            if (request.monto().compareTo(devuelto) < 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El monto del préstamo no puede ser menor que lo ya devuelto");
            }
            return;
        }
        if (request.prestamoPersona() != null || request.prestamoFechaDevolucion() != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La devolución solo requiere seleccionar préstamos pendientes");
        }
        if (!devoluciones.isEmpty() || seleccionados.contains(transaccionId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Un préstamo no puede ser a la vez una devolución");
        }
        TipoTransaccion tipoOrigen = tipo == TipoTransaccion.EGRESO ? TipoTransaccion.INGRESO : TipoTransaccion.EGRESO;
        String codigoOrigen = tipoOrigen == TipoTransaccion.EGRESO ? "PRESTAMO_EGRESO" : "PRESTAMO_INGRESO";
        List<Transaccion> origenes = new ArrayList<>();
        for (Long id : seleccionados) {
            Transaccion origen = transaccionRepository.findById(id)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "El préstamo no existe"));
            if (!origen.getUser().getId().equals(userId) || origen.getTipo() != tipoOrigen || origen.getPrestamoOrigen() != null ||
                    origen.getCategoria() == null || !codigoOrigen.equals(origen.getCategoria().getCodigoSistema())) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El préstamo no pertenece al usuario");
            }
            origenes.add(origen);
        }

        // Saldo de cada préstamo sin contar esta misma devolución (al editarla, lo que ya aportaba vuelve a estar libre).
        List<Transaccion> todosLosPrestamos = transaccionRepository
                .findByUser_IdAndCategoria_CodigoSistemaAndTipo(userId, codigoOrigen, tipoOrigen).stream()
                .filter(t -> t.getPrestamoOrigen() == null)
                .toList();
        List<Transaccion> otrasDevoluciones = transaccionRepository.findByUser_IdAndPrestamoOrigenIsNotNull(userId).stream()
                .filter(t -> !t.getId().equals(transaccionId))
                .toList();
        Map<Long, BigDecimal> devueltoPorPrestamo = PrestamoService.devueltoPorPrestamo(todosLosPrestamos, otrasDevoluciones);
        BigDecimal pendiente = origenes.stream()
                .map(o -> o.getMonto().subtract(devueltoPorPrestamo.getOrDefault(o.getId(), BigDecimal.ZERO)))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        Set<Long> idsSeleccionados = new HashSet<>(seleccionados);

        Transaccion nueva = new Transaccion();
        nueva.setMonto(request.monto());
        nueva.setTotalCuotas(request.totalCuotas());
        nueva.setPrestamoMontoDevuelto(request.prestamoMontoDevuelto());
        if (!PrestamoService.esEnCuotas(nueva)) {
            if (request.prestamoMontoDevuelto() != null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El monto devuelto solo aplica a devoluciones en cuotas");
            }
            if (pendiente.signum() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Los préstamos seleccionados ya están devueltos");
            }
            if (request.monto().compareTo(pendiente) > 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, origenes.size() == 1
                        ? "La devolución supera el saldo pendiente del préstamo"
                        : "La devolución supera el saldo pendiente de los préstamos seleccionados");
            }
            return;
        }
        // Pagar con la tarjeta en cuotas: el total del plan puede incluir intereses. Si se indica
        // cuánto de los préstamos salda, eso es lo que cuenta; si no, el plan los salda.
        // Otra cuota de un plan ya registrado para los mismos préstamos no agrega nada.
        BigDecimal totalPlan = request.monto().multiply(BigDecimal.valueOf(request.totalCuotas()));
        if (request.prestamoMontoDevuelto() != null && request.prestamoMontoDevuelto().compareTo(totalPlan) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El monto devuelto no puede superar el total pagado en cuotas");
        }
        if (otrasDevoluciones.stream().anyMatch(d -> PrestamoService.mismoPlan(d, nueva)
                && PrestamoService.idsPrestamos(d).equals(idsSeleccionados))) {
            return;
        }
        if (pendiente.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, origenes.size() == 1
                    ? "El préstamo ya está devuelto" : "Los préstamos seleccionados ya están devueltos");
        }
        if (request.prestamoMontoDevuelto() != null && request.prestamoMontoDevuelto().compareTo(pendiente) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, origenes.size() == 1
                    ? "El monto devuelto supera el saldo pendiente del préstamo"
                    : "El monto devuelto supera el saldo pendiente de los préstamos seleccionados");
        }
    }

    private void asignarPrestamo(Transaccion transaccion, TransaccionRequest request) {
        transaccion.setPrestamoPersona(request.prestamoPersona() == null ? null : request.prestamoPersona().trim());
        transaccion.setPrestamoFechaDevolucion(request.prestamoFechaDevolucion());
        transaccion.setPrestamoMontoDevuelto(request.prestamoMontoDevuelto());
        List<Transaccion> origenes = request.prestamosSeleccionados().stream()
                .map(id -> transaccionRepository.findById(id).orElseThrow())
                .sorted(PrestamoService.POR_ANTIGUEDAD)
                .toList();
        // prestamoOrigen guarda el más antiguo: marca la fila como devolución y mantiene compatibles las lecturas antiguas.
        transaccion.setPrestamoOrigen(origenes.isEmpty() ? null : origenes.get(0));
        if (transaccion.getPrestamosOrigen() == null) {
            transaccion.setPrestamosOrigen(new HashSet<>());
        }
        transaccion.getPrestamosOrigen().clear();
        transaccion.getPrestamosOrigen().addAll(origenes);
    }

    private void validarReferenciasUsuario(Long userId, Long categoriaId, Long subcategoriaId, Long comercioId) {
        if (categoriaId != null && !categoriaRepository.existsByIdAndUserId(categoriaId, userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "categoriaId no existe o no pertenece al usuario");
        }

        if (subcategoriaId != null && !categoriaRepository.existsByIdAndUserId(subcategoriaId, userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "subcategoriaId no existe o no pertenece al usuario");
        }

        if (comercioId != null && !comercioRepository.existsByIdAndUserId(comercioId, userId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "comercioId no existe o no pertenece al usuario");
        }
    }

    private Categoria toCategoriaRef(Long id) {
        if (id == null) {
            return null;
        }
        Categoria categoria = new Categoria();
        categoria.setId(id);
        return categoria;
    }

    private Comercio toComercioRef(Long id) {
        if (id == null) {
            return null;
        }
        Comercio comercio = new Comercio();
        comercio.setId(id);
        return comercio;
    }

    /**
     * Traduce los alias de ordenamiento de la UI a propiedades reales de Transaccion.
     * Spring Data lanza PropertyReferenceException (500) ante una propiedad inexistente,
     * por ejemplo la columna "cuotas", que en realidad ordena por cuotaActual.
     */
    private Pageable traducirOrden(Pageable pageable) {
        List<Order> ordenes = pageable.getSort().stream()
                .map(orden -> {
                    String propiedad = ORDENES_PERMITIDOS.getOrDefault(orden.getProperty(), orden.getProperty());
                    if (!PROPIEDADES_ORDENABLES.contains(propiedad)) {
                        throw new ResponseStatusException(
                                HttpStatus.BAD_REQUEST,
                                "No se puede ordenar por '" + orden.getProperty() + "'"
                        );
                    }
                    return orden.isAscending() ? Order.asc(propiedad) : Order.desc(propiedad);
                })
                .toList();

        return ordenes.isEmpty()
                ? pageable
                : PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by(ordenes));
    }

    @Transactional(readOnly = true)
    public Page<TransaccionResponse> obtenerTransaccionesPorUsuario(Long userId, TransaccionFiltroQuery filtros, Pageable pageable) {
        if (filtros.getFecha() != null && (filtros.getFechaDesde() != null || filtros.getFechaHasta() != null)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "No puedes usar fecha exacta junto con fechaDesde o fechaHasta"
            );
        }

        if (filtros.getFechaDesde() != null && filtros.getFechaHasta() != null
                && filtros.getFechaDesde().isAfter(filtros.getFechaHasta())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "fechaDesde no puede ser mayor que fechaHasta");
        }

        if (filtros.getMontoMin() != null && filtros.getMontoMax() != null
                && filtros.getMontoMin().compareTo(filtros.getMontoMax()) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "montoMin no puede ser mayor que montoMax");
        }

        return transaccionRepository.findAll(TransaccionSpecifications.conFiltros(userId, filtros), traducirOrden(pageable))
                .map(mapper::toResponse);
    }

    @Transactional(readOnly = true)
    public ProyeccionResponse obtenerProyeccion(Long userId, YearMonth periodo) {
        List<Transaccion> recurrentesActivas = deduplicarRecurrentes(
                transaccionRepository.findAll(TransaccionSpecifications.recurrentesParaProyeccion(userId))
                        .stream()
                        .filter(Transaccion::isEsRecurrente)
                        .toList()
        ).stream().filter(t -> aplicaRecurrenteEnPeriodo(t, periodo)).toList();

        Set<String> clavesOmitidas = ocurrenciaRecurrenteOmitidaRepository
                .findByUser_IdAndPeriodo(userId, periodo.toString()).stream()
                .map(OcurrenciaRecurrenteOmitida::getClaveRecurrente)
                .collect(java.util.stream.Collectors.toSet());
        List<Transaccion> recurrentesOmitidas = recurrentesActivas.stream()
                .filter(t -> clavesOmitidas.contains(claveRecurrentePersistida(claveRecurrente(t))))
                .toList();
        List<Transaccion> recurrentes = recurrentesActivas.stream()
                .filter(t -> !clavesOmitidas.contains(claveRecurrentePersistida(claveRecurrente(t))))
                .toList();

        List<Transaccion> cuotasDelMes = deduplicarPlanesEnCuotas(
                transaccionRepository.findAll(TransaccionSpecifications.comprasEnCuotasParaProyeccion(userId))
        ).stream()
                .filter(transaccion -> aplicaCuotaEnPeriodo(transaccion, periodo))
                .toList();

        List<Transaccion> proyectadas = new ArrayList<>(recurrentes);
        proyectadas.addAll(cuotasDelMes);
        proyectadas.addAll(registradasDelPeriodoEnCurso(userId, periodo, proyectadas, clavesOmitidas));
        // El pago de la tarjeta no es un gasto nuevo: las compras que paga ya se contaron una a una.
        proyectadas.removeIf(TransaccionService::esPagoTarjeta);

        List<ProyeccionCategoriaResponse> ingresos = agruparPorCategoriaRaiz(
                proyectadas.stream().filter(Transaccion::isIncluirEnTotales)
                        .filter(t -> t.getTipo() == TipoTransaccion.INGRESO).toList()
        );
        List<ProyeccionCategoriaResponse> egresos = agruparPorCategoriaRaiz(
                proyectadas.stream().filter(Transaccion::isIncluirEnTotales)
                        .filter(t -> t.getTipo() == TipoTransaccion.EGRESO).toList()
        );

        BigDecimal ingresoTotal = sumar(ingresos);
        BigDecimal egresoTotal = sumar(egresos);
        // Lo que el usuario dejó fuera de los totales no es ingreso ni gasto del mes, pero sí
        // mueve el saldo: entra al total del periodo como un neto aparte.
        BigDecimal netoFueraDeTotales = proyectadas.stream()
                .filter(t -> !t.isIncluirEnTotales())
                .map(t -> t.getTipo() == TipoTransaccion.INGRESO ? t.getMonto()
                        : t.getTipo() == TipoTransaccion.EGRESO ? t.getMonto().negate() : BigDecimal.ZERO)
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        // El arrastre se calcula aparte de los flujos del periodo: sumarlo como ingreso
        // inflaría el total del mes y mostraría dos veces el mismo saldo.
        BigDecimal saldoInicio = saldoService.saldoAlInicioDelPeriodo(userId, periodo);

        return new ProyeccionResponse(
                periodo,
                saldoInicio,
                ingresoTotal,
                egresoTotal,
                netoFueraDeTotales,
                saldoInicio.add(ingresoTotal).subtract(egresoTotal).add(netoFueraDeTotales),
                ingresos,
                egresos,
                detallarProyeccion(proyectadas, periodo),
                detallarProyeccion(recurrentesOmitidas, periodo, false)
        );
    }

    @Transactional
    public void omitirOcurrenciaRecurrente(Long transaccionId, Long userId, YearMonth periodo) {
        validarPeriodoOmitible(periodo);
        Transaccion recurrente = buscarRecurrente(transaccionId, userId);
        if (!aplicaRecurrenteEnPeriodo(recurrente, periodo)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "La recurrencia no tiene una ocurrencia en el periodo indicado");
        }

        String clave = claveRecurrentePersistida(claveRecurrente(recurrente));
        if (!ocurrenciaRecurrenteOmitidaRepository.existsByUser_IdAndClaveRecurrenteAndPeriodo(
                userId, clave, periodo.toString())) {
            ocurrenciaRecurrenteOmitidaRepository.save(
                    new OcurrenciaRecurrenteOmitida(recurrente.getUser(), clave, periodo));
        }
    }

    @Transactional
    public void restaurarOcurrenciaRecurrente(Long transaccionId, Long userId, YearMonth periodo) {
        validarPeriodoOmitible(periodo);
        Transaccion recurrente = buscarRecurrente(transaccionId, userId);
        String clave = claveRecurrentePersistida(claveRecurrente(recurrente));
        ocurrenciaRecurrenteOmitidaRepository.deleteByUser_IdAndClaveRecurrenteAndPeriodo(
                userId, clave, periodo.toString());
    }

    private Transaccion buscarRecurrente(Long transaccionId, Long userId) {
        Transaccion recurrente = transaccionRepository.findByIdAndUser_Id(transaccionId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "La transacción recurrente no existe para este usuario"));
        if (!recurrente.isEsRecurrente()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Solo se puede omitir una transacción recurrente");
        }
        return recurrente;
    }

    private void validarPeriodoOmitible(YearMonth periodo) {
        if (periodo.isBefore(YearMonth.now(clock))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Solo se pueden modificar omisiones del periodo actual o futuro");
        }
    }

    /**
     * En el mes en curso (o uno futuro) una parte de los gastos ya ocurrió, así que la proyección se completa con
     * lo que el usuario ya registró para ese periodo. Solo se suman las que todavía no estén
     * representadas: cada concepto recurrente y cada plan en cuotas ya se contaron con su fila
     * más reciente, que es justamente la del periodo en curso cuando ya existe, así que agregar
     * esa misma fila otra vez lo duplicaría.
     *
     * Los periodos futuros también pueden tener movimientos registrados: una compra con tarjeta
     * hecha hoy se factura el mes siguiente, así que se suman con el mismo criterio. Los periodos
     * pasados no se completan.
     */
    private List<Transaccion> registradasDelPeriodoEnCurso(Long userId, YearMonth periodo,
                                                           List<Transaccion> yaProyectadas,
                                                           Set<String> clavesOmitidas) {
        if (periodo.isBefore(YearMonth.now(clock))) {
            return List.of();
        }

        Set<Long> yaContadas = new HashSet<>();
        for (Transaccion transaccion : yaProyectadas) {
            yaContadas.add(transaccion.getId());
        }

        Set<String> recurrentesNombradas = new HashSet<>();
        for (Transaccion t : yaProyectadas) {
            if (t.isEsRecurrente() && t.getNombreRecurrente() != null && !t.getNombreRecurrente().isBlank()) {
                recurrentesNombradas.add(claveRecurrente(t));
            }
        }
        return transaccionRepository.findAll(TransaccionSpecifications.delPeriodo(userId, periodo))
                .stream()
                .filter(transaccion -> !yaContadas.contains(transaccion.getId()))
                // La cuota cero todavía no se cobra: su primera cuota ya se proyecta el mes siguiente.
                .filter(transaccion -> !esCuotaCero(transaccion))
                .filter(t -> !t.isEsRecurrente()
                        || !clavesOmitidas.contains(claveRecurrentePersistida(claveRecurrente(t))))
                .filter(t -> !t.isEsRecurrente() || t.getNombreRecurrente() == null
                        || !recurrentesNombradas.contains(claveRecurrente(t)))
                .toList();
    }

    /**
     * Cuadre de los gastos registrados de una cuenta en un periodo. El monto facturado del
     * estado de cuenta no se persiste: el usuario lo compara a mano contra su PDF, así que
     * acá solo se devuelve lo que el sistema tiene registrado, su total y el desglose.
     *
     * No se pagina ni se ordena en base: la consulta trae el periodo completo de la cuenta
     * y el filtrado en memoria es el mismo criterio de cuota cero que usa la vista de presupuesto.
     */
    @Transactional(readOnly = true)
    public CuadreGastosResponse obtenerCuadreGastos(Long userId, Long cuentaId, YearMonth periodo,
                                                    boolean incluyeCuotaCero) {
        Cuenta cuenta = cuentaRepository.findByUserIdAndActivoIsTrue(userId)
                .stream()
                .filter(c -> c.getId().equals(cuentaId))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "La cuenta no existe, no pertenece al usuario o está inactiva"
                ));

        List<Transaccion> transacciones = transaccionRepository
                .findAll(TransaccionSpecifications.paraCuadre(userId, cuentaId, periodo))
                .stream()
                .filter(transaccion -> incluyeCuotaCero || !esCuotaCero(transaccion))
                .toList();

        BigDecimal total = sumarMontos(transacciones);
        List<Transaccion> comprasEnCuotas = transacciones.stream()
                .filter(TransaccionService::esCompraEnCuotas)
                .toList();

        return new CuadreGastosResponse(
                cuenta.getId(),
                cuenta.getNombre(),
                periodo,
                total,
                transacciones.size(),
                comprasEnCuotas.size(),
                sumarMontos(comprasEnCuotas),
                incluyeCuotaCero,
                desglosarPorCategoria(transacciones),
                desglosarPorComercio(transacciones),
                transacciones.stream()
                        .sorted(Comparator
                                .comparing(Transaccion::getFecha, Comparator.nullsLast(Comparator.naturalOrder()))
                                .thenComparing(Transaccion::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                        .map(mapper::toResponse)
                        .toList()
        );
    }

    /**
     * La fila con cuotaActual en cero es la que abre un plan en cuotas, no un cargo: no suma
     * al estado de cuenta hasta que se factura la primera cuota, así que se descarta salvo
     * que el usuario pida verla explícitamente.
     */
    private static boolean esCuotaCero(Transaccion transaccion) {
        return transaccion.getCuotaActual() != null && transaccion.getCuotaActual() == 0;
    }

    private static boolean esPagoTarjeta(Transaccion transaccion) {
        return transaccion.getCategoria() != null
                && CategoriaService.PAGO_TARJETA_CREDITO.equals(transaccion.getCategoria().getCodigoSistema());
    }

    private static boolean esCompraEnCuotas(Transaccion transaccion) {
        return transaccion.getTotalCuotas() != null && transaccion.getTotalCuotas() > 1;
    }

    private BigDecimal sumarMontos(List<Transaccion> transacciones) {
        return transacciones.stream()
                .map(Transaccion::getMonto)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * Agrupado por categoría raíz, como en la proyección, pero sin la línea "Compras en cuotas":
     * en el cuadre el usuario quiere ver la categoría real para poder notar que falta algo.
     */
    private List<CuadreCategoriaResponse> desglosarPorCategoria(List<Transaccion> transacciones) {
        Map<String, AcumuladorLinea> lineas = new LinkedHashMap<>();

        for (Transaccion transaccion : transacciones) {
            Categoria raiz = resolverCategoriaRaiz(transaccion.getCategoria());
            Long id = raiz != null ? raiz.getId() : null;
            String nombre = raiz != null ? raiz.getNombre() : "Sin categoría";

            acumular(lineas, id, nombre, transaccion);
        }

        return cerrarLineas(lineas);
    }

    private List<CuadreCategoriaResponse> desglosarPorComercio(List<Transaccion> transacciones) {
        Map<String, AcumuladorLinea> lineas = new LinkedHashMap<>();

        for (Transaccion transaccion : transacciones) {
            Comercio comercio = transaccion.getComercio();
            Long id = comercio != null ? comercio.getId() : null;
            String nombre = comercio != null ? comercio.getNombre() : "Sin comercio";

            acumular(lineas, id, nombre, transaccion);
        }

        return cerrarLineas(lineas);
    }

    private void acumular(Map<String, AcumuladorLinea> lineas, Long id, String nombre, Transaccion transaccion) {
        String clave = (id == null ? "null" : id.toString()) + "-" + nombre;

        AcumuladorLinea linea = lineas.computeIfAbsent(clave, k -> new AcumuladorLinea(id, nombre));
        linea.total = linea.total.add(transaccion.getMonto());
        linea.cantidad++;
    }

    private List<CuadreCategoriaResponse> cerrarLineas(Map<String, AcumuladorLinea> lineas) {
        return lineas.values()
                .stream()
                .sorted(Comparator.comparing((AcumuladorLinea linea) -> linea.total).reversed())
                .map(linea -> new CuadreCategoriaResponse(linea.id, linea.nombre, linea.total, linea.cantidad))
                .toList();
    }

    @Transactional(readOnly = true)
    public List<TransaccionResponse> obtenerRecurrentes(Long userId) {
        return deduplicarRecurrentes(transaccionRepository.findByUser_IdAndEsRecurrenteTrue(userId))
                .stream().sorted(Comparator.comparing(t -> normalizarNombre(
                        t.getNombreRecurrente() != null ? t.getNombreRecurrente() : "")))
                .map(mapper::toResponse).toList();
    }

    private boolean aplicaRecurrenteEnPeriodo(Transaccion t, YearMonth periodo) {
        FrecuenciaRecurrencia frecuencia = t.getFrecuenciaRecurrencia() != null
                ? t.getFrecuenciaRecurrencia() : FrecuenciaRecurrencia.MENSUAL;
        // Los históricos mensuales mantienen el alcance temporal anterior.
        if (frecuencia == FrecuenciaRecurrencia.MENSUAL) return true;
        long meses = ChronoUnit.MONTHS.between(periodoDe(t), periodo);
        return meses >= 0 && meses % frecuencia.getMeses() == 0;
    }

    private String nombreRecurrenteParaGuardar(TransaccionRequest request) {
        if (!request.esRecurrente()) return null;
        String nombre = request.nombreRecurrente() == null ? "" : limpiarNombre(request.nombreRecurrente());
        if (normalizarNombre(nombre).isEmpty() || nombre.length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "El nombre del recurrente es obligatorio y debe tener hasta 100 caracteres");
        }
        return nombre;
    }

    private static String limpiarNombre(String nombre) {
        return nombre.replaceAll("[\\s\\p{Z}]+", " ").strip();
    }

    private static String normalizarNombre(String nombre) {
        return java.text.Normalizer.normalize(limpiarNombre(nombre), java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("[^\\p{L}\\p{N}]+", "").toLowerCase(Locale.ROOT);
    }

    @Transactional(readOnly = true)
    public List<String> obtenerNombresRecurrentes(Long userId) {
        Map<String, String> nombres = new java.util.TreeMap<>();
        transaccionRepository.findNombresRecurrentesByUserId(userId)
                .stream()
                .filter(n -> n != null && !n.isBlank())
                .map(TransaccionService::limpiarNombre).sorted()
                .forEach(n -> nombres.putIfAbsent(normalizarNombre(n), n));
        return new ArrayList<>(nombres.values());
    }

    /** El precio puede variar: la identidad usa nombre, descripción, categoría y comercio. */
    private String claveRecurrente(Transaccion t) {
        String nombre = t.getNombreRecurrente();
        if (nombre != null && !nombre.isBlank()) {
            return t.getTipo() + "|nombre|" + normalizarNombre(nombre)
                    + "|" + normalizarNombre(t.getDescripcion() != null ? t.getDescripcion() : "")
                    + "|categoria|" + (t.getCategoria() != null ? t.getCategoria().getId() : "null")
                    + "|comercio|" + (t.getComercio() != null ? t.getComercio().getId() : "null");
        }
        return t.getTipo() + "|historico|"
                + (t.getCuenta() != null ? t.getCuenta().getId() : "null") + "|"
                + (t.getCategoria() != null ? t.getCategoria().getId() : "null");
    }

    private String claveRecurrentePersistida(String clave) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(clave.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("No se pudo generar la identidad de la recurrencia", e);
        }
    }

    /** Los históricos sin nombre conservan su identidad por cuenta y categoría. */
    private List<Transaccion> deduplicarRecurrentes(List<Transaccion> recurrentes) {
        Map<String, Transaccion> porConcepto = new HashMap<>();
        Comparator<Transaccion> vigencia = Comparator
                .comparing((Transaccion t) -> t.getPeriodoFacturacion() != null
                        ? t.getPeriodoFacturacion() : YearMonth.from(t.getFecha()))
                .thenComparing(Transaccion::getFecha)
                .thenComparing(Transaccion::getId);
        for (Transaccion transaccion : recurrentes) {
            String clave = claveRecurrente(transaccion);
            porConcepto.merge(clave, transaccion,
                    (existente, nuevo) -> vigencia.compare(existente, nuevo) >= 0 ? existente : nuevo);
        }
        return new ArrayList<>(porConcepto.values());
    }

    /**
     * Cada compra en cuotas genera una fila por cuota. Solo la fila más avanzada del plan debe
     * proyectar las cuotas que faltan, porque si no un plan facturado hasta la cuota 1 se contaría
     * dos veces en el mismo mes.
     *
     * Un plan no tiene identificador propio, así que se arma con las filas que lo componen:
     * cuenta + comercio + categoría + número de cuotas, y dentro de eso por monto.
     * Ni la fecha ni la descripción participan: las cuotas de un plan se facturan en meses y
     * días distintos (4.995 en agosto y 4.997 en septiembre son la misma cuota avanzando) y la
     * descripción es solo un comentario del usuario, que además el banco va cambiando entre
     * cuotas ("AVANCE EN CUOTAS TE" y luego "AVANCE EN CUOTAS TE TASA INT. 3,15%").
     */
    private List<Transaccion> deduplicarPlanesEnCuotas(List<Transaccion> cuotas) {
        Map<String, List<Transaccion>> porGrupo = new LinkedHashMap<>();

        for (Transaccion transaccion : cuotas) {
            porGrupo.computeIfAbsent(clavePlan(transaccion), clave -> new ArrayList<>()).add(transaccion);
        }

        List<Transaccion> anclas = new ArrayList<>();
        for (List<Transaccion> grupo : porGrupo.values()) {
            for (List<Transaccion> plan : separarPorMonto(grupo)) {
                anclas.add(cuotaMasAvanzada(plan));
            }
        }

        return anclas;
    }

    private String clavePlan(Transaccion transaccion) {
        return idDe(transaccion.getCuenta()) + "|"
                + idDe(transaccion.getComercio()) + "|"
                + idDe(transaccion.getCategoria()) + "|"
                + transaccion.getTotalCuotas();
    }

    private String idDe(Object relacion) {
        if (relacion instanceof Cuenta cuenta) {
            return String.valueOf(cuenta.getId());
        }
        if (relacion instanceof Comercio comercio) {
            return String.valueOf(comercio.getId());
        }
        if (relacion instanceof Categoria categoria) {
            return String.valueOf(categoria.getId());
        }
        return "null";
    }

    /**
     * Dos compras distintas pueden coincidir en cuenta, comercio, categoría y número de cuotas,
     * así que dentro de cada grupo se separan por monto. La tolerancia absorbe los redondeos y
     * el ajuste de tasa entre cuotas del mismo plan (4.995 vs 4.997, 66.206 vs 66.208) sin
     * llegar a fusionar dos compras realmente distintas (66.206 vs 66.800).
     */
    private List<List<Transaccion>> separarPorMonto(List<Transaccion> grupo) {
        List<List<Transaccion>> planes = new ArrayList<>();

        for (Transaccion transaccion : grupo) {
            List<Transaccion> plan = planes.stream()
                    .filter(candidato -> montosEquivalentes(candidato.get(0).getMonto(), transaccion.getMonto()))
                    .findFirst()
                    .orElseGet(() -> {
                        List<Transaccion> nuevoPlan = new ArrayList<>();
                        planes.add(nuevoPlan);
                        return nuevoPlan;
                    });
            plan.add(transaccion);
        }

        return planes;
    }

    private boolean montosEquivalentes(BigDecimal primero, BigDecimal segundo) {
        if (primero == null || segundo == null) {
            return true;
        }

        return primero.subtract(segundo).abs().compareTo(TOLERANCIA_MONTO_PLAN) <= 0;
    }

    /** La fila más avanzada del plan: la de mayor cuota, y a igual cuota la más reciente. */
    private Transaccion cuotaMasAvanzada(List<Transaccion> plan) {
        return plan.stream()
                .max(Comparator
                        .comparingInt(TransaccionService::cuotaDe)
                        .thenComparing(TransaccionService::periodoDe, Comparator.nullsLast(Comparator.naturalOrder()))
                        .thenComparing(Transaccion::getId, Comparator.nullsLast(Comparator.naturalOrder())))
                .orElseThrow();
    }

    private static int cuotaDe(Transaccion transaccion) {
        return transaccion.getCuotaActual() == null ? 0 : transaccion.getCuotaActual();
    }

    /** Periodo al que corresponde la fila, que es el que usa el cálculo de cuotas. */
    private static YearMonth periodoDe(Transaccion transaccion) {
        return transaccion.getPeriodoFacturacion() != null
                ? transaccion.getPeriodoFacturacion()
                : YearMonth.from(transaccion.getFecha());
    }

    private boolean aplicaCuotaEnPeriodo(Transaccion transaccion, YearMonth periodo) {
        Integer totalCuotas = transaccion.getTotalCuotas();
        if (totalCuotas == null || totalCuotas <= 1) {
            return false;
        }

        long mesesTranscurridos = mesesTranscurridosDesde(transaccion, periodo);

        // Cada fila es una cuota ya facturada en su periodo, y las cuotas de un plan caen una por mes.
        // Tomando la fila más avanzada del plan, las que faltan son total - cuotaActual,
        // empezando el mes siguiente al de esa fila.
        long cuotasRestantes = totalCuotas - cuotaDe(transaccion);

        return mesesTranscurridos >= 1 && mesesTranscurridos <= cuotasRestantes;
    }

    /** Meses entre el periodo de facturación de la fila y el periodo proyectado. */
    private long mesesTranscurridosDesde(Transaccion transaccion, YearMonth periodo) {
        return ChronoUnit.MONTHS.between(periodoDe(transaccion), periodo);
    }

    private List<ProyeccionCategoriaResponse> agruparPorCategoriaRaiz(List<Transaccion> transacciones) {
        Map<String, AcumuladorCategoria> mapa = new LinkedHashMap<>();

        for (Transaccion transaccion : transacciones) {
            boolean esCompraEnCuotas = transaccion.getTotalCuotas() != null && transaccion.getTotalCuotas() > 1;
            Categoria raiz = esCompraEnCuotas ? null : resolverCategoriaRaiz(transaccion.getCategoria());

            Long categoriaId = raiz != null ? raiz.getId() : null;
            String categoriaNombre = nombreCategoriaProyeccion(transaccion);
            String clave = (categoriaId == null ? "null" : categoriaId.toString()) + "-" + categoriaNombre;

            AcumuladorCategoria acumulador = mapa.computeIfAbsent(clave, k -> new AcumuladorCategoria(categoriaId, categoriaNombre));
            acumulador.total = acumulador.total.add(transaccion.getMonto());
            acumulador.cantidad++;
        }

        return mapa.values()
                .stream()
                .sorted(Comparator.comparing((AcumuladorCategoria a) -> a.total).reversed())
                .map(acumulador -> new ProyeccionCategoriaResponse(
                        acumulador.categoriaId,
                        acumulador.categoriaNombre,
                        acumulador.total,
                        acumulador.cantidad
                ))
                .toList();
    }

    private Categoria resolverCategoriaRaiz(Categoria categoria) {
        if (categoria == null) {
            return null;
        }
        return categoria.getParent() != null ? categoria.getParent() : categoria;
    }

    /**
     * Etiqueta de categoría usada tanto en el agrupado como en el detalle de la proyección.
     * Las compras en cuotas se agrupan siempre bajo "Compras en cuotas", sin importar la categoría real.
     */
    private String nombreCategoriaProyeccion(Transaccion transaccion) {
        if (transaccion.getTotalCuotas() != null && transaccion.getTotalCuotas() > 1) {
            return "Compras en cuotas";
        }
        Categoria raiz = resolverCategoriaRaiz(transaccion.getCategoria());
        return raiz != null ? raiz.getNombre() : "Sin categoría";
    }

    private List<ProyeccionTransaccionResponse> detallarProyeccion(List<Transaccion> proyectadas, YearMonth periodo) {
        return proyectadas.stream()
                .map(transaccion -> detallarTransaccion(transaccion, periodo,
                        periodo.equals(periodoDe(transaccion))))
                .sorted(Comparator
                        .comparing((ProyeccionTransaccionResponse t) -> t.esRealizada() ? 1 : 0)
                        .thenComparing(t -> t.tipo() == TipoTransaccion.INGRESO ? 0 : 1)
                        .thenComparing(ProyeccionTransaccionResponse::monto, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    private List<ProyeccionTransaccionResponse> detallarProyeccion(List<Transaccion> proyectadas, YearMonth periodo,
                                                                    boolean esRealizada) {
        return proyectadas.stream()
                .map(transaccion -> detallarTransaccion(transaccion, periodo, esRealizada))
                .toList();
    }

    private ProyeccionTransaccionResponse detallarTransaccion(Transaccion transaccion, YearMonth periodo,
                                                               boolean esRealizada) {
        return new ProyeccionTransaccionResponse(
                        transaccion.getDescripcion(),
                        transaccion.getCuenta() != null ? transaccion.getCuenta().getNombre() : null,
                        nombreCategoriaProyeccion(transaccion),
                        formatearCuota(transaccion, periodo),
                        transaccion.getFecha(),
                        transaccion.getMonto(),
                        transaccion.getTipo(),
                        esRealizada,
                        transaccion.getCuenta() != null ? transaccion.getCuenta().getId() : null,
                        transaccion.getCategoria() != null ? transaccion.getCategoria().getId() : null,
                        transaccion.getSubcategoria() != null ? transaccion.getSubcategoria().getId() : null,
                        transaccion.getComercio() != null ? transaccion.getComercio().getId() : null,
                        transaccion.getComercio() != null ? transaccion.getComercio().getNombre() : null,
                        transaccion.getMedio() != null ? transaccion.getMedio().name() : null,
                        transaccion.isEsRecurrente(),
                        transaccion.getNombreRecurrente(),
                        transaccion.getFrecuenciaRecurrencia() != null ? transaccion.getFrecuenciaRecurrencia().name() : null,
                        transaccion.getCuotaActual(),
                        transaccion.getTotalCuotas(),
                        transaccion.getId(),
                        transaccion.isIncluirEnTotales()
                );
    }

    /**
     * Muestra la cuota que corresponde al periodo proyectado, no la de la última cuota facturada.
     * Una fila 5/6 facturada en septiembre se muestra 6/6 en octubre y desaparece en noviembre.
     */
    private String formatearCuota(Transaccion transaccion, YearMonth periodo) {
        Integer total = transaccion.getTotalCuotas();
        if (total == null || total <= 1) {
            return null;
        }

        int cuotaProyectada = cuotaDe(transaccion) + (int) mesesTranscurridosDesde(transaccion, periodo);
        return cuotaProyectada + "/" + total;
    }

    private BigDecimal sumar(List<ProyeccionCategoriaResponse> categorias) {
        return categorias.stream()
                .map(ProyeccionCategoriaResponse::total)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static final class AcumuladorCategoria {
        private final Long categoriaId;
        private final String categoriaNombre;
        private BigDecimal total = BigDecimal.ZERO;
        private long cantidad;

        private AcumuladorCategoria(Long categoriaId, String categoriaNombre) {
            this.categoriaId = categoriaId;
            this.categoriaNombre = categoriaNombre;
        }
    }

    /** Línea en construcción de un desglose del cuadre, por categoría o por comercio. */
    private static final class AcumuladorLinea {
        private final Long id;
        private final String nombre;
        private BigDecimal total = BigDecimal.ZERO;
        private long cantidad;

        private AcumuladorLinea(Long id, String nombre) {
            this.id = id;
            this.nombre = nombre;
        }
    }
}
