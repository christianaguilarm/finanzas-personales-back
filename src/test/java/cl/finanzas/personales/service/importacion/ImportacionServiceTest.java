package cl.finanzas.personales.service.importacion;

import cl.finanzas.personales.dto.CategoriaResponse;
import cl.finanzas.personales.dto.CuentaResponse;
import cl.finanzas.personales.dto.TransaccionRequest;
import cl.finanzas.personales.dto.TransaccionResponse;
import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.repository.TransaccionRepository;
import cl.finanzas.personales.service.CategoriaService;
import cl.finanzas.personales.service.CuentaService;
import cl.finanzas.personales.service.TransaccionService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ImportacionServiceTest {
    private static final Long USER = 7L;

    @Mock ArchivoContenidoExtractor extractor;
    @Mock ImportacionIaClient ia;
    @Mock ImportacionJobs jobs;
    @Mock CuentaService cuentaService;
    @Mock CategoriaService categoriaService;
    @Mock TransaccionService transaccionService;
    @Mock TransaccionRepository transaccionRepository;
    @Mock ImportacionCupoService cupo;

    ImportacionService service;

    final CuentaResponse tarjeta = new CuentaResponse(10L, "Visa", "CREDITO", BigDecimal.ZERO, BigDecimal.ZERO);
    final List<CategoriaResponse> categorias = List.of(
            new CategoriaResponse(1L, "Alimentación", "EGRESO", null, null, null, null, null),
            new CategoriaResponse(2L, "Supermercado", "EGRESO", null, null, 1L, null, null),
            new CategoriaResponse(3L, "Sueldo", "INGRESO", null, null, null, null, null),
            new CategoriaResponse(4L, "Préstamo", "EGRESO", null, null, null, "PRESTAMO_EGRESO", null));

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-12-04T12:00:00Z"), ZoneId.of("America/Santiago"));
        service = new ImportacionService(extractor, ia, jobs, cuentaService, categoriaService,
                transaccionService, transaccionRepository, new ObjectMapper(), clock, cupo);
    }

    private static AnalisisIa.MovimientoIa mov(String fecha, double monto, TipoTransaccion tipo,
                                               long categoria, long sub, int cuota, int total) {
        return new AnalisisIa.MovimientoIa(fecha, "Comercio", monto, tipo, categoria, sub, cuota, total);
    }

    @Test
    void normalizaReferenciasCuotasYArmaElResumen() {
        when(transaccionRepository.existsByUser_IdAndCuenta_IdAndFechaAndMonto(eq(USER), eq(10L), any(), any()))
                .thenAnswer(inv -> inv.<LocalDate>getArgument(2).equals(LocalDate.of(2026, 11, 3)));
        var analisis = new AnalisisIa(10L, "2026-11", MedioPago.CREDITO, "Estado de cuenta Visa.", List.of(
                mov("2026-11-02", 12990.0, TipoTransaccion.EGRESO, 2, 0, 3, 12),  // subcategoría elegida como categoría
                mov("2026-11-03", -5000.4, TipoTransaccion.EGRESO, 3, 0, 0, 0),   // categoría de otro tipo y monto negativo
                mov("2026-11-04", 800, TipoTransaccion.EGRESO, 99, 0, 5, 2),      // id ajeno y cuotas incoherentes
                mov("sin fecha", 100, TipoTransaccion.EGRESO, 1, 0, 0, 0),
                mov("2026-11-05", 0, TipoTransaccion.EGRESO, 1, 0, 0, 0),
                mov("2026-11-06", 300000, TipoTransaccion.INGRESO, 3, 0, 0, 0)));

        var resultado = service.normalizar(USER, "visa.pdf", analisis, List.of(tarjeta), categorias);

        assertThat(resultado.cuentaId()).isEqualTo(10L);
        assertThat(resultado.cuentaNombre()).isEqualTo("Visa");
        assertThat(resultado.periodoFacturacion()).isEqualTo(YearMonth.of(2026, 11));
        assertThat(resultado.observaciones()).contains("Estado de cuenta Visa.").contains("2 fila(s)");
        assertThat(resultado.movimientos()).hasSize(4);

        var primero = resultado.movimientos().get(0);
        assertThat(primero.categoriaId()).isEqualTo(1L);
        assertThat(primero.subcategoriaId()).isEqualTo(2L);
        assertThat(primero.cuotaActual()).isEqualTo(3);
        assertThat(primero.totalCuotas()).isEqualTo(12);

        var segundo = resultado.movimientos().get(1);
        assertThat(segundo.monto()).isEqualByComparingTo("5000.40");
        assertThat(segundo.categoriaId()).isNull();
        assertThat(segundo.posibleDuplicado()).isTrue();

        var tercero = resultado.movimientos().get(2);
        assertThat(tercero.categoriaId()).isNull();
        assertThat(tercero.cuotaActual()).isNull();
        assertThat(tercero.totalCuotas()).isNull();

        var resumen = resultado.resumen();
        assertThat(resumen.cantidad()).isEqualTo(4);
        assertThat(resumen.totalEgresos()).isEqualByComparingTo("18790.40");
        assertThat(resumen.totalIngresos()).isEqualByComparingTo("300000");
        assertThat(resumen.fechaDesde()).isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(resumen.fechaHasta()).isEqualTo(LocalDate.of(2026, 11, 6));
        assertThat(resumen.sinCategoria()).isEqualTo(2);
        assertThat(resumen.posiblesDuplicados()).isEqualTo(1);
        assertThat(resumen.porCategoria()).extracting("nombre").containsExactly("Sueldo", "Alimentación", "Sin categoría");
    }

    @Test
    void cuentaDesconocidaYDebitoNoLlevanPeriodoNiCuotas() {
        var analisis = new AnalisisIa(55L, "2026-11", MedioPago.DEBITO, "", List.of(
                mov("2026-11-02", 1000, TipoTransaccion.EGRESO, 1, 0, 1, 3)));

        var resultado = service.normalizar(USER, "cartola.xlsx", analisis, List.of(tarjeta), categorias);

        assertThat(resultado.cuentaId()).isNull();
        assertThat(resultado.periodoFacturacion()).isNull();
        assertThat(resultado.observaciones()).contains("No se pudo identificar la cuenta");
        assertThat(resultado.movimientos().get(0).cuotaActual()).isNull();
        verify(transaccionRepository, never()).existsByUser_IdAndCuenta_IdAndFechaAndMonto(any(), any(), any(), any());
    }

    @Test
    void noOfreceCategoriasDePrestamoALaIA() {
        assertThat(ImportacionService.categoriasImportables(categorias)).extracting("id").containsExactly(1L, 2L, 3L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void iniciarLeeElArchivoEnElRequestYDelegaElAnalisis() {
        var archivo = new MockMultipartFile("archivo", "a.csv", "text/csv", "x".getBytes());
        var contenido = new ArchivoContenido(ArchivoContenido.Formato.TEXTO, "a.csv", "text/plain", "x");
        UUID jobId = UUID.randomUUID();
        when(ia.disponible()).thenReturn(true);
        when(extractor.extraer(archivo)).thenReturn(contenido);
        when(cuentaService.obtenerCuentasPorUsuario(USER)).thenReturn(List.of(tarjeta));
        when(categoriaService.obtenerCategoriasPorUsuario(USER)).thenReturn(categorias);
        UUID reserva = UUID.randomUUID();
        when(cupo.reservar(USER, "a.csv")).thenReturn(reserva);
        when(jobs.iniciar(eq(USER), any(), any())).thenAnswer(inv -> {
            inv.<Runnable>getArgument(2).run();
            inv.<Supplier<?>>getArgument(1).get();
            return jobId;
        });
        when(ia.analizar(eq(contenido), anyString()))
                .thenReturn(new AnalisisIa(10L, "", MedioPago.CREDITO, "", List.of()));

        assertThat(service.iniciarAnalisis(USER, archivo)).isEqualTo(jobId);
        var contexto = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(ia).analizar(eq(contenido), contexto.capture());
        assertThat(contexto.getValue()).contains("\"hoy\":\"2026-12-04\"").contains("Visa").doesNotContain("PRESTAMO");
        verify(cupo).liberar(reserva);
    }

    @Test
    void devuelveElCupoSiNoSePuedeIniciarElAnalisis() {
        var archivo = new MockMultipartFile("archivo", "a.csv", "text/csv", "x".getBytes());
        var contenido = new ArchivoContenido(ArchivoContenido.Formato.TEXTO, "a.csv", "text/plain", "x");
        UUID reserva = UUID.randomUUID();
        when(ia.disponible()).thenReturn(true);
        when(extractor.extraer(archivo)).thenReturn(contenido);
        when(cuentaService.obtenerCuentasPorUsuario(USER)).thenReturn(List.of(tarjeta));
        when(categoriaService.obtenerCategoriasPorUsuario(USER)).thenReturn(categorias);
        when(cupo.reservar(USER, "a.csv")).thenReturn(reserva);
        when(jobs.iniciar(eq(USER), any(), any()))
                .thenThrow(new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "ocupado"));

        assertThatThrownBy(() -> service.iniciarAnalisis(USER, archivo))
                .isInstanceOf(ResponseStatusException.class);
        verify(cupo).liberar(reserva);
    }

    @Test
    void sinIaConfiguradaNoLeeNiAnaliza() {
        when(ia.disponible()).thenReturn(false);
        assertThatThrownBy(() -> service.iniciarAnalisis(USER, mock(org.springframework.web.multipart.MultipartFile.class)))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
        verify(extractor, never()).extraer(any(org.springframework.web.multipart.MultipartFile.class));
    }

    @Test
    void confirmarCreaTodasEIndicaLaFilaQueFalla() {
        var ok = request(new BigDecimal("1000"));
        var mala = request(new BigDecimal("2000"));
        var creada = respuesta(1L);
        when(transaccionService.crearTransaccion(USER, ok)).thenReturn(creada);
        when(transaccionService.crearTransaccion(USER, mala))
                .thenThrow(new ResponseStatusException(HttpStatus.BAD_REQUEST, "La cuenta no existe"));

        assertThat(service.confirmar(USER, List.of(ok)).ids()).containsExactly(1L);
        assertThatThrownBy(() -> service.confirmar(USER, List.of(ok, mala)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).isEqualTo("Fila 2: La cuenta no existe");
                });
        assertThatThrownBy(() -> service.confirmar(USER, List.of(request(null))))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).isEqualTo("Fila 1: Indica el monto"));
    }

    private static TransaccionRequest request(BigDecimal monto) {
        return new TransaccionRequest(10L, TipoTransaccion.EGRESO, LocalDate.of(2026, 11, 2), null, monto,
                null, null, MedioPago.CREDITO, null, "x", false, null, null, null, null, null,
                null, null, null, null, null, null);
    }

    private static TransaccionResponse respuesta(Long id) {
        var response = mock(TransaccionResponse.class);
        when(response.id()).thenReturn(id);
        return response;
    }
}
