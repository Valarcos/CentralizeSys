import React, { useState, useEffect, useRef } from 'react';
import toast from 'react-hot-toast';
import './ProductConfigModal.css';
import { blockNonNumericKeys, sanitizeNumericPaste, enforceMoneyFormat } from '../utils/numericInput';

const roundMoney = (val) => Math.round((Number(val) || 0) * 100) / 100;

const formatInputNumber = (val, { blankIfZero = true } = {}) => {
    const num = Number(val) || 0;
    if (blankIfZero && num <= 0) return '';
    return num.toFixed(2).replace(/\.?0+$/, '');
};

function buildInitialSubItems(item) {
    if (!item) return [];
    if (item.subItems && item.subItems.length > 0) {
        return item.subItems.map(sub => ({ ...sub }));
    }
    return [{
        quantity: item.quantity,
        discount: item.discount || 0,
        reason: ''
    }];
}

export default function ProductConfigModal({ isOpen, onClose, onSave, item }) {
    const [subItems, setSubItems] = useState(() => buildInitialSubItems(item));
    const [editingField, setEditingField] = useState(null);
    const modalRef = useRef(null);
    const listRef = useRef(null);
    const lastPriceRef = useRef(null);

    // Auto-scroll on new subItem
    useEffect(() => {
        if (listRef.current) {
            listRef.current.scrollTop = listRef.current.scrollHeight;
        }
    }, [subItems.length]);

    // Focus Trap
    useEffect(() => {
        const handleKeyDown = (e) => {
            if (e.key === 'Tab' && modalRef.current) {
                const focusableElements = modalRef.current.querySelectorAll(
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

        if (isOpen) {
            document.addEventListener('keydown', handleKeyDown);
        }
        return () => {
            document.removeEventListener('keydown', handleKeyDown);
        };
    }, [isOpen]);

    if (!isOpen || !item || subItems.length === 0) return null;

    const totalQuantity = item.quantity;
    const basePrice = item.unitPrice;

    const handleAddRow = () => {
        setEditingField(null);
        if (subItems[0].quantity > 0) {
            const next = subItems.map((sub, i) => (
                i === 0 ? { ...sub, quantity: sub.quantity - 1 } : { ...sub }
            ));
            next.push({ quantity: 1, discount: 0, reason: '' });
            setSubItems(next);

            setTimeout(() => {
                if (lastPriceRef.current) {
                    lastPriceRef.current.focus();
                    lastPriceRef.current.select();
                }
            }, 50);
        } else {
            toast.error("No hay más cantidad disponible para dividir.");
        }
    };

    const handleRemoveRow = (index) => {
        if (index === 0) return; // Cannot remove default row
        setEditingField(null);
        const removedQty = subItems[index].quantity;
        const next = subItems
            .map((sub, i) => (i === 0 ? { ...sub, quantity: sub.quantity + removedQty } : { ...sub }))
            .filter((_, i) => i !== index);
        setSubItems(next);
    };

    const handleQtyChange = (index, value) => {
        const val = parseInt(value, 10);
        if (isNaN(val) || val < 1 || index === 0) return;

        const diff = val - subItems[index].quantity;
        if (subItems[0].quantity - diff < 0) {
            toast.error("La cantidad supera el total disponible.");
            return;
        }

        setSubItems(prev => prev.map((sub, i) => {
            if (i === 0) return { ...sub, quantity: sub.quantity - diff };
            if (i === index) return { ...sub, quantity: val };
            return sub;
        }));
    };

    const updateSubItemDiscount = (index, rawDiscount) => {
        const clamped = roundMoney(Math.min(basePrice, Math.max(0, rawDiscount)));
        setSubItems(prev => prev.map((sub, i) => (
            i === index ? { ...sub, discount: clamped } : sub
        )));
    };

    const handlePctDiscountChange = (index, value) => {
        const raw = enforceMoneyFormat(value);
        setEditingField({ index, field: 'pct', raw });
        const pct = parseFloat(raw) || 0;
        updateSubItemDiscount(index, basePrice * (pct / 100));
    };

    const handleAbsDiscountChange = (index, value) => {
        const raw = enforceMoneyFormat(value);
        setEditingField({ index, field: 'abs', raw });
        updateSubItemDiscount(index, parseFloat(raw) || 0);
    };

    const handlePriceChange = (index, value) => {
        const raw = enforceMoneyFormat(value);
        setEditingField({ index, field: 'price', raw });
        const finalPrice = parseFloat(raw) || 0;
        updateSubItemDiscount(index, basePrice - finalPrice);
    };

    const handleReasonChange = (index, value) => {
        setSubItems(prev => prev.map((sub, i) => (
            i === index ? { ...sub, reason: value } : sub
        )));
    };

    const currentTotalQty = (subItems || []).reduce((acc, curr) => acc + curr.quantity, 0);
    const isValid = currentTotalQty === totalQuantity;

    const handleSave = () => {
        if (!isValid) {
            toast.error("Las cantidades no coinciden con el total.");
            return;
        }
        setEditingField(null);
        onSave(item.product.id, subItems);
    };

    return (
        <div className="modal-overlay">
            <div className="modal-content product-config-modal" ref={modalRef}>
                <div className="config-modal-header">
                    <h2>Configurar Producto: {item.product.descripcion}</h2>
                </div>

                <div className="config-modal-body">
                    <div className="config-info-box">
                        <div className="config-info-row">
                            <div className="config-info-label"><strong>Precio Base:</strong></div>
                            <div className="config-info-value">${basePrice.toFixed(2)}</div>
                        </div>
                        <div className="config-info-row">
                            <div className="config-info-label"><strong>Cantidad Total:</strong></div>
                            <div className="config-info-value">{totalQuantity} unidades</div>
                        </div>
                    </div>

                    <div className="config-list-header">
                        <span className="col-qty">Cant.</span>
                        <span className="col-disc-pct">% Desc.</span>
                        <span className="col-disc-abs">$ Desc.</span>
                        <span className="col-price">Precio Final</span>
                        <span className="col-reason">Razón de Descuento</span>
                        <span className="col-action"></span>
                    </div>

                    <div className="config-list-container" ref={listRef}>
                        {(subItems || []).map((sub, index) => {
                            const isEditingPct = editingField?.index === index && editingField?.field === 'pct';
                            const isEditingAbs = editingField?.index === index && editingField?.field === 'abs';
                            const isEditingPrice = editingField?.index === index && editingField?.field === 'price';
                            const pctValue = isEditingPct
                                ? editingField.raw
                                : (basePrice > 0 ? formatInputNumber((sub.discount / basePrice) * 100) : '');
                            const absValue = isEditingAbs
                                ? editingField.raw
                                : formatInputNumber(sub.discount);
                            const priceValue = isEditingPrice
                                ? editingField.raw
                                : formatInputNumber(Math.max(0, basePrice - (Number(sub.discount) || 0)), { blankIfZero: false });

                            return (
                            <div key={index} className="config-row">
                                <div className="col-qty">
                                    <input
                                        type="number"
                                        min={index === 0 ? '0' : '1'}
                                        className="config-qty-input"
                                        value={sub.quantity}
                                        readOnly={index === 0}
                                        onChange={(e) => handleQtyChange(index, e.target.value)}
                                        title={index === 0 ? "Cantidad calculada automáticamente" : "Cantidad"}
                                    />
                                </div>
                                <div className="col-disc-pct">
                                    <input
                                        type="text"
                                        inputMode="decimal"
                                        className="config-disc-input"
                                        aria-label={`Descuento porcentaje fila ${index + 1}`}
                                        placeholder="%"
                                        value={pctValue}
                                        onChange={(e) => handlePctDiscountChange(index, e.target.value)}
                                        onBlur={() => setEditingField(null)}
                                        onKeyDown={blockNonNumericKeys}
                                        onPaste={sanitizeNumericPaste}
                                    />
                                </div>
                                <div className="col-disc-abs">
                                    <input
                                        type="text"
                                        inputMode="decimal"
                                        className="config-disc-input"
                                        aria-label={`Descuento monto fila ${index + 1}`}
                                        placeholder="$0"
                                        value={absValue}
                                        onChange={(e) => handleAbsDiscountChange(index, e.target.value)}
                                        onBlur={() => setEditingField(null)}
                                        onKeyDown={blockNonNumericKeys}
                                        onPaste={sanitizeNumericPaste}
                                    />
                                </div>
                                <div className="col-price">
                                    <div className="price-input-wrapper">
                                        <span className="currency-symbol">$</span>
                                        <input
                                            type="text"
                                            inputMode="decimal"
                                            min="0"
                                            aria-label={`Precio final fila ${index + 1}`}
                                            className="config-price-input"
                                            value={priceValue}
                                            ref={index === subItems.length - 1 ? lastPriceRef : null}
                                            onChange={(e) => handlePriceChange(index, e.target.value)}
                                            onBlur={() => setEditingField(null)}
                                            onKeyDown={blockNonNumericKeys}
                                            onPaste={sanitizeNumericPaste}
                                        />
                                    </div>
                                </div>
                                <div className="col-reason">
                                    <input
                                        type="text"
                                        className="config-reason-input"
                                        placeholder="Explique el descuento"
                                        value={sub.reason || ''}
                                        onChange={(e) => handleReasonChange(index, e.target.value)}
                                        disabled={index === 0}
                                        title={index === 0 ? "El precio por defecto no lleva razón." : "Motivo del descuento"}
                                    />
                                </div>
                                <div className="col-action">
                                    {index > 0 ? (
                                        <button className="config-remove-btn" onClick={() => handleRemoveRow(index)}>×</button>
                                    ) : (
                                        <div className="config-remove-placeholder"></div>
                                    )}
                                </div>
                            </div>
                            );
                        })}
                    </div>

                    <button
                        className="config-add-btn"
                        onClick={handleAddRow}
                        disabled={subItems[0].quantity <= 1}
                    >
                        + Agregar configuración
                    </button>
                </div>

                <div className="config-modal-actions">
                    <button className="config-cancel-btn" onClick={() => { setEditingField(null); onClose(); }}>Cancelar</button>
                    <button
                        className="config-confirm-btn"
                        onClick={handleSave}
                        disabled={!isValid}
                    >
                        Guardar Cambios
                    </button>
                </div>
            </div>
        </div>
    );
}
