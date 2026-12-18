package com.centralizesys.repository;

import com.centralizesys.model.cheque.AlertaCheque;
import com.centralizesys.util.Constants;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public class AlertaChequeRepository {

    private static final String PARAM_VENTA_ID = "ventaId";
    private static final String PARAM_NUEVO_ESTADO = "nuevoEstado";
    private static final String PARAM_PAGO_VENTA_ID = "pagoVentaId";
    private static final String PARAM_PAGO_DEUDA_ID = "pagoDeudaId";
    private static final String PARAM_ESTADO_ESPERADO = "estadoEsperado";

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;

    public AlertaChequeRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    private final RowMapper<AlertaCheque> rowMapper = (rs, rowNum) -> {
        AlertaCheque ac = new AlertaCheque();
        ac.setId(rs.getLong("id"));
        ac.setVentaId(rs.getLong("venta_id"));
        ac.setMonto(rs.getDouble("monto"));
        ac.setFechaCobro(rs.getObject("fecha_cobro", LocalDate.class));
        ac.setEstado(rs.getString("estado"));
        ac.setPagoVentaId(rs.getObject("pago_venta_id") != null ? rs.getLong("pago_venta_id") : null);
        ac.setTipoOrigen(rs.getString("tipo_origen"));
        ac.setPagoDeudaId(rs.getObject("pago_deuda_id") != null ? rs.getLong("pago_deuda_id") : null);
        ac.setMetodoPagoNombre(rs.getString("metodo_pago_nombre"));
        ac.setFechaPagoCobro(rs.getObject("fecha_pago_cobro", java.time.LocalDateTime.class));
        return ac;
    };

    public Long save(AlertaCheque alerta) {
        String sql = "INSERT INTO alertas_cheques (venta_id, monto, fecha_cobro, estado, pago_venta_id, tipo_origen, pago_deuda_id) VALUES (?, ?, ?, ?, ?, ?, ?)";
        KeyHolder keyHolder = new GeneratedKeyHolder();

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, alerta.getVentaId());
            ps.setDouble(2, alerta.getMonto());
            if (alerta.getFechaCobro() != null) {
                ps.setObject(3, alerta.getFechaCobro());
            } else {
                ps.setNull(3, Types.DATE);
            }
            ps.setString(4, alerta.getEstado());
            if (alerta.getPagoVentaId() != null) {
                ps.setLong(5, alerta.getPagoVentaId());
            } else {
                ps.setNull(5, java.sql.Types.INTEGER);
            }
            if (alerta.getTipoOrigen() != null) {
                ps.setString(6, alerta.getTipoOrigen());
            } else {
                ps.setString(6, "VENTA");
            }
            if (alerta.getPagoDeudaId() != null) {
                ps.setLong(7, alerta.getPagoDeudaId());
            } else {
                ps.setNull(7, java.sql.Types.INTEGER);
            }
            return ps;
        }, keyHolder);

        if (keyHolder.getKeys() != null) {
            return ((Number) keyHolder.getKeys().get("id")).longValue();
        }
        return null;
    }

    public List<AlertaCheque> findByVentaId(Long ventaId) {
        String sql = """
            SELECT ac.*, COALESCE(mp_v.descripcion, mp_d.descripcion) as metodo_pago_nombre, COALESCE(pv.fecha_pago, pd.fecha_pago) as fecha_pago_cobro
            FROM alertas_cheques ac
            LEFT JOIN pagos_venta pv ON ac.pago_venta_id = pv.id
            LEFT JOIN metodos_pago mp_v ON pv.metodo_pago_id = mp_v.id
            LEFT JOIN pagos_deuda pd ON ac.pago_deuda_id = pd.id
            LEFT JOIN metodos_pago mp_d ON pd.metodo_pago_id = mp_d.id
            WHERE ac.venta_id = :ventaId 
            ORDER BY ac.fecha_cobro ASC
        """;
        return namedJdbcTemplate.query(sql, new MapSqlParameterSource(PARAM_VENTA_ID, ventaId), rowMapper);
    }

    public void updateEstadoByVentaId(Long ventaId, String nuevoEstado) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado WHERE venta_id = :ventaId";
        namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue(PARAM_VENTA_ID, ventaId));
    }

    public List<AlertaCheque> findPendingExpiredOrToday() {
        String sql = "SELECT ac.*, NULL as metodo_pago_nombre, NULL as fecha_pago_cobro FROM alertas_cheques ac WHERE ac.estado = :estado AND ac.fecha_cobro <= :today ORDER BY ac.fecha_cobro ASC";
        return namedJdbcTemplate.query(sql,
                new MapSqlParameterSource()
                        .addValue("estado", Constants.ESTADO_PENDIENTE)
                        .addValue("today", Constants.todayArt()),
                rowMapper);
    }

    public Optional<AlertaCheque> findById(Long id) {
        String sql = "SELECT ac.*, NULL as metodo_pago_nombre, NULL as fecha_pago_cobro FROM alertas_cheques ac WHERE ac.id = :id";
        List<AlertaCheque> results = namedJdbcTemplate.query(sql, new MapSqlParameterSource("id", id), rowMapper);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.getFirst());
    }

    public Optional<AlertaCheque> findByPagoVentaId(Long pagoVentaId) {
        String sql = "SELECT ac.*, NULL as metodo_pago_nombre, NULL as fecha_pago_cobro FROM alertas_cheques ac WHERE ac.pago_venta_id = :pagoVentaId";
        List<AlertaCheque> results = namedJdbcTemplate.query(sql, new MapSqlParameterSource(PARAM_PAGO_VENTA_ID, pagoVentaId), rowMapper);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.getFirst());
    }

    public Optional<AlertaCheque> findByPagoDeudaId(Long pagoDeudaId) {
        String sql = "SELECT ac.*, NULL as metodo_pago_nombre, NULL as fecha_pago_cobro FROM alertas_cheques ac WHERE ac.pago_deuda_id = :pagoDeudaId";
        List<AlertaCheque> results = namedJdbcTemplate.query(sql, new MapSqlParameterSource(PARAM_PAGO_DEUDA_ID, pagoDeudaId), rowMapper);
        return results.isEmpty() ? Optional.empty() : Optional.of(results.getFirst());
    }

    public void updateEstadoAndPagoVentaId(Long id, String nuevoEstado, Long pagoVentaId) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado, pago_venta_id = :pagoVentaId WHERE id = :id";
        namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue(PARAM_PAGO_VENTA_ID, pagoVentaId)
                .addValue("id", id));
    }

    public int updateEstadoAndPagoVentaIdAtomic(Long id, String nuevoEstado, Long pagoVentaId, String estadoEsperado) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado, pago_venta_id = :pagoVentaId WHERE id = :id AND estado = :estadoEsperado";
        return namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue(PARAM_PAGO_VENTA_ID, pagoVentaId)
                .addValue("id", id)
                .addValue(PARAM_ESTADO_ESPERADO, estadoEsperado));
    }

    public void updateEstadoAndPagoDeudaId(Long id, String nuevoEstado, Long pagoDeudaId) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado, pago_deuda_id = :pagoDeudaId WHERE id = :id";
        namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue(PARAM_PAGO_DEUDA_ID, pagoDeudaId)
                .addValue("id", id));
    }

    public int updateEstadoAndPagoDeudaIdAtomic(Long id, String nuevoEstado, Long pagoDeudaId, String estadoEsperado) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado, pago_deuda_id = :pagoDeudaId WHERE id = :id AND estado = :estadoEsperado";
        return namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue(PARAM_PAGO_DEUDA_ID, pagoDeudaId)
                .addValue("id", id)
                .addValue(PARAM_ESTADO_ESPERADO, estadoEsperado));
    }

    public int updateEstadoAtomic(Long id, String nuevoEstado, String estadoEsperado) {
        String sql = "UPDATE alertas_cheques SET estado = :nuevoEstado WHERE id = :id AND estado = :estadoEsperado";
        return namedJdbcTemplate.update(sql, new MapSqlParameterSource()
                .addValue(PARAM_NUEVO_ESTADO, nuevoEstado)
                .addValue("id", id)
                .addValue(PARAM_ESTADO_ESPERADO, estadoEsperado));
    }

    /**
     * Returns the sum of all cheque amounts for a given sale that are strictly PENDIENTE.
     * Used to calculate total paid accurately since COBRADO cheques are already represented in pagos_venta.
     * Debt cheques (DEUDA_FIADO) are strictly excluded from the sale's pending sum.
     */
    public double sumMontoPendienteByVentaId(Long ventaId) {
        String sql = """
            SELECT COALESCE(SUM(monto), 0) 
            FROM alertas_cheques 
            WHERE venta_id = :ventaId 
              AND estado = 'PENDIENTE' 
              AND (tipo_origen IS NULL OR tipo_origen != 'DEUDA_FIADO')
        """;
        Double result = namedJdbcTemplate.queryForObject(sql, new MapSqlParameterSource(PARAM_VENTA_ID, ventaId), Double.class);
        return result != null ? result : 0.0;
    }

    public void cancelarChequesPendientesByVentaId(Long ventaId) {
        String sql = "UPDATE alertas_cheques SET estado = 'ANULADA' WHERE venta_id = :ventaId AND estado = 'PENDIENTE'";
        namedJdbcTemplate.update(sql, new MapSqlParameterSource(PARAM_VENTA_ID, ventaId));
    }
}
