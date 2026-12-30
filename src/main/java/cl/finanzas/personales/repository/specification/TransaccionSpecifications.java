package cl.finanzas.personales.repository.specification;

import cl.finanzas.personales.dto.TransaccionFiltroQuery;
import cl.finanzas.personales.model.Transaccion;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.JoinType;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.time.YearMonth;

public final class TransaccionSpecifications {

    private TransaccionSpecifications() {
    }

    public static Specification<Transaccion> conFiltros(Long userId, TransaccionFiltroQuery filtros) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();

            predicates.add(cb.equal(root.get("user").get("id"), userId));

            if (filtros.getPeriodoFacturacion() != null) {
                predicates.add(cb.equal(root.get("periodoFacturacion"), filtros.getPeriodoFacturacion()));
            }

            if (filtros.getFecha() != null) {
                predicates.add(cb.equal(root.get("fecha"), filtros.getFecha()));
            }

            if (filtros.getFechaDesde() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("fecha"), filtros.getFechaDesde()));
            }

            if (filtros.getFechaHasta() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("fecha"), filtros.getFechaHasta()));
            }

            if (filtros.getCategoriaId() != null) {
                predicates.add(cb.equal(root.get("categoria").get("id"), filtros.getCategoriaId()));
            }

            if (filtros.getSubcategoriaId() != null) {
                predicates.add(cb.equal(root.get("subcategoria").get("id"), filtros.getSubcategoriaId()));
            }

            if (filtros.getCuentaId() != null) {
                predicates.add(cb.equal(root.get("cuenta").get("id"), filtros.getCuentaId()));
            }

            if (filtros.getComercioId() != null) {
                predicates.add(cb.equal(root.get("comercio").get("id"), filtros.getComercioId()));
            }

            if (filtros.getTipo() != null) {
                predicates.add(cb.equal(root.get("tipo"), filtros.getTipo()));
            }

            if (filtros.getMedio() != null) {
                predicates.add(cb.equal(root.get("medio"), filtros.getMedio()));
            }

            if (filtros.getEsRecurrente() != null) {
                predicates.add(cb.equal(root.get("esRecurrente"), filtros.getEsRecurrente()));
            }

            if (filtros.getMontoMin() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("monto"), filtros.getMontoMin()));
            }

            if (filtros.getMontoMax() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("monto"), filtros.getMontoMax()));
            }

            Predicate busqueda = coincideTexto(root, cb, filtros.getQ());
            if (busqueda != null) {
                predicates.add(busqueda);
            }

            if (filtros.getTagId() != null) {
                predicates.add(cb.equal(root.join("tags").get("id"), filtros.getTagId()));
                if (query != null) {
                    query.distinct(true);
                }
            }

            return cb.and(predicates.toArray(new Predicate[0]));
        };
    }

    /**
     * Búsqueda libre dentro de los demás filtros. Los montos se buscan sin separadores
     * de miles ("6.820" encuentra 6820), y las relaciones opcionales van con LEFT JOIN
     * para no descartar transacciones sin comercio o sin subcategoría.
     */
    private static Predicate coincideTexto(Root<Transaccion> root, CriteriaBuilder cb, String texto) {
        if (texto == null || texto.isBlank()) {
            return null;
        }
        String termino = texto.trim().toLowerCase(Locale.ROOT);
        String patron = "%" + escaparLike(termino) + "%";

        List<Predicate> opciones = new ArrayList<>();
        opciones.add(contiene(cb, root.get("descripcion"), patron));
        opciones.add(contiene(cb, root.get("nombreRecurrente"), patron));
        opciones.add(contiene(cb, root.join("categoria", JoinType.LEFT).get("nombre"), patron));
        opciones.add(contiene(cb, root.join("subcategoria", JoinType.LEFT).get("nombre"), patron));
        opciones.add(contiene(cb, root.join("cuenta", JoinType.LEFT).get("nombre"), patron));
        opciones.add(contiene(cb, root.join("comercio", JoinType.LEFT).get("nombre"), patron));

        String digitos = termino.replaceAll("[.\\s$]", "");
        if (digitos.matches("\\d+(,\\d+)?")) {
            opciones.add(cb.like(root.get("monto").as(String.class), "%" + digitos.replace(',', '.') + "%"));
        }

        return cb.or(opciones.toArray(new Predicate[0]));
    }

    private static Predicate contiene(CriteriaBuilder cb, Expression<String> campo, String patron) {
        return cb.like(cb.lower(campo), patron, '\\');
    }

    private static String escaparLike(String texto) {
        return texto.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    public static Specification<Transaccion> recurrentesParaProyeccion(Long userId) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("user").get("id"), userId),
                cb.isTrue(root.get("esRecurrente")),
                cb.or(
                        cb.isNull(root.get("totalCuotas")),
                        cb.lessThanOrEqualTo(root.<Integer>get("totalCuotas"), 1)
                )
        );
    }

    public static Specification<Transaccion> comprasEnCuotasParaProyeccion(Long userId) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("user").get("id"), userId),
                cb.greaterThan(root.<Integer>get("totalCuotas"), 1)
        );
    }

    /** Transacciones de una cuenta en un periodo, para el cuadre contra el estado de cuenta. */
    public static Specification<Transaccion> paraCuadre(Long userId, Long cuentaId, YearMonth periodo) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("user").get("id"), userId),
                cb.equal(root.get("cuenta").get("id"), cuentaId),
                cb.equal(root.get("periodoFacturacion"), periodo)
        );
    }

    /** Transacciones ya registradas en un periodo, para mezclarlas con la proyección del mes en curso. */
    public static Specification<Transaccion> delPeriodo(Long userId, YearMonth periodo) {
        return (root, query, cb) -> cb.and(
                cb.equal(root.get("user").get("id"), userId),
                cb.equal(root.get("periodoFacturacion"), periodo)
        );
    }
}


