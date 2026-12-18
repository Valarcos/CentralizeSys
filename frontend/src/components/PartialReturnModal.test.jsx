import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import PartialReturnModal from './PartialReturnModal';
import api from '../services/api';
import { getTodayArgentina } from '../utils/format';

vi.mock('../services/api', () => ({
    default: {
        get: vi.fn(),
        post: vi.fn()
    }
}));

vi.mock('react-hot-toast', () => ({
    default: {
        success: vi.fn(),
        error: vi.fn()
    }
}));

const sampleItems = [
    { id: 11, descripcionSnapshot: 'Remera Blanca', cantidad: 3, cantidadDevuelta: 0, precioUnitario: 1000, anulado: false }
];

describe('PartialReturnModal - Pattern A, CONSUMIDOR_FINAL_ID & Double-Submit Lock', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.clear();
        api.get.mockResolvedValue({ data: { items: sampleItems } });
    });

    afterEach(() => {
        localStorage.clear();
    });

    it('Pattern A: prior-day sale disables EFECTIVO refund for EMPLEADO while allowing SALDO for linked client', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');
        api.post.mockResolvedValueOnce({});

        render(
            <PartialReturnModal
                isOpen={true}
                sale={{ id: 50, clienteId: 10, clienteNombre: 'Juan', fecha: '2026-01-10T12:00:00' }}
                onClose={vi.fn()}
                onSuccess={vi.fn()}
            />
        );

        const qtyInput = await screen.findByLabelText(/Cantidad a devolver de Remera Blanca/i);
        fireEvent.change(qtyInput, { target: { value: '1' } });

        const cashBtn = document.getElementById('btn-refund-efectivo');
        expect(cashBtn).toBeDisabled();
        expect(cashBtn).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));

        const submitBtn = document.getElementById('btn-submit-return');
        expect(submitBtn).toBeEnabled(); // defaults to SALDO for registered client
        fireEvent.click(submitBtn);

        await waitFor(() =>
            expect(api.post).toHaveBeenCalledWith('/ventas/50/devolucion-parcial', {
                items: [{ detalleVentaId: 11, cantidadDevuelta: 1 }],
                tipoReembolso: 'SALDO',
                observaciones: null
            })
        );
    });

    it('treats CONSUMIDOR_FINAL_ID (999) as anonymous client, showing Pattern A warning banner and disabling submit for EMPLEADO', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');

        render(
            <PartialReturnModal
                isOpen={true}
                sale={{ id: 51, clienteId: 999, clienteNombre: 'Consumidor Final', fecha: '2026-01-10T12:00:00' }}
                onClose={vi.fn()}
                onSuccess={vi.fn()}
            />
        );

        const qtyInput = await screen.findByLabelText(/Cantidad a devolver de Remera Blanca/i);
        fireEvent.change(qtyInput, { target: { value: '1' } });

        expect(screen.getByText(/Venta sin cliente registrado de un día anterior/i)).toBeInTheDocument();
        expect(document.getElementById('btn-refund-efectivo')).not.toBeInTheDocument();
        expect(document.getElementById('btn-submit-return')).toBeDisabled();
    });

    it('blocks rapid synchronous double-clicks on submit via submittingRef before async state updates', async () => {
        localStorage.setItem('userRole', 'ADMIN');
        const onClose = vi.fn();
        let resolvePost;
        api.post.mockImplementationOnce(() => new Promise((resolve) => { resolvePost = resolve; }));

        render(
            <PartialReturnModal
                isOpen={true}
                sale={{ id: 52, clienteId: 10, clienteNombre: 'Juan', fecha: `${getTodayArgentina()}T12:00:00` }}
                onClose={onClose}
                onSuccess={vi.fn()}
            />
        );

        const qtyInput = await screen.findByLabelText(/Cantidad a devolver de Remera Blanca/i);
        fireEvent.change(qtyInput, { target: { value: '1' } });

        const submitBtn = document.getElementById('btn-submit-return');
        fireEvent.click(submitBtn);
        fireEvent.click(submitBtn);

        await waitFor(() => expect(api.post).toHaveBeenCalledTimes(1));
        resolvePost({});
        await waitFor(() => expect(onClose).toHaveBeenCalledTimes(1));
    });
});
