import { useState, useEffect, useRef, useCallback } from 'react';
import { useBlocker, useNavigate, useLocation } from 'react-router-dom';
import api from '../services/api';
import { formatCurrency, formatDate, formatDateOnly, formatTimeArgentina, toDateKeyArgentina, getTodayArgentina } from '../utils/format';
import toast from 'react-hot-toast';
import SalesDetailModal from '../components/SalesDetailModal';
import ConfirmationModal from '../components/ConfirmationModal';
import ReversalChoiceModal from '../components/ReversalChoiceModal';
import FinalizeConfirmationModal from '../components/FinalizeConfirmationModal';
import CobrarChequesModal from '../components/CobrarChequesModal';
import CheckoutChequeModal from '../components/CheckoutChequeModal';
import { printDeudaReceipt, printPendingReceipt, printVentaReceipt } from '../services/receiptService';
import { blockNonNumericKeys, sanitizeNumericPaste, enforceMoneyFormat } from '../utils/numericInput';
import { APP_REVALIDATE_EVENT } from '../utils/appEvents';
import { getApiErrorMessage } from '../utils/apiError';
import {
    isUserInteracting,
    isSupervisorRole,
    isRegisteredClientId,
    isSelectablePaymentMethod,
    ACRONIMO_SALDO
} from '../utils/uiGuards';
import { logger } from '../utils/logger';
import {
    PENDING_SALES_CHANNEL,
    MSG_PENDING_UPDATED,
    PENDING_UPDATE_KIND_CART_OR_STATUS,
    PENDING_UPDATE_KIND_PAYMENT,
    probeSameBrowserEditingTab,
    buildEditPresenceUrl
} from '../utils/pendingSaleActions';
import './CobrosYPedidosPage.css'; // Dedicated CSS for Pending Sales

// Context-sized for ~4 concurrent users on a GCP e2-small: ~2.6 requests/min company-wide.
const AUTO_REFRESH_INTERVAL_MS = 90000; // Visibility-aware polling period
const MIN_AUTO_REFRESH_GAP_MS = 30000;  // Skip an automatic refresh if any fetch finished more recently
// Same-browser cross-tab channel consumed by VentaPage when a pending sale is being edited

export default function CobrosYPedidosPage() {
    const isSupervisor = isSupervisorRole();
    const location = useLocation();
    const navigate = useNavigate();
    const [items, setItems] = useState([]);
    // 'ALL' | 'CHEQUE' | 'PEDIDO'  — NOTE: old FIADO rows stay as 'FIADO' in DB; CHEQUE is the new discriminator
    const [filterType, setFilterType] = useState(location.state?.filter || 'ALL');
    const [sortConfig, setSortConfig] = useState({ key: 'fecha_creacion', direction: 'desc' });
    const [searchQuery, setSearchQuery] = useState('');
    const [loading, setLoading] = useState(true);
    const isMounted = useRef(true);
    const [isRefreshing, setIsRefreshing] = useState(false);
    const isRefreshingRef = useRef(false);
    const [lastUpdatedAt, setLastUpdatedAt] = useState(null);
    const [refreshFailed, setRefreshFailed] = useState(false);
    const lastFetchFinishedAtRef = useRef(0);
    const isBusyRef = useRef(false);

    // Pagination state
    const [page, setPage] = useState(0);
    const pageSize = 15;
    // CobrarChequesModal state
    const [showCobrarChequesModal, setShowCobrarChequesModal] = useState(false);
    const [cobrarChequesItem, setCobrarChequesItem] = useState(null);

    const broadcastPendingUpdate = useCallback((ventaId, kind = PENDING_UPDATE_KIND_CART_OR_STATUS) => {
        if (typeof BroadcastChannel === 'undefined' || !ventaId) return;
        try {
            const channel = new BroadcastChannel(PENDING_SALES_CHANNEL);
            channel.postMessage({ type: MSG_PENDING_UPDATED, ventaId: Number(ventaId), kind });
            channel.close();
        } catch (err) {
            logger.warn('[CobrosYPedidosPage::broadcastPendingUpdate]', { err });
        }
    }, []);

    // Auto-scroll and highlight logic after editing
    useEffect(() => {
        if (!loading && items.length > 0 && location.state?.highlightedSaleId) {
            const rowId = `sale-row-${location.state.highlightedSaleId}`;
            const rowElement = document.getElementById(rowId);

            if (rowElement) {
                // Small timeout ensures the DOM is fully rendered/painted before scrolling
                setTimeout(() => {
                    rowElement.scrollIntoView({ behavior: 'smooth', block: 'center' });
                    rowElement.classList.add('highlight-row');

                    // Remove highlight class after animation finishes
                    setTimeout(() => {
                        rowElement.classList.remove('highlight-row');
                    }, 3000);

                    // Clear the state so it doesn't happen again on normal reload/navigation
                    navigate(location.pathname, { replace: true, state: {} });
                }, 100);
            }
        }
    }, [loading, items, location, navigate]);

    // Modals
    const [selectedItem, setSelectedItem] = useState(null);
    const [showPayModal, setShowPayModal] = useState(false);
    const [viewSale, setViewSale] = useState(null);
    const [viewItemInfo, setViewItemInfo] = useState(null);
    const [isLoadingSale, setIsLoadingSale] = useState(false);
    const [isOpeningEdit, setIsOpeningEdit] = useState(false);
    const isOpeningEditRef = useRef(false);
    const [pendingEditWarning, setPendingEditWarning] = useState(null);
    const [isSubmitting, setIsSubmitting] = useState(false);
    const isSubmittingRef = useRef(false);
    const [isPrinting, setIsPrinting] = useState(false);
    const isPrintingRef = useRef(false);

    // Confirmation Modals
    const [itemToFinalize, setItemToFinalize] = useState(null);
    const [showFinalizeModal, setShowFinalizeModal] = useState(false);
    const [finalizeError, setFinalizeError] = useState(null);
    const [confirmModalConfig, setConfirmModalConfig] = useState(null);

    const [paymentMethods, setPaymentMethods] = useState([]);
    const [payments, setPayments] = useState([]); // Array of { methodId, methodName, amount, note }
    const [historicalPayments, setHistoricalPayments] = useState([]);
    const [selectedMethodId, setSelectedMethodId] = useState('');
    const [paymentAmount, setPaymentAmount] = useState('');
    const [paymentNote, setPaymentNote] = useState('');

    // Epic 2: Cheque integration in generic payment modal
    const [showChequeModal, setShowChequeModal] = useState(false);
    const [pendingChequeAmount, setPendingChequeAmount] = useState(0);
    const [historicalCheques, setHistoricalCheques] = useState([]);
    const [chequeSelectedMethods, setChequeSelectedMethods] = useState({});

    // Batch operations state for Confirmar Pago
    const [queuedPaymentsToRemove, setQueuedPaymentsToRemove] = useState([]);
    const [queuedChequesToCobrar, setQueuedChequesToCobrar] = useState([]);
    const [queuedChequesToRemove, setQueuedChequesToRemove] = useState([]);
    const [queuedChequesToCancelarCobro, setQueuedChequesToCancelarCobro] = useState([]);

    const paymentAmountRef = useRef(null);
    const pagoModalRef = useRef(null);
    const paymentsListRef = useRef(null);
    const historicalPaymentsListRef = useRef(null);
    const historicalChequesListRef = useRef(null);

    useEffect(() => {
        if (paymentsListRef.current) paymentsListRef.current.scrollTop = paymentsListRef.current.scrollHeight;
    }, [payments.length]);

    useEffect(() => {
        if (historicalPaymentsListRef.current) historicalPaymentsListRef.current.scrollTop = historicalPaymentsListRef.current.scrollHeight;
    }, [historicalPayments.length]);

    useEffect(() => {
        if (historicalChequesListRef.current) historicalChequesListRef.current.scrollTop = historicalChequesListRef.current.scrollHeight;
    }, [historicalCheques.length]);

    // Focus Trap for Pago Modal
    useEffect(() => {
        const handleKeyDown = (e) => {
            if (e.key === 'Tab' && pagoModalRef.current && showPayModal && !showChequeModal) {
                const focusableElements = pagoModalRef.current.querySelectorAll(
                    'button, [href], input, select, textarea, [tabindex]:not([tabindex="-1"])'
                );
                if (focusableElements.length === 0) return;

                const firstElement = focusableElements[0];
                const lastElement = focusableElements[focusableElements.length - 1];

                if (e.shiftKey) {
                    if (document.activeElement === firstElement) {
                        lastElement.focus();
                        e.preventDefault();
                    }
                } else {
                    if (document.activeElement === lastElement) {
                        firstElement.focus();
                        e.preventDefault();
                    }
                }
            }
        };

        if (showPayModal) {
            document.addEventListener('keydown', handleKeyDown);
        }
        return () => {
            document.removeEventListener('keydown', handleKeyDown);
        };
    }, [showPayModal, showChequeModal]);


    const [itemToCancel, setItemToCancel] = useState(null);

    const blocker = useBlocker(showPayModal && payments.length > 0);
    useEffect(() => {
        if (blocker.state === 'blocked') {
            setConfirmModalConfig({
                title: '⚠️ Salir de la página',
                message: 'Tiene pagos sin confirmar que se perderán si abandona esta página. ¿Desea salir de todas formas?',
                confirmText: 'Salir sin guardar',
                cancelText: 'Permanecer aquí',
                isWarning: true,
                onConfirm: () => {
                    setConfirmModalConfig(null);
                    blocker.proceed();
                },
                onCancel: () => {
                    setConfirmModalConfig(null);
                    blocker.reset();
                }
            });
        }
    }, [blocker]);

    const fetchItems = async () => {
        try {
            const response = await api.get('/cobros-y-pedidos');
            if (isMounted.current) {
                setItems(response.data);
                setLastUpdatedAt(new Date());
                setRefreshFailed(false);
            }
        } catch {
            // Error handled by global api interceptor
            if (isMounted.current) setRefreshFailed(true);
        } finally {
            lastFetchFinishedAtRef.current = Date.now();
            if (isMounted.current) setLoading(false);
        }
    };

    // Non-overlapping refresh used by the manual button (silent=false) and the automatic
    // triggers (silent=true: no error toast every cycle; failure is surfaced by refreshFailed).
    const refreshItems = useCallback(async ({ silent = false } = {}) => {
        if (isRefreshingRef.current) return;
        isRefreshingRef.current = true;
        if (isMounted.current) setIsRefreshing(true);
        try {
            const response = await api.get('/cobros-y-pedidos', silent ? { silent: true } : undefined);
            if (isMounted.current) {
                setItems(response.data);
                setLastUpdatedAt(new Date());
                setRefreshFailed(false);
            }
        } catch {
            // Visible failure: stale-data indicator (manual refreshes also get the global toast)
            if (isMounted.current) setRefreshFailed(true);
        } finally {
            lastFetchFinishedAtRef.current = Date.now();
            isRefreshingRef.current = false;
            if (isMounted.current) setIsRefreshing(false);
        }
    }, []);

    const fetchPaymentMethods = async () => {
        try {
            const res = await api.get('/ventas/metodos-pago');
            if (isMounted.current) setPaymentMethods(res.data);
        } catch (error) {
            console.error("Error loading payment methods:", error);
        }
    };

    useEffect(() => {
        isMounted.current = true;
        fetchItems();
        fetchPaymentMethods();
        return () => { isMounted.current = false; };
    }, []);

    // Mirrors "user is operating" state into a ref (written in an effect, never during render)
    // so the long-lived timer/event subscription below always reads fresh values without re-subscribing.
    useEffect(() => {
        isBusyRef.current = loading || isSubmitting || isLoadingSale || isOpeningEdit || isPrinting
            || showPayModal || showChequeModal || showFinalizeModal || showCobrarChequesModal
            || Boolean(itemToCancel) || Boolean(viewSale) || Boolean(confirmModalConfig) || Boolean(pendingEditWarning);
    }, [loading, isSubmitting, isLoadingSale, isOpeningEdit, isPrinting, showPayModal, showChequeModal,
        showFinalizeModal, showCobrarChequesModal, itemToCancel, viewSale, confirmModalConfig, pendingEditWarning]);

    // Visibility-aware smart polling + global revalidation (event emitted by AppLayout).
    // Guards: any modal open in DOM (.modal-overlay via isUserInteracting), hidden tab, user operating/submitting, and minimum gap.
    useEffect(() => {
        const autoRefresh = () => {
            if (isUserInteracting() || isBusyRef.current || isSubmittingRef.current) return;
            if (Date.now() - lastFetchFinishedAtRef.current < MIN_AUTO_REFRESH_GAP_MS) return;
            refreshItems({ silent: true });
        };

        const intervalId = setInterval(autoRefresh, AUTO_REFRESH_INTERVAL_MS);
        window.addEventListener(APP_REVALIDATE_EVENT, autoRefresh);

        return () => {
            clearInterval(intervalId);
            window.removeEventListener(APP_REVALIDATE_EVENT, autoRefresh);
        };
    }, [refreshItems]);

    const handleOpenPayment = async (item) => {
        // Blueprint §4&5: CHEQUE tipo opens the dedicated installment cobro modal.
        if (item.tipo === 'CHEQUE') {
            setCobrarChequesItem(item);
            setShowCobrarChequesModal(true);
            return;
        }
        setSelectedItem(item);
        setPayments([]);
        setSelectedMethodId('');
        setPaymentAmount('');
        setPaymentNote('');
        setShowPayModal(true);
        setHistoricalPayments([]);
        setHistoricalCheques([]);
        setChequeSelectedMethods({});
        setQueuedPaymentsToRemove([]);
        setQueuedChequesToCobrar([]);
        setQueuedChequesToRemove([]);
        setQueuedChequesToCancelarCobro([]);
        try {
            const endpoint = item.tipo === 'FIADO'
                ? `/deudores/${item.id_referencia}/pagos`
                : `/ventas/${item.id_referencia}/pagos`;
            const res = await api.get(endpoint);
            if (isMounted.current) setHistoricalPayments(res.data.filter(p => !p.anulado));

            // Epic 2: Fetch attached cheques to manage them from this same modal
            const ventaId = item.tipo === 'FIADO' ? item.venta_id : item.id_referencia;
            try {
                const chequesRes = await api.get(`/alertas/cheques/venta/${ventaId}`);
                if (!isMounted.current) return;
                const activeCheques = chequesRes.data.filter(c => c.estado !== 'ANULADA');
                setHistoricalCheques(activeCheques);

                const methods = {};
                activeCheques.forEach(c => {
                    if (c.estado === 'PENDIENTE') methods[c.id] = '';
                });
                setChequeSelectedMethods(methods);
            } catch (err) {
                console.error("Error fetching cheques", err);
            }
        } catch (error) {
            console.error("Error fetching historical payments/cheques", error);
        }
    };

    const handleCobrarCheque = async (cheque) => {
        const metodoPagoId = chequeSelectedMethods[cheque.id];
        if (!metodoPagoId) {
            toast.error('Seleccione un método de pago para cobrar este cheque.');
            return;
        }

        const metodoNombre = paymentMethods.find(m => m.id === parseInt(metodoPagoId))?.descripcion;

        // Queue operation locally
        setQueuedChequesToCobrar(prev => [
            ...prev.filter(q => q.chequeId !== cheque.id),
            { chequeId: cheque.id, metodoPagoId: parseInt(metodoPagoId) }
        ]);
        setHistoricalCheques(prev => prev.map(c =>
            c.id === cheque.id ? { ...c, estado: 'COBRADO', metodoPagoNombre: metodoNombre } : c
        ));
    };

    const handleRemoveCheque = (cheque) => {
        const isCobrado = cheque.estado === 'COBRADO';
        setConfirmModalConfig({
            title: isCobrado ? 'Anular Cheque Cobrado' : 'Eliminar Cheque',
            message: isCobrado ? `¿Está seguro de que desea anular este cheque cobrado de $${cheque.monto.toFixed(2)}? Esta acción revertirá también el pago asociado registrado en la venta.` : `¿Está seguro de que desea eliminar este cheque de $${cheque.monto.toFixed(2)} de la venta de forma permanente?`,
            confirmText: isCobrado ? 'Anular Cheque y Pago' : 'Eliminar Cheque',
            cancelText: 'Cancelar',
            isWarning: true,
            onConfirm: () => {
                const linkedPaymentId = cheque.pagoVentaId || cheque.pago_venta_id || cheque.pagoDeudaId || cheque.pago_deuda_id;
                setQueuedChequesToRemove(prev => prev.includes(cheque.id) ? prev : [...prev, cheque.id]);
                setQueuedChequesToCancelarCobro(prev => prev.filter(id => id !== cheque.id));
                setQueuedChequesToCobrar(prev => prev.filter(q => q.chequeId !== cheque.id));
                setHistoricalCheques(prev => prev.filter(c => c.id !== cheque.id));
                if (linkedPaymentId) {
                    setHistoricalPayments(prev => prev.filter(p => Number(p.id) !== Number(linkedPaymentId)));
                }
                setConfirmModalConfig(null);
            },
            onCancel: () => setConfirmModalConfig(null)
        });
    };

    const handleCancelarCobroCheque = (cheque) => {
        setConfirmModalConfig({
            title: 'Deshacer Cobro de Cheque',
            message: `¿Está seguro de que desea deshacer el cobro de este cheque de $${cheque.monto.toFixed(2)} y revertirlo a estado pendiente?`,
            confirmText: 'Deshacer Cobro',
            cancelText: 'Cancelar',
            isWarning: true,
            onConfirm: () => {
                const isQueuedCobroOnly = queuedChequesToCobrar.some(q => q.chequeId === cheque.id);
                if (isQueuedCobroOnly) {
                    setQueuedChequesToCobrar(prev => prev.filter(q => q.chequeId !== cheque.id));
                } else {
                    setQueuedChequesToCancelarCobro(prev =>
                        prev.includes(cheque.id) ? prev : [...prev, cheque.id]
                    );
                }

                setHistoricalCheques(prev => prev.map(c =>
                    c.id === cheque.id ? { ...c, estado: 'PENDIENTE', metodoPagoNombre: undefined } : c
                ));
                setChequeSelectedMethods(prev => ({
                    ...prev,
                    [cheque.id]: ''
                }));

                const linkedPaymentId = cheque.pagoVentaId || cheque.pago_venta_id || cheque.pagoDeudaId || cheque.pago_deuda_id;
                if (linkedPaymentId) {
                    setHistoricalPayments(prev => prev.filter(p => Number(p.id) !== Number(linkedPaymentId)));
                }

                setConfirmModalConfig(null);
            },
            onCancel: () => setConfirmModalConfig(null)
        });
    };

    const handleAddPayment = () => {
        if (!selectedMethodId) return toast.error("Seleccione un método de pago");
        if (!paymentAmount || parseFloat(paymentAmount) <= 0) return toast.error("Monto inválido");

        const method = paymentMethods.find(m => m.id === parseInt(selectedMethodId));
        const amount = parseFloat(paymentAmount);

        const currentTotal = payments.reduce((sum, p) => sum + p.amount, 0);
        const remaining = selectedItem.saldo_restante - currentTotal;

        if (amount > remaining + 0.01) {
            toast.error(`El monto excede el saldo restante (${formatCurrency(remaining)})`);
            return;
        }

        setPayments([...payments, {
            methodId: method.id,
            methodName: method.descripcion,
            amount: amount,
            observaciones: paymentNote,
            _internalId: Date.now() + Math.random()
        }]);

        setSelectedMethodId('');
        setPaymentAmount('');
        setPaymentNote('');
    };

    const handleChequesConfirm = (cheques) => {
        const method = paymentMethods.find(m => m.id === parseInt(selectedMethodId));

        const newPayments = cheques.map(c => ({
            methodId: method.id,
            methodName: method.descripcion,
            amount: parseFloat(c.monto),
            fechaCobro: c.fechaCobro,
            observaciones: formatDateOnly(c.fechaCobro),
            _internalId: Date.now() + Math.random()
        }));

        setPayments([...payments, ...newPayments]);
        setShowChequeModal(false);
        setSelectedMethodId('');
        setPaymentAmount('');
        setPaymentNote('');
    };

    const handleRemovePayment = (internalId) => {
        setPayments(payments.filter(p => p._internalId !== internalId));
    };

    const cancelHistoricalPayment = (pagoId) => {
        setConfirmModalConfig({
            title: 'Eliminar Pago',
            message: '¿Está seguro de que desea eliminar permanentemente este pago de la venta?',
            confirmText: 'Eliminar Pago',
            cancelText: 'Cancelar',
            isWarning: true,
            onConfirm: () => {
                setQueuedPaymentsToRemove(prev => [...prev, pagoId]);
                setHistoricalPayments(prev => prev.filter(p => p.id !== pagoId && p.id_pago_deudor !== pagoId));
                setConfirmModalConfig(null);
            },
            onCancel: () => setConfirmModalConfig(null)
        });
    };

    const handleRegisterPayment = async () => {
        if (isSubmittingRef.current || isSubmitting) return;
        if (payments.length === 0 && queuedPaymentsToRemove.length === 0 && queuedChequesToCobrar.length === 0 && queuedChequesToRemove.length === 0 && queuedChequesToCancelarCobro.length === 0) {
            return toast.error("No hay cambios para registrar");
        }

        const affectedSaleId = selectedItem?.tipo === 'PEDIDO'
            ? selectedItem.id_referencia
            : selectedItem?.venta_id;

        try {
            isSubmittingRef.current = true;
            setIsSubmitting(true);
            // 1. Process historical payment deletions
            for (const pagoId of queuedPaymentsToRemove) {
                if (selectedItem.tipo === 'FIADO') {
                    await api.post(`/deudores/pagos/${pagoId}/cancelar`);
                } else {
                    await api.delete(`/ventas/${selectedItem.id_referencia}/pagos/${pagoId}`);
                }
            }

            // 2. Process queued cheque cobro reversals (before deletions/re-cashing)
            for (const chequeId of queuedChequesToCancelarCobro) {
                if (!queuedChequesToRemove.includes(chequeId)) {
                    await api.post(`/alertas/cheques/${chequeId}/cancelar-cobro`);
                }
            }

            // 3. Process cheque logical deletions
            for (const chequeId of queuedChequesToRemove) {
                await api.delete(`/alertas/cheques/${chequeId}`);
            }

            // 4. Process cheque cashing
            for (const chequeOp of queuedChequesToCobrar) {
                await api.post(`/alertas/cheques/${chequeOp.chequeId}/cobrar`, null, { params: { metodoPagoId: chequeOp.metodoPagoId } });
            }

            // 5. Process new payments additions
            if (payments.length > 0) {
                const payload = payments.map(p => ({
                    montoPago: p.amount,
                    metodoPagoId: p.methodId,
                    observaciones: p.observaciones,
                    fechaCobro: p.fechaCobro // If present, it routes to alertas_cheques
                }));

                if (selectedItem.tipo === 'FIADO') {
                    // Classic debtor: id_referencia is the deudor record ID
                    await api.post(`/deudores/${selectedItem.id_referencia}/pagar`, payload);
                } else if (selectedItem.tipo === 'CHEQUE') {
                    // Cheque installment: id_referencia is the alertas_cheques record ID.
                    const metodoPagoId = payload[0]?.metodoPagoId;
                    await api.post(`/alertas/cheques/${selectedItem.id_referencia}/cobrar`, null, { params: { metodoPagoId } });
                } else {
                    // PEDIDO: id_referencia is the venta ID
                    await api.post(`/ventas/${selectedItem.id_referencia}/pagos`, payload);
                }
            }

            broadcastPendingUpdate(affectedSaleId, PENDING_UPDATE_KIND_PAYMENT);
            toast.success("Cambios aplicados exitosamente");
            await fetchItems();
            if (isMounted.current) setShowPayModal(false);
        } catch (error) {
            logger.error('[CobrosYPedidosPage::handleRegisterPayment]', { error, affectedSaleId });
            // Earlier steps of the sequence may already have committed: notify open editors too
            broadcastPendingUpdate(affectedSaleId, PENDING_UPDATE_KIND_PAYMENT);
            // Error handled by global api interceptor
            await fetchItems(); // refresh state to avoid desync
        } finally {
            isSubmittingRef.current = false;
            if (isMounted.current) setIsSubmitting(false);
        }
    };

    const totalPaid = payments.reduce((sum, p) => sum + p.amount, 0);
    const remainingDebt = selectedItem ? Math.max(0, selectedItem.saldo_restante - totalPaid) : 0;
    const availableMethods = paymentMethods.filter(m => {
        if (!isSelectablePaymentMethod(m)) return false;
        const acronimo = (m.acronimo || '').toUpperCase();

        if (acronimo === ACRONIMO_SALDO && (!selectedItem || !selectedItem.cliente_id)) {
            return false;
        }

        return true;
    });

    const handleViewDetails = async (item) => {
        setIsLoadingSale(true);
        try {
            let response;
            if (item.tipo === 'FIADO') {
                // For FIADO, id_referencia is debtor id, we need to fetch the debtor to get ventaId
                if (item.venta_id) {
                    response = await api.get(`/ventas/${item.venta_id}`);
                } else {
                    throw new Error("Deuda no encontrada");
                }
            } else if (item.tipo === 'CHEQUE') {
                // For CHEQUE, venta_id holds the sale ID
                response = await api.get(`/ventas/${item.venta_id}`);
            } else {
                // For PEDIDO, we can use the pending sale endpoint
                response = await api.get(`/ventas/${item.id_referencia}`);
            }
            if (!isMounted.current) return;
            setViewSale(response?.data);
            setViewItemInfo(item);
        } catch {
            toast.error("Error al cargar detalles");
        } finally {
            if (isMounted.current) setIsLoadingSale(false);
        }
    };

    // Shared print runner: double-submit guard + loading toast + error feedback.
    const runPrint = async ({ toastId, loadingMsg, successMsg, errorMsg, print }) => {
        if (isPrintingRef.current) return;
        isPrintingRef.current = true;
        if (isMounted.current) setIsPrinting(true);
        try {
            toast.loading(loadingMsg, { id: toastId });
            await print();
            toast.success(successMsg, { id: toastId });
        } catch (error) {
            console.error(errorMsg, error);
            toast.error(errorMsg, { id: toastId });
        } finally {
            isPrintingRef.current = false;
            if (isMounted.current) setIsPrinting(false);
        }
    };

    const handlePrintDebtor = async (item, printItems = true) => {
        if (item.tipo !== 'FIADO') {
            toast.error("La impresión de recibo sólo está disponible para deudas (Fiados).");
            return;
        }
        await runPrint({
            toastId: 'print-toast',
            loadingMsg: 'Generando recibo...',
            successMsg: 'Recibo generado.',
            errorMsg: 'Error al generar el PDF de deuda',
            print: () => printDeudaReceipt(item.id_referencia, { printItems, methods: paymentMethods })
        });
    };

    const handlePrintPedido = async (item, printItems = true) => {
        await runPrint({
            toastId: 'print-pedido-toast',
            loadingMsg: 'Generando recibo de pedido...',
            successMsg: 'Recibo de pedido generado.',
            errorMsg: 'Error al generar el PDF de pedido',
            print: () => printPendingReceipt(item.id_referencia, { printItems, methods: paymentMethods })
        });
    };

    // CHEQUE rows: id_referencia is the cheque id, the parent sale id lives in venta_id.
    const handlePrintChequeSale = async (item, printItems = true) => {
        await runPrint({
            toastId: 'print-cheque-toast',
            loadingMsg: 'Generando recibo de venta con cheques...',
            successMsg: 'Recibo de venta generado.',
            errorMsg: 'Error al generar el PDF de la venta con cheques',
            print: () => printVentaReceipt(item.venta_id, { printItems, methods: paymentMethods })
        });
    };

    const handleFinalizarPedido = (item) => {
        setFinalizeError(null);
        setItemToFinalize(item);
        setShowFinalizeModal(true);
    };

    const confirmFinalizePedido = async () => {
        if (!itemToFinalize || isSubmittingRef.current || isSubmitting) return;
        try {
            isSubmittingRef.current = true;
            if (isMounted.current) setIsSubmitting(true);
            setFinalizeError(null);
            // silent: the inline banner is the single, in-context feedback (no duplicate toast behind the overlay)
            await api.post(`/ventas/${itemToFinalize.id_referencia}/finalizar`, null, { silent: true });
            broadcastPendingUpdate(itemToFinalize.id_referencia);
            toast.success("Pedido finalizado con éxito.");
            await fetchItems();
            if (isMounted.current) {
                setShowFinalizeModal(false);
                setItemToFinalize(null);
            }
        } catch (error) {
            if (isMounted.current) {
                setFinalizeError(getApiErrorMessage(error, 'Error al finalizar el pedido. Compruebe los pagos o el estado del pedido.'));
            }
            await fetchItems();
        } finally {
            isSubmittingRef.current = false;
            if (isMounted.current) setIsSubmitting(false);
        }
    };

    const handleCancelarPedido = (item) => {
        setItemToCancel(item);
    };

    const confirmCancelPedido = async (tipoReembolso = null) => {
        if (!itemToCancel || isSubmittingRef.current || isSubmitting) return;
        try {
            isSubmittingRef.current = true;
            if (isMounted.current) setIsSubmitting(true);
            await api.post(
                `/ventas/${itemToCancel.id_referencia}/cancelar`,
                tipoReembolso ? { tipoReembolso } : {}
            );
            broadcastPendingUpdate(itemToCancel.id_referencia);
            toast.success("Pedido cancelado exitosamente. Stock retornado.");
            await fetchItems();
        } catch (error) {
            logger.error('[CobrosYPedidosPage::confirmCancelPedido]', { error, itemToCancel });
            // Error handled by global api interceptor
            await fetchItems();
        } finally {
            if (isMounted.current) {
                setItemToCancel(null);
                isSubmittingRef.current = false;
                setIsSubmitting(false);
            } else {
                isSubmittingRef.current = false;
            }
        }
    };

    const openSaleInEditor = async (saleData) => {
        await Promise.resolve(api.put(buildEditPresenceUrl(saleData.id), null, { silent: true })).catch(() => {});
        if (!isMounted.current) return;
        navigate('/ventas', { state: { pendingSaleToEdit: saleData } });
    };

    const handleEditPedido = async (item) => {
        if (isOpeningEditRef.current || isSubmittingRef.current) return;
        isOpeningEditRef.current = true;
        if (isMounted.current) setIsOpeningEdit(true);
        try {
            toast.loading("Cargando pedido...", { id: "edit-toast" });
            const [saleRes, pagosRes, chequesRes, presenceRes, openInSiblingTab] = await Promise.all([
                api.get(`/ventas/${item.id_referencia}`),
                api.get(`/ventas/${item.id_referencia}/pagos`),
                api.get(`/alertas/cheques/venta/${item.id_referencia}`),
                Promise.resolve(api.get(`/ventas/${item.id_referencia}/edit-presence`, { silent: true }))
                    .catch(() => ({ data: { activeByOther: false } })),
                probeSameBrowserEditingTab(item.id_referencia)
            ]);

            if (!isMounted.current) return;
            const saleData = saleRes.data;
            if (saleData.estado !== 'PENDIENTE') {
                toast('Este pedido ya fue finalizado o cancelado.', { icon: 'ℹ️', id: 'edit-toast' });
                await fetchItems();
                return;
            }
            saleData.pagos = pagosRes.data;
            saleData.cheques = chequesRes.data;
            toast.dismiss("edit-toast");

            const presence = presenceRes?.data;
            if (presence?.activeByOther || openInSiblingTab) {
                const warningParts = [];
                if (presence?.activeByOther) {
                    const userNombre = presence.userNombre || 'Otro usuario';
                    const formattedSince = formatDate(presence.since) || 'recientemente';
                    warningParts.push(`El usuario ${userNombre} abrió este pedido para editar (${formattedSince}).`);
                }
                if (openInSiblingTab) {
                    warningParts.push(
                        presence?.activeByOther
                            ? 'También tiene este pedido abierto en otra pestaña de este navegador.'
                            : 'Ya tiene este pedido abierto para editar en otra pestaña de este navegador.'
                    );
                }
                warningParts.push('¿Desea abrirlo de todos modos?');
                setPendingEditWarning({
                    saleData,
                    message: warningParts.join(' ')
                });
                return;
            }
            await openSaleInEditor(saleData);
        } catch (error) {
            logger.error('[CobrosYPedidosPage::handleEditPedido]', { error, ventaId: item.id_referencia });
            toast.error("Error al cargar el pedido para editar", { id: "edit-toast" });
        } finally {
            isOpeningEditRef.current = false;
            if (isMounted.current) setIsOpeningEdit(false);
        }
    };

    const handleSort = (key) => {
        let direction = 'asc';
        if (sortConfig.key === key && sortConfig.direction === 'asc') {
            direction = 'desc';
        }
        setSortConfig({ key, direction });
    };

    const getSortIndicator = (key) => {
        if (sortConfig.key !== key) return null;
        return sortConfig.direction === 'asc' ? ' ▲' : ' ▼';
    };

    const sortedItems = [...items].sort((a, b) => {
        let aVal = a[sortConfig.key];
        let bVal = b[sortConfig.key];

        if (aVal === bVal) return 0;
        if (aVal == null) return sortConfig.direction === 'asc' ? -1 : 1;
        if (bVal == null) return sortConfig.direction === 'asc' ? 1 : -1;

        if (typeof aVal === 'string') {
            return sortConfig.direction === 'asc' ? aVal.localeCompare(bVal) : bVal.localeCompare(aVal);
        }
        return sortConfig.direction === 'asc' ? (aVal < bVal ? -1 : 1) : (aVal > bVal ? -1 : 1);
    });

    // Filter: 'CHEQUE' filter tab now shows both CHEQUE and FIADO (Deudas comunes) and PEDIDO with cheques.
    const displayedItems = filterType === 'ALL'
        ? sortedItems
        : filterType === 'CHEQUE'
            ? sortedItems.filter(i => i.tipo === 'CHEQUE' || i.tipo === 'FIADO' || (i.tipo === 'PEDIDO' && i.has_cheque))
            : filterType === 'PEDIDO'
                ? sortedItems.filter(i => i.tipo === 'PEDIDO' && !i.has_cheque)
                : sortedItems.filter(i => i.tipo === filterType);

    const lowerSearch = searchQuery.trim().toLowerCase();
    const filteredAndSearchedItems = lowerSearch
        ? displayedItems.filter(i =>
            i.id_referencia?.toString().startsWith(lowerSearch) ||
            (i.cliente_nombre && i.cliente_nombre.toLowerCase().includes(lowerSearch))
        )
        : displayedItems;

    // Pagination logic
    const totalElements = filteredAndSearchedItems.length;
    const totalPages = Math.ceil(totalElements / pageSize);
    const paginatedItems = filteredAndSearchedItems.slice(page * pageSize, (page + 1) * pageSize);

    // Reset to page 0 if filters change and current page is out of bounds
    useEffect(() => {
        if (page >= totalPages && totalPages > 0) {
            setPage(totalPages - 1);
        } else if (totalPages === 0) {
            setPage(0);
        }
    }, [filteredAndSearchedItems.length, page, totalPages]);

    const lastUpdatedLabel = lastUpdatedAt ? formatTimeArgentina(lastUpdatedAt) : null;

    return (
        <div className="cobros-page container">
            <div className="cobros-header" style={{ display: 'flex', alignItems: 'center', gap: '1rem', marginBottom: '1rem' }}>
                <h1>Cobros y Pedidos</h1>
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
                <div className="cobros-refresh-container">
                    <button
                        type="button"
                        className="cobros-refresh-btn"
                        onClick={() => refreshItems({ silent: false })}
                        disabled={isRefreshing || loading}
                        aria-label="Actualizar listado de cobros y pedidos"
                    >
                        <span className={isRefreshing ? 'cobros-refresh-icon spinning' : 'cobros-refresh-icon'} aria-hidden="true">↻</span>
                        {isRefreshing ? ' Actualizando...' : ' Actualizar'}
                    </button>
                    {refreshFailed && (
                        <span className="cobros-refresh-status error" role="status">
                            ⚠️ No se pudo actualizar{lastUpdatedLabel ? `. Datos de las ${lastUpdatedLabel} (Arg)` : ''}
                        </span>
                    )}
                    {!refreshFailed && lastUpdatedLabel && (
                        <span className="cobros-refresh-status" role="status">Actualizado: {lastUpdatedLabel} (Arg)</span>
                    )}
                </div>
            </div>

            <div className="sale-type-toggle" style={{ marginBottom: '1rem', justifyContent: 'center' }}>
                <button
                    className={`toggle-btn ${filterType === 'ALL' ? 'active' : ''}`}
                    onClick={() => {
                        setFilterType('ALL');
                        setSortConfig({ key: 'fecha_creacion', direction: 'desc' });
                    }}
                >
                    TODOS
                </button>
                <button
                    className={`toggle-btn filter-btn-cheque ${filterType === 'CHEQUE' ? 'active' : ''}`}
                    onClick={() => {
                        setFilterType('CHEQUE');
                        setSortConfig({ key: 'fecha_cobro', direction: 'asc' });
                    }}
                >
                    📋 Cheques y Deudas
                </button>
                <button
                    className={`toggle-btn filter-btn-sena ${filterType === 'PEDIDO' ? 'active' : ''}`}
                    onClick={() => {
                        setFilterType('PEDIDO');
                        setSortConfig({ key: 'fecha_creacion', direction: 'desc' });
                    }}
                >
                    📝 Seña
                </button>
            </div>

            {loading ? (
                <div style={{ textAlign: 'center', padding: '2rem' }}>Cargando...</div>
            ) : (
                <div className="cobros-table-container">
                    <div className="table-responsive">
                        <table className="cobros-table">
                            <thead>
                            <tr>
                                <th>ID</th>
                                <th onClick={() => handleSort('cliente_nombre')} style={{cursor: 'pointer'}}>Cliente{getSortIndicator('cliente_nombre')}</th>
                                <th onClick={() => handleSort('fecha_creacion')} style={{cursor: 'pointer'}} className="col-pendiente-fecha">Fecha{getSortIndicator('fecha_creacion')}</th>
                                <th className="col-pendiente-tipo">Tipo</th>
                                <th className="col-pendiente-venta">Venta</th>
                                <th className="col-pendiente-productos">Productos</th>
                                <th>Costo Total</th>
                                <th onClick={() => handleSort('monto_total')} style={{cursor: 'pointer'}}>Monto Total{getSortIndicator('monto_total')}</th>
                                <th>Monto Pagado</th>
                                <th>Saldo Restante</th>
                                <th onClick={() => handleSort('fecha_cobro')} style={{cursor: 'pointer'}} className="col-pendiente-estado">Estado{getSortIndicator('fecha_cobro')}</th>
                                <th>Acciones</th>
                            </tr>
                            </thead>
                            <tbody>
                            {(paginatedItems || []).map((item, index) => {
                                const isOverpaid = item.tipo === 'PEDIDO' && item.monto_pagado > item.monto_total + 0.01;

                                let rowStyle = {};
                                if (isOverpaid) {
                                    rowStyle = { backgroundColor: '#fff7ed', borderLeft: '4px solid #f59e0b' };
                                } else if ((item.tipo === 'FIADO' || item.tipo === 'CHEQUE' || (item.tipo === 'PEDIDO' && item.has_cheque)) && item.fecha_cobro) {
                                    const today = new Date();
                                    today.setHours(0, 0, 0, 0);
                                    const fechaCobro = new Date(item.fecha_cobro);
                                    fechaCobro.setMinutes(fechaCobro.getMinutes() + fechaCobro.getTimezoneOffset());
                                    fechaCobro.setHours(0,0,0,0);

                                    if (fechaCobro < today) {
                                        rowStyle = { backgroundColor: '#fef2f2', borderLeft: '4px solid #ef4444' };
                                    } else if (fechaCobro.getTime() === today.getTime()) {
                                        rowStyle = { backgroundColor: '#f0fdfa', borderLeft: '4px solid #14b8a6' };
                                    }
                                }

                                return (
                                    <tr key={`${item.tipo}-${item.id_referencia}-${index}`} id={`sale-row-${item.id_referencia}`} style={rowStyle}>
                                        <td data-label="ID">#{item.id_referencia}</td>
                                        <td data-label="Cliente">{item.cliente_nombre}</td>
                                        <td data-label="Fecha">{formatDate(item.fecha_creacion)}</td>
                                        <td data-label="Tipo">
                                            {(() => {
                                                const isChequeSale = item.tipo === 'CHEQUE' || item.has_cheque;
                                                if (isChequeSale) {
                                                    return <span className="status-pill" style={{ backgroundColor: '#ccfbf1', color: '#0d9488', fontWeight: 700 }}>Cheque</span>;
                                                } else if (item.tipo === 'FIADO') {
                                                    return <span className="status-pill" style={{ backgroundColor: '#fef3c7', color: '#b45309', fontWeight: 700 }}>Deuda</span>;
                                                } else {
                                                    return <span className="status-pill" style={{ backgroundColor: '#fee2e2', color: '#b91c1c', fontWeight: 700 }}>Seña</span>;
                                                }
                                            })()}
                                        </td>
                                        <td data-label="Venta">
                                            {item.tipo_venta ? (
                                                <span className={`badge ${item.tipo_venta === 'MAYORISTA' ? 'badge-wholesale' : 'badge-retail'}`}>
                                            {item.tipo_venta}
                                        </span>
                                            ) : (
                                                <span style={{ color: '#94a3b8', fontSize: '0.8rem' }}>—</span>
                                            )}
                                        </td>
                                        <td data-label="Productos" className="col-pendiente-productos">
                                            {item.cantidad_productos ?? 0}
                                        </td>
                                        <td data-label="Costo Total" className="amount-cell">{formatCurrency(item.costo_total)}</td>
                                        <td data-label="Monto Total" className="amount-cell">{formatCurrency(item.monto_total)}</td>
                                        <td data-label="Monto Pagado" className="amount-cell">{formatCurrency(item.monto_pagado)}</td>
                                        <td data-label="Saldo Restante" className="amount-cell" style={{ fontWeight: 'bold', color: item.saldo_restante > 0 ? '#dc2626' : '#16a34a' }}>
                                            {formatCurrency(item.saldo_restante)}
                                        </td>
                                        <td data-label="Estado">
                                            <div style={{ display: 'flex', flexDirection: 'column', gap: '4px' }}>
                                        <span className={`status-pill status-${item.estado?.toLowerCase()}`}>
                                            {item.estado}
                                        </span>
                                                {((item.tipo === 'FIADO' || item.tipo === 'CHEQUE') || (item.tipo === 'PEDIDO' && item.has_cheque)) && item.fecha_cobro && (() => {
                                                    const today = new Date();
                                                    today.setHours(0, 0, 0, 0);
                                                    const fechaCobro = new Date(item.fecha_cobro);
                                                    fechaCobro.setMinutes(fechaCobro.getMinutes() + fechaCobro.getTimezoneOffset());
                                                    fechaCobro.setHours(0,0,0,0);
                                                    const isExpired = fechaCobro <= today;

                                                    return (
                                                        <small style={{
                                                            color: isExpired ? '#dc2626' : '#64748b',
                                                            fontWeight: isExpired ? 'bold' : 'normal',
                                                            fontSize: '0.75rem'
                                                        }}>
                                                            {isExpired ? 'Expirado:' : 'Vence:'} {formatDateOnly(item.fecha_cobro)}
                                                        </small>
                                                    );
                                                })()}
                                            </div>
                                        </td>
                                        <td data-label="Acciones">
                                            <div className="action-buttons">
                                                <div className="action-buttons-row">
                                                    <button className="btn-pay" onClick={() => handleOpenPayment(item)}>
                                                        💰 Pago
                                                    </button>
                                                    <button
                                                        className="btn-details"
                                                        onClick={() => handleViewDetails(item)}
                                                        disabled={isLoadingSale}
                                                    >
                                                        👁️ Detalle
                                                    </button>
                                                    {item.tipo === 'FIADO' && (
                                                        <div className="action-buttons-row">
                                                            <button
                                                                className="btn-print"
                                                                onClick={() => handlePrintDebtor(item, true)}
                                                                disabled={isPrinting}
                                                            >
                                                                🖨️ Imprimir
                                                            </button>
                                                            <button
                                                                className="btn-print"
                                                                style={{ backgroundColor: '#6366f1', border: '1px solid #4f46e5' }}
                                                                onClick={() => handlePrintDebtor(item, false)}
                                                                disabled={isPrinting}
                                                                title="Imprimir resumen de pagos únicamente"
                                                            >
                                                                📄 Pagos
                                                            </button>
                                                        </div>
                                                    )}
                                                    {item.tipo === 'CHEQUE' && (
                                                        <div className="action-buttons-row">
                                                            <button
                                                                className="btn-print"
                                                                onClick={() => handlePrintChequeSale(item, true)}
                                                                disabled={isPrinting}
                                                            >
                                                                🖨️ Imprimir
                                                            </button>
                                                            <button
                                                                className="btn-print"
                                                                style={{ backgroundColor: '#6366f1', border: '1px solid #4f46e5' }}
                                                                onClick={() => handlePrintChequeSale(item, false)}
                                                                disabled={isPrinting}
                                                                title="Imprimir resumen de pagos únicamente"
                                                            >
                                                                📄 Pagos
                                                            </button>
                                                        </div>
                                                    )}
                                                    {item.tipo === 'PEDIDO' && item.estado === 'PENDIENTE' && (
                                                        <div className="action-buttons-row">
                                                            <button
                                                                className="btn-print"
                                                                onClick={() => handlePrintPedido(item, true)}
                                                                disabled={isPrinting}
                                                            >
                                                                🖨️ Imprimir
                                                            </button>
                                                            <button
                                                                className="btn-print"
                                                                style={{ backgroundColor: '#6366f1', border: '1px solid #4f46e5' }}
                                                                onClick={() => handlePrintPedido(item, false)}
                                                                disabled={isPrinting}
                                                                title="Imprimir resumen de pagos únicamente"
                                                            >
                                                                📄 Pagos
                                                            </button>
                                                        </div>
                                                    )}
                                                </div>
                                                {item.tipo === 'PEDIDO' && item.estado === 'PENDIENTE' && (
                                                    <div className="action-buttons-row">
                                                        <button
                                                            className="btn-pay"
                                                            style={{ backgroundColor: '#f59e0b', border: '1px solid #d97706' }}
                                                            onClick={() => handleEditPedido(item)}
                                                            disabled={isOpeningEdit || isSubmitting}
                                                        >
                                                            ✏️ Editar
                                                        </button>
                                                        <button
                                                            className="btn-pay"
                                                            style={{ backgroundColor: item.monto_pagado > 0 && !isOverpaid ? '#2563eb' : '#94a3b8', border: '1px solid ' + (item.monto_pagado > 0 && !isOverpaid ? '#1d4ed8' : '#64748b') }}
                                                            onClick={() => handleFinalizarPedido(item)}
                                                            disabled={item.monto_pagado === 0 || isSubmitting || isOverpaid}
                                                            title={
                                                                isOverpaid
                                                                    ? `⚠️ Monto pagado ($${item.monto_pagado?.toFixed(2)}) supera el total ($${item.monto_total?.toFixed(2)}). Edite el pedido para corregir.`
                                                                    : item.monto_pagado === 0
                                                                        ? 'Debe registrar un pago parcial antes de finalizar'
                                                                        : 'Finalizar pedido y crear venta'
                                                            }
                                                        >
                                                            {isSubmitting ? 'Procesando...' : '✅ Finalizar'}
                                                        </button>
                                                        {(() => {
                                                            const hasPaidOrCheque = (item.monto_pagado || 0) > 0 || Boolean(item.has_cheque);
                                                            const cancelLocked = hasPaidOrCheque && !isSupervisor;
                                                            return (
                                                                <button
                                                                    className="btn-delete"
                                                                    onClick={() => handleCancelarPedido(item)}
                                                                    disabled={isSubmitting || cancelLocked}
                                                                    title={cancelLocked ? 'Solo un Administrador o Dueño puede cancelar pedidos con pagos o cheques registrados.' : 'Cancelar pedido'}
                                                                >
                                                                    ❌ Cancelar
                                                                </button>
                                                            );
                                                        })()}
                                                    </div>
                                                )}
                                            </div>
                                        </td>
                                    </tr>
                                );
                            })}
                            {(paginatedItems || []).length === 0 && (
                                <tr>
                                    <td colSpan="12" style={{ textAlign: 'center' }}>No se encontraron registros.</td>
                                </tr>
                            )}
                            </tbody>
                        </table>
                    </div>

                    {totalElements > pageSize && (
                        <div className="pagination-controls bottom-pagination" style={{ marginTop: '1rem', display: 'flex', justifyContent: 'flex-end', gap: '1rem' }}>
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
                </div>
            )}

            {showPayModal && selectedItem && (
                <div className="modal-overlay">
                    <div className="payment-modal-container" ref={pagoModalRef}>
                        <div className="payment-modal-header">
                            <h3>
                                Registrar Pago ({(selectedItem.tipo === 'FIADO' || selectedItem.tipo === 'CHEQUE') ? 'Deuda' : 'Seña'})
                            </h3>
                        </div>
                        <div className="payment-modal-info">
                            <div>Cliente: <strong>{selectedItem.cliente_nombre}</strong></div>
                            <div>Total Venta: <strong>${(selectedItem.monto_total ?? 0).toFixed(2)}</strong></div>
                            <div>A Pagar: <strong style={{ color: remainingDebt === 0 ? 'green' : 'red' }}>${remainingDebt.toFixed(2)}</strong></div>
                        </div>

                        <div className="payment-modal-form">
                            <select
                                value={selectedMethodId}
                                onChange={(e) => {
                                    const val = e.target.value;
                                    setSelectedMethodId(val);

                                    const method = paymentMethods.find(m => m.id === parseInt(val));
                                    const methodDesc = (method?.descripcion || '').toLowerCase();

                                    if (methodDesc.includes('cheque') || methodDesc.includes('e-check') || methodDesc.includes('echeck')) {
                                        const amount = parseFloat(paymentAmount) || 0;
                                        const currentTotal = payments.reduce((sum, p) => sum + p.amount, 0);
                                        const remaining = selectedItem.saldo_restante - currentTotal;
                                        setPendingChequeAmount(amount > 0 ? amount : remaining);
                                        setShowChequeModal(true);
                                    } else {
                                        if (remainingDebt > 0 && !paymentAmount) setPaymentAmount(remainingDebt.toFixed(2));
                                        setTimeout(() => {
                                            paymentAmountRef.current?.focus();
                                            paymentAmountRef.current?.select();
                                        }, 0);
                                    }
                                }}
                                className="payment-modal-input-full"
                            >
                                <option value="">Seleccione Método...</option>
                                {availableMethods.map(m => (
                                    <option key={m.id} value={m.id}>{m.descripcion}</option>
                                ))}
                            </select>

                            <input
                                ref={paymentAmountRef}
                                type="text"
                                inputMode="decimal"
                                min="0"
                                placeholder="Monto"
                                value={paymentAmount}
                                onChange={(e) => setPaymentAmount(enforceMoneyFormat(e.target.value))}
                                onKeyDown={blockNonNumericKeys}
                                onPaste={sanitizeNumericPaste}
                                onFocus={(e) => e.target.select()}
                                autoFocus
                                className="payment-modal-input-full"
                            />
                        </div>
                        <input
                            type="text"
                            placeholder="Observaciones (Opcional)"
                            value={paymentNote}
                            onChange={(e) => setPaymentNote(e.target.value)}
                            maxLength={255}
                            className="payment-modal-input-full"
                        />
                        <button
                            onClick={handleAddPayment}
                            className="payment-modal-btn-add"
                            disabled={!selectedMethodId}
                        >
                            ➕ Agregar Pago
                        </button>

                        {payments.length > 0 && (
                            <div className="payment-modal-list-container">
                                <h5>Pagos a Registrar:</h5>
                                <ul className="payment-modal-list" ref={paymentsListRef}>
                                    {(payments || []).map((p) => (
                                        <li key={p._internalId}>
                                            <span>{p.methodName} {p.observaciones ? `(${p.observaciones})` : ''} - <strong>${p.amount.toFixed(2)}</strong></span>
                                            <button className="payment-modal-list-btn" onClick={() => handleRemovePayment(p._internalId)} style={{ background: 'none', border: 'none', color: 'red', cursor: 'pointer' }}>❌</button>
                                        </li>
                                    ))}
                                </ul>
                                <div style={{ textAlign: 'right', fontWeight: 'bold', marginTop: '4px', fontSize: '0.9rem' }}>Total: ${totalPaid.toFixed(2)}</div>
                            </div>
                        )}

                        {historicalPayments.length > 0 && (
                            <div className="payment-modal-list-container">
                                <h5 style={{ display: 'flex', alignItems: 'center' }}>
                                    <span style={{ minWidth: '170px' }}>Historial de Pagos:</span>
                                    <span style={{ fontWeight: 'normal', color: '#0d9488' }}>
                                        Total: ${historicalPayments.reduce((sum, p) => sum + p.monto, 0).toFixed(2)}
                                    </span>
                                </h5>
                                <ul className="payment-modal-list" ref={historicalPaymentsListRef}>
                                    {(historicalPayments || []).map((p) => {
                                        const methodId = p.metodo_pago_id || p.metodoPagoId;
                                        const methodObj = paymentMethods.find(m => m.id === methodId);
                                        const methodName = methodObj ? methodObj.descripcion : 'Desconocido';
                                        const isLinkedToCheque = historicalCheques.some(c => {
                                            const pagoVentaId = c.pagoVentaId || c.pago_venta_id;
                                            const pagoDeudaId = c.pagoDeudaId || c.pago_deuda_id;
                                            return (pagoVentaId && Number(pagoVentaId) === Number(p.id)) ||
                                                (pagoDeudaId && Number(pagoDeudaId) === Number(p.id));
                                        });

                                        return (
                                            <li key={p.id}>
                                            <span style={{ display: 'flex', alignItems: 'center', gap: '4px', flexWrap: 'wrap' }}>
                                                <strong>{formatDate(p.fecha_pago || p.fechaPago)}</strong> - ${p.monto.toFixed(2)}
                                                <span style={{ color: '#666', fontSize: '0.85em' }}>({methodName})</span>
                                                {isLinkedToCheque && (
                                                    <span style={{ color: '#0f766e', backgroundColor: '#ccfbf1', padding: '1px 6px', borderRadius: '4px', fontSize: '0.75em' }}>
                                                        Cobro Cheque
                                                    </span>
                                                )}
                                            </span>
                                                {(() => {
                                                    const isPriorDayPayment = toDateKeyArgentina(p.fecha_pago || p.fechaPago) < getTodayArgentina();
                                                    const paymentLocked = isPriorDayPayment && !isSupervisor;
                                                    const btnDisabled = isSubmitting || isLinkedToCheque || paymentLocked;
                                                    return (
                                                        <button
                                                            className="payment-modal-list-btn"
                                                            onClick={() => cancelHistoricalPayment(p.id)}
                                                            style={{
                                                                background: 'none',
                                                                color: (isLinkedToCheque || paymentLocked) ? '#94a3b8' : '#dc3545',
                                                                cursor: btnDisabled ? 'not-allowed' : 'pointer',
                                                                borderRadius: '4px',
                                                                border: `1px solid ${(isLinkedToCheque || paymentLocked) ? '#cbd5e1' : '#dc3545'}`
                                                            }}
                                                            disabled={btnDisabled}
                                                            title={isLinkedToCheque
                                                                ? 'Para anular este pago, hágalo desde la sección Cheques Asociados'
                                                                : paymentLocked
                                                                    ? 'Solo un Administrador o Dueño puede anular pagos de días anteriores.'
                                                                    : undefined}
                                                        >
                                                            Anular
                                                        </button>
                                                    );
                                                })()}
                                            </li>
                                        );
                                    })}
                                </ul>
                            </div>
                        )}

                        {historicalCheques.length > 0 && (
                            <div className="payment-modal-list-container cheques-list">
                                <h5 style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
                                    <span>💳 Cheques Asociados:</span>
                                    <span style={{ fontSize: '0.9rem', fontWeight: 'normal' }}>
                                        <span style={{ color: '#16a34a', marginRight: '10px' }}>Cobrados: ${historicalCheques.filter(c => c.estado === 'COBRADO').reduce((sum, c) => sum + c.monto, 0).toFixed(2)}</span>
                                        <span style={{ color: '#dc2626' }}>Deuda: ${historicalCheques.filter(c => c.estado === 'PENDIENTE').reduce((sum, c) => sum + c.monto, 0).toFixed(2)}</span>
                                    </span>
                                </h5>
                                <ul className="payment-modal-list cheques-list" ref={historicalChequesListRef}>
                                    {[...(historicalCheques || [])].sort((a, b) => {
                                        const aPending = a.estado === 'PENDIENTE' ? 0 : 1;
                                        const bPending = b.estado === 'PENDIENTE' ? 0 : 1;
                                        if (aPending !== bPending) return aPending - bPending;
                                        return new Date(a.fechaCobro).getTime() - new Date(b.fechaCobro).getTime();
                                    }).map((c) => {
                                        const isPending = c.estado === 'PENDIENTE';
                                        const isCobrado = c.estado === 'COBRADO';
                                        const isCobrandoThis = false;
                                        const cobroDateStr = c.fechaPagoCobro || c.fecha_pago_cobro;
                                        const chequeLocked = isCobrado && Boolean(cobroDateStr) && toDateKeyArgentina(cobroDateStr) < getTodayArgentina() && !isSupervisor;

                                        return (
                                            <li key={c.id}>
                                                {/* Left Side: Date and Money (flexShrink: 0 protects it from being squished) */}
                                                <span style={{ whiteSpace: 'nowrap', flexShrink: 0, fontSize: '0.85rem' }}>
                                                    <strong>{isPending ? '📅 Vence: ' : (isCobrado ? '✅ Cobrado: ' : '❌ ')}{formatDateOnly(c.fechaCobro)}</strong> - ${c.monto.toFixed(2)}
                                                </span>

                                                {/* Spacer to push right side */}
                                                <div style={{ flex: '1 1 auto' }}></div>

                                                {/* Right Side: Controls Grid. Guarantees perfect vertical column alignment */}
                                                <div style={{ display: 'grid', gridTemplateColumns: '126px 75px 70px 55px', gap: '0.5em', alignItems: 'end', flexShrink: 0 }}>

                                                    {/* Column 1: Dropdown or Cashed-in Method */}
                                                    {isPending ? (
                                                        <select
                                                            value={chequeSelectedMethods[c.id] || ''}
                                                            onChange={e => setChequeSelectedMethods(prev => ({ ...prev, [c.id]: e.target.value }))}
                                                            disabled={isCobrandoThis || isSubmitting}
                                                            style={{
                                                                width: '100%',
                                                                padding: '0px 2px',
                                                                margin: '0px',
                                                                borderRadius: '4px',
                                                                border: '1px solid #cbd5e1',
                                                                fontSize: '0.8rem',
                                                                height: '24px',
                                                                boxSizing: 'border-box'
                                                            }}
                                                        >
                                                            <option value="">Seleccione Método...</option>
                                                            {paymentMethods
                                                                .filter(m => {
                                                                    if (!isSelectablePaymentMethod(m)) return false;
                                                                    const desc = (m.descripcion || '').toLowerCase();
                                                                    return !desc.includes('cheque') && !desc.includes('e-check') && !desc.includes('echeck');
                                                                })
                                                                .map(m => (
                                                                    <option key={m.id} value={m.id}>{m.descripcion}</option>
                                                                ))}
                                                        </select>
                                                    ) : isCobrado ? (
                                                        <span style={{
                                                            fontSize: '0.8rem',
                                                            color: '#0f766e',
                                                            backgroundColor: '#ccfbf1',
                                                            padding: '0px 6px',
                                                            margin: '0px',
                                                            borderRadius: '4px',
                                                            height: '24px',
                                                            lineHeight: '24px',
                                                            boxSizing: 'border-box',
                                                            width: '100%',
                                                            overflow: 'hidden',
                                                            textOverflow: 'ellipsis',
                                                            whiteSpace: 'nowrap',
                                                            display: 'block'
                                                        }}>
                                                            {c.metodoPagoNombre || 'Desconocido'}
                                                        </span>
                                                    ) : (
                                                        <div></div> /* Empty cell for alignment */
                                                    )}

                                                    {/* Column 2: Status Badge */}
                                                    <span style={{
                                                        fontSize: '0.7rem',
                                                        fontWeight: 'bold',
                                                        padding: '0px 6px',
                                                        margin: '0px',
                                                        borderRadius: '12px',
                                                        backgroundColor: isPending ? '#fbbf24' : (isCobrado ? '#34d399' : '#f87171'),
                                                        color: isPending ? '#78350f' : 'white',
                                                        height: '24px',
                                                        lineHeight: '24px',
                                                        boxSizing: 'border-box',
                                                        width: '100%',
                                                        textAlign: 'center',
                                                        display: 'block'
                                                    }}>
                                                        {c.estado}
                                                    </span>

                                                    {/* Column 3: Cobrar Button */}
                                                    {isPending ? (
                                                        <button
                                                            className="payment-modal-list-btn"
                                                            onClick={() => handleCobrarCheque(c)}
                                                            disabled={!chequeSelectedMethods[c.id] || isCobrandoThis || isSubmitting}
                                                            style={{
                                                                backgroundColor: '#0f766e',
                                                                color: 'white',
                                                                border: 'none',
                                                                margin: '0px',
                                                                borderRadius: '4px',
                                                                cursor: (chequeSelectedMethods[c.id] && !isCobrandoThis && !isSubmitting) ? 'pointer' : 'not-allowed',
                                                                opacity: (chequeSelectedMethods[c.id] && !isCobrandoThis && !isSubmitting) ? 1 : 0.6,
                                                                padding: '0px 0px',
                                                                height: '24px',
                                                                lineHeight: '24px',
                                                                boxSizing: 'border-box',
                                                                whiteSpace: 'nowrap',
                                                                width: '100%',
                                                                textAlign: 'center'
                                                            }}
                                                        >
                                                            {isCobrandoThis ? '...' : '💰 Cobrar'}
                                                        </button>
                                                    ) : isCobrado ? (
                                                        <button
                                                            className="payment-modal-list-btn"
                                                            onClick={() => handleCancelarCobroCheque(c)}
                                                            disabled={isSubmitting || chequeLocked}
                                                            style={{
                                                                backgroundColor: chequeLocked ? '#cbd5e1' : '#f59e0b',
                                                                color: 'white',
                                                                border: 'none',
                                                                margin: '0px',
                                                                borderRadius: '4px',
                                                                cursor: (isSubmitting || chequeLocked) ? 'not-allowed' : 'pointer',
                                                                padding: '0px 0px',
                                                                height: '24px',
                                                                lineHeight: '24px',
                                                                boxSizing: 'border-box',
                                                                whiteSpace: 'nowrap',
                                                                width: '100%',
                                                                textAlign: 'center'
                                                            }}
                                                            title={chequeLocked ? 'Solo un Administrador o Dueño puede revertir cobros de días anteriores.' : 'Revertir cobro y volver a estado Pendiente'}
                                                        >
                                                            ↩️ Deshacer
                                                        </button>
                                                    ) : (
                                                        <div></div> /* Empty cell for alignment */
                                                    )}

                                                    {/* Column 4: Anular Button (Removes cheque) */}
                                                    <button
                                                        className="payment-modal-list-btn"
                                                        onClick={() => handleRemoveCheque(c)}
                                                        title={chequeLocked ? 'Solo un Administrador o Dueño puede anular cheques cobrados de días anteriores.' : (isCobrado ? 'Anular cheque y revertir su cobro asociado' : undefined)}
                                                        disabled={isSubmitting || chequeLocked}
                                                        style={{
                                                            background: 'none',
                                                            color: (isSubmitting || chequeLocked) ? '#94a3b8' : '#dc3545',
                                                            cursor: (isSubmitting || chequeLocked) ? 'not-allowed' : 'pointer',
                                                            margin: '0px',
                                                            borderRadius: '4px',
                                                            border: `1px solid ${(isSubmitting || chequeLocked) ? '#cbd5e1' : '#dc3545'}`,
                                                            padding: '0px 0px',
                                                            height: '24px',
                                                            lineHeight: '22px',
                                                            boxSizing: 'border-box',
                                                            whiteSpace: 'nowrap',
                                                            width: '100%',
                                                            textAlign: 'center'
                                                        }}
                                                    >
                                                        Anular
                                                    </button>
                                                </div>
                                            </li>
                                        );
                                    })}
                                </ul>
                            </div>
                        )}

                        <div className="payment-modal-actions">
                            <button className="secondary" onClick={() => setShowPayModal(false)} disabled={isSubmitting}>Cancelar</button>
                            <button className="primary" onClick={handleRegisterPayment} disabled={isSubmitting || (payments.length === 0 && queuedPaymentsToRemove.length === 0 && queuedChequesToCobrar.length === 0 && queuedChequesToRemove.length === 0 && queuedChequesToCancelarCobro.length === 0)}>
                                {isSubmitting ? 'Registrando...' : 'Confirmar'}
                            </button>
                        </div>
                    </div>

                    {/* Nested CheckoutChequeModal triggered by handleAddPayment */}
                    <CheckoutChequeModal
                        isOpen={showChequeModal}
                        onClose={() => {
                            setShowChequeModal(false);
                            setSelectedMethodId('');
                        }}
                        onConfirm={handleChequesConfirm}
                        totalAmount={pendingChequeAmount}
                        clientName={selectedItem.cliente_nombre}
                    />
                </div>
            )}

            {/* Sales Detail Modal */}
            {viewSale && (
                <SalesDetailModal
                    sale={viewSale}
                    onClose={() => { setViewSale(null); setViewItemInfo(null); }}
                    printMode="unified"
                    debtorInfo={viewItemInfo}
                />
            )}

            <ReversalChoiceModal
                isOpen={!!itemToCancel}
                title={`Cancelar Pedido de ${itemToCancel?.cliente_nombre || 'Cliente'}`}
                clientName={itemToCancel?.cliente_nombre || 'Cliente'}
                totalAmount={itemToCancel?.monto_total ?? 0}
                liquidPaid={itemToCancel?.liquid_pagado ?? 0}
                hasRegisteredClient={isRegisteredClientId(itemToCancel?.cliente_id)}
                onConfirm={confirmCancelPedido}
                onCancel={() => setItemToCancel(null)}
                isSubmitting={isSubmitting}
            />

            <FinalizeConfirmationModal
                isOpen={showFinalizeModal}
                onConfirm={confirmFinalizePedido}
                onCancel={() => {
                    setShowFinalizeModal(false);
                    setItemToFinalize(null);
                    setFinalizeError(null);
                }}
                isSubmitting={isSubmitting}
                error={finalizeError}
                clientName={itemToFinalize?.cliente_nombre}
            />

            {/* Blueprint §4&5: Custom cobrar modal for cheque installments */}
            <CobrarChequesModal
                isOpen={showCobrarChequesModal}
                onClose={() => { setShowCobrarChequesModal(false); setCobrarChequesItem(null); }}
                onSuccess={() => {
                    const targetVentaId = cobrarChequesItem?.venta_id
                        || (cobrarChequesItem?.tipo === 'PEDIDO' ? cobrarChequesItem.id_referencia : null);
                    broadcastPendingUpdate(targetVentaId, PENDING_UPDATE_KIND_PAYMENT);
                    fetchItems();
                }}
                ventaItem={cobrarChequesItem}
                paymentMethods={paymentMethods}
            />

            {confirmModalConfig && (
                <ConfirmationModal
                    title={confirmModalConfig.title}
                    message={confirmModalConfig.message}
                    confirmText={confirmModalConfig.confirmText || 'Confirmar'}
                    cancelText={confirmModalConfig.cancelText || 'Cancelar'}
                    isWarning={confirmModalConfig.isWarning ?? true}
                    onConfirm={confirmModalConfig.onConfirm}
                    onCancel={confirmModalConfig.onCancel || (() => setConfirmModalConfig(null))}
                />
            )}

            {pendingEditWarning && (
                <ConfirmationModal
                    title="⚠️ Pedido en Edición"
                    message={pendingEditWarning.message}
                    confirmText="Abrir de todos modos"
                    cancelText="Cancelar"
                    isWarning={true}
                    onConfirm={async () => {
                        const targetSale = pendingEditWarning.saleData;
                        setPendingEditWarning(null);
                        await openSaleInEditor(targetSale);
                    }}
                    onCancel={() => setPendingEditWarning(null)}
                />
            )}
        </div>
    );
}
