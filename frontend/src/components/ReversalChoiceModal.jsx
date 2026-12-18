import { useRef } from 'react';
import { formatCurrency } from '../utils/format';
import { PAYMENT_COMPLETE_EPSILON, REEMBOLSO_EFECTIVO, REEMBOLSO_SALDO } from '../utils/uiGuards';
import './PremiumModal.css';

export default function ReversalChoiceModal({
    isOpen,
    title = 'Confirmar Anulación',
    clientName = 'Consumidor Final',
    totalAmount = 0,
    liquidPaid = 0,
    hasRegisteredClient = false,
    onConfirm,
    onCancel,
    isSubmitting = false,
    warningNote = null
}) {
    const localLockRef = useRef(false);
    if (!isOpen) return null;

    const requiresMoneyChoice = Number(liquidPaid) > PAYMENT_COMPLETE_EPSILON;

    const triggerConfirm = async (tipoReembolso) => {
        if (localLockRef.current || isSubmitting) return;
        localLockRef.current = true;
        try {
            await onConfirm(tipoReembolso);
        } finally {
            localLockRef.current = false;
        }
    };

    return (
        <div className="modal-overlay">
            <div className="modal-content premium-modal-content pm-sm">
                <div className="pm-header pm-header-warning">
                    <h2>⚠️ {title}</h2>
                </div>
                <div className="pm-body" style={{ display: 'flex', flexDirection: 'column', gap: '0.75rem' }}>
                    <div className="pm-info-box" style={{ marginBottom: 0 }}>
                        <div><strong>Cliente:</strong> {clientName}</div>
                        <div><strong>Total operación:</strong> {formatCurrency(totalAmount)}</div>
                        {requiresMoneyChoice && (
                            <div style={{ color: '#b91c1c', fontWeight: 'bold', marginTop: '0.25rem' }}>
                                Dinero abonado a devolver/acreditar: {formatCurrency(liquidPaid)}
                            </div>
                        )}
                    </div>

                    <p style={{ margin: 0 }}>
                        {warningNote || (requiresMoneyChoice
                            ? 'Esta operación ya tiene pagos registrados. El stock será devuelto y la deuda pendiente (si hubiera) quedará cancelada. ¿Cómo desea resolver el dinero ya abonado?'
                            : 'El stock reservado será devuelto al inventario y cualquier deuda o cheque pendiente quedará anulado. Esta acción no se puede deshacer.')}
                    </p>

                    {requiresMoneyChoice && !hasRegisteredClient && (
                        <div className="pm-warning-banner" style={{ marginBottom: 0 }}>
                            <span className="pm-banner-icon">⚠️</span>
                            <span>Operación sin cliente registrado asociado: no es posible convertir a Saldo a Favor; debe reembolsar el dinero hoy.</span>
                        </div>
                    )}
                </div>

                <div className="pm-footer" style={{ flexWrap: 'wrap', gap: '0.5rem' }}>
                    <button className="pm-btn-cancel" onClick={onCancel} disabled={isSubmitting}>
                        Volver
                    </button>
                    {requiresMoneyChoice ? (
                        <>
                            <button
                                className="pm-btn-danger"
                                onClick={() => triggerConfirm(REEMBOLSO_EFECTIVO)}
                                disabled={isSubmitting}
                                title="Registra un egreso de caja en la fecha de hoy sin alterar días pasados"
                            >
                                {isSubmitting ? 'Procesando...' : `💵 Reembolsar Dinero Hoy (${formatCurrency(liquidPaid)})`}
                            </button>
                            <button
                                className="pm-btn-confirm"
                                onClick={() => triggerConfirm(REEMBOLSO_SALDO)}
                                disabled={isSubmitting || !hasRegisteredClient}
                                title={!hasRegisteredClient ? 'Requiere cliente registrado para acreditar Saldo a Favor' : 'Acredita Saldo a Favor al cliente sin retirar dinero de caja'}
                            >
                                {isSubmitting ? 'Procesando...' : `🎟️ Convertir a Saldo (${formatCurrency(liquidPaid)})`}
                            </button>
                        </>
                    ) : (
                        <button
                            className="pm-btn-danger"
                            onClick={() => triggerConfirm(null)}
                            disabled={isSubmitting}
                        >
                            {isSubmitting ? 'Procesando...' : 'Confirmar Anulación'}
                        </button>
                    )}
                </div>
            </div>
        </div>
    );
}
