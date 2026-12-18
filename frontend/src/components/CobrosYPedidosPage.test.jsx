import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import CobrosYPedidosPage from '../pages/CobrosYPedidosPage';
import api from '../services/api';
import { buildEditPresenceUrl } from '../utils/pendingSaleActions';

vi.mock('../services/api', () => ({
    default: {
        get: vi.fn(),
        post: vi.fn(),
        put: vi.fn(),
        delete: vi.fn()
    }
}));

vi.mock('react-hot-toast', () => {
    const toastFn = vi.fn();
    toastFn.success = vi.fn();
    toastFn.error = vi.fn();
    toastFn.loading = vi.fn();
    toastFn.dismiss = vi.fn();
    return { default: toastFn };
});

vi.mock('../services/receiptService', () => ({
    printDeudaReceipt: vi.fn(),
    printPendingReceipt: vi.fn(),
    printVentaReceipt: vi.fn()
}));

const pendingOrderItem = {
    tipo: 'PEDIDO',
    id_referencia: 634,
    venta_id: 634,
    cliente_id: 1,
    cliente_nombre: 'ADA',
    fecha_creacion: '2026-11-10T20:40:00',
    monto_total: 130800,
    monto_pagado: 130800,
    saldo_restante: 0,
    has_cheque: true
};

const renderPage = () => {
    const router = createMemoryRouter(
        [
            { path: '/', element: <CobrosYPedidosPage /> },
            { path: '/ventas', element: <div data-testid="ventas-editor-route">Venta Editor</div> }
        ],
        { initialEntries: ['/'] }
    );
    return render(<RouterProvider router={router} />);
};

const setupDefaultMocks = ({ cheques = [], pagos = [] } = {}) => {
    api.get.mockImplementation((url) => {
        if (url === '/cobros-y-pedidos') return Promise.resolve({ data: [pendingOrderItem] });
        if (url === '/ventas/metodos-pago') {
            return Promise.resolve({
                data: [
                    { id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true },
                    { id: 2, descripcion: 'Transferencia L. E.', acronimo: 'TBLE', activo: true },
                    { id: 5, descripcion: 'Cheque', acronimo: 'CHQ', activo: true }
                ]
            });
        }
        if (url === '/ventas/634/pagos') return Promise.resolve({ data: pagos });
        if (url === '/alertas/cheques/venta/634') return Promise.resolve({ data: cheques });
        return Promise.resolve({ data: [] });
    });
};

const getChequeRowMethodSelect = () => {
    const chequesSection = screen.getByText('💳 Cheques Asociados:').closest('.cheques-list');
    return within(chequesSection).getByDisplayValue('Seleccione Método...');
};

describe('CobrosYPedidosPage - PAGO Modal Cheque Undo Batching', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.setItem('userRole', 'ADMIN');
    });

    it('queues Deshacer Cobro and cancels all changes cleanly when Cancelar is clicked', async () => {
        setupDefaultMocks({
            cheques: [
                { id: 81, monto: 30800, fechaCobro: '2026-11-10', estado: 'COBRADO', metodoPagoNombre: 'Transferencia L. E.', pagoVentaId: 1118 }
            ],
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T20:40:30', anulado: false }
            ]
        });

        renderPage();

        const pagoBtn = await screen.findByRole('button', { name: /Pago/i });
        fireEvent.click(pagoBtn);

        const undoBtn = await screen.findByRole('button', { name: /Deshacer/i });
        expect(screen.getByText('Cobro Cheque')).toBeInTheDocument();

        // Confirmar button starts disabled when no changes queued
        const confirmModalBtn = screen.getByRole('button', { name: 'Confirmar' });
        expect(confirmModalBtn).toBeDisabled();

        // Click Deshacer -> opens ConfirmationModal instead of firing API immediately
        fireEvent.click(undoBtn);
        expect(api.post).not.toHaveBeenCalled();

        // Accept confirmation modal -> queues locally and updates optimistic state
        fireEvent.click(screen.getByRole('button', { name: 'Deshacer Cobro' }));
        expect(api.post).not.toHaveBeenCalled();
        expect(screen.getByText('PENDIENTE')).toBeInTheDocument();
        expect(screen.queryByText('Cobro Cheque')).not.toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Confirmar' })).toBeEnabled();

        // Press Cancelar on the PAGO modal -> must discard without backend mutation
        fireEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
        expect(api.post).not.toHaveBeenCalled();
    });

    it('executes POST /cancelar-cobro only when Confirmar is pressed in PAGO modal', async () => {
        setupDefaultMocks({
            cheques: [
                { id: 81, monto: 30800, fechaCobro: '2026-11-10', estado: 'COBRADO', metodoPagoNombre: 'Transferencia L. E.', pagoVentaId: 1118 }
            ],
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T20:40:30', anulado: false }
            ]
        });
        api.post.mockResolvedValue({});

        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /Pago/i }));
        fireEvent.click(await screen.findByRole('button', { name: /Deshacer/i }));
        fireEvent.click(screen.getByRole('button', { name: 'Deshacer Cobro' }));

        expect(api.post).not.toHaveBeenCalled();

        fireEvent.click(screen.getByRole('button', { name: 'Confirmar' }));

        await waitFor(() =>
            expect(api.post).toHaveBeenCalledWith('/alertas/cheques/81/cancelar-cobro')
        );
    });

    it('cancels out queued Cobrar + Deshacer locally without calling backend when confirmed/nothing else queued', async () => {
        setupDefaultMocks({
            cheques: [
                { id: 90, monto: 20000, fechaCobro: '2026-11-10', estado: 'PENDIENTE' }
            ]
        });

        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /Pago/i }));
        await screen.findByText('PENDIENTE');

        // Select method inside Cheques Asociados and queue Cobrar locally
        fireEvent.change(getChequeRowMethodSelect(), { target: { value: '1' } });
        fireEvent.click(screen.getByRole('button', { name: /Cobrar/i }));

        expect(screen.getByText('COBRADO')).toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Confirmar' })).toBeEnabled();

        // Undo the queued local Cobrar before confirming
        fireEvent.click(screen.getByRole('button', { name: /Deshacer/i }));
        fireEvent.click(screen.getByRole('button', { name: 'Deshacer Cobro' }));

        expect(screen.getByText('PENDIENTE')).toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Confirmar' })).toBeDisabled();
        expect(api.post).not.toHaveBeenCalled();
    });

    it('runs cancelar-cobro before cobro when a COBRADO cheque is undone and re-cashed in the same batch', async () => {
        const callOrder = [];
        setupDefaultMocks({
            cheques: [
                { id: 81, monto: 30800, fechaCobro: '2026-11-10', estado: 'COBRADO', metodoPagoNombre: 'Transferencia L. E.', pagoVentaId: 1118 }
            ],
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T20:40:30', anulado: false }
            ]
        });
        api.post.mockImplementation((url) => {
            callOrder.push(url);
            return Promise.resolve({});
        });

        renderPage();

        fireEvent.click(await screen.findByRole('button', { name: /Pago/i }));
        fireEvent.click(await screen.findByRole('button', { name: /Deshacer/i }));
        fireEvent.click(screen.getByRole('button', { name: 'Deshacer Cobro' }));

        fireEvent.change(getChequeRowMethodSelect(), { target: { value: '1' } });
        fireEvent.click(screen.getByRole('button', { name: /Cobrar/i }));

        fireEvent.click(screen.getByRole('button', { name: 'Confirmar' }));

        await waitFor(() => expect(callOrder).toEqual([
            '/alertas/cheques/81/cancelar-cobro',
            '/alertas/cheques/81/cobrar'
        ]));
        expect(api.post).toHaveBeenNthCalledWith(
            2,
            '/alertas/cheques/81/cobrar',
            null,
            { params: { metodoPagoId: 1 } }
        );
    });
});

describe('CobrosYPedidosPage - BroadcastChannel PENDING_UPDATED notifications', () => {
    let listenerChannel;
    let receivedMessages;

    const setupPendingOrderGetMocks = () => {
        api.get.mockImplementation((url) => {
            if (url === '/cobros-y-pedidos') {
                return Promise.resolve({ data: [{ ...pendingOrderItem, estado: 'PENDIENTE' }] });
            }
            if (url === '/ventas/metodos-pago') {
                return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            }
            return Promise.resolve({ data: [] });
        });
    };

    const setupPendingOrderActionMocks = () => {
        setupPendingOrderGetMocks();
        api.post.mockResolvedValueOnce({});
    };

    // Initial load + at least one refresh after a failed action proves the list was re-synced
    const countListFetches = () => api.get.mock.calls.filter(([url]) => url === '/cobros-y-pedidos').length;

    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.setItem('userRole', 'ADMIN');
        expect(typeof BroadcastChannel).toBe('function');
        receivedMessages = [];
        listenerChannel = new BroadcastChannel('centralizesys-pending-sales');
        listenerChannel.onmessage = (event) => receivedMessages.push(event.data);
    });

    afterEach(() => {
        if (listenerChannel) listenerChannel.close();
    });

    it('broadcasts PENDING_UPDATED when handleRegisterPayment succeeds', async () => {
        setupDefaultMocks({
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T20:40:30', anulado: false }
            ]
        });
        api.delete.mockResolvedValueOnce({});

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Pago$/i }));

        fireEvent.click(await screen.findByRole('button', { name: 'Anular' }));
        fireEvent.click(screen.getByRole('button', { name: 'Eliminar Pago' }));
        fireEvent.click(screen.getByRole('button', { name: 'Confirmar' }));

        await waitFor(() => expect(api.delete).toHaveBeenCalledWith('/ventas/634/pagos/1118'));
        await waitFor(() =>
            expect(receivedMessages).toContainEqual({ type: 'PENDING_UPDATED', ventaId: 634, kind: 'PAYMENT' })
        );
    });

    it('broadcasts PENDING_UPDATED on handleRegisterPayment partial-step failure', async () => {
        setupDefaultMocks({
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T20:40:30', anulado: false }
            ],
            cheques: [
                { id: 81, monto: 50000, fechaCobro: '2099-11-20', estado: 'PENDIENTE' }
            ]
        });
        api.delete.mockResolvedValueOnce({});
        api.post.mockRejectedValueOnce(new Error('step 4 failed'));

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Pago$/i }));

        // Step 1 succeeds (delete payment 1118 in Historial de Pagos), Step 4 fails (cobrar cheque 81)
        const anularBtns = await screen.findAllByRole('button', { name: 'Anular' });
        fireEvent.click(anularBtns[0]);
        fireEvent.click(screen.getByRole('button', { name: 'Eliminar Pago' }));

        fireEvent.change(getChequeRowMethodSelect(), { target: { value: '1' } });
        fireEvent.click(screen.getByRole('button', { name: /Cobrar/i }));

        fireEvent.click(screen.getByRole('button', { name: 'Confirmar' }));

        await waitFor(() => expect(api.delete).toHaveBeenCalledWith('/ventas/634/pagos/1118'));
        await waitFor(() =>
            expect(receivedMessages).toContainEqual({ type: 'PENDING_UPDATED', ventaId: 634, kind: 'PAYMENT' })
        );
    });

    it('broadcasts PENDING_UPDATED when finalizing a pending order', async () => {
        setupPendingOrderActionMocks();

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Finalizar/i }));
        fireEvent.click(await screen.findByRole('button', { name: 'Confirmar Venta' }));

        await waitFor(() => expect(api.post).toHaveBeenCalledWith('/ventas/634/finalizar', null, { silent: true }));
        await waitFor(() =>
            expect(receivedMessages).toContainEqual({ type: 'PENDING_UPDATED', ventaId: 634, kind: 'CART_OR_STATUS' })
        );
    });

    it('broadcasts PENDING_UPDATED when cancelling a pending order', async () => {
        setupPendingOrderActionMocks();

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Cancelar/i }));
        fireEvent.click(await screen.findByRole('button', { name: 'Confirmar Anulación' }));

        await waitFor(() => expect(api.post).toHaveBeenCalledWith('/ventas/634/cancelar', {}));
        await waitFor(() =>
            expect(receivedMessages).toContainEqual({ type: 'PENDING_UPDATED', ventaId: 634, kind: 'CART_OR_STATUS' })
        );
    });

    it('broadcasts PENDING_UPDATED from CobrarChequesModal onSuccess for a CHEQUE row', async () => {
        const chequeRowItem = {
            tipo: 'CHEQUE',
            id_referencia: 82,
            venta_id: 634,
            cliente_id: 1,
            cliente_nombre: 'ADA',
            fecha_creacion: '2026-11-10T20:40:00',
            monto_total: 100000,
            monto_pagado: 0,
            saldo_restante: 100000,
            has_cheque: true
        };
        api.get.mockImplementation((url) => {
            if (url === '/cobros-y-pedidos') return Promise.resolve({ data: [chequeRowItem] });
            if (url === '/ventas/metodos-pago') {
                return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            }
            if (url === '/alertas/cheques/venta/634') {
                return Promise.resolve({
                    data: [{ id: 82, monto: 100000, fechaCobro: '2099-11-20', estado: 'PENDIENTE' }]
                });
            }
            return Promise.resolve({ data: [] });
        });
        api.post.mockResolvedValueOnce({});

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Pago$/i }));

        const methodSelect = await screen.findByLabelText(/Método de pago para cuota del/i);
        fireEvent.change(methodSelect, { target: { value: '1' } });
        fireEvent.click(screen.getByRole('button', { name: /Cobrar cuota de \$100000\.00/i }));

        await waitFor(() =>
            expect(api.post).toHaveBeenCalledWith('/alertas/cheques/82/cobrar', null, { params: { metodoPagoId: '1' } })
        );
        await waitFor(() =>
            expect(receivedMessages).toContainEqual({ type: 'PENDING_UPDATED', ventaId: 634, kind: 'PAYMENT' })
        );
    });

    it('keeps FinalizeConfirmationModal open with inline error banner and skips broadcast on finalize failure', async () => {
        setupPendingOrderGetMocks();
        api.post.mockRejectedValueOnce({
            response: { status: 400, data: { message: 'El pedido no cubre el pago mínimo.' } }
        });

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Finalizar/i }));
        fireEvent.click(await screen.findByRole('button', { name: 'Confirmar Venta' }));

        await waitFor(() =>
            expect(screen.getByRole('alert')).toHaveTextContent('El pedido no cubre el pago mínimo.')
        );
        expect(api.post).toHaveBeenCalledWith('/ventas/634/finalizar', null, { silent: true });
        await waitFor(() => expect(screen.getByRole('button', { name: 'Confirmar Venta' })).not.toBeDisabled());
        expect(receivedMessages).toEqual([]);
        expect(countListFetches()).toBeGreaterThanOrEqual(2);
    });

    it('closes cancel modal, refreshes items, and skips broadcast when confirmCancelPedido fails', async () => {
        setupPendingOrderGetMocks();
        api.post.mockRejectedValueOnce({
            response: { status: 409, data: { message: 'El pedido ya fue modificado.' } }
        });

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Cancelar/i }));
        fireEvent.click(await screen.findByRole('button', { name: 'Confirmar Anulación' }));

        await waitFor(() =>
            expect(screen.queryByRole('button', { name: 'Confirmar Anulación' })).not.toBeInTheDocument()
        );
        expect(api.post).toHaveBeenCalledWith('/ventas/634/cancelar', {});
        expect(receivedMessages).toEqual([]);
        expect(countListFetches()).toBeGreaterThanOrEqual(2);
    });

    it('sends explicit tipoReembolso from ReversalChoiceModal when cancelling a paid pending order', async () => {
        api.get.mockImplementation((url) => {
            if (url === '/cobros-y-pedidos') {
                return Promise.resolve({ data: [{ ...pendingOrderItem, estado: 'PENDIENTE', liquid_pagado: 50000 }] });
            }
            if (url === '/ventas/metodos-pago') {
                return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            }
            return Promise.resolve({ data: [] });
        });
        api.post.mockResolvedValueOnce({});

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Cancelar/i }));
        fireEvent.click(await screen.findByRole('button', { name: /Convertir a Saldo/i }));

        await waitFor(() => expect(api.post).toHaveBeenCalledWith('/ventas/634/cancelar', { tipoReembolso: 'SALDO' }));
    });

    it('Pattern A: disables Cancelar on paid pending order when userRole is EMPLEADO', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');
        setupPendingOrderGetMocks();

        renderPage();
        const cancelBtn = await screen.findByRole('button', { name: /Cancelar/i });
        expect(cancelBtn).toBeDisabled();
        expect(cancelBtn).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));
    });

    it('Pattern A: disables prior-day payment Anular and prior-day COBRADO cheque Deshacer/Anular inside PAGO modal for EMPLEADO', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');
        setupDefaultMocks({
            cheques: [
                {
                    id: 81,
                    monto: 30800,
                    fechaCobro: '2026-11-10',
                    fechaPagoCobro: '2026-11-10T15:00:00',
                    estado: 'COBRADO',
                    metodoPagoNombre: 'Efectivo',
                    pagoVentaId: 1118
                }
            ],
            pagos: [
                { id: 1118, monto: 30800, metodo_pago_id: 2, fecha_pago: '2026-11-10T15:00:00', anulado: false },
                { id: 1119, monto: 10000, metodo_pago_id: 1, fecha_pago: '2026-11-10T16:00:00', anulado: false }
            ]
        });

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Pago$/i }));

        const undoBtn = await screen.findByRole('button', { name: /Deshacer/i });
        expect(undoBtn).toBeDisabled();
        expect(undoBtn).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));

        const anularBtns = screen.getAllByRole('button', { name: 'Anular' });
        expect(anularBtns).toHaveLength(3);
        // [0] is cheque-linked payment, [1] is prior-day regular payment, [2] is prior-day COBRADO cheque
        expect(anularBtns[0]).toBeDisabled();
        expect(anularBtns[1]).toBeDisabled();
        expect(anularBtns[1]).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));
        expect(anularBtns[2]).toBeDisabled();
        expect(anularBtns[2]).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));
    });

    it('shows soft edit-presence warning modal when another user is editing and claims presence on override', async () => {
        api.get.mockImplementation((url) => {
            if (url === '/cobros-y-pedidos') return Promise.resolve({ data: [{ ...pendingOrderItem, estado: 'PENDIENTE' }] });
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            if (url === '/ventas/634') return Promise.resolve({ data: { id: 634, estado: 'PENDIENTE', items: [] } });
            if (url === '/ventas/634/pagos') return Promise.resolve({ data: [] });
            if (url === '/alertas/cheques/venta/634') return Promise.resolve({ data: [] });
            if (url === '/ventas/634/edit-presence') {
                return Promise.resolve({
                    data: { activeByOther: true, userId: 9, userNombre: 'Marta', since: '2026-12-08T10:15:30' }
                });
            }
            return Promise.resolve({ data: [] });
        });
        api.put.mockResolvedValueOnce({});

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Editar/i }));

        expect(await screen.findByText(/⚠️ Pedido en Edición/i)).toBeInTheDocument();
        expect(screen.getByText(/El usuario Marta abrió este pedido para editar/i)).toBeInTheDocument();
        expect(api.put).not.toHaveBeenCalled();

        fireEvent.click(screen.getByRole('button', { name: 'Abrir de todos modos' }));
        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(buildEditPresenceUrl(634), null, { silent: true })
        );
        expect(await screen.findByTestId('ventas-editor-route')).toBeInTheDocument();
    });

    it('warns same user when sale is already open in a sibling browser tab via BroadcastChannel ping', async () => {
        api.get.mockImplementation((url) => {
            if (url === '/cobros-y-pedidos') return Promise.resolve({ data: [{ ...pendingOrderItem, estado: 'PENDIENTE' }] });
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            if (url === '/ventas/634') return Promise.resolve({ data: { id: 634, estado: 'PENDIENTE', items: [] } });
            if (url === '/ventas/634/pagos') return Promise.resolve({ data: [] });
            if (url === '/alertas/cheques/venta/634') return Promise.resolve({ data: [] });
            if (url === '/ventas/634/edit-presence') return Promise.resolve({ data: { activeByOther: false } });
            return Promise.resolve({ data: [] });
        });
        api.put.mockResolvedValueOnce({});

        listenerChannel.onmessage = (event) => {
            if (event.data?.type === 'EDITING_PING' && event.data?.ventaId === 634) {
                listenerChannel.postMessage({
                    type: 'EDITING_PONG',
                    ventaId: 634,
                    probeId: event.data.probeId
                });
            }
        };

        renderPage();
        fireEvent.click(await screen.findByRole('button', { name: /Editar/i }));

        expect(await screen.findByText(/⚠️ Pedido en Edición/i)).toBeInTheDocument();
        expect(screen.getByText(/Ya tiene este pedido abierto para editar en otra pestaña de este navegador/i)).toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
        expect(api.put).not.toHaveBeenCalled();

        fireEvent.click(screen.getByRole('button', { name: /Editar/i }));
        fireEvent.click(await screen.findByRole('button', { name: 'Abrir de todos modos' }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(buildEditPresenceUrl(634), null, { silent: true })
        );
        expect(await screen.findByTestId('ventas-editor-route')).toBeInTheDocument();
    });
});
