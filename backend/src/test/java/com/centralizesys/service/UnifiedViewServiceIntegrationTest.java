package com.centralizesys.service;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.sales.Venta;
import com.centralizesys.repository.DeudoresRepository;
import com.centralizesys.repository.VentaRepository;
import com.centralizesys.util.Constants;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UnifiedViewServiceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private UnifiedViewService unifiedViewService;

    @Autowired
    private VentaRepository ventaRepository;

    @Autowired
    private DeudoresRepository deudoresRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * Helper to create a complete testing scenario involving ventas, details, and debts.
     */
    private Long seedTestSaleWithDebt(Long userId, String clientName, double total, double activeCost, double annulledCost) {
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setClienteNombre(clientName);
        venta.setTotalVenta(total);
        venta.setUsuarioId(userId);
        venta.setEstado("ACTIVA");
        Long ventaId = ventaRepository.saveVenta(venta);

        // Required: A product must exist to satisfy FK constraints if needed (depends on schema.sql)
        jdbcTemplate.update("""
            INSERT INTO productos (codigo, descripcion, precio_costo, precio_mayorista, precio_minorista, cantidad_stock, activo)
            VALUES ('TEST-UVS-1', 'Product 1', 10, 20, 30, 100, true)
            ON CONFLICT DO NOTHING
        """);

        Long productId = jdbcTemplate.queryForObject("SELECT id FROM productos WHERE codigo = 'TEST-UVS-1' LIMIT 1", Long.class);

        // Active Product (Not Annulled)
        jdbcTemplate.update("""
                INSERT INTO detalles_venta (venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal, anulado)
                VALUES (?, ?, 'Product Snapshot', 'COD-1', 1, ?, ?, ?, ?, false)
                """, ventaId, productId, total, total, activeCost, total);

        // Annulled Product (Must be excluded from Unified View)
        if (annulledCost > 0) {
            jdbcTemplate.update("""
                    INSERT INTO detalles_venta (venta_id, producto_id, descripcion_snapshot, codigo_snapshot, cantidad, precio_lista, precio_unitario, costo_snapshot, subtotal, anulado)
                    VALUES (?, ?, 'Annulled Snapshot', 'COD-2', 5, 0, 0, ?, 0, true)
                    """, ventaId, productId, annulledCost / 5); // Example math for quantity 5
        }

        // Register Debt so it appears in the Unified View under FIADO
        deudoresRepository.save(ventaId, clientName, null, total);

        return ventaId;
    }

    @Test
    @DisplayName("getCobrosYPedidos excludes annulled items from costo_total and cantidad_productos")
    void getCobrosYPedidos_ExcludesAnnulledItems() {
        // Arrange
        Long userId = createTestUser();
        Long ventaId = seedTestSaleWithDebt(userId, "Integration Client", 1000.0, 400.0, 300.0);

        // Act
        List<Map<String, Object>> cobrosYPedidos = unifiedViewService.getCobrosYPedidos();

        // Assert
        assertThat(cobrosYPedidos).isNotEmpty();

        // Find our seeded sale
        Map<String, Object> saleData = cobrosYPedidos.stream()
                .filter(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(ventaId))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Test sale not found in Unified View"));

        assertThat(saleData).containsEntry("tipo", "FIADO");
        assertThat(Double.valueOf(saleData.get("monto_total").toString())).isEqualTo(1000.0);

        // Verify mathematically that ONLY the active cost (400.0) was captured,
        // completely ignoring the annulled details (300.0)
        assertThat(Double.valueOf(saleData.get("costo_total").toString())).isEqualTo(400.0);

        // Verify quantity ignores the annulled items (quantity of 5)
        assertThat(Long.valueOf(saleData.get("cantidad_productos").toString())).isEqualTo(1L);
    }

    @Test
    @DisplayName("getCobrosYPedidos filters sales based on EMPLEADO role")
    void getCobrosYPedidos_FiltersByEmpleadoRole() {
        // Arrange
        // Create an ADMIN user
        jdbcTemplate.update("INSERT INTO usuarios (nombre, email, password_hash, rol, activo) VALUES ('Admin', 'admin@uvs.com', 'hash', 'ADMIN', true) ON CONFLICT DO NOTHING");
        Long adminId = jdbcTemplate.queryForObject("SELECT id FROM usuarios WHERE email = 'admin@uvs.com'", Long.class);

        // Create an EMPLEADO user
        jdbcTemplate.update("INSERT INTO usuarios (nombre, email, password_hash, rol, activo) VALUES ('Emp', 'emp@uvs.com', 'hash', 'EMPLEADO', true) ON CONFLICT DO NOTHING");
        Long empleadoId = jdbcTemplate.queryForObject("SELECT id FROM usuarios WHERE email = 'emp@uvs.com'", Long.class);

        // Seed 2 FIADO sales: one for admin, one for empleado
        Long adminVentaId = seedTestSaleWithDebt(adminId, "Admin Client", 1000.0, 400.0, 0.0);
        Long empVentaId = seedTestSaleWithDebt(empleadoId, "Emp Client", 500.0, 200.0, 0.0);

        // Act & Assert for ADMIN
        // Simulate ADMIN context
        authenticateUser(adminId, "ROLE_ADMIN");

        List<Map<String, Object>> adminView = unifiedViewService.getCobrosYPedidos();

        boolean foundAdmin = adminView.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(adminVentaId));
        boolean foundEmp = adminView.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(empVentaId));

        assertTrue(foundAdmin, "ADMIN debe ver sus propias ventas");
        assertTrue(foundEmp, "ADMIN debe ver las ventas de los empleados");

        // Act & Assert for EMPLEADO
        // Simulate EMPLEADO context
        authenticateUser(empleadoId, "ROLE_EMPLEADO");

        List<Map<String, Object>> empView = unifiedViewService.getCobrosYPedidos();

        boolean empFoundAdmin = empView.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(adminVentaId));
        boolean empFoundEmp = empView.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(empVentaId));

        assertFalse(empFoundAdmin, "EMPLEADO NO debe ver las ventas del ADMIN");
        assertTrue(empFoundEmp, "EMPLEADO debe ver sus propias ventas");

        // --- Additional Test Coverage: PEDIDO ---
        // Seed a pending sale (PEDIDO) for both roles
        Long adminPedidoId = seedTestPedido(adminId, "Admin Pedido");
        Long empPedidoId = seedTestPedido(empleadoId, "Emp Pedido");

        // Verify Admin sees both Pedidos
        authenticateUser(adminId, "ROLE_ADMIN");
        List<Map<String, Object>> adminViewPedidos = unifiedViewService.getCobrosYPedidos();
        assertTrue(adminViewPedidos.stream().anyMatch(row -> row.get("id_referencia") != null && Long.valueOf(row.get("id_referencia").toString()).equals(adminPedidoId) && "PEDIDO".equals(row.get("tipo"))));
        assertTrue(adminViewPedidos.stream().anyMatch(row -> row.get("id_referencia") != null && Long.valueOf(row.get("id_referencia").toString()).equals(empPedidoId) && "PEDIDO".equals(row.get("tipo"))));

        // Verify Empleado sees BOTH Pedidos (Rollback: all users see all pending sales)
        authenticateUser(empleadoId, "ROLE_EMPLEADO");
        List<Map<String, Object>> empViewPedidos = unifiedViewService.getCobrosYPedidos();
        assertTrue(empViewPedidos.stream().anyMatch(row -> row.get("id_referencia") != null && Long.valueOf(row.get("id_referencia").toString()).equals(adminPedidoId) && "PEDIDO".equals(row.get("tipo"))));
        assertTrue(empViewPedidos.stream().anyMatch(row -> row.get("id_referencia") != null && Long.valueOf(row.get("id_referencia").toString()).equals(empPedidoId) && "PEDIDO".equals(row.get("tipo"))));

        // --- Additional Test Coverage: CHEQUE ---
        // Seed a CHEQUE alert for both roles (active sale)
        Long adminChequeSaleId = seedTestCheque(adminId, "Admin Cheque");
        Long empChequeSaleId = seedTestCheque(empleadoId, "Emp Cheque");

        // Verify Admin sees both Cheques
        authenticateUser(adminId, "ROLE_ADMIN");
        List<Map<String, Object>> adminViewCheques = unifiedViewService.getCobrosYPedidos();
        assertTrue(adminViewCheques.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(adminChequeSaleId) && "CHEQUE".equals(row.get("tipo"))));
        assertTrue(adminViewCheques.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(empChequeSaleId) && "CHEQUE".equals(row.get("tipo"))));

        // Verify Empleado sees only their Cheque
        authenticateUser(empleadoId, "ROLE_EMPLEADO");
        List<Map<String, Object>> empViewCheques = unifiedViewService.getCobrosYPedidos();
        assertFalse(empViewCheques.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(adminChequeSaleId) && "CHEQUE".equals(row.get("tipo"))));
        assertTrue(empViewCheques.stream().anyMatch(row -> row.get("venta_id") != null && Long.valueOf(row.get("venta_id").toString()).equals(empChequeSaleId) && "CHEQUE".equals(row.get("tipo"))));
    }

    private Long seedTestPedido(Long userId, String clientName) {
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setClienteNombre(clientName);
        venta.setTotalVenta(100.0);
        venta.setUsuarioId(userId);
        venta.setEstado("PENDIENTE"); // Critical for PEDIDO query
        return ventaRepository.saveVenta(venta);
    }

    private Long seedTestCheque(Long userId, String clientName) {
        Venta venta = new Venta();
        venta.setFecha(LocalDateTime.now());
        venta.setClienteNombre(clientName);
        venta.setTotalVenta(200.0);
        venta.setUsuarioId(userId);
        venta.setEstado("ACTIVA"); // Critical for CHEQUE query (must not be PENDIENTE)
        Long ventaId = ventaRepository.saveVenta(venta);

        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, monto, estado, fecha_cobro)
            VALUES (?, 200.0, 'PENDIENTE', CURRENT_DATE)
        """, ventaId);

        return ventaId;
    }

    @Test
    @DisplayName("getCobrosYPedidos populates cliente_id on all 3 branches and computes PEDIDO liquid_pagado excluding SALDO, DEVOLUCION, AJUSTE, and voided payments")
    void getCobrosYPedidos_PopulatesClienteIdAndComputesPedidoLiquidPagado() {
        Long userId = createTestUser();
        authenticateUser(userId, "ROLE_ADMIN");

        jdbcTemplate.update("""
            INSERT INTO clientes (nombre, activo, creado_por, actualizado_por)
            VALUES ('UVS Verified Client', true, ?, ?)
        """, userId, userId);
        Long clienteId = jdbcTemplate.queryForObject(
                "SELECT id FROM clientes WHERE nombre = 'UVS Verified Client' ORDER BY id DESC LIMIT 1", Long.class);

        jdbcTemplate.update("""
            INSERT INTO metodos_pago (acronimo, descripcion, activo)
            VALUES ('AJUSTE', 'Ajuste Contable', false)
            ON CONFLICT (acronimo) DO NOTHING
        """);
        Long cashMethodId = jdbcTemplate.queryForObject("SELECT id FROM metodos_pago WHERE acronimo = 'E'", Long.class);
        Long saldoMethodId = jdbcTemplate.queryForObject("SELECT id FROM metodos_pago WHERE acronimo = 'SALDO'", Long.class);
        Long devMethodId = jdbcTemplate.queryForObject("SELECT id FROM metodos_pago WHERE acronimo = 'DEVOLUCION'", Long.class);
        Long ajusteMethodId = jdbcTemplate.queryForObject("SELECT id FROM metodos_pago WHERE acronimo = 'AJUSTE'", Long.class);

        LocalDateTime nowArt = Constants.nowArt();

        // 1. FIADO with cliente_id
        Venta fiadoSale = new Venta();
        fiadoSale.setFecha(nowArt);
        fiadoSale.setClienteNombre("UVS Verified Client");
        fiadoSale.setClienteId(clienteId);
        fiadoSale.setTotalVenta(1000.0);
        fiadoSale.setUsuarioId(userId);
        fiadoSale.setEstado("ACTIVA");
        Long fiadoVentaId = ventaRepository.saveVenta(fiadoSale);
        deudoresRepository.save(fiadoVentaId, "UVS Verified Client", clienteId, 1000.0);

        // 2. CHEQUE with cliente_id
        Venta chequeSale = new Venta();
        chequeSale.setFecha(nowArt);
        chequeSale.setClienteNombre("UVS Verified Client");
        chequeSale.setClienteId(clienteId);
        chequeSale.setTotalVenta(800.0);
        chequeSale.setUsuarioId(userId);
        chequeSale.setEstado("ACTIVA");
        Long chequeVentaId = ventaRepository.saveVenta(chequeSale);
        jdbcTemplate.update("""
            INSERT INTO alertas_cheques (venta_id, monto, estado, fecha_cobro)
            VALUES (?, 800.0, 'PENDIENTE', ?)
        """, chequeVentaId, Constants.todayArt());

        // 3. PEDIDO with cliente_id + mixed pagos_venta (only active cash = 500.0 counts toward liquid_pagado)
        Venta pedido = new Venta();
        pedido.setFecha(nowArt);
        pedido.setClienteNombre("UVS Verified Client");
        pedido.setClienteId(clienteId);
        pedido.setTotalVenta(2000.0);
        pedido.setUsuarioId(userId);
        pedido.setEstado("PENDIENTE");
        Long pedidoId = ventaRepository.saveVenta(pedido);

        jdbcTemplate.update("INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, anulado, es_sena, usuario_id) VALUES (?, ?, 500.0, false, true, ?)", pedidoId, cashMethodId, userId);
        jdbcTemplate.update("INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, anulado, es_sena, usuario_id) VALUES (?, ?, 300.0, false, true, ?)", pedidoId, saldoMethodId, userId);
        jdbcTemplate.update("INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, anulado, es_sena, usuario_id) VALUES (?, ?, 200.0, false, true, ?)", pedidoId, devMethodId, userId);
        jdbcTemplate.update("INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, anulado, es_sena, usuario_id) VALUES (?, ?, 100.0, false, true, ?)", pedidoId, ajusteMethodId, userId);
        jdbcTemplate.update("INSERT INTO pagos_venta (venta_id, metodo_pago_id, monto, anulado, es_sena, usuario_id) VALUES (?, ?, 400.0, true, true, ?)", pedidoId, cashMethodId, userId);

        List<Map<String, Object>> rows = unifiedViewService.getCobrosYPedidos();

        Map<String, Object> fiadoRow = rows.stream()
                .filter(r -> "FIADO".equals(r.get("tipo")) && r.get("venta_id") != null && Long.valueOf(r.get("venta_id").toString()).equals(fiadoVentaId))
                .findFirst().orElseThrow();
        Map<String, Object> chequeRow = rows.stream()
                .filter(r -> "CHEQUE".equals(r.get("tipo")) && r.get("venta_id") != null && Long.valueOf(r.get("venta_id").toString()).equals(chequeVentaId))
                .findFirst().orElseThrow();
        Map<String, Object> pedidoRow = rows.stream()
                .filter(r -> "PEDIDO".equals(r.get("tipo")) && r.get("id_referencia") != null && Long.valueOf(r.get("id_referencia").toString()).equals(pedidoId))
                .findFirst().orElseThrow();

        assertThat(Long.valueOf(fiadoRow.get("cliente_id").toString())).isEqualTo(clienteId);
        assertThat(Long.valueOf(chequeRow.get("cliente_id").toString())).isEqualTo(clienteId);
        assertThat(Long.valueOf(pedidoRow.get("cliente_id").toString())).isEqualTo(clienteId);
        assertThat(Double.valueOf(pedidoRow.get("liquid_pagado").toString())).isEqualTo(500.0);
    }
}
