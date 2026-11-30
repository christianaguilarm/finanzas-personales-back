package cl.finanzas.personales.service;

import cl.finanzas.personales.model.Categoria;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.model.Transaccion;
import cl.finanzas.personales.repository.CategoriaRepository;
import cl.finanzas.personales.repository.TransaccionRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PrestamoServiceTest {
    @Test
    void calculaPendienteConDevolucionesParciales() {
        CategoriaRepository categorias = mock(CategoriaRepository.class);
        TransaccionRepository transacciones = mock(TransaccionRepository.class);
        Categoria categoria = new Categoria();
        categoria.setActivo(true);
        categoria.setCodigoSistema("PRESTAMO_EGRESO");
        categoria.setTipo(TipoTransaccion.EGRESO);
        Transaccion origen = new Transaccion();
        origen.setId(7L);
        origen.setMonto(new BigDecimal("50000"));
        origen.setFecha(LocalDate.of(2026, 10, 1));
        origen.setPrestamoPersona("Ana");
        origen.setPrestamoFechaDevolucion(LocalDate.of(2026, 11, 1));
        Transaccion abono = new Transaccion();
        abono.setMonto(new BigDecimal("12000"));
        abono.setPrestamoOrigen(origen);

        when(categorias.findByUserId(1L)).thenReturn(List.of(categoria));
        when(transacciones.findByUser_IdAndCategoria_CodigoSistemaAndTipo(1L, "PRESTAMO_EGRESO", TipoTransaccion.EGRESO))
                .thenReturn(List.of(origen));
        when(transacciones.findByUser_IdAndPrestamoOrigenIsNotNull(1L)).thenReturn(List.of(abono));

        var resultado = new PrestamoService(categorias, transacciones).obtenerPrestamos(1L);
        assertThat(resultado).hasSize(1);
        assertThat(resultado.get(0).pendiente()).isEqualByComparingTo("38000");
        assertThat(resultado.get(0).devuelto()).isEqualByComparingTo("12000");
    }

    @Test
    void incluyePrestamosRecibidosYExcluyeDevoluciones() {
        CategoriaRepository categorias = mock(CategoriaRepository.class);
        TransaccionRepository transacciones = mock(TransaccionRepository.class);
        Categoria categoria = new Categoria();
        categoria.setActivo(true);
        categoria.setCodigoSistema("PRESTAMO_EGRESO");
        Transaccion recibido = new Transaccion();
        recibido.setId(9L);
        recibido.setTipo(TipoTransaccion.INGRESO);
        recibido.setMonto(new BigDecimal("100000"));
        recibido.setFecha(LocalDate.of(2026, 10, 1));
        recibido.setPrestamoPersona("Juan");
        Transaccion pagoAJuan = new Transaccion();
        pagoAJuan.setId(10L);
        pagoAJuan.setMonto(new BigDecimal("30000"));
        pagoAJuan.setPrestamoOrigen(recibido);
        Transaccion devolucionRecibida = new Transaccion();
        devolucionRecibida.setId(11L);
        devolucionRecibida.setMonto(new BigDecimal("5000"));
        devolucionRecibida.setPrestamoOrigen(new Transaccion());

        when(categorias.findByUserId(1L)).thenReturn(List.of(categoria));
        when(transacciones.findByUser_IdAndCategoria_CodigoSistemaAndTipo(1L, "PRESTAMO_EGRESO", TipoTransaccion.EGRESO))
                .thenReturn(List.of(pagoAJuan));
        when(transacciones.findByUser_IdAndCategoria_CodigoSistemaAndTipo(1L, "PRESTAMO_INGRESO", TipoTransaccion.INGRESO))
                .thenReturn(List.of(recibido, devolucionRecibida));
        when(transacciones.findByUser_IdAndPrestamoOrigenIsNotNull(1L)).thenReturn(List.of(pagoAJuan, devolucionRecibida));

        var resultado = new PrestamoService(categorias, transacciones).obtenerPrestamos(1L);
        assertThat(resultado).hasSize(1);
        assertThat(resultado.get(0).tipo()).isEqualTo(PrestamoService.RECIBIDO);
        assertThat(resultado.get(0).persona()).isEqualTo("Juan");
        assertThat(resultado.get(0).pendiente()).isEqualByComparingTo("70000");
    }

    private static Transaccion cuota(String monto, int totalCuotas, int cuotaActual) {
        Transaccion t = new Transaccion();
        t.setMonto(new BigDecimal(monto));
        t.setTotalCuotas(totalCuotas);
        t.setCuotaActual(cuotaActual);
        return t;
    }

    @Test
    void devolucionEnCuotasConInteresesSaldaElPrestamo() {
        // 48.000 × 12 = 576.000: los 76.000 de más son intereses de la tarjeta.
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"), List.of(cuota("48000", 12, 1))))
                .isEqualByComparingTo("500000");
    }

    @Test
    void devolucionEnCuotasSinInteresesAbsorbeElRedondeo() {
        // 166.666 × 3 = 499.998: los 2 pesos son redondeo de dividir 500.000 en 3.
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"), List.of(cuota("166666", 3, 1))))
                .isEqualByComparingTo("500000");
    }

    @Test
    void devolucionParcialEnCuotasCuentaElTotalDelPlan() {
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"), List.of(cuota("33333", 3, 1))))
                .isEqualByComparingTo("99999");
    }

    @Test
    void devolucionEnCuotasConMontoDevueltoCuentaSoloEseMonto() {
        // Debía 500.000, pagó 45.000 × 12 = 540.000 pero solo 460.000 saldan el préstamo.
        Transaccion plan = cuota("45000", 12, 1);
        plan.setPrestamoMontoDevuelto(new BigDecimal("460000"));
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"), List.of(plan)))
                .isEqualByComparingTo("460000");
    }

    @Test
    void montoDevueltoDeOtraCuotaDelPlanSeCuentaUnaVez() {
        Transaccion primera = cuota("45000", 12, 1);
        Transaccion segunda = cuota("45003", 12, 2);
        segunda.setPrestamoMontoDevuelto(new BigDecimal("460000"));
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"), List.of(primera, segunda)))
                .isEqualByComparingTo("460000");
    }

    @Test
    void cuotasDelMismoPlanSeCuentanUnaVez() {
        assertThat(PrestamoService.devueltoAplicado(new BigDecimal("500000"),
                List.of(cuota("20000", 3, 1), cuota("20002", 3, 2))))
                .isEqualByComparingTo("60000");
    }

    private static Transaccion prestamo(long id, String monto, LocalDate fecha) {
        Transaccion t = new Transaccion();
        t.setId(id);
        t.setMonto(new BigDecimal(monto));
        t.setFecha(fecha);
        return t;
    }

    private static Transaccion devolucion(long id, String monto, LocalDate fecha, Transaccion... prestamos) {
        Transaccion t = prestamo(id, monto, fecha);
        t.setPrestamoOrigen(prestamos[0]);
        t.setPrestamosOrigen(java.util.Set.of(prestamos));
        return t;
    }

    @Test
    void unaDevolucionSeRepartePrimeroAlPrestamoMasAntiguo() {
        // Debo 100 y 50; devuelvo 120: salda los 100 y abona 20 a los 50.
        Transaccion de100 = prestamo(1L, "100", LocalDate.of(2026, 11, 1));
        Transaccion de50 = prestamo(2L, "50", LocalDate.of(2026, 11, 10));
        var devuelto = PrestamoService.devueltoPorPrestamo(List.of(de100, de50),
                List.of(devolucion(3L, "120", LocalDate.of(2026, 11, 20), de50, de100)));
        assertThat(devuelto.get(1L)).isEqualByComparingTo("100");
        assertThat(devuelto.get(2L)).isEqualByComparingTo("20");
    }

    @Test
    void elSobranteDeUnPrestamoPasaAlSiguienteYLasDevolucionesSeAplicanEnOrden() {
        Transaccion de100 = prestamo(1L, "100", LocalDate.of(2026, 11, 1));
        Transaccion de50 = prestamo(2L, "50", LocalDate.of(2026, 11, 10));
        // Primero 60 solo al de 100; después 70 a los dos: 40 terminan el de 100 y 30 van al de 50.
        var devuelto = PrestamoService.devueltoPorPrestamo(List.of(de100, de50), List.of(
                devolucion(4L, "70", LocalDate.of(2026, 11, 25), de100, de50),
                devolucion(3L, "60", LocalDate.of(2026, 11, 15), de100)));
        assertThat(devuelto.get(1L)).isEqualByComparingTo("100");
        assertThat(devuelto.get(2L)).isEqualByComparingTo("30");
    }

    @Test
    void devolucionEnCuotasAVariosPrestamosRepartesuMontoDeclarado() {
        Transaccion de100 = prestamo(1L, "100000", LocalDate.of(2026, 11, 1));
        Transaccion de50 = prestamo(2L, "50000", LocalDate.of(2026, 11, 10));
        Transaccion plan = devolucion(3L, "13000", LocalDate.of(2026, 11, 20), de100, de50);
        plan.setTotalCuotas(12);
        plan.setCuotaActual(1);
        plan.setPrestamoMontoDevuelto(new BigDecimal("120000"));
        Transaccion cuota2 = devolucion(4L, "13002", LocalDate.of(2026, 12, 20), de100, de50);
        cuota2.setTotalCuotas(12);
        cuota2.setCuotaActual(2);
        var devuelto = PrestamoService.devueltoPorPrestamo(List.of(de100, de50), List.of(plan, cuota2));
        assertThat(devuelto.get(1L)).isEqualByComparingTo("100000");
        assertThat(devuelto.get(2L)).isEqualByComparingTo("20000");
    }

    @Test
    void noMuestraPrestamosSiLaCategoriaEstaOculta() {
        CategoriaRepository categorias = mock(CategoriaRepository.class);
        TransaccionRepository transacciones = mock(TransaccionRepository.class);
        when(categorias.findByUserId(1L)).thenReturn(List.of());
        assertThat(new PrestamoService(categorias, transacciones).obtenerPrestamos(1L)).isEmpty();
    }
}
