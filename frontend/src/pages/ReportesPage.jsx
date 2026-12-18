import { useState, useEffect, useCallback, useMemo, useRef } from 'react';
import api from '../services/api';
import { formatCurrency, getTodayArgentina } from '../utils/format';
import { logger } from '../utils/logger';
import { PAYMENT_COMPLETE_EPSILON } from '../utils/uiGuards';
import toast from 'react-hot-toast';
import GastosVariosSection from '../components/GastosVariosSection';
import JumpButtons from '../components/JumpButtons';
import './ReportesPage.css';

const REPORT_YEAR_MIN = 2020;
const REPORT_YEAR_MAX = 2100;

const getContraClass = (value, negativeClass = 'refund-active', zeroClass = 'refund-zero') =>
    (value ?? 0) < -PAYMENT_COMPLETE_EPSILON ? negativeClass : zeroClass;

export default function ReportesPage() {
    const [granularity, setGranularity] = useState('MONTH'); // 'DAY' | 'MONTH' | 'YEAR'
    const [date, setDate] = useState(() => getTodayArgentina());
    const [year, setYear] = useState(() => Number(getTodayArgentina().slice(0, 4)));
    const [yearInput, setYearInput] = useState(() => getTodayArgentina().slice(0, 4));
    const [month, setMonth] = useState(() => Number(getTodayArgentina().slice(5, 7)));

    const [stats, setStats] = useState(null);
    const [loading, setLoading] = useState(false);
    const [fetchError, setFetchError] = useState(null);
    const [securityPin, setSecurityPin] = useState(localStorage.getItem('reportSecurityPin') || '');
    const [pinInput, setPinInput] = useState('');
    const [isLocked, setIsLocked] = useState(true);
    const isMounted = useRef(true);
    const isUnlockingRef = useRef(false);

    useEffect(() => {
        isMounted.current = true;
        return () => { isMounted.current = false; };
    }, []);

    const filterParams = useMemo(() => {
        const params = {};
        if (granularity === 'YEAR') {
            params.year = year;
        } else if (granularity === 'MONTH') {
            params.year = year;
            params.month = month;
        } else if (granularity === 'DAY') {
            const [y, m, d] = date.split('-');
            params.year = y;
            params.month = parseInt(m, 10);
            params.day = parseInt(d, 10);
        }
        return params;
    }, [granularity, year, month, date]);

    const loadStats = useCallback(async () => {
        if (!securityPin) return; // Wait for PIN to be submitted

        setLoading(true);
        setFetchError(null);
        try {
            const res = await api.get('/reportes/estadisticas', {
                params: filterParams,
                headers: { 'X-Security-Pin': securityPin },
                silent: true
            });
            if (isMounted.current) {
                localStorage.setItem('reportSecurityPin', securityPin);
                setPinInput('');
                setStats(res.data);
                setFetchError(null);
                setIsLocked(false);
            }
        } catch (error) {
            logger.error('[ReportesPage::loadStats]', error);
            if (error.response && (error.response.status === 401 || error.response.status === 403)) {
                if (isMounted.current) {
                    setFetchError(null);
                    setIsLocked(true);
                    setSecurityPin('');
                    setPinInput('');
                    localStorage.removeItem('reportSecurityPin');
                }
                toast.error("PIN incorrecto o no configurado.");
            } else {
                if (isMounted.current) {
                    setIsLocked(false);
                    setStats(null);
                    setFetchError("Error al cargar las estadísticas financieras");
                }
                toast.error("Error al cargar las estadísticas financieras");
            }
        } finally {
            isUnlockingRef.current = false;
            if (isMounted.current) {
                setLoading(false);
            }
        }
    }, [filterParams, securityPin]);

    // Auto-refresh when parameters change
    useEffect(() => {
        if (securityPin) {
            loadStats();
        }
    }, [loadStats, securityPin]);

    const handlePinSubmit = (e) => {
        e.preventDefault();
        if (loading || isUnlockingRef.current) return;
        const trimmed = pinInput.trim();
        if (!trimmed) return;
        isUnlockingRef.current = true;
        setSecurityPin(trimmed);
    };

    const rc = stats?.rendimientoComercial;
    const fc = stats?.flujoDeCaja;

    if (isLocked) {
        return (
            <div className="reportes-page lock-screen">
                <div className="lock-container" style={{ maxWidth: '400px', margin: '100px auto', padding: '30px', background: 'white', borderRadius: '12px', boxShadow: '0 8px 24px rgba(0,0,0,0.1)', textAlign: 'center' }}>
                    <h2 style={{ marginBottom: '15px' }}>🔒 Acceso Restringido</h2>
                    <p style={{ color: '#64748b', marginBottom: '25px' }}>Por favor, ingrese su PIN de seguridad para ver los reportes.</p>
                    <form onSubmit={handlePinSubmit}>
                        <input
                            type="password"
                            value={pinInput}
                            onChange={(e) => setPinInput(e.target.value)}
                            placeholder="PIN numérico"
                            style={{ width: '100%', padding: '12px', marginBottom: '20px', fontSize: '1.5rem', textAlign: 'center', letterSpacing: '8px', borderRadius: '8px', border: '1px solid #cbd5e1' }}
                            autoFocus
                        />
                        <button type="submit" className="primary massive" style={{ width: '100%' }} disabled={loading}>
                            {loading ? 'Verificando...' : 'Desbloquear'}
                        </button>
                    </form>
                </div>
            </div>
        );
    }

    return (
        <div className="reportes-page">
            <div className="reportes-header">
                <h1>Reportes Financieros</h1>
            </div>

            {/* Instruction 3: Controls row — toggles + date pickers share the same horizontal container */}
            <div className="reportes-controls-row">
                <div className="granularity-toggles">
                    <button
                        className={`toggle-btn-massive ${granularity === 'DAY' ? 'active' : ''}`}
                        onClick={() => setGranularity('DAY')}
                    >
                        📅 Por Día
                    </button>
                    <button
                        className={`toggle-btn-massive ${granularity === 'MONTH' ? 'active' : ''}`}
                        onClick={() => setGranularity('MONTH')}
                    >
                        📅 Por Mes
                    </button>
                    <button
                        className={`toggle-btn-massive ${granularity === 'YEAR' ? 'active' : ''}`}
                        onClick={() => setGranularity('YEAR')}
                    >
                        📅 Por Año
                    </button>
                </div>

                <div className="date-selectors">
                    {granularity === 'DAY' && (
                        <div className="filter-group">
                            <label>Día:</label>
                            <input
                                type="date"
                                value={date}
                                onChange={(e) => {
                                    if (/^\d{4}-\d{2}-\d{2}$/.test(e.target.value)) {
                                        setDate(e.target.value);
                                    }
                                }}
                            />
                        </div>
                    )}

                    {(granularity === 'MONTH' || granularity === 'YEAR') && (
                        <div className="filter-group">
                            <label>Año:</label>
                            <input
                                type="number"
                                value={yearInput}
                                onChange={(e) => {
                                    const raw = e.target.value;
                                    setYearInput(raw);
                                    if (/^\d{4}$/.test(raw.trim())) {
                                        const parsed = parseInt(raw.trim(), 10);
                                        if (parsed >= REPORT_YEAR_MIN && parsed <= REPORT_YEAR_MAX) {
                                            setYear(parsed);
                                        }
                                    }
                                }}
                                onBlur={() => {
                                    const trimmed = yearInput.trim();
                                    const parsed = parseInt(trimmed, 10);
                                    if (!/^\d{4}$/.test(trimmed) || Number.isNaN(parsed) || parsed < REPORT_YEAR_MIN || parsed > REPORT_YEAR_MAX) {
                                        setYearInput(String(year));
                                    }
                                }}
                                min={REPORT_YEAR_MIN}
                                max={REPORT_YEAR_MAX}
                                style={{ width: '90px' }}
                            />
                        </div>
                    )}

                    {granularity === 'MONTH' && (
                        <div className="filter-group">
                            <label>Mes:</label>
                            <select
                                value={month}
                                onChange={(e) => setMonth(parseInt(e.target.value, 10))}
                            >
                                {[...Array(12)].map((_, i) => (
                                    <option key={i + 1} value={i + 1}>
                                        {new Date(0, i).toLocaleString('es', { month: 'long' }).toUpperCase()}
                                    </option>
                                ))}
                            </select>
                        </div>
                    )}
                </div>
            </div>


            {/* Visual Blocks */}
            {loading ? (
                <div className="loading-state">Calculando reportes...</div>
            ) : fetchError ? (
                <div className="error-state" role="alert">
                    <p>{fetchError}</p>
                    <button className="primary" onClick={loadStats}>Reintentar</button>
                </div>
            ) : stats && rc && fc ? (
                <>
                    <ComercialStatsSection rc={rc} />
                    <CajaStatsSection fc={fc} />

                    {/* LENS 3: Estado Actual del Negocio (Tiempo Real — Unfiltered Snapshot) */}
                    <section className="report-section snapshot">
                        <div className="snapshot-header-wrap">
                            <h2 className="report-section-title">📌 ESTADO ACTUAL DEL NEGOCIO</h2>
                            <span className="snapshot-badge">En tiempo real · Independiente del período seleccionado</span>
                        </div>
                        <div className="stats-grid">
                            <div className="stat-card card-pendientes">
                                <h3>Pedidos Pendientes (Por Cobrar)</h3>
                                <div className="value">{formatCurrency(rc.ventasPendientes)}</div>
                                <div className="cashin-breakdown">
                                    <div className="breakdown-row">
                                        <span>Pedidos abiertos</span>
                                        <strong>{rc.pedidosPendientesCount}</strong>
                                    </div>
                                    <div className="breakdown-row">
                                        <span>Total bruto pedidos</span>
                                        <strong>{formatCurrency(rc.pedidosPendientesBruto)}</strong>
                                    </div>
                                    <div className="breakdown-row">
                                        <span>Señas ya abonadas</span>
                                        <strong>{formatCurrency(rc.pedidosPendientesSenas)}</strong>
                                    </div>
                                </div>
                            </div>

                            <div className="stat-card card-debt">
                                <h3>Cuentas Corrientes</h3>
                                <div className="value">{formatCurrency(rc.deudasCtaCte)}</div>
                                <div className="sub-value">Total de fiados activos de clientes</div>
                            </div>

                            <div className="stat-card card-debt">
                                <h3>Cheques por Cobrar</h3>
                                <div className="value">{formatCurrency(rc.chequesPorCobrar)}</div>
                                <div className="sub-value">Cheques pendientes con fecha hoy o futura</div>
                            </div>

                            <div className={`stat-card card-debt ${rc.chequesExpirados > 0 ? 'card-expired-alert' : ''}`}>
                                <h3>Cheques Expirados</h3>
                                <div className="value">{formatCurrency(rc.chequesExpirados)}</div>
                                <div className="sub-value">Cheques pendientes con fecha de cobro pasada</div>
                            </div>
                        </div>
                    </section>
                </>
            ) : (
                <div className="empty-state">No se pudieron cargar los datos.</div>
            )}


            {/* SECTION 3: Gastos Varios (Moved OUTSIDE loading ternary to prevent unmounting and state reset) */}
            <GastosVariosSection onGastosChanged={loadStats} filterParams={filterParams} />
            <JumpButtons targetTopSelector=".reportes-page" />
        </div>
    );
}

function ComercialStatsSection({ rc }) {
    const ingresosNetos = rc?.ingresosVentas ?? 0;
    const ingresosBrutos = rc?.ingresosBrutos ?? ingresosNetos;
    const reversasIngresos = rc?.reversasIngresos ?? 0;
    const costoNeto = rc?.costoTotalVendido ?? 0;
    const costoBruto = rc?.costoBruto ?? costoNeto;
    const recuperoCosto = rc?.recuperoCosto ?? 0;
    const unidadesNetas = rc?.productosVendidos ?? 0;
    const unidadesBrutas = rc?.unidadesVendidasBrutas ?? Math.max(0, unidadesNetas);
    const unidadesDevueltas = rc?.unidadesDevueltas ?? Math.max(0, -unidadesNetas);

    const gananciaBruta = ingresosNetos - costoNeto;
    const hasPositiveNetSales = ingresosNetos > PAYMENT_COMPLETE_EPSILON;
    const margenPct = hasPositiveNetSales ? (gananciaBruta / ingresosNetos) * 100 : null;
    const isNegativeProfit = gananciaBruta < -PAYMENT_COMPLETE_EPSILON;
    const unitLabel = Math.abs(unidadesNetas) === 1 ? 'ud. neta' : 'ud. netas';

    return (
        <section className="report-section comercial">
            <h2 className="report-section-title">📊 RENDIMIENTO COMERCIAL</h2>
            <div className="stats-grid">
                <div className="stat-card card-revenue">
                    <div className="card-header-row">
                        <h3>Ventas Netas (Ingresos)</h3>
                        {ingresosNetos < -PAYMENT_COMPLETE_EPSILON && (
                            <span className="status-pill-reversion">▼ Reversión neta</span>
                        )}
                    </div>
                    <div className="value">{formatCurrency(ingresosNetos)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Ventas brutas</span>
                            <strong>{formatCurrency(ingresosBrutos)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Dev. y anulaciones</span>
                            <strong className={getContraClass(reversasIngresos)}>{formatCurrency(reversasIngresos)}</strong>
                        </div>
                    </div>
                </div>

                <div className="stat-card card-cogs">
                    <div className="card-header-row">
                        <h3>Costo de Mercadería (Neto)</h3>
                        {costoNeto < -PAYMENT_COMPLETE_EPSILON && (
                            <span className="status-pill-reversion">▼ Recupero neto</span>
                        )}
                    </div>
                    <div className="value">{formatCurrency(costoNeto)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Costo bruto vendido</span>
                            <strong>{formatCurrency(costoBruto)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Recupero stock (dev./anul.)</span>
                            <strong className={getContraClass(recuperoCosto, 'refund-recovery')}>{formatCurrency(recuperoCosto)}</strong>
                        </div>
                    </div>
                </div>

                <div className={`stat-card card-profit ${isNegativeProfit ? 'card-profit-negative' : ''}`}>
                    <div className="card-header-row">
                        <h3>Ganancia Bruta</h3>
                        {isNegativeProfit && (
                            <span className="status-pill-reversion">▼ Pérdida neta</span>
                        )}
                    </div>
                    <div className="value">{formatCurrency(gananciaBruta)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Ventas netas</span>
                            <strong>{formatCurrency(ingresosNetos)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Costo neto</span>
                            <strong>{formatCurrency(costoNeto)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Margen comercial</span>
                            <strong>
                                {margenPct !== null ? `${margenPct.toFixed(1)}%` : 'Sin margen (ventas netas ≤ $0)'}
                            </strong>
                        </div>
                    </div>
                </div>

                <div className="stat-card card-volume">
                    <h3>Volumen de Productos</h3>
                    <div className="value">
                        {unidadesNetas} <span className="value-unit">{unitLabel}</span>
                    </div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Vendidas (bruto)</span>
                            <strong>{unidadesBrutas} ud.</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Devueltas / anuladas</span>
                            <strong className={unidadesDevueltas > 0 ? 'refund-active' : 'refund-zero'}>
                                {unidadesDevueltas > 0 ? `-${unidadesDevueltas} ud.` : '0 ud.'}
                            </strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Compradas (stock)</span>
                            <strong>{rc?.productosComprados ?? 0} ud.</strong>
                        </div>
                    </div>
                </div>
            </div>
        </section>
    );
}

function CajaStatsSection({ fc }) {
    const comprasEfectivo = fc?.comprasEfectivo ?? fc?.egresosEfectivo ?? 0;
    const reembolsosSalida = fc?.reembolsosEfectivo ?? 0;
    const gastosBruto = fc?.gastosVariosBruto ?? fc?.gastosVariosEfectivo ?? 0;
    const gastosAnulaciones = fc?.gastosVariosAnulaciones ?? 0;
    const ingresosContado = fc?.ingresosContado ?? 0;
    const ingresosDeudas = fc?.ingresosDeudas ?? 0;
    const senasRecibidas = fc?.senasRecibidas ?? 0;
    const ingresosCheques = fc?.ingresosCheques ?? 0;

    return (
        <section className="report-section caja">
            <h2 className="report-section-title">💵 REPORTE DE CAJA</h2>
            <div className="stats-grid">
                <div className="stat-card card-cashin">
                    <div className="card-header-row">
                        <h3>Dinero Entrante (Cobros)</h3>
                        {(fc?.ingresosEfectivo || 0) < -PAYMENT_COMPLETE_EPSILON && (
                            <span className="status-pill-reversion">▼ Reversión neta</span>
                        )}
                    </div>
                    <div className="value">{formatCurrency(fc?.ingresosEfectivo)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Ventas al contado</span>
                            <strong className={getContraClass(ingresosContado, 'refund-active', '')}>
                                {formatCurrency(ingresosContado)}
                            </strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Señas recibidas</span>
                            <strong className={getContraClass(senasRecibidas, 'refund-active', '')}>
                                {formatCurrency(senasRecibidas)}
                            </strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Cobros de deudas</span>
                            <strong className={getContraClass(ingresosDeudas, 'refund-active', '')}>
                                {formatCurrency(ingresosDeudas)}
                            </strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Cheques cobrados</span>
                            <strong className={getContraClass(ingresosCheques, 'refund-active', '')}>
                                {formatCurrency(ingresosCheques)}
                            </strong>
                        </div>
                    </div>
                </div>

                <div className="stat-card card-cashout">
                    <h3>Dinero Saliente</h3>
                    <div className="value">{formatCurrency(fc?.egresosEfectivo)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Compras y ajustes importación</span>
                            <strong>{formatCurrency(comprasEfectivo)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Reembolsos a clientes (dev./anul. ventas)</span>
                            <strong className={reembolsosSalida > PAYMENT_COMPLETE_EPSILON ? 'refund-active' : 'refund-zero'}>
                                {formatCurrency(reembolsosSalida)}
                            </strong>
                        </div>
                    </div>
                </div>

                {/* Note for future maintainers: gastosAnulaciones arrives signed (<= 0) per contra-ledger math
                    (net = bruto + anulaciones), while the UI formula tip reads "-" conceptually for store owners. */}
                <div className="stat-card card-gastos">
                    <div className="card-header-row">
                        <h3>Gastos Varios</h3>
                        {(fc?.gastosVariosEfectivo || 0) < -PAYMENT_COMPLETE_EPSILON && (
                            <span className="status-pill-reversion">▼ Reintegro gastos</span>
                        )}
                    </div>
                    <div className="value">{formatCurrency(fc?.gastosVariosEfectivo)}</div>
                    <div className="cashin-breakdown">
                        <div className="breakdown-row">
                            <span>Gastos registrados</span>
                            <strong>{formatCurrency(gastosBruto)}</strong>
                        </div>
                        <div className="breakdown-row">
                            <span>Gastos anulados (reintegros)</span>
                            <strong className={getContraClass(gastosAnulaciones, 'refund-recovery')}>
                                {formatCurrency(gastosAnulaciones)}
                            </strong>
                        </div>
                    </div>
                    <div className="card-formula-tip">Gastos registrados - Gastos anulados (reintegros)</div>
                </div>

                <div className="stat-card card-net">
                    <h3>Balance Neto</h3>
                    <div className="value">{formatCurrency(fc?.balanceNeto)}</div>
                    <div className="sub-value">Dinero Entrante - Dinero Saliente - Gastos Varios</div>
                </div>
            </div>
        </section>
    );
}
