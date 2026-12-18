package com.centralizesys.model.sales;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class PagoVenta {
    private Long id;
    private Long ventaId;
    private Long metodoPagoId; // Links to 'metodos_pago' table
    private Double monto = 0.0;
    private LocalDateTime fechaPago;
    private Boolean anulado;
    private Long usuarioId;
    private Boolean esSena = Boolean.FALSE;
    private LocalDateTime fechaAnulacion;
    private Boolean esCheque = Boolean.FALSE;

    public PagoVenta(Long id, Long ventaId, Long metodoPagoId, Double monto, LocalDateTime fechaPago, Boolean anulado, Long usuarioId) {
        this(id, ventaId, metodoPagoId, monto, fechaPago, anulado, usuarioId, Boolean.FALSE, null, Boolean.FALSE);
    }

    public void setMonto(Double monto) {
        this.monto = (monto != null) ? monto : 0.0;
    }

    public void setEsSena(Boolean esSena) {
        this.esSena = (esSena != null) ? esSena : Boolean.FALSE;
    }

    public void setEsCheque(Boolean esCheque) {
        this.esCheque = (esCheque != null) ? esCheque : Boolean.FALSE;
    }
}
