package com.centralizesys.service;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.cheque.AlertaChequeRequest;
import com.centralizesys.model.client.Cliente;
import com.centralizesys.model.debt.DeudaResponse;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.repository.AlertaChequeRepository;
import com.centralizesys.repository.ClienteRepository;
import com.centralizesys.model.sales.VentaRequest;
import com.centralizesys.model.sales.VentaResponse;
import com.centralizesys.util.Constants;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

/**
 * Integration Tests for ReportService — Phase 5 TDD.
 *
 * These tests define the expected output of the new unified statistics endpoint
 * (getEstadisticas) covering the SEPARATION of:
 *   - Rendimiento Comercial (Accrual/Revenue): what was sold and its cost.
 *   - Flujo de Caja (Cash Flow): actual cash that moved in/out.
 */
class ReportServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private ReportService reportService;

    @Autowired
    private VentaService ventaService;

    @Autowired
    private AlertaChequeRepository alertaChequeRepository;

    @Autowired
    private ClienteRepository clienteRepository;

    @Autowired
    private DeudoresService deudoresService;

    // =========================================================================
    // HELPER METHODS
    // =========================================================================

    private VentaResponse helperCreateSale(Long userId, Long productId, Long quantity, Double paymentAmount, String clientName) {
        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(quantity);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre(clientName);
        request.setItems(List.of(item));

        if (paymentAmount != null) {
            VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
            pago.setMetodoPagoId(1L);
            pago.setMonto(paymentAmount);
            request.setPagos(List.of(pago));
        }

        request.setUsuarioId(userId);
        return ventaService.registrarVenta(request);
    }

    // =========================================================================
    // EXISTING TESTS (Phase 4)
    // =========================================================================

    @Test
    void shouldCalculateProfitAndExcludeVoidedSales() {
        // 1. Arrange
        Long userId = createTestUser();
        Long productIdA = createTestProduct("PROD-A", 100.0, 100L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 50.0 WHERE id = ?", productIdA);

        // Sale 1: Active. Sells 2 units. Revenue: $200. Cost: $100. Profit: $100
        helperCreateSale(userId, productIdA, 2L, null, "Active Client");

        // Sale 2: Voided. Sells 10 units. Revenue: $1000. Cost: $500. Profit: $500
        VentaResponse voidedSale = helperCreateSale(userId, productIdA, 10L, null, "Voided Client");
        ventaService.anularVentaHistorica(voidedSale.getId());

        // 2. Act
        int currentYear = Constants.nowArt().getYear();
        List<Map<String, Object>> report = reportService.getGananciasMensuales(currentYear);

        // 3. Assert
        assertFalse(report.isEmpty());

        Map<String, Object> currentMonthData = report.getFirst();

        double ingresos = ((Number) currentMonthData.get("ingresos_totales")).doubleValue();
        double cogs = ((Number) currentMonthData.get("cogs")).doubleValue();
        double ganancia = ((Number) currentMonthData.get("ganancia_neta")).doubleValue();

        assertEquals(200.0, ingresos, 0.001);
        assertEquals(100.0, cogs, 0.001);
        assertEquals(100.0, ganancia, 0.001);
    }

    // =========================================================================
    // NEW PHASE 5 TESTS
    // =========================================================================

    @Test
    void shouldSeparateRevenueFromCashFlowForMonthlyStats() {
        // 1. Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-PROD-A", 100.0, 50L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 40.0 WHERE id = ?", productId);

        // Sale 1: Full cash sale. $200 revenue. $80 COGS. $120 cash in.
        helperCreateSale(userId, productId, 2L, 200.0, "Cash Client");

        // Sale 2: Partial payment (debt). $300 revenue. $120 COGS. $100 cash in, $200 debt.
        helperCreateSale(userId, productId, 3L, 100.0, "Debt Client");

        // 2. Act
        java.time.LocalDateTime now = Constants.nowArt();
        com.centralizesys.model.sales.ReportesEstadisticasDTO stats = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), null);

        // 3. Assert — Rendimiento Comercial (Accrual)
        assertNotNull(stats.getRendimientoComercial());
        var rc = stats.getRendimientoComercial();

        assertEquals(500.0, rc.getIngresosVentas(), 0.001);
        assertEquals(200.0, rc.getCostoTotalVendido(), 0.001);
        assertEquals(5L, rc.getProductosVendidos());
        assertEquals(200.0, rc.getDeudasPendientes(), 0.001);

        // 3. Assert — Flujo de Caja (Cash Flow)
        assertNotNull(stats.getFlujoDeCaja());
        var fc = stats.getFlujoDeCaja();

        assertEquals(300.0, fc.getIngresosEfectivo(), 0.001);
        assertEquals(0.0, fc.getEgresosEfectivo(), 0.001);
        assertEquals(300.0, fc.getBalanceNeto(), 0.001);
    }

    @Test
    void shouldFilterCorrectlyForDailyStats() {
        // 1. Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-DAILY", 50.0, 20L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 20.0 WHERE id = ?", productId);

        // Today's sale
        helperCreateSale(userId, productId, 2L, 100.0, "Today Client");

        // Yesterday's sale via direct JDBC (ART clock)
        java.time.LocalDateTime nowArt = Constants.nowArt();
        jdbcTemplate.update(
                "INSERT INTO ventas (fecha, cliente_nombre, total_venta, usuario_id) " +
                        "VALUES (?, 'Yesterday Client', 999.0, ?)", nowArt.minusDays(1), userId);
        Long yesterdaySaleId = jdbcTemplate.queryForObject(
                "SELECT id FROM ventas WHERE cliente_nombre = 'Yesterday Client'", Long.class);
        jdbcTemplate.update(
                "INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago) VALUES (?, 1, 999.0, ?)",
                yesterdaySaleId, nowArt.minusDays(1));

        // 2. Act: Query for TODAY only
        com.centralizesys.model.sales.ReportesEstadisticasDTO stats = reportService.getEstadisticas(nowArt.getYear(), nowArt.getMonthValue(), nowArt.getDayOfMonth());

        // 3. Assert
        var rc = stats.getRendimientoComercial();
        assertEquals(100.0, rc.getIngresosVentas(), 0.001);

        var fc = stats.getFlujoDeCaja();
        assertEquals(100.0, fc.getIngresosEfectivo(), 0.001);
    }

    @Test
    void shouldReturnZeroValuesForEmptyPeriod() {
        // 1. Arrange: Clean slate

        // 2. Act
        java.time.LocalDateTime now = Constants.nowArt();
        com.centralizesys.model.sales.ReportesEstadisticasDTO stats = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), null);

        // 3. Assert
        assertNotNull(stats);
        assertNotNull(stats.getRendimientoComercial());
        assertNotNull(stats.getFlujoDeCaja());

        var rc = stats.getRendimientoComercial();
        assertEquals(0.0, rc.getIngresosVentas(), 0.001);
        assertEquals(0.0, rc.getCostoTotalVendido(), 0.001);
        assertEquals(0L, rc.getProductosVendidos());
        assertEquals(0.0, rc.getDeudasPendientes(), 0.001);

        var fc = stats.getFlujoDeCaja();
        assertEquals(0.0, fc.getIngresosEfectivo(), 0.001);
        assertEquals(0.0, fc.getEgresosEfectivo(), 0.001);
        assertEquals(0.0, fc.getBalanceNeto(), 0.001);
    }

    @Test
    void shouldIncludeDebtPaymentsInCashFlow() {
        // 1. Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-DEBT-PAY", 200.0, 10L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 80.0 WHERE id = ?", productId);

        // Past Sale: $200, full upfront payment
        helperCreateSale(userId, productId, 1L, 200.0, "Debt Payer");

        // Manually create a debt record representing an OLD unpaid balance
        java.time.LocalDateTime now = Constants.nowArt();
        jdbcTemplate.update(
                "INSERT INTO deudores (venta_id, cliente_nombre, monto_deuda, fecha_deuda, estado) " +
                        "VALUES ((SELECT id FROM ventas WHERE cliente_nombre = 'Debt Payer' LIMIT 1), 'Debt Payer', 150.0, ?, 'PENDIENTE')",
                now.minusDays(30));

        Long deudaId = jdbcTemplate.queryForObject(
                "SELECT id FROM deudores WHERE cliente_nombre = 'Debt Payer'", Long.class);

        // Record a debt payment of $150 TODAY (ART)
        jdbcTemplate.update(
                "INSERT INTO pagos_deuda (deuda_id, metodo_pago_id, monto, fecha_pago, anulado, usuario_id) " +
                        "VALUES (?, 1, 150.0, ?, false, ?)", deudaId, now, userId);

        // 2. Act
        com.centralizesys.model.sales.ReportesEstadisticasDTO stats = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());

        // 3. Assert
        var fc = stats.getFlujoDeCaja();
        assertEquals(350.0, fc.getIngresosEfectivo(), 0.001);

        var rc = stats.getRendimientoComercial();
        assertEquals(200.0, rc.getIngresosVentas(), 0.001);
    }
    @Test
    void shouldIncludePendingSaleDepositsInCashFlow() {
        // 1. Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-PENDING-DEP", 100.0, 50L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 40.0 WHERE id = ?", productId);
        java.time.LocalDateTime now = Constants.nowArt();

        // Create a pending sale
        jdbcTemplate.update(
                "INSERT INTO ventas (cliente_nombre, total_venta, fecha, fecha_creacion, estado, usuario_id) " +
                        "VALUES ('Pending Cash Flow Client', 500.0, ?, ?, 'PENDIENTE', ?)", now, now, userId);
        Long pendingId = jdbcTemplate.queryForObject(
                "SELECT id FROM ventas WHERE cliente_nombre = 'Pending Cash Flow Client'", Long.class);

        // Create a deposit for it (es_sena = true)
        jdbcTemplate.update(
                "INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena, usuario_id) " +
                        "VALUES (?, 1, 200.0, ?, false, true, ?)", pendingId, now, userId);

        // 2. Act
        com.centralizesys.model.sales.ReportesEstadisticasDTO stats = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());

        // 3. Assert
        var fc = stats.getFlujoDeCaja();
        assertTrue(fc.getIngresosEfectivo() >= 200.0);
        assertEquals(200.0, fc.getSenasRecibidas(), 0.001);
    }

    @Test
    void shouldNotDoubleCountDepositsWhenPendingSaleIsFinalized() {
        // This test proves full accrual recognition on delivery + zero cash double-counting

        // 1. Arrange: Create a Pending Sale yesterday (ART)
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-NO-DOUBLE", 100.0, 50L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 40.0 WHERE id = ?", productId);
        java.time.LocalDateTime now = Constants.nowArt();
        java.time.LocalDateTime yesterday = now.minusDays(1);

        jdbcTemplate.update(
                "INSERT INTO ventas (cliente_nombre, total_venta, fecha, fecha_creacion, estado, usuario_id) " +
                        "VALUES ('No Double Count Client', 500.0, ?, ?, 'PENDIENTE', ?)", yesterday, yesterday, userId);
        Long pendingId = jdbcTemplate.queryForObject(
                "SELECT id FROM ventas WHERE cliente_nombre = 'No Double Count Client'", Long.class);

        // Make a deposit dated YESTERDAY (es_sena = true)
        jdbcTemplate.update(
                "INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, es_sena, usuario_id) " +
                        "VALUES (?, 1, 200.0, ?, false, true, ?)", pendingId, yesterday, userId);

        // Check BEFORE finalization: Today's cash flow should NOT include this 200.0
        com.centralizesys.model.sales.ReportesEstadisticasDTO statsBefore = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        double cashFlowBefore = statsBefore.getFlujoDeCaja().getIngresosEfectivo();
        double revenueBefore = statsBefore.getRendimientoComercial().getIngresosVentas();

        // 2. Act: Finalize the sale TODAY (ART)
        jdbcTemplate.update("UPDATE ventas SET estado = 'ACTIVA', fecha = ? WHERE id = ?", now, pendingId);

        // 3. Assert
        com.centralizesys.model.sales.ReportesEstadisticasDTO statsAfter = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        double cashFlowAfter = statsAfter.getFlujoDeCaja().getIngresosEfectivo();
        double revenueAfter = statsAfter.getRendimientoComercial().getIngresosVentas();

        // Pure Accrual: full commercial value ($500) is recognized on delivery day
        assertEquals(revenueBefore + 500.0, revenueAfter, 0.001, "Accrual revenue must recognize full $500 sale value upon finalization.");

        // Cash Flow for today should NOT change, because the $200 deposit was paid yesterday!
        assertEquals(cashFlowBefore, cashFlowAfter, 0.001, "Cash flow today must not include yesterday's migrated payment.");

        // Yesterday's cash flow retains the $200 seña
        com.centralizesys.model.sales.ReportesEstadisticasDTO statsYesterday =
                reportService.getEstadisticas(yesterday.getYear(), yesterday.getMonthValue(), yesterday.getDayOfMonth());
        assertEquals(200.0, statsYesterday.getFlujoDeCaja().getSenasRecibidas(), 0.001, "Yesterday's FlujoDeCaja must retain the $200 seña.");
    }
    @Test
    void shouldDeductRefundsFromTotalRevenueAndQuantity() {
        // 1. Arrange: Create a Sale (ART)
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-PHANTOM-BUG", 100.0, 50L);
        jdbcTemplate.update("UPDATE productos SET precio_costo = 40.0 WHERE id = ?", productId);
        java.time.LocalDateTime now = Constants.nowArt();

        jdbcTemplate.update(
                "INSERT INTO ventas (cliente_nombre, total_venta, fecha, fecha_creacion, estado, usuario_id) " +
                        "VALUES ('Phantom Bug Client', 500.0, ?, ?, 'ACTIVA', ?)", now, now, userId);
        Long ventaId = jdbcTemplate.queryForObject(
                "SELECT id FROM ventas WHERE cliente_nombre = 'Phantom Bug Client'", Long.class);

        // Insert Detalle (qty 5, price 100, cost 40) => subtotal 500, COGS 200
        jdbcTemplate.update(
                "INSERT INTO detalles_venta (venta_id, producto_id, cantidad, precio_lista, precio_unitario, subtotal, costo_snapshot, anulado, descripcion_snapshot, codigo_snapshot) " +
                        "VALUES (?, ?, 5, 100.0, 100.0, 500.0, 40.0, false, 'Test Product', 'CODE-123')", ventaId, productId);
        Long detalleId = jdbcTemplate.queryForObject(
                "SELECT id FROM detalles_venta WHERE venta_id = ?", Long.class, ventaId);

        // Get initial stats
        com.centralizesys.model.sales.ReportesEstadisticasDTO statsBefore = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());

        double revenueBefore = statsBefore.getRendimientoComercial().getIngresosVentas();
        double cogsBefore = statsBefore.getRendimientoComercial().getCostoTotalVendido();
        long qtyBefore = statsBefore.getRendimientoComercial().getProductosVendidos();

        // 2. Act: Insert a Devolucion (return 2 items, refund 200)
        jdbcTemplate.update(
                "INSERT INTO devoluciones_venta (venta_id, detalle_venta_id, cantidad_devuelta, monto_reembolsado, fecha_devolucion, tipo_reembolso) " +
                        "VALUES (?, ?, 2, 200.0, ?, 'EFECTIVO')", ventaId, detalleId, now);

        // Also add the negative payment to pagos_venta (as registrarDevolucionParcial does)
        jdbcTemplate.update(
                "INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, fecha_pago, anulado, usuario_id) " +
                        "VALUES (?, 1, -200.0, ?, false, ?)", ventaId, now, userId);

        // 3. Assert
        com.centralizesys.model.sales.ReportesEstadisticasDTO statsAfter = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());

        double revenueAfter = statsAfter.getRendimientoComercial().getIngresosVentas();
        double cogsAfter = statsAfter.getRendimientoComercial().getCostoTotalVendido();
        long qtyAfter = statsAfter.getRendimientoComercial().getProductosVendidos();

        // Revenue should be exactly 200 less than before
        assertEquals(revenueBefore - 200.0, revenueAfter, 0.001, "Revenue must deduct refunded amount.");

        // COGS should be exactly 80 less than before (2 items * 40 cost)
        assertEquals(cogsBefore - 80.0, cogsAfter, 0.001, "COGS must deduct returned items cost.");

        // Qty sold should be 2 less than before
        assertEquals(qtyBefore - 2L, qtyAfter, "Quantity sold must deduct returned items.");
    }

    @Test
    void cobrarChequeOnPendingOrder_PopulatesIngresosChequesAndUndoReversesCleanly() {
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-CHEQUE-OPT2", 200.0, 20L);
        Cliente cliente = new Cliente();
        cliente.setNombre("Opt2 Cheque Client");
        cliente.setActivo(true);
        cliente.setSaldoAFavor(0.0);
        cliente = clienteRepository.save(cliente, userId);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(1L);

        AlertaChequeRequest chequeReq = new AlertaChequeRequest();
        chequeReq.setMonto(200.0);
        chequeReq.setFechaCobro(Constants.todayArt());

        VentaRequest request = new VentaRequest();
        request.setClienteId(cliente.getId());
        request.setClienteNombre(cliente.getNombre());
        request.setItems(List.of(item));
        request.setCheques(List.of(chequeReq));
        request.setUsuarioId(userId);

        Long pendingId = ventaService.crearPendiente(request, userId);
        java.time.LocalDateTime now = Constants.nowArt();

        // While PENDIENTE, uncashed cheque does NOT increment Dinero Entrante
        var beforeCollect = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(0.0, beforeCollect.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, beforeCollect.getFlujoDeCaja().getSenasRecibidas(), 0.001);

        // Cash cheque -> lands in ingresosCheques (NOT senasRecibidas!)
        Long chequeId = alertaChequeRepository.findByVentaId(pendingId).getFirst().getId();
        ventaService.cobrarCheque(chequeId, 1L, userId);

        var afterCollect = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(200.0, afterCollect.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, afterCollect.getFlujoDeCaja().getSenasRecibidas(), 0.001);

        // Undo collection -> es_cheque stays true even after pago_venta_id becomes NULL, netting ingresosCheques back to 0
        ventaService.cancelarCobroCheque(chequeId, userId);

        assertEquals(Boolean.TRUE, jdbcTemplate.queryForObject(
                "SELECT es_cheque FROM pagos_venta WHERE venta_id = ?", Boolean.class, pendingId));
        var afterUndo = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(0.0, afterUndo.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, afterUndo.getFlujoDeCaja().getSenasRecibidas(), 0.001);
    }

    @Test
    void cobrarChequeOnDeudaFiado_PopulatesIngresosChequesAndUndoReversesCleanly() {
        Long userId = createTestUser();
        Long productId = createTestProduct("STAT-DEUDA-CHEQUE-OPT2", 300.0, 20L);
        Cliente cliente = new Cliente();
        cliente.setNombre("Opt2 Deuda Cheque Client");
        cliente.setActivo(true);
        cliente.setSaldoAFavor(0.0);
        cliente = clienteRepository.save(cliente, userId);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(1L);

        VentaRequest.PagoRequest cashPago = new VentaRequest.PagoRequest();
        cashPago.setMetodoPagoId(1L);
        cashPago.setMonto(100.0);

        VentaRequest saleReq = new VentaRequest();
        saleReq.setClienteId(cliente.getId());
        saleReq.setClienteNombre(cliente.getNombre());
        saleReq.setItems(List.of(item));
        saleReq.setPagos(List.of(cashPago));
        saleReq.setUsuarioId(userId);

        VentaResponse sale = ventaService.registrarVenta(saleReq);
        DeudaResponse deuda = deudoresService.getByVentaId(sale.getId());
        java.time.LocalDateTime now = Constants.nowArt();

        // Register a DEUDA_FIADO cheque for the remaining $200 debt -> uncashed cheque does NOT increment cash flow
        PagoDeudaRequest chequePago = new PagoDeudaRequest();
        chequePago.setMontoPago(200.0);
        chequePago.setFechaCobro(Constants.todayArt().plusDays(7));
        chequePago.setObservaciones("Cheque deuda Opt2");
        deudoresService.registrarPago(deuda.getId(), List.of(chequePago), userId);

        var beforeCollect = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(100.0, beforeCollect.getFlujoDeCaja().getIngresosContado(), 0.001);
        assertEquals(0.0, beforeCollect.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, beforeCollect.getFlujoDeCaja().getIngresosDeudas(), 0.001);

        // Cash the DEUDA_FIADO cheque -> lands strictly in ingresosCheques (NOT ingresosDeudas!)
        Long chequeId = alertaChequeRepository.findByVentaId(sale.getId()).getFirst().getId();
        ventaService.cobrarCheque(chequeId, 1L, userId);

        var afterCollect = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(200.0, afterCollect.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, afterCollect.getFlujoDeCaja().getIngresosDeudas(), 0.001);

        // Undo collection -> es_cheque stays true on pagos_deuda even after pago_deuda_id becomes NULL, netting cheques back to 0
        ventaService.cancelarCobroCheque(chequeId, userId);

        assertEquals(Boolean.TRUE, jdbcTemplate.queryForObject(
                "SELECT es_cheque FROM pagos_deuda WHERE deuda_id = ?", Boolean.class, deuda.getId()));
        var afterUndo = reportService.getEstadisticas(now.getYear(), now.getMonthValue(), now.getDayOfMonth());
        assertEquals(0.0, afterUndo.getFlujoDeCaja().getIngresosCheques(), 0.001);
        assertEquals(0.0, afterUndo.getFlujoDeCaja().getIngresosDeudas(), 0.001);
    }
}
