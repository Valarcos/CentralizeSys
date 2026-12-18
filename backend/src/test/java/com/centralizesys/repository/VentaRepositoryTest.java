package com.centralizesys.repository;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.sales.DetalleVenta;
import com.centralizesys.model.sales.PagoVenta;
import com.centralizesys.model.sales.Venta;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class VentaRepositoryTest extends BaseIntegrationTest {

    @Autowired
    private VentaRepository ventaRepository;

    @Test
    @DisplayName("saveVenta - inserts header and returns generated ID")
    void saveVenta_insertsAndReturnsId() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Test Client");
        venta.setTotalVenta(500.00);
        venta.setUsuarioId(userId);

        // Act
        Long id = ventaRepository.saveVenta(venta);

        // Assert
        assertThat(id).isNotNull().isPositive();
    }

    @Test
    @DisplayName("saveVenta - handles null clienteNombre for anonymous sales")
    void saveVenta_handlesNullClient() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre(null);
        venta.setTotalVenta(100.00);
        venta.setUsuarioId(userId);

        // Act
        Long id = ventaRepository.saveVenta(venta);

        // Assert
        assertThat(id).isNotNull().isPositive();
    }

    @Test
    @DisplayName("saveDetalles - batch inserts with snapshot data")
    void saveDetalles_batchInsertsWithSnapshots() {
        // Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("VENTA-001", 150.0, 10L);

        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Snapshot Test");
        venta.setTotalVenta(300.00);
        venta.setUsuarioId(userId);
        Long ventaId = ventaRepository.saveVenta(venta);

        DetalleVenta det = new DetalleVenta();
        det.setVentaId(ventaId);
        det.setProductoId(productId);
        det.setCodigoSnapshot("VENTA-001");
        det.setDescripcionSnapshot("Test Product Description");
        det.setCostoSnapshot(100.0);
        det.setCantidad(2L);
        det.setPrecioLista(150.0);
        det.setDescuentoValor(0.0);
        det.setRazonDescuento("Test Reason 1");
        det.setPrecioUnitario(150.0);
        det.setSubtotal(300.0);

        // Act
        ventaRepository.saveDetalles(List.of(det));

        // Assert
        List<DetalleVenta> detalles = ventaRepository.findDetallesByVentaId(ventaId);
        assertThat(detalles).hasSize(1);
        assertThat(detalles.getFirst().getCodigoSnapshot()).isEqualTo("VENTA-001");
        assertThat(detalles.getFirst().getDescripcionSnapshot()).isEqualTo("Test Product Description");
        assertThat(detalles.getFirst().getCostoSnapshot()).isEqualTo(100.0);
        assertThat(detalles.getFirst().getRazonDescuento()).isEqualTo("Test Reason 1");
    }

    @Test
    @DisplayName("savePagos - batch inserts payment records")
    void savePagos_batchInsertsPayments() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Payment Test");
        venta.setTotalVenta(1000.00);
        venta.setUsuarioId(userId);
        Long ventaId = ventaRepository.saveVenta(venta);

        // Assuming methodId 1 = Efectivo (from schema.sql seeding)
        PagoVenta pago1 = new PagoVenta();
        pago1.setVentaId(ventaId);
        pago1.setMetodoPagoId(1L);
        pago1.setMonto(600.00);

        PagoVenta pago2 = new PagoVenta();
        pago2.setVentaId(ventaId);
        pago2.setMetodoPagoId(1L);
        pago2.setMonto(400.00);

        // Act
        ventaRepository.savePagos(List.of(pago1, pago2));

        // Assert
        List<PagoVenta> pagos = ventaRepository.findPagosByVentaId(ventaId);
        assertThat(pagos).hasSize(2);
        double totalPaid = pagos.stream().mapToDouble(PagoVenta::getMonto).sum();
        assertThat(totalPaid).isEqualTo(1000.00);
    }

    @Test
    @DisplayName("savePagos - handles empty list gracefully")
    void savePagos_handlesEmptyList() {
        // Assert - should not throw for empty list
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> ventaRepository.savePagos(List.of()));
    }

    @Test
    @DisplayName("findById - returns Optional with venta")
    void findById_returnsVenta() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Find Test");
        venta.setTotalVenta(250.00);
        venta.setUsuarioId(userId);
        Long id = ventaRepository.saveVenta(venta);

        // Act
        Optional<Venta> found = ventaRepository.findById(id);

        // Assert
        assertThat(found).isPresent();
        assertThat(found.get().getClienteNombre()).isEqualTo("Find Test");
        assertThat(found.get().getTotalVenta()).isEqualTo(250.00);
        // Ensure 0 is mapped correctly when there are no items
        assertThat(found.get().getCantidadProductos()).isZero();
    }

    @Test
    @DisplayName("findById - maps cantidad_productos correctly when items exist")
    void findById_mapsCantidadProductos() {
        // Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("MAP-002", 50.0, 5L);

        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Quantity Test");
        venta.setTotalVenta(90.00);
        venta.setUsuarioId(userId);
        Long ventaId = ventaRepository.saveVenta(venta);

        DetalleVenta det = new DetalleVenta();
        det.setVentaId(ventaId);
        det.setProductoId(productId);
        det.setCodigoSnapshot("MAP-002");
        det.setDescripcionSnapshot("Mapping Test");
        det.setCostoSnapshot(30.0);
        det.setCantidad(2L); // 2 items
        det.setPrecioLista(50.0);
        det.setDescuentoValor(5.0);
        det.setPrecioUnitario(45.0);
        det.setSubtotal(90.0);
        ventaRepository.saveDetalles(List.of(det));

        // Act
        Optional<Venta> found = ventaRepository.findById(ventaId);

        // Assert
        assertThat(found).isPresent();
        assertThat(found.get().getCantidadProductos()).isEqualTo(2L);
    }

    @Test
    @DisplayName("findById - returns empty Optional for non-existent ID")
    void findById_returnsEmptyForMissing() {
        // Act
        Optional<Venta> found = ventaRepository.findById(99999L);

        // Assert
        assertThat(found).isEmpty();
    }

    @Test
    @DisplayName("findAll - returns ventas ordered by fecha DESC, id DESC")
    void findAll_returnsOrderedDescending() {
        // Arrange
        Long userId = createTestUser();

        Venta v1 = new Venta();
        v1.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        v1.setClienteNombre("First");
        v1.setTotalVenta(100.00);
        v1.setUsuarioId(userId);
        ventaRepository.saveVenta(v1);

        Venta v2 = new Venta();
        v2.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        v2.setClienteNombre("Second");
        v2.setTotalVenta(200.00);
        v2.setUsuarioId(userId);
        ventaRepository.saveVenta(v2);

        Venta v3 = new Venta();
        v3.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        v3.setClienteNombre("Pending Client");
        v3.setTotalVenta(300.00);
        v3.setEstado("PENDIENTE");
        v3.setUsuarioId(userId);
        ventaRepository.saveVenta(v3);

        // Act
        List<Venta> all = ventaRepository.findAll();

        // Assert - Second inserted should come first (higher ID, same date). Pending sale must be excluded!
        assertThat(all).hasSize(2);
        assertThat(all.getFirst().getClienteNombre()).isEqualTo("Second");
    }

    @Test
    @DisplayName("findDetallesByVentaId - maps all fields correctly")
    void findDetallesByVentaId_mapsAllFields() {
        // Arrange
        Long userId = createTestUser();
        Long productId = createTestProduct("MAP-001", 50.0, 5L);

        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Map Test");
        venta.setTotalVenta(45.00);
        venta.setUsuarioId(userId);
        Long ventaId = ventaRepository.saveVenta(venta);

        DetalleVenta det = new DetalleVenta();
        det.setVentaId(ventaId);
        det.setProductoId(productId);
        det.setCodigoSnapshot("MAP-001");
        det.setDescripcionSnapshot("Mapping Test");
        det.setCostoSnapshot(30.0);
        det.setCantidad(1L);
        det.setPrecioLista(50.0);
        det.setDescuentoValor(5.0);
        det.setRazonDescuento("Map Test Reason");
        det.setPrecioUnitario(45.0);
        det.setSubtotal(45.0);
        ventaRepository.saveDetalles(List.of(det));

        // Act
        List<DetalleVenta> detalles = ventaRepository.findDetallesByVentaId(ventaId);

        // Assert - All fields mapped
        assertThat(detalles).hasSize(1);
        DetalleVenta found = detalles.getFirst();
        assertThat(found.getVentaId()).isEqualTo(ventaId);
        assertThat(found.getProductoId()).isEqualTo(productId);
        assertThat(found.getCantidad()).isEqualTo(1L);
        assertThat(found.getCostoSnapshot()).isEqualTo(30.0);
        assertThat(found.getPrecioLista()).isEqualTo(50.0);
        assertThat(found.getDescuentoValor()).isEqualTo(5.0);
        assertThat(found.getRazonDescuento()).isEqualTo("Map Test Reason");
        assertThat(found.getPrecioUnitario()).isEqualTo(45.0);
        assertThat(found.getSubtotal()).isEqualTo(45.0);
    }

    @Test
    @DisplayName("findVentasByFechaBetween - returns paginated results in range")
    void findVentasByFechaBetween_returnsPaginatedResults() {
        // Arrange
        Long userId = createTestUser();
        // Insert 5 sales on different dates
        createVenta(userId, LocalDateTime.parse("2023-01-01T00:00:00"), "C1", 150.0);
        createVenta(userId, LocalDateTime.parse("2023-01-02T00:00:00"), "C2", 200.0);
        createVenta(userId, LocalDateTime.parse("2023-01-03T00:00:00"), "C3", 250.0); // Target
        createVenta(userId, LocalDateTime.parse("2023-01-04T00:00:00"), "C4", 300.0); // Target
        createVenta(userId, LocalDateTime.parse("2023-01-05T00:00:00"), "C5", 350.0);

        // Act - Request page 0, size 1, range 2023-01-03 to 2023-01-04
        // Should order by date DESC, so C4 then C3
        List<Venta> results = ventaRepository.findVentasByFechaBetween(LocalDateTime.parse("2023-01-03T00:00:00"), LocalDateTime.parse("2023-01-04T00:00:00"), null, 1, 0);

        // Assert
        assertThat(results).hasSize(1);
        assertThat(results.getFirst().getClienteNombre()).isEqualTo("C4");
    }

    @Test
    @DisplayName("countVentasByFechaBetween - returns correct count")
    void countVentasByFechaBetween_returnsCount() {
        // Arrange
        Long userId = createTestUser();
        createVenta(userId, LocalDateTime.parse("2023-01-01T00:00:00"), "C1", 100.0);
        createVenta(userId, LocalDateTime.parse("2023-01-02T00:00:00"), "C2", 200.0); // Target
        createVenta(userId, LocalDateTime.parse("2023-01-03T00:00:00"), "C3", 300.0); // Target
        createVenta(userId, LocalDateTime.parse("2023-01-04T00:00:00"), "C4", 400.0);

        // Insert a pending sale in the target range (must be ignored)
        Venta pending = new Venta();
        pending.setFecha(LocalDateTime.parse("2023-01-02T12:00:00"));
        pending.setClienteNombre("Pending in range");
        pending.setTotalVenta(500.0);
        pending.setEstado("PENDIENTE");
        pending.setUsuarioId(userId);
        ventaRepository.saveVenta(pending);

        // Act
        long count = ventaRepository.countVentasByFechaBetween(LocalDateTime.parse("2023-01-02T00:00:00"), LocalDateTime.parse("2023-01-03T00:00:00"), null);

        // Assert - Should only count the 2 ACTIVA sales
        assertThat(count).isEqualTo(2);
    }

    @Test
    @DisplayName("findVentasByFechaBetween - with searchParam filters by ID or Cliente Nombre")
    void findVentasByFechaBetween_withSearchParam() {
        // Arrange
        Long userId = createTestUser();
        createVenta(userId, LocalDateTime.parse("2023-01-01T00:00:00"), "Juan Perez", 100.0);
        createVenta(userId, LocalDateTime.parse("2023-01-02T00:00:00"), "Maria Gomez", 200.0);
        createVenta(userId, LocalDateTime.parse("2023-01-03T00:00:00"), "Juan Carlos", 300.0);

        // Act - Search by name "Juan"
        List<Venta> resultsName = ventaRepository.findVentasByFechaBetween(null, null, "juan", 10, 0);

        // Assert
        assertThat(resultsName).hasSize(2);
        assertThat(resultsName).extracting(Venta::getClienteNombre).containsExactlyInAnyOrder("Juan Perez", "Juan Carlos");

        // Act - Search by ID (assume one of the IDs is returned, but we don't know the exact ID sequence.
        // We'll search by the exact ID of the second sale).
        List<Venta> all = ventaRepository.findAll();
        Long exactId = all.stream().filter(v -> v.getClienteNombre().equals("Maria Gomez")).findFirst().orElseThrow().getId();

        List<Venta> resultsId = ventaRepository.findVentasByFechaBetween(null, null, String.valueOf(exactId), 10, 0);

        // Assert
        assertThat(resultsId).hasSize(1);
        assertThat(resultsId.getFirst().getClienteNombre()).isEqualTo("Maria Gomez");
    }

    @Test
    @DisplayName("countVentasByFechaBetween - with searchParam filters by ID or Cliente Nombre")
    void countVentasByFechaBetween_withSearchParam() {
        // Arrange
        Long userId = createTestUser();
        createVenta(userId, LocalDateTime.parse("2023-01-01T00:00:00"), "Ana Lopez", 100.0);
        createVenta(userId, LocalDateTime.parse("2023-01-02T00:00:00"), "Carlos Ruiz", 200.0);

        // Act
        long count = ventaRepository.countVentasByFechaBetween(null, null, "ana");

        // Assert
        assertThat(count).isEqualTo(1);
    }

    private void createVenta(Long userId, LocalDateTime date, String client, Double total) {
        Venta v = new Venta();
        v.setFecha(date);
        v.setClienteNombre(client);
        v.setTotalVenta(total);
        v.setUsuarioId(userId);
        ventaRepository.saveVenta(v);
    }

    @Test
    @DisplayName("updatePendingSaleHeader - Updates all required fields")
    void updatePendingSaleHeader_UpdatesAllFields() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        venta.setClienteNombre("Old Client");
        venta.setTotalVenta(100.00);
        venta.setDescuentoGlobal(0.0);
        venta.setRecargoGlobal(0.0);
        venta.setTipoVenta("MINORISTA");
        venta.setEstado("PENDIENTE");
        venta.setUsuarioId(userId);
        Long id = ventaRepository.saveVenta(venta);
        // Insert a client to satisfy foreign key constraint on update
        jdbcTemplate.update("INSERT INTO clientes (id, nombre, activo, saldo_a_favor) VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING", 99L, "New Client", true, 0.0);

        // Act
        ventaRepository.updatePendingSaleHeader(
                id, new VentaRepository.PendingSaleTotals(200.0, 10.0, 5.0, 25.5), 99L, "New Client", "MAYORISTA");

        // Assert
        Optional<Venta> updatedOpt = ventaRepository.findById(id);
        assertThat(updatedOpt).isPresent();
        Venta updated = updatedOpt.get();
        assertThat(updated.getTotalVenta()).isEqualTo(200.0);
        assertThat(updated.getDescuentoGlobal()).isEqualTo(10.0);
        assertThat(updated.getRecargoGlobal()).isEqualTo(5.0);
        assertThat(updated.getSaldoGenerado()).isEqualTo(25.5);
        assertThat(updated.getClienteId()).isEqualTo(99L);
        assertThat(updated.getClienteNombre()).isEqualTo("New Client");
        assertThat(updated.getTipoVenta()).isEqualTo("MAYORISTA");
        assertThat(updated.getVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("updatePendingSaleHeader - increments version correctly even if it was NULL (Legacy carts)")
    void updatePendingSaleHeader_NullVersionIncrementsToOne() {
        // Arrange
        Long userId = createTestUser();
        Long id = jdbcTemplate.queryForObject(
                "INSERT INTO ventas (fecha, total_venta, estado, usuario_id, version) VALUES (?, ?, 'PENDIENTE', ?, NULL) RETURNING id",
                Long.class,
                java.time.LocalDateTime.now(), 100.0, userId
        );

        // Act
        ventaRepository.updatePendingSaleHeader(
                id, new VentaRepository.PendingSaleTotals(200.0, 0.0, 0.0, null), null, "Legacy Client", "MINORISTA");

        // Assert
        java.util.Optional<com.centralizesys.model.sales.Venta> updatedOpt = ventaRepository.findById(id);
        org.assertj.core.api.Assertions.assertThat(updatedOpt).isPresent();
        org.assertj.core.api.Assertions.assertThat(updatedOpt.get().getSaldoGenerado()).isZero();
        org.assertj.core.api.Assertions.assertThat(updatedOpt.get().getVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("updatePendingSaleHeader - fails on non-PENDIENTE sale and rejects null PendingSaleTotals")
    void updatePendingSaleHeader_RejectsNonPendingOrNullTotals() {
        Long userId = createTestUser();
        Venta activaVenta = new Venta();
        activaVenta.setFecha(LocalDateTime.of(2026, java.time.Month.JANUARY, 1, 12, 0));
        activaVenta.setClienteNombre("Active Client");
        activaVenta.setTotalVenta(100.0);
        activaVenta.setTipoVenta("MINORISTA");
        activaVenta.setEstado("ACTIVA");
        activaVenta.setUsuarioId(userId);
        Long activaId = ventaRepository.saveVenta(activaVenta);

        VentaRepository.PendingSaleTotals totals = new VentaRepository.PendingSaleTotals(250.0, 0.0, 0.0, 0.0);
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                ventaRepository.updatePendingSaleHeader(activaId, totals, null, "Changed", "MINORISTA"))
                .isInstanceOf(com.centralizesys.exception.BusinessRuleException.class);

        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                ventaRepository.updatePendingSaleHeader(activaId, null, null, "Changed", "MINORISTA"))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("PendingSaleTotals must not be null");
    }

    // --- lockVentaForPaymentProcessing Tests ---

    @Test
    @DisplayName("lockVentaForPaymentProcessing - returns true when sale is PENDIENTE")
    void lockVentaForPaymentProcessing_ReturnsTrue_WhenPendiente() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setTotalVenta(100.0);
        venta.setEstado("PENDIENTE");
        venta.setUsuarioId(userId);
        Long id = ventaRepository.saveVenta(venta);

        // Act
        boolean locked = ventaRepository.lockVentaForPaymentProcessing(id);

        // Assert
        assertThat(locked).isTrue();
    }

    @Test
    @DisplayName("lockVentaForPaymentProcessing - returns true when sale is ACTIVA")
    void lockVentaForPaymentProcessing_ReturnsTrue_WhenActiva() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setTotalVenta(100.0);
        venta.setEstado("ACTIVA");
        venta.setUsuarioId(userId);
        Long id = ventaRepository.saveVenta(venta);

        // Act
        boolean locked = ventaRepository.lockVentaForPaymentProcessing(id);

        // Assert
        assertThat(locked).isTrue();
    }

    @Test
    @DisplayName("lockVentaForPaymentProcessing - returns false when sale is in other status (CANCELADA_PENDIENTE)")
    void lockVentaForPaymentProcessing_ReturnsFalse_WhenCancelled() {
        // Arrange
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setTotalVenta(100.0);
        venta.setEstado("CANCELADA_PENDIENTE");
        venta.setUsuarioId(userId);
        Long id = ventaRepository.saveVenta(venta);

        // Act
        boolean locked = ventaRepository.lockVentaForPaymentProcessing(id);

        // Assert
        assertThat(locked).isFalse();
    }

    @Test
    @DisplayName("lockVentaForPaymentProcessing - returns false when sale does not exist")
    void lockVentaForPaymentProcessing_ReturnsFalse_WhenNonExistent() {
        // Act
        boolean locked = ventaRepository.lockVentaForPaymentProcessing(999999L);

        // Assert
        assertThat(locked).isFalse();
    }

    @Test
    @DisplayName("savePagoUnicoReturningId - persists es_cheque and maps esCheque via findPagosByVentaId / findPagosActivosByVentaId")
    void savePagoUnicoReturningId_PersistsAndMapsEsChequeFlag() {
        Long userId = createTestUser();
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setTotalVenta(470.0);
        venta.setEstado("ACTIVA");
        venta.setUsuarioId(userId);
        Long ventaId = ventaRepository.saveVenta(venta);

        Long cashPagoId = ventaRepository.savePagoUnicoReturningId(ventaId, 1L, 120.0, userId, Boolean.FALSE);
        Long chequePagoId = ventaRepository.savePagoUnicoReturningId(ventaId, 1L, 350.0, userId, Boolean.TRUE, Boolean.TRUE);

        List<PagoVenta> allPagos = ventaRepository.findPagosByVentaId(ventaId);
        List<PagoVenta> activePagos = ventaRepository.findPagosActivosByVentaId(ventaId);

        assertThat(allPagos).hasSize(2);
        assertThat(activePagos).hasSize(2);

        PagoVenta mappedCash = allPagos.stream().filter(p -> p.getId().equals(cashPagoId)).findFirst().orElseThrow();
        PagoVenta mappedCheque = activePagos.stream().filter(p -> p.getId().equals(chequePagoId)).findFirst().orElseThrow();

        assertThat(mappedCash.getEsCheque()).isFalse();
        assertThat(mappedCash.getEsSena()).isFalse();
        assertThat(mappedCheque.getEsCheque()).isTrue();
        assertThat(mappedCheque.getEsSena()).isTrue();
    }
}
