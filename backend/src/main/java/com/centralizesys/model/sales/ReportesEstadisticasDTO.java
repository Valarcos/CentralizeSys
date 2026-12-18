package com.centralizesys.model.sales;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportesEstadisticasDTO {

    private RendimientoComercial rendimientoComercial;
    private FlujoDeCaja flujoDeCaja;

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class RendimientoComercial {
        private Double ingresosVentas;
        private Double costoTotalVendido;
        private Long productosVendidos;
        private Long productosComprados;
        private Double deudasPendientes;
        private Double deudasCtaCte;
        private Double chequesPorCobrar;
        private Double chequesExpirados;
        /** Real-time unpaid balance across all active PENDIENTE orders (Bruto - Señas). */
        private Double ventasPendientes;
        /** Real-time gross total across all active PENDIENTE orders. */
        private Double pedidosPendientesBruto;
        /** Total active deposits & pending cheques already credited on open PENDIENTE orders. */
        private Double pedidosPendientesSenas;
        /** Total count of currently open PENDIENTE orders. */
        private Long pedidosPendientesCount;
        /** Gross finalized sales revenue delivered in period (>= 0.0) before returns/annulments. */
        private Double ingresosBrutos;
        /** Signed revenue deduction from returns & cross-day annulments in period (<= 0.0). */
        private Double reversasIngresos;
        /** Gross COGS for finalized sales delivered in period (>= 0.0). */
        private Double costoBruto;
        /** Signed COGS recovery from returned/annulled inventory in period (<= 0.0). */
        private Double recuperoCosto;
        /** Gross sold units in period (>= 0L). */
        private Long unidadesVendidasBrutas;
        /** Returned & annulled unit count in period (>= 0L). */
        private Long unidadesDevueltas;
    }

    @Data
    @NoArgsConstructor
    @AllArgsConstructor
    public static class FlujoDeCaja {
        /** Gross positive cash inflows in period (contado + deudas + señas + cheques, before customer cash refunds). */
        private Double ingresosEfectivo;
        /** Total physical cash outflows in period (comprasEfectivo + reembolsosEfectivo). */
        private Double egresosEfectivo;
        /** Net operating expenses in period (gastosVariosBruto + gastosVariosAnulaciones). */
        private Double gastosVariosEfectivo;
        private Double balanceNeto;
        /** Non-cheque positive cash/transfer/card finalized sale collections (pv.monto > 0, es_sena = false, es_cheque = false). */
        private Double ingresosContado;
        /** Non-cheque debt installments collected net of voids (pd.es_cheque = false). */
        private Double ingresosDeudas;
        /** Non-cheque positive advance deposits / señas collected in period (pv.monto > 0, es_sena = true, es_cheque = false). */
        private Double senasRecibidas;
        /** Cash refund outflow magnitude from partial/full returns and cash void refunds (>= 0.0). */
        private Double reembolsosEfectivo;
        /** Pure supplier purchases & Ajuste Importación outflow (excludes customer refunds). */
        private Double comprasEfectivo;
        /** Gross active operating expenses registered in period (>= 0.0). */
        private Double gastosVariosBruto;
        /** Signed contra-expense deductions from expenses annulled in period (<= 0.0). */
        private Double gastosVariosAnulaciones;
        /** Collected cheques across ACTIVA sales, PENDIENTE orders, DEUDA_FIADO, and legacy unlinked COBRADO cheques. */
        private Double ingresosCheques;
    }
}
