package com.centralizesys.service;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.exception.BusinessRuleException;
import com.centralizesys.model.cheque.AlertaCheque;
import com.centralizesys.model.client.Cliente;
import com.centralizesys.model.debt.DeudaResponse;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.model.product.StockLocation;
import com.centralizesys.model.returns.DevolucionRequest;
import com.centralizesys.model.sales.Venta;
import com.centralizesys.model.sales.VentaReceiptDto;
import com.centralizesys.model.sales.VentaRequest;
import com.centralizesys.model.sales.VentaResponse;
import com.centralizesys.repository.AlertaChequeRepository;
import com.centralizesys.repository.ClienteRepository;
import com.centralizesys.repository.DeudoresRepository;
import com.centralizesys.repository.StockRepository;
import com.centralizesys.repository.VentaRepository;
import com.centralizesys.util.Constants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VentaServiceVoidingIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private VentaService ventaService;

    @Autowired
    private DeudoresService deudoresService;

    @Autowired
    private VentaRepository ventaRepository;

    @Autowired
    private DeudoresRepository deudoresRepository;

    @Autowired
    private AlertaChequeRepository alertaChequeRepository;

    @Autowired
    private ClienteRepository clienteRepository;

    @Autowired
    private StockRepository stockRepository;

    private Cliente createTestCliente(String nombre) {
        Cliente c = new Cliente();
        c.setNombre(nombre);
        c.setActivo(true);
        c.setSaldoAFavor(0.0);
        return clienteRepository.save(c, 0L);
    }

    @Test
    @DisplayName("EFECTIVO void posts -$500 contra-entry, fecha_anulacion, restores stock")
    void shouldReturnStockAndPostContraEntryWhenSaleIsVoidedEfectivo() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-TEST", 100.0, 100L);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(5L);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Voiding Client");
        request.setItems(List.of(item));
        request.setUsuarioId(userId);

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(500.0);
        request.setPagos(List.of(pago));

        VentaResponse venta = ventaService.registrarVenta(request);
        Long ventaId = venta.getId();

        assertEquals(95L, getProductStock(productId));
        assertEquals("ACTIVA", ventaService.getVentaById(ventaId).getEstado());

        ventaService.anularVentaHistorica(ventaId, Constants.REEMBOLSO_EFECTIVO, userId);

        Venta voided = ventaRepository.findById(ventaId).orElseThrow();
        assertEquals("ANULADA", voided.getEstado());
        assertNotNull(voided.getFechaAnulacion());
        assertEquals(Constants.REEMBOLSO_EFECTIVO, voided.getTipoReembolsoAnulacion());
        assertEquals(100L, getProductStock(productId));

        Double netPagos = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(monto), 0.0) FROM pagos_venta WHERE venta_id = ? AND anulado = false",
                Double.class, ventaId);
        assertEquals(0.0, netPagos, 0.001, "Contra-entry -500 must offset original +500");
    }

    @Test
    @DisplayName("SALDO void credits client wallet without posting negative cash entry")
    void shouldCreditClientWalletWhenSaleIsVoidedSaldo() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-SALDO", 100.0, 10L);
        Cliente cliente = createTestCliente("Saldo Void Client");

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(2L);

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(200.0);

        VentaRequest request = new VentaRequest();
        request.setClienteId(cliente.getId());
        request.setClienteNombre(cliente.getNombre());
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));
        request.setUsuarioId(userId);

        VentaResponse venta = ventaService.registrarVenta(request);
        ventaService.anularVentaHistorica(venta.getId(), Constants.REEMBOLSO_SALDO, userId);

        Venta voided = ventaRepository.findById(venta.getId()).orElseThrow();
        assertEquals(Constants.REEMBOLSO_SALDO, voided.getTipoReembolsoAnulacion());
        Cliente updated = clienteRepository.findById(cliente.getId()).orElseThrow();
        assertEquals(200.0, updated.getSaldoAFavor(), 0.001);

        Long negativeCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM pagos_venta WHERE venta_id = ? AND monto < 0", Long.class, venta.getId());
        assertEquals(0L, negativeCount);
    }

    @Test
    @DisplayName("Voiding a paid sale without tipoReembolso throws ERR_REVERSAL_CHOICE_REQUIRED")
    void shouldThrowWhenMissingReversalChoiceOnPaidSale() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-NOCHOICE", 100.0, 10L);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(1L);

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(100.0);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Choice Client");
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));
        request.setUsuarioId(userId);

        VentaResponse venta = ventaService.registrarVenta(request);
        Long ventaId = venta.getId();
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.anularVentaHistorica(ventaId, null, userId));
        assertEquals(Constants.ERR_REVERSAL_CHOICE_REQUIRED, ex.getMessage());
    }

    @Test
    @DisplayName("Voiding ACTIVA sale with partial pagos_deuda refunds combined liquid amount and stamps deudores.fecha_anulacion")
    void shouldIncludePartialDebtPaymentsInVoidRefund_AndStampDebtAnulacion() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-DEUDA", 100.0, 10L);
        Cliente cliente = createTestCliente("Partial Debt Client");

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(5L); // $500

        VentaRequest.PagoRequest upfront = new VentaRequest.PagoRequest();
        upfront.setMetodoPagoId(1L);
        upfront.setMonto(150.0);

        VentaRequest request = new VentaRequest();
        request.setClienteId(cliente.getId());
        request.setClienteNombre(cliente.getNombre());
        request.setItems(List.of(item));
        request.setPagos(List.of(upfront));
        request.setUsuarioId(userId);

        VentaResponse venta = ventaService.registrarVenta(request);
        DeudaResponse deuda = deudoresService.getByVentaId(venta.getId());

        PagoDeudaRequest installment = new PagoDeudaRequest();
        installment.setMetodoPagoId(1L);
        installment.setMontoPago(100.0);
        deudoresService.registrarPago(deuda.getId(), List.of(installment), userId);

        // Receipt preview matches combined $150 + $100 = $250
        VentaReceiptDto receipt = ventaService.getVentaReceipt(venta.getId());
        assertEquals(250.0, receipt.getTotalLiquidPaid(), 0.001);

        ventaService.anularVentaHistorica(venta.getId(), Constants.REEMBOLSO_SALDO, userId);

        Cliente updated = clienteRepository.findById(cliente.getId()).orElseThrow();
        assertEquals(250.0, updated.getSaldoAFavor(), 0.001);

        String deudaEstado = jdbcTemplate.queryForObject(
                "SELECT estado FROM deudores WHERE id = ?", String.class, deuda.getId());
        java.time.LocalDateTime deudaFechaAnul = jdbcTemplate.queryForObject(
                "SELECT fecha_anulacion FROM deudores WHERE id = ?", java.time.LocalDateTime.class, deuda.getId());
        assertEquals("ANULADA", deudaEstado);
        assertNotNull(deudaFechaAnul);
    }

    @Test
    @DisplayName("Risk 1: DEUDA_FIADO cheque undo/annul blocked on ANULADA and DEVUELTA_TOTAL parent sales")
    void risk1_ChequeUndoAndAnnul_BlockedOnVoidedOrTotalReturnedSale() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-RISK1", 100.0, 20L);
        Cliente cliente = createTestCliente("Risk1 Client");

        // Case A: Sale with DEUDA_FIADO cashed cheque, then sale is ANULADA
        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(2L);

        VentaRequest req = new VentaRequest();
        req.setClienteId(cliente.getId());
        req.setClienteNombre(cliente.getNombre());
        req.setItems(List.of(item));
        req.setUsuarioId(userId);

        VentaResponse saleA = ventaService.registrarVenta(req);
        DeudaResponse deudaA = deudoresService.getByVentaId(saleA.getId());

        PagoDeudaRequest chequePay = new PagoDeudaRequest();
        chequePay.setMontoPago(200.0);
        chequePay.setFechaCobro(Constants.todayArt());
        deudoresService.registrarPago(deudaA.getId(), List.of(chequePay), userId);

        AlertaCheque chequeA = alertaChequeRepository.findByVentaId(saleA.getId()).getFirst();
        ventaService.cobrarCheque(chequeA.getId(), 1L, userId);

        ventaService.anularVentaHistorica(saleA.getId(), Constants.REEMBOLSO_EFECTIVO, userId);

        Long chequeAId = chequeA.getId();
        assertThrows(BusinessRuleException.class, () -> ventaService.cancelarCobroCheque(chequeAId, userId));
        assertThrows(BusinessRuleException.class, () -> ventaService.anularCheque(chequeAId, userId));

        // Case B: Sale with DEUDA_FIADO cashed cheque, then 100% returned -> DEVUELTA_TOTAL
        VentaResponse saleB = ventaService.registrarVenta(req);
        DeudaResponse deudaB = deudoresService.getByVentaId(saleB.getId());
        deudoresService.registrarPago(deudaB.getId(), List.of(chequePay), userId);
        AlertaCheque chequeB = alertaChequeRepository.findByVentaId(saleB.getId()).getFirst();
        ventaService.cobrarCheque(chequeB.getId(), 1L, userId);

        Long detalleBId = ventaService.getVentaById(saleB.getId()).getItems().getFirst().getId();
        DevolucionRequest devReq = new DevolucionRequest();
        DevolucionRequest.DevolucionItemRequest devItem = new DevolucionRequest.DevolucionItemRequest();
        devItem.setDetalleVentaId(detalleBId);
        devItem.setCantidadDevuelta(2L);
        devReq.setItems(List.of(devItem));
        devReq.setTipoReembolso(Constants.REEMBOLSO_SALDO);
        ventaService.registrarDevolucionParcial(saleB.getId(), devReq, userId);

        assertEquals(Constants.ESTADO_DEVUELTA_TOTAL, ventaService.getVentaById(saleB.getId()).getEstado());
        Long chequeBId = chequeB.getId();
        assertThrows(BusinessRuleException.class, () -> ventaService.cancelarCobroCheque(chequeBId, userId));
        assertThrows(BusinessRuleException.class, () -> ventaService.anularCheque(chequeBId, userId));
    }

    @Test
    @DisplayName("Risk 3: saldo_generado > 0 is deducted from refundable liquidPaid in receipt and void")
    void risk3_SaldoGeneradoDeductedFromLiquidRefund() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-RISK3", 100.0, 10L);
        Cliente cliente = createTestCliente("Risk3 Client");

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(1L); // $100 sale

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(150.0); // Paid $150, $50 already credited to wallet via saldoGenerado

        VentaRequest request = new VentaRequest();
        request.setClienteId(cliente.getId());
        request.setClienteNombre(cliente.getNombre());
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));
        request.setSaldoGenerado(50.0);
        request.setUsuarioId(userId);

        VentaResponse sale = ventaService.registrarVenta(request);
        assertEquals(50.0, clienteRepository.findById(cliente.getId()).orElseThrow().getSaldoAFavor(), 0.001);

        VentaReceiptDto receipt = ventaService.getVentaReceipt(sale.getId());
        assertEquals(100.0, receipt.getTotalLiquidPaid(), 0.001, "Must deduct $50 saldoGenerado from $150 paid");

        ventaService.anularVentaHistorica(sale.getId(), Constants.REEMBOLSO_EFECTIVO, userId);

        Double contraEntry = jdbcTemplate.queryForObject(
                "SELECT monto FROM pagos_venta WHERE venta_id = ? AND monto < 0",
                Double.class, sale.getId());
        assertEquals(-100.0, contraEntry, 0.001, "Contra-entry must refund only $100, not $150");
    }

    @Test
    @DisplayName("Pattern A: ROLE_EMPLEADO blocked from voiding a prior-day ACTIVA sale")
    void patternA_EmpleadoBlockedOnPriorDayVoid() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-PAT-A", 100.0, 10L);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(1L);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Prior Day Client");
        request.setItems(List.of(item));
        request.setUsuarioId(userId);

        VentaResponse sale = ventaService.registrarVenta(request);
        jdbcTemplate.update("UPDATE ventas SET fecha = ? WHERE id = ?", Constants.nowArt().minusDays(1), sale.getId());

        authenticateUser(userId, "ROLE_EMPLEADO");
        Long saleId = sale.getId();
        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.anularVentaHistorica(saleId, null, userId));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY, ex.getMessage());
    }

    @Test
    @DisplayName("addDeudaAtomic refuses to resurrect an already ANULADA debt row")
    void addDeudaAtomic_RefusesToResurrectAnuladaDebt() {
        Long userId = createTestUser();
        Long productId = createTestProduct("VOID-NO-RESURRECT", 100.0, 10L);
        Cliente cliente = createTestCliente("Resurrect Guard Client");

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productId);
        item.setCantidad(2L);

        VentaRequest request = new VentaRequest();
        request.setClienteId(cliente.getId());
        request.setClienteNombre(cliente.getNombre());
        request.setItems(List.of(item));
        request.setUsuarioId(userId);

        VentaResponse sale = ventaService.registrarVenta(request);
        DeudaResponse deuda = deudoresService.getByVentaId(sale.getId());

        ventaService.anularVentaHistorica(sale.getId(), null, userId);

        int rowsAffected = deudoresRepository.addDeudaAtomic(deuda.getId(), 100.0, deuda.getMontoOriginal());
        assertEquals(0, rowsAffected);
        assertEquals("ANULADA", jdbcTemplate.queryForObject(
                "SELECT estado FROM deudores WHERE id = ?", String.class, deuda.getId()));
    }

    private Long getProductStock(Long productId) {
        return stockRepository.findByProductId(productId)
                .stream()
                .mapToLong(StockLocation::getCantidad)
                .sum();
    }
}
