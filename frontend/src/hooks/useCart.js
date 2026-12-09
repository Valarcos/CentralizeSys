import { useState, useMemo, useCallback, useRef, useEffect } from 'react';
import {
    getMinCartItemQuantity,
    applyQuantityToCartItem,
    calculateCartItemSubtotal,
    mapServerPaymentsAndCheques,
    mergeSyncedServerPayments
} from '../utils/pendingSaleActions';

const hasDiscountReason = (row) => Boolean(row.razonDescuento && row.razonDescuento.trim());

const mapSaleRowToSubItem = (row) => ({
    quantity: Number(row.cantidad) || 0,
    discount: Number(row.descuentoValor) || 0,
    reason: row.razonDescuento || ''
});

/**
 * Groups backend `detalles_venta` rows sharing `productoId` into a single cart item.
 * Preserves ProductConfigModal's invariant that index 0 is the un-reasoned base bucket.
 */
function buildCartItemsFromSaleItems(saleItems) {
    if (!Array.isArray(saleItems) || saleItems.length === 0) return [];

    const grouped = new Map();
    for (const d of saleItems) {
        const key = d.productoId || d.id;
        if (!grouped.has(key)) grouped.set(key, []);
        grouped.get(key).push(d);
    }

    const result = [];
    for (const rows of grouped.values()) {
        const first = rows[0];
        const fallbackPrice = Number(first.precioLista) || ((Number(first.precioUnitario) || 0) + (Number(first.descuentoValor) || 0));
        const totalQty = rows.reduce((sum, r) => sum + (Number(r.cantidad) || 0), 0);

        const baseItem = {
            product: {
                id: first.productoId || first.id,
                codigo: first.productoCodigo || first.codigoSnapshot || 'N/A',
                descripcion: first.productoNombre || first.descripcionSnapshot || 'Desconocido',
                // TODO: [Technical Debt - EPIC] Replace this optimistic sentinel with server-enriched
                // catalog stock/prices on GET /ventas/{id} (see docs/technical_debt.md §9), since
                // POST /productos/bulk filters activo = true and skips archived/disabled products.
                cantidadStock: 9999,
                precioCosto: first.costoSnapshot || 0,
                precioMinorista: fallbackPrice,
                precioMayorista: fallbackPrice
            },
            quantity: totalQty,
            originalReservedQuantity: totalQty,
            unitPrice: fallbackPrice
        };

        if (rows.length === 1 && !hasDiscountReason(first)) {
            result.push({
                ...baseItem,
                discount: Number(first.descuentoValor) || 0
            });
            continue;
        }

        // Keep an un-reasoned row at index 0 (preferring zero discount) so ProductConfigModal keeps customized reasons editable
        let baseIdx = rows.findIndex(r => !hasDiscountReason(r) && (Number(r.descuentoValor) || 0) === 0);
        if (baseIdx === -1) {
            baseIdx = rows.findIndex(r => !hasDiscountReason(r));
        }

        const subItems = baseIdx >= 0
            ? [
                { ...mapSaleRowToSubItem(rows[baseIdx]), reason: '' },
                ...rows.filter((_, idx) => idx !== baseIdx).map(mapSaleRowToSubItem)
            ]
            : [
                { quantity: 0, discount: 0, reason: '' },
                ...rows.map(mapSaleRowToSubItem)
            ];

        result.push({
            ...baseItem,
            discount: 0,
            subItems
        });
    }
    return result;
}

export default function useCart() {
    const [cartItems, setCartItems] = useState([]);
    const [clientName, setClientName] = useState('');
    const [initialClientName, setInitialClientName] = useState('');
    const [initialClientId, setInitialClientId] = useState(null);
    const [payments, setPayments] = useState([]);
    const [removedPagoIds, setRemovedPagoIds] = useState([]);
    const [removedChequeIds, setRemovedChequeIds] = useState([]);
    const paymentsRef = useRef([]);
    const removedPagoIdsRef = useRef([]);
    const removedChequeIdsRef = useRef([]);
    useEffect(() => {
        paymentsRef.current = payments;
        removedPagoIdsRef.current = removedPagoIds;
        removedChequeIdsRef.current = removedChequeIds;
    }, [payments, removedPagoIds, removedChequeIds]);
    const [saleType, setSaleState] = useState('MINORISTA'); // 'MINORISTA' | 'MAYORISTA'
    const [cartVersion, setCartVersion] = useState(null); // Optimistic locking

    const [globalDiscount, setGlobalDiscount] = useState(0);
    const [globalSurcharge, setGlobalSurcharge] = useState(0);
    const [saldoGenerado, setSaldoGenerado] = useState(0);

    const calculateItemPrice = useCallback((product, type) => {
        if (type === 'MAYORISTA') {
            return product.precioMayorista || 0;
        }
        return product.precioMinorista || 0;
    }, []);

    const addToCart = useCallback((product) => {
        setCartItems(prev => {
            const existingIndex = prev.findIndex(item => item.product.id === product.id);
            if (existingIndex >= 0) {
                const newItems = [...prev];
                const existing = newItems[existingIndex];
                newItems[existingIndex] = applyQuantityToCartItem(existing, existing.quantity + 1);
                return newItems;
            }
            return [...prev, {
                product,
                quantity: 1,
                unitPrice: calculateItemPrice(product, saleType),
                discount: 0 // New: Item Discount Value
            }];
        });
    }, [saleType, calculateItemPrice]);

    const updateQuantity = useCallback((productId, newQuantity) => {
        if (newQuantity < 0) return 'negative_blocked';
        if (newQuantity < 1) return 'zero_blocked';
        setCartItems(prev => prev.map(item => {
            if (item.product.id !== productId) return item;
            if (newQuantity < getMinCartItemQuantity(item)) return item;
            return applyQuantityToCartItem(item, newQuantity);
        }));
        return 'ok';
    }, []);

    const updateProductData = useCallback((updatedProduct) => {
        setCartItems(prev => prev.map(item => {
            if (item.product.id === updatedProduct.id) {
                // Return a completely new object reference to ensure React triggers a re-render
                return {
                    ...item,
                    product: { ...updatedProduct }
                };
            }
            return item;
        }));
    }, []);

    const updateMultipleProductsData = useCallback((updatedProductsList) => {
        setCartItems(prev => prev.map(item => {
            const freshProduct = updatedProductsList.find(p => p.id === item.product.id);
            if (freshProduct) {
                return {
                    ...item,
                    product: { ...freshProduct },
                    unitPrice: calculateItemPrice(freshProduct, saleType)
                };
            }
            return item;
        }));
    }, [saleType, calculateItemPrice]);

    const updateItemDiscount = useCallback((productId, discountValue) => {
        const parsedDiscount = parseFloat(discountValue) || 0;
        setCartItems(prev => prev.map(item => {
            if (item.product.id !== productId) return item;
            if (item.subItems && item.subItems.length > 1) return item;
            if (item.subItems && item.subItems.length === 1) {
                return {
                    ...item,
                    discount: parsedDiscount,
                    subItems: [{ ...item.subItems[0], discount: parsedDiscount }]
                };
            }
            return { ...item, discount: parsedDiscount };
        }));
    }, []);

    const updateItemSubItems = useCallback((productId, newSubItems) => {
        setCartItems(prev => prev.map(item => {
            if (item.product.id !== productId) return item;
            if (!Array.isArray(newSubItems) || newSubItems.length === 0) {
                return { ...item, subItems: undefined };
            }
            const cleaned = newSubItems.map(sub => ({ ...sub }));
            const totalQty = cleaned.reduce((sum, sub) => sum + (Number(sub.quantity) || 0), 0);
            if (cleaned.length === 1 && !(cleaned[0].reason || '').trim()) {
                return {
                    ...item,
                    quantity: totalQty,
                    discount: Number(cleaned[0].discount) || 0,
                    subItems: undefined
                };
            }
            return {
                ...item,
                quantity: totalQty,
                discount: 0,
                subItems: cleaned
            };
        }));
    }, []);

    const removeFromCart = useCallback((productId) => {
        setCartItems(prev => prev.filter(item => item.product.id !== productId));
    }, []);

    const setSaleType = useCallback((type) => {
        setSaleState(type);
        setCartItems(prev => prev.map(item => ({
            ...item,
            unitPrice: calculateItemPrice(item.product, type)
            // Keep existing discount? Yes.
        })));
    }, [calculateItemPrice]);

    const addPaymentMethod = useCallback((payment) => {
        setPayments(prev => [...prev, { ...payment, _internalId: Date.now() + Math.random() }]);
    }, []);

    const removePaymentMethod = useCallback((internalId) => {
        const target = paymentsRef.current.find(item => item._internalId === internalId);
        if (target?.id != null) {
            if (target.isCheque) {
                setRemovedChequeIds(ids => ids.includes(target.id) ? ids : [...ids, target.id]);
            } else {
                setRemovedPagoIds(ids => ids.includes(target.id) ? ids : [...ids, target.id]);
            }
        }
        setPayments(prev => prev.filter(item => item._internalId !== internalId));
    }, []);

    const totals = useMemo(() => {
        // 1. Calculate Subtotal (Sum of (Price - Discount) * Qty)?
        // Wait, discount interpretation varies.
        // Usually: (Price * Qty) - Discount? Or (Price - Discount) * Qty?
        // Backend VentaService Logic:
        // Double precioFinal = calculateFinalPrice(precioBase, valorDescuento);
        // Double subtotal = itemReq.getCantidad() * precioFinal;
        // So Discount is PER UNIT.

        const subtotal = cartItems.reduce((sum, item) => sum + calculateCartItemSubtotal(item), 0);

        // 2. Global Discount and Surcharge
        // Backend Logic: Total = Subtotal - GlobalDiscount + GlobalSurcharge
        const total = Math.max(0, subtotal - globalDiscount + globalSurcharge);

        // 3. Payment validation (Issues #7, #8, #9)
        const totalPaid = payments.reduce((sum, p) => sum + p.amount, 0);
        const isOverpaid = totalPaid > total + saldoGenerado + 0.01; // Floating point safety

        return {
            subtotal, // This is actually Total before Global Discount/Surcharge
            total,
            globalDiscount,
            globalSurcharge,
            totalPaid,
            isOverpaid
        };
    }, [cartItems, globalDiscount, globalSurcharge, payments, saldoGenerado]);

    const validateSale = useCallback(() => {
        if (cartItems.length === 0) {
            return { isValid: false, error: 'No hay productos en el carrito.' };
        }
        return { isValid: true };
    }, [cartItems]);

    const loadCartFromPendingSale = useCallback((sale, availableMethods) => {
        setClientName(sale.clienteNombre || '');
        setInitialClientName(sale.clienteNombre || '');
        setInitialClientId(sale.clienteId || null);
        setSaleState(sale.tipoVenta || 'MINORISTA');
        setCartVersion(sale.version ?? 0);
        setGlobalDiscount(Math.max(0, Number(sale.descuentoGlobal) || 0));
        setGlobalSurcharge(Math.max(0, Number(sale.recargoGlobal) || 0));

        const mappedItems = buildCartItemsFromSaleItems(sale.items);
        setCartItems(mappedItems);

        setRemovedPagoIds([]);
        setRemovedChequeIds([]);
        setPayments(mapServerPaymentsAndCheques(sale.pagos, sale.cheques, availableMethods));
    }, []);

    const syncPaymentsFromServer = useCallback((serverPagos, serverCheques, availableMethods) => {
        const merged = mergeSyncedServerPayments({
            currentPayments: paymentsRef.current,
            removedPagoIds: removedPagoIdsRef.current,
            removedChequeIds: removedChequeIdsRef.current,
            serverPagos,
            serverCheques,
            availableMethods
        });
        setPayments(merged.payments);
        setRemovedPagoIds(merged.removedPagoIds);
        setRemovedChequeIds(merged.removedChequeIds);
    }, []);

    return {
        cartItems,
        clientName,
        setClientName,
        initialClientName,
        setInitialClientName,
        initialClientId,
        payments,
        removedPagoIds,
        removedChequeIds,
        saleType,
        setSaleType,
        addToCart,
        updateQuantity,
        updateProductData,
        updateMultipleProductsData,
        updateItemDiscount, // New
        updateItemSubItems, // New
        globalDiscount, // New
        setGlobalDiscount, // New
        globalSurcharge,
        setGlobalSurcharge,
        cartVersion,
        setCartVersion,
        saldoGenerado,
        setSaldoGenerado,
        removeFromCart,
        addPaymentMethod,
        removePaymentMethod,
        totals,
        validateSale,
        loadCartFromPendingSale,
        syncPaymentsFromServer
    };
}
