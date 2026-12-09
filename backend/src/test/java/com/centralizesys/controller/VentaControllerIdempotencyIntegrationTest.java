package com.centralizesys.controller;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.model.sales.TipoVenta;
import com.centralizesys.model.sales.VentaRequest;
import com.centralizesys.security.CustomUserDetails;
import com.centralizesys.security.JwtTokenProvider;
import com.centralizesys.service.PendingEditPresenceService;
import com.centralizesys.service.VentaService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class VentaControllerIdempotencyIntegrationTest extends BaseIntegrationTest {

    private static final String DUPLICATE_REQUEST_MSG =
            "Se ha detectado una solicitud duplicada. Por favor, espere un momento antes de volver a intentar.";

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private VentaService ventaService;

    @Autowired
    private PendingEditPresenceService pendingEditPresenceService;

    private MockMvc mockMvc;
    private String jwtToken;
    private Long adminId;
    private Long productId;
    private Long pendingId;

    @BeforeEach
    void setupControllerAndPendingSale() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(this.webApplicationContext)
                .apply(springSecurity())
                .build();

        this.adminId = createTestUser();
        authenticateUser(adminId, "ROLE_ADMIN");

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken("test@admin.com", null);
        this.jwtToken = jwtTokenProvider.generateToken(auth);
        String jti = jwtTokenProvider.getJtiFromToken(jwtToken);
        jdbcTemplate.update(
                "INSERT INTO active_tokens (jti, usuario_id, expires_at) VALUES (?, ?, ?)",
                jti,
                adminId,
                java.sql.Timestamp.valueOf(jwtTokenProvider.getExpirationFromToken(jwtToken)));

        this.productId = createTestProduct("IDEMP-01", 100.0, 20L);

        VentaRequest.ItemRequest initialItem = new VentaRequest.ItemRequest();
        initialItem.setProductoId(productId);
        initialItem.setCantidad(1L);

        Long cashMethodId = jdbcTemplate.queryForObject(
                "SELECT id FROM metodos_pago WHERE acronimo = 'E' LIMIT 1",
                Long.class);
        VentaRequest.PagoRequest initialPago = new VentaRequest.PagoRequest();
        initialPago.setMetodoPagoId(cashMethodId);
        initialPago.setMonto(100.0);

        VentaRequest createReq = new VentaRequest();
        createReq.setClienteNombre("Cliente Idempotente");
        createReq.setTipoVenta(TipoVenta.MINORISTA);
        createReq.setItems(List.of(initialItem));
        createReq.setPagos(List.of(initialPago));

        this.pendingId = ventaService.crearPendiente(createReq, adminId);
    }

    @Test
    @DisplayName("PUT /api/ventas/{id} overrides spoofed usuarioId and blocks rapid duplicate PUT via @Idempotent")
    void modificarCarrito_OverridesUsuarioId_AndBlocksDuplicatePut() throws Exception {
        String body = String.format("""
                {
                  "version": 0,
                  "usuarioId": 99999,
                  "tipoVenta": "MINORISTA",
                  "items": [{"productoId": %d, "cantidad": 2, "valorDescuento": 0}]
                }
                """, productId);

        mockMvc.perform(put("/api/ventas/{id}", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.totalVenta").value(200.0));

        // Second identical PUT within 2s must be blocked by IdempotencyAspect (distinct message from ERR_CARRITO_MODIFICADO)
        mockMvc.perform(put("/api/ventas/{id}", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(DUPLICATE_REQUEST_MSG));

        Long auditUserId = jdbcTemplate.queryForObject(
                "SELECT usuario_id FROM auditoria WHERE accion = 'MODIFICAR_CARRITO_PENDIENTE' ORDER BY id DESC LIMIT 1",
                Long.class);
        assertEquals(adminId, auditUserId);
    }

    @Test
    @DisplayName("POST /api/ventas/{id}/finalizar blocks rapid duplicate finalization via @Idempotent")
    void finalizarVenta_BlocksDuplicatePost() throws Exception {
        mockMvc.perform(post("/api/ventas/{id}/finalizar", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.estado").value("ACTIVA"));

        // Must assert IdempotencyAspect message so this cannot false-green on VentaService "ya no está pendiente" 400
        mockMvc.perform(post("/api/ventas/{id}/finalizar", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(DUPLICATE_REQUEST_MSG));
    }

    @Test
    @DisplayName("GET/PUT/DELETE /api/ventas/{id}/edit-presence reports active editor to other users and releases on save or delete")
    void editPresence_AdvisesOtherUsersAndReleasesOnSaveOrDelete() throws Exception {
        pendingEditPresenceService.releaseAll(pendingId);

        CustomUserDetails secondUser = new CustomUserDetails(
                adminId + 999L,
                "cajero2@test.com",
                "hash",
                "Cajero Dos",
                List.of(new SimpleGrantedAuthority("ROLE_EMPLEADO")));
        UsernamePasswordAuthenticationToken secondAuth =
                new UsernamePasswordAuthenticationToken(secondUser, null, secondUser.getAuthorities());

        mockMvc.perform(put("/api/ventas/{id}/edit-presence", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk());

        // Same user does NOT trigger warning
        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(false));

        // Different user sees active editor info
        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(true))
                .andExpect(jsonPath("$.userNombre").value("Test Admin"));

        // Concurrent editor joins -> saving via PUT releases ONLY saving user while keeping remaining editor tracked
        mockMvc.perform(put("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(true))
                .andExpect(jsonPath("$.userNombre").value("Cajero Dos"));

        // Saving via PUT /api/ventas/{id} releases adminId while keeping secondAuth active
        String body = """
                {"version":0,"tipoVenta":"MINORISTA","items":[{"productoId":%d,"cantidad":2}],"removedPagoIds":[],"removedChequeIds":[]}
                """.formatted(productId);
        mockMvc.perform(put("/api/ventas/{id}", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(false));
        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(true))
                .andExpect(jsonPath("$.userNombre").value("Cajero Dos"));

        // Owner release endpoint clears remaining editor presence cleanly
        mockMvc.perform(delete("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(false));

        // Opening 2 tabs for adminId and closing tab-b leaves tab-a active for secondAuth
        mockMvc.perform(put("/api/ventas/{id}/edit-presence", pendingId)
                        .param("tabId", "tab-a")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/ventas/{id}/edit-presence", pendingId)
                        .param("tabId", "tab-b")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isOk());
        mockMvc.perform(delete("/api/ventas/{id}/edit-presence", pendingId)
                        .param("tabId", "tab-b")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(true))
                .andExpect(jsonPath("$.userNombre").value("Test Admin"));

        mockMvc.perform(delete("/api/ventas/{id}/edit-presence", pendingId)
                        .param("tabId", "tab-a")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + jwtToken))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/ventas/{id}/edit-presence", pendingId)
                        .with(authentication(secondAuth)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.activeByOther").value(false));
    }
}
