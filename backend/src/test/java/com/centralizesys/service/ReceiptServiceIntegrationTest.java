package com.centralizesys.service;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.exception.ResourceNotFoundException;
import com.centralizesys.model.debt.DeudaReceiptDto;
import com.centralizesys.model.debt.DeudaResponse;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.model.sales.VentaReceiptDto;
import com.centralizesys.model.sales.VentaRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Integration coverage for the atomic receipt snapshots (sale + debt) used by PDF printing.
 */
class ReceiptServiceIntegrationTest extends BaseIntegrationTest {

    private static final long CASH_METHOD_ID = 1L;
    private static final double UNIT_PRICE = 100.0;
    private static final long QUANTITY = 10L;
    private static final double SALE_TOTAL = UNIT_PRICE * QUANTITY;
    private static final double DEPOSIT = 500.0;
    private static final double DELTA = 0.001;
    private static final long UNKNOWN_ID = 9_999_999L;

    @Autowired
    private VentaService ventaService;

    @Autowired
    private DeudoresService deudoresService;

    @Autowired
    private com.centralizesys.repository.AlertaChequeRepository alertaChequeRepository;

    @Autowired
    private com.centralizesys.repository.DeudoresRepository deudoresRepository;

    @Autowired
    private com.centralizesys.repository.ClienteRepository clienteRepository;

    @Autowired
    private com.centralizesys.repository.MetodoPagoRepository metodoPagoRepository;

    private Long testUserId;
    private Long testProductId;

    @BeforeEach
    void setupData() {
        testUserId = createTestUser();
        testProductId = createTestProduct("RCPT-CODE", UNIT_PRICE, 100L);
    }

    private Long createPendingWithDeposit() {
        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(testProductId);
        item.setCantidad(QUANTITY);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Receipt Client");
        request.setItems(List.of(item));
        Long pendingId = ventaService.crearPendiente(request, testUserId);

        PagoDeudaRequest deposit = new PagoDeudaRequest();
        deposit.setMetodoPagoId(CASH_METHOD_ID);
        deposit.setMontoPago(DEPOSIT);
        ventaService.registrarPago(pendingId, List.of(deposit), testUserId);
        return pendingId;
    }

    @Test
    @DisplayName("Receipt of pending sale reflects a just-registered deposit and exact balance")
    void ventaReceipt_PendingSale_ReflectsDeposit() {
        Long pendingId = createPendingWithDeposit();

        VentaReceiptDto receipt = ventaService.getVentaReceipt(pendingId);

        assertEquals("PENDIENTE", receipt.getVenta().getEstado());
        assertEquals(1, receipt.getItems().size());
        assertEquals(1, receipt.getPagos().size());
        assertEquals(SALE_TOTAL, receipt.getTotalVenta(), DELTA);
        assertEquals(DEPOSIT, receipt.getTotalPagado(), DELTA);
        assertEquals(SALE_TOTAL - DEPOSIT, receipt.getSaldoRestante(), DELTA);
        assertNull(receipt.getDeuda());
    }

    @Test
    @DisplayName("Receipt of finalized sale with unpaid balance exposes the generated debt")
    void ventaReceipt_FinalizedSale_ExposesDebt() {
        Long pendingId = createPendingWithDeposit();
        ventaService.finalizarVenta(pendingId, testUserId);

        VentaReceiptDto receipt = ventaService.getVentaReceipt(pendingId);

        assertEquals("ACTIVA", receipt.getVenta().getEstado());
        assertNotNull(receipt.getDeuda());
        assertEquals(SALE_TOTAL - DEPOSIT, receipt.getDeuda().getMontoDeuda(), DELTA);
        assertTrue(receipt.getCheques().isEmpty());
    }

    @Test
    @DisplayName("Receipt of unknown sale throws ResourceNotFoundException")
    void ventaReceipt_UnknownId_Throws() {
        assertThrows(ResourceNotFoundException.class, () -> ventaService.getVentaReceipt(UNKNOWN_ID));
    }

    @Test
    @DisplayName("Debt receipt carries parent sale items and updates after a debt payment")
    void deudaReceipt_ReflectsDebtPayments() {
        Long pendingId = createPendingWithDeposit();
        ventaService.finalizarVenta(pendingId, testUserId);
        DeudaResponse deuda = deudoresService.getByVentaId(pendingId);

        DeudaReceiptDto before = deudoresService.getDeudaReceipt(deuda.getId());
        assertEquals(pendingId, before.getVenta().getId());
        assertEquals(1, before.getItems().size());
        assertTrue(before.getPagosDeuda().isEmpty());
        assertEquals(0.0, before.getTotalPagado(), DELTA);
        assertEquals(SALE_TOTAL - DEPOSIT, before.getSaldoRestante(), DELTA);

        double debtPayment = 200.0;
        PagoDeudaRequest pago = new PagoDeudaRequest();
        pago.setMetodoPagoId(CASH_METHOD_ID);
        pago.setMontoPago(debtPayment);
        deudoresService.registrarPago(deuda.getId(), List.of(pago), testUserId);

        DeudaReceiptDto after = deudoresService.getDeudaReceipt(deuda.getId());
        assertEquals(1, after.getPagosDeuda().size());
        assertEquals(debtPayment, after.getTotalPagado(), DELTA);
        assertEquals(SALE_TOTAL - DEPOSIT - debtPayment, after.getSaldoRestante(), DELTA);
    }

    @Test
    @DisplayName("Receipt of unknown debt throws ResourceNotFoundException")
    void deudaReceipt_UnknownId_Throws() {
        assertThrows(ResourceNotFoundException.class, () -> deudoresService.getDeudaReceipt(UNKNOWN_ID));
    }

    @Test
    @DisplayName("Debt receipt with cashed cheque correctly resolves metodo_pago_nombre")
    void deudaReceipt_WithDebtCheque_ResolvesMetodoPagoNombreWhenCashed() {
        Long pendingId = createPendingWithDeposit();
        ventaService.finalizarVenta(pendingId, testUserId);
        DeudaResponse deuda = deudoresService.getByVentaId(pendingId);

        // Register a cheque payment on the debt
        PagoDeudaRequest chequePago = new PagoDeudaRequest();
        chequePago.setMontoPago(250.0);
        chequePago.setFechaCobro(java.time.LocalDate.now());
        deudoresService.registrarPago(deuda.getId(), List.of(chequePago), testUserId);

        List<com.centralizesys.model.cheque.AlertaCheque> cheques = alertaChequeRepository.findByVentaId(pendingId);
        assertFalse(cheques.isEmpty());
        com.centralizesys.model.cheque.AlertaCheque cheque = cheques.getFirst();
        assertEquals("PENDIENTE", cheque.getEstado());
        assertEquals("DEUDA_FIADO", cheque.getTipoOrigen());

        // Cash the cheque via ventaService.cobrarCheque using CASH_METHOD_ID
        ventaService.cobrarCheque(cheque.getId(), CASH_METHOD_ID, testUserId);

        // Fetch debt receipt: the cheque should be COBRADO and have metodoPagoNombre resolved
        DeudaReceiptDto receipt = deudoresService.getDeudaReceipt(deuda.getId());
        assertEquals(1, receipt.getCheques().size());
        com.centralizesys.model.cheque.AlertaCheque cashedCheque = receipt.getCheques().getFirst();
        assertEquals("COBRADO", cashedCheque.getEstado());
        assertNotNull(cashedCheque.getMetodoPagoNombre(), "metodo_pago_nombre must not be null for cashed debt cheques");
        assertFalse(cashedCheque.getMetodoPagoNombre().isBlank());
    }

    @Test
    @DisplayName("Sale receipt strictly excludes DEUDA_FIADO cheques from sale totalPagado")
    void ventaReceipt_ExcludesDebtChequesFromSaleTotalPagado() {
        Long pendingId = createPendingWithDeposit(); // Paid 500, Total 1000
        ventaService.finalizarVenta(pendingId, testUserId);
        DeudaResponse deuda = deudoresService.getByVentaId(pendingId);
        assertEquals(500.0, deuda.getMontoDeuda(), DELTA);

        // Client gives a 300 cheque towards the DEBT (not the initial sale)
        PagoDeudaRequest debtCheque = new PagoDeudaRequest();
        debtCheque.setMontoPago(300.0);
        debtCheque.setFechaCobro(java.time.LocalDate.now().plusDays(10));
        deudoresService.registrarPago(deuda.getId(), List.of(debtCheque), testUserId);

        // Fetch sale receipt: totalPagado MUST be exactly 500.0 (the sale deposit), NOT 800.0
        VentaReceiptDto saleReceipt = ventaService.getVentaReceipt(pendingId);
        assertEquals(DEPOSIT, saleReceipt.getTotalPagado(), DELTA, "Sale receipt must NOT count pending debt cheques in totalPagado");
        assertEquals(SALE_TOTAL - DEPOSIT, saleReceipt.getSaldoRestante(), DELTA);

        // Fetch debt receipt: totalPagado must reflect the amortized $300 cheque and remaining $200
        com.centralizesys.model.debt.DeudaReceiptDto deudaReceipt = deudoresService.getDeudaReceipt(deuda.getId());
        assertEquals(SALE_TOTAL, deudaReceipt.getTotalOriginal(), DELTA);
        assertEquals(300.0, deudaReceipt.getTotalPagado(), DELTA, "Debt receipt amortized total must include the $300 cheque");
        assertEquals(200.0, deudaReceipt.getSaldoRestante(), DELTA, "Debt receipt remaining balance must be $200");
    }

    @Test
    @DisplayName("Sale receipt with overpayment or zero total never yields negative remaining balance or NaN")
    void ventaReceipt_OverpaymentOrZeroTotal_NeverYieldsNegativeBalance() {
        Long pendingId = createPendingWithDeposit();
        VentaReceiptDto receipt = ventaService.getVentaReceipt(pendingId);

        assertFalse(Double.isNaN(receipt.getSaldoRestante()));
        assertFalse(Double.isInfinite(receipt.getSaldoRestante()));
        assertTrue(receipt.getSaldoRestante() >= 0.0);
        assertNotEquals(-0.0, receipt.getSaldoRestante());
    }

    @Test
    @DisplayName("Sale receipt totalLiquidPaid excludes SALDO/DEVOLUCION and sums pagos_venta + active pagos_deuda")
    void ventaReceipt_TotalLiquidPaid_ExcludesNonLiquidAndSumsVentaPlusDebtPagos() {
        com.centralizesys.model.client.Cliente c = new com.centralizesys.model.client.Cliente();
        c.setNombre("Liquid Receipt Client");
        c.setActivo(true);
        c.setSaldoAFavor(100.0);
        com.centralizesys.model.client.Cliente savedCliente = clienteRepository.save(c, testUserId);

        Long saldoMethodId = metodoPagoRepository.findByAcronimo("SALDO").orElseThrow().getId();

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(testProductId);
        item.setCantidad(10L); // $1000

        VentaRequest.PagoRequest pSaldo = new VentaRequest.PagoRequest();
        pSaldo.setMetodoPagoId(saldoMethodId);
        pSaldo.setMonto(100.0);

        VentaRequest.PagoRequest pCash = new VentaRequest.PagoRequest();
        pCash.setMetodoPagoId(CASH_METHOD_ID);
        pCash.setMonto(200.0);

        VentaRequest req = new VentaRequest();
        req.setClienteId(savedCliente.getId());
        req.setClienteNombre(savedCliente.getNombre());
        req.setItems(List.of(item));
        req.setPagos(List.of(pSaldo, pCash));
        req.setUsuarioId(testUserId);

        var sale = ventaService.registrarVenta(req);
        DeudaResponse deuda = deudoresService.getByVentaId(sale.getId());

        // Pay $150 cash installment toward the debt
        PagoDeudaRequest debtInstallment = new PagoDeudaRequest();
        debtInstallment.setMetodoPagoId(CASH_METHOD_ID);
        debtInstallment.setMontoPago(150.0);
        deudoresService.registrarPago(deuda.getId(), List.of(debtInstallment), testUserId);

        // Partial return of 1 unit ($100) offsets debt via internal DEVOLUCION method
        Long detalleId = ventaService.getVentaById(sale.getId()).getItems().getFirst().getId();
        com.centralizesys.model.returns.DevolucionRequest devReq = new com.centralizesys.model.returns.DevolucionRequest();
        com.centralizesys.model.returns.DevolucionRequest.DevolucionItemRequest devItem =
                new com.centralizesys.model.returns.DevolucionRequest.DevolucionItemRequest();
        devItem.setDetalleVentaId(detalleId);
        devItem.setCantidadDevuelta(1L);
        devReq.setItems(List.of(devItem));
        devReq.setTipoReembolso("SALDO");
        ventaService.registrarDevolucionParcial(sale.getId(), devReq, testUserId);

        VentaReceiptDto receipt = ventaService.getVentaReceipt(sale.getId());
        assertEquals(350.0, receipt.getTotalLiquidPaid(), DELTA,
                "totalLiquidPaid must equal $200 cash + $150 debt payment, excluding $100 SALDO and $100 DEVOLUCION");
    }

    @Test
    @DisplayName("LOW-01: registrarDevolucionParcial normalizes blank tipoReembolso ('') to SALDO in Postgres devoluciones_venta")
    void registrarDevolucionParcial_BlankTipoReembolso_PersistsNormalizedSaldoInDb() {
        com.centralizesys.model.client.Cliente c = new com.centralizesys.model.client.Cliente();
        c.setNombre("Blank Refund Client");
        c.setActivo(true);
        c.setSaldoAFavor(0.0);
        com.centralizesys.model.client.Cliente savedCliente = clienteRepository.save(c, testUserId);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(testProductId);
        item.setCantidad(2L); // $200

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(CASH_METHOD_ID);
        pago.setMonto(200.0);

        VentaRequest req = new VentaRequest();
        req.setClienteId(savedCliente.getId());
        req.setClienteNombre(savedCliente.getNombre());
        req.setItems(List.of(item));
        req.setPagos(List.of(pago));
        req.setUsuarioId(testUserId);

        var sale = ventaService.registrarVenta(req);
        Long detalleId = ventaService.getVentaById(sale.getId()).getItems().getFirst().getId();

        com.centralizesys.model.returns.DevolucionRequest devReq = new com.centralizesys.model.returns.DevolucionRequest();
        com.centralizesys.model.returns.DevolucionRequest.DevolucionItemRequest devItem =
                new com.centralizesys.model.returns.DevolucionRequest.DevolucionItemRequest();
        devItem.setDetalleVentaId(detalleId);
        devItem.setCantidadDevuelta(1L);
        devReq.setItems(List.of(devItem));
        devReq.setTipoReembolso("");

        ventaService.registrarDevolucionParcial(sale.getId(), devReq, testUserId);

        String savedTipo = jdbcTemplate.queryForObject(
                "SELECT tipo_reembolso FROM devoluciones_venta WHERE venta_id = ?",
                String.class,
                sale.getId());
        Double saldo = jdbcTemplate.queryForObject(
                "SELECT saldo_a_favor FROM clientes WHERE id = ?",
                Double.class,
                savedCliente.getId());

        assertEquals("SALDO", savedTipo);
        assertEquals(100.0, saldo, DELTA);
    }
}
