package com.centralizesys.repository;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.sales.ReportesEstadisticasDTO;
import com.centralizesys.util.Constants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import static org.assertj.core.api.Assertions.assertThat;

class ReportRepositoryTest extends BaseIntegrationTest {

    @Autowired
    private ReportRepository reportRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("getEstadisticas - correctly subtracts active Gastos Varios from Egresos Efectivo")
    void getEstadisticas_includesActiveGastosInCashOut() {
        // Arrange
        int year = 2026;
        int month = 10;
        int day = 15;
        Long userId = createTestUser();

        // Ensure clean state for this day
        jdbcTemplate.update("DELETE FROM compras");
        jdbcTemplate.update("DELETE FROM gastos_caja");

        // 1. Add a purchase (Compra) for $1000 on that day
        jdbcTemplate.update("""
            INSERT INTO compras (proveedor, total_compra, fecha, nro_comprobante, usuario_id) 
            VALUES ('TEST_PROV', 1000.0, '2026-10-15 10:00:00', 'TEST', ?)
        """, userId);

        // 2. Add an active Gasto Vario for $500 on that day
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado)
            VALUES (500.0, 'Luz', '2026-10-15 11:00:00', '2026-10-15 11:00:00', 'Admin', ?, 'Servicios', false)
        """, userId);

        // 3. Add a VOIDED (anulado=true) Gasto Vario for $300 on that day
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado)
            VALUES (300.0, 'Agua', '2026-10-15 12:00:00', '2026-10-15 12:00:00', 'Admin', ?, 'Servicios', true)
        """, userId);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);

        // Assert
        ReportesEstadisticasDTO.FlujoDeCaja fc = dto.getFlujoDeCaja();
        // Egresos (compras) should be 1000
        // Gastos Varios should be 500 (active gasto only)
        // The 300 voided gasto must NOT be included!
        assertThat(fc.getComprasEfectivo()).isEqualTo(1000.0);
        assertThat(fc.getReembolsosEfectivo()).isEqualTo(0.0);
        assertThat(fc.getEgresosEfectivo()).isEqualTo(1000.0);
        assertThat(fc.getGastosVariosBruto()).isEqualTo(500.0);
        assertThat(fc.getGastosVariosAnulaciones()).isEqualTo(0.0);
        assertThat(fc.getGastosVariosEfectivo()).isEqualTo(500.0);
        assertThat(fc.getBalanceNeto()).isEqualTo(-1500.0);
    }

    @Test
    @DisplayName("getEstadisticas - shifts 'Ajuste Importación' gastos to egresosEfectivo")
    void getEstadisticas_shiftsAjusteImportacionToEgresos() {
        // Arrange
        int year = 2026;
        int month = 10;
        int day = 16;
        Long userId = createTestUser();

        jdbcTemplate.update("DELETE FROM compras");
        jdbcTemplate.update("DELETE FROM gastos_caja");

        // 1. Add a purchase (Compra) for $1000
        jdbcTemplate.update("""
            INSERT INTO compras (proveedor, total_compra, fecha, nro_comprobante, usuario_id) 
            VALUES ('TEST_PROV', 1000.0, '2026-10-16 10:00:00', 'TEST', ?)
        """, userId);

        // 2. Add an 'Ajuste Importación' Gasto Vario for $200
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado)
            VALUES (200.0, 'Impuestos aduaneros', '2026-10-16 11:00:00', '2026-10-16 11:00:00', 'Admin', ?, 'Ajuste Importación', false)
        """, userId);

        // 3. Add a VOIDED 'Ajuste Importación' Gasto Vario for $300
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado)
            VALUES (300.0, 'Cancelado por error', '2026-10-16 11:30:00', '2026-10-16 11:30:00', 'Admin', ?, 'Ajuste Importación', true)
        """, userId);

        // 4. Add a normal 'Sueldos' Gasto Vario for $500
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado)
            VALUES (500.0, 'Sueldo', '2026-10-16 12:00:00', '2026-10-16 12:00:00', 'Admin', ?, 'Sueldos', false)
        """, userId);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);

        // Assert
        ReportesEstadisticasDTO.FlujoDeCaja fc = dto.getFlujoDeCaja();

        // Egresos (compras) should be 1000 + 200 (Active Ajuste Importación) = 1200
        // The 300 voided adjustment must be ignored!
        assertThat(fc.getComprasEfectivo()).isEqualTo(1200.0);
        assertThat(fc.getReembolsosEfectivo()).isEqualTo(0.0);
        assertThat(fc.getEgresosEfectivo()).isEqualTo(1200.0);

        // Gastos Varios should only be 500 (Sueldos)
        assertThat(fc.getGastosVariosBruto()).isEqualTo(500.0);
        assertThat(fc.getGastosVariosAnulaciones()).isEqualTo(0.0);
        assertThat(fc.getGastosVariosEfectivo()).isEqualTo(500.0);

        // BalanceNeto = In(0) - Out(1200) - Varios(500) = -1700
        assertThat(fc.getBalanceNeto()).isEqualTo(-1700.0);
    }

    @Test
    @DisplayName("getEstadisticas - ventasPendientes sums PENDIENTE orders in the period without overlap with finalized sales")
    void getEstadisticas_ventasPendientes_noOverlapWithFinalizedSales() {
        // Arrange
        int year = 2026;
        int month = 11;
        int day = 5;

        // Clean up relevant data for this isolated date
        jdbcTemplate.update("DELETE FROM ventas WHERE fecha::date = '2026-11-05' OR fecha_creacion::date = '2026-11-05'");

        // Insert 1 finalized venta for $500 on 2026-11-05
        jdbcTemplate.update("""
            INSERT INTO ventas (fecha, total_venta, estado)
            VALUES ('2026-11-05 10:00:00', 500.0, 'ACTIVA')
        """);

        // Insert 1 PENDIENTE venta for $300 on 2026-11-05
        jdbcTemplate.update("""
            INSERT INTO ventas (fecha, fecha_creacion, cliente_nombre, total_venta, estado)
            VALUES ('2026-11-05 11:00:00', '2026-11-05 11:00:00', 'Cliente Test', 300.0, 'PENDIENTE')
        """);

        // Insert 1 FINALIZADA venta_pendiente is equivalent to an ACTIVA venta created in the past but finalized now
        jdbcTemplate.update("""
            INSERT INTO ventas (fecha, fecha_creacion, cliente_nombre, total_venta, estado)
            VALUES ('2026-11-05 12:00:00', '2026-11-05 10:00:00', 'Cliente Test 2', 200.0, 'ACTIVA')
        """);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);
        ReportesEstadisticasDTO.RendimientoComercial rc = dto.getRendimientoComercial();

        // Assert — ingresos (finalized) now includes both ACTIVA sales (500 + 200)
        assertThat(rc.getIngresosVentas()).isEqualTo(700.0);

        // Lens 3 Snapshot: ventasPendientes must include ONLY the PENDIENTE order ($300), NOT the ACTIVA one
        assertThat(rc.getVentasPendientes()).isEqualTo(300.0);
        assertThat(rc.getPedidosPendientesBruto()).isEqualTo(300.0);
        assertThat(rc.getPedidosPendientesSenas()).isEqualTo(0.0);
        assertThat(rc.getPedidosPendientesCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("getEstadisticas - ventasPendientes is zero when no pending orders exist")
    void getEstadisticas_ventasPendientes_zeroWhenNoPendingOrders() {
        // Clean slate has no pending orders
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(1990, 1, null);

        ReportesEstadisticasDTO.RendimientoComercial rc = dto.getRendimientoComercial();
        assertThat(rc.getVentasPendientes()).isEqualTo(0.0);
        assertThat(rc.getPedidosPendientesBruto()).isEqualTo(0.0);
        assertThat(rc.getPedidosPendientesSenas()).isEqualTo(0.0);
        assertThat(rc.getPedidosPendientesCount()).isZero();
    }

    @Test
    @DisplayName("getEstadisticas - pending sale deposits go to FlujoDeCaja senasRecibidas and Lens 3 snapshot without inflating ingresosVentas")
    void getEstadisticas_ventasPendientes_deductsPaymentsWithoutInflatingIngresos() {
        // Arrange
        int year = 2026;
        int month = 12;
        int day = 10;

        // 1 Active Sale for $1000
        jdbcTemplate.update("""
            INSERT INTO ventas (fecha, fecha_creacion, cliente_nombre, total_venta, estado)
            VALUES ('2026-12-10 10:00:00', '2026-12-10 10:00:00', 'Active Client', 1000.0, 'ACTIVA')
        """);

        // 1 Pending Sale for $500
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, cliente_nombre, total_venta, estado)
            VALUES (9999, '2026-12-10 11:00:00', '2026-12-10 11:00:00', 'Pending Client', 500.0, 'PENDIENTE')
        """);

        // A $100 cash deposit (es_sena = true) for the pending sale
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena)
            VALUES (9999, 1, 100.0, '2026-12-10 11:30:00', false, true)
        """);

        // A $50 pending cheque for the pending sale
        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, monto, fecha_cobro, estado)
            VALUES (9999, 50.0, '2026-12-20', 'PENDIENTE')
        """);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);
        ReportesEstadisticasDTO.RendimientoComercial rc = dto.getRendimientoComercial();
        ReportesEstadisticasDTO.FlujoDeCaja fc = dto.getFlujoDeCaja();

        // Assert — Lens 1 Accrual Revenue ONLY includes finalized ACTIVA sale ($1000), NOT pending deposit
        assertThat(rc.getIngresosVentas()).isEqualTo(1000.0);

        // Lens 2 Cash Flow captures the $100 advance deposit under senasRecibidas
        assertThat(fc.getSenasRecibidas()).isEqualTo(100.0);
        assertThat(fc.getIngresosEfectivo()).isEqualTo(100.0);

        // Lens 3 Pending Snapshot: bruto 500 - (100 cash + 50 cheque) = 350 net por cobrar
        assertThat(rc.getPedidosPendientesBruto()).isEqualTo(500.0);
        assertThat(rc.getPedidosPendientesSenas()).isEqualTo(150.0);
        assertThat(rc.getVentasPendientes()).isEqualTo(350.0);
        assertThat(rc.getPedidosPendientesCount()).isEqualTo(1L);
    }

    @Test
    @DisplayName("getEstadisticas - prevents double counting when a cheque is cashed for a pending sale")
    void getEstadisticas_ventasPendientes_noDoubleCountsCashedChecks() {
        // Arrange
        int year = 2026;
        int month = 1;
        int day = 10;

        // Pending Sale for $1000
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, cliente_nombre, total_venta, estado)
            VALUES (8888, '2026-01-10 11:00:00', '2026-01-10 11:00:00', 'Pending Client', 1000.0, 'PENDIENTE')
        """);

        // A $200 cashed-in cheque. It creates both a pagos_venta (es_sena=true, es_cheque=true) and a COBRADO alerta_cheque.
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (id, venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena, es_cheque)
            VALUES (777, 8888, 1, 200.0, '2026-01-10 11:30:00', false, true, true)
        """);

        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, pago_venta_id, monto, fecha_cobro, estado)
            VALUES (8888, 777, 200.0, '2026-01-10', 'COBRADO')
        """);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);
        ReportesEstadisticasDTO.RendimientoComercial rc = dto.getRendimientoComercial();
        ReportesEstadisticasDTO.FlujoDeCaja fc = dto.getFlujoDeCaja();

        // Assert: Pending order has 0 accrual revenue until finalized; FlujoDeCaja routes cashed cheque into ingresosCheques once
        assertThat(rc.getIngresosVentas()).isEqualTo(0.0);
        assertThat(fc.getSenasRecibidas()).isEqualTo(0.0);
        assertThat(fc.getIngresosCheques()).isEqualTo(200.0);
        assertThat(fc.getIngresosEfectivo()).isEqualTo(200.0);

        // Lens 3 Snapshot: ventasPendientes = 1000 - 200 = 800 (not 600!)
        assertThat(rc.getPedidosPendientesSenas()).isEqualTo(200.0);
        assertThat(rc.getVentasPendientes()).isEqualTo(800.0);
    }

    @Test
    @DisplayName("getEstadisticas - correctly separates granular debt values")
    void getEstadisticas_granularDebts() {
        LocalDate todayArt = Constants.todayArt();

        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (1010, ?, 500.0, 'ACTIVA')
        """, Constants.nowArt());

        // Fiado: $300
        jdbcTemplate.update("""
            INSERT INTO deudores (venta_id, cliente_nombre, fecha_deuda, monto_deuda, estado) 
            VALUES (1010, 'Test', ?, 300.0, 'PENDIENTE')
        """, Constants.nowArt());

        // Pending Cheque (Future): $400
        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, monto, fecha_cobro, estado)
            VALUES (1010, 400.0, ?, 'PENDIENTE')
        """, todayArt.plusDays(10));

        // Expired Cheque (Past): $150
        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, monto, fecha_cobro, estado)
            VALUES (1010, 150.0, ?, 'PENDIENTE')
        """, todayArt.minusDays(10));

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(2026, 5, 5);
        ReportesEstadisticasDTO.RendimientoComercial rc = dto.getRendimientoComercial();

        // Assert
        assertThat(rc.getDeudasCtaCte()).isEqualTo(300.0);
        assertThat(rc.getChequesPorCobrar()).isEqualTo(400.0);
        assertThat(rc.getChequesExpirados()).isEqualTo(150.0);
        assertThat(rc.getDeudasPendientes()).isEqualTo(850.0);
    }

    @Test
    @DisplayName("getEstadisticas - calculates product volumes correctly excluding pending and returned items")
    void getEstadisticas_calculatesProductVolumesCorrectly() {
        int year = 2026;
        int month = 2;
        int day = 20;
        Long userId = createTestUser();

        // Product
        jdbcTemplate.update("""
            INSERT INTO productos (id, descripcion, codigo, precio_costo, precio_minorista, creado_por, actualizado_por) 
            VALUES (888, 'ProdTest', 'COD1', 10.0, 20.0, ?, ?)
        """, userId, userId);

        // Finalized sale with 5 items
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (5555, '2026-02-20 10:00:00', 500.0, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO detalles_venta (id, venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal)
            VALUES (555, 5555, 888, 'ProdTest', 'COD1', 5, 10, 10, 10, 50)
        """);
        // 2 items returned on the same ART day
        jdbcTemplate.update("""
            INSERT INTO devoluciones_venta (venta_id, detalle_venta_id, cantidad_devuelta, monto_reembolsado, tipo_reembolso, fecha_devolucion, creado_por, actualizado_por)
            VALUES (5555, 555, 2, 20, 'EFECTIVO', '2026-02-20 15:00:00', ?, ?)
        """, userId, userId);

        // Pending sale with 10 items (should NOT be counted)
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (6666, '2026-02-20 11:00:00', 1000.0, 'PENDIENTE')
        """);
        jdbcTemplate.update("""
            INSERT INTO detalles_venta (id, venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal)
            VALUES (666, 6666, 888, 'ProdTest', 'COD1', 10, 10, 10, 10, 100)
        """);

        // Purchase with 20 items
        jdbcTemplate.update("""
            INSERT INTO compras (id, proveedor, total_compra, fecha, nro_comprobante, usuario_id) 
            VALUES (7777, 'TEST_PROV', 200.0, '2026-02-20 10:00:00', 'TEST', ?)
        """, userId);
        jdbcTemplate.update("""
            INSERT INTO detalles_compra (compra_id, producto_id, cantidad, costo_unitario, subtotal)
            VALUES (7777, 888, 20, 10, 200)
        """);

        // Act
        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(year, month, day);

        // Assert
        // Vendidos = 5 (sold) - 2 (returned) = 3. The 10 pending are ignored.
        assertThat(dto.getRendimientoComercial().getProductosVendidos()).isEqualTo(3L);
        // Comprados = 20
        assertThat(dto.getRendimientoComercial().getProductosComprados()).isEqualTo(20L);
    }

    // --- NEW HOTFIX V12 IMMUTABLE LEDGER, TIMEZONE & PRECISION ITs ---

    @Test
    @DisplayName("Cross-day sale annulment (EFECTIVO vs SALDO) leaves Day 1 immutable and records contra-entries on Day 2")
    void crossDayAnnulment_LeavesDay1Immutable_AndPostsContraEntriesOnDay2() {
        Long userId = createTestUser();
        jdbcTemplate.update("""
            INSERT INTO productos (id, descripcion, codigo, precio_costo, precio_minorista, creado_por, actualizado_por)
            VALUES (901, 'Item A', 'COD-A', 200.0, 500.0, ?, ?)
        """, userId, userId);

        // Day 1 (2026-04-01): Two $500 sales paid in Efectivo (sale 1 voided EFECTIVO on Day 2, sale 2 voided SALDO on Day 2)
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, total_venta, estado, fecha_anulacion, tipo_reembolso_anulacion)
            VALUES (9001, '2026-04-01 10:00:00', '2026-04-01 10:00:00', 500.0, 'ANULADA', '2026-04-02 11:00:00', 'EFECTIVO'),
                   (9002, '2026-04-01 12:00:00', '2026-04-01 12:00:00', 500.0, 'ANULADA', '2026-04-02 14:00:00', 'SALDO')
        """);
        jdbcTemplate.update("""
            INSERT INTO detalles_venta (venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal)
            VALUES (9001, 901, 'Item A', 'COD-A', 1, 500.0, 500.0, 200.0, 500.0),
                   (9002, 901, 'Item A', 'COD-A', 1, 500.0, 500.0, 200.0, 500.0)
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena)
            VALUES (9001, 1, 500.0, '2026-04-01 10:00:00', false, false),
                   (9002, 1, 500.0, '2026-04-01 12:00:00', false, false),
                   (9001, 1, -500.0, '2026-04-02 11:00:00', false, false)
        """);

        // Day 1 remains intact
        ReportesEstadisticasDTO day1 = reportRepository.getEstadisticas(2026, 4, 1);
        assertRendimientoMontos(day1.getRendimientoComercial(), 1000.0, 0.0, 1000.0, 400.0, 0.0, 400.0);
        assertRendimientoUnidades(day1.getRendimientoComercial(), 2L, 0L, 2L);
        assertThat(day1.getFlujoDeCaja().getIngresosContado()).isEqualTo(1000.0);
        assertThat(day1.getFlujoDeCaja().getReembolsosEfectivo()).isEqualTo(0.0);
        assertThat(day1.getFlujoDeCaja().getEgresosEfectivo()).isEqualTo(0.0);
        assertThat(day1.getFlujoDeCaja().getIngresosEfectivo()).isEqualTo(1000.0);

        // Day 2 reverses both sales in Accrual (-1000) and moves ONLY EFECTIVO refund to Dinero Saliente (+500 outflow magnitude)
        ReportesEstadisticasDTO day2 = reportRepository.getEstadisticas(2026, 4, 2);
        assertRendimientoMontos(day2.getRendimientoComercial(), 0.0, -1000.0, -1000.0, 0.0, -400.0, -400.0);
        assertRendimientoUnidades(day2.getRendimientoComercial(), 0L, 2L, -2L);
        assertThat(day2.getFlujoDeCaja().getIngresosContado()).isEqualTo(0.0);
        assertThat(day2.getFlujoDeCaja().getIngresosEfectivo()).isEqualTo(0.0);
        assertThat(day2.getFlujoDeCaja().getComprasEfectivo()).isEqualTo(0.0);
        assertThat(day2.getFlujoDeCaja().getReembolsosEfectivo()).isEqualTo(500.0);
        assertThat(day2.getFlujoDeCaja().getEgresosEfectivo()).isEqualTo(500.0);
        assertThat(day2.getFlujoDeCaja().getBalanceNeto()).isEqualTo(-500.0);
    }

    private static void assertRendimientoMontos(
            ReportesEstadisticasDTO.RendimientoComercial r,
            Double ingresosBrutos,
            Double reversasIngresos,
            Double ingresosVentas,
            Double costoBruto,
            Double recuperoCosto,
            Double costoTotalVendido) {
        assertThat(r.getIngresosBrutos()).isEqualTo(ingresosBrutos);
        assertThat(r.getReversasIngresos()).isEqualTo(reversasIngresos);
        assertThat(r.getIngresosVentas()).isEqualTo(ingresosVentas);
        assertThat(r.getCostoBruto()).isEqualTo(costoBruto);
        assertThat(r.getRecuperoCosto()).isEqualTo(recuperoCosto);
        assertThat(r.getCostoTotalVendido()).isEqualTo(costoTotalVendido);
    }

    private static void assertRendimientoUnidades(
            ReportesEstadisticasDTO.RendimientoComercial r,
            Long vendidasBrutas,
            Long devueltas,
            Long netas) {
        assertThat(r.getUnidadesVendidasBrutas()).isEqualTo(vendidasBrutas);
        assertThat(r.getUnidadesDevueltas()).isEqualTo(devueltas);
        assertThat(r.getProductosVendidos()).isEqualTo(netas);
    }

    @Test
    @DisplayName("Cross-month partial and total returns (DEVUELTA_TOTAL) assign revenue/COGS deltas to return months")
    void crossMonthReturnsAndDevueltaTotal_ReconcilePerEventMonth() {
        Long userId = createTestUser();
        jdbcTemplate.update("""
            INSERT INTO productos (id, descripcion, codigo, precio_costo, precio_minorista, creado_por, actualizado_por)
            VALUES (902, 'Item B', 'COD-B', 50.0, 100.0, ?, ?)
        """, userId, userId);

        // Month 1 (Jan 2026): 3 units sold ($300, COGS $150)
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, total_venta, estado)
            VALUES (9010, '2026-01-15 10:00:00', '2026-01-15 10:00:00', 300.0, 'DEVUELTA_TOTAL')
        """);
        jdbcTemplate.update("""
            INSERT INTO detalles_venta (id, venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal)
            VALUES (9011, 9010, 902, 'Item B', 'COD-B', 3, 100.0, 100.0, 50.0, 300.0)
        """);
        // Month 2 (Feb 2026): 1 unit returned ($100, COGS $50)
        jdbcTemplate.update("""
            INSERT INTO devoluciones_venta (venta_id, detalle_venta_id, cantidad_devuelta, monto_reembolsado, tipo_reembolso, fecha_devolucion, creado_por, actualizado_por)
            VALUES (9010, 9011, 1, 100.0, 'SALDO', '2026-02-10 10:00:00', ?, ?)
        """, userId, userId);
        // Month 3 (Mar 2026): remaining 2 units returned ($200, COGS $100) -> DEVUELTA_TOTAL
        jdbcTemplate.update("""
            INSERT INTO devoluciones_venta (venta_id, detalle_venta_id, cantidad_devuelta, monto_reembolsado, tipo_reembolso, fecha_devolucion, creado_por, actualizado_por)
            VALUES (9010, 9011, 2, 200.0, 'EFECTIVO', '2026-03-05 16:00:00', ?, ?)
        """, userId, userId);

        ReportesEstadisticasDTO jan = reportRepository.getEstadisticas(2026, 1, null);
        assertThat(jan.getRendimientoComercial().getIngresosVentas()).isEqualTo(300.0);
        assertThat(jan.getRendimientoComercial().getCostoTotalVendido()).isEqualTo(150.0);
        assertThat(jan.getRendimientoComercial().getProductosVendidos()).isEqualTo(3L);

        ReportesEstadisticasDTO feb = reportRepository.getEstadisticas(2026, 2, null);
        assertThat(feb.getRendimientoComercial().getIngresosBrutos()).isEqualTo(0.0);
        assertThat(feb.getRendimientoComercial().getReversasIngresos()).isEqualTo(-100.0);
        assertThat(feb.getRendimientoComercial().getIngresosVentas()).isEqualTo(-100.0);
        assertThat(feb.getRendimientoComercial().getCostoTotalVendido()).isEqualTo(-50.0);
        assertThat(feb.getRendimientoComercial().getUnidadesVendidasBrutas()).isZero();
        assertThat(feb.getRendimientoComercial().getUnidadesDevueltas()).isEqualTo(1L);
        assertThat(feb.getRendimientoComercial().getProductosVendidos()).isEqualTo(-1L);

        ReportesEstadisticasDTO mar = reportRepository.getEstadisticas(2026, 3, null);
        assertThat(mar.getRendimientoComercial().getIngresosBrutos()).isEqualTo(0.0);
        assertThat(mar.getRendimientoComercial().getReversasIngresos()).isEqualTo(-200.0);
        assertThat(mar.getRendimientoComercial().getIngresosVentas()).isEqualTo(-200.0);
        assertThat(mar.getRendimientoComercial().getCostoTotalVendido()).isEqualTo(-100.0);
        assertThat(mar.getRendimientoComercial().getUnidadesVendidasBrutas()).isZero();
        assertThat(mar.getRendimientoComercial().getUnidadesDevueltas()).isEqualTo(2L);
        assertThat(mar.getRendimientoComercial().getProductosVendidos()).isEqualTo(-2L);

        // Full year 2026 nets to exactly 0
        var monthly = reportRepository.getGananciasMensuales(2026);
        double netYearIngresos = monthly.stream().mapToDouble(r -> ((Number) r.get("ingresos_totales")).doubleValue()).sum();
        assertThat(netYearIngresos).isEqualTo(0.0);
    }

    @Test
    @DisplayName("Cross-day cancelarPendiente, anularPago, anularGasto & pagos_deuda void keep Day 1 unchanged and net on Day 2")
    void crossDayReversals_PendingCancelPaymentGastoAndDebtPayment_PostOnAnulacionDate() {
        Long userId = createTestUser();

        // Pending sale with $250 deposit on Day 1 (2026-06-01), cancelled with EFECTIVO contra-entry on Day 2 (2026-06-02)
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, total_venta, estado, fecha_anulacion, tipo_reembolso_anulacion)
            VALUES (9020, '2026-06-01 09:00:00', '2026-06-01 09:00:00', 500.0, 'CANCELADA_PENDIENTE', '2026-06-02 10:00:00', 'EFECTIVO')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena)
            VALUES (9020, 1, 250.0, '2026-06-01 09:00:00', false, true),
                   (9020, 1, -250.0, '2026-06-02 10:00:00', false, true)
        """);

        // Open pending sale with a $100 payment on Day 1 annulled directly via anularPago on Day 2
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, total_venta, estado)
            VALUES (9021, '2026-06-01 11:00:00', '2026-06-01 11:00:00', 400.0, 'PENDIENTE')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, fecha_anulacion, es_sena)
            VALUES (9021, 1, 100.0, '2026-06-01 11:00:00', true, '2026-06-02 11:00:00', true)
        """);

        // Active sale with debt payment of $80 on Day 1 annulled on Day 2
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (9022, '2026-05-01 10:00:00', 200.0, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO deudores (id, venta_id, cliente_nombre, monto_deuda, fecha_deuda, estado)
            VALUES (9023, 9022, 'Debtor', 200.0, '2026-05-01 10:00:00', 'PENDIENTE')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_deuda (deuda_id, metodo_pago_id, monto, fecha_pago, anulado, fecha_anulacion, usuario_id)
            VALUES (9023, 1, 80.0, '2026-06-01 12:00:00', true, '2026-06-02 12:00:00', ?)
        """, userId);

        // Gasto vario of $60 on Day 1 annulled on Day 2
        jdbcTemplate.update("""
            INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado, fecha_anulacion)
            VALUES (60.0, 'Error', '2026-06-01 13:00:00', '2026-06-01 13:00:00', 'Admin', ?, 'Otros', true, '2026-06-02 13:00:00')
        """, userId);

        // Day 1 sees all original positive entries + expense
        ReportesEstadisticasDTO day1 = reportRepository.getEstadisticas(2026, 6, 1);
        assertThat(day1.getFlujoDeCaja().getSenasRecibidas()).isEqualTo(350.0);
        assertThat(day1.getFlujoDeCaja().getIngresosDeudas()).isEqualTo(80.0);
        assertThat(day1.getFlujoDeCaja().getGastosVariosBruto()).isEqualTo(60.0);
        assertThat(day1.getFlujoDeCaja().getGastosVariosAnulaciones()).isEqualTo(0.0);
        assertThat(day1.getFlujoDeCaja().getGastosVariosEfectivo()).isEqualTo(60.0);
        assertThat(day1.getFlujoDeCaja().getBalanceNeto()).isEqualTo(370.0);

        // Day 2 absorbs every reversal symmetrically under Option 2 (reembolsosEfectivo outflow in Dinero Saliente)
        ReportesEstadisticasDTO day2 = reportRepository.getEstadisticas(2026, 6, 2);
        assertThat(day2.getFlujoDeCaja().getReembolsosEfectivo()).isEqualTo(250.0);
        assertThat(day2.getFlujoDeCaja().getComprasEfectivo()).isEqualTo(0.0);
        assertThat(day2.getFlujoDeCaja().getEgresosEfectivo()).isEqualTo(250.0);
        assertThat(day2.getFlujoDeCaja().getSenasRecibidas()).isEqualTo(-100.0);
        assertThat(day2.getFlujoDeCaja().getIngresosDeudas()).isEqualTo(-80.0);
        assertThat(day2.getFlujoDeCaja().getIngresosEfectivo()).isEqualTo(-180.0);
        assertThat(day2.getFlujoDeCaja().getGastosVariosBruto()).isEqualTo(0.0);
        assertThat(day2.getFlujoDeCaja().getGastosVariosAnulaciones()).isEqualTo(-60.0);
        assertThat(day2.getFlujoDeCaja().getGastosVariosEfectivo()).isEqualTo(-60.0);
        assertThat(day2.getFlujoDeCaja().getBalanceNeto()).isEqualTo(-370.0);
    }

    @Test
    @DisplayName("VULN-08: pagos_deuda recorded with internal DEVOLUCION method are excluded from FlujoDeCaja")
    void vuln08_DevolucionDebtOffset_ExcludedFromCashFlow() {
        Long userId = createTestUser();
        Long devolucionMethodId = jdbcTemplate.queryForObject(
                "SELECT id FROM metodos_pago WHERE acronimo = 'DEVOLUCION'", Long.class);

        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (9030, '2026-07-01 10:00:00', 500.0, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO deudores (id, venta_id, cliente_nombre, monto_deuda, fecha_deuda, estado)
            VALUES (9031, 9030, 'Fiado Client', 300.0, '2026-07-01 10:00:00', 'PARCIAL')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_deuda (deuda_id, metodo_pago_id, monto, fecha_pago, anulado, usuario_id)
            VALUES (9031, ?, 200.0, '2026-07-01 11:00:00', false, ?)
        """, devolucionMethodId, userId);

        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(2026, 7, 1);
        assertThat(dto.getFlujoDeCaja().getIngresosDeudas()).isEqualTo(0.0);
        assertThat(dto.getFlujoDeCaja().getIngresosEfectivo()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("VULN-12: Legacy ANULADA debt (fecha_anulacion IS NULL) excludes pagos_deuda, whereas timestamped annulment preserves historical cash")
    void vuln12_DeudoresFechaAnulacion_LegacyVsImmutable() {
        Long userId = createTestUser();
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (9040, '2026-08-01 10:00:00', 500.0, 'ANULADA'),
                   (9041, '2026-08-01 10:00:00', 500.0, 'ANULADA')
        """);
        // Legacy ANULADA debt without fecha_anulacion (should be excluded)
        jdbcTemplate.update("""
            INSERT INTO deudores (id, venta_id, cliente_nombre, monto_deuda, fecha_deuda, estado, fecha_anulacion)
            VALUES (9042, 9040, 'Legacy Void', 300.0, '2026-08-01 10:00:00', 'ANULADA', NULL),
                   (9043, 9041, 'Hotfix Void', 300.0, '2026-08-01 10:00:00', 'ANULADA', '2026-08-03 10:00:00')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_deuda (deuda_id, metodo_pago_id, monto, fecha_pago, anulado, usuario_id)
            VALUES (9042, 1, 100.0, '2026-08-02 10:00:00', false, ?),
                   (9043, 1, 150.0, '2026-08-02 12:00:00', false, ?)
        """, userId, userId);

        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(2026, 8, 2);
        assertThat(dto.getFlujoDeCaja().getIngresosDeudas()).isEqualTo(150.0);
    }

    @Test
    @DisplayName("ART 23:30 cutoff: late-night ART sale belongs to same ART day and is excluded from next day")
    void artLateNightCutoff_BelongsToSameArtDay() {
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (9050, '2026-03-10 23:30:00', 750.0, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena)
            VALUES (9050, 1, 750.0, '2026-03-10 23:30:00', false, false)
        """);

        ReportesEstadisticasDTO march10 = reportRepository.getEstadisticas(2026, 3, 10);
        assertThat(march10.getRendimientoComercial().getIngresosVentas()).isEqualTo(750.0);
        assertThat(march10.getFlujoDeCaja().getIngresosContado()).isEqualTo(750.0);

        ReportesEstadisticasDTO march11 = reportRepository.getEstadisticas(2026, 3, 11);
        assertThat(march11.getRendimientoComercial().getIngresosVentas()).isEqualTo(0.0);
        assertThat(march11.getFlujoDeCaja().getIngresosContado()).isEqualTo(0.0);
    }

    @Test
    @DisplayName("NUMERIC(12,2): high-value monetary sums preserve exact decimal precision without float4 drift")
    void numericPrecision_HighValueSumsHaveZeroFloatDrift() {
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, total_venta, estado)
            VALUES (9060, '2026-09-01 10:00:00', 12345678.91, 'ACTIVA'),
                   (9061, '2026-09-01 11:00:00', 9876543.21, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena)
            VALUES (9060, 1, 12345678.91, '2026-09-01 10:00:00', false, false),
                   (9061, 1, 9876543.21, '2026-09-01 11:00:00', false, false)
        """);

        ReportesEstadisticasDTO dto = reportRepository.getEstadisticas(2026, 9, 1);
        assertThat(dto.getRendimientoComercial().getIngresosVentas()).isEqualTo(22222222.12);
        assertThat(dto.getFlujoDeCaja().getIngresosContado()).isEqualTo(22222222.12);
    }

    @Test
    @DisplayName("Option 2 Cheques: isolates ACTIVA, PENDIENTE, DEUDA_FIADO & legacy cheques into ingresosCheques and keeps Day 1 immutable after undo")
    void option2Cheques_SplitsAllThreeChequeOriginsAndPreservesImmutabilityAfterUndo() {
        Long userId = createTestUser();

        // Day 1 (2026-11-15): mixed cash + all 3 cheque origins + legacy cheque
        jdbcTemplate.update("""
            INSERT INTO ventas (id, fecha, fecha_creacion, total_venta, estado)
            VALUES (9101, '2026-11-15 10:00:00', '2026-11-15 10:00:00', 1300.0, 'ACTIVA'),
                   (9102, '2026-11-15 11:00:00', '2026-11-15 11:00:00', 500.0, 'PENDIENTE'),
                   (9103, '2026-11-01 10:00:00', '2026-11-01 10:00:00', 400.0, 'ACTIVA')
        """);
        jdbcTemplate.update("""
            INSERT INTO deudores (id, venta_id, cliente_nombre, monto_deuda, fecha_deuda, estado)
            VALUES (9110, 9103, 'Fiado Client', 200.0, '2026-11-01 10:00:00', 'PARCIAL')
        """);
        // Both es_sena=false AND es_sena=true cheque rows coexist -> proves SUM(net_amount) handles 2 es_cheque=true groups safely
        jdbcTemplate.update("""
            INSERT INTO pagos_venta (id, venta_id, metodo_pago_id, monto, fecha_pago, anulado, fecha_anulacion, es_sena, es_cheque)
            VALUES (9201, 9101, 1, 1000.0, '2026-11-15 10:00:00', false, NULL, false, false),
                   (9202, 9101, 1, 300.0, '2026-11-15 10:30:00', false, NULL, false, true),
                   (9203, 9102, 1, 100.0, '2026-11-15 11:00:00', false, NULL, true, false),
                   (9204, 9102, 1, 200.0, '2026-11-15 11:30:00', true, '2026-11-16 09:00:00', true, true)
        """);
        jdbcTemplate.update("""
            INSERT INTO pagos_deuda (id, deuda_id, metodo_pago_id, monto, fecha_pago, anulado, fecha_anulacion, usuario_id, es_cheque)
            VALUES (9301, 9110, 1, 50.0, '2026-11-15 12:00:00', false, NULL, ?, false),
                   (9302, 9110, 1, 150.0, '2026-11-15 12:30:00', true, '2026-11-16 10:00:00', ?, true)
        """, userId, userId);
        // Simulate unlinked cheques after cancelarCobroCheque sets pago_*_id = NULL, plus 1 legacy COBRADO cheque ($75)
        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, pago_venta_id, pago_deuda_id, monto, fecha_cobro, estado, tipo_origen)
            VALUES (9102, NULL, NULL, 200.0, '2026-11-15', 'PENDIENTE', 'VENTA'),
                   (9103, NULL, NULL, 150.0, '2026-11-15', 'PENDIENTE', 'DEUDA_FIADO'),
                   (9101, NULL, NULL, 75.0, '2026-11-15', 'COBRADO', 'VENTA')
        """);

        ReportesEstadisticasDTO day1 = reportRepository.getEstadisticas(2026, 11, 15);
        ReportesEstadisticasDTO.FlujoDeCaja fc1 = day1.getFlujoDeCaja();
        assertThat(fc1.getIngresosContado()).isEqualTo(1000.0);
        assertThat(fc1.getSenasRecibidas()).isEqualTo(100.0);
        assertThat(fc1.getIngresosDeudas()).isEqualTo(50.0);
        assertThat(fc1.getIngresosCheques()).isEqualTo(725.0);
        assertThat(fc1.getIngresosEfectivo()).isEqualTo(1875.0);

        ReportesEstadisticasDTO day2 = reportRepository.getEstadisticas(2026, 11, 16);
        ReportesEstadisticasDTO.FlujoDeCaja fc2 = day2.getFlujoDeCaja();
        assertThat(fc2.getIngresosContado()).isEqualTo(0.0);
        assertThat(fc2.getSenasRecibidas()).isEqualTo(0.0);
        assertThat(fc2.getIngresosDeudas()).isEqualTo(0.0);
        assertThat(fc2.getIngresosCheques()).isEqualTo(-350.0);
        assertThat(fc2.getIngresosEfectivo()).isEqualTo(-350.0);
    }
}
