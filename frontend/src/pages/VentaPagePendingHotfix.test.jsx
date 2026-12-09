import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import { createMemoryRouter, RouterProvider, Outlet } from 'react-router-dom';
import VentaPage from './VentaPage';
import api from '../services/api';
import toast from 'react-hot-toast';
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
    printVentaOrDeudaReceipt: vi.fn()
}));

const defaultPaymentMethods = [
    { id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }
];

const defaultClients = [
    { id: 10, nombre: 'Juan Perez', activo: true, saldoAFavor: 0 }
];

const defaultProducts = [
    {
        id: 101,
        codigo: 'P-101',
        descripcion: 'Producto Test',
        precioCosto: 50,
        precioMinorista: 100,
        precioMayorista: 80,
        cantidadStock: 20,
        activo: true
    }
];

function buildPendingSale(overrides = {}) {
    return {
        id: 42,
        clienteId: 10,
        clienteNombre: 'Juan Perez',
        tipoVenta: 'MINORISTA',
        version: 2,
        estado: 'PENDIENTE',
        descuentoGlobal: 0,
        recargoGlobal: 0,
        totalVenta: 200,
        items: [
            {
                id: 1,
                productoId: 101,
                productoCodigo: 'P-101',
                productoNombre: 'Producto Test',
                cantidad: 2,
                precioLista: 100,
                precioUnitario: 100,
                descuentoValor: 0
            }
        ],
        pagos: [],
        cheques: [],
        ...overrides
    };
}

function setupGetMocks({ serverSale = buildPendingSale({ version: 2 }) } = {}) {
    api.get.mockImplementation((url) => {
        if (url === '/clientes') return Promise.resolve({ data: defaultClients });
        if (url === '/ventas/metodos-pago') return Promise.resolve({ data: defaultPaymentMethods });
        if (url.startsWith('/productos')) return Promise.resolve({ data: { content: defaultProducts } });
        if (url === '/ventas/42') return Promise.resolve({ data: serverSale });
        if (url === '/ventas/42/pagos') return Promise.resolve({ data: serverSale.pagos || [] });
        if (url === '/alertas/cheques/venta/42') return Promise.resolve({ data: serverSale.cheques || [] });
        return Promise.resolve({ data: [] });
    });
    api.post.mockImplementation((url) => {
        if (url === '/productos/bulk') return Promise.resolve({ data: defaultProducts });
        return Promise.resolve({ data: { id: 900, alertas: [] } });
    });
}

function LayoutWithOutletContext() {
    return <Outlet context={{ salesActiveTab: 'ticket' }} />;
}

function renderVentaPage(pendingSaleToEdit = buildPendingSale()) {
    const initialEntry = pendingSaleToEdit
        ? { pathname: '/ventas', state: { pendingSaleToEdit } }
        : '/ventas';

    const router = createMemoryRouter(
        [
            {
                element: <LayoutWithOutletContext />,
                children: [
                    { path: '/ventas', element: <VentaPage /> },
                    { path: '/cobros-y-pedidos', element: <div data-testid="cobros-page">Cobros</div> }
                ]
            }
        ],
        { initialEntries: [initialEntry] }
    );
    return render(<RouterProvider router={router} />);
}

describe('VentaPage - Pending Sale Hotfix Hardening', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        window.HTMLElement.prototype.scrollTop = 0;
    });

    it('flushes un-blurred localQtyValues synchronously on Guardar Pendiente without setTimeout loop and sends { silent: true, timeout: 30000 }', async () => {
        setupGetMocks();
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 3 } });

        renderVentaPage(buildPendingSale());

        const qtyInput = await screen.findByDisplayValue('2');
        // Change input without blurring (leaving value in localQtyValues / synced state)
        fireEvent.change(qtyInput, { target: { value: '5' } });

        const saveBtn = screen.getByRole('button', { name: /Guardar Pendiente/i });
        fireEvent.click(saveBtn);

        await waitFor(() => expect(api.put).toHaveBeenCalledTimes(1));
        const [url, payload, config] = api.put.mock.calls[0];
        expect(url).toBe('/ventas/42');
        expect(payload.version).toBe(2);
        expect(payload.items).toEqual([
            { productoId: 101, cantidad: 5, valorDescuento: 0 }
        ]);
        expect(config).toEqual({ silent: true, timeout: 30000 });
    });

    it('displays at most 1 error toast when PUT /ventas/{id} fails with a non-conflict server error', async () => {
        setupGetMocks();
        api.put.mockRejectedValueOnce({
            response: { status: 400, data: { message: 'Error de validación en el servidor' } }
        });

        renderVentaPage(buildPendingSale());
        await screen.findByDisplayValue('2');

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() => expect(toast.error).toHaveBeenCalledTimes(1));
        expect(toast.error).toHaveBeenCalledWith('Error de validación en el servidor');
        expect(api.put).toHaveBeenCalledWith(
            '/ventas/42',
            expect.any(Object),
            { silent: true, timeout: 30000 }
        );
    });

    it('opens TIMEOUT_SAVED modal with ZERO error toasts when timeout probe confirms serverVer > localVer', async () => {
        setupGetMocks({
            serverSale: buildPendingSale({ version: 3, totalVenta: 500 })
        });
        api.put.mockRejectedValueOnce({ code: 'ECONNABORTED', message: 'timeout of 30000ms exceeded' });

        renderVentaPage(buildPendingSale({ version: 2 }));
        await screen.findByDisplayValue('2');

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: 'Pedido Guardado en el Servidor' })).toBeInTheDocument()
        );
        expect(toast.error).not.toHaveBeenCalled();
        expect(screen.getByRole('button', { name: 'Ir a Cobros y Pedidos' })).toBeInTheDocument();
        expect(screen.getByRole('button', { name: 'Recargar pedido aquí' })).toBeInTheDocument();
    });

    it('disables conflict modal buttons while reloading and clears localQtyValues cleanly on reload', async () => {
        const reloadedServerSale = buildPendingSale({
            version: 4,
            totalVenta: 400,
            items: [
                {
                    id: 1,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 4,
                    precioLista: 100,
                    precioUnitario: 100,
                    descuentoValor: 0
                }
            ]
        });

        let resolveReloadSale;
        let getVentaCalls = 0;
        api.get.mockImplementation((url) => {
            if (url === '/clientes') return Promise.resolve({ data: defaultClients });
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: defaultPaymentMethods });
            if (url.startsWith('/productos')) return Promise.resolve({ data: { content: defaultProducts } });
            if (url === '/ventas/42') {
                getVentaCalls += 1;
                // First GET is the conflict probe; second GET is the user clicking Recargar
                if (getVentaCalls === 1) {
                    return Promise.resolve({ data: reloadedServerSale });
                }
                return new Promise((resolve) => { resolveReloadSale = resolve; });
            }
            if (url === '/ventas/42/pagos') return Promise.resolve({ data: [] });
            if (url === '/alertas/cheques/venta/42') return Promise.resolve({ data: [] });
            return Promise.resolve({ data: [] });
        });
        api.post.mockResolvedValue({ data: defaultProducts });
        api.put.mockRejectedValueOnce({
            response: {
                status: 409,
                data: { message: 'El carrito fue modificado por otro usuario mientras lo editabas.' }
            }
        });

        renderVentaPage(buildPendingSale({ version: 2 }));
        const qtyInput = await screen.findByDisplayValue('2');

        // Leave an invalid empty buffer in localQtyValues and blur so lastInvalidFieldId appears,
        // then fix to valid or keep an empty input? Wait: Guardar Pendiente is disabled when hasInvalidQty,
        // so clear buffer -> click Guardar Pendiente -> conflict modal opens -> simulate stale local edit before reload.
        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: 'Conflicto de Versión Detectado' })).toBeInTheDocument()
        );
        expect(toast.error).not.toHaveBeenCalled();

        // Put qty input into empty state (populates localQtyValues) before clicking Recargar
        fireEvent.change(qtyInput, { target: { value: '' } });
        fireEvent.blur(qtyInput);
        expect(screen.getByText('Para continuar operacion, ingrese valor mayor a 0')).toBeInTheDocument();

        const reloadBtn = screen.getByRole('button', { name: 'Recargar pedido actual' });
        const cancelBtn = screen.getByRole('button', { name: 'Seguir revisando mis cambios' });
        fireEvent.click(reloadBtn);

        // While reloading is in flight, both modal buttons must be disabled
        await waitFor(() => {
            expect(screen.getByRole('button', { name: 'Procesando...' })).toBeDisabled();
            expect(cancelBtn).toBeDisabled();
        });

        resolveReloadSale({ data: reloadedServerSale });

        await waitFor(() =>
            expect(screen.queryByRole('heading', { name: 'Conflicto de Versión Detectado' })).not.toBeInTheDocument()
        );
        expect(screen.queryByText('Para continuar operacion, ingrese valor mayor a 0')).not.toBeInTheDocument();
        expect(screen.getByDisplayValue('4')).toBeInTheDocument();
    });

    it('finalizes a direct sale with debt via ConfirmationModal without SyntheticEvent collision', async () => {
        setupGetMocks();
        api.post.mockImplementation((url) => {
            if (url === '/ventas') {
                return Promise.resolve({ data: { id: 777, alertas: [] } });
            }
            return Promise.resolve({ data: defaultProducts });
        });

        renderVentaPage(null);

        // Add product to cart by clicking the product card
        const productTitle = await screen.findByText('Producto Test');
        fireEvent.click(productTitle.closest('.product-card'));

        // Select client and partial payment ($40 on $100 item -> triggers debt ConfirmationModal)
        const clientInput = screen.getByPlaceholderText(/Ingrese Cliente/i);
        fireEvent.change(clientInput, { target: { value: 'Juan Perez' } });

        const methodSelect = screen.getByDisplayValue('Elegir Método');
        fireEvent.change(methodSelect, { target: { value: '1' } });
        const amountInput = screen.getByPlaceholderText('$');
        fireEvent.change(amountInput, { target: { value: '40' } });
        fireEvent.keyDown(amountInput, { key: 'Enter', code: 'Enter' });

        fireEvent.click(screen.getByRole('button', { name: 'FINALIZAR' }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: 'Venta con Deuda' })).toBeInTheDocument()
        );

        // Confirming passes no SyntheticEvent into handleFinalizeSale
        fireEvent.click(screen.getByRole('button', { name: 'Confirmar Venta' }));

        await waitFor(() => expect(api.post).toHaveBeenCalledWith(
            '/ventas',
            expect.objectContaining({
                items: [{ productoId: 101, cantidad: 1, valorDescuento: 0 }]
            }),
            { silent: true, timeout: 30000 }
        ));
        expect(toast.success).toHaveBeenCalledWith('Venta registrada con éxito');
    });

    it('shows externalUpdateBanner on BroadcastChannel PENDING_UPDATED and clears it on reload', async () => {
        expect(typeof BroadcastChannel).toBe('function');
        const reloadedSale = buildPendingSale({ version: 5, totalVenta: 200 });
        setupGetMocks({ serverSale: reloadedSale });

        renderVentaPage(buildPendingSale({ version: 2 }));
        await screen.findByDisplayValue('2');

        const sender = new BroadcastChannel('centralizesys-pending-sales');
        sender.postMessage({ type: 'PENDING_UPDATED', ventaId: 42, version: 5 });
        sender.close();

        const reloadBannerBtn = await screen.findByRole('button', { name: 'Recargar pedido' });
        expect(screen.getByText(/recibió cambios o fue cerrado desde otra pestaña/i)).toBeInTheDocument();
        expect(screen.getByText(/perderá los cambios sin guardar de esta pantalla/i)).toBeInTheDocument();

        fireEvent.click(reloadBannerBtn);
        await waitFor(() =>
            expect(screen.queryByRole('button', { name: 'Recargar pedido' })).not.toBeInTheDocument()
        );
        expect(toast.success).toHaveBeenCalledWith('Pedido #42 recargado (versión 5).');
    });

    it('ClientChangeModal Option 1 enforces dual submit lock, renames client, preserves pendingClientOverrideRef across StockWarningModal, and avoids re-prompt if cancelled', async () => {
        const lowStockProducts = [{ ...defaultProducts[0], cantidadStock: 1 }];
        let resolveRename;
        let clientRenamed = false;
        api.get.mockImplementation((url) => {
            if (url === '/clientes') {
                return Promise.resolve({
                    data: clientRenamed
                        ? [{ ...defaultClients[0], nombre: 'Juan P.' }]
                        : defaultClients
                });
            }
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: defaultPaymentMethods });
            if (url.startsWith('/productos')) return Promise.resolve({ data: { content: lowStockProducts } });
            if (url.startsWith('/stock/producto/')) return Promise.resolve({ data: [] });
            return Promise.resolve({ data: [] });
        });
        api.post.mockImplementation((url) => {
            if (url === '/productos/bulk') return Promise.resolve({ data: lowStockProducts });
            return Promise.resolve({ data: {} });
        });
        api.put.mockImplementation((url) => {
            if (url === '/clientes/10/nombre') {
                clientRenamed = true;
                return new Promise((resolve) => { resolveRename = resolve; });
            }
            return Promise.resolve({ data: { id: 42, version: 3 } });
        });

        // Wait for /productos/bulk to hydrate cantidadStock=1 (availableStock = 1 + 2 = 3; qty=4 triggers StockWarningModal)
        renderVentaPage(buildPendingSale());
        const qtyInput = await screen.findByDisplayValue('2');
        fireEvent.change(qtyInput, { target: { value: '4' } });
        // .stock-warning-row only renders after /productos/bulk resolves and replaces placeholder cantidadStock=9999 with 1
        await waitFor(() => expect(qtyInput.closest('.cart-item')).toHaveClass('stock-warning-row'));

        const clientInput = screen.getByDisplayValue('Juan Perez');
        fireEvent.change(clientInput, { target: { value: 'Juan P.' } });

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Cambio de Cliente Detectado/i })).toBeInTheDocument()
        );
        const option1Btn = screen.getByRole('button', { name: /1\. Corregir error de tipeo/i });
        fireEvent.click(option1Btn);
        fireEvent.click(option1Btn); // Second rapid click must be blocked by dual submit lock

        await waitFor(() => expect(option1Btn).toBeDisabled());
        expect(api.put).toHaveBeenCalledTimes(1);
        expect(api.put).toHaveBeenCalledWith('/clientes/10/nombre', { nombre: 'Juan P.' }, { silent: true });

        resolveRename({});

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Advertencia de Stock Negativo/i })).toBeInTheDocument()
        );

        // Cancel StockWarningModal first and click Guardar Pendiente again -> must NOT re-open ClientChangeModal
        fireEvent.click(screen.getByRole('button', { name: 'Cancelar Venta' }));
        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Advertencia de Stock Negativo/i })).toBeInTheDocument()
        );
        expect(screen.queryByRole('heading', { name: /Cambio de Cliente Detectado/i })).not.toBeInTheDocument();

        // Continue past StockWarningModal -> must forward overrideClientId=10 and overrideClientName='Juan P.'
        fireEvent.click(screen.getByRole('button', { name: 'Ignorar y Continuar' }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({
                    clienteId: 10,
                    clienteNombre: 'Juan P.',
                    items: [{ productoId: 101, cantidad: 4, valorDescuento: 0 }]
                }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    it('ClientChangeModal Option 3 restores initialClientName and persists original client', async () => {
        setupGetMocks();
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 3 } });

        renderVentaPage(buildPendingSale());
        await screen.findByDisplayValue('2');
        await waitFor(() => expect(api.post).toHaveBeenCalledWith('/productos/bulk', [101]));

        const clientInput = screen.getByDisplayValue('Juan Perez');
        fireEvent.change(clientInput, { target: { value: 'Nombre Equivocado' } });
        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Cambio de Cliente Detectado/i })).toBeInTheDocument()
        );
        fireEvent.click(screen.getByRole('button', { name: /3\. Cancelar cambio/i }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({ clienteId: 10, clienteNombre: 'Juan Perez' }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    it('reloadPendingSaleFromServer redirects to Cobros y Pedidos when server state is no longer PENDIENTE', async () => {
        const finalizedSale = buildPendingSale({ version: 3, estado: 'ACTIVA' });
        setupGetMocks({ serverSale: finalizedSale });
        api.put.mockRejectedValueOnce({
            response: { status: 400, data: { message: 'El pedido está siendo modificado o ya no está pendiente.' } }
        });

        renderVentaPage(buildPendingSale({ version: 2 }));
        await screen.findByDisplayValue('2');

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: 'Conflicto de Versión Detectado' })).toBeInTheDocument()
        );
        fireEvent.click(screen.getByRole('button', { name: 'Recargar pedido actual' }));

        await waitFor(() => expect(screen.getByTestId('cobros-page')).toBeInTheDocument());
        expect(toast).toHaveBeenCalledWith(
            'Este pedido ya fue finalizado o cancelado. Redirigiendo a Cobros y Pedidos...',
            { icon: 'ℹ️' }
        );
    });

    it('ClientChangeModal Option 2 keeps typed client name across StockWarningModal and submits clienteId=null', async () => {
        const lowStockProducts = [{ ...defaultProducts[0], cantidadStock: 1 }];
        api.get.mockImplementation((url) => {
            if (url === '/clientes') return Promise.resolve({ data: defaultClients });
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: defaultPaymentMethods });
            if (url.startsWith('/productos')) return Promise.resolve({ data: { content: lowStockProducts } });
            if (url.startsWith('/stock/producto/')) return Promise.resolve({ data: [] });
            return Promise.resolve({ data: [] });
        });
        api.post.mockImplementation((url) => {
            if (url === '/productos/bulk') return Promise.resolve({ data: lowStockProducts });
            return Promise.resolve({ data: {} });
        });
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 3 } });

        renderVentaPage(buildPendingSale());
        const qtyInput = await screen.findByDisplayValue('2');
        fireEvent.change(qtyInput, { target: { value: '4' } });
        await waitFor(() => expect(qtyInput.closest('.cart-item')).toHaveClass('stock-warning-row'));

        fireEvent.change(screen.getByDisplayValue('Juan Perez'), { target: { value: 'Cliente Nuevo' } });
        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Cambio de Cliente Detectado/i })).toBeInTheDocument()
        );
        fireEvent.click(screen.getByRole('button', { name: /2\. Cambiar de cliente/i }));

        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Advertencia de Stock Negativo/i })).toBeInTheDocument()
        );
        fireEvent.click(screen.getByRole('button', { name: 'Ignorar y Continuar' }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({
                    clienteId: null,
                    clienteNombre: 'Cliente Nuevo',
                    items: [{ productoId: 101, cantidad: 4, valorDescuento: 0 }]
                }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    describe('TIMEOUT_SAVED modal actions', () => {
        const buildUpdatedServerSale = () => buildPendingSale({
            version: 3,
            totalVenta: 500,
            items: [{
                id: 1,
                productoId: 101,
                productoCodigo: 'P-101',
                productoNombre: 'Producto Test',
                cantidad: 5,
                precioLista: 100,
                precioUnitario: 100,
                descuentoValor: 0
            }]
        });

        const openTimeoutSavedModal = async () => {
            setupGetMocks({ serverSale: buildUpdatedServerSale() });
            api.put.mockRejectedValueOnce({ code: 'ECONNABORTED', message: 'timeout' });

            renderVentaPage(buildPendingSale({ version: 2 }));
            await screen.findByDisplayValue('2');
            fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

            await waitFor(() =>
                expect(screen.getByRole('heading', { name: 'Pedido Guardado en el Servidor' })).toBeInTheDocument()
            );
        };

        it('"Recargar pedido aquí" hydrates the server version in place and closes the modal', async () => {
            await openTimeoutSavedModal();

            fireEvent.click(screen.getByRole('button', { name: 'Recargar pedido aquí' }));

            await waitFor(() =>
                expect(screen.queryByRole('heading', { name: 'Pedido Guardado en el Servidor' })).not.toBeInTheDocument()
            );
            expect(screen.getByDisplayValue('5')).toBeInTheDocument();
            expect(toast.success).toHaveBeenCalledWith('Pedido #42 recargado (versión 3).');
            expect(toast.error).not.toHaveBeenCalled();
        });

        it('"Ir a Cobros y Pedidos" navigates away without reloading the pending sale', async () => {
            await openTimeoutSavedModal();
            const getVentaCallsBefore = api.get.mock.calls.filter(([url]) => url === '/ventas/42').length;

            fireEvent.click(screen.getByRole('button', { name: 'Ir a Cobros y Pedidos' }));

            await waitFor(() => expect(screen.getByTestId('cobros-page')).toBeInTheDocument());
            expect(api.get.mock.calls.filter(([url]) => url === '/ventas/42').length).toBe(getVentaCallsBefore);
            expect(toast.error).not.toHaveBeenCalled();
        });
    });

    it('isReloadingPending disables footer/banner actions and aborts StockWarningModal.onContinue 50ms timer if reload is in flight', async () => {
        expect(typeof BroadcastChannel).toBe('function');
        const lowStockProducts = [{ ...defaultProducts[0], cantidadStock: 1 }];
        let resolveReload;
        api.get.mockImplementation((url) => {
            if (url === '/clientes') return Promise.resolve({ data: defaultClients });
            if (url === '/ventas/metodos-pago') return Promise.resolve({ data: defaultPaymentMethods });
            if (url.startsWith('/productos')) return Promise.resolve({ data: { content: lowStockProducts } });
            if (url.startsWith('/stock/producto/')) return Promise.resolve({ data: [] });
            if (url === '/ventas/42') return new Promise((resolve) => { resolveReload = resolve; });
            return Promise.resolve({ data: [] });
        });
        api.post.mockImplementation((url) => {
            if (url === '/productos/bulk') return Promise.resolve({ data: lowStockProducts });
            return Promise.resolve({ data: {} });
        });

        renderVentaPage(buildPendingSale({ version: 2 }));
        const qtyInput = await screen.findByDisplayValue('2');
        fireEvent.change(qtyInput, { target: { value: '4' } });
        await waitFor(() => expect(qtyInput.closest('.cart-item')).toHaveClass('stock-warning-row'));

        // Open StockWarningModal first
        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));
        await waitFor(() =>
            expect(screen.getByRole('heading', { name: /Advertencia de Stock Negativo/i })).toBeInTheDocument()
        );

        // External tab broadcasts update while modal is open -> click "Recargar pedido" to hold isReloadingPending=true
        const sender = new BroadcastChannel('centralizesys-pending-sales');
        sender.postMessage({ type: 'PENDING_UPDATED', ventaId: 42, version: 5 });
        sender.close();

        fireEvent.click(await screen.findByRole('button', { name: 'Recargar pedido' }));

        await waitFor(() => {
            expect(screen.getByRole('button', { name: 'Recargando...' })).toBeDisabled();
            expect(screen.getByRole('button', { name: /Guardar Pendiente/i })).toBeDisabled();
        });

        // "Ignorar y Continuar" while reload is in flight must be blocked once the 50ms timer fires
        fireEvent.click(screen.getByRole('button', { name: 'Ignorar y Continuar' }));
        await new Promise((resolve) => setTimeout(resolve, 120));
        expect(api.put).not.toHaveBeenCalledWith('/ventas/42', expect.anything(), expect.anything());

        resolveReload({ data: buildPendingSale({ version: 5 }) });
        await waitFor(() =>
            expect(screen.queryByRole('button', { name: 'Recargando...' })).not.toBeInTheDocument()
        );
        expect(screen.getByRole('button', { name: /Guardar Pendiente/i })).not.toBeDisabled();
    });

    it('renders consolidated split pending sale as one card, adjusts base subItem cleanly, supports synced %/$ discounts inside ProductConfigModal, and preserves cart on Cancel', async () => {
        const splitSale = buildPendingSale({
            version: 3,
            totalVenta: 280,
            items: [
                {
                    id: 1,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 2,
                    precioLista: 100,
                    precioUnitario: 100,
                    descuentoValor: 0,
                    razonDescuento: null
                },
                {
                    id: 2,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 1,
                    precioLista: 100,
                    precioUnitario: 80,
                    descuentoValor: 20,
                    razonDescuento: 'Fallado'
                }
            ]
        });
        setupGetMocks({ serverSale: splitSale });
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 4 } });

        const { container } = renderVentaPage(splitSale);
        const qtyInput = await screen.findByDisplayValue('3');

        // Consolidated into one card showing $280 subtotal, with clear clickable per-unit button in Desc. Producto
        const cartCards = container.querySelectorAll('.cart-item');
        expect(cartCards).toHaveLength(1);
        expect(container.querySelector('.cart-item-total')).toHaveTextContent('$ 280,00');

        // Clicking "Ver/Editar por unidad" opens ProductConfigModal; verify % / $ / Precio Final sync and Cancel isolation
        fireEvent.click(screen.getByRole('button', { name: /Ver\/Editar por unidad/i }));
        const pctRow2 = await screen.findByLabelText('Descuento porcentaje fila 2');
        const absRow2 = screen.getByLabelText('Descuento monto fila 2');
        const priceRow2 = screen.getByLabelText('Precio final fila 2');
        expect(pctRow2).toHaveValue('20');
        expect(absRow2).toHaveValue('20');
        expect(priceRow2).toHaveValue('80');

        fireEvent.change(pctRow2, { target: { value: '25' } });
        expect(absRow2).toHaveValue('25');
        expect(priceRow2).toHaveValue('75');

        fireEvent.click(screen.getByRole('button', { name: 'Cancelar' }));
        expect(container.querySelector('.cart-item-total')).toHaveTextContent('$ 280,00');

        // Scope '+' click to the cart card so it does not collide with payment form's '+' button
        fireEvent.click(within(cartCards[0]).getByRole('button', { name: '+' }));
        expect(qtyInput).toHaveValue('4');

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({
                    items: [
                        { productoId: 101, cantidad: 3, valorDescuento: 0, razonDescuento: null },
                        { productoId: 101, cantidad: 1, valorDescuento: 20, razonDescuento: 'Fallado' }
                    ]
                }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    it('saves synced % discount edits from ProductConfigModal via Guardar Cambios and persists updated discount via PUT /ventas/42', async () => {
        const splitSale = buildPendingSale({
            version: 3,
            totalVenta: 280,
            items: [
                {
                    id: 1,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 2,
                    precioLista: 100,
                    precioUnitario: 100,
                    descuentoValor: 0,
                    razonDescuento: null
                },
                {
                    id: 2,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 1,
                    precioLista: 100,
                    precioUnitario: 80,
                    descuentoValor: 20,
                    razonDescuento: 'Fallado'
                }
            ]
        });
        setupGetMocks({ serverSale: splitSale });
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 4 } });

        const { container } = renderVentaPage(splitSale);
        await screen.findByDisplayValue('3');

        fireEvent.click(screen.getByRole('button', { name: /Ver\/Editar por unidad/i }));
        const pctRow2 = await screen.findByLabelText('Descuento porcentaje fila 2');
        fireEvent.change(pctRow2, { target: { value: '50' } });
        expect(screen.getByLabelText('Precio final fila 2')).toHaveValue('50');

        fireEvent.click(screen.getByRole('button', { name: 'Guardar Cambios' }));

        await waitFor(() =>
            expect(screen.queryByRole('button', { name: 'Guardar Cambios' })).not.toBeInTheDocument()
        );
        expect(container.querySelector('.cart-item-total')).toHaveTextContent('$ 250,00');

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({
                    items: [
                        { productoId: 101, cantidad: 2, valorDescuento: 0, razonDescuento: null },
                        { productoId: 101, cantidad: 1, valorDescuento: 50, razonDescuento: 'Fallado' }
                    ]
                }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    it('enforces minQty blur warning on split items and omits 0-qty base bucket from PUT /ventas/42', async () => {
        const allCustomSale = buildPendingSale({
            version: 3,
            totalVenta: 160,
            items: [
                {
                    id: 2,
                    productoId: 101,
                    productoCodigo: 'P-101',
                    productoNombre: 'Producto Test',
                    cantidad: 2,
                    precioLista: 100,
                    precioUnitario: 80,
                    descuentoValor: 20,
                    razonDescuento: 'Fallado'
                }
            ]
        });
        setupGetMocks({ serverSale: allCustomSale });
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 4 } });

        const { container } = renderVentaPage(allCustomSale);
        const qtyInput = await screen.findByDisplayValue('2');
        expect(container.querySelector('.cart-item-total')).toHaveTextContent('$ 160,00');

        // Typing below customized minQty (1 < 2) and blurring shows warning and disables submit
        fireEvent.change(qtyInput, { target: { value: '1' } });
        fireEvent.blur(qtyInput);
        expect(screen.getByText('Cantidad mínima: 2 (variantes configuradas en ⚙️)')).toBeInTheDocument();
        expect(screen.getByRole('button', { name: /Guardar Pendiente/i })).toBeDisabled();

        // Restoring valid quantity clears warning and re-enables submit
        fireEvent.change(qtyInput, { target: { value: '2' } });
        fireEvent.blur(qtyInput);
        expect(screen.queryByText('Cantidad mínima: 2 (variantes configuradas en ⚙️)')).not.toBeInTheDocument();
        expect(screen.getByRole('button', { name: /Guardar Pendiente/i })).not.toBeDisabled();

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));

        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(
                '/ventas/42',
                expect.objectContaining({
                    items: [
                        { productoId: 101, cantidad: 2, valorDescuento: 20, razonDescuento: 'Fallado' }
                    ],
                    removedPagoIds: [],
                    removedChequeIds: []
                }),
                { silent: true, timeout: 30000 }
            )
        );
    });

    it('syncs external PAYMENT broadcast without losing unsaved cart quantities and prompts cashier inside payment section', async () => {
        setupGetMocks({
            serverSale: buildPendingSale({
                version: 2,
                pagos: [{ id: 502, metodoPagoId: 1, monto: 50, anulado: false }],
                cheques: []
            })
        });
        api.put.mockResolvedValueOnce({ data: { id: 42, version: 3 } });

        renderVentaPage(buildPendingSale({ version: 2 }));
        const qtyInput = await screen.findByDisplayValue('2');
        fireEvent.change(qtyInput, { target: { value: '5' } });

        const sender = new BroadcastChannel('centralizesys-pending-sales');
        sender.postMessage({ type: 'PENDING_UPDATED', ventaId: 42, kind: 'PAYMENT' });
        sender.close();

        expect(await screen.findByText(/Se registraron o modificaron pagos desde otra pantalla/i)).toBeInTheDocument();
        expect(screen.queryByRole('button', { name: 'Recargar pedido' })).not.toBeInTheDocument();
        expect(qtyInput.value).toBe('5');

        fireEvent.click(screen.getByRole('button', { name: 'Entendido' }));
        expect(screen.queryByText(/Se registraron o modificaron pagos desde otra pantalla/i)).not.toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: /Guardar Pendiente/i }));
        await waitFor(() => expect(api.put).toHaveBeenCalledTimes(1));
        expect(api.put.mock.calls[0][1].removedPagoIds).toEqual([]);
        expect(api.put.mock.calls[0][1].removedChequeIds).toEqual([]);
    });

    it('answers EDITING_PING with EDITING_PONG and re-claims server presence on sibling EDITING_RELEASED', async () => {
        setupGetMocks();
        api.put.mockResolvedValue({ data: {} });

        renderVentaPage(buildPendingSale({ version: 2 }));
        await screen.findByDisplayValue('2');

        const received = [];
        const peerChannel = new BroadcastChannel('centralizesys-pending-sales');
        peerChannel.onmessage = (event) => received.push(event.data);

        peerChannel.postMessage({ type: 'EDITING_PING', ventaId: 42, probeId: 'probe-1' });
        await waitFor(() =>
            expect(received).toContainEqual({ type: 'EDITING_PONG', ventaId: 42, probeId: 'probe-1' })
        );

        peerChannel.postMessage({ type: 'EDITING_RELEASED', ventaId: 42 });
        await waitFor(() =>
            expect(api.put).toHaveBeenCalledWith(buildEditPresenceUrl(42), null, { silent: true })
        );
        peerChannel.close();
    });
});
