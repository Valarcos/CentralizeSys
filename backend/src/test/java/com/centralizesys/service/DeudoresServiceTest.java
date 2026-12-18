package com.centralizesys.service;

import com.centralizesys.exception.BusinessRuleException;
import com.centralizesys.exception.ResourceNotFoundException;
import com.centralizesys.model.debt.DeudaReceiptDto;
import com.centralizesys.model.debt.DeudaResponse;
import com.centralizesys.model.debt.PagoDeuda;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.model.cheque.AlertaCheque;
import com.centralizesys.security.CustomUserDetails;
import com.centralizesys.util.Constants;
import com.centralizesys.repository.DeudoresRepository;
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

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DeudoresServiceTest {

    @Mock
    private DeudoresRepository repository;

    @Mock
    private AuditoriaService auditoriaService;

    @Mock
    private com.centralizesys.repository.ClienteRepository clienteRepository;

    @Mock
    private com.centralizesys.repository.MetodoPagoRepository metodoPagoRepository;

    @Mock
    private com.centralizesys.repository.AlertaChequeRepository alertaChequeRepository;

    @Mock
    private VentaService ventaService;

    @InjectMocks
    private DeudoresService deudoresService;

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("cancelarPago - should successfully annul payment and restore balance to PAGADO")
    void cancelarPago_Success_ToPagado() {
        // Given
        Long pagoId = 1L;
        Long deudaId = 100L;
        PagoDeuda pago = PagoDeuda.builder()
                .id(pagoId)
                .deudaId(deudaId)
                .metodoPagoId(1L)
                .monto(100.0)
                .usuarioId(1L)
                .anulado(false)
                .metodoPagoNombre("Efectivo")
                .usuarioNombre("Sistema")
                .build();

        // Deuda has current balance of 0, original was 100
        DeudaResponse deuda = new DeudaResponse(deudaId, 10L, "Juan", 1L, 0.0, null, "PAGADO", 100.0, null);

        when(repository.findPagoById(pagoId)).thenReturn(Optional.of(pago));
        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));
        when(repository.updatePagoAnulado(pagoId)).thenReturn(1);
        when(repository.addDeudaAtomic(deudaId, 100.0, 100.0)).thenReturn(1);

        // Mock security context for Auditoria (if not using static mock, just ensure auditoria runs)

        // When
        assertDoesNotThrow(() -> deudoresService.anularPago(pagoId));

        // Then
        // Balance becomes 0 + 100 = 100. Since 100 == 100 (original), status becomes PENDIENTE.
        verify(repository).updatePagoAnulado(pagoId);
        verify(repository).addDeudaAtomic(deudaId, 100.0, 100.0);
        verify(auditoriaService).registrarAccion(any(), eq("PAGO_DEUDA"), anyString());
    }

    @Test
    @DisplayName("cancelarPago - should throw when payment already annulled")
    void cancelarPago_Throws_WhenAlreadyAnnulled() {
        // Given
        Long pagoId = 1L;
        PagoDeuda pago = PagoDeuda.builder()
                .id(pagoId)
                .deudaId(100L)
                .metodoPagoId(1L)
                .monto(100.0)
                .usuarioId(1L)
                .anulado(true)
                .metodoPagoNombre("Efectivo")
                .usuarioNombre("Sistema")
                .build();

        when(repository.findPagoById(pagoId)).thenReturn(Optional.of(pago));

        // When/Then
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> deudoresService.anularPago(pagoId));
        assertEquals("El pago ya ha sido anulado.", ex.getMessage());
        verifyNoMoreInteractions(repository);
    }

    @Test
    @DisplayName("anularPago - throws ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT when payment is linked to cheque")
    void anularPago_Throws_WhenPaymentIsLinkedToCheque() {
        // Given
        Long pagoId = 1L;
        Long deudaId = 100L;
        PagoDeuda pago = PagoDeuda.builder()
                .id(pagoId)
                .deudaId(deudaId)
                .metodoPagoId(1L)
                .monto(100.0)
                .usuarioId(1L)
                .anulado(false)
                .metodoPagoNombre("Efectivo")
                .usuarioNombre("Sistema")
                .build();
        DeudaResponse deuda = new DeudaResponse(deudaId, 10L, "Juan", 1L, 0.0, null, "PAGADO", 100.0, null);

        when(repository.findPagoById(pagoId)).thenReturn(Optional.of(pago));
        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));

        AlertaCheque cheque = new AlertaCheque();
        cheque.setId(55L);
        cheque.setPagoDeudaId(pagoId);
        when(alertaChequeRepository.findByPagoDeudaId(pagoId)).thenReturn(Optional.of(cheque));

        // When/Then
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> deudoresService.anularPago(pagoId));
        assertEquals(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT, ex.getMessage());
        verify(repository, never()).updatePagoAnulado(anyLong());
        verify(repository, never()).addDeudaAtomic(anyLong(), anyDouble(), anyDouble());
    }

    // --- PHASE 2.2 EXPLOITS ---

    @Test
    @DisplayName("UT-31: anularPago restores Saldo a Favor when payment method was SALDO (Vector 10)")
    void anularPago_RestoresSaldoAFavor() {
        // Given
        Long pagoId = 1L;
        Long deudaId = 100L;
        // MetodoPagoId is 4L (mocked as SALDO)
        PagoDeuda pago = PagoDeuda.builder()
                .id(pagoId)
                .deudaId(deudaId)
                .metodoPagoId(4L)
                .monto(50.0)
                .usuarioId(1L)
                .anulado(false)
                .metodoPagoNombre("SALDO")
                .usuarioNombre("Sistema")
                .build();

        DeudaResponse deuda = new DeudaResponse(deudaId, 10L, "Juan", 5L, 50.0, null, "PARCIAL", 100.0, null);

        when(repository.findPagoById(pagoId)).thenReturn(Optional.of(pago));
        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));
        when(repository.updatePagoAnulado(pagoId)).thenReturn(1);
        when(repository.addDeudaAtomic(deudaId, 50.0, 100.0)).thenReturn(1);

        com.centralizesys.model.sales.MetodoPago saldoMethod = new com.centralizesys.model.sales.MetodoPago();
        saldoMethod.setId(4L);
        saldoMethod.setAcronimo("SALDO");
        when(metodoPagoRepository.findById(4L)).thenReturn(Optional.of(saldoMethod));

        // When
        assertDoesNotThrow(() -> deudoresService.anularPago(pagoId));

        // Then
        verify(clienteRepository).addSaldo(5L, 50.0); // Client ID is 5, amount 50
    }

    @Test
    @DisplayName("UT-32: registrarPago blocks overpayment of debt (Vector 6 Underflow)")
    void registrarPago_Throws_WhenOverpayingDebt() {
        // Given
        Long deudaId = 100L;
        DeudaResponse deuda = new DeudaResponse(deudaId, 10L, "Juan", 5L, 10.0, null, "PARCIAL", 100.0, null); // Debt is 10.0

        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));

        com.centralizesys.model.debt.PagoDeudaRequest overPayment = new com.centralizesys.model.debt.PagoDeudaRequest();
        overPayment.setMontoPago(10000.0); // Paying 10000 for a 10 debt!
        overPayment.setMetodoPagoId(1L);

        // When/Then
        List<PagoDeudaRequest> payments = List.of(overPayment);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> deudoresService.registrarPago(deudaId, payments, 1L));
        assertTrue(ex.getMessage().toLowerCase().contains("supera") || ex.getMessage().toLowerCase().contains("mayor"),
                "Error message must indicate overpayment");
    }

    @Test
    @DisplayName("UT-33: registrarPago throws BusinessRuleException when payment amount is negative")
    void registrarPago_Throws_WhenNegativeAmount() {
        Long deudaId = 100L;

        com.centralizesys.model.debt.PagoDeudaRequest negativePayment = new com.centralizesys.model.debt.PagoDeudaRequest();
        negativePayment.setMontoPago(-50.0);
        negativePayment.setMetodoPagoId(1L);

        List<PagoDeudaRequest> payments = List.of(negativePayment);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> deudoresService.registrarPago(deudaId, payments, 1L));
        assertTrue(ex.getMessage().toLowerCase().contains("negativo") || ex.getMessage().toLowerCase().contains("mayor a cero"));
    }

    @Test
    @DisplayName("UT-34: registrarPago blocks deactivated payment methods (Vector 14)")
    void registrarPago_BlocksDeactivatedMethod() {
        // Given
        Long deudaId = 100L;
        DeudaResponse deuda = new DeudaResponse(deudaId, 10L, "Juan", 5L, 100.0, null, "PARCIAL", 100.0, null);

        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));

        com.centralizesys.model.debt.PagoDeudaRequest pagoReq = new com.centralizesys.model.debt.PagoDeudaRequest();
        pagoReq.setMontoPago(50.0);
        pagoReq.setMetodoPagoId(9L);

        com.centralizesys.model.sales.MetodoPago inactiveMethod = new com.centralizesys.model.sales.MetodoPago();
        inactiveMethod.setId(9L);
        inactiveMethod.setDescripcion("Tarjeta Vieja");
        inactiveMethod.setActivo(false);

        com.centralizesys.model.sales.MetodoPago saldoMethod = new com.centralizesys.model.sales.MetodoPago();
        saldoMethod.setId(4L);
        saldoMethod.setAcronimo("SALDO");
        when(metodoPagoRepository.findByAcronimo("SALDO")).thenReturn(Optional.of(saldoMethod));

        when(metodoPagoRepository.findById(9L)).thenReturn(Optional.of(inactiveMethod));
        when(repository.deductDeudaAtomic(eq(deudaId), eq(50.0), anyDouble())).thenReturn(1);

        // When/Then
        List<PagoDeudaRequest> payments = List.of(pagoReq);
        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () ->
                deudoresService.registrarPago(deudaId, payments, 1L)
        );
        assertTrue(ex.getMessage().contains("desactivado"));
    }

    @Test
    @DisplayName("Pattern A: anularPago blocks ROLE_EMPLEADO from annulling a prior-day debt payment")
    void anularPago_PatternA_BlocksEmpleadoOnPriorDay() {
        Long pagoId = 1L;
        PagoDeuda priorDayPago = PagoDeuda.builder()
                .id(pagoId)
                .deudaId(100L)
                .metodoPagoId(1L)
                .monto(100.0)
                .fechaPago(Constants.nowArt().minusDays(1))
                .usuarioId(1L)
                .anulado(false)
                .metodoPagoNombre("Efectivo")
                .usuarioNombre("Emp")
                .build();
        when(repository.findPagoById(pagoId)).thenReturn(Optional.of(priorDayPago));

        CustomUserDetails emp = new CustomUserDetails(
                2L, "emp@test.com", "pass", "Empleado",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(emp, null, emp.getAuthorities()));

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> deudoresService.anularPago(pagoId));
        assertEquals(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY, ex.getMessage());
        verify(repository, never()).updatePagoAnulado(anyLong());
        verify(repository, never()).addDeudaAtomic(anyLong(), anyDouble(), anyDouble());
    }

    @Test
    @DisplayName("getDeudaReceipt degrades gracefully when parent sale is missing")
    void getDeudaReceipt_WhenParentSaleNotFound_DegradesGracefully() {
        Long deudaId = 100L;
        Long missingVentaId = 888_888L;
        DeudaResponse deuda = new DeudaResponse(deudaId, missingVentaId, "Juan", 5L, 50.0, null, "PARCIAL", 500.0, null);
        PagoDeuda activePago = PagoDeuda.builder()
                .id(1L)
                .deudaId(deudaId)
                .metodoPagoId(1L)
                .monto(300.0)
                .usuarioId(1L)
                .anulado(false)
                .metodoPagoNombre("Efectivo")
                .usuarioNombre("Sistema")
                .build();
        AlertaCheque pendingDebtCheque = new AlertaCheque();
        pendingDebtCheque.setId(55L);
        pendingDebtCheque.setVentaId(missingVentaId);
        pendingDebtCheque.setMonto(150.0);
        pendingDebtCheque.setEstado(Constants.ESTADO_PENDIENTE);
        pendingDebtCheque.setTipoOrigen(Constants.TIPO_ORIGEN_DEUDA_FIADO);

        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));
        when(ventaService.getVentaReceipt(missingVentaId)).thenThrow(new ResourceNotFoundException("Venta", missingVentaId));
        when(repository.getPagosByDeudaId(deudaId)).thenReturn(List.of(activePago));
        when(alertaChequeRepository.findByVentaId(missingVentaId)).thenReturn(List.of(pendingDebtCheque));

        DeudaReceiptDto receipt = deudoresService.getDeudaReceipt(deudaId);

        assertNull(receipt.getVenta());
        assertTrue(receipt.getItems().isEmpty());
        assertEquals(List.of(pendingDebtCheque), receipt.getCheques());
        assertEquals(450.0, receipt.getTotalPagado(), 0.001);
        assertEquals(50.0, receipt.getSaldoRestante(), 0.001);
    }

    @Test
    @DisplayName("getDeudaReceipt skips sale and cheque lookup when ventaId is null")
    void getDeudaReceipt_WhenVentaIdIsNull_SkipsSaleLookup() {
        Long deudaId = 101L;
        DeudaResponse deuda = new DeudaResponse(deudaId, null, "Juan", 5L, 100.0, null, "PENDIENTE", 100.0, null);

        when(repository.findById(deudaId)).thenReturn(Optional.of(deuda));
        when(repository.getPagosByDeudaId(deudaId)).thenReturn(Collections.emptyList());

        DeudaReceiptDto receipt = deudoresService.getDeudaReceipt(deudaId);

        assertNull(receipt.getVenta());
        assertTrue(receipt.getItems().isEmpty());
        assertTrue(receipt.getCheques().isEmpty());
        assertEquals(0.0, receipt.getTotalPagado(), 0.001);
        verifyNoInteractions(ventaService, alertaChequeRepository);
    }
}
