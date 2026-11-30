package cl.finanzas.personales.service;

import cl.finanzas.personales.dto.TransaccionRequest;
import cl.finanzas.personales.mapper.TransaccionMapper;
import cl.finanzas.personales.model.AppUser;
import cl.finanzas.personales.model.Categoria;
import cl.finanzas.personales.model.Cuenta;
import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.model.Transaccion;
import cl.finanzas.personales.repository.CategoriaRepository;
import cl.finanzas.personales.repository.TransaccionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;

/** Devolver varios préstamos con una sola transacción. */
@ExtendWith(MockitoExtension.class)
class TransaccionServicePrestamoTest {
    private static final Long USER_ID = 1L;

    @Mock private TransaccionRepository transaccionRepository;
    @Mock private CategoriaRepository categoriaRepository;
    @Mock private cl.finanzas.personales.repository.CuentaRepository cuentaRepository;
    @Mock private TransaccionMapper mapper;
    @InjectMocks private TransaccionService transaccionService;

    private Transaccion prestamoDe100;
    private Transaccion prestamoDe50;

    @BeforeEach
    void setUp() {
        AppUser usuario = new AppUser();
        usuario.setId(USER_ID);
        Cuenta cuenta = new Cuenta();
        cuenta.setId(10L);
        Categoria prestamoIngreso = categoria(20L, "PRESTAMO_INGRESO", TipoTransaccion.INGRESO);
        Categoria prestamoEgreso = categoria(21L, "PRESTAMO_EGRESO", TipoTransaccion.EGRESO);

        // Alan me prestó 100 y después 50.
        prestamoDe100 = prestamo(30L, usuario, prestamoIngreso, "100", LocalDate.of(2026, 11, 1));
        prestamoDe50 = prestamo(31L, usuario, prestamoIngreso, "50", LocalDate.of(2026, 11, 10));

        lenient().when(cuentaRepository.findByUserIdAndActivoIsTrue(USER_ID)).thenReturn(List.of(cuenta));
        lenient().when(categoriaRepository.existsByIdAndUserId(21L, USER_ID)).thenReturn(true);
        lenient().when(categoriaRepository.findById(21L)).thenReturn(Optional.of(prestamoEgreso));
        lenient().when(transaccionRepository.findById(30L)).thenReturn(Optional.of(prestamoDe100));
        lenient().when(transaccionRepository.findById(31L)).thenReturn(Optional.of(prestamoDe50));
        lenient().when(transaccionRepository.findByUser_IdAndCategoria_CodigoSistemaAndTipo(
                USER_ID, "PRESTAMO_INGRESO", TipoTransaccion.INGRESO)).thenReturn(List.of(prestamoDe100, prestamoDe50));
        lenient().when(mapper.toEntity(ArgumentMatchers.any(), ArgumentMatchers.any(), ArgumentMatchers.any()))
                .thenAnswer(invocacion -> new Transaccion());
        lenient().when(transaccionRepository.save(ArgumentMatchers.any(Transaccion.class)))
                .thenAnswer(invocacion -> invocacion.getArgument(0));
    }

    @Test
    @DisplayName("Una devolución de 120 a los préstamos de 100 y 50 se guarda con los dos")
    void devolucionAVariosPrestamos() {
        transaccionService.crearTransaccion(USER_ID, devolucion("120", List.of(31L, 30L)));

        ArgumentCaptor<Transaccion> captor = ArgumentCaptor.forClass(Transaccion.class);
        verify(transaccionRepository).save(captor.capture());
        Transaccion guardada = captor.getValue();
        assertThat(guardada.getPrestamosOrigen()).containsExactlyInAnyOrder(prestamoDe100, prestamoDe50);
        // prestamoOrigen queda con el más antiguo, aunque se haya seleccionado al final.
        assertThat(guardada.getPrestamoOrigen()).isSameAs(prestamoDe100);
    }

    @Test
    @DisplayName("No se puede devolver más que lo pendiente de los préstamos seleccionados")
    void rechazaDevolucionMayorQueLoPendiente() {
        assertThatThrownBy(() -> transaccionService.crearTransaccion(USER_ID, devolucion("151", List.of(30L, 31L))))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("préstamos seleccionados");
    }

    @Test
    @DisplayName("Lo ya devuelto por otra devolución reduce lo pendiente")
    void descuentaOtrasDevoluciones() {
        Transaccion anterior = new Transaccion();
        anterior.setId(40L);
        anterior.setMonto(new BigDecimal("120"));
        anterior.setFecha(LocalDate.of(2026, 11, 15));
        anterior.setPrestamoOrigen(prestamoDe100);
        anterior.setPrestamosOrigen(Set.of(prestamoDe100, prestamoDe50));
        lenient().when(transaccionRepository.findByUser_IdAndPrestamoOrigenIsNotNull(USER_ID)).thenReturn(List.of(anterior));

        // Quedan 30 del préstamo de 50.
        assertThatThrownBy(() -> transaccionService.crearTransaccion(USER_ID, devolucion("31", List.of(31L))))
                .isInstanceOf(ResponseStatusException.class);
        transaccionService.crearTransaccion(USER_ID, devolucion("30", List.of(31L)));
    }

    private TransaccionRequest devolucion(String monto, List<Long> prestamos) {
        return new TransaccionRequest(10L, TipoTransaccion.EGRESO, LocalDate.of(2026, 11, 20), YearMonth.of(2026, 11),
                new BigDecimal(monto), 21L, null, MedioPago.DEBITO, null, "", false, null, null, null, null,
                Set.of(), null, null, null, null, prestamos, null);
    }

    private static Categoria categoria(Long id, String codigo, TipoTransaccion tipo) {
        Categoria categoria = new Categoria();
        categoria.setId(id);
        categoria.setActivo(true);
        categoria.setCodigoSistema(codigo);
        categoria.setTipo(tipo);
        return categoria;
    }

    private static Transaccion prestamo(Long id, AppUser usuario, Categoria categoria, String monto, LocalDate fecha) {
        Transaccion prestamo = new Transaccion();
        prestamo.setId(id);
        prestamo.setUser(usuario);
        prestamo.setTipo(TipoTransaccion.INGRESO);
        prestamo.setCategoria(categoria);
        prestamo.setMonto(new BigDecimal(monto));
        prestamo.setFecha(fecha);
        prestamo.setPrestamoPersona("Alan");
        return prestamo;
    }
}
