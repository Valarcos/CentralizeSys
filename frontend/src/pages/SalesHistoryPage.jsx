import React, { useState, useEffect, useCallback, useRef } from 'react';
import api from '../services/api';
import { formatCurrency, formatDate, getTodayArgentina, getDaysAgoArgentina, toDateKeyArgentina } from '../utils/format';
import { isSupervisorRole, isRegisteredClientId } from '../utils/uiGuards';
import { logger } from '../utils/logger';
import SalesDetailModal from '../components/SalesDetailModal';
import ReversalChoiceModal from '../components/ReversalChoiceModal';
import PartialReturnModal from '../components/PartialReturnModal';
import { printVentaOrDeudaReceipt } from '../services/receiptService';
import toast from 'react-hot-toast';
import './SalesHistoryPage.css';

export default function SalesHistoryPage() {
    const isSupervisor = isSupervisorRole();
    // Default: Last 30 days
    const [startDate, setStartDate] = useState(() => getDaysAgoArgentina(30));
    const [endDate, setEndDate] = useState(() => getTodayArgentina());
    const [searchQuery, setSearchQuery] = useState('');

    const [page, setPage] = useState(0);
    const [pageSize] = useState(15);
    const [sales, setSales] = useState([]);
    const [totalPages, setTotalPages] = useState(0);
    const [totalElements, setTotalElements] = useState(0);
    const [loading, setLoading] = useState(true);
    const [selectedSale, setSelectedSale] = useState(null);
    const [saleToReturn, setSaleToReturn] = useState(null); // For PartialReturnModal
    const [paymentMethods, setPaymentMethods] = useState([]);
    const [isPrinting, setIsPrinting] = useState(false);
    const isPrintingRef = useRef(false);
    const isMounted = React.useRef(true);

    useEffect(() => {
        isMounted.current = true;
        return () => { isMounted.current = false; };
    }, []);

    useEffect(() => {
        const fetchPaymentMethods = async () => {
            try {
                const res = await api.get('/ventas/metodos-pago');
                if (isMounted.current) setPaymentMethods(res.data);
            } catch (error) {
                logger.error('[SalesHistoryPage::fetchPaymentMethods]', error);
            }
        };
        fetchPaymentMethods();
    }, []);

    const handleSearch = () => {
        if (validateDateRange(startDate, endDate, true)) {
            setPage(0);
            loadSales(0);
        }
    };

    const validateDateRange = (start, end, showToast = true) => {
        const d1 = new Date(start);
        const d2 = new Date(end);
        const diffTime = Math.abs(d2 - d1);
        const diffDays = Math.ceil(diffTime / (1000 * 60 * 60 * 24));

        if (d1 > d2) {
            if (showToast) toast.error("Fecha inicio no puede ser mayor a fin");
            return false;
        }
        if (diffDays > 60) {
            if (showToast) toast.error("El rango de fechas elegido no debe superar los 60 días");
            return false;
        }
        return true;
    };

    const loadSales = useCallback(async (pageOverride = null) => {
        setLoading(true);
        try {
            const currentPage = pageOverride !== null ? pageOverride : page;
            const params = {
                page: currentPage,
                size: pageSize,
            };

            // Override date filters if searchQuery is present
            const isSearching = searchQuery && searchQuery.trim().length > 0;
            if (isSearching) {
                params.searchParam = searchQuery.trim();
            } else {
                params.startDate = startDate;
                params.endDate = endDate;
            }

            const res = await api.get('/ventas', { params });
            if (!isMounted.current) return;
            // New PageResponse structure
            setSales(res.data.content);
            setTotalPages(res.data.totalPages);
            setTotalElements(res.data.totalElements);
        } catch (error) {
            logger.error('[SalesHistoryPage::loadSales]', error);
            const msg = error.response?.data?.message;
            if (msg) toast.error(msg);
        } finally {
            if (isMounted.current) setLoading(false);
        }
    }, [page, pageSize, startDate, endDate, searchQuery]);

    // Debounce the searchQuery changes to avoid spamming the backend
    useEffect(() => {
        const timeoutId = setTimeout(() => {
            loadSales();
        }, 300);
        return () => clearTimeout(timeoutId);
    }, [searchQuery, startDate, endDate, loadSales]);

    const handleOpenDetails = async (saleId) => {
        try {
            const res = await api.get(`/ventas/${saleId}`);
            // Check if there is a debt associated with this sale
            let debtorInfo = null;
            try {
                const deudorRes = await api.get(`/deudores/venta/${saleId}`, { silent: true });
                debtorInfo = deudorRes.data;
            } catch (err) {
                // 404 is expected when a sale has no associated debt; surface unexpected lookup failures in dev logs.
                if (err?.response?.status !== 404) {
                    logger.warn('[SalesHistoryPage::handleOpenDetails::deudorLookup]', err);
                }
            }
            if (isMounted.current) setSelectedSale({ ...res.data, debtorInfo });
        } catch (error) {
            logger.error('[SalesHistoryPage::handleOpenDetails]', error);
        }
    };
    const handlePrintDirect = async (saleId, printItems = true) => {
        if (isPrintingRef.current) return;
        isPrintingRef.current = true;
        setIsPrinting(true);
        try {
            await printVentaOrDeudaReceipt(saleId, { printItems, methods: paymentMethods });
        } catch (error) {
            logger.error('[SalesHistoryPage::handlePrintDirect]', error);
            toast.error('Error al generar el PDF. Intente abriendo el detalle.');
        } finally {
            isPrintingRef.current = false;
            if (isMounted.current) setIsPrinting(false);
        }
    };

    const [isCancelling, setIsCancelling] = useState(false);
    const isCancellingRef = useRef(false);
    const [cancelModalData, setCancelModalData] = useState(null);
    const [isLoadingCancelInfo, setIsLoadingCancelInfo] = useState(false);

    const openAnularModal = async (sale) => {
        if (isLoadingCancelInfo || isCancellingRef.current) return;
        setIsLoadingCancelInfo(true);
        try {
            // Single atomic GET /receipt includes server-computed totalLiquidPaid (handles DEVOLUCION / inactive methods omitted by /metodos-pago)
            const res = await api.get(`/ventas/${sale.id}/receipt`);
            const receipt = res.data;
            if (typeof receipt?.totalLiquidPaid !== 'number' || Number.isNaN(receipt.totalLiquidPaid)) {
                throw new Error('Respuesta incompleta del comprobante (totalLiquidPaid).');
            }
            const liquidPaid = Math.round(receipt.totalLiquidPaid * 100.0) / 100.0;
            if (isMounted.current) {
                setCancelModalData({
                    sale,
                    liquidPaid,
                    hasRegisteredClient: isRegisteredClientId(sale.clienteId)
                });
            }
        } catch (error) {
            logger.error('[SalesHistoryPage::openAnularModal]', error);
            toast.error('No se pudo verificar el estado de pagos de la venta.');
        } finally {
            if (isMounted.current) setIsLoadingCancelInfo(false);
        }
    };

    const confirmAnularVenta = async (tipoReembolso = null) => {
        if (!cancelModalData?.sale || isCancellingRef.current) return;
        isCancellingRef.current = true;
        setIsCancelling(true);
        try {
            await api.post(
                `/ventas/${cancelModalData.sale.id}/anular`,
                tipoReembolso ? { tipoReembolso } : {}
            );
            toast.success("Venta anulada exitosamente.");
            if (isMounted.current) setCancelModalData(null);
            loadSales();
        } catch (error) {
            logger.error('[SalesHistoryPage::confirmAnularVenta]', error);
            if (isMounted.current) setCancelModalData(null);
            loadSales();
        } finally {
            isCancellingRef.current = false;
            if (isMounted.current) setIsCancelling(false);
        }
    };

    return (
        <div className="history-page container">
            <div className="history-header-column">
                <div style={{ display: 'flex', alignItems: 'center', gap: '1rem', marginBottom: '1rem' }}>
                    <h1>Historial de Ventas</h1>
                    <div className="search-container" style={{ position: 'relative', display: 'flex', alignItems: 'center' }}>
                        <input
                            type="text"
                            value={searchQuery}
                            onChange={(e) => {
                                setSearchQuery(e.target.value);
                                setPage(0);
                            }}
                            placeholder="🔍 Buscar por cliente o ID..."
                            style={{ padding: '0.5rem', borderRadius: '4px', border: '1px solid #ccc', minWidth: '250px' }}
                        />
                        {searchQuery && (
                            <button
                                onClick={() => { setSearchQuery(''); setPage(0); }}
                                style={{ position: 'absolute', right: '5px', background: 'none', border: 'none', cursor: 'pointer', color: '#666' }}
                                aria-label="Limpiar búsqueda"
                            >
                                ✕
                            </button>
                        )}
                    </div>
                </div>

                {/* 1. Date Filters Row (Above Pagination) */}
                <div className="date-filters-row" style={{ opacity: searchQuery ? 0.5 : 1, pointerEvents: searchQuery ? 'none' : 'auto' }}>
                    <div className="filter-group">
                        <label>Desde:</label>
                        <input
                            type="date"
                            value={startDate}
                            onChange={(e) => setStartDate(e.target.value)}
                            className="date-filter"
                        />
                    </div>
                    <div className="filter-group">
                        <label>Hasta:</label>
                        <input
                            type="date"
                            value={endDate}
                            onChange={(e) => setEndDate(e.target.value)}
                            className="date-filter"
                        />
                    </div>
                    <button onClick={handleSearch} className="primary">
                        Filtrar
                    </button>
                </div>

                {/* 2. Pagination Row (Label Left | Buttons Right) */}
                <div className="pagination-row">
                    <span className="total-label">
                        Total: {totalElements} ventas
                    </span>

                    <div className="pagination-controls">
                        <button
                            onClick={() => setPage(p => p - 1)}
                            disabled={page === 0}
                            className="btn-pagination"
                        >
                            ← Anterior
                        </button>
                        <span className="page-indicator">
                            {page + 1} / {totalPages || 1}
                        </span>
                        <button
                            onClick={() => setPage(p => p + 1)}
                            disabled={page === (totalPages - 1) || totalPages === 0}
                            className="btn-pagination"
                        >
                            Siguiente →
                        </button>
                    </div>
                </div>
            </div>

            {loading ? (
                <p>Cargando ventas...</p>
            ) : (
                <>
                    <div className="table-responsive">
                        <table className="history-table">
                            <thead>
                            <tr>
                                <th>ID</th>
                                <th>Fecha</th>
                                <th>Cliente</th>
                                <th>Tipo</th>
                                <th>Cantidad Productos</th>
                                <th>Costo Total</th>
                                <th>Total</th>
                                <th>Acciones</th>
                            </tr>
                            </thead>
                            <tbody>
                            {/* Req 5: ANULADA rows receive a muted background class for clear visual distinction.
                                 "Ver" button always remains functional for auditing. The "Anular" button is replaced
                                 by a passive read-only label when the sale is already cancelled. */}
                            {(sales || []).map(sale => (
                                <tr key={sale.id} className={sale.estado === 'ANULADA' ? 'row-anulada' : ''}>
                                    <td data-label="ID">#{sale.id}</td>
                                    <td data-label="Fecha">{formatDate(sale.fecha)}</td>
                                    <td data-label="Cliente">{sale.clienteNombre || 'Consumidor Final'}</td>
                                    <td data-label="Tipo">
                                            <span className={`badge ${sale.tipoVenta === 'MAYORISTA' ? 'badge-wholesale' : 'badge-retail'}`}>
                                                {sale.tipoVenta || 'ESTÁNDAR'}
                                            </span>
                                    </td>
                                    <td data-label="Cantidad Productos" style={{textAlign: 'center'}}>{sale.cantidadProductos ?? sale.cantidad_productos ?? 0}</td>
                                    <td data-label="Costo Total" className="amount-cell">{formatCurrency(sale.costoTotal)}</td>
                                    <td data-label="Total" className="amount-cell">{formatCurrency(sale.totalVenta)}</td>
                                    <td data-label="Acciones">
                                        <div className="action-buttons">
                                            <div className="action-buttons-row">
                                                <button className="btn-details" onClick={() => handleOpenDetails(sale.id)}>
                                                    👁️ Ver Detalle
                                                </button>
                                                <button
                                                    className="btn-print"
                                                    onClick={() => handlePrintDirect(sale.id, true)}
                                                    disabled={isPrinting}
                                                    title="Imprimir Remito Completo"
                                                >
                                                    🖨️ Imprimir
                                                </button>
                                                <button
                                                    className="btn-print"
                                                    style={{ backgroundColor: '#6366f1', border: '1px solid #4f46e5' }}
                                                    onClick={() => handlePrintDirect(sale.id, false)}
                                                    disabled={isPrinting}
                                                    title="Imprimir resumen de pagos únicamente"
                                                >
                                                    📄 Pagos
                                                </button>
                                            </div>
                                            <div className="action-buttons-row">
                                                {sale.estado === 'ANULADA' || sale.estado === 'DEVUELTA_TOTAL' ? (
                                                    <span
                                                        className={sale.estado === 'DEVUELTA_TOTAL' ? 'label-devuelta-total' : 'label-cancelada'}
                                                        style={{ width: '100%', textAlign: 'center' }}
                                                    >
                                                        {sale.estado === 'DEVUELTA_TOTAL' ? 'DEV. TOTAL' : 'CANCELADA'}
                                                    </span>
                                                ) : (
                                                    <>
                                                        {sale.estado === 'DEVUELTA_PARCIAL' && (
                                                            <span className="label-devuelta-parcial" style={{background: '#fef3c7', color: '#92400e', padding: '0.4rem 0.5rem', borderRadius: '4px', fontWeight: 'bold', fontSize: '0.75rem'}}>DEV. PARCIAL</span>
                                                        )}
                                                        <button
                                                            className="btn-return"
                                                            onClick={() => setSaleToReturn(sale)}
                                                            title="Registrar devolución parcial o total"
                                                        >
                                                            ↩ Devolver
                                                        </button>
                                                        {sale.estado !== 'DEVUELTA_PARCIAL' && (() => {
                                                            const anularLocked = !isSupervisor && toDateKeyArgentina(sale.fecha) < getTodayArgentina();
                                                            return (
                                                                <button
                                                                    className="btn-delete"
                                                                    disabled={isLoadingCancelInfo || anularLocked}
                                                                    title={anularLocked ? 'Solo un Administrador o Dueño puede anular ventas de días anteriores.' : 'Anular venta'}
                                                                    onClick={() => openAnularModal(sale)}
                                                                >
                                                                    ❌ Anular
                                                                </button>
                                                            );
                                                        })()}
                                                    </>
                                                )}
                                            </div>
                                        </div>
                                    </td>
                                </tr>
                            ))}
                            {sales.length === 0 && (
                                <tr>
                                    <td colSpan="8" style={{ textAlign: 'center' }}>No se encontraron ventas en este período.</td>
                                </tr>
                            )}
                            </tbody>
                        </table>


                    </div>


                    {/* Bottom Pagination - Aligned Right */}
                    {totalPages > 1 && (
                        <div className="pagination-controls bottom-pagination">
                            <button
                                onClick={() => setPage(p => p - 1)}
                                disabled={page === 0}
                                className="btn-pagination"
                            >
                                ← Anterior
                            </button>
                            <span className="page-indicator">
                                {page + 1} / {totalPages || 1}
                            </span>
                            <button
                                onClick={() => setPage(p => p + 1)}
                                disabled={page === (totalPages - 1) || totalPages === 0}
                                className="btn-pagination"
                            >
                                Siguiente →
                            </button>
                        </div>
                    )}
                </>
            )}

            {selectedSale && (
                <SalesDetailModal
                    sale={selectedSale}
                    onClose={() => setSelectedSale(null)}
                    printMode={selectedSale.debtorInfo ? 'debtor' : 'ticket'}
                    debtorInfo={selectedSale.debtorInfo}
                />
            )}

            <PartialReturnModal
                isOpen={!!saleToReturn}
                sale={saleToReturn}
                onClose={() => setSaleToReturn(null)}
                onSuccess={loadSales}
            />

            <ReversalChoiceModal
                isOpen={!!cancelModalData}
                title={`Anular Venta #${cancelModalData?.sale?.id || ''}`}
                clientName={cancelModalData?.sale?.clienteNombre || 'Consumidor Final'}
                totalAmount={cancelModalData?.sale?.totalVenta ?? 0}
                liquidPaid={cancelModalData?.liquidPaid ?? 0}
                hasRegisteredClient={cancelModalData?.hasRegisteredClient ?? false}
                onConfirm={confirmAnularVenta}
                onCancel={() => setCancelModalData(null)}
                isSubmitting={isCancelling}
            />
        </div>
    );
}
