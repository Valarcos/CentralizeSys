import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import ReversalChoiceModal from './ReversalChoiceModal';

describe('ReversalChoiceModal - Reversal Branches & Synchronous Double-Submit Guard', () => {
    it('disables Convertir a Saldo and renders warning banner when hasRegisteredClient is false and liquidPaid > 0', () => {
        const onConfirm = vi.fn();
        render(
            <ReversalChoiceModal
                isOpen={true}
                title="Anular Venta #10"
                clientName="Consumidor Final"
                totalAmount={50000}
                liquidPaid={50000}
                hasRegisteredClient={false}
                onConfirm={onConfirm}
                onCancel={vi.fn()}
            />
        );

        expect(screen.getByText(/no es posible convertir a Saldo a Favor/i)).toBeInTheDocument();
        expect(screen.getByRole('button', { name: /Convertir a Saldo/i })).toBeDisabled();

        const cashBtn = screen.getByRole('button', { name: /Reembolsar Dinero Hoy/i });
        expect(cashBtn).toBeEnabled();
        fireEvent.click(cashBtn);
        expect(onConfirm).toHaveBeenCalledWith('EFECTIVO');
    });

    it('blocks rapid double-clicks via localLockRef while onConfirm promise is pending', async () => {
        let resolveConfirm;
        const onConfirm = vi.fn(() => new Promise((resolve) => { resolveConfirm = resolve; }));

        render(
            <ReversalChoiceModal
                isOpen={true}
                clientName="Cliente"
                totalAmount={50000}
                liquidPaid={20000}
                hasRegisteredClient={true}
                onConfirm={onConfirm}
                onCancel={vi.fn()}
            />
        );

        const cashBtn = screen.getByRole('button', { name: /Reembolsar Dinero Hoy/i });
        fireEvent.click(cashBtn);
        fireEvent.click(cashBtn);

        await waitFor(() => expect(onConfirm).toHaveBeenCalledTimes(1));
        resolveConfirm();
    });

    it('renders simple Confirmar Anulación calling onConfirm(null) when liquidPaid === 0', () => {
        const onConfirm = vi.fn();
        render(
            <ReversalChoiceModal
                isOpen={true}
                clientName="Cliente"
                totalAmount={50000}
                liquidPaid={0}
                hasRegisteredClient={true}
                onConfirm={onConfirm}
                onCancel={vi.fn()}
            />
        );

        fireEvent.click(screen.getByRole('button', { name: 'Confirmar Anulación' }));
        expect(onConfirm).toHaveBeenCalledWith(null);
    });
});
