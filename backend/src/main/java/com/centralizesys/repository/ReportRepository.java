package com.centralizesys.repository;

import com.centralizesys.util.Constants;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Month;
import java.util.List;
import java.util.Map;

@Repository
public class ReportRepository {

    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    private static final String INGRESOS_TOTALES = "ingresos_totales";
    private static final String GANANCIA_NETA = "ganancia_neta";
    private static final String PARAM_START_DATETIME = "startDateTime";
    private static final String PARAM_END_DATETIME = "endDateTime";


    public ReportRepository(JdbcTemplate jdbcTemplate) {
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    // --- SARGable ART DATE RANGE HELPERS ---

    private record ArtDateRange(LocalDateTime startDateTime, LocalDateTime endDateTime) {}

    private ArtDateRange buildArtDateRange(Integer year, Integer month, Integer day) {
        if (day != null && month != null) {
            LocalDate d = LocalDate.of(year, month, day);
            return new ArtDateRange(d.atStartOfDay(), d.plusDays(1).atStartOfDay());
        }
        if (month != null) {
            LocalDate firstOfMonth = LocalDate.of(year, month, 1);
            return new ArtDateRange(firstOfMonth.atStartOfDay(), firstOfMonth.plusMonths(1).atStartOfDay());
        }
        LocalDate firstOfYear = LocalDate.of(year, Month.JANUARY, 1);
        return new ArtDateRange(firstOfYear.atStartOfDay(), firstOfYear.plusYears(1).atStartOfDay());
    }

    private MapSqlParameterSource buildRangeParams(ArtDateRange range) {
        return new MapSqlParameterSource()
                .addValue(PARAM_START_DATETIME, range.startDateTime())
                .addValue(PARAM_END_DATETIME, range.endDateTime());
    }

    private Double round2(Double value) {
        if (value == null) return 0.0;
        return Math.round(value * 100.0) / 100.0;
    }

    // --- LEGACY ENDPOINT CONSISTENCY (/api/reportes/ganancias) ---

    public List<Map<String, Object>> getGananciasMensuales(int year) {
        ArtDateRange range = buildArtDateRange(year, null, null);
        // TODO(EPIC): Align return map with EPIC GananciaMesResponse DTO when EPIC merges.
        String sql = """
            WITH GrossDetalles AS (
                SELECT d.venta_id,
                       COALESCE(SUM(d.costo_snapshot * d.cantidad), 0.0) AS cogs_bruto
                FROM detalles_venta d
                WHERE d.anulado = false OR d.anulado IS NULL
                GROUP BY d.venta_id
            ),
            PriorReturnsPerSale AS (
                SELECT dv.venta_id,
                       COALESCE(SUM(dv.monto_reembolsado), 0.0) AS monto_dev,
                       COALESCE(SUM(COALESCE(d.costo_snapshot, 0.0) * dv.cantidad_devuelta), 0.0) AS cogs_dev
                FROM devoluciones_venta dv
                JOIN detalles_venta d ON dv.detalle_venta_id = d.id
                GROUP BY dv.venta_id
            ),
            Events AS (
                -- 1. Finalized commercial deliveries on v.fecha
                SELECT DATE_TRUNC('month', v.fecha) AS mes,
                       v.total_venta AS ingreso_delta,
                       COALESCE(gd.cogs_bruto, 0.0) AS cogs_delta
                FROM ventas v
                LEFT JOIN GrossDetalles gd ON gd.venta_id = v.id
                WHERE (v.estado IN ('ACTIVA', 'DEVUELTA_PARCIAL', 'DEVUELTA_TOTAL')
                       OR (v.estado = 'ANULADA' AND v.fecha_anulacion IS NOT NULL))
                  AND v.fecha >= :startDateTime AND v.fecha < :endDateTime
                UNION ALL
                -- 2. Partial/full returns on dv.fecha_devolucion
                SELECT DATE_TRUNC('month', dv.fecha_devolucion) AS mes,
                       -dv.monto_reembolsado AS ingreso_delta,
                       -(COALESCE(d.costo_snapshot, 0.0) * dv.cantidad_devuelta) AS cogs_delta
                FROM devoluciones_venta dv
                JOIN detalles_venta d ON dv.detalle_venta_id = d.id
                JOIN ventas v ON dv.venta_id = v.id
                WHERE v.estado NOT IN ('PENDIENTE', 'CANCELADA_PENDIENTE')
                  AND NOT (v.estado = 'ANULADA' AND v.fecha_anulacion IS NULL)
                  AND dv.fecha_devolucion >= :startDateTime AND dv.fecha_devolucion < :endDateTime
                UNION ALL
                -- 3. Historical annulments on v.fecha_anulacion (un-returned remaining net)
                SELECT DATE_TRUNC('month', v.fecha_anulacion) AS mes,
                       -(v.total_venta - COALESCE(pr.monto_dev, 0.0)) AS ingreso_delta,
                       -(COALESCE(gd.cogs_bruto, 0.0) - COALESCE(pr.cogs_dev, 0.0)) AS cogs_delta
                FROM ventas v
                LEFT JOIN GrossDetalles gd ON gd.venta_id = v.id
                LEFT JOIN PriorReturnsPerSale pr ON pr.venta_id = v.id
                WHERE v.estado = 'ANULADA'
                  AND v.fecha_anulacion IS NOT NULL
                  AND v.fecha_anulacion >= :startDateTime AND v.fecha_anulacion < :endDateTime
            )
            SELECT mes,
                   ROUND(SUM(ingreso_delta)::numeric, 2) AS ingresos_totales,
                   ROUND(SUM(cogs_delta)::numeric, 2) AS cogs,
                   ROUND((SUM(ingreso_delta) - SUM(cogs_delta))::numeric, 2) AS ganancia_neta,
                   CASE WHEN SUM(ingreso_delta) = 0 THEN 0.0
                        ELSE ((SUM(ingreso_delta) - SUM(cogs_delta)) / SUM(ingreso_delta)) * 100.0
                   END AS margen_porcentaje
            FROM Events
            GROUP BY mes
            HAVING ROUND(SUM(ingreso_delta)::numeric, 2) != 0 OR ROUND(SUM(cogs_delta)::numeric, 2) != 0
            ORDER BY mes ASC
        """;
        return namedJdbcTemplate.queryForList(sql, buildRangeParams(range));
    }

    public Map<String, Object> getGananciaPorMes(int year, int month) {
        ArtDateRange range = buildArtDateRange(year, month, null);
        CommercialAgg agg = queryCommercialAgg(range);
        Double ganancia = round2(agg.ingresos() - agg.cogs());
        Double margen = agg.ingresos() == 0.0 ? 0.0 : (ganancia / agg.ingresos()) * 100.0;
        return Map.of(
                INGRESOS_TOTALES, agg.ingresos(),
                "cogs", agg.cogs(),
                GANANCIA_NETA, ganancia,
                "margen_ganancia_pct", margen
        );
    }

    // --- UNIFIED 3-LENS STATISTICS ---

    /**
     * Calculates the unified 3-lens statistics for a given ART period (yearly, monthly or daily).
     *
     * Lens 1 (Rendimiento Comercial, accrual): sales on v.fecha, net of returns (dv.fecha_devolucion)
     *        and cross-day annulments (v.fecha_anulacion).
     * Lens 2 (Flujo de Caja, cash): money that actually moved in the period, including contra-entries.
     * Lens 3 (Estado Actual, snapshot): unfiltered pending orders, debts and cheques.
     */
    public com.centralizesys.model.sales.ReportesEstadisticasDTO getEstadisticas(Integer year, Integer month, Integer day) {
        ArtDateRange range = buildArtDateRange(year, month, day);
        return new com.centralizesys.model.sales.ReportesEstadisticasDTO(
                queryRendimientoComercial(range),
                queryFlujoDeCaja(range)
        );
    }

    private record CommercialAgg(
            Double ingresos,
            Double cogs,
            Long qty,
            Double ingresosBrutos,
            Double reversasIngresos,
            Double costoBruto,
            Double recuperoCosto,
            Long unidadesVendidasBrutas,
            Long unidadesDevueltas
    ) {}

    private CommercialAgg queryCommercialAgg(ArtDateRange range) {
        MapSqlParameterSource params = buildRangeParams(range);
        String grossSql = """
            WITH GrossDetalles AS (
                SELECT d.venta_id,
                       COALESCE(SUM(d.costo_snapshot * d.cantidad), 0.0) AS cogs_bruto,
                       COALESCE(SUM(d.cantidad), 0) AS qty_bruta
                FROM detalles_venta d
                WHERE d.anulado = false OR d.anulado IS NULL
                GROUP BY d.venta_id
            )
            SELECT COALESCE(SUM(v.total_venta), 0.0) AS ingresos_bruto,
                   COALESCE(SUM(gd.cogs_bruto), 0.0) AS cogs_bruto,
                   COALESCE(SUM(gd.qty_bruta), 0) AS qty_bruta
            FROM ventas v
            LEFT JOIN GrossDetalles gd ON gd.venta_id = v.id
            WHERE (v.estado IN ('ACTIVA', 'DEVUELTA_PARCIAL', 'DEVUELTA_TOTAL')
                   OR (v.estado = 'ANULADA' AND v.fecha_anulacion IS NOT NULL))
              AND v.fecha >= :startDateTime AND v.fecha < :endDateTime
        """;
        String returnsSql = """
            SELECT COALESCE(SUM(dv.monto_reembolsado), 0.0) AS monto_dev,
                   COALESCE(SUM(COALESCE(d.costo_snapshot, 0.0) * dv.cantidad_devuelta), 0.0) AS cogs_dev,
                   COALESCE(SUM(dv.cantidad_devuelta), 0) AS qty_dev
            FROM devoluciones_venta dv
            JOIN detalles_venta d ON dv.detalle_venta_id = d.id
            JOIN ventas v ON dv.venta_id = v.id
            WHERE v.estado NOT IN ('PENDIENTE', 'CANCELADA_PENDIENTE')
              AND NOT (v.estado = 'ANULADA' AND v.fecha_anulacion IS NULL)
              AND dv.fecha_devolucion >= :startDateTime AND dv.fecha_devolucion < :endDateTime
        """;
        String annulsSql = """
            WITH GrossDetalles AS (
                SELECT d.venta_id,
                       COALESCE(SUM(d.costo_snapshot * d.cantidad), 0.0) AS cogs_bruto,
                       COALESCE(SUM(d.cantidad), 0) AS qty_bruta
                FROM detalles_venta d
                WHERE d.anulado = false OR d.anulado IS NULL
                GROUP BY d.venta_id
            ),
            PriorReturnsPerSale AS (
                SELECT dv.venta_id,
                       COALESCE(SUM(dv.monto_reembolsado), 0.0) AS monto_dev,
                       COALESCE(SUM(COALESCE(d.costo_snapshot, 0.0) * dv.cantidad_devuelta), 0.0) AS cogs_dev,
                       COALESCE(SUM(dv.cantidad_devuelta), 0) AS qty_dev
                FROM devoluciones_venta dv
                JOIN detalles_venta d ON dv.detalle_venta_id = d.id
                GROUP BY dv.venta_id
            )
            SELECT COALESCE(SUM(v.total_venta - COALESCE(pr.monto_dev, 0.0)), 0.0) AS ingresos_annul,
                   COALESCE(SUM(COALESCE(gd.cogs_bruto, 0.0) - COALESCE(pr.cogs_dev, 0.0)), 0.0) AS cogs_annul,
                   COALESCE(SUM(COALESCE(gd.qty_bruta, 0) - COALESCE(pr.qty_dev, 0)), 0) AS qty_annul
            FROM ventas v
            LEFT JOIN GrossDetalles gd ON gd.venta_id = v.id
            LEFT JOIN PriorReturnsPerSale pr ON pr.venta_id = v.id
            WHERE v.estado = 'ANULADA'
              AND v.fecha_anulacion IS NOT NULL
              AND v.fecha_anulacion >= :startDateTime AND v.fecha_anulacion < :endDateTime
        """;

        Map<String, Object> grossRow = namedJdbcTemplate.queryForMap(grossSql, params);
        Map<String, Object> retRow = namedJdbcTemplate.queryForMap(returnsSql, params);
        Map<String, Object> annulRow = namedJdbcTemplate.queryForMap(annulsSql, params);

        Double ingresosBrutos = round2(safeDouble(grossRow, "ingresos_bruto"));
        Double reversasIngresos = round2(-(safeDouble(retRow, "monto_dev") + safeDouble(annulRow, "ingresos_annul")));
        Double netIngresos = round2(ingresosBrutos + reversasIngresos);

        Double costoBruto = round2(safeDouble(grossRow, "cogs_bruto"));
        Double recuperoCosto = round2(-(safeDouble(retRow, "cogs_dev") + safeDouble(annulRow, "cogs_annul")));
        Double netCogs = round2(costoBruto + recuperoCosto);

        Long unidadesVendidasBrutas = safeLong(grossRow, "qty_bruta");
        Long unidadesDevueltas = safeLong(retRow, "qty_dev") + safeLong(annulRow, "qty_annul");
        Long netQty = unidadesVendidasBrutas - unidadesDevueltas;

        return new CommercialAgg(
                netIngresos, netCogs, netQty,
                ingresosBrutos, reversasIngresos,
                costoBruto, recuperoCosto,
                unidadesVendidasBrutas, unidadesDevueltas
        );
    }

    private com.centralizesys.model.sales.ReportesEstadisticasDTO.RendimientoComercial queryRendimientoComercial(ArtDateRange range) {
        CommercialAgg agg = queryCommercialAgg(range);
        MapSqlParameterSource params = buildRangeParams(range);

        String purchaseSql = """
            SELECT COALESCE(SUM(dc.cantidad), 0) AS productos_comprados
            FROM compras c
            JOIN detalles_compra dc ON c.id = dc.compra_id
            WHERE c.fecha >= :startDateTime AND c.fecha < :endDateTime
        """;
        Long productosComprados = namedJdbcTemplate.queryForObject(purchaseSql, params, Long.class);

        // Lens 3 Snapshot 1: Unfiltered receivables (uses bound ART today instead of session CURRENT_DATE)
        String debtSql = """
            SELECT
                COALESCE((SELECT SUM(monto_deuda) FROM deudores WHERE estado IN ('PENDIENTE', 'PARCIAL')), 0.0) AS deudas_cta_cte,
                COALESCE((SELECT SUM(monto) FROM alertas_cheques WHERE estado = 'PENDIENTE' AND fecha_cobro >= :today), 0.0) AS cheques_por_cobrar,
                COALESCE((SELECT SUM(monto) FROM alertas_cheques WHERE estado = 'PENDIENTE' AND fecha_cobro < :today), 0.0) AS cheques_expirados
        """;
        Map<String, Object> deudasRow = namedJdbcTemplate.queryForMap(
                debtSql, new MapSqlParameterSource("today", Constants.todayArt()));

        // Lens 3 Snapshot 2: Unfiltered open pending orders pipeline (net unpaid balance + bruto + señas)
        String pendingSnapshotSql = """
            SELECT COUNT(*) AS pedidos_count,
                   COALESCE(SUM(vp.total_venta), 0.0) AS bruto_total,
                   COALESCE(SUM(
                       COALESCE((
                           SELECT SUM(pv.monto)
                           FROM pagos_venta pv
                           JOIN metodos_pago mp ON pv.metodo_pago_id = mp.id
                           WHERE pv.venta_id = vp.id AND pv.anulado = false
                             AND mp.acronimo NOT IN ('DEVOLUCION', 'AJUSTE')
                       ), 0.0) +
                       COALESCE((
                           SELECT SUM(ac.monto)
                           FROM alertas_cheques ac
                           WHERE ac.venta_id = vp.id AND ac.estado = 'PENDIENTE'
                             AND (ac.tipo_origen IS NULL OR ac.tipo_origen != 'DEUDA_FIADO')
                       ), 0.0)
                   ), 0.0) AS senas_total
            FROM ventas vp
            WHERE vp.estado = 'PENDIENTE'
        """;
        Map<String, Object> pendingRow = namedJdbcTemplate.queryForMap(pendingSnapshotSql, new MapSqlParameterSource());

        Double deudasCtaCte = round2(safeDouble(deudasRow, "deudas_cta_cte"));
        Double chequesPorCobrar = round2(safeDouble(deudasRow, "cheques_por_cobrar"));
        Double chequesExpirados = round2(safeDouble(deudasRow, "cheques_expirados"));
        Double deudasTotal = round2(deudasCtaCte + chequesPorCobrar + chequesExpirados);

        Long pedidosCount = safeLong(pendingRow, "pedidos_count");
        Double pedidosBruto = round2(safeDouble(pendingRow, "bruto_total"));
        Double pedidosSenas = round2(safeDouble(pendingRow, "senas_total"));
        Double pedidosNetoPorCobrar = round2(pedidosBruto - pedidosSenas);

        return new com.centralizesys.model.sales.ReportesEstadisticasDTO.RendimientoComercial(
                agg.ingresos(),
                agg.cogs(),
                agg.qty(),
                productosComprados != null ? productosComprados : 0L,
                deudasTotal,
                deudasCtaCte,
                chequesPorCobrar,
                chequesExpirados,
                pedidosNetoPorCobrar,
                pedidosBruto,
                pedidosSenas,
                pedidosCount,
                agg.ingresosBrutos(),
                agg.reversasIngresos(),
                agg.costoBruto(),
                agg.recuperoCosto(),
                agg.unidadesVendidasBrutas(),
                agg.unidadesDevueltas()
        );
    }

    private com.centralizesys.model.sales.ReportesEstadisticasDTO.FlujoDeCaja queryFlujoDeCaja(ArtDateRange range) {
        MapSqlParameterSource params = buildRangeParams(range);
        params.addValue("startDate", range.startDateTime().toLocalDate());
        params.addValue("endDate", range.endDateTime().toLocalDate());

        String cashInBreakdownSql = """
            WITH FilteredPagosVenta AS (
                SELECT pv.es_sena, pv.es_cheque, pv.monto, pv.fecha_pago, pv.anulado, pv.fecha_anulacion
                FROM pagos_venta pv
                JOIN ventas v ON pv.venta_id = v.id
                JOIN metodos_pago mp ON pv.metodo_pago_id = mp.id
                WHERE mp.acronimo NOT IN ('SALDO', 'DEVOLUCION', 'AJUSTE')
                  AND NOT (v.estado IN ('ANULADA', 'CANCELADA_PENDIENTE') AND v.fecha_anulacion IS NULL)
                  AND NOT (pv.anulado = true AND pv.fecha_anulacion IS NULL)
            ),
            VentaPagosNetos AS (
                SELECT fpv.es_cheque,
                       fpv.es_sena,
                       COALESCE(SUM(CASE
                           WHEN fpv.monto > 0 AND fpv.fecha_pago >= :startDateTime AND fpv.fecha_pago < :endDateTime
                           THEN fpv.monto ELSE 0.0 END), 0.0) -
                       COALESCE(SUM(CASE
                           WHEN fpv.monto > 0 AND fpv.anulado = true AND fpv.fecha_anulacion >= :startDateTime AND fpv.fecha_anulacion < :endDateTime
                           THEN fpv.monto ELSE 0.0 END), 0.0) AS net_amount
                FROM FilteredPagosVenta fpv
                GROUP BY fpv.es_cheque, fpv.es_sena
            ),
            ReembolsosPagosNetos AS (
                SELECT COALESCE(SUM(CASE
                           WHEN fpv.monto < 0 AND fpv.fecha_pago >= :startDateTime AND fpv.fecha_pago < :endDateTime
                           THEN fpv.monto ELSE 0.0 END), 0.0) -
                       COALESCE(SUM(CASE
                           WHEN fpv.monto < 0 AND fpv.anulado = true AND fpv.fecha_anulacion >= :startDateTime AND fpv.fecha_anulacion < :endDateTime
                           THEN fpv.monto ELSE 0.0 END), 0.0) AS net_reembolsos
                FROM FilteredPagosVenta fpv
            ),
            DeudaPagosNetos AS (
                SELECT pd.es_cheque,
                       COALESCE(SUM(CASE
                           WHEN pd.fecha_pago >= :startDateTime AND pd.fecha_pago < :endDateTime
                           THEN pd.monto ELSE 0.0 END), 0.0) -
                       COALESCE(SUM(CASE
                           WHEN pd.anulado = true AND pd.fecha_anulacion >= :startDateTime AND pd.fecha_anulacion < :endDateTime
                           THEN pd.monto ELSE 0.0 END), 0.0) AS net_deudas
                FROM pagos_deuda pd
                JOIN deudores d ON pd.deuda_id = d.id
                JOIN metodos_pago mp ON pd.metodo_pago_id = mp.id
                WHERE mp.acronimo NOT IN ('SALDO', 'DEVOLUCION', 'AJUSTE')
                  AND NOT (d.estado = 'ANULADA' AND d.fecha_anulacion IS NULL)
                  AND NOT (pd.anulado = true AND pd.fecha_anulacion IS NULL)
                GROUP BY pd.es_cheque
            ),
            LegacyCheques AS (
                SELECT COALESCE(SUM(ac.monto), 0.0) AS net_cheques
                FROM alertas_cheques ac
                WHERE ac.estado = 'COBRADO'
                  AND ac.pago_venta_id IS NULL
                  AND ac.pago_deuda_id IS NULL
                  AND ac.fecha_cobro >= :startDate AND ac.fecha_cobro < :endDate
            )
            SELECT
                COALESCE((SELECT SUM(net_amount) FROM VentaPagosNetos WHERE es_cheque = false AND es_sena = false), 0.0) AS ingresos_contado,
                COALESCE((SELECT SUM(net_amount) FROM VentaPagosNetos WHERE es_cheque = false AND es_sena = true), 0.0) AS senas_recibidas,
                COALESCE((SELECT SUM(net_deudas) FROM DeudaPagosNetos WHERE es_cheque = false), 0.0) AS ingresos_deudas,
                COALESCE((SELECT SUM(net_amount) FROM VentaPagosNetos WHERE es_cheque = true), 0.0)
                    + COALESCE((SELECT SUM(net_deudas) FROM DeudaPagosNetos WHERE es_cheque = true), 0.0)
                    + COALESCE((SELECT net_cheques FROM LegacyCheques), 0.0) AS ingresos_cheques,
                COALESCE((SELECT net_reembolsos FROM ReembolsosPagosNetos), 0.0) AS reembolsos_efectivo
        """;

        // TODO(EPIC): Defect 2.9 — switch compras SUM to pagos_compra with per-compra fallback for legacy/empty pagos_compra rows.
        String cashOutSql = """
            SELECT
                COALESCE((SELECT SUM(c.total_compra)
                          FROM compras c
                          WHERE c.fecha >= :startDateTime AND c.fecha < :endDateTime), 0.0) +
                COALESCE((SELECT SUM(CASE
                                     WHEN g.fecha_gasto >= :startDateTime AND g.fecha_gasto < :endDateTime
                                     THEN g.monto ELSE 0.0 END) -
                                 SUM(CASE
                                     WHEN g.anulado = true AND g.fecha_anulacion >= :startDateTime AND g.fecha_anulacion < :endDateTime
                                     THEN g.monto ELSE 0.0 END)
                          FROM gastos_caja g
                          WHERE g.categoria = 'Ajuste Importación'
                            AND NOT (g.anulado = true AND g.fecha_anulacion IS NULL)), 0.0) AS egresos_efectivo
        """;

        String gastosVariosSql = """
            SELECT COALESCE(SUM(CASE
                                WHEN g.fecha_gasto >= :startDateTime AND g.fecha_gasto < :endDateTime
                                THEN g.monto ELSE 0.0 END), 0.0) AS gastos_bruto,
                   -COALESCE(SUM(CASE
                                WHEN g.anulado = true AND g.fecha_anulacion >= :startDateTime AND g.fecha_anulacion < :endDateTime
                                THEN g.monto ELSE 0.0 END), 0.0) AS gastos_anul
            FROM gastos_caja g
            WHERE (g.categoria IS NULL OR g.categoria != 'Ajuste Importación')
              AND NOT (g.anulado = true AND g.fecha_anulacion IS NULL)
        """;

        Map<String, Object> cashInRow = namedJdbcTemplate.queryForMap(cashInBreakdownSql, params);
        Double cashOut = namedJdbcTemplate.queryForObject(cashOutSql, params, Double.class);
        Map<String, Object> gastosRow = namedJdbcTemplate.queryForMap(gastosVariosSql, params);

        Double ingresosContado = round2(safeDouble(cashInRow, "ingresos_contado"));
        Double senasRecibidas = round2(safeDouble(cashInRow, "senas_recibidas"));
        Double ingresosDeudas = round2(safeDouble(cashInRow, "ingresos_deudas"));
        Double ingresosCheques = round2(safeDouble(cashInRow, "ingresos_cheques"));
        // Negate signed negative refund contra-entries into outflow magnitude for Dinero Saliente
        Double reembolsosEfectivo = round2(-safeDouble(cashInRow, "reembolsos_efectivo"));
        Double ingresosEfectivo = round2(ingresosContado + ingresosDeudas + senasRecibidas + ingresosCheques);
        Double comprasEfectivo = round2(cashOut != null ? cashOut : 0.0);
        Double egresosEfectivo = round2(comprasEfectivo + reembolsosEfectivo);
        Double gastosVariosBruto = round2(safeDouble(gastosRow, "gastos_bruto"));
        // Contra-entry convention: stored signed <= 0.0 (same as reversasIngresos / recuperoCosto)
        // so net calculation is additive (gastosVariosBruto + gastosVariosAnulaciones), whereas UI
        // formula tips present the intuitive conceptual expression "Registrados - Anulados".
        Double gastosVariosAnulaciones = round2(safeDouble(gastosRow, "gastos_anul"));
        Double gastosVariosEfectivo = round2(gastosVariosBruto + gastosVariosAnulaciones);
        Double balanceNeto = round2(ingresosEfectivo - egresosEfectivo - gastosVariosEfectivo);

        return new com.centralizesys.model.sales.ReportesEstadisticasDTO.FlujoDeCaja(
                ingresosEfectivo,
                egresosEfectivo,
                gastosVariosEfectivo,
                balanceNeto,
                ingresosContado,
                ingresosDeudas,
                senasRecibidas,
                reembolsosEfectivo,
                comprasEfectivo,
                gastosVariosBruto,
                gastosVariosAnulaciones,
                ingresosCheques
        );
    }

    // --- SAFE NULL COERCION HELPERS ---

    private Double safeDouble(Map<String, Object> row, String key) {
        Object val = row.get(key);
        if (val == null) return 0.0;
        return ((Number) val).doubleValue();
    }

    private Long safeLong(Map<String, Object> row, String key) {
        Object val = row.get(key);
        if (val == null) return 0L;
        return ((Number) val).longValue();
    }
}
