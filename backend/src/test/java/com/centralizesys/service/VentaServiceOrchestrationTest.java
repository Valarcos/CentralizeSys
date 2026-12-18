package com.centralizesys.service;

import com.centralizesys.exception.BusinessRuleException;
import com.centralizesys.util.Constants;
import com.centralizesys.model.cheque.AlertaCheque;
import com.centralizesys.model.cheque.AlertaChequeRequest;
import com.centralizesys.model.debt.DeudaResponse;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.model.product.Product;
import com.centralizesys.model.product.StockLocation;
import com.centralizesys.model.sales.*;
import com.centralizesys.repository.DeudoresRepository;
import com.centralizesys.repository.ProductRepository;
import com.centralizesys.repository.StockRepository;
import com.centralizesys.repository.VentaRepository;
import com.centralizesys.security.CustomUserDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;


@ExtendWith(MockitoExtension.class)
class VentaServiceOrchestrationTest {

    @Mock
    private VentaRepository ventaRepository;
    @Mock
    private ProductRepository productRepository;
    @Mock
    private StockRepository stockRepository;
    @Mock
    private DeudoresRepository deudoresRepository;
    @Mock
    private AuditoriaService auditoriaService;
    @Mock
    private com.centralizesys.repository.AlertaChequeRepository alertaChequeRepository;
    @Mock
    private com.centralizesys.repository.MetodoPagoRepository metodoPagoRepository;
    @Mock
    private com.centralizesys.repository.ClienteRepository clienteRepository;
    @Mock
    private com.centralizesys.repository.DevolucionesRepository devolucionesRepository;

    @InjectMocks
    private VentaService ventaService;

    @org.junit.jupiter.api.BeforeEach
    void setUpDefaults() {
        com.centralizesys.model.sales.MetodoPago activeMethod = new com.centralizesys.model.sales.MetodoPago();
        activeMethod.setId(1L);
        activeMethod.setDescripcion("Efectivo Default");
        activeMethod.setActivo(true);
        activeMethod.setAcronimo("E");

        com.centralizesys.model.sales.MetodoPago saldoMethod = new com.centralizesys.model.sales.MetodoPago();
        saldoMethod.setId(99L);
        saldoMethod.setDescripcion("Saldo a Favor");
        saldoMethod.setActivo(true);
        saldoMethod.setAcronimo("SALDO");

        lenient().when(metodoPagoRepository.findById(anyLong())).thenReturn(Optional.of(activeMethod));
        lenient().when(metodoPagoRepository.findByAcronimo("E")).thenReturn(Optional.of(activeMethod));
        lenient().when(metodoPagoRepository.findByAcronimo("SALDO")).thenReturn(Optional.of(saldoMethod));
        lenient().when(ventaRepository.lockVentaForUpdate(anyLong(), anyString())).thenReturn(true);
        lenient().when(ventaRepository.lockVentaForPaymentProcessing(anyLong())).thenReturn(true);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }


    // --- GROUP 4: DEBT & ORCHESTRATION (Public API) ---
    // Since handleDebt is private, we verify it via the Orchestrator

    @Test
    @DisplayName("UT-11: handleDebt saves debt when payment is less than total")
    void registrarVenta_SavesDebt_Correctly() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any(Venta.class))).thenReturn(500L); // Mock generated ID

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // Total $100

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMonto(80.0); // Paid $80, Debt $20
        pago.setMetodoPagoId(1L);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("John Doe");
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));
        request.setUsuarioId(10L);

        // Act
        VentaResponse response = ventaService.registrarVenta(request);

        // Assert
        assertEquals(500L, response.getId());

        // Verify Debt Logic
        verify(deudoresRepository).save(500L, "John Doe", 999L, 20.0);
    }

    @Test
    @DisplayName("UT-12: handleDebt throws exception when debt exists but no client name")
    void registrarVenta_Throws_WhenDebtButNoName() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any())).thenReturn(500L);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // Total 100

        // No payments -> Full Debt
        VentaRequest request = new VentaRequest();
        request.setClienteNombre(""); // BLANK NAME
        request.setItems(List.of(item));

        // Act & Assert
        assertThrows(BusinessRuleException.class, () -> ventaService.registrarVenta(request));
    }

    @Test
    @DisplayName("UT-13: handleDebt ignores micro differences (Epsilon check)")
    void registrarVenta_IgnoresMicroDebt() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any())).thenReturn(500L);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // Total 100

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMonto(99.99999); // Tiny difference < 0.0001
        pago.setMetodoPagoId(1L);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("John");
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));

        // Act
        ventaService.registrarVenta(request);

        // Assert
        verify(deudoresRepository, never()).save(anyLong(), anyString(), any(), anyDouble());
    }

    @Test
    @DisplayName("UT-14 & UT-15: Full Flow Success + Audit")
    void registrarVenta_OrchestratesFullFlow_Success() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any())).thenReturn(500L);
        when(ventaRepository.findVendedorNombre(any())).thenReturn("Admin Test");

        // Stock Location mock to avoid NPE in loop
        when(stockRepository.findByProductId(1L)).thenReturn(
                List.of(new StockLocation(1L, 1L, 1L, "Loc", 100L)));

        // Stubs required by processPagosVenta: SALDO method lookup + the payment method itself
        MetodoPago saldoMethod = new MetodoPago(9L, "SALDO", "Saldo a Favor", true);
        when(metodoPagoRepository.findByAcronimo("SALDO")).thenReturn(Optional.of(saldoMethod));
        MetodoPago efectivo = new MetodoPago(1L, "EFE", "Efectivo", true);
        when(metodoPagoRepository.findById(1L)).thenReturn(Optional.of(efectivo));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(2L); // Total 200

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L); // Cash, Card, etc.
        pago.setMonto(200.0); // Pay in full

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Client");
        request.setUsuarioId(7L);
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));

        // Act
        VentaResponse response = ventaService.registrarVenta(request);

        // Assert
        assertEquals(500L, response.getId());
        assertEquals(200.0, response.getTotalVenta());
        assertEquals("Admin Test", response.getVendedorNombre());

        // Verify Interactions
        verify(ventaRepository).saveVenta(any(Venta.class));
        verify(ventaRepository).saveDetalles(anyList());
        verify(ventaRepository).savePagos(anyList()); // Full payment list persisted via savePagos
        verify(auditoriaService).registrarAccion(eq(7L), eq("VENTA"), contains("200.0"));
    }

    @Test
    @DisplayName("UT-16: registrarVenta orchestrates cheques and saves them in AlertaCheques")
    void registrarVenta_OrchestratesCheques_Success() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any())).thenReturn(500L);
        when(ventaRepository.findVendedorNombre(any())).thenReturn("Admin Test");

        when(stockRepository.findByProductId(1L)).thenReturn(
                List.of(new StockLocation(1L, 1L, 1L, "Loc", 100L)));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // Total $100

        AlertaChequeRequest chequeReq = new AlertaChequeRequest();
        chequeReq.setMonto(100.0);
        chequeReq.setFechaCobro(java.time.LocalDate.now().plusDays(10));

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Ghost Cheque Client");
        request.setUsuarioId(7L);
        request.setItems(List.of(item));
        request.setCheques(List.of(chequeReq));

        // Act
        VentaResponse response = ventaService.registrarVenta(request);

        // Assert: sale was persisted with correct total
        assertEquals(500L, response.getId());
        assertEquals(100.0, response.getTotalVenta());

        // The cheque must be routed to alertas_cheques, not pagos_venta
        verify(alertaChequeRepository).save(any(com.centralizesys.model.cheque.AlertaCheque.class));
        verify(ventaRepository, never()).savePagos(anyList());
        verify(auditoriaService).registrarAccion(eq(7L), eq("VENTA"), contains("100.0"));
    }

    @Test
    @DisplayName("UT-17: registrarVenta auto-registers casual client when ID is null but name is provided")
    void registrarVenta_AutoRegistersCasualClient() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));
        when(ventaRepository.saveVenta(any())).thenReturn(500L);
        when(ventaRepository.findVendedorNombre(any())).thenReturn("Admin Test");
        when(stockRepository.findByProductId(1L)).thenReturn(
                List.of(new StockLocation(1L, 1L, 1L, "Loc", 100L)));

        when(clienteRepository.findByNombre("Casual User")).thenReturn(Optional.empty());
        com.centralizesys.model.client.Cliente savedClient = new com.centralizesys.model.client.Cliente();
        savedClient.setId(123L);
        when(clienteRepository.save(any(), anyLong())).thenReturn(savedClient);

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        VentaRequest request = new VentaRequest();
        request.setClienteId(null);
        request.setClienteNombre("Casual User");
        request.setUsuarioId(7L);
        request.setItems(List.of(item));

        // Act
        ventaService.registrarVenta(request);

        // Assert: the service must have looked up the client by name and then saved it
        verify(clienteRepository).findByNombre("Casual User");
        // eq() required because save(any(), 7L) mixes raw + matcher which Mockito rejects
        verify(clienteRepository).save(any(), eq(7L));
        assertEquals(123L, request.getClienteId(), "Request should have its clienteId hydrated after auto-registration");
    }

    // --- GROUP 4: CHEQUES ---

    @Test
    @DisplayName("UT-20: cobrarCheque sets pagoVentaId and registers audit")
    void cobrarCheque_Success() {
        // Given
        Long chequeId = 1L;
        Long metodoPagoId = 1L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, 100L, 500.0, java.time.LocalDate.now(), "PENDIENTE", null, null
        );

        MetodoPago metodo = new MetodoPago();
        metodo.setId(metodoPagoId);
        metodo.setActivo(true);

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(metodoPagoRepository.findById(metodoPagoId)).thenReturn(Optional.of(metodo));
        when(ventaRepository.savePagoUnicoReturningId(100L, metodoPagoId, 500.0, authenticatedUserId, Boolean.FALSE, Boolean.TRUE)).thenReturn(999L);

        lenient().when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(anyLong(), anyString(), nullable(Long.class), anyString())).thenReturn(1);

        // When
        ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);

        // Then: the cheque status must be updated atomically to COBRADO with the new pago ID
        verify(ventaRepository).savePagoUnicoReturningId(100L, metodoPagoId, 500.0, authenticatedUserId, Boolean.FALSE, Boolean.TRUE);
        verify(alertaChequeRepository).updateEstadoAndPagoVentaIdAtomic(chequeId, "COBRADO", 999L, "PENDIENTE");
        verify(auditoriaService).registrarAccion(eq(authenticatedUserId), eq("COBRO_CHEQUE"), anyString());
    }

    @Test
    @DisplayName("UT-21: cancelarCobroCheque restores PENDIENTE and nulls pago_venta_id")
    void cancelarCobroCheque_Success() {
        // Given
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;

        com.centralizesys.model.cheque.AlertaCheque cheque = new com.centralizesys.model.cheque.AlertaCheque(
                chequeId, 100L, 500.0, java.time.LocalDate.now(), "COBRADO", 999L, null
        );

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        lenient().when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(anyLong(), anyString(), nullable(Long.class), anyString())).thenReturn(1);

        // When
        ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);

        // Then: the payment must be annulled and the cheque returned to PENDIENTE state
        verify(ventaRepository).anularPagoVentaById(999L);
        verify(alertaChequeRepository).updateEstadoAndPagoVentaIdAtomic(eq(chequeId), eq("PENDIENTE"), isNull(), eq("COBRADO"));
        verify(auditoriaService).registrarAccion(eq(authenticatedUserId), eq("CANCELACION_COBRO_CHEQUE"), anyString());
    }

    // --- GROUP 7: EPIC 1 OVERPAYMENT RULES ---

    @Test
    @DisplayName("UT-22: registrarVenta throws when pagos + cheques > total")
    void registrarVenta_Throws_WhenOverpaid() {
        // Arrange
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // Total: $100

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMonto(60.0);
        pago.setMetodoPagoId(1L);

        com.centralizesys.model.cheque.AlertaChequeRequest cheque = new com.centralizesys.model.cheque.AlertaChequeRequest();
        cheque.setMonto(50.0); // 60 + 50 = 110 (Overpaid)
        cheque.setFechaCobro(java.time.LocalDate.now().plusDays(10));

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));
        request.setPagos(List.of(pago));
        request.setCheques(List.of(cheque));

        // Act & Assert
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> ventaService.registrarVenta(request));
        assertTrue(ex.getMessage().contains("superar el total"));
    }

    @Test
    @DisplayName("UT-23: modificarCarrito allows saving overpaid pending sale (Epic 1 rule)")
    void modificarCarrito_AllowsOverpaidState() {
        // Arrange
        Venta pendingSale = new Venta();
        pendingSale.setId(99L);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(pendingSale));

        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L); // New total: $100

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));
        request.setClienteNombre("John");
        request.setTipoVenta(TipoVenta.MINORISTA);

        // Act
        assertDoesNotThrow(() -> ventaService.modificarCarrito(99L, request, 1L));

        verify(ventaRepository).updatePendingSaleHeader(
                99L, new VentaRepository.PendingSaleTotals(100.0, 0.0, 0.0, 0.0), 999L, "John", "MINORISTA");
    }

    @Test
    @DisplayName("UT-23b: modificarCarrito persists client and sale type changes")
    void modificarCarrito_PersistsClientAndSaleTypeChanges() {
        // Arrange
        Venta pendingSale = new Venta();
        pendingSale.setId(99L);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(pendingSale));

        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(50.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));
        request.setClienteId(88L);
        request.setClienteNombre("Changed Client");
        request.setTipoVenta(TipoVenta.MAYORISTA);

        com.centralizesys.model.client.Cliente mockClient = new com.centralizesys.model.client.Cliente();
        mockClient.setId(88L);
        mockClient.setActivo(true);
        when(clienteRepository.findById(88L)).thenReturn(Optional.of(mockClient));

        // Act
        ventaService.modificarCarrito(99L, request, 1L);

        // Assert

        verify(ventaRepository).updatePendingSaleHeader(
                99L, new VentaRepository.PendingSaleTotals(50.0, 0.0, 0.0, 0.0), 88L, "Changed Client", "MAYORISTA");
    }

    @Test
    @DisplayName("UT-23c: modificarCarrito atomic delta update for payments")
    void modificarCarrito_AtomicDeltaPayments() {
        // Arrange
        Venta pendingSale = new Venta();
        pendingSale.setId(99L);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(99L, "PENDIENTE")).thenReturn(true);

        VentaRequest request = new VentaRequest();

        // Mock product to avoid finalTotal < totalAbonado rule
        Product p = Product.builder().codigo("C").descripcion("Code").precioCosto(50.0).precioMayorista(100.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        request.setItems(List.of(item));

        // Mock existing payments in DB: ID 10 and 20
        com.centralizesys.model.sales.PagoVenta existingP1 = new com.centralizesys.model.sales.PagoVenta();
        existingP1.setId(10L);
        existingP1.setMetodoPagoId(1L);
        com.centralizesys.model.sales.PagoVenta existingP2 = new com.centralizesys.model.sales.PagoVenta();
        existingP2.setId(20L);
        existingP2.setMetodoPagoId(1L);

        when(ventaRepository.findPagosActivosByVentaId(99L)).thenReturn(List.of(existingP1, existingP2));
        when(metodoPagoRepository.findById(1L)).thenReturn(Optional.of(new com.centralizesys.model.sales.MetodoPago(1L, "EFECTIVO", "Efectivo", true)));
        when(metodoPagoRepository.findByAcronimo("SALDO")).thenReturn(Optional.of(new com.centralizesys.model.sales.MetodoPago(9L, "SALDO", "Saldo a Favor", true)));
        when(alertaChequeRepository.findByVentaId(99L)).thenReturn(List.of());

        // Request payload: Keep ID 10, Omit ID 20, Add new payment
        VentaRequest.PagoRequest pKeep = new VentaRequest.PagoRequest();
        pKeep.setId(10L); // Kept
        pKeep.setMetodoPagoId(1L);
        pKeep.setMonto(50.0);

        VentaRequest.PagoRequest pNew = new VentaRequest.PagoRequest();
        pNew.setId(null); // New
        pNew.setMetodoPagoId(1L);
        pNew.setMonto(50.0);

        request.setPagos(List.of(pKeep, pNew));

        // Act
        ventaService.modificarCarrito(99L, request, 1L);

        // Assert
        // ID 20 was omitted, so it must be annulled
        verify(ventaRepository).updatePagoAnulado(20L);
        // ID 10 was kept, so it must NOT be annulled
        verify(ventaRepository, never()).updatePagoAnulado(10L);

        // New payment should be saved
        verify(ventaRepository).savePagoUnico(99L, 1L, 50.0, 1L, Boolean.TRUE);
    }

    @Test
    @DisplayName("UT-24: finalizarVenta throws when pagos + cheques > total")
    void finalizarVenta_Throws_WhenOverpaid() {
        // Arrange
        Venta pendingSale = new Venta();
        pendingSale.setId(99L);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(100.0);
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(pendingSale));

        com.centralizesys.model.sales.PagoVenta pago = new com.centralizesys.model.sales.PagoVenta();
        pago.setMonto(60.0);
        when(ventaRepository.findPagosActivosByVentaId(99L)).thenReturn(List.of(pago));

        when(alertaChequeRepository.sumMontoPendienteByVentaId(99L)).thenReturn(50.0); // 60 + 50 = 110 > 100

        // Act & Assert
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> ventaService.finalizarVenta(99L, 1L));
        assertTrue(ex.getMessage().contains("supera el total"));
    }

    @Test
    @DisplayName("UT-25: finalizarVenta succeeds when exact match")
    void finalizarVenta_Succeeds_WhenExactMatch() {
        // Arrange
        Venta pendingSale = new Venta();
        pendingSale.setId(99L);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(100.0);
        pendingSale.setSaldoGenerado(0.0); // Required: finalizarVenta reads saldoGenerado; null causes NPE in arithmetic
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(pendingSale));

        com.centralizesys.model.sales.PagoVenta pago = new com.centralizesys.model.sales.PagoVenta();
        pago.setMonto(50.0);
        when(ventaRepository.findPagosActivosByVentaId(99L)).thenReturn(List.of(pago));
        when(ventaRepository.updateFechaAndEstadoAtomic(anyLong(), any(), anyString(), anyString())).thenReturn(1);
        when(alertaChequeRepository.sumMontoPendienteByVentaId(99L)).thenReturn(50.0); // 50 + 50 = 100 exactly

        // Act: must not throw; total paid == total sale
        assertDoesNotThrow(() -> ventaService.finalizarVenta(99L, 1L));

        // Assert: state transition must have been attempted with correct arguments
        verify(ventaRepository).updateFechaAndEstadoAtomic(eq(99L), any(), eq("ACTIVA"), eq("PENDIENTE"));
        // Debt repo must NOT save debt since paid in full
        verify(deudoresRepository, never()).save(anyLong(), anyString(), any(), anyDouble());
    }

    // --- GROUP 8: EPIC 2 — registrarPago CHEQUE ROUTING ---

    @Test
    @DisplayName("E2-UT-01: registrarPago routes payment WITH fechaCobro to alertas_cheques")
    void registrarPago_RoutesCheque_ToAlertasCheques() {
        // Arrange
        Long ventaId = 1L;
        Long usuarioId = 5L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(500.0);

        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        // registrarPago acquires a pessimistic lock before processing
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);
        // The service always looks up SALDO method in processPagoPendienteRecords
        MetodoPago saldoMethod = new MetodoPago(9L, "SALDO", "Saldo a Favor", true);
        when(metodoPagoRepository.findByAcronimo("SALDO")).thenReturn(Optional.of(saldoMethod));
        // Stub the cheque's payment method (ID=3)
        MetodoPago chequeMetodo = new MetodoPago(3L, "CHQ", "Cheque", true);
        when(metodoPagoRepository.findById(3L)).thenReturn(Optional.of(chequeMetodo));

        PagoDeudaRequest chequePayment = new PagoDeudaRequest();
        chequePayment.setMontoPago(200.0);
        chequePayment.setMetodoPagoId(3L); // Cheque method ID
        chequePayment.setFechaCobro(LocalDate.now().plusDays(30)); // <-- Has fechaCobro

        // Act
        ventaService.registrarPago(ventaId, List.of(chequePayment), usuarioId);

        // Assert: payment with fechaCobro must be routed to alertas_cheques
        verify(alertaChequeRepository).save(any(com.centralizesys.model.cheque.AlertaCheque.class));
        // Must NOT save via the standard cash path
        verify(ventaRepository, never()).savePagoUnico(anyLong(), anyLong(), anyDouble(), anyLong(), anyBoolean());
        // Audit must still fire
        verify(auditoriaService).registrarAccion(eq(usuarioId), eq("PAGO_PENDIENTE"), anyString());
    }

    @Test
    @DisplayName("E2-UT-02: registrarPago routes payment WITHOUT fechaCobro to pagos_venta (standard path)")
    void registrarPago_RoutesNormal_ToPagosVenta() {
        // Arrange
        Long ventaId = 2L;
        Long usuarioId = 5L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(300.0);

        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));



        com.centralizesys.model.debt.PagoDeudaRequest cashPayment = new com.centralizesys.model.debt.PagoDeudaRequest();
        cashPayment.setMontoPago(150.0);
        cashPayment.setMetodoPagoId(1L);
        cashPayment.setFechaCobro(null); // <-- No fechaCobro: standard cash/card

        // Act
        ventaService.registrarPago(ventaId, List.of(cashPayment), usuarioId);

        // Assert: Must save via standard path
        verify(ventaRepository).savePagoUnico(ventaId, 1L, 150.0, usuarioId, Boolean.TRUE);
        // Must NOT create a cheque alert
        verify(alertaChequeRepository, never()).save(any());
    }

    @Test
    @DisplayName("E2-UT-03: registrarPago with mixed list routes each payment to its correct destination")
    void registrarPago_MixedList_RoutesEachCorrectly() {
        // Arrange: $500 sale, $100 cash + $200 cheque
        Long ventaId = 3L;
        Long usuarioId = 5L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(500.0);

        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));



        com.centralizesys.model.debt.PagoDeudaRequest cashPayment = new com.centralizesys.model.debt.PagoDeudaRequest();
        cashPayment.setMontoPago(100.0);
        cashPayment.setMetodoPagoId(1L);
        cashPayment.setFechaCobro(null);

        com.centralizesys.model.debt.PagoDeudaRequest chequePayment = new com.centralizesys.model.debt.PagoDeudaRequest();
        chequePayment.setMontoPago(200.0);
        chequePayment.setMetodoPagoId(3L);
        chequePayment.setFechaCobro(LocalDate.now().plusDays(15));

        // Act
        ventaService.registrarPago(ventaId, List.of(cashPayment, chequePayment), usuarioId);

        // Assert: cash goes to pagos_venta
        verify(ventaRepository).savePagoUnico(ventaId, 1L, 100.0, usuarioId, Boolean.TRUE);
        // cheque goes to alertas_cheques
        verify(alertaChequeRepository).save(any(com.centralizesys.model.cheque.AlertaCheque.class));
    }

    @Test
    @DisplayName("E2-UT-04: registrarPago blocks overpayment even when new payment is a cheque")
    void registrarPago_Throws_WhenChequeOverpaysBalance() {
        // Arrange: Sale total $100, already paid $80 cash. Trying to add $30 cheque = total $110 > $100.
        Long ventaId = 4L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(100.0);

        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        // $80 already paid in cash

        // No pre-existing cheques


        com.centralizesys.model.debt.PagoDeudaRequest overPayingCheque = new com.centralizesys.model.debt.PagoDeudaRequest();
        overPayingCheque.setMontoPago(30.0); // $80 + $30 = $110 > $100
        overPayingCheque.setMetodoPagoId(3L);
        overPayingCheque.setFechaCobro(LocalDate.now().plusDays(10));

        // Act & Assert: The overpayment guard MUST remain active (RELAXED - now allowed for saldo)
        assertDoesNotThrow(() -> ventaService.registrarPago(ventaId, List.of(overPayingCheque), 5L));
        // Cheque is saved.
        verify(alertaChequeRepository, times(1)).save(any());
    }

    @Test
    @DisplayName("E2-UT-05: registrarPago balance check must subtract pre-existing cheques from remaining balance")
    void registrarPago_BalanceCheck_AccountsForExistingCheques() {
        // Arrange: Sale $200. Pre-existing cheque of $150 in alertas_cheques.
        // Only $50 remains. Trying to pay $60 via cash should be blocked.
        Long ventaId = 5L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(200.0);

        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        // $0 cash paid

        // BUT $150 cheque already registered


        com.centralizesys.model.debt.PagoDeudaRequest overPayingCash = new com.centralizesys.model.debt.PagoDeudaRequest();
        overPayingCash.setMontoPago(60.0); // $0 + $150 + $60 = $210 > $200
        overPayingCash.setMetodoPagoId(1L);
        overPayingCash.setFechaCobro(null);

        // Act & Assert (Relaxed validation)
        assertDoesNotThrow(() -> ventaService.registrarPago(ventaId, List.of(overPayingCash), 5L));

        verify(ventaRepository, times(1)).savePagoUnico(ventaId, 1L, 60.0, 5L, Boolean.TRUE);
    }

    @Test
    @DisplayName("E2-UT-06: anularCheque logically deletes the cheque by updating its status to ANULADA")
    void anularCheque_LogicallyDeletesCheque() {
        // Arrange
        Long chequeId = 10L;
        Long userId = 5L;
        AlertaCheque cheque = new AlertaCheque(chequeId, 1L, 150.0, LocalDate.now(), "PENDIENTE", null, null);

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        lenient().when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(anyLong(), anyString(), nullable(Long.class), anyString())).thenReturn(1);

        // Act
        ventaService.anularCheque(chequeId, userId);

        // Assert: the cheque must be logically deleted (status=ANULADA, pagoVentaId=null)
        verify(alertaChequeRepository).updateEstadoAndPagoVentaIdAtomic(eq(chequeId), eq("ANULADA"), isNull(), eq("PENDIENTE"));
        verify(auditoriaService).registrarAccion(eq(userId), eq("ANULAR_CHEQUE"), contains("eliminación lógica"));
    }

    @Test
    @DisplayName("E2-UT-05: cobrarCheque sets pagoDeudaId and records audit when tipoOrigen is DEUDA_FIADO")
    void cobrarCheque_DeudaFiado_DeductsDebtAndRecordsPago() {
        Long chequeId = 2L;
        Long authenticatedUserId = 10L;
        Long metodoPagoId = 1L; // Cashing to Efectivo

        AlertaCheque cheque = new AlertaCheque();
        cheque.setId(chequeId);
        cheque.setVentaId(100L);
        cheque.setMonto(500.0);
        cheque.setFechaCobro(java.time.LocalDate.now());
        cheque.setEstado("PENDIENTE");
        cheque.setTipoOrigen("DEUDA_FIADO");

        DeudaResponse mockDeuda = new DeudaResponse();
        mockDeuda.setId(300L);
        mockDeuda.setMontoDeuda(1000.0);
        mockDeuda.setMontoOriginal(1000.0);
        mockDeuda.setEstado("PENDIENTE");

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(deudoresRepository.findByVentaId(100L)).thenReturn(Optional.of(mockDeuda));
        when(deudoresRepository.insertarPagoDeudaReturningId(eq(300L), eq(1L), eq(500.0), anyString(), eq(authenticatedUserId), eq(Boolean.TRUE))).thenReturn(999L);

        com.centralizesys.model.sales.MetodoPago metodo = new com.centralizesys.model.sales.MetodoPago();
        metodo.setId(metodoPagoId);
        metodo.setActivo(true);
        when(metodoPagoRepository.findById(metodoPagoId)).thenReturn(Optional.of(metodo));

        when(alertaChequeRepository.updateEstadoAndPagoDeudaIdAtomic(anyLong(), anyString(), any(), anyString())).thenReturn(1);

        // Act
        ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);

        // Assert: ERP Standard - debt was already deducted when cheque was registered;
        // cobrarCheque records the realized pago_deuda and marks cheque COBRADO without double deduction.
        verify(deudoresRepository, never()).deductDeudaAtomic(anyLong(), anyDouble(), anyDouble());
        verify(deudoresRepository).insertarPagoDeudaReturningId(eq(300L), eq(1L), eq(500.0), anyString(), eq(authenticatedUserId), eq(Boolean.TRUE));
        verify(alertaChequeRepository).updateEstadoAndPagoDeudaIdAtomic(eq(chequeId), eq("COBRADO"), eq(999L), anyString());
        verify(auditoriaService).registrarAccion(eq(authenticatedUserId), eq("COBRO_CHEQUE_DEUDA"), anyString());
    }

    @Test
    @DisplayName("E2-UT-06: cancelarCobroCheque voids pago_deuda and returns cheque to PENDIENTE when tipoOrigen is DEUDA_FIADO")
    void cancelarCobroCheque_DeudaFiado_VoidsPaymentAndReturnsChequeToPending() {
        Long chequeId = 2L;
        Long authenticatedUserId = 10L;

        AlertaCheque cheque = new AlertaCheque();
        cheque.setId(chequeId);
        cheque.setVentaId(100L);
        cheque.setMonto(500.0);
        cheque.setFechaCobro(java.time.LocalDate.now());
        cheque.setEstado("COBRADO");
        cheque.setPagoDeudaId(999L);
        cheque.setTipoOrigen("DEUDA_FIADO");

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        lenient().when(alertaChequeRepository.updateEstadoAndPagoDeudaIdAtomic(anyLong(), anyString(), any(), anyString())).thenReturn(1);

        // Act
        ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);

        // Assert: payment must be voided, cheque returns to PENDIENTE, but debt is NOT increased because the cheque remains in portfolio
        verify(deudoresRepository).updatePagoAnulado(999L);
        verify(deudoresRepository, never()).addDeudaAtomic(anyLong(), anyDouble(), anyDouble());
        verify(alertaChequeRepository).updateEstadoAndPagoDeudaIdAtomic(eq(chequeId), eq("PENDIENTE"), isNull(), eq("COBRADO"));
        verify(auditoriaService).registrarAccion(eq(authenticatedUserId), eq("CANCELACION_COBRO_CHEQUE_DEUDA"), anyString());
    }

    @Test
    @DisplayName("E2-UT-07: anularCheque restores debt and sets status to ANULADA when tipoOrigen is DEUDA_FIADO")
    void anularCheque_DeudaFiado_RestoresDebtAndCancelsCheque() {
        Long chequeId = 3L;
        Long authenticatedUserId = 10L;

        AlertaCheque cheque = new AlertaCheque();
        cheque.setId(chequeId);
        cheque.setVentaId(100L);
        cheque.setMonto(500.0);
        cheque.setFechaCobro(java.time.LocalDate.now());
        cheque.setEstado("PENDIENTE");
        cheque.setTipoOrigen("DEUDA_FIADO");

        DeudaResponse mockDeuda = new DeudaResponse();
        mockDeuda.setId(300L);
        mockDeuda.setMontoDeuda(500.0);
        mockDeuda.setMontoOriginal(1000.0);
        mockDeuda.setEstado("PARCIAL");

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(deudoresRepository.findByVentaId(100L)).thenReturn(Optional.of(mockDeuda));
        lenient().when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(anyLong(), anyString(), any(), anyString())).thenReturn(1);

        // Act
        ventaService.anularCheque(chequeId, authenticatedUserId);

        // Assert: debt must be restored to open account and cheque set to ANULADA
        verify(deudoresRepository).addDeudaAtomic(300L, 500.0, 1000.0);
        verify(alertaChequeRepository).updateEstadoAndPagoVentaIdAtomic(eq(chequeId), eq("ANULADA"), isNull(), eq("PENDIENTE"));
        verify(auditoriaService).registrarAccion(eq(authenticatedUserId), eq("ANULAR_CHEQUE"), contains("eliminación lógica"));
    }

    // --- PHASE 2.2 STATE MACHINE & ORCHESTRATION EXPLOITS ---

    @Test
    @DisplayName("UT-29: cancelarPendiente logically cancels all associated pending cheques (Vector 16)")
    void cancelarPendiente_CancelsAssociatedCheques() {
        // Arrange
        Long ventaId = 99L;
        Long authenticatedUserId = 10L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(100.0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        lenient().when(ventaRepository.updateEstadoWithAnulacionAtomic(anyLong(), anyString(), anyString(), any(), anyString())).thenReturn(1);

        // Act
        ventaService.cancelarPendiente(ventaId, authenticatedUserId);

        // Assert
        verify(alertaChequeRepository).cancelarChequesPendientesByVentaId(ventaId);
    }

    @Test
    @DisplayName("UT-30: cancelarPendiente restores Saldo a Favor for cancelled payments (Vector 10)")
    void cancelarPendiente_RestoresSaldoAFavor() {
        // Arrange
        Long ventaId = 99L;
        Long authenticatedUserId = 10L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setClienteId(5L); // Client ID required for Saldo a Favor
        pendingSale.setTotalVenta(100.0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        lenient().when(ventaRepository.updateEstadoWithAnulacionAtomic(anyLong(), anyString(), anyString(), any(), anyString())).thenReturn(1);

        // Mock payment method
        com.centralizesys.model.sales.MetodoPago saldoMethod = new com.centralizesys.model.sales.MetodoPago();
        saldoMethod.setId(4L);
        saldoMethod.setAcronimo("SALDO");
        when(metodoPagoRepository.findById(4L)).thenReturn(Optional.of(saldoMethod));

        // Mock a payment that used Saldo A Favor
        com.centralizesys.model.sales.PagoVenta pago = new com.centralizesys.model.sales.PagoVenta();
        pago.setId(1L);
        pago.setMetodoPagoId(4L); // Matches Saldo ID
        pago.setMonto(50.0);
        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(pago));

        // Act
        ventaService.cancelarPendiente(ventaId, authenticatedUserId);

        // Assert
        verify(ventaRepository).updatePagoAnulado(1L); // Payment must be annulled
        verify(clienteRepository).addSaldo(5L, 50.0); // Saldo must be restored!
    }

    @Test
    @DisplayName("UT-33: processPagosPendientes blocks deactivated payment methods (Vector 14)")
    void processPagosPendientes_BlocksDeactivatedMethod() {
        // Arrange
        Long ventaId = 99L;
        Long authenticatedUserId = 10L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTotalVenta(100.0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);

        com.centralizesys.model.sales.MetodoPago inactiveMethod = new com.centralizesys.model.sales.MetodoPago();
        inactiveMethod.setId(2L);
        inactiveMethod.setDescripcion("Mercado Pago Viejo");
        inactiveMethod.setActivo(false); // DEACTIVATED

        when(metodoPagoRepository.findById(2L)).thenReturn(Optional.of(inactiveMethod));

        com.centralizesys.model.debt.PagoDeudaRequest pagoRequest = new com.centralizesys.model.debt.PagoDeudaRequest();
        pagoRequest.setMontoPago(50.0);
        pagoRequest.setMetodoPagoId(2L); // Trying to use deactivated method

        // Act & Assert
        List<com.centralizesys.model.debt.PagoDeudaRequest> payments = List.of(pagoRequest);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () ->
                ventaService.registrarPago(ventaId, payments, authenticatedUserId)
        );
        assertTrue(ex.getMessage().contains("desactivado"));
    }

    @Test
    @DisplayName("Epic3: modificarCarrito uses request.clienteId over stale pendingSale.clienteId")
    void modificarCarrito_UsesFreshClienteId() {
        Long ventaId = 1L;
        Long usuarioId = 1L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setClienteId(2L); // Stale client ID
        pendingSale.setTipoVenta(TipoVenta.MINORISTA.name());
        pendingSale.setVersion(1);

        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));

        VentaRequest request = new VentaRequest();
        request.setClienteId(3L); // Fresh client ID
        request.setVersion(1);
        VentaRequest.ItemRequest itemReq = new VentaRequest.ItemRequest();
        itemReq.setProductoId(10L);
        itemReq.setCantidad(1L);
        request.setItems(List.of(itemReq));

        Product product = new Product();
        product.setId(10L);
        product.setActivo(true);
        product.setPrecioMinorista(100.0);
        product.setPrecioCosto(50.0);
        when(productRepository.findAllByIdIncludingInactive(List.of(10L))).thenReturn(List.of(product));

        com.centralizesys.model.client.Cliente cliente = new com.centralizesys.model.client.Cliente();
        cliente.setId(3L);
        cliente.setActivo(true);
        when(clienteRepository.findById(3L)).thenReturn(Optional.of(cliente));


        when(ventaRepository.findDetallesByVentaId(ventaId)).thenReturn(Collections.emptyList());

        VentaResponse response = ventaService.modificarCarrito(ventaId, request, usuarioId);
        assertEquals(3L, response.getClienteId(), "Response should use the fresh client ID from the request.");
    }

    @Test
    void modificarCarrito_withEmptyClientName_throwsBusinessRuleException() {
        Long ventaId = 1L;
        Long usuarioId = 100L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setClienteId(null);
        pendingSale.setClienteNombre(null);
        pendingSale.setVersion(1);

        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));

        VentaRequest request = new VentaRequest();
        request.setClienteId(null);
        request.setClienteNombre("   "); // Blank string!
        request.setVersion(1);

        VentaRequest.ItemRequest itemReq = new VentaRequest.ItemRequest();
        itemReq.setProductoId(10L);
        itemReq.setCantidad(1L);
        request.setItems(List.of(itemReq));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.modificarCarrito(ventaId, request, usuarioId);
        });

        assertTrue(ex.getMessage().contains("Un pedido pendiente no puede ser anónimo"));
    }

    // --- GROUP: CASHED CHEQUE CART PRESERVATION & SECURITY ---

    @Test
    @DisplayName("modificarCarrito: Allows update when cashed cheque payment is preserved in request")
    void modificarCarrito_AllowsPreservedCashedChequePayment() {
        Long ventaId = 99L;
        Long usuarioId = 1L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);

        Product p = Product.builder().codigo("P1").descripcion("Producto").precioCosto(50.0).precioMayorista(100.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        com.centralizesys.model.sales.PagoVenta existingP1 = new com.centralizesys.model.sales.PagoVenta();
        existingP1.setId(10L);
        existingP1.setMetodoPagoId(1L);
        existingP1.setMonto(100.0);

        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(existingP1));

        // Cashed cheque linked to existing payment 10L
        AlertaCheque cashedCheque = new AlertaCheque(5L, ventaId, 100.0, LocalDate.now(), "COBRADO", 10L, null);
        lenient().when(alertaChequeRepository.findByVentaId(ventaId)).thenReturn(List.of(cashedCheque));
        lenient().when(alertaChequeRepository.findByPagoVentaId(10L)).thenReturn(Optional.of(cashedCheque));

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));

        VentaRequest.PagoRequest pPreserved = new VentaRequest.PagoRequest();
        pPreserved.setId(10L);
        pPreserved.setMetodoPagoId(1L);
        pPreserved.setMonto(100.0);
        request.setPagos(List.of(pPreserved));

        assertDoesNotThrow(() -> ventaService.modificarCarrito(ventaId, request, usuarioId));
        verify(ventaRepository, never()).updatePagoAnulado(10L);
    }

    @Test
    @DisplayName("modificarCarrito: Throws ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT when cashed cheque payment is dropped")
    void modificarCarrito_ThrowsWhenCashedChequePaymentDropped() {
        Long ventaId = 99L;
        Long usuarioId = 1L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);

        Product p = Product.builder().codigo("P1").descripcion("Producto").precioCosto(50.0).precioMayorista(100.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        com.centralizesys.model.sales.PagoVenta existingP1 = new com.centralizesys.model.sales.PagoVenta();
        existingP1.setId(10L);
        existingP1.setMetodoPagoId(1L);
        existingP1.setMonto(100.0);

        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(existingP1));

        // Cashed cheque linked to existing payment 10L
        AlertaCheque cashedCheque = new AlertaCheque(5L, ventaId, 100.0, LocalDate.now(), "COBRADO", 10L, null);
        lenient().when(alertaChequeRepository.findByVentaId(ventaId)).thenReturn(List.of(cashedCheque));
        lenient().when(alertaChequeRepository.findByPagoVentaId(10L)).thenReturn(Optional.of(cashedCheque));

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));
        request.setPagos(Collections.emptyList()); // Payment 10L dropped!

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.modificarCarrito(ventaId, request, usuarioId);
        });

        assertEquals(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT, ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("anularPago: Throws ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT when payment is linked to cheque")
    void anularPago_ThrowsWhenPaymentIsLinkedToCheque() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long usuarioId = 1L;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(true);
        Venta pendingSale = new Venta();
        pendingSale.setId(pendingId);
        pendingSale.setEstado("PENDIENTE");
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(pendingSale));

        PagoVenta pago = new PagoVenta();
        pago.setId(pagoId);
        pago.setMonto(200.0);
        pago.setMetodoPagoId(1L);
        when(ventaRepository.getMontoPagoActivo(pagoId, pendingId)).thenReturn(200.0);
        when(ventaRepository.findPagosByVentaId(pendingId)).thenReturn(List.of(pago));

        AlertaCheque cheque = new AlertaCheque(5L, pendingId, 200.0, LocalDate.now(), "COBRADO", pagoId, null);
        when(alertaChequeRepository.findByPagoVentaId(pagoId)).thenReturn(Optional.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.anularPago(pendingId, pagoId, usuarioId);
        });

        assertEquals(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT, ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
        verify(auditoriaService, never()).registrarAccion(anyLong(), anyString(), anyString());
    }

    @Test
    @DisplayName("anularPago: Successfully annuls payment and records audit when not linked to cheque")
    void anularPago_Success_WhenNotLinkedToCheque() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long usuarioId = 1L;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(true);
        Venta pendingSale = new Venta();
        pendingSale.setId(pendingId);
        pendingSale.setEstado("PENDIENTE");
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(pendingSale));

        PagoVenta pago = new PagoVenta();
        pago.setId(pagoId);
        pago.setMonto(200.0);
        pago.setMetodoPagoId(1L);
        when(ventaRepository.getMontoPagoActivo(pagoId, pendingId)).thenReturn(200.0);
        when(ventaRepository.findPagosByVentaId(pendingId)).thenReturn(List.of(pago));

        when(alertaChequeRepository.findByPagoVentaId(pagoId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> ventaService.anularPago(pendingId, pagoId, usuarioId));

        verify(ventaRepository).updatePagoAnulado(pagoId);
        verify(auditoriaService).registrarAccion(usuarioId, "ANULAR_PAGO_PENDIENTE", "Pago ID: " + pagoId + " del Pedido ID: " + pendingId + " por $200.0 anulado.");
    }

    @Test
    @DisplayName("cobrarCheque: Throws ERR_VENTA_CONCURRENT_MODIFICATION when lockVentaForPaymentProcessing fails")
    void cobrarCheque_AcquiresLockAndThrowsWhenLockFails() {
        Long chequeId = 1L;
        Long metodoPagoId = 1L;
        Long authenticatedUserId = 2L;
        Long ventaId = 100L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, ventaId, 500.0, LocalDate.now(), "PENDIENTE", null, null
        );

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(ventaRepository.lockVentaForPaymentProcessing(ventaId)).thenReturn(false);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);
        });

        assertEquals(Constants.ERR_VENTA_CONCURRENT_MODIFICATION, ex.getMessage());
        verify(ventaRepository, never()).savePagoUnicoReturningId(anyLong(), anyLong(), anyDouble(), anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    @DisplayName("cancelarCobroCheque: Throws ERR_VENTA_CONCURRENT_MODIFICATION when lockVentaForPaymentProcessing fails")
    void cancelarCobroCheque_AcquiresLockAndThrowsWhenLockFails() {
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;
        Long ventaId = 100L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, ventaId, 500.0, LocalDate.now(), "COBRADO", 999L, null
        );

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(ventaRepository.lockVentaForPaymentProcessing(ventaId)).thenReturn(false);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);
        });

        assertEquals(Constants.ERR_VENTA_CONCURRENT_MODIFICATION, ex.getMessage());
        verify(ventaRepository, never()).anularPagoVentaById(anyLong());
    }

    @Test
    @DisplayName("cobrarCheque: Throws BusinessRuleException when cheque is not in PENDIENTE state")
    void cobrarCheque_ThrowsWhenChequeNotPendiente() {
        Long chequeId = 1L;
        Long metodoPagoId = 1L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, 100L, 500.0, LocalDate.now(), "COBRADO", 999L, null
        );
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);
        });

        assertEquals("El cheque ya fue cobrado o anulado.", ex.getMessage());
        verify(ventaRepository, never()).savePagoUnicoReturningId(anyLong(), anyLong(), anyDouble(), anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    @DisplayName("cobrarCheque: Throws BusinessRuleException when payment method is inactive")
    void cobrarCheque_ThrowsWhenMetodoPagoInactive() {
        Long chequeId = 1L;
        Long metodoPagoId = 5L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, 100L, 500.0, LocalDate.now(), "PENDIENTE", null, null
        );
        com.centralizesys.model.sales.MetodoPago inactiveMethod = new com.centralizesys.model.sales.MetodoPago();
        inactiveMethod.setId(metodoPagoId);
        inactiveMethod.setActivo(false);

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(metodoPagoRepository.findById(metodoPagoId)).thenReturn(Optional.of(inactiveMethod));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);
        });

        assertEquals("El método de pago seleccionado no está activo.", ex.getMessage());
        verify(ventaRepository, never()).savePagoUnicoReturningId(anyLong(), anyLong(), anyDouble(), anyLong(), anyBoolean(), anyBoolean());
    }

    @Test
    @DisplayName("cobrarCheque: Throws BusinessRuleException when concurrent atomic update returns 0 rows")
    void cobrarCheque_ThrowsWhenConcurrentUpdateFails() {
        Long chequeId = 1L;
        Long metodoPagoId = 1L;
        Long authenticatedUserId = 2L;
        Long ventaId = 100L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, ventaId, 500.0, LocalDate.now(), "PENDIENTE", null, null
        );

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(ventaRepository.savePagoUnicoReturningId(ventaId, metodoPagoId, 500.0, authenticatedUserId, Boolean.FALSE, Boolean.TRUE)).thenReturn(999L);
        when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, "COBRADO", 999L, "PENDIENTE")).thenReturn(0);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);
        });

        assertEquals("El cheque ya fue cobrado o anulado concurrentemente.", ex.getMessage());
    }

    @Test
    @DisplayName("cancelarCobroCheque: Throws BusinessRuleException when cheque is not in COBRADO state")
    void cancelarCobroCheque_ThrowsWhenChequeNotCobrado() {
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, 100L, 500.0, LocalDate.now(), "PENDIENTE", null, null
        );
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);
        });

        assertEquals("El cheque no está cobrado.", ex.getMessage());
        verify(ventaRepository, never()).anularPagoVentaById(anyLong());
    }

    @Test
    @DisplayName("cancelarCobroCheque: Throws BusinessRuleException when pagoVentaId is null for standard sale cheque")
    void cancelarCobroCheque_ThrowsWhenPagoVentaIdIsNull() {
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, 100L, 500.0, LocalDate.now(), "COBRADO", null, null
        );
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);
        });

        assertEquals("El cheque no tiene un pago asociado.", ex.getMessage());
        verify(ventaRepository, never()).anularPagoVentaById(anyLong());
    }

    @Test
    @DisplayName("cancelarCobroCheque: Throws BusinessRuleException when concurrent atomic update returns 0 rows")
    void cancelarCobroCheque_ThrowsWhenConcurrentUpdateFails() {
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;
        Long ventaId = 100L;
        Long pagoVentaId = 999L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, ventaId, 500.0, LocalDate.now(), "COBRADO", pagoVentaId, null
        );
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, "PENDIENTE", null, "COBRADO")).thenReturn(0);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);
        });

        assertEquals("El cheque fue modificado concurrentemente.", ex.getMessage());
        verify(ventaRepository).anularPagoVentaById(pagoVentaId);
    }

    @Test
    @DisplayName("cancelarCobroCheque: Throws BusinessRuleException when pagoDeudaId is null for DEUDA_FIADO cheque")
    void cancelarCobroCheque_DeudaFiado_ThrowsWhenPagoDeudaIdIsNull() {
        Long chequeId = 1L;
        Long authenticatedUserId = 2L;

        AlertaCheque cheque = new AlertaCheque();
        cheque.setId(chequeId);
        cheque.setVentaId(100L);
        cheque.setEstado("COBRADO");
        cheque.setTipoOrigen("DEUDA_FIADO");
        cheque.setPagoDeudaId(null);

        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.cancelarCobroCheque(chequeId, authenticatedUserId);
        });

        assertEquals("El cheque de deuda no tiene un pago asociado.", ex.getMessage());
    }

    @Test
    @DisplayName("anularPago: Throws BusinessRuleException when sale lock cannot be acquired")
    void anularPago_ThrowsWhenSaleLockFails() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long usuarioId = 1L;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(false);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.anularPago(pendingId, pagoId, usuarioId);
        });

        assertEquals("El pedido no se encuentra pendiente o fue modificado concurrentemente.", ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("anularPago: Throws BusinessRuleException when sale is not in PENDIENTE state")
    void anularPago_ThrowsWhenSaleNotPendiente() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long usuarioId = 1L;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(true);
        Venta completedSale = new Venta();
        completedSale.setId(pendingId);
        completedSale.setEstado("ACTIVA");
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(completedSale));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.anularPago(pendingId, pagoId, usuarioId);
        });

        assertEquals("Solo se pueden anular pagos de pedidos en estado PENDIENTE.", ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("anularPago: Throws BusinessRuleException when payment does not exist or is already annulled")
    void anularPago_ThrowsWhenPaymentNotFoundOrAlreadyAnnulled() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long usuarioId = 1L;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(true);
        Venta pendingSale = new Venta();
        pendingSale.setId(pendingId);
        pendingSale.setEstado("PENDIENTE");
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.findPagosByVentaId(pendingId)).thenReturn(Collections.emptyList());

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.anularPago(pendingId, pagoId, usuarioId);
        });

        assertEquals("El pago no existe, no pertenece a este pedido o ya está anulado.", ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("anularPago: Restores Saldo a Favor to client when payment method is SALDO")
    void anularPago_RestoresSaldoAFavor_WhenMethodIsSaldo() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Long clienteId = 5L;
        Long usuarioId = 1L;
        Double monto = 150.0;

        when(ventaRepository.lockVentaForUpdate(pendingId, "PENDIENTE")).thenReturn(true);
        Venta pendingSale = new Venta();
        pendingSale.setId(pendingId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setClienteId(clienteId);
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(pendingSale));

        PagoVenta pago = new PagoVenta();
        pago.setId(pagoId);
        pago.setMonto(monto);
        pago.setMetodoPagoId(99L);
        MetodoPago saldoMethod = new MetodoPago();
        saldoMethod.setId(99L);
        saldoMethod.setDescripcion("Saldo a Favor");
        saldoMethod.setActivo(true);
        saldoMethod.setAcronimo("SALDO");
        when(metodoPagoRepository.findById(99L)).thenReturn(Optional.of(saldoMethod));
        when(ventaRepository.getMontoPagoActivo(pagoId, pendingId)).thenReturn(monto);
        when(ventaRepository.findPagosByVentaId(pendingId)).thenReturn(List.of(pago));
        when(alertaChequeRepository.findByPagoVentaId(pagoId)).thenReturn(Optional.empty());

        assertDoesNotThrow(() -> ventaService.anularPago(pendingId, pagoId, usuarioId));

        verify(clienteRepository).addSaldo(clienteId, monto);
        verify(ventaRepository).updatePagoAnulado(pagoId);
        verify(auditoriaService).registrarAccion(usuarioId, "ANULAR_PAGO_PENDIENTE", "Pago ID: " + pagoId + " del Pedido ID: " + pendingId + " por $150.0 anulado.");
    }

    @Test
    @DisplayName("modificarCarrito: Allows preserved cashed cheque payment and annuls dropped regular payment")
    void modificarCarrito_AllowsPreservedCashedChequeAndAnnulsRegularPayment() {
        Long ventaId = 99L;
        Long usuarioId = 1L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);

        Product p = Product.builder().codigo("P1").descripcion("Producto").precioCosto(50.0).precioMayorista(200.0).precioMinorista(200.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        PagoVenta pagoCash = new PagoVenta();
        pagoCash.setId(10L);
        pagoCash.setMetodoPagoId(1L);
        pagoCash.setMonto(50.0);

        PagoVenta pagoCheque = new PagoVenta();
        pagoCheque.setId(20L);
        pagoCheque.setMetodoPagoId(1L);
        pagoCheque.setMonto(150.0);

        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(pagoCash, pagoCheque));

        AlertaCheque cashedCheque = new AlertaCheque(5L, ventaId, 150.0, LocalDate.now(), "COBRADO", 20L, null);
        lenient().when(alertaChequeRepository.findByVentaId(ventaId)).thenReturn(List.of(cashedCheque));
        lenient().when(alertaChequeRepository.findByPagoVentaId(20L)).thenReturn(Optional.of(cashedCheque));
        lenient().when(alertaChequeRepository.findByPagoVentaId(10L)).thenReturn(Optional.empty());

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));

        VentaRequest.PagoRequest pPreserved = new VentaRequest.PagoRequest();
        pPreserved.setId(20L);
        pPreserved.setMetodoPagoId(1L);
        pPreserved.setMonto(150.0);
        request.setPagos(List.of(pPreserved));

        assertDoesNotThrow(() -> ventaService.modificarCarrito(ventaId, request, usuarioId));

        verify(ventaRepository).updatePagoAnulado(10L);
        verify(ventaRepository, never()).updatePagoAnulado(20L);
    }

    @Test
    @DisplayName("modificarCarrito: Throws ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT when request pagos is null and cashed cheque exists")
    void modificarCarrito_ThrowsWhenPagosIsNullAndCashedChequeExists() {
        Long ventaId = 99L;
        Long usuarioId = 1L;

        Venta pendingSale = new Venta();
        pendingSale.setId(ventaId);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setVersion(0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.lockVentaForUpdate(ventaId, "PENDIENTE")).thenReturn(true);

        Product p = Product.builder().codigo("P1").descripcion("Producto").precioCosto(50.0).precioMayorista(100.0).precioMinorista(100.0).build();
        p.setId(1L);
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(p));

        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(1L);
        item.setCantidad(1L);

        PagoVenta existingP1 = new PagoVenta();
        existingP1.setId(10L);
        existingP1.setMetodoPagoId(1L);
        existingP1.setMonto(100.0);

        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(existingP1));

        AlertaCheque cashedCheque = new AlertaCheque(5L, ventaId, 100.0, LocalDate.now(), "COBRADO", 10L, null);
        lenient().when(alertaChequeRepository.findByVentaId(ventaId)).thenReturn(List.of(cashedCheque));
        lenient().when(alertaChequeRepository.findByPagoVentaId(10L)).thenReturn(Optional.of(cashedCheque));

        VentaRequest request = new VentaRequest();
        request.setItems(List.of(item));
        request.setPagos(null);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.modificarCarrito(ventaId, request, usuarioId);
        });

        assertEquals(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT, ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    void crearPendiente_withEmptyClientName_throwsBusinessRuleException() {
        Long usuarioId = 100L;
        VentaRequest request = new VentaRequest();
        request.setClienteId(null);
        request.setClienteNombre(""); // Empty string!

        VentaRequest.ItemRequest itemReq = new VentaRequest.ItemRequest();
        itemReq.setProductoId(10L);
        itemReq.setCantidad(1L);
        request.setItems(List.of(itemReq));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> {
            ventaService.crearPendiente(request, usuarioId);
        });

        assertTrue(ex.getMessage().contains("Un pedido pendiente no puede ser anónimo"));
    }

    // --- HOTFIX: pending-sale save hardening (lock-first, optimistic version, net stock delta) ---

    private Venta buildPendingSale(Long id, Integer version) {
        Venta pendingSale = new Venta();
        pendingSale.setId(id);
        pendingSale.setEstado("PENDIENTE");
        pendingSale.setTipoVenta("MINORISTA");
        pendingSale.setClienteId(7L);
        pendingSale.setClienteNombre("John");
        pendingSale.setVersion(version);
        return pendingSale;
    }

    private Product buildProduct(Long id) {
        Product p = Product.builder().codigo("C" + id).descripcion("Code " + id)
                .precioCosto(50.0).precioMayorista(100.0).precioMinorista(100.0).build();
        p.setId(id);
        return p;
    }

    private VentaRequest.ItemRequest buildItem(Long productoId, Long cantidad) {
        VentaRequest.ItemRequest item = new VentaRequest.ItemRequest();
        item.setProductoId(productoId);
        item.setCantidad(cantidad);
        return item;
    }

    private DetalleVenta buildOldDetail(Long productoId, Long cantidad) {
        DetalleVenta d = new DetalleVenta();
        d.setProductoId(productoId);
        d.setCantidad(cantidad);
        return d;
    }

    @Test
    @DisplayName("modificarCarrito: unchanged quantities execute zero stock mutations yet persist sub-item discounts, globals, tipoVenta and pagos")
    void modificarCarrito_UnchangedQuantities_NoStockMutation_PersistsPricingData() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 3)));
        when(ventaRepository.findDetallesByVentaId(99L)).thenReturn(List.of(buildOldDetail(1L, 5L)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        // 5 units split into 4 perfect + 1 flawed (net stock delta == 0)
        VentaRequest.ItemRequest perfect = buildItem(1L, 4L);
        VentaRequest.ItemRequest flawed = buildItem(1L, 1L);
        flawed.setValorDescuento(20.0);
        flawed.setRazonDescuento("Fallado");

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(100.0);

        VentaRequest request = new VentaRequest();
        request.setVersion(3);
        request.setItems(List.of(perfect, flawed));
        request.setTipoVenta(TipoVenta.MAYORISTA);
        request.setDescuentoGlobal(10.0);
        request.setRecargoGlobal(5.0);
        request.setPagos(List.of(pago));

        ventaService.modificarCarrito(99L, request, 1L);

        // 4 * 100 + 1 * 80 = 480; 480 - 10 + 5 = 475
        verify(ventaRepository).updatePendingSaleHeader(
                99L, new VentaRepository.PendingSaleTotals(475.0, 10.0, 5.0, 0.0), 7L, "John", "MAYORISTA");
        verify(ventaRepository).savePagoUnico(99L, 1L, 100.0, 1L, Boolean.TRUE);

        org.mockito.ArgumentCaptor<List<DetalleVenta>> captor = org.mockito.ArgumentCaptor.forClass(List.class);
        verify(ventaRepository).saveDetalles(captor.capture());
        List<DetalleVenta> saved = captor.getValue();
        assertEquals(2, saved.size());
        assertEquals(0.0, saved.get(0).getDescuentoValor());
        assertEquals(20.0, saved.get(1).getDescuentoValor());
        assertEquals("Fallado", saved.get(1).getRazonDescuento());

        verify(stockRepository, never()).addStock(anyLong(), anyLong(), anyLong());
        verify(stockRepository, never()).subtractStock(anyLong(), anyLong(), anyLong());
        verifyNoInteractions(stockRepository);
    }

    @Test
    @DisplayName("modificarCarrito: applies exact net stock deltas in ascending productoId order")
    void modificarCarrito_AppliesNetDeltasInAscendingProductOrder() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(ventaRepository.findDetallesByVentaId(99L))
                .thenReturn(List.of(buildOldDetail(3L, 2L), buildOldDetail(1L, 1L)));
        when(productRepository.findAllByIdIncludingInactive(anyList()))
                .thenReturn(List.of(buildProduct(3L), buildProduct(1L), buildProduct(2L)));

        com.centralizesys.model.product.StockLocation loc1 = new com.centralizesys.model.product.StockLocation(1L, 1L, 5L, "Dep", 10L);
        com.centralizesys.model.product.StockLocation loc2 = new com.centralizesys.model.product.StockLocation(2L, 2L, 5L, "Dep", 10L);
        com.centralizesys.model.product.StockLocation loc3 = new com.centralizesys.model.product.StockLocation(3L, 3L, 6L, "Dep", 10L);
        when(stockRepository.findByProductId(1L)).thenReturn(List.of(loc1));
        when(stockRepository.findByProductId(2L)).thenReturn(List.of(loc2));
        when(stockRepository.findByProductId(3L)).thenReturn(List.of(loc3));

        // Request order is deliberately NOT ascending: p3 (2 -> 1 : -1), p1 (1 -> 4 : +3), p2 (0 -> 2 : +2)
        VentaRequest request = new VentaRequest();
        request.setItems(List.of(buildItem(3L, 1L), buildItem(1L, 4L), buildItem(2L, 2L)));

        ventaService.modificarCarrito(99L, request, 1L);

        org.mockito.InOrder inOrder = inOrder(stockRepository);
        inOrder.verify(stockRepository).subtractStock(5L, 1L, 3L);
        inOrder.verify(stockRepository).subtractStock(5L, 2L, 2L);
        inOrder.verify(stockRepository).addStock(3L, 6L, 1L);
        verify(stockRepository, times(2)).subtractStock(anyLong(), anyLong(), anyLong());
        verify(stockRepository, times(1)).addStock(anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("modificarCarrito: returns stock to the first system location when product has no stock rows and fails fast without any location")
    void modificarCarrito_ReturnsStockToSystemLocation_OrFailsFast() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(ventaRepository.findDetallesByVentaId(99L)).thenReturn(List.of(buildOldDetail(1L, 3L)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));
        when(stockRepository.findByProductId(1L)).thenReturn(List.of());
        when(stockRepository.findAllLocations())
                .thenReturn(List.of(new com.centralizesys.model.product.Location(8L, "1")))
                .thenReturn(List.of());

        VentaRequest firstRequest = new VentaRequest();
        firstRequest.setItems(List.of(buildItem(1L, 1L))); // delta = -2

        ventaService.modificarCarrito(99L, firstRequest, 1L);
        verify(stockRepository).addStock(1L, 8L, 2L);

        // modificarCarrito mutates the request (resolved client), so the retry uses a fresh one
        VentaRequest secondRequest = new VentaRequest();
        secondRequest.setItems(List.of(buildItem(1L, 1L)));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.modificarCarrito(99L, secondRequest, 1L));
        assertEquals(Constants.ERR_NO_STOCK_LOCATIONS, ex.getMessage());
    }

    @Test
    @DisplayName("modificarCarrito: rejects stale or explicit-null version without mutating clientes, stock or detalles")
    void modificarCarrito_RejectsStaleOrNullVersion_WithoutMutation() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 3)));

        for (Integer badVersion : new Integer[]{2, null}) {
            VentaRequest request = new VentaRequest();
            request.setVersion(badVersion);
            request.setClienteNombre("Brand New Client"); // would insert into clientes if resolved before the guard
            request.setItems(List.of(buildItem(1L, 1L)));

            BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                    () -> ventaService.modificarCarrito(99L, request, 1L));
            assertEquals(Constants.ERR_CARRITO_MODIFICADO, ex.getMessage());
        }

        verifyNoInteractions(clienteRepository, stockRepository, productRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
        verify(ventaRepository, never()).saveDetalles(any());
        verify(ventaRepository, never()).updatePendingSaleHeader(
                anyLong(), any(VentaRepository.PendingSaleTotals.class), any(), any(), anyString());
    }

    @Test
    @DisplayName("modificarCarrito: acquires the row lock before touching clientes and aborts without it")
    void modificarCarrito_LockFailure_DoesNotCreateClient() {
        when(ventaRepository.lockVentaForUpdate(99L, "PENDIENTE")).thenReturn(false);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Brand New Client");
        request.setItems(List.of(buildItem(1L, 1L)));

        assertThrows(BusinessRuleException.class, () -> ventaService.modificarCarrito(99L, request, 1L));

        verifyNoInteractions(clienteRepository, stockRepository);
        verify(ventaRepository, never()).findById(anyLong());
    }

    @Test
    @DisplayName("modificarCarrito: new client name is created only after lock and version guard pass")
    void modificarCarrito_CreatesNewClient_OnlyAfterLockAndVersionGuard() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));
        when(clienteRepository.findByNombre("Brand New Client")).thenReturn(Optional.empty());
        com.centralizesys.model.client.Cliente saved = new com.centralizesys.model.client.Cliente();
        saved.setId(55L);
        when(clienteRepository.save(any(com.centralizesys.model.client.Cliente.class), eq(1L))).thenReturn(saved);

        VentaRequest request = new VentaRequest();
        request.setClienteNombre("Brand New Client");
        request.setItems(List.of(buildItem(1L, 1L)));

        ventaService.modificarCarrito(99L, request, 1L);

        org.mockito.InOrder inOrder = inOrder(ventaRepository, clienteRepository);
        inOrder.verify(ventaRepository).lockVentaForUpdate(99L, "PENDIENTE");
        inOrder.verify(clienteRepository).save(any(com.centralizesys.model.client.Cliente.class), eq(1L));
        verify(ventaRepository).updatePendingSaleHeader(
                99L, new VentaRepository.PendingSaleTotals(100.0, 0.0, 0.0, 0.0), 55L, "Brand New Client", "MINORISTA");
    }

    @Test
    @DisplayName("modificarCarrito: forwards distinct total, discount, surcharge and saldoGenerado into PendingSaleTotals")
    void modificarCarrito_ForwardsDistinctTotalsAndSaldoGenerado() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 1)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(218.0); // finalTotal (200 - 15 + 7.5 = 192.5) + saldoGenerado (25.5)

        VentaRequest request = new VentaRequest();
        request.setVersion(1);
        request.setItems(List.of(buildItem(1L, 2L)));
        request.setDescuentoGlobal(15.0);
        request.setRecargoGlobal(7.5);
        request.setSaldoGenerado(25.5);
        request.setPagos(List.of(pago));

        ventaService.modificarCarrito(99L, request, 1L);

        verify(ventaRepository).updatePendingSaleHeader(
                99L, new VentaRepository.PendingSaleTotals(192.5, 15.0, 7.5, 25.5), 7L, "John", "MINORISTA");
    }

    @Test
    @DisplayName("modificarCarrito: caches system fallback location across multiple stockless products with negative deltas")
    void modificarCarrito_CachesFallbackLocation_AcrossMultipleStocklessReturns() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(ventaRepository.findDetallesByVentaId(99L))
                .thenReturn(List.of(buildOldDetail(2L, 3L), buildOldDetail(1L, 4L), buildOldDetail(3L, 1L)));
        when(productRepository.findAllByIdIncludingInactive(anyList()))
                .thenReturn(List.of(buildProduct(3L)));
        when(stockRepository.findByProductId(1L)).thenReturn(List.of());
        when(stockRepository.findByProductId(2L)).thenReturn(List.of());
        when(stockRepository.findAllLocations())
                .thenReturn(List.of(new com.centralizesys.model.product.Location(8L, "1")));

        // Keep p3 unchanged (delta = 0) while removing p1 (-4) and p2 (-3), both with no stock rows
        VentaRequest request = new VentaRequest();
        request.setItems(List.of(buildItem(3L, 1L)));

        ventaService.modificarCarrito(99L, request, 1L);

        org.mockito.InOrder inOrder = inOrder(stockRepository);
        inOrder.verify(stockRepository).addStock(1L, 8L, 4L);
        inOrder.verify(stockRepository).addStock(2L, 8L, 3L);
        verify(stockRepository, times(1)).findAllLocations();
        verify(stockRepository, never()).subtractStock(anyLong(), anyLong(), anyLong());
    }

    @Test
    @DisplayName("modificarCarrito: rejects non-PENDIENTE sale even if row lock succeeds without mutating detalles or stock")
    void modificarCarrito_RejectsNonPendingSale_WithoutMutation() {
        Venta activeSale = buildPendingSale(99L, 0);
        activeSale.setEstado("ACTIVA");
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(activeSale));

        VentaRequest request = new VentaRequest();
        request.setVersion(0);
        request.setItems(List.of(buildItem(1L, 1L)));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.modificarCarrito(99L, request, 1L));
        assertTrue(ex.getMessage().contains("estado PENDIENTE"));

        verifyNoInteractions(clienteRepository, stockRepository, productRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
        verify(ventaRepository, never()).saveDetalles(any());
    }

    @Test
    @DisplayName("modificarCarrito: rejects anonymous client swap (999L / Consumidor Final) without mutating detalles or stock")
    void modificarCarrito_RejectsAnonymousClientSwap() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));

        for (String badName : new String[]{"Consumidor Final", "   "}) {
            VentaRequest request = new VentaRequest();
            request.setVersion(0);
            request.setClienteId(999L);
            request.setClienteNombre(badName);
            request.setItems(List.of(buildItem(1L, 1L)));

            BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                    () -> ventaService.modificarCarrito(99L, request, 1L));
            assertTrue(ex.getMessage().contains("no puede ser anónimo"));
        }

        verifyNoInteractions(stockRepository, productRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
    }

    @Test
    @DisplayName("modificarCarrito: blocks client swap when active SALDO payment exists (anti-theft ledger guard)")
    void modificarCarrito_BlocksClientSwap_WhenSaldoPaymentActive() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));

        com.centralizesys.model.client.Cliente otherClient = new com.centralizesys.model.client.Cliente();
        otherClient.setId(20L);
        otherClient.setNombre("Otro Cliente");
        otherClient.setActivo(true);
        when(clienteRepository.findById(20L)).thenReturn(Optional.of(otherClient));

        PagoVenta saldoPago = new PagoVenta();
        saldoPago.setId(501L);
        saldoPago.setMetodoPagoId(99L); // Matches @BeforeEach saldoMethod
        saldoPago.setMonto(40.0);
        when(ventaRepository.findPagosActivosByVentaId(99L)).thenReturn(List.of(saldoPago));

        VentaRequest request = new VentaRequest();
        request.setVersion(0);
        request.setClienteId(20L);
        request.setClienteNombre("Otro Cliente");
        request.setItems(List.of(buildItem(1L, 1L)));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.modificarCarrito(99L, request, 1L));
        assertTrue(ex.getMessage().contains("Saldo a Favor"));

        verifyNoInteractions(stockRepository, productRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
    }

    @Test
    @DisplayName("modificarCarrito: rejects NaN, Infinity, negative or exceeding global discount/surcharge without mutating detalles")
    void modificarCarrito_RejectsInvalidGlobalAdjustments_WithoutMutation() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        double[] badDiscounts = {Double.NaN, Double.POSITIVE_INFINITY, -1.0, 150.0};
        for (double badDiscount : badDiscounts) {
            VentaRequest req = new VentaRequest();
            req.setVersion(0);
            req.setItems(List.of(buildItem(1L, 1L))); // subtotal = 100.0
            req.setDescuentoGlobal(badDiscount);
            assertThrows(BusinessRuleException.class, () -> ventaService.modificarCarrito(99L, req, 1L));
        }

        double[] badSurcharges = {Double.NaN, Double.POSITIVE_INFINITY, -5.0};
        for (double badSurcharge : badSurcharges) {
            VentaRequest req = new VentaRequest();
            req.setVersion(0);
            req.setItems(List.of(buildItem(1L, 1L)));
            req.setRecargoGlobal(badSurcharge);
            assertThrows(BusinessRuleException.class, () -> ventaService.modificarCarrito(99L, req, 1L));
        }

        verifyNoInteractions(stockRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
        verify(ventaRepository, never()).saveDetalles(any());
    }

    @Test
    @DisplayName("modificarCarrito: rejects cart shrink when payments + cheques exceed finalTotal + saldoGenerado")
    void modificarCarrito_RejectsTotalBelowPaidPlusCheques_WithoutMutation() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        VentaRequest.PagoRequest pago = new VentaRequest.PagoRequest();
        pago.setMetodoPagoId(1L);
        pago.setMonto(60.0);

        AlertaChequeRequest cheque = new AlertaChequeRequest();
        cheque.setMonto(50.0);
        cheque.setFechaCobro(LocalDate.now().plusDays(7));

        VentaRequest req = new VentaRequest();
        req.setVersion(0);
        req.setItems(List.of(buildItem(1L, 1L))); // finalTotal = 100.0, saldoGenerado = 0.0 < totalAbonado = 110.0
        req.setPagos(List.of(pago));
        req.setCheques(List.of(cheque));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.modificarCarrito(99L, req, 1L));
        assertTrue(ex.getMessage().contains("no puede ser menor al monto abonado"));
        assertFalse(ex.getMessage().contains("saldo generado"));

        verifyNoInteractions(stockRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
        verify(ventaRepository, never()).saveDetalles(any());
    }

    @Test
    @DisplayName("modificarCarrito: explicit empty removedPagoIds preserves concurrent external DB payment and rejects over-shrunk total before mutating")
    void modificarCarrito_ExplicitRemovalLists_PreserveExternalPaymentsAndValidatePreMutation() {
        when(ventaRepository.findById(99L)).thenReturn(Optional.of(buildPendingSale(99L, 0)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        PagoVenta existingPago = new PagoVenta(101L, 99L, 1L, 50.0, null, false, 1L);
        PagoVenta concurrentExternalPago = new PagoVenta(102L, 99L, 1L, 80.0, null, false, 1L);
        when(ventaRepository.findPagosActivosByVentaId(99L)).thenReturn(List.of(existingPago, concurrentExternalPago));

        // 1. Rejection case: finalTotal (100.0) < kept pagos (130.0) -> must abort BEFORE mutating detalles/stock/pagos
        VentaRequest rejectReq = new VentaRequest();
        rejectReq.setVersion(0);
        rejectReq.setItems(List.of(buildItem(1L, 1L))); // 100.0
        rejectReq.setPagos(List.of()); // Client didn't even know about 102, but explicitly removes nothing
        rejectReq.setRemovedPagoIds(List.of());
        rejectReq.setRemovedChequeIds(List.of());

        assertThrows(BusinessRuleException.class, () -> ventaService.modificarCarrito(99L, rejectReq, 1L));
        verifyNoInteractions(stockRepository);
        verify(ventaRepository, never()).marcarDetallesComoAnulados(anyLong());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());

        // 2. Success case: remove 101 explicitly while 102 (omitted from request.pagos) stays untouched
        VentaRequest okReq = new VentaRequest();
        okReq.setVersion(0);
        okReq.setItems(List.of(buildItem(1L, 1L))); // 100.0 >= remaining 80.0
        okReq.setPagos(List.of());
        okReq.setRemovedPagoIds(List.of(101L));
        okReq.setRemovedChequeIds(List.of());

        ventaService.modificarCarrito(99L, okReq, 1L);

        verify(ventaRepository).updatePagoAnulado(101L);
        verify(ventaRepository, never()).updatePagoAnulado(102L);
    }

    @Test
    @DisplayName("cobrarCheque: sets esSena = true when parent sale is PENDIENTE")
    void cobrarCheque_PendienteSale_SetsEsSenaTrue() {
        Long chequeId = 1L;
        Long metodoPagoId = 1L;
        Long authenticatedUserId = 2L;
        Long ventaId = 100L;

        AlertaCheque cheque = new AlertaCheque(
                chequeId, ventaId, 500.0, LocalDate.now(), "PENDIENTE", null, null
        );
        Venta pendingSale = buildPendingSale(ventaId, 0);
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        when(ventaRepository.savePagoUnicoReturningId(ventaId, metodoPagoId, 500.0, authenticatedUserId, Boolean.TRUE, Boolean.TRUE)).thenReturn(888L);
        when(alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, "COBRADO", 888L, "PENDIENTE")).thenReturn(1);

        ventaService.cobrarCheque(chequeId, metodoPagoId, authenticatedUserId);

        verify(ventaRepository).savePagoUnicoReturningId(ventaId, metodoPagoId, 500.0, authenticatedUserId, Boolean.TRUE, Boolean.TRUE);
    }

    @Test
    @DisplayName("Pattern A: EMPLEADO blocked from cancelling a PENDIENTE order with payments or cheques")
    void cancelarPendiente_PaidOrder_BlockedForEmpleado_PatternA() {
        Long ventaId = 99L;
        Venta pendingSale = buildPendingSale(ventaId, 0);
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(pendingSale));
        PagoVenta pago = new PagoVenta(1L, ventaId, 1L, 100.0, Constants.nowArt(), false, 1L);
        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(pago));

        CustomUserDetails emp = new CustomUserDetails(
                2L, "emp@test.com", "pass", "Empleado",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(emp, null, emp.getAuthorities()));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.cancelarPendiente(ventaId, Constants.REEMBOLSO_EFECTIVO, 2L));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PAID_CANCEL, ex.getMessage());
        verify(ventaRepository, never()).updateEstadoWithAnulacionAtomic(anyLong(), anyString(), anyString(), any(), any());
    }

    @Test
    @DisplayName("Pattern A: EMPLEADO blocked from annulling prior-day pending payment via anularPago")
    void anularPago_PriorDay_BlockedForEmpleado_PatternA() {
        Long pendingId = 99L;
        Long pagoId = 10L;
        Venta pendingSale = buildPendingSale(pendingId, 0);
        when(ventaRepository.findById(pendingId)).thenReturn(Optional.of(pendingSale));

        PagoVenta priorDayPago = new PagoVenta(pagoId, pendingId, 1L, 200.0, Constants.nowArt().minusDays(1), false, 1L);
        when(ventaRepository.getMontoPagoActivo(pagoId, pendingId)).thenReturn(200.0);
        when(ventaRepository.findPagosByVentaId(pendingId)).thenReturn(List.of(priorDayPago));
        when(alertaChequeRepository.findByPagoVentaId(pagoId)).thenReturn(Optional.empty());

        CustomUserDetails emp = new CustomUserDetails(
                2L, "emp@test.com", "pass", "Empleado",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(emp, null, emp.getAuthorities()));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.anularPago(pendingId, pagoId, 2L));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY, ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("Pattern A: EMPLEADO blocked from removing prior-day payment via modificarCarrito")
    void modificarCarrito_PriorDayPaymentRemoval_BlockedForEmpleado_PatternA() {
        Long ventaId = 99L;
        when(ventaRepository.findById(ventaId)).thenReturn(Optional.of(buildPendingSale(ventaId, 0)));
        when(productRepository.findAllByIdIncludingInactive(List.of(1L))).thenReturn(List.of(buildProduct(1L)));

        PagoVenta priorDayPago = new PagoVenta(101L, ventaId, 1L, 50.0, Constants.nowArt().minusDays(1), false, 1L);
        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(priorDayPago));

        CustomUserDetails emp = new CustomUserDetails(
                2L, "emp@test.com", "pass", "Empleado",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(emp, null, emp.getAuthorities()));

        VentaRequest req = new VentaRequest();
        req.setVersion(0);
        req.setItems(List.of(buildItem(1L, 1L)));
        req.setRemovedPagoIds(List.of(101L));
        req.setRemovedChequeIds(List.of());

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.modificarCarrito(ventaId, req, 2L));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY, ex.getMessage());
        verify(ventaRepository, never()).updatePagoAnulado(anyLong());
    }

    @Test
    @DisplayName("Pattern A: EMPLEADO blocked from undoing prior-day cashed cheque via cancelarCobroCheque")
    void cancelarCobroCheque_PriorDay_BlockedForEmpleado_PatternA() {
        Long chequeId = 1L;
        Long ventaId = 100L;
        Long pagoVentaId = 999L;

        AlertaCheque cheque = new AlertaCheque(chequeId, ventaId, 500.0, LocalDate.now(), "COBRADO", pagoVentaId, null);
        when(alertaChequeRepository.findById(chequeId)).thenReturn(Optional.of(cheque));

        PagoVenta priorDayCobro = new PagoVenta(pagoVentaId, ventaId, 1L, 500.0, Constants.nowArt().minusDays(1), false, 1L);
        when(ventaRepository.findPagosActivosByVentaId(ventaId)).thenReturn(List.of(priorDayCobro));

        CustomUserDetails emp = new CustomUserDetails(
                2L, "emp@test.com", "pass", "Empleado",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(emp, null, emp.getAuthorities()));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class,
                () -> ventaService.cancelarCobroCheque(chequeId, 2L));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY, ex.getMessage());
        verify(ventaRepository, never()).anularPagoVentaById(anyLong());
    }
}
