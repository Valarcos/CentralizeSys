export const PENDING_SALES_CHANNEL = 'centralizesys-pending-sales';
export const MSG_PENDING_UPDATED = 'PENDING_UPDATED';
export const MSG_EDITING_PING = 'EDITING_PING';
export const MSG_EDITING_PONG = 'EDITING_PONG';
export const MSG_EDITING_RELEASED = 'EDITING_RELEASED';

export const PENDING_UPDATE_KIND_PAYMENT = 'PAYMENT';
export const PENDING_UPDATE_KIND_CART_OR_STATUS = 'CART_OR_STATUS';

let runtimeTabId = null;

/**
 * Returns a per-tab runtime identifier unique across all browser tabs (including duplicated tabs),
 * shared across SPA routes inside the same live tab so each open editor manages its own server slot.
 */
export function getTabInstanceId() {
    if (!runtimeTabId) {
        runtimeTabId = (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function')
            ? crypto.randomUUID()
            : `tab-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
    }
    return runtimeTabId;
}

export function buildEditPresenceUrl(ventaId, tabId = getTabInstanceId()) {
    return `/ventas/${ventaId}/edit-presence?tabId=${encodeURIComponent(tabId)}`;
}

/**
 * Probes live tabs in the same browser via BroadcastChannel to detect whether
 * the pending sale is already open for editing in another tab.
 */
export function probeSameBrowserEditingTab(ventaId, timeoutMs = 60) {
    if (typeof BroadcastChannel === 'undefined' || !ventaId) {
        return Promise.resolve(false);
    }
    const targetId = Number(ventaId);
    const probeId = `${Date.now()}-${Math.random().toString(36).slice(2)}`;
    return new Promise((resolve) => {
        let settled = false;
        let channel;
        let timerId;
        const finish = (result) => {
            if (settled) return;
            settled = true;
            if (timerId) clearTimeout(timerId);
            if (channel) {
                try { channel.close(); } catch { /* ignore */ }
            }
            resolve(result);
        };
        try {
            channel = new BroadcastChannel(PENDING_SALES_CHANNEL);
            channel.onmessage = (event) => {
                const data = event?.data;
                if (
                    data?.type === MSG_EDITING_PONG
                    && Number(data.ventaId) === targetId
                    && data.probeId === probeId
                ) {
                    finish(true);
                }
            };
            timerId = setTimeout(() => finish(false), timeoutMs);
            channel.postMessage({ type: MSG_EDITING_PING, ventaId: targetId, probeId });
        } catch {
            finish(false);
        }
    });
}

/**
 * Notifies any sibling editor tab in the same browser that this tab released
 * server edit presence so a still-open tab can re-claim presence immediately.
 */
export function notifyEditingReleasedInSiblingTab(ventaId) {
    if (typeof BroadcastChannel === 'undefined' || !ventaId) return;
    let channel;
    try {
        channel = new BroadcastChannel(PENDING_SALES_CHANNEL);
        channel.postMessage({ type: MSG_EDITING_RELEASED, ventaId: Number(ventaId) });
    } catch {
        // ignore BroadcastChannel failures on restricted origins
    } finally {
        if (channel) {
            try { channel.close(); } catch { /* ignore */ }
        }
    }
}

function getCustomizedSubItemsQty(subItems) {
    if (!Array.isArray(subItems) || subItems.length <= 1) {
        return 0;
    }
    return subItems
        .slice(1)
        .reduce((acc, sub) => acc + (Number(sub?.quantity) || 0), 0);
}

/**
 * Minimum valid inline cart quantity for an item.
 * When custom subItems (index >= 1) exist, inline edits cannot shrink below their sum.
 */
export function getMinCartItemQuantity(item) {
    if (!item?.subItems || item.subItems.length <= 1) {
        return 1;
    }
    return Math.max(1, getCustomizedSubItemsQty(item.subItems));
}

/**
 * Returns an updated copy of a cart item with `newQuantity`, adjusting subItems[0]
 * cleanly when price-variant subItems exist.
 */
export function applyQuantityToCartItem(item, newQuantity) {
    if (!item?.subItems || item.subItems.length === 0) {
        return { ...item, quantity: newQuantity };
    }
    const updatedBaseQty = Math.max(0, newQuantity - getCustomizedSubItemsQty(item.subItems));
    return {
        ...item,
        quantity: newQuantity,
        subItems: [
            { ...item.subItems[0], quantity: updatedBaseQty },
            ...item.subItems.slice(1)
        ]
    };
}

/**
 * Calculates the line subtotal for a single cart item (respecting subItems if present).
 */
export function calculateCartItemSubtotal(item) {
    if (!item) return 0;
    const unitPrice = Number(item.unitPrice) || 0;
    if (item.subItems && item.subItems.length > 0) {
        return item.subItems.reduce((acc, sub) => {
            const finalUnitPrice = Math.max(0, unitPrice - (Number(sub?.discount) || 0));
            return acc + (finalUnitPrice * (Number(sub?.quantity) || 0));
        }, 0);
    }
    const finalUnitPrice = Math.max(0, unitPrice - (Number(item.discount) || 0));
    return finalUnitPrice * (Number(item.quantity) || 0);
}

/**
 * Synchronously commits any valid un-blurred quantity strings from localQtyValues
 * and returns the resulting cart snapshot so callers never read stale closures.
 */
export function flushLocalQtyBuffer(cartItems, localQtyValues, updateQuantity) {
    let hasChanges = false;
    const flushedCartItems = cartItems.map(item => {
        const raw = localQtyValues[item.product.id];
        if (raw !== undefined) {
            const parsed = parseInt(raw, 10);
            const minQty = getMinCartItemQuantity(item);
            if (!Number.isNaN(parsed) && parsed >= minQty) {
                updateQuantity(item.product.id, parsed);
                hasChanges = true;
                return applyQuantityToCartItem(item, parsed);
            }
        }
        return item;
    });
    return { flushedCartItems, hasChanges };
}

/**
 * Maps server active payments and pending cheques into client payment-stack items.
 */
export function mapServerPaymentsAndCheques(pagos, cheques, availableMethods) {
    const activePagos = Array.isArray(pagos) ? pagos.filter(p => !p.anulado) : [];
    const activeCheques = Array.isArray(cheques) ? cheques.filter(c => c.estado === 'PENDIENTE') : [];

    const mappedPayments = activePagos.map(p => {
        const method = (availableMethods || []).find(m => m.id === p.metodoPagoId);
        const baseName = method ? method.descripcion : 'Pago Registrado';
        const matchedCheque = (cheques || []).find(c => c.pagoVentaId === p.id);
        const displayName = matchedCheque ? `Cheque (Cobrado: ${baseName})` : baseName;
        return {
            id: p.id,
            methodId: p.metodoPagoId,
            name: displayName,
            isCashedCheque: Boolean(matchedCheque),
            chequeId: matchedCheque ? matchedCheque.id : null,
            amount: p.monto,
            _internalId: Date.now() + Math.random() + p.id
        };
    });

    const mappedCheques = activeCheques.map(c => ({
        id: c.id,
        isCheque: true,
        name: 'Cheque a Cobrar',
        amount: c.monto,
        fechaCobro: c.fechaCobro,
        _internalId: Date.now() + Math.random() + c.id
    }));

    return [...mappedPayments, ...mappedCheques];
}

/**
 * Replaces persisted server payment/cheque rows while preserving unsaved local payments (`!id`)
 * and pruning removed IDs that are no longer active on the server.
 */
export function mergeSyncedServerPayments({
    currentPayments,
    removedPagoIds,
    removedChequeIds,
    serverPagos,
    serverCheques,
    availableMethods
}) {
    const serverEntries = mapServerPaymentsAndCheques(serverPagos, serverCheques, availableMethods);
    const activeServerPagoIds = new Set(serverEntries.filter(e => !e.isCheque).map(e => e.id));
    const activeServerChequeIds = new Set(serverEntries.filter(e => e.isCheque).map(e => e.id));

    const nextRemovedPagoIds = (removedPagoIds || []).filter(id => activeServerPagoIds.has(id));
    const nextRemovedChequeIds = (removedChequeIds || []).filter(id => activeServerChequeIds.has(id));

    const removedPagoSet = new Set(nextRemovedPagoIds);
    const removedChequeSet = new Set(nextRemovedChequeIds);

    const visibleServerEntries = serverEntries.filter(e =>
        e.isCheque ? !removedChequeSet.has(e.id) : !removedPagoSet.has(e.id)
    );
    const unsavedLocalPayments = (currentPayments || []).filter(p => !p.id);

    return {
        payments: [...visibleServerEntries, ...unsavedLocalPayments],
        removedPagoIds: nextRemovedPagoIds,
        removedChequeIds: nextRemovedChequeIds
    };
}

/**
 * Runs the two-step PUT /ventas/:id -> POST /ventas/:id/finalizar flow while syncing
 * cartVersion immediately after PUT succeeds and triggering reloadPendingSaleFromServer
 * if /finalizar fails afterwards. Errors carry `err.putSucceeded` for caller recovery.
 */
export async function executePendingPutThenFinalize({
    apiClient,
    pendingId,
    saleData,
    timeoutMs,
    setCartVersion,
    broadcastPendingUpdate,
    reloadPendingSaleFromServer
}) {
    let putSucceeded = false;
    try {
        const putRes = await apiClient.put(`/ventas/${pendingId}`, saleData, {
            silent: true,
            timeout: timeoutMs
        });
        putSucceeded = true;
        if (putRes.data?.version !== undefined) {
            setCartVersion(putRes.data.version);
        }
        broadcastPendingUpdate(pendingId, putRes.data?.version ?? null);

        const response = await apiClient.post(`/ventas/${pendingId}/finalizar`, null, {
            silent: true,
            timeout: timeoutMs
        });
        broadcastPendingUpdate(pendingId, null);
        return response;
    } catch (error) {
        if (putSucceeded) {
            await reloadPendingSaleFromServer(pendingId, {
                silentSuccess: true,
                forceWhileSubmitting: true
            });
        }
        if (error && typeof error === 'object') {
            error.putSucceeded = putSucceeded;
        }
        throw error;
    }
}
