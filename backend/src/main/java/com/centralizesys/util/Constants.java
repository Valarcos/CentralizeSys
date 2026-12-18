package com.centralizesys.util;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

public class Constants {
    private Constants() {}

    // TIMEZONE PARITY (Defect 2.2): Canonical Argentina timezone (UTC-3)
    public static final ZoneId ART_ZONE_ID = ZoneId.of("America/Argentina/Buenos_Aires");

    public static LocalDateTime nowArt() {
        return LocalDateTime.now(ART_ZONE_ID);
    }

    public static LocalDate todayArt() {
        return LocalDate.now(ART_ZONE_ID);
    }

    // DOMAIN STATUSES & TENDER ACRONYMS
    public static final String ESTADO_ACTIVA = "ACTIVA";
    public static final String ESTADO_ANULADA = "ANULADA";
    public static final String ESTADO_PENDIENTE = "PENDIENTE";
    public static final String ESTADO_COBRADO = "COBRADO";
    public static final String ESTADO_CANCELADA_PENDIENTE = "CANCELADA_PENDIENTE";
    public static final String ESTADO_DEVUELTA_PARCIAL = "DEVUELTA_PARCIAL";
    public static final String ESTADO_DEVUELTA_TOTAL = "DEVUELTA_TOTAL";
    public static final String TIPO_ORIGEN_DEUDA_FIADO = "DEUDA_FIADO";
    public static final String ACRONIMO_SALDO = "SALDO";
    public static final String ACRONIMO_EFECTIVO = "E";
    public static final String ACRONIMO_DEVOLUCION = "DEVOLUCION";
    public static final String ACRONIMO_AJUSTE = "AJUSTE";
    public static final java.util.Set<String> NON_LIQUID_ACRONYMS =
            java.util.Set.of(ACRONIMO_SALDO, ACRONIMO_DEVOLUCION, ACRONIMO_AJUSTE);
    public static final String REEMBOLSO_EFECTIVO = "EFECTIVO";
    public static final String REEMBOLSO_SALDO = "SALDO";
    public static final String REEMBOLSO_SOLO_ANULACION = "SOLO_ANULACION";
    // TODO(EPIC): Purge CONSUMIDOR_FINAL concept/ID (999L) system-wide — users never handle anonymous Consumidor Final clients and always require a client name
    public static final Long CONSUMIDOR_FINAL_ID = 999L;
    public static final Double PAYMENT_COMPLETE_EPSILON = 0.001;

    // ERROR MESSAGES (Centralized)
    public static final String ERR_DEBT_NOT_FOUND = "La deuda solicitada no existe en el sistema.";
    public static final String ERR_PAYMENT_NEGATIVE = "El monto del pago no puede ser negativo.";

    // PENDING SALE PAYMENT ERRORS
    public static final String ERR_PENDING_SALE_NOT_FOUND = "El pedido pendiente solicitado no existe.";
    public static final String ERR_PENDING_PAYMENT_EXCEEDS_BALANCE = "El monto del pago excede el saldo restante del pedido.";
    public static final String ERR_PENDING_FINALIZE_NO_PAYMENT = "No se puede finalizar un pedido sin al menos un pago registrado.";
    public static final String ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT = "No se puede eliminar el pago porque proviene del cobro de un cheque. Para cancelarlo, anule el cobro del cheque desde el módulo de Cobros y Pedidos.";
    public static final String ERR_VENTA_CONCURRENT_MODIFICATION = "La venta no se encuentra activa o pendiente, o fue modificada concurrentemente.";

    // DB CONSTANTS
    public static final String DB_DATE_FORMAT = "yyyy-MM-dd";

    // SECURITY & PATTERN A ERRORS
    public static final String ERR_UNAUTHORIZED = "Su sesión ha expirado o es inválida. Por favor, inicie sesión nuevamente.";
    public static final String ERR_ACCESS_DENIED = "Acceso denegado: No tiene permiso para realizar esta acción.";
    public static final String ERR_SUPERVISOR_REQUIRED_PRIOR_DAY = "Solo un Administrador o Dueño puede anular operaciones de días anteriores.";
    public static final String ERR_SUPERVISOR_REQUIRED_PAID_CANCEL = "Solo un Administrador o Dueño puede cancelar un pedido pendiente que ya tiene pagos o cheques registrados.";
    public static final String ERR_SUPERVISOR_REQUIRED_PRIOR_CASH_REFUND = "Solo un Administrador o Dueño puede emitir reembolsos de dinero por ventas de días anteriores.";
    public static final String ERR_REVERSAL_CHOICE_REQUIRED = "Debe especificar si el dinero abonado se reembolsa hoy ('EFECTIVO') o se convierte a 'SALDO' a favor.";
    public static final String ERR_REVERSAL_SALDO_REQUIRES_CLIENT = "No se puede convertir a Saldo a Favor porque la operación no tiene un cliente registrado asociado. Seleccione reembolso de dinero.";

    // PENDING CART MODIFICATION ERRORS
    public static final String ERR_CARRITO_MODIFICADO = "El carrito fue modificado por otro usuario mientras lo editabas. Por favor, recarga la página.";
    public static final String ERR_NO_STOCK_LOCATIONS = "No hay ubicaciones de stock configuradas en el sistema.";
}
