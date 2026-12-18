import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import GastosVariosSection from './GastosVariosSection';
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

vi.mock('./ImportAssistantModal', () => ({
    default: () => null
}));

describe('GastosVariosSection - ART Timestamp Serialization & Pattern A Guard', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.clear();
    });

    afterEach(() => {
        localStorage.clear();
    });

    it('submits fechaGasto as naive ART local string (YYYY-MM-DDTHH:mm:00) without UTC shifting', async () => {
        localStorage.setItem('userRole', 'EMPLEADO');
        api.get.mockResolvedValue({ data: { content: [], totalPages: 0, totalElements: 0 } });
        api.post.mockResolvedValueOnce({});

        const { container } = render(<GastosVariosSection />);
        await waitFor(() => expect(api.get).toHaveBeenCalledWith('/gastos', expect.any(Object)));

        const montoInput = container.querySelector('input[inputmode="decimal"]');
        const motivoInput = screen.getByPlaceholderText(/Pago de luz/i);
        const fechaInput = container.querySelector('input[type="datetime-local"]');

        fireEvent.change(montoInput, { target: { value: '1500' } });
        fireEvent.change(motivoInput, { target: { value: 'Cena guardia nocturna' } });
        fireEvent.change(fechaInput, { target: { value: '2026-12-15T22:30' } });

        fireEvent.click(screen.getByRole('button', { name: 'Registrar' }));

        await waitFor(() =>
            expect(api.post).toHaveBeenCalledWith('/gastos', {
                monto: 1500,
                motivo: 'Cena guardia nocturna',
                fechaGasto: '2026-12-15T22:30:00',
                categoria: 'Otros',
                personaInvolucrada: null
            })
        );
    });

    it('Pattern A: disables Anular for EMPLEADO on prior-day expense while enabling today and ADMIN', async () => {
        const today = getTodayArgentina();
        const gastosRows = [
            {
                id: 1,
                fechaGasto: '2026-01-05T15:20:00',
                motivo: 'Flete antiguo',
                categoria: 'Otros',
                personaInvolucrada: 'Juan',
                usuarioNombre: 'Admin',
                monto: 2500,
                anulado: false
            },
            {
                id: 2,
                fechaGasto: `${today}T10:15:00`,
                motivo: 'Cafetería hoy',
                categoria: 'Otros',
                personaInvolucrada: 'Juan',
                usuarioNombre: 'Juan',
                monto: 800,
                anulado: false
            }
        ];
        api.get.mockResolvedValue({ data: { content: gastosRows, totalPages: 1, totalElements: 2 } });

        localStorage.setItem('userRole', 'EMPLEADO');
        const { unmount } = render(<GastosVariosSection />);

        const anularBtns = await screen.findAllByRole('button', { name: 'Anular' });
        expect(anularBtns).toHaveLength(2);
        expect(anularBtns[0]).toBeDisabled();
        expect(anularBtns[0]).toHaveAttribute('title', expect.stringContaining('Administrador o Dueño'));
        expect(anularBtns[1]).toBeEnabled();
        expect(screen.getByText('15:20:00 - 05/01/2026')).toBeInTheDocument();

        unmount();

        localStorage.setItem('userRole', 'ADMIN');
        render(<GastosVariosSection />);
        const adminBtns = await screen.findAllByRole('button', { name: 'Anular' });
        expect(adminBtns[0]).toBeEnabled();
        expect(adminBtns[1]).toBeEnabled();
    });
});
