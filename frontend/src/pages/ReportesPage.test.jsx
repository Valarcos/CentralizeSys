import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import toast from 'react-hot-toast';
import ReportesPage from './ReportesPage';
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

vi.mock('../components/GastosVariosSection', () => ({
    default: () => <div data-testid="gastos-mock">Gastos Varios Section</div>
}));

vi.mock('../components/JumpButtons', () => ({
    default: () => null
}));

const sampleStats = {
    rendimientoComercial: {
        ingresosVentas: 120000,
        costoTotalVendido: 70000,
        productosVendidos: 15,
        productosComprados: 20,
        ingresosBrutos: 130000,
        reversasIngresos: -10000,
        costoBruto: 75000,
        recuperoCosto: -5000,
        unidadesVendidasBrutas: 16,
        unidadesDevueltas: 1,
        ventasPendientes: 45000,
        pedidosPendientesCount: 3,
        pedidosPendientesBruto: 60000,
        pedidosPendientesSenas: 15000,
        deudasCtaCte: 18000,
        chequesPorCobrar: 12000,
        chequesExpirados: 4000
    },
    flujoDeCaja: {
        ingresosEfectivo: 113000,
        ingresosContado: 80000,
        ingresosDeudas: 10000,
        senasRecibidas: 15000,
        ingresosCheques: 8000,
        reembolsosEfectivo: 10000,
        comprasEfectivo: 15000,
        egresosEfectivo: 25000,
        gastosVariosBruto: 5000,
        gastosVariosAnulaciones: 0,
        gastosVariosEfectivo: 5000,
        balanceNeto: 83000
    }
};

describe('ReportesPage - 3-Lens ERP Layout & Resilience', () => {
    beforeEach(() => {
        vi.resetAllMocks();
        localStorage.clear();
        localStorage.setItem('reportSecurityPin', '1234');
    });

    afterEach(() => {
        localStorage.clear();
    });

    it('renders 3-lens sections, Commercial waterfall, Option 2 Cash-Drawer breakdown, and global Pedidos Pendientes snapshot', async () => {
        api.get.mockResolvedValueOnce({ data: sampleStats });

        render(<ReportesPage />);

        await waitFor(() =>
            expect(screen.getByText(/RENDIMIENTO COMERCIAL/i)).toBeInTheDocument()
        );
        expect(screen.getByText(/REPORTE DE CAJA/i)).toBeInTheDocument();
        expect(screen.getByText(/ESTADO ACTUAL DEL NEGOCIO/i)).toBeInTheDocument();
        expect(screen.getByText(/Independiente del período seleccionado/i)).toBeInTheDocument();

        // Deprecated metric must remain removed
        expect(screen.queryByText(/Total Ventas Proyectadas/i)).not.toBeInTheDocument();

        // Lens 1 waterfall rows & clean margin
        expect(screen.getByText('Ventas brutas')).toBeInTheDocument();
        expect(screen.getByText('Dev. y anulaciones')).toBeInTheDocument();
        expect(screen.getByText('Costo bruto vendido')).toBeInTheDocument();
        expect(screen.getByText('Vendidas (bruto)')).toBeInTheDocument();
        expect(screen.getByText('41.7%')).toBeInTheDocument();

        // Lens 2 Option 2 drawer rows + Gastos formula caption + Lens 3 snapshot rows
        expect(screen.getByText('Ventas al contado')).toBeInTheDocument();
        expect(screen.getByText('Señas recibidas')).toBeInTheDocument();
        expect(screen.getByText('Cobros de deudas')).toBeInTheDocument();
        expect(screen.getByText('Cheques cobrados')).toBeInTheDocument();
        expect(screen.getByText('$ 8.000,00')).toBeInTheDocument();
        expect(screen.queryByText(/Cobros de deudas \/ cheques/i)).not.toBeInTheDocument();
        expect(screen.getByText('Compras y ajustes importación')).toBeInTheDocument();
        expect(screen.getByText('Reembolsos a clientes (dev./anul. ventas)')).toBeInTheDocument();
        expect(screen.getByText('Gastos registrados')).toBeInTheDocument();
        expect(screen.getByText('Gastos anulados (reintegros)')).toBeInTheDocument();
        expect(screen.getByText('Gastos registrados - Gastos anulados (reintegros)')).toBeInTheDocument();
        expect(screen.getByText('Pedidos abiertos')).toBeInTheDocument();
        expect(screen.getByText('Total bruto pedidos')).toBeInTheDocument();
        expect(screen.getByText('Señas ya abonadas')).toBeInTheDocument();
        expect(screen.getByText('3')).toBeInTheDocument();
    });

    it('shows explicit error banner with Reintentar on API failure using silent: true with single toast and recovers on retry', async () => {
        api.get.mockRejectedValueOnce({ response: { status: 500 } });

        render(<ReportesPage />);

        const alert = await screen.findByRole('alert');
        expect(alert).toHaveTextContent('Error al cargar las estadísticas financieras');
        expect(screen.queryByText(/Ventas Netas \(Ingresos\)/i)).not.toBeInTheDocument();
        expect(api.get).toHaveBeenCalledWith('/reportes/estadisticas', expect.objectContaining({ silent: true }));
        expect(toast.error).toHaveBeenCalledTimes(1);

        api.get.mockResolvedValueOnce({ data: sampleStats });
        fireEvent.click(screen.getByRole('button', { name: 'Reintentar' }));

        await waitFor(() =>
            expect(screen.getByText(/RENDIMIENTO COMERCIAL/i)).toBeInTheDocument()
        );
    });

    it('ignores cleared/prefix year inputs and cleared DAY dates, fetches on 4-digit valid year, and snaps back on blur', async () => {
        api.get.mockResolvedValue({ data: sampleStats });

        render(<ReportesPage />);
        await screen.findByText(/RENDIMIENTO COMERCIAL/i);
        const currentYear = getTodayArgentina().slice(0, 4);
        const yearInput = screen.getByDisplayValue(currentYear);

        fireEvent.change(yearInput, { target: { value: '' } });
        fireEvent.change(yearInput, { target: { value: '202' } });
        expect(api.get).toHaveBeenCalledTimes(1);

        fireEvent.change(yearInput, { target: { value: '2025' } });
        await waitFor(() => expect(api.get).toHaveBeenCalledTimes(2));
        expect(api.get.mock.calls[1][1].params.year).toBe(2025);

        fireEvent.change(yearInput, { target: { value: '20' } });
        fireEvent.blur(yearInput);
        expect(yearInput).toHaveValue(2025);
        expect(api.get).toHaveBeenCalledTimes(2);

        // Switching to DAY view and clearing date picker must not emit month=NaN/day=NaN
        fireEvent.click(screen.getByRole('button', { name: /Por Día/i }));
        await waitFor(() => expect(api.get).toHaveBeenCalledTimes(3));
        const dateInput = screen.getByDisplayValue(getTodayArgentina());
        fireEvent.change(dateInput, { target: { value: '' } });
        expect(dateInput).toHaveValue(getTodayArgentina());
        expect(api.get).toHaveBeenCalledTimes(3);
    });

    it('clears wrong PIN from password input and does not persist invalid PIN to localStorage until 200 OK', async () => {
        localStorage.clear();
        api.get.mockRejectedValueOnce({ response: { status: 403 } });

        render(<ReportesPage />);

        const pinInput = screen.getByPlaceholderText('PIN numérico');
        fireEvent.change(pinInput, { target: { value: '9999' } });
        fireEvent.click(screen.getByRole('button', { name: 'Desbloquear' }));

        await waitFor(() =>
            expect(toast.error).toHaveBeenCalledWith('PIN incorrecto o no configurado.')
        );
        expect(pinInput).toHaveValue('');
        expect(localStorage.getItem('reportSecurityPin')).toBeNull();
        expect(screen.getByText(/Acceso Restringido/i)).toBeInTheDocument();

        api.get.mockResolvedValueOnce({ data: sampleStats });
        fireEvent.change(pinInput, { target: { value: '1234' } });
        fireEvent.click(screen.getByRole('button', { name: 'Desbloquear' }));

        await waitFor(() =>
            expect(screen.getByText(/RENDIMIENTO COMERCIAL/i)).toBeInTheDocument()
        );
        expect(localStorage.getItem('reportSecurityPin')).toBe('1234');
    });

    it('renders Sales waterfall, Sin margen copy, ud. netas, and CVD badges on return-only negative period', async () => {
        api.get.mockResolvedValueOnce({
            data: {
                rendimientoComercial: {
                    ...sampleStats.rendimientoComercial,
                    ingresosBrutos: 0,
                    reversasIngresos: -30000,
                    ingresosVentas: -30000,
                    costoBruto: 0,
                    recuperoCosto: -15000,
                    costoTotalVendido: -15000,
                    unidadesVendidasBrutas: 0,
                    unidadesDevueltas: 3,
                    productosVendidos: -3
                },
                flujoDeCaja: {
                    ...sampleStats.flujoDeCaja,
                    ingresosEfectivo: 0,
                    ingresosContado: 0,
                    ingresosDeudas: 0,
                    senasRecibidas: 0,
                    ingresosCheques: 0,
                    comprasEfectivo: 0,
                    reembolsosEfectivo: 10000,
                    egresosEfectivo: 10000,
                    gastosVariosBruto: 0,
                    gastosVariosAnulaciones: 0,
                    gastosVariosEfectivo: 0,
                    balanceNeto: -10000
                }
            }
        });

        render(<ReportesPage />);
        await screen.findByText(/RENDIMIENTO COMERCIAL/i);

        expect(screen.getByText('▼ Reversión neta')).toBeInTheDocument();
        expect(screen.getByText('▼ Pérdida neta')).toBeInTheDocument();
        expect(screen.getByText('Sin margen (ventas netas ≤ $0)')).toBeInTheDocument();
        expect(screen.getByText('ud. netas')).toBeInTheDocument();
        expect(screen.getByText('-3 ud.')).toBeInTheDocument();
        expect(screen.queryByText(/Margen comercial del 0\.0%/i)).not.toBeInTheDocument();
        expect(screen.queryByText(/-3 vendidos/i)).not.toBeInTheDocument();
    });

    it('renders negative net Gastos Varios with ▼ Reintegro gastos pill and Gastos anulados contra breakdown', async () => {
        api.get.mockResolvedValueOnce({
            data: {
                rendimientoComercial: sampleStats.rendimientoComercial,
                flujoDeCaja: {
                    ...sampleStats.flujoDeCaja,
                    gastosVariosBruto: 1500,
                    gastosVariosAnulaciones: -2500,
                    gastosVariosEfectivo: -1000,
                    balanceNeto: 89000
                }
            }
        });

        render(<ReportesPage />);
        await screen.findByText(/REPORTE DE CAJA/i);

        expect(screen.getByText('▼ Reintegro gastos')).toBeInTheDocument();
        expect(screen.getByText('Gastos registrados - Gastos anulados (reintegros)')).toBeInTheDocument();
        expect(screen.getByText('$ 1.500,00')).toBeInTheDocument();
        expect(screen.getByText('$ -2.500,00')).toBeInTheDocument();
        expect(screen.getByText('$ -1.000,00')).toBeInTheDocument();
    });

    it('highlights negative ingresosContado with refund-active and Dinero Entrante reversion pill', async () => {
        api.get.mockResolvedValueOnce({
            data: {
                rendimientoComercial: sampleStats.rendimientoComercial,
                flujoDeCaja: {
                    ...sampleStats.flujoDeCaja,
                    ingresosContado: -5000,
                    ingresosDeudas: 0,
                    senasRecibidas: 0,
                    ingresosCheques: 0,
                    ingresosEfectivo: -5000
                }
            }
        });

        render(<ReportesPage />);
        await screen.findByText(/REPORTE DE CAJA/i);

        expect(screen.getByText('▼ Reversión neta')).toBeInTheDocument();
        const contadoLabel = screen.getByText('Ventas al contado');
        expect(contadoLabel.parentElement.querySelector('strong')).toHaveClass('refund-active');
    });

    it('highlights negative ingresosCheques with refund-active and Dinero Entrante reversion pill', async () => {
        api.get.mockResolvedValueOnce({
            data: {
                rendimientoComercial: sampleStats.rendimientoComercial,
                flujoDeCaja: {
                    ...sampleStats.flujoDeCaja,
                    ingresosContado: 0,
                    ingresosDeudas: 0,
                    senasRecibidas: 0,
                    ingresosCheques: -12000,
                    ingresosEfectivo: -12000
                }
            }
        });

        render(<ReportesPage />);
        await screen.findByText(/REPORTE DE CAJA/i);

        expect(screen.getByText('▼ Reversión neta')).toBeInTheDocument();
        const chequesLabel = screen.getByText('Cheques cobrados');
        expect(chequesLabel.parentElement.querySelector('strong')).toHaveClass('refund-active');
    });
});
