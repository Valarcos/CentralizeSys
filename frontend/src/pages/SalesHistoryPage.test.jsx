import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import SalesHistoryPage from './SalesHistoryPage';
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

vi.mock('../services/receiptService', () => ({
    printVentaOrDeudaReceipt: vi.fn()
}));

vi.mock('../components/SalesDetailModal', () => ({
    default: () => null
}));

vi.mock('../components/PartialReturnModal', () => ({
    default: () => null
}));

const sampleSales = [
    {
        id: 101,
        fecha: `${getTodayArgentina()}T14:00:00`,
        clienteId: 10,
        clienteNombre: 'Cliente Uno',
        usuarioNombre: 'Admin',
        totalVenta: 50000,
        estado: 'DEVUELTA_TOTAL',
        nroComprobante: 'V-0101',
        metodoPago: 'Efectivo'
    },
    {
        id: 102,
        fecha: '2026-01-10T10:00:00',
        clienteId: 20,
        clienteNombre: 'Cliente Dos',
        usuarioNombre: 'Admin',
        totalVenta: 80000,
        estado: 'ACTIVA',
        nroComprobante: 'V-0102',
        metodoPago: 'Efectivo'
    }
];

describe('SalesHistoryPage - DEVUELTA_TOTAL, Pattern A & ReversalChoiceModal', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.clear();
        api.get.mockImplementation((url) => {
            if (url === '/ventas/metodos-pago') {
                return Promise.resolve({ data: [{ id: 1, descripcion: 'Efectivo', acronimo: 'EFEC', activo: true }] });
            }
            if (url === '/ventas') {
                return Promise.resolve({
                    data: { content: sampleSales, totalPages: 1, totalElements: sampleSales.length }
                });
            }
            if (url === '/ventas/102/receipt') {
                return Promise.resolve({ data: { totalLiquidPaid: 35000 } });
            }
            return Promise.resolve({ data: {} });
        });
    });

    afterEach(() => {
        localStorage.clear();
    });

    it('renders DEVUELTA_TOTAL as read-only DEV. TOTAL badge and disables prior-day Anular for EMPLEADO', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');
        render(<SalesHistoryPage />);

        expect(await screen.findByText('DEV. TOTAL')).toBeInTheDocument();
        expect(screen.getAllByRole('button', { name: /Devolver/i })).toHaveLength(1);

        const anularBtn = screen.getByRole('button', { name: /Anular/i });
        expect(anularBtn).toBeDisabled();
        expect(anularBtn).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));
    });

    it('loads receipt.totalLiquidPaid for ADMIN and submits selected tipoReembolso via ReversalChoiceModal', async () => {
        localStorage.setItem('userRole', 'ADMIN');
        api.post.mockResolvedValueOnce({});
        render(<SalesHistoryPage />);

        const anularBtn = await screen.findByRole('button', { name: /Anular/i });
        expect(anularBtn).toBeEnabled();
        fireEvent.click(anularBtn);

        await waitFor(() => expect(api.get).toHaveBeenCalledWith('/ventas/102/receipt'));
        expect(await screen.findByText(/Anular Venta #102/i)).toBeInTheDocument();

        fireEvent.click(screen.getByRole('button', { name: /Convertir a Saldo/i }));

        await waitFor(() =>
            expect(api.post).toHaveBeenCalledWith('/ventas/102/anular', { tipoReembolso: 'SALDO' })
        );
    });
});
