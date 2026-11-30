package cl.finanzas.personales.model;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.HashSet;
import java.util.Set;

@Entity
@Table(name = "transaccion")
@Getter
@Setter
public class Transaccion {

    @Id
    @GeneratedValue(strategy = GenerationType.SEQUENCE, generator = "transaccion_seq")
    @SequenceGenerator(name = "transaccion_seq", sequenceName = "transaccion_id_seq", allocationSize = 1)
    private Long id;

    // Relaciones
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "user_id", nullable = false)
    private AppUser user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "cuenta_id", nullable = false)
    private Cuenta cuenta;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private TipoTransaccion tipo;

    @Column(nullable = false)
    private LocalDate fecha;

    @Convert(converter = cl.finanzas.personales.repository.converter.YearMonthAttributeConverter.class)
    @Column(length = 7)
    private YearMonth periodoFacturacion;

    @Column(nullable = false, precision = 14, scale = 2)
    private BigDecimal monto;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "categoria_id")
    private Categoria categoria;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "subcategoria_id")
    private Categoria subcategoria;

    @Enumerated(EnumType.STRING)
    @Column(name = "medio", nullable = false)
    private MedioPago medio;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "comercio_id")
    private Comercio comercio;

    @Column(length = 300)
    private String descripcion;

    @Column(name = "prestamo_persona", length = 120)
    private String prestamoPersona;

    @Column(name = "prestamo_fecha_devolucion")
    private LocalDate prestamoFechaDevolucion;

    /** Parte del préstamo que salda una devolución en cuotas; el resto del plan son intereses. */
    @Column(name = "prestamo_monto_devuelto", precision = 14, scale = 2)
    private BigDecimal prestamoMontoDevuelto;

    /** El préstamo más antiguo que salda esta devolución; null si no es una devolución. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "prestamo_origen_id")
    private Transaccion prestamoOrigen;

    /**
     * Todos los préstamos que salda esta devolución (incluye prestamoOrigen). Lo devuelto se
     * reparte del más antiguo al más nuevo.
     */
    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "transaccion_prestamo_origen",
            joinColumns = @JoinColumn(name = "transaccion_id"),
            inverseJoinColumns = @JoinColumn(name = "prestamo_id")
    )
    private Set<Transaccion> prestamosOrigen = new HashSet<>();

    @Column(name = "es_recurrente", nullable = false)
    private boolean esRecurrente = false;

    @Column(name = "nombre_recurrente", length = 100)
    private String nombreRecurrente;

    @Enumerated(EnumType.STRING)
    @Column(name = "frecuencia_recurrencia", length = 20)
    private FrecuenciaRecurrencia frecuenciaRecurrencia;

    private Integer totalCuotas;

    private Integer cuotaActual;

    /**
     * false deja la transacción fuera de los ingresos y egresos del mes (p. ej. un préstamo que
     * se devuelve a los pocos días), pero sigue moviendo el saldo de la cuenta.
     */
    @Column(name = "incluir_en_totales", nullable = false, columnDefinition = "boolean default true")
    private boolean incluirEnTotales = true;

    @Column(name = "creado_en", nullable = false)
    private LocalDateTime creadoEn = LocalDateTime.now();

    @ManyToMany(fetch = FetchType.LAZY)
    @JoinTable(
            name = "transaccion_tag",
            joinColumns = @JoinColumn(name = "transaccion_id"),
            inverseJoinColumns = @JoinColumn(name = "tag_id")
    )
    private Set<Tag> tags = new HashSet<>();
}
