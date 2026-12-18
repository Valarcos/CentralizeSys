package com.centralizesys.controller;

import com.centralizesys.BaseIntegrationTest;
import com.centralizesys.util.Constants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.sql.PreparedStatement;
import java.sql.Timestamp;

import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ControllerRoleAuthorizationIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @BeforeEach
    void setupMockMvc() {
        this.mockMvc = MockMvcBuilders.webAppContextSetup(this.webApplicationContext)
                .apply(springSecurity())
                .build();
    }

    @Test
    @DisplayName("ROLE_EXTERNAL_SERVICE is rejected with 403 on core POS GET and mutating routes")
    @WithMockUser(username = "ext_service", roles = {"EXTERNAL_SERVICE"})
    void externalServiceRole_IsForbiddenOnPosControllers() throws Exception {
        mockMvc.perform(get("/api/deudores")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/gastos")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/alertas/cheques")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/ventas")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/ventas/1/anular")).andExpect(status().isForbidden());
        mockMvc.perform(post("/api/gastos/1/anular")).andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("ROLE_EMPLEADO is authorized on core POS GET controllers")
    @WithMockUser(username = "empleado_user", roles = {"EMPLEADO"})
    void empleadoRole_IsPermittedOnPosControllers() throws Exception {
        mockMvc.perform(get("/api/deudores")).andExpect(status().isOk());
        mockMvc.perform(get("/api/gastos")).andExpect(status().isOk());
        mockMvc.perform(get("/api/alertas/cheques")).andExpect(status().isOk());
        mockMvc.perform(get("/api/ventas")).andExpect(status().isOk());
    }

    @Test
    @DisplayName("ROLE_EMPLEADO receives 400 Bad Request with Pattern A message on prior-day /ventas/{id}/anular and /gastos/{id}/anular")
    void empleadoRole_PriorDayVentaAndGastoAnnulment_ReturnsBadRequestViaMockMvc() throws Exception {
        jdbcTemplate.update(
                "INSERT INTO usuarios (nombre, email, password_hash, rol, activo) VALUES ('Emp Ctrl', 'emp_ctrl@test.com', 'hash', 'EMPLEADO', true) ON CONFLICT DO NOTHING");
        Long empId = jdbcTemplate.queryForObject("SELECT id FROM usuarios WHERE email = 'emp_ctrl@test.com'", Long.class);
        authenticateUser(empId, "ROLE_EMPLEADO");

        Timestamp priorDayArt = Timestamp.valueOf(Constants.nowArt().minusDays(1));

        KeyHolder ventaKey = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO ventas (fecha, fecha_creacion, cliente_nombre, total_venta, estado, usuario_id) VALUES (?, ?, 'Prior Sale', 1000.0, 'ACTIVA', ?)",
                    new String[]{"id"});
            ps.setTimestamp(1, priorDayArt);
            ps.setTimestamp(2, priorDayArt);
            ps.setLong(3, empId);
            return ps;
        }, ventaKey);
        Long priorVentaId = ventaKey.getKey().longValue();

        KeyHolder gastoKey = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(
                    "INSERT INTO gastos_caja (monto, motivo, fecha_gasto, fecha_registro, persona_involucrada, registrado_por_usuario_id, categoria, anulado) VALUES (500.0, 'Prior Gasto', ?, ?, 'Emp', ?, 'Otros', false)",
                    new String[]{"id"});
            ps.setTimestamp(1, priorDayArt);
            ps.setTimestamp(2, priorDayArt);
            ps.setLong(3, empId);
            return ps;
        }, gastoKey);
        Long priorGastoId = gastoKey.getKey().longValue();

        mockMvc.perform(post("/api/ventas/{id}/anular", priorVentaId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"tipoReembolso\":\"EFECTIVO\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY));

        mockMvc.perform(post("/api/gastos/{id}/anular", priorGastoId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"razonAnulacion\":\"QA test\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY));
    }
}
