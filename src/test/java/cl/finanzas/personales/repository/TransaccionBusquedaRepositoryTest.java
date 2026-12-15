package cl.finanzas.personales.repository;

import cl.finanzas.personales.dto.TransaccionFiltroQuery;
import cl.finanzas.personales.model.AppUser;
import cl.finanzas.personales.model.Categoria;
import cl.finanzas.personales.model.Comercio;
import cl.finanzas.personales.model.Cuenta;
import cl.finanzas.personales.model.MedioPago;
import cl.finanzas.personales.model.TipoTransaccion;
import cl.finanzas.personales.model.Transaccion;
import cl.finanzas.personales.repository.specification.TransaccionSpecifications;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** La búsqueda libre se combina con los demás filtros en la base, no sobre una página ya cargada. */
@DataJpaTest(showSql = false)
class TransaccionBusquedaRepositoryTest {
    @Autowired EntityManager em;
    @Autowired TransaccionRepository repository;

    private AppUser user;
    private Cuenta tenpo;
    private Cuenta falabella;

    @BeforeEach
    void datos() {
        user = usuario("propio@example.com");
        tenpo = cuenta(user, "TC Tenpo");
        falabella = cuenta(user, "Tarjeta Banco Falabella");
        Categoria gustos = categoria(user, "Gustos");
        Categoria obligatorios = categoria(user, "Gastos Obligatorios");
        Comercio panoteca = new Comercio();
        panoteca.setUser(user);
        panoteca.setNombre("BAC Panoteca");
        em.persist(panoteca);

        movimiento(tenpo, "6820", "Agua", null, obligatorios, null);
        movimiento(tenpo, "23638", "Compras en el supermercado", null, gustos, null);
        movimiento(falabella, "113135", "Compra mensual", "Supermercado", null, panoteca);
        movimiento(falabella, "6820", "Otra agua", null, null, null);
        movimiento(cuenta(usuario("ajeno@example.com"), "Ajena"), "6820", "Agua", null, null, null);
        em.flush();
    }

    @Test
    void buscaPorDescripcionSinDistinguirMayusculasDentroDeLaCuentaFiltrada() {
        var filtros = filtros("AGUA");
        filtros.setCuentaId(tenpo.getId());
        assertEquals(List.of("6820.00"), montos(filtros));
    }

    @Test
    void encuentraUnFragmentoEnMedioDeLaDescripcion() {
        assertEquals(List.of("23638.00", "113135.00"), montos(filtros("sup")));
        assertEquals(List.of("23638.00"), montos(filtros("Compras EN el")));
    }

    @Test
    void buscaPorMontoConOSinSeparadorDeMiles() {
        assertEquals(List.of("6820.00", "6820.00"), montos(filtros("6.820")));
        assertEquals(List.of("6820.00", "6820.00"), montos(filtros("6820")));
    }

    @Test
    void buscaPorCategoriaCuentaComercioYRecurrente() {
        assertEquals(List.of("23638.00"), montos(filtros("gustos")));
        assertEquals(List.of("6820.00", "23638.00"), montos(filtros("tenpo")));
        assertEquals(List.of("113135.00"), montos(filtros("panoteca")));
        // Una por la descripción y otra solo por el nombre del recurrente ("Compra mensual").
        assertEquals(List.of("23638.00", "113135.00"), montos(filtros("supermercado")));
    }

    @Test
    void sinTextoNoFiltraYLosComodinesSeTratanComoTexto() {
        assertEquals(4, montos(filtros("  ")).size());
        assertTrue(montos(filtros("%")).isEmpty());
    }

    @Test
    void laPaginaYElOrdenPorCategoriaSiguenFuncionandoConLaBusqueda() {
        var pagina = repository.findAll(
                TransaccionSpecifications.conFiltros(user.getId(), filtros("tenpo")),
                PageRequest.of(0, 1, Sort.by("categoria.nombre")));
        assertEquals(2, pagina.getTotalElements());
        assertEquals("Gastos Obligatorios", pagina.getContent().get(0).getCategoria().getNombre());
    }

    private List<String> montos(TransaccionFiltroQuery filtros) {
        return repository.findAll(TransaccionSpecifications.conFiltros(user.getId(), filtros), Sort.by("monto", "id"))
                .stream().map(t -> t.getMonto().setScale(2).toPlainString()).toList();
    }

    private TransaccionFiltroQuery filtros(String q) {
        var filtros = new TransaccionFiltroQuery();
        filtros.setQ(q);
        return filtros;
    }

    private AppUser usuario(String email) {
        var nuevo = new AppUser();
        nuevo.setEmail(email);
        em.persist(nuevo);
        return nuevo;
    }

    private Cuenta cuenta(AppUser dueno, String nombre) {
        var cuenta = new Cuenta();
        cuenta.setUser(dueno);
        cuenta.setNombre(nombre);
        cuenta.setTipo("CREDITO");
        em.persist(cuenta);
        return cuenta;
    }

    private Categoria categoria(AppUser dueno, String nombre) {
        var categoria = new Categoria();
        categoria.setUser(dueno);
        categoria.setNombre(nombre);
        categoria.setTipo(TipoTransaccion.EGRESO);
        em.persist(categoria);
        return categoria;
    }

    private void movimiento(Cuenta cuenta, String monto, String descripcion, String nombreRecurrente,
                            Categoria categoria, Comercio comercio) {
        var t = new Transaccion();
        t.setUser(cuenta.getUser());
        t.setCuenta(cuenta);
        t.setTipo(TipoTransaccion.EGRESO);
        t.setMedio(MedioPago.CREDITO);
        t.setFecha(LocalDate.of(2026, 12, 1));
        t.setMonto(new BigDecimal(monto));
        t.setDescripcion(descripcion);
        t.setCategoria(categoria);
        t.setComercio(comercio);
        if (nombreRecurrente != null) {
            t.setEsRecurrente(true);
            t.setNombreRecurrente(nombreRecurrente);
        }
        em.persist(t);
    }
}
