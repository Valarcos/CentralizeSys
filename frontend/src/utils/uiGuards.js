/**
 * Universal UI Guard: checks whether the user is actively interacting with any
 * modal dialog or if the page/document is currently hidden from view.
 * Standardizes background polling and auto-revalidation guards without per-modal state tracking.
 * @returns {boolean} true if any modal overlay is mounted or if the document is hidden.
 */
// TODO(EPIC): Purge CONSUMIDOR_FINAL concept/ID (999) system-wide — users never handle anonymous Consumidor Final clients and always require a client name
export const CONSUMIDOR_FINAL_ID = 999;
export const PAYMENT_COMPLETE_EPSILON = 0.001;
export const REEMBOLSO_EFECTIVO = 'EFECTIVO';
export const REEMBOLSO_SALDO = 'SALDO';
export const SUPERVISOR_ROLES = ['ADMIN', 'OWNER'];
export const INTERNAL_PAYMENT_ACRONYMS = ['DEVOLUCION', 'AJUSTE'];
export const ACRONIMO_SALDO = 'SALDO';

export const isSupervisorRole = () =>
    SUPERVISOR_ROLES.includes(localStorage.getItem('userRole'));

export const isRegisteredClientId = (clientId) =>
    Boolean(clientId && clientId !== CONSUMIDOR_FINAL_ID);

export const isSelectablePaymentMethod = (method) =>
    method?.activo !== false
    && !INTERNAL_PAYMENT_ACRONYMS.includes((method?.acronimo || '').toUpperCase());

export const isUserInteracting = () => {
    if (typeof document === 'undefined') return false;
    const hasOpenModal = Boolean(document.querySelector('.modal-overlay'));
    return hasOpenModal || document.hidden;
};
