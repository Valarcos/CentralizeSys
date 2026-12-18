package com.centralizesys.model.sales;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class VentaReversalRequest {
    /** 'EFECTIVO' (contra-entry today) or 'SALDO' (store credit). Nullable only when liquidPaid == 0. */
    private String tipoReembolso;
}
