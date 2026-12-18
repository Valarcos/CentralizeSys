-- =========================================================================================
-- V12: Reportes Precision (NUMERIC 12,2), ART Timezones, Immutable Contra-Entry Ledger
-- Consolidates Reportes-critical precision & timezone pieces from EPIC V12/V14 onto main.
-- NOTE: Requires maintenance window due to ACCESS EXCLUSIVE lock on NUMERIC alterations.
-- =========================================================================================

-- 1. Monetary Precision Migration (VULN-07 / EPIC V12 Part 1)
ALTER TABLE productos
    ALTER COLUMN precio_costo TYPE NUMERIC(12,2) USING ROUND(precio_costo::numeric, 2),
    ALTER COLUMN precio_mayorista TYPE NUMERIC(12,2) USING ROUND(precio_mayorista::numeric, 2),
    ALTER COLUMN precio_minorista TYPE NUMERIC(12,2) USING ROUND(precio_minorista::numeric, 2);

ALTER TABLE compras
    ALTER COLUMN total_compra TYPE NUMERIC(12,2) USING ROUND(total_compra::numeric, 2);

ALTER TABLE detalles_compra
    ALTER COLUMN costo_unitario TYPE NUMERIC(12,2) USING ROUND(costo_unitario::numeric, 2),
    ALTER COLUMN subtotal TYPE NUMERIC(12,2) USING ROUND(subtotal::numeric, 2);

ALTER TABLE ventas
    ALTER COLUMN total_venta TYPE NUMERIC(12,2) USING ROUND(total_venta::numeric, 2),
    ALTER COLUMN descuento_global TYPE NUMERIC(12,2) USING ROUND(descuento_global::numeric, 2),
    ALTER COLUMN recargo_global TYPE NUMERIC(12,2) USING ROUND(recargo_global::numeric, 2),
    ALTER COLUMN saldo_generado TYPE NUMERIC(12,2) USING ROUND(saldo_generado::numeric, 2);

ALTER TABLE detalles_venta
    ALTER COLUMN costo_snapshot TYPE NUMERIC(12,2) USING ROUND(costo_snapshot::numeric, 2),
    ALTER COLUMN precio_lista TYPE NUMERIC(12,2) USING ROUND(precio_lista::numeric, 2),
    ALTER COLUMN descuento_valor TYPE NUMERIC(12,2) USING ROUND(descuento_valor::numeric, 2),
    ALTER COLUMN precio_unitario TYPE NUMERIC(12,2) USING ROUND(precio_unitario::numeric, 2),
    ALTER COLUMN subtotal TYPE NUMERIC(12,2) USING ROUND(subtotal::numeric, 2);

ALTER TABLE pagos_venta
    ALTER COLUMN monto TYPE NUMERIC(12,2) USING ROUND(monto::numeric, 2);

ALTER TABLE deudores
    ALTER COLUMN monto_deuda TYPE NUMERIC(12,2) USING ROUND(monto_deuda::numeric, 2);

ALTER TABLE pagos_deuda
    ALTER COLUMN monto TYPE NUMERIC(12,2) USING ROUND(monto::numeric, 2);

ALTER TABLE alertas_cheques
    ALTER COLUMN monto TYPE NUMERIC(12,2) USING ROUND(monto::numeric, 2);

ALTER TABLE gastos_caja
    ALTER COLUMN monto TYPE NUMERIC(12,2) USING ROUND(monto::numeric, 2);

ALTER TABLE pagos_compra
    ALTER COLUMN monto TYPE NUMERIC(12,2) USING ROUND(monto::numeric, 2);

ALTER TABLE clientes
    ALTER COLUMN saldo_a_favor TYPE NUMERIC(12,2) USING ROUND(saldo_a_favor::numeric, 2);

ALTER TABLE devoluciones_venta
    ALTER COLUMN monto_reembolsado TYPE NUMERIC(12,2) USING ROUND(monto_reembolsado::numeric, 2);

-- 2. Timezone-Safe Trigger Functions & Defaults (EPIC V14 parity + devoluciones_venta default)
CREATE OR REPLACE FUNCTION fn_set_fecha_pago_deudores()
    RETURNS TRIGGER AS $$
BEGIN
    IF OLD.estado IS DISTINCT FROM NEW.estado THEN
        IF NEW.estado IN ('PARCIAL', 'PAGADO') THEN
            IF NEW.fecha_pago IS NOT DISTINCT FROM OLD.fecha_pago THEN
                NEW.fecha_pago = CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires';
            END IF;
        END IF;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_update_producto_timestamp()
    RETURNS TRIGGER AS $$
BEGIN
    NEW.fecha_actualizacion = CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires';
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_update_cliente_timestamp()
    RETURNS TRIGGER AS $$
BEGIN
    NEW.fecha_actualizacion = CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires';
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE OR REPLACE FUNCTION fn_update_devolucion_timestamp()
    RETURNS TRIGGER AS $$
BEGIN
    NEW.fecha_actualizacion = CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires';
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

ALTER TABLE devoluciones_venta
    ALTER COLUMN fecha_devolucion SET DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires'),
    ALTER COLUMN fecha_creacion SET DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires'),
    ALTER COLUMN fecha_actualizacion SET DEFAULT (CURRENT_TIMESTAMP AT TIME ZONE 'America/Argentina/Buenos_Aires');

-- 3. Internal Non-Cash Tender for Debt Return Offsets (VULN-08)
INSERT INTO metodos_pago (acronimo, descripcion, activo)
VALUES ('DEVOLUCION', 'Devolución de Mercadería (Uso Interno)', FALSE)
ON CONFLICT (acronimo) DO NOTHING;

-- 4. Expand ventas.estado CHECK constraint to support DEVUELTA_TOTAL (H-04)
DO $$
    DECLARE
        rec RECORD;
    BEGIN
        FOR rec IN
            SELECT oid, conname
            FROM pg_constraint
            WHERE conrelid = 'ventas'::regclass AND contype = 'c'
            LOOP
                IF pg_get_constraintdef(rec.oid) ILIKE '%estado%' THEN
                    EXECUTE 'ALTER TABLE ventas DROP CONSTRAINT ' || quote_ident(rec.conname);
                END IF;
            END LOOP;
    END $$;

ALTER TABLE ventas ADD CONSTRAINT ventas_estado_check
    CHECK (estado IN ('ACTIVA', 'ANULADA', 'PENDIENTE', 'CANCELADA_PENDIENTE', 'DEVUELTA_PARCIAL', 'DEVUELTA_TOTAL'));

-- 5. Immutable Ledger Columns (es_sena + fecha_anulacion + tipo_reembolso_anulacion)
ALTER TABLE ventas
    ADD COLUMN IF NOT EXISTS fecha_anulacion TIMESTAMP NULL,
    ADD COLUMN IF NOT EXISTS tipo_reembolso_anulacion TEXT NULL;

DO $$
    BEGIN
        IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'chk_ventas_tipo_reembolso_anulacion') THEN
            ALTER TABLE ventas ADD CONSTRAINT chk_ventas_tipo_reembolso_anulacion
                CHECK (tipo_reembolso_anulacion IS NULL OR tipo_reembolso_anulacion IN ('EFECTIVO', 'SALDO', 'SOLO_ANULACION'));
        END IF;
    END $$;

ALTER TABLE pagos_venta
    ADD COLUMN IF NOT EXISTS es_sena BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS es_cheque BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN IF NOT EXISTS fecha_anulacion TIMESTAMP NULL;

UPDATE pagos_venta pv
SET es_sena = TRUE
FROM ventas v
WHERE pv.venta_id = v.id
  AND pv.monto > 0
  AND (
      v.estado = 'PENDIENTE'
      OR (v.estado IN ('ACTIVA', 'DEVUELTA_PARCIAL', 'DEVUELTA_TOTAL')
          AND v.fecha_creacion IS NOT NULL
          AND pv.fecha_pago < (v.fecha - INTERVAL '5 seconds'))
  );

UPDATE pagos_venta pv
SET es_cheque = TRUE
FROM alertas_cheques ac
WHERE ac.pago_venta_id = pv.id;

ALTER TABLE deudores
    ADD COLUMN IF NOT EXISTS fecha_anulacion TIMESTAMP NULL;

ALTER TABLE pagos_deuda
    ADD COLUMN IF NOT EXISTS fecha_anulacion TIMESTAMP NULL,
    ADD COLUMN IF NOT EXISTS es_cheque BOOLEAN NOT NULL DEFAULT FALSE;

UPDATE pagos_deuda pd
SET es_cheque = TRUE
WHERE EXISTS (
    SELECT 1 FROM alertas_cheques ac WHERE ac.pago_deuda_id = pd.id
) OR pd.observaciones LIKE 'Cobro de cheque ID %';

ALTER TABLE gastos_caja
    ADD COLUMN IF NOT EXISTS fecha_anulacion TIMESTAMP NULL;

-- 6. Performance Indexes (5 Existing-Column Indexes from EPIC V12 Part 4 + SARGable Date Indexes)
CREATE INDEX IF NOT EXISTS idx_alertas_cheques_venta_id ON alertas_cheques(venta_id);
CREATE INDEX IF NOT EXISTS idx_alertas_cheques_estado ON alertas_cheques(estado);
CREATE INDEX IF NOT EXISTS idx_deudores_venta_id ON deudores(venta_id);
CREATE INDEX IF NOT EXISTS idx_pagos_deuda_deuda_id ON pagos_deuda(deuda_id);
CREATE INDEX IF NOT EXISTS idx_pagos_venta_venta_id ON pagos_venta(venta_id);

CREATE INDEX IF NOT EXISTS idx_ventas_fecha_anulacion ON ventas(fecha_anulacion) WHERE fecha_anulacion IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_pagos_venta_fecha_pago ON pagos_venta(fecha_pago);
CREATE INDEX IF NOT EXISTS idx_pagos_venta_fecha_anulacion ON pagos_venta(fecha_anulacion) WHERE fecha_anulacion IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_pagos_deuda_fecha_pago ON pagos_deuda(fecha_pago);
CREATE INDEX IF NOT EXISTS idx_pagos_deuda_fecha_anulacion ON pagos_deuda(fecha_anulacion) WHERE fecha_anulacion IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_gastos_caja_fecha_gasto ON gastos_caja(fecha_gasto);
CREATE INDEX IF NOT EXISTS idx_gastos_caja_fecha_anulacion ON gastos_caja(fecha_anulacion) WHERE fecha_anulacion IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_devoluciones_fecha ON devoluciones_venta(fecha_devolucion);
