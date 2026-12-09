import { describe, it, expect, vi } from 'vitest';
import {
    flushLocalQtyBuffer,
    executePendingPutThenFinalize,
    getMinCartItemQuantity,
    applyQuantityToCartItem,
    calculateCartItemSubtotal,
    mergeSyncedServerPayments,
    PENDING_SALES_CHANNEL,
    MSG_EDITING_PING,
    MSG_EDITING_PONG,
    MSG_EDITING_RELEASED,
    probeSameBrowserEditingTab,
    notifyEditingReleasedInSiblingTab,
    getTabInstanceId,
    buildEditPresenceUrl
} from './pendingSaleActions';

describe('pendingSaleActions', () => {
    it('flushLocalQtyBuffer commits valid numeric strings synchronously and ignores empty/invalid entries', () => {
        const cartItems = [
            { product: { id: 101 }, quantity: 2 },
            { product: { id: 102 }, quantity: 3 },
            { product: { id: 103 }, quantity: 1 }
        ];
        const localQtyValues = { 101: '7', 102: '', 103: '0' };
        const updateQuantity = vi.fn();

        const { flushedCartItems, hasChanges } = flushLocalQtyBuffer(cartItems, localQtyValues, updateQuantity);

        expect(hasChanges).toBe(true);
        expect(updateQuantity).toHaveBeenCalledTimes(1);
        expect(updateQuantity).toHaveBeenCalledWith(101, 7);
        expect(flushedCartItems.map(i => i.quantity)).toEqual([7, 3, 1]);
    });

    it('executePendingPutThenFinalize updates cartVersion and broadcasts PUT version strictly before POST /finalizar', async () => {
        const events = [];
        const apiClient = {
            put: vi.fn(async () => {
                events.push('PUT');
                return { data: { id: 42, version: 5 } };
            }),
            post: vi.fn(async () => {
                events.push('POST_FINALIZAR');
                return { data: { id: 42, estado: 'ACTIVA' } };
            })
        };
        const setCartVersion = vi.fn((v) => events.push(`SET_VERSION:${v}`));
        const broadcastPendingUpdate = vi.fn((id, v) => events.push(`BROADCAST:${id}:${v}`));
        const reloadPendingSaleFromServer = vi.fn();

        const res = await executePendingPutThenFinalize({
            apiClient,
            pendingId: 42,
            saleData: { version: 4 },
            timeoutMs: 30000,
            setCartVersion,
            broadcastPendingUpdate,
            reloadPendingSaleFromServer
        });

        expect(res.data.estado).toBe('ACTIVA');
        expect(events).toEqual([
            'PUT',
            'SET_VERSION:5',
            'BROADCAST:42:5',
            'POST_FINALIZAR',
            'BROADCAST:42:null'
        ]);
        expect(reloadPendingSaleFromServer).not.toHaveBeenCalled();
    });

    it('executePendingPutThenFinalize triggers forced reload recovery when PUT succeeds and POST /finalizar fails', async () => {
        const apiClient = {
            put: vi.fn().mockResolvedValueOnce({ data: { id: 42, version: 5 } }),
            post: vi.fn().mockRejectedValueOnce(new Error('finalize failed'))
        };
        const setCartVersion = vi.fn();
        const broadcastPendingUpdate = vi.fn();
        const reloadPendingSaleFromServer = vi.fn().mockResolvedValueOnce(undefined);

        let caught;
        try {
            await executePendingPutThenFinalize({
                apiClient,
                pendingId: 42,
                saleData: { version: 4 },
                timeoutMs: 30000,
                setCartVersion,
                broadcastPendingUpdate,
                reloadPendingSaleFromServer
            });
        } catch (err) {
            caught = err;
        }

        expect(caught).toBeDefined();
        expect(caught.putSucceeded).toBe(true);
        expect(setCartVersion).toHaveBeenCalledWith(5);
        expect(reloadPendingSaleFromServer).toHaveBeenCalledWith(42, {
            silentSuccess: true,
            forceWhileSubmitting: true
        });
    });

    it('executePendingPutThenFinalize marks putSucceeded=false and skips reload when PUT itself fails', async () => {
        const apiClient = {
            put: vi.fn().mockRejectedValueOnce(new Error('version conflict')),
            post: vi.fn()
        };
        const setCartVersion = vi.fn();
        const broadcastPendingUpdate = vi.fn();
        const reloadPendingSaleFromServer = vi.fn();

        let caught;
        try {
            await executePendingPutThenFinalize({
                apiClient,
                pendingId: 42,
                saleData: { version: 4 },
                timeoutMs: 30000,
                setCartVersion,
                broadcastPendingUpdate,
                reloadPendingSaleFromServer
            });
        } catch (err) {
            caught = err;
        }

        expect(caught).toBeDefined();
        expect(caught.putSucceeded).toBe(false);
        expect(apiClient.post).not.toHaveBeenCalled();
        expect(setCartVersion).not.toHaveBeenCalled();
        expect(reloadPendingSaleFromServer).not.toHaveBeenCalled();
    });

    it('calculates minQty, updates subItems[0], computes line subtotal, and clamps flushLocalQtyBuffer for split items', () => {
        const splitItem = {
            product: { id: 968 },
            quantity: 4,
            unitPrice: 100,
            discount: 0,
            subItems: [
                { quantity: 2, discount: 0, reason: '' },
                { quantity: 2, discount: 20, reason: 'Fallado' }
            ]
        };

        expect(getMinCartItemQuantity(splitItem)).toBe(2);
        expect(calculateCartItemSubtotal(splitItem)).toBe(360);

        const grown = applyQuantityToCartItem(splitItem, 6);
        expect(grown.quantity).toBe(6);
        expect(grown.subItems).toEqual([
            { quantity: 4, discount: 0, reason: '' },
            { quantity: 2, discount: 20, reason: 'Fallado' }
        ]);

        const updateQuantity = vi.fn();
        // Below minQty (1 < 2) must NOT commit
        const blocked = flushLocalQtyBuffer([splitItem], { 968: '1' }, updateQuantity);
        expect(blocked.hasChanges).toBe(false);
        expect(updateQuantity).not.toHaveBeenCalled();

        // Valid >= minQty (5 >= 2) commits and syncs subItems[0] inside flushed snapshot
        const committed = flushLocalQtyBuffer([splitItem], { 968: '5' }, updateQuantity);
        expect(committed.hasChanges).toBe(true);
        expect(updateQuantity).toHaveBeenCalledWith(968, 5);
        expect(committed.flushedCartItems[0].subItems[0].quantity).toBe(3);
    });

    it('mergeSyncedServerPayments refreshes server payments, preserves unsaved local payments, and honors local removals', () => {
        const result = mergeSyncedServerPayments({
            currentPayments: [
                { id: 10, methodId: 1, name: 'Efectivo', amount: 100, _internalId: 1 },
                { id: undefined, methodId: 1, name: 'Efectivo', amount: 50, _internalId: 2 }
            ],
            removedPagoIds: [10, 999], // 999 no longer active on server -> pruned
            removedChequeIds: [],
            serverPagos: [
                { id: 10, metodoPagoId: 1, monto: 100, anulado: false },
                { id: 11, metodoPagoId: 1, monto: 250, anulado: false }
            ],
            serverCheques: [
                { id: 70, monto: 300, estado: 'PENDIENTE', fechaCobro: '2099-01-10' }
            ],
            availableMethods: [{ id: 1, descripcion: 'Efectivo' }]
        });

        expect(result.removedPagoIds).toEqual([10]);
        expect(result.payments.map(p => ({ id: p.id, amount: p.amount, isCheque: Boolean(p.isCheque) }))).toEqual([
            { id: 11, amount: 250, isCheque: false },
            { id: 70, amount: 300, isCheque: true },
            { id: undefined, amount: 50, isCheque: false }
        ]);
    });

    it('probeSameBrowserEditingTab detects live sibling editor PONG and ignores dead/mismatched tabs', async () => {
        const responder = new BroadcastChannel(PENDING_SALES_CHANNEL);
        responder.onmessage = (event) => {
            if (event.data?.type === MSG_EDITING_PING && event.data?.ventaId === 42) {
                responder.postMessage({
                    type: MSG_EDITING_PONG,
                    ventaId: 42,
                    probeId: event.data.probeId
                });
            }
        };

        const found = await probeSameBrowserEditingTab(42, 80);
        const notFound = await probeSameBrowserEditingTab(999, 25);
        responder.close();

        expect(found).toBe(true);
        expect(notFound).toBe(false);
    });

    it('notifyEditingReleasedInSiblingTab broadcasts EDITING_RELEASED with numeric ventaId', async () => {
        const received = [];
        const listener = new BroadcastChannel(PENDING_SALES_CHANNEL);
        listener.onmessage = (event) => received.push(event.data);

        notifyEditingReleasedInSiblingTab('42');
        await vi.waitFor(() => {
            expect(received).toContainEqual({ type: MSG_EDITING_RELEASED, ventaId: 42 });
        });
        listener.close();
    });

    it('getTabInstanceId returns a stable per-tab ID and buildEditPresenceUrl appends URL-encoded tabId', () => {
        const first = getTabInstanceId();
        const second = getTabInstanceId();

        expect(first).toBeTruthy();
        expect(second).toBe(first);
        expect(buildEditPresenceUrl(42, 'tab with space')).toBe('/ventas/42/edit-presence?tabId=tab%20with%20space');
    });
});
