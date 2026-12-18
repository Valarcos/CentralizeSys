package com.centralizesys.service;

import com.centralizesys.exception.BusinessRuleException;
import com.centralizesys.exception.ResourceNotFoundException;
import com.centralizesys.model.dto.PageResponse;
import com.centralizesys.model.debt.PagoDeudaRequest;
import com.centralizesys.model.product.Product;
import com.centralizesys.model.product.StockLocation;
import com.centralizesys.model.returns.DevolucionRequest;
import com.centralizesys.model.sales.*;
import com.centralizesys.repository.ClienteRepository;
import com.centralizesys.repository.DevolucionesRepository;
import com.centralizesys.repository.DeudoresRepository;
import com.centralizesys.repository.ProductRepository;
import com.centralizesys.repository.StockRepository;
import com.centralizesys.repository.VentaRepository;
import com.centralizesys.repository.AlertaChequeRepository;
import com.centralizesys.model.cheque.AlertaCheque;
import com.centralizesys.model.cheque.AlertaChequeRequest;
import com.centralizesys.security.SecurityUtils;
import com.centralizesys.util.Constants;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

@Service
public class VentaService {

    private final VentaRepository ventaRepository;
    private final ProductRepository productRepository;
    private final StockRepository stockRepository;
    private final DeudoresRepository deudoresRepository;
    private final AuditoriaService auditoriaService;
    private final AlertaChequeRepository alertaChequeRepository;
    private final com.centralizesys.repository.MetodoPagoRepository metodoPagoRepository;
    private final ClienteRepository clienteRepository;
    private final DevolucionesRepository devolucionesRepository;

    private static final String ANULADA = Constants.ESTADO_ANULADA;
    private static final String PENDIENTE = Constants.ESTADO_PENDIENTE;
    private static final String ACTIVA = Constants.ESTADO_ACTIVA;
    private static final String MINORISTA = "MINORISTA";
    private static final String VENTA_PENDIENTE = "Venta Pendiente";
    private static final Double PAYMENT_COMPLETE_EPSILON = Constants.PAYMENT_COMPLETE_EPSILON;
    private static final String COBRADO = Constants.ESTADO_COBRADO;
    private static final String ALERTA_CHEQUE = "AlertaCheque";
    private static final String SALDO_ACRONIMO = Constants.ACRONIMO_SALDO;
    private static final String CANCELADA_PENDIENTE = Constants.ESTADO_CANCELADA_PENDIENTE;
    private static final String DEVUELTA_TOTAL = Constants.ESTADO_DEVUELTA_TOTAL;
    private static final String DEUDA_FIADO = Constants.TIPO_ORIGEN_DEUDA_FIADO;
    private static final String ENTITY_VENTA = "Venta";
    private static final String MSG_CHEQUE_ID_PREFIX = "Cheque ID ";
    private static final String DEFAULT_CLIENT_NAME = "Consumidor Final";
    private static final String MSG_SALDO_NOT_CONFIGURED = "Método SALDO no configurado.";
    private static final String MSG_METODO_PAGO_NOT_FOUND = "Método de pago no encontrado.";

    private record PendingPaymentDiff(
            List<PagoVenta> activePagos,
            java.util.Set<Long> pagoIdsToRemove,
            List<AlertaCheque> activeCheques,
            java.util.Set<Long> chequeIdsToRemove) {}

    private record PendingPaymentUpdate(
            Long pendingId,
            Venta pendingSale,
            Long resolvedClienteId,
            Long usuarioId,
            PendingPaymentDiff diff,
            VentaRequest request) {}

    private record CancellationTarget(
            Long ventaId,
            Long clienteId,
            Double ventaSaldoGenerado,
            Boolean isPendingDeposit) {}

    private record CancellationPayments(
            List<PagoVenta> pagosVentaActivos,
            List<com.centralizesys.model.debt.PagoDeuda> pagosDeudaActivos) {}

    private record CancellationReversalRequest(
            CancellationTarget target,
            CancellationPayments payments,
            String tipoReembolso,
            Long usuarioId) {}

    public VentaService(VentaRepository ventaRepository,
                        ProductRepository productRepository,
                        StockRepository stockRepository,
                        DeudoresRepository deudoresRepository,
                        AuditoriaService auditoriaService,
                        AlertaChequeRepository alertaChequeRepository,
                        com.centralizesys.repository.MetodoPagoRepository metodoPagoRepository,
                        ClienteRepository clienteRepository,
                        DevolucionesRepository devolucionesRepository) {
        this.ventaRepository       = ventaRepository;
        this.productRepository     = productRepository;
        this.stockRepository       = stockRepository;
        this.deudoresRepository    = deudoresRepository;
        this.auditoriaService      = auditoriaService;
        this.alertaChequeRepository = alertaChequeRepository;
        this.metodoPagoRepository  = metodoPagoRepository;
        this.clienteRepository     = clienteRepository;
        this.devolucionesRepository = devolucionesRepository;
    }

    public PageResponse<Venta> getVentasPage(String startDate, String endDate, String searchParam, int page, int size) {
        LocalDateTime end = (endDate == null || endDate.isBlank()) ? Constants.nowArt() : LocalDate.parse(endDate).atTime(23, 59, 59, 999999999);
        LocalDateTime start = (startDate == null || startDate.isBlank()) ? end.minusDays(30).withHour(0).withMinute(0).withSecond(0).withNano(0) : LocalDate.parse(startDate).atStartOfDay();

        if (searchParam == null || searchParam.isBlank()) {
            long daysDiff = java.time.temporal.ChronoUnit.DAYS.between(start.atZone(Constants.ART_ZONE_ID), end.atZone(Constants.ART_ZONE_ID));
            if (daysDiff < 0) throw new BusinessRuleException("La fecha de inicio no puede ser posterior a la fecha de fin.");
            if (daysDiff > 60) throw new BusinessRuleException("El rango de fechas no puede exceder los 60 días.");
        }

        size = Math.min(size, 100);
        int offset = page * size;
        List<Venta> ventas = ventaRepository.findVentasByFechaBetween(start, end, searchParam, size, offset);
        long totalElements = ventaRepository.countVentasByFechaBetween(start, end, searchParam);
        long totalPages = (long) Math.ceil((double) totalElements / size);

        return new PageResponse<>(ventas, (long) page, (long) size, totalElements, totalPages);
    }

    public PageResponse<Venta> getVentasPendientesPage(String startDate, String endDate, int page, int size) {
        size = Math.min(size, 100);
        LocalDateTime end = (endDate == null || endDate.isBlank()) ? Constants.nowArt() : LocalDate.parse(endDate).atTime(23, 59, 59, 999999999);
        LocalDateTime start = (startDate == null || startDate.isBlank()) ? end.minusDays(30).withHour(0).withMinute(0).withSecond(0).withNano(0) : LocalDate.parse(startDate).atStartOfDay();

        long daysDiff = java.time.temporal.ChronoUnit.DAYS.between(start.atZone(Constants.ART_ZONE_ID), end.atZone(Constants.ART_ZONE_ID));
        if (daysDiff < 0) throw new BusinessRuleException("La fecha de inicio no puede ser posterior a la fecha de fin.");
        if (daysDiff > 60) throw new BusinessRuleException("El rango de fechas no puede exceder los 60 días.");

        int offset = page * size;
        List<Venta> ventas = ventaRepository.findVentasPendientesByFechaBetween(start, end, size, offset);
        long totalElements = ventaRepository.countVentasPendientesByFechaBetween(start, end);
        long totalPages = (long) Math.ceil((double) totalElements / size);

        return new PageResponse<>(ventas, (long) page, (long) size, totalElements, totalPages);
    }

    public List<String> getClientes() {
        return ventaRepository.findDistinctClientNames();
    }

    public VentaResponse getVentaById(Long id) {
        Venta venta = ventaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException(ENTITY_VENTA, id));
        List<DetalleVenta> detalles = ventaRepository.findDetallesByVentaId(id);

        // Populate devoluciones para que el UI pueda calcular netRemaining
        detalles.forEach(d -> {
            Long yaDevuelta = devolucionesRepository.sumCantidadDevueltaByDetalleId(d.getId());
            d.setCantidadDevuelta(yaDevuelta);
        });

        List<PagoVenta> pagos = ventaRepository.findPagosActivosByVentaId(id);
        String vendedorNombre = ventaRepository.findVendedorNombre(venta.getUsuarioId());

        return new VentaResponse(
                venta.getId(),
                venta.getFecha(),
                venta.getClienteNombre(),
                venta.getClienteId(),
                vendedorNombre,
                venta.getTotalVenta(),
                venta.getDescuentoGlobal(),
                venta.getRecargoGlobal(),
                venta.getTipoVenta(),
                detalles,
                pagos,
                null,
                venta.getEstado(),
                venta.getCostoTotal(),
                venta.getVersion()
        );
    }

    /**
     * Builds an authoritative, single-transaction snapshot of a sale for receipt rendering.
     * totalPagado mirrors finalizarVenta: active payments plus still-PENDIENTE cheques.
     */
    @Transactional(readOnly = true)
    public VentaReceiptDto getVentaReceipt(Long id) {
        VentaResponse venta = getVentaById(id);
        List<AlertaCheque> cheques = alertaChequeRepository.findByVentaId(id).stream()
                .filter(c -> !ANULADA.equals(c.getEstado()))
                .toList();
        com.centralizesys.model.debt.DeudaResponse deuda = deudoresRepository.findByVentaId(id).orElse(null);

        double totalPagado = calculateReceiptTotalPagado(venta.getPagos(), cheques);
        double totalVenta = venta.getTotalVenta() != null ? venta.getTotalVenta() : 0.0;

        Venta ventaEntity = ventaRepository.findById(id).orElse(null);
        List<com.centralizesys.model.debt.PagoDeuda> activeDebtPagos = (deuda != null)
                ? deudoresRepository.getPagosByDeudaId(deuda.getId()).stream()
                        .filter(pd -> !Boolean.TRUE.equals(pd.getAnulado()))
                        .toList()
                : Collections.emptyList();
        Double rawLiquidPaid = computeLiquidPaid(venta.getPagos(), activeDebtPagos, new java.util.HashMap<>());
        double alreadyCreditedSaldo = (ventaEntity != null && !PENDIENTE.equals(venta.getEstado())
                && ventaEntity.getSaldoGenerado() != null && ventaEntity.getSaldoGenerado() > 0.0)
                ? ventaEntity.getSaldoGenerado()
                : 0.0;
        double totalLiquidPaid = Math.max(0.0, roundMoney(rawLiquidPaid - alreadyCreditedSaldo));

        return VentaReceiptDto.builder()
                .venta(venta)
                .items(venta.getItems())
                .pagos(venta.getPagos())
                .cheques(cheques)
                .deuda(deuda)
                .subtotalItems(computeItemsSubtotal(venta.getItems()))
                .totalDescuentos(venta.getDescuentoGlobal())
                .totalRecargos(venta.getRecargoGlobal())
                .totalVenta(totalVenta)
                .totalPagado(totalPagado)
                .saldoRestante(roundMoney(Math.max(0.0, totalVenta - totalPagado)))
                .totalLiquidPaid(totalLiquidPaid)
                .build();
    }

    private double calculateReceiptTotalPagado(List<PagoVenta> pagos, List<AlertaCheque> cheques) {
        double pagosTotal = (pagos != null) ? pagos.stream().mapToDouble(PagoVenta::getMonto).sum() : 0.0;
        double chequesPendientes = (cheques != null) ? cheques.stream()
                .filter(c -> PENDIENTE.equals(c.getEstado()) && !"DEUDA_FIADO".equals(c.getTipoOrigen()))
                .mapToDouble(AlertaCheque::getMonto)
                .sum() : 0.0;
        return roundMoney(pagosTotal + chequesPendientes);
    }

    private Double computeItemsSubtotal(List<DetalleVenta> items) {
        if (items == null) {
            return 0.0;
        }
        double sum = items.stream()
                .mapToDouble(d -> d.getSubtotal() != null ? d.getSubtotal() : 0.0)
                .sum();
        return roundMoney(sum);
    }

    private double roundMoney(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    @Transactional
    public VentaResponse registrarVenta(VentaRequest request) {
        validateRequest(request);
        resolveClientForSale(request, request.getUsuarioId());
        ProcessedSaleResult processedData = processItems(request.getItems(), request.getTipoVenta());
        Double subtotal = processedData.getTotalVenta();
        Double descuentoGlobal = request.getDescuentoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(descuentoGlobal) || Double.isInfinite(descuentoGlobal)) throw new BusinessRuleException("Valor de descuento inválido.");
        if (descuentoGlobal < 0) throw new BusinessRuleException("El descuento global no puede ser negativo.");
        if (descuentoGlobal > subtotal) throw new BusinessRuleException("El descuento global no puede ser mayor al subtotal.");

        Double recargoGlobal = request.getRecargoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(recargoGlobal) || Double.isInfinite(recargoGlobal)) throw new BusinessRuleException("Valor de recargo inválido.");
        if (recargoGlobal < 0) throw new BusinessRuleException("El recargo global no puede ser negativo.");

        // Formula: Total = Subtotal - Descuento + Recargo
        Double finalTotal = Math.round((subtotal - descuentoGlobal + recargoGlobal) * 100.0) / 100.0;
        processedData.setTotalVenta(finalTotal);
        processedData.setDescuentoGlobal(descuentoGlobal);
        processedData.setRecargoGlobal(recargoGlobal);

        double pagosTotal = request.getPagos() != null ? request.getPagos().stream().mapToDouble(VentaRequest.PagoRequest::getMonto).sum() : 0.0;
        double chequesTotal = request.getCheques() != null ? request.getCheques().stream().mapToDouble(com.centralizesys.model.cheque.AlertaChequeRequest::getMonto).sum() : 0.0;
        double totalAbonadoRounded = Math.round((pagosTotal + chequesTotal) * 100.0) / 100.0;

        Double saldoGenerado = request.getSaldoGenerado();
        if (totalAbonadoRounded > finalTotal + saldoGenerado + PAYMENT_COMPLETE_EPSILON) {
            throw new BusinessRuleException(String.format("La suma de los pagos y cheques ($%.2f) no puede superar el total de la venta más el saldo generado ($%.2f).", totalAbonadoRounded, finalTotal + saldoGenerado));
        }

        PersistedTransactionInfo txInfo = saveTransactionData(request, processedData, saldoGenerado);
        List<String> stockAlerts = updateStockFromDetails(processedData.getDetalles());

        // Atomically inject Saldo a Favor if client intended it
        if (saldoGenerado > 0 && request.getClienteId() != null) {
            clienteRepository.addSaldo(request.getClienteId(), saldoGenerado);
        }

        // Process any cheques submitted with the standard sale so they aren't lost
        processChequesPendientes(txInfo.getVentaId(), request);

        // Pass chequesTotal to handleDebt to prevent the cheque amount from being falsely flagged as FIADO
        handleDebt(txInfo.getVentaId(), request.getClienteNombre(), request.getClienteId(), processedData.getTotalVenta(), txInfo.getPagosPersistidos(), chequesTotal);

        auditoriaService.registrarAccion(request.getUsuarioId(), "VENTA", "Venta ID " + txInfo.getVentaId() + " a " + request.getClienteNombre() + ". Total: $" + processedData.getTotalVenta() + " (Desc: " + descuentoGlobal + ", Rec: " + recargoGlobal + ")");
        String vendedorNombre = ventaRepository.findVendedorNombre(request.getUsuarioId());

        return new VentaResponse(
                txInfo.getVentaId(),
                Constants.nowArt(),
                request.getClienteNombre(),
                request.getClienteId(),
                vendedorNombre,
                processedData.getTotalVenta(),
                descuentoGlobal,
                recargoGlobal,
                request.getTipoVenta() != null ? request.getTipoVenta().name() : MINORISTA,
                processedData.getDetalles(),
                txInfo.getPagosPersistidos(),
                stockAlerts,
                ACTIVA,
                processedData.getDetalles().stream().mapToDouble(d -> d.getCostoSnapshot() * d.getCantidad()).sum(),
                0
        );
    }

    @Transactional
    public void cobrarCheque(Long chequeId, Long metodoPagoId, Long authenticatedUserId) {
        AlertaCheque cheque = alertaChequeRepository.findById(chequeId)
                .orElseThrow(() -> new ResourceNotFoundException(ALERTA_CHEQUE, chequeId));

        if (!PENDIENTE.equals(cheque.getEstado())) {
            throw new BusinessRuleException("El cheque ya fue cobrado o anulado.");
        }

        com.centralizesys.model.sales.MetodoPago metodo = metodoPagoRepository.findById(metodoPagoId)
                .orElseThrow(() -> new ResourceNotFoundException("MetodoPago", metodoPagoId));
        if (!metodo.isActivo()) {
            throw new BusinessRuleException("El método de pago seleccionado no está activo.");
        }

        if (DEUDA_FIADO.equals(cheque.getTipoOrigen())) {
            com.centralizesys.model.debt.DeudaResponse deuda = deudoresRepository.findByVentaId(cheque.getVentaId())
                    .orElseThrow(() -> new BusinessRuleException("No se encontró la deuda asociada al cheque."));

            if (ANULADA.equals(deuda.getEstado())) {
                throw new BusinessRuleException("No se puede cobrar un cheque de una deuda anulada.");
            }

            if (deuda.getMontoOriginal() != null && cheque.getMonto() > deuda.getMontoOriginal()) {
                throw new BusinessRuleException("El monto del cheque supera el monto original de la deuda.");
            }

            Long pagoDeudaId = deudoresRepository.insertarPagoDeudaReturningId(
                    deuda.getId(), metodoPagoId, cheque.getMonto(),
                    "Cobro de cheque ID " + chequeId, authenticatedUserId, Boolean.TRUE);

            int rows = alertaChequeRepository.updateEstadoAndPagoDeudaIdAtomic(chequeId, COBRADO, pagoDeudaId, PENDIENTE);
            if (rows == 0) throw new BusinessRuleException("El cheque ya fue cobrado o anulado concurrentemente.");

            auditoriaService.registrarAccion(authenticatedUserId, "COBRO_CHEQUE_DEUDA",
                    MSG_CHEQUE_ID_PREFIX + chequeId + " cobrado por $" + cheque.getMonto() + " para deuda ID " + deuda.getId());
        } else {
            boolean isLocked = ventaRepository.lockVentaForPaymentProcessing(cheque.getVentaId());
            if (!isLocked) {
                throw new BusinessRuleException(Constants.ERR_VENTA_CONCURRENT_MODIFICATION);
            }

            Boolean isSena = ventaRepository.findById(cheque.getVentaId())
                    .map(v -> PENDIENTE.equals(v.getEstado()))
                    .orElse(Boolean.FALSE);
            Long pagoVentaId = ventaRepository.savePagoUnicoReturningId(cheque.getVentaId(), metodoPagoId, cheque.getMonto(), authenticatedUserId, isSena, Boolean.TRUE);
            int rows = alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, COBRADO, pagoVentaId, PENDIENTE);
            if (rows == 0) throw new BusinessRuleException("El cheque ya fue cobrado o anulado concurrentemente.");

            auditoriaService.registrarAccion(authenticatedUserId, "COBRO_CHEQUE",
                    MSG_CHEQUE_ID_PREFIX + chequeId + " cobrado por $" + cheque.getMonto() + " (Pago ID: " + pagoVentaId + ")");
        }
    }

    @Transactional
    public void cancelarCobroCheque(Long chequeId, Long authenticatedUserId) {
        internalCancelarCobroCheque(chequeId, authenticatedUserId);
    }

    private void internalCancelarCobroCheque(Long chequeId, Long authenticatedUserId) {
        AlertaCheque cheque = alertaChequeRepository.findById(chequeId)
                .orElseThrow(() -> new ResourceNotFoundException(ALERTA_CHEQUE, chequeId));

        if (!COBRADO.equals(cheque.getEstado())) {
            throw new BusinessRuleException("El cheque no está cobrado.");
        }

        assertParentVentaAndDebtActiveForCheque(cheque);

        if (DEUDA_FIADO.equals(cheque.getTipoOrigen())) {
            if (cheque.getPagoDeudaId() == null) {
                throw new BusinessRuleException("El cheque de deuda no tiene un pago asociado.");
            }

            LocalDateTime cobroFecha = deudoresRepository.findPagoById(cheque.getPagoDeudaId())
                    .map(com.centralizesys.model.debt.PagoDeuda::getFechaPago)
                    .orElse(null);
            assertPatternASameDayForEmpleado(cobroFecha);

            deudoresRepository.updatePagoAnulado(cheque.getPagoDeudaId());

            int rows = alertaChequeRepository.updateEstadoAndPagoDeudaIdAtomic(chequeId, PENDIENTE, null, COBRADO);
            if (rows == 0) throw new BusinessRuleException("El cheque fue modificado concurrentemente.");

            auditoriaService.registrarAccion(authenticatedUserId, "CANCELACION_COBRO_CHEQUE_DEUDA", "Cheque ID: " + chequeId);
        } else {
            if (cheque.getPagoVentaId() == null) {
                throw new BusinessRuleException("El cheque no tiene un pago asociado.");
            }

            LocalDateTime cobroFecha = ventaRepository.findPagosActivosByVentaId(cheque.getVentaId()).stream()
                    .filter(p -> cheque.getPagoVentaId().equals(p.getId()))
                    .map(PagoVenta::getFechaPago)
                    .findFirst()
                    .orElse(null);
            assertPatternASameDayForEmpleado(cobroFecha);

            ventaRepository.anularPagoVentaById(cheque.getPagoVentaId());

            int rows = alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, PENDIENTE, null, COBRADO);
            if (rows == 0) throw new BusinessRuleException("El cheque fue modificado concurrentemente.");

            auditoriaService.registrarAccion(authenticatedUserId, "CANCELACION_COBRO_CHEQUE", "Cheque ID: " + chequeId);
        }
    }

    private void assertParentVentaAndDebtActiveForCheque(AlertaCheque cheque) {
        // TODO(EPIC): replace with EPIC lockAndReloadCheque + deudaId locking — preserve ANULADA standalone-debt & DEVUELTA_TOTAL guards so addDeudaAtomic/updatePagoAnulado cannot fire on voided debts
        if (cheque.getVentaId() != null && !ventaRepository.lockVentaForPaymentProcessing(cheque.getVentaId())) {
            Venta parent = ventaRepository.findById(cheque.getVentaId()).orElse(null);
            if (parent != null && (ANULADA.equals(parent.getEstado())
                    || CANCELADA_PENDIENTE.equals(parent.getEstado())
                    || DEVUELTA_TOTAL.equals(parent.getEstado()))) {
                throw new BusinessRuleException("No se puede revertir ni anular un cheque de una venta anulada o devuelta totalmente.");
            }
            throw new BusinessRuleException(Constants.ERR_VENTA_CONCURRENT_MODIFICATION);
        }
        if (DEUDA_FIADO.equals(cheque.getTipoOrigen()) && cheque.getVentaId() != null) {
            deudoresRepository.findByVentaId(cheque.getVentaId()).ifPresent(deuda -> {
                if (ANULADA.equals(deuda.getEstado())) {
                    throw new BusinessRuleException("No se puede revertir ni anular un cheque de una deuda ya anulada.");
                }
            });
        }
    }

    private void assertPatternASameDayForEmpleado(LocalDateTime recordDateTime) {
        if (SecurityUtils.isCurrentUserEmpleado()
                && (recordDateTime == null || recordDateTime.toLocalDate().isBefore(Constants.todayArt()))) {
            throw new BusinessRuleException(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_DAY);
        }
    }

    // TODO: Add backend tests for this logical deletion logic (anularCheque)
    @Transactional
    public void anularCheque(Long chequeId, Long authenticatedUserId) {
        AlertaCheque cheque = alertaChequeRepository.findById(chequeId)
                .orElseThrow(() -> new ResourceNotFoundException(ALERTA_CHEQUE, chequeId));

        if (ANULADA.equals(cheque.getEstado())) {
            throw new BusinessRuleException("El cheque ya se encuentra anulado.");
        }

        assertParentVentaAndDebtActiveForCheque(cheque);

        // Si el cheque ya fue cobrado, deshacemos el pago antes de anularlo completamente
        if (COBRADO.equals(cheque.getEstado())) {
            internalCancelarCobroCheque(chequeId, authenticatedUserId);
        }

        // Si el cheque fue anulado/rebotado, se restaura la deuda en cuenta corriente (salvo buen cobro)
        deudoresRepository.findByVentaId(cheque.getVentaId()).ifPresentOrElse(
                deuda -> deudoresRepository.addDeudaAtomic(deuda.getId(), cheque.getMonto(), deuda.getMontoOriginal()),
                () -> {
                    Venta venta = ventaRepository.findById(cheque.getVentaId()).orElse(null);
                    if (venta != null && ACTIVA.equals(venta.getEstado()) && venta.getClienteId() != null) {
                        deudoresRepository.save(venta.getId(), venta.getClienteNombre(), venta.getClienteId(), cheque.getMonto());
                    }
                }
        );

        // Logical deletion: marcar como ANULADA
        int rows = alertaChequeRepository.updateEstadoAndPagoVentaIdAtomic(chequeId, ANULADA, null, PENDIENTE);
        if (rows == 0) throw new BusinessRuleException("El cheque fue modificado concurrentemente o no estaba pendiente.");

        auditoriaService.registrarAccion(authenticatedUserId, "ANULAR_CHEQUE",
                MSG_CHEQUE_ID_PREFIX + chequeId + " anulado de la venta (eliminación lógica).");
    }

    @Transactional
    public Long crearPendiente(VentaRequest request, Long authenticatedUserId) {
        validateRequest(request);
        resolveClientForSale(request, authenticatedUserId);

        if ((request.getClienteId() == null || request.getClienteId().equals(Constants.CONSUMIDOR_FINAL_ID)) &&
                (request.getClienteNombre() == null || request.getClienteNombre().trim().isEmpty() || request.getClienteNombre().trim().equalsIgnoreCase(DEFAULT_CLIENT_NAME))) {
            throw new BusinessRuleException("Regla de Negocio: Un pedido pendiente no puede ser anónimo. Debe asignarse a un cliente registrado.");
        }
        ProcessedSaleResult processedData = processItems(request.getItems(), request.getTipoVenta());

        Double subtotal = processedData.getTotalVenta();
        Double descuentoGlobal = request.getDescuentoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(descuentoGlobal) || Double.isInfinite(descuentoGlobal)) throw new BusinessRuleException("Valor de descuento inválido.");
        if (descuentoGlobal < 0 || descuentoGlobal > subtotal) throw new BusinessRuleException("Descuento global inválido.");

        Double recargoGlobal = request.getRecargoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(recargoGlobal) || Double.isInfinite(recargoGlobal)) throw new BusinessRuleException("Valor de recargo inválido.");
        if (recargoGlobal < 0) throw new BusinessRuleException("El recargo global no puede ser negativo.");

        // Formula: Total = Subtotal - Descuento + Recargo
        Double finalTotal = Math.round((subtotal - descuentoGlobal + recargoGlobal) * 100.0) / 100.0;

        Long pendingId = persistVentaPendienteBase(request, finalTotal, descuentoGlobal, recargoGlobal, authenticatedUserId);

        List<DetalleVenta> detalles = processedData.getDetalles();
        persistDetalles(pendingId, detalles);
        updateStockFromDetails(detalles);

        processPagosPendientes(pendingId, request, authenticatedUserId);
        processChequesPendientes(pendingId, request);

        auditoriaService.registrarAccion(authenticatedUserId, "CREAR_PENDIENTE", "Pedido creado con ID: " + pendingId);
        return pendingId;
    }

    private Long persistVentaPendienteBase(VentaRequest request, Double finalTotal, Double descuentoGlobal, Double recargoGlobal, Long authenticatedUserId) {
        Venta pendingSale = new Venta();
        LocalDateTime now = Constants.nowArt();
        pendingSale.setFecha(now);
        pendingSale.setFechaCreacion(now);
        pendingSale.setClienteNombre(request.getClienteNombre());
        pendingSale.setClienteId(request.getClienteId());
        pendingSale.setTotalVenta(finalTotal);
        pendingSale.setDescuentoGlobal(descuentoGlobal);
        pendingSale.setRecargoGlobal(recargoGlobal);
        pendingSale.setTipoVenta(request.getTipoVenta() != null ? request.getTipoVenta().name() : MINORISTA);
        pendingSale.setUsuarioId(authenticatedUserId);
        pendingSale.setEstado(PENDIENTE);
        return ventaRepository.saveVenta(pendingSale);
    }

    private void processPagosPendientes(Long pendingId, VentaRequest request, Long authenticatedUserId) {
        if (request.getPagos() == null || request.getPagos().isEmpty()) return;
        MetodoPago saldoMethod = metodoPagoRepository.findByAcronimo(SALDO_ACRONIMO)
                .orElseThrow(() -> new BusinessRuleException(MSG_SALDO_NOT_CONFIGURED));
        Long saldoId = saldoMethod.getId();
        for (VentaRequest.PagoRequest pvr : request.getPagos()) {
            MetodoPago metodo = metodoPagoRepository.findById(pvr.getMetodoPagoId())
                    .orElseThrow(() -> new BusinessRuleException(MSG_METODO_PAGO_NOT_FOUND));
            if (!metodo.isActivo()) throw new BusinessRuleException("El método de pago seleccionado se encuentra inactivo.");

            if (saldoId != null && saldoId.equals(pvr.getMetodoPagoId())) {
                if (request.getClienteId() == null) throw new BusinessRuleException("El pago con Saldo a Favor requiere un cliente seleccionado.");
                int rows = clienteRepository.deductSaldo(request.getClienteId(), pvr.getMonto());
                if (rows == 0) throw new BusinessRuleException("Saldo a favor insuficiente para el cliente.");
            }
            ventaRepository.savePagoUnico(pendingId, pvr.getMetodoPagoId(), pvr.getMonto(), authenticatedUserId, Boolean.TRUE);
        }
    }

    private void processChequesPendientes(Long pendingId, VentaRequest request) {
        if (request.getCheques() == null || request.getCheques().isEmpty()) return;
        for (AlertaChequeRequest chequeReq : request.getCheques()) {
            AlertaCheque cheque = new AlertaCheque(null, pendingId, chequeReq.getMonto(), chequeReq.getFechaCobro(), PENDIENTE, null, null);
            alertaChequeRepository.save(cheque);
        }
    }

    @Transactional
    public void registrarPago(Long id, List<PagoDeudaRequest> pagos, Long usuarioId) {
        double totalNuevoPago = validatePagosPendientes(pagos);
        Venta pendingSale = validateEstadoPendiente(id);

        // PESSIMISTIC LOCK: Lock the sale row to serialize concurrent payment registrations.
        // This forces other threads to wait until this transaction commits,
        // ensuring they read the newly inserted payments in READ COMMITTED isolation.
        // Replaced MVCC bloat Dummy Update with explicit SELECT FOR UPDATE.
        boolean isLocked = ventaRepository.lockVentaForUpdate(id, PENDIENTE);
        if (!isLocked) throw new BusinessRuleException("El pedido no se encuentra pendiente o fue modificado concurrentemente.");

        processPagoPendienteRecords(id, pagos, pendingSale, usuarioId);

        auditoriaService.registrarAccion(usuarioId, "PAGO_PENDIENTE", String.format("Registrado pago/cheque de $%.2f en Pedido ID %d.", totalNuevoPago, id));
    }

    private double validatePagosPendientes(List<PagoDeudaRequest> pagos) {
        if (pagos == null || pagos.isEmpty()) throw new BusinessRuleException(Constants.ERR_PAYMENT_NEGATIVE);
        double totalNuevoPago = pagos.stream().mapToDouble(PagoDeudaRequest::getMontoPago).sum();
        if (totalNuevoPago <= 0) throw new BusinessRuleException(Constants.ERR_PAYMENT_NEGATIVE);
        return totalNuevoPago;
    }

    private Venta validateEstadoPendiente(Long id) {
        Venta pendingSale = ventaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException(VENTA_PENDIENTE, id));
        if (!PENDIENTE.equals(pendingSale.getEstado())) throw new BusinessRuleException("Solo se pueden registrar pagos en pedidos con estado PENDIENTE.");
        return pendingSale;
    }

    private void processPagoPendienteRecords(Long id, List<PagoDeudaRequest> pagos, Venta pendingSale, Long usuarioId) {
        MetodoPago saldoMethod = metodoPagoRepository.findByAcronimo(SALDO_ACRONIMO)
                .orElseThrow(() -> new BusinessRuleException(MSG_SALDO_NOT_CONFIGURED));
        Long saldoId = saldoMethod.getId();
        for (PagoDeudaRequest pago : pagos) {
            if (pago.getMontoPago() != null && pago.getMontoPago() > 0) {
                processSinglePagoPendienteRecord(id, pago, pendingSale, saldoId, usuarioId);
            }
        }
    }

    private void processSinglePagoPendienteRecord(Long id, PagoDeudaRequest pago, Venta pendingSale, Long saldoId, Long usuarioId) {
        MetodoPago metodo = metodoPagoRepository.findById(pago.getMetodoPagoId())
                .orElseThrow(() -> new BusinessRuleException(MSG_METODO_PAGO_NOT_FOUND));
        if (!metodo.isActivo()) {
            throw new BusinessRuleException("El método de pago '" + metodo.getDescripcion() + "' se encuentra desactivado.");
        }

        if (pago.getFechaCobro() != null) {
            AlertaCheque cheque = new AlertaCheque(null, id, pago.getMontoPago(), pago.getFechaCobro(), PENDIENTE, null, null);
            alertaChequeRepository.save(cheque);
        } else {
            if (saldoId != null && saldoId.equals(pago.getMetodoPagoId())) {
                if (pendingSale.getClienteId() == null) throw new BusinessRuleException("El pago con Saldo a Favor requiere un cliente seleccionado.");
                int rows = clienteRepository.deductSaldo(pendingSale.getClienteId(), pago.getMontoPago());
                if (rows == 0) throw new BusinessRuleException("Saldo a favor insuficiente para el cliente.");
            }
            ventaRepository.savePagoUnico(id, pago.getMetodoPagoId(), pago.getMontoPago(), usuarioId, Boolean.TRUE);
        }
    }

    @Transactional
    public VentaResponse modificarCarrito(Long id, VentaRequest request, Long usuarioId) {
        validateRequest(request);
        // PESSIMISTIC LOCK (first, before any read-for-write or mutation, incl. client creation):
        // serializes modifications cleanly without MVCC bloat.
        Boolean isLocked = Boolean.valueOf(ventaRepository.lockVentaForUpdate(id, PENDIENTE));
        if (!Boolean.TRUE.equals(isLocked)) {
            throw new BusinessRuleException("El pedido está siendo modificado o ya no está pendiente.");
        }

        // READ LATEST COMMITTED STATE (after acquiring the lock)
        Venta pendingSale = ventaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException(VENTA_PENDIENTE, id));
        if (!PENDIENTE.equals(pendingSale.getEstado())) throw new BusinessRuleException("Solo se puede modificar un pedido en estado PENDIENTE.");

        assertPendingVersionMatches(pendingSale, request);
        resolvePendingSaleClient(request, pendingSale, usuarioId);

        Long resolvedClienteId = request.getClienteId();
        String resolvedClienteNombre = request.getClienteNombre();

        assertNoSaldoPaymentsOnClientSwap(id, pendingSale, resolvedClienteId);

        TipoVenta tipoVenta = request.getTipoVenta() != null ? request.getTipoVenta() : TipoVenta.valueOf(pendingSale.getTipoVenta());

        // Return old stock (and determine previously included products to bypass inactive check)
        List<DetalleVenta> oldDetails = ventaRepository.findDetallesByVentaId(id);
        java.util.Map<Long, Long> oldProductQuantities = oldDetails.stream()
                .collect(java.util.stream.Collectors.toMap(DetalleVenta::getProductoId, DetalleVenta::getCantidad, Long::sum));

        ProcessedSaleResult processedData = processItems(request.getItems(), tipoVenta, oldProductQuantities);

        Double subtotal = processedData.getTotalVenta();
        Double descuentoGlobal = request.getDescuentoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(descuentoGlobal) || Double.isInfinite(descuentoGlobal)) throw new BusinessRuleException("Valor de descuento inválido.");
        if (descuentoGlobal < 0 || descuentoGlobal > subtotal) throw new BusinessRuleException("Descuento global inválido.");

        Double recargoGlobal = request.getRecargoGlobal();
        // Defense-in-Depth: guard against NaN/Infinity injected via raw HTTP payloads
        if (Double.isNaN(recargoGlobal) || Double.isInfinite(recargoGlobal)) throw new BusinessRuleException("Valor de recargo inválido.");
        if (recargoGlobal < 0) throw new BusinessRuleException("El recargo global no puede ser negativo.");

        // Pre-resolve active payments/cheques & removals strictly BEFORE mutating detalles or stock
        List<PagoVenta> activePagos = ventaRepository.findPagosActivosByVentaId(id);
        List<AlertaCheque> activeCheques = alertaChequeRepository.findByVentaId(id).stream()
                .filter(c -> PENDIENTE.equals(c.getEstado())).toList();

        boolean useExplicitRemovals = request.getRemovedPagoIds() != null || request.getRemovedChequeIds() != null;
        java.util.Set<Long> pagoIdsToRemove = resolvePaymentIdsToRemove(activePagos, request, useExplicitRemovals);
        java.util.Set<Long> chequeIdsToRemove = resolveChequeIdsToRemove(activeCheques, request, useExplicitRemovals);

        assertNoRemovedCashedCheques(activePagos, pagoIdsToRemove);

        // Formula: Total = Subtotal - Descuento + Recargo
        Double finalTotal = Math.round((subtotal - descuentoGlobal + recargoGlobal) * 100.0) / 100.0;
        Double totalAbonado = computeResultingTotalAbonado(activePagos, pagoIdsToRemove, activeCheques, chequeIdsToRemove, request);
        Double saldoGenerado = Double.valueOf(toSafeAmount(request.getSaldoGenerado()));
        if (finalTotal + saldoGenerado < totalAbonado) {
            String errorMsg = saldoGenerado > 0
                    ? String.format("El nuevo total ($%.2f) más el saldo generado ($%.2f) no puede ser menor al monto abonado ($%.2f).", finalTotal, saldoGenerado, totalAbonado)
                    : String.format("El nuevo total ($%.2f) no puede ser menor al monto abonado ($%.2f). Ajuste el carrito o los métodos de pago.", finalTotal, totalAbonado);
            throw new BusinessRuleException(errorMsg);
        }

        ventaRepository.marcarDetallesComoAnulados(id);

        List<DetalleVenta> detalles = processedData.getDetalles();
        detalles.forEach(d -> { d.setVentaId(id); d.setAnulado(false); });
        ventaRepository.saveDetalles(detalles);

        List<String> stockAlerts = reconcilePendingStockDelta(oldProductQuantities, detalles);

        PendingPaymentDiff paymentDiff = new PendingPaymentDiff(activePagos, pagoIdsToRemove, activeCheques, chequeIdsToRemove);
        applyPendingPaymentAndChequeChanges(new PendingPaymentUpdate(id, pendingSale, resolvedClienteId, usuarioId, paymentDiff, request));

        ventaRepository.updatePendingSaleHeader(
                id,
                new VentaRepository.PendingSaleTotals(finalTotal, descuentoGlobal, recargoGlobal, saldoGenerado),
                resolvedClienteId,
                resolvedClienteNombre,
                tipoVenta.name());

        auditoriaService.registrarAccion(usuarioId, "MODIFICAR_CARRITO_PENDIENTE", "Pedido ID: " + id + ". Nuevo Total: $" + finalTotal);
        List<PagoVenta> pagosActivos = ventaRepository.findPagosActivosByVentaId(id);

        return new VentaResponse(
                id,
                pendingSale.getFecha(),
                resolvedClienteNombre,
                resolvedClienteId,
                ventaRepository.findVendedorNombre(pendingSale.getUsuarioId()),
                finalTotal,
                descuentoGlobal,
                recargoGlobal,
                tipoVenta.name(),
                detalles,
                pagosActivos,
                stockAlerts,
                PENDIENTE,
                pendingSale.getCostoTotal(),
                (pendingSale.getVersion() != null ? pendingSale.getVersion() + 1 : 1)
        );
    }

    private void assertPendingVersionMatches(Venta pendingSale, VentaRequest request) {
        // OPTIMISTIC LOCK: Prevent Last-Writer-Wins data loss and block explicit "version": null bypasses
        Integer currentVersion = pendingSale.getVersion() != null ? pendingSale.getVersion() : Integer.valueOf(0);
        if (!currentVersion.equals(request.getVersion())) {
            throw new BusinessRuleException(Constants.ERR_CARRITO_MODIFICADO);
        }
    }

    private void resolvePendingSaleClient(VentaRequest request, Venta pendingSale, Long usuarioId) {
        // Resolve Client Identity properly for partial updates vs explicit clearing
        if (request.getClienteId() == null && request.getClienteNombre() == null) {
            // Partial update: preserve existing client
            request.setClienteId(pendingSale.getClienteId());
            request.setClienteNombre(pendingSale.getClienteNombre());
            return;
        }
        // Explicit client change (runs strictly after the row lock + version guard)
        resolveClientForSale(request, usuarioId);

        boolean anonymousId = request.getClienteId() == null || request.getClienteId().equals(Constants.CONSUMIDOR_FINAL_ID);
        boolean anonymousName = request.getClienteNombre() == null || request.getClienteNombre().trim().isEmpty()
                || request.getClienteNombre().trim().equalsIgnoreCase(DEFAULT_CLIENT_NAME);
        if (anonymousId && anonymousName) {
            throw new BusinessRuleException("Regla de Negocio: Un pedido pendiente no puede ser anónimo. Debe asignarse a un cliente registrado.");
        }
    }

    private void assertNoSaldoPaymentsOnClientSwap(Long id, Venta pendingSale, Long resolvedClienteId) {
        // ANTI-THEFT LEDGER GUARD: Prevent stealing Saldo a Favor via identity swap
        if (java.util.Objects.equals(pendingSale.getClienteId(), resolvedClienteId)) return;
        MetodoPago saldoMethod = metodoPagoRepository.findByAcronimo(SALDO_ACRONIMO).orElse(null);
        if (saldoMethod == null) return;
        boolean hasSaldoPayments = ventaRepository.findPagosActivosByVentaId(id).stream()
                .anyMatch(p -> p.getMetodoPagoId().equals(saldoMethod.getId()));
        if (hasSaldoPayments) {
            throw new BusinessRuleException("Integridad de Datos: No se puede cambiar el cliente de un pedido pendiente que tiene señas abonadas con 'Saldo a Favor'. Anule el pago primero para reintegrar los fondos al cliente original.");
        }
    }

    /**
     * Applies net per-product stock deltas (newQty - oldQty) in deterministic ascending
     * productoId order so unchanged cart items execute zero stock queries/triggers and
     * concurrent edits cannot deadlock on stock_por_ubicacion rows.
     */
    private List<String> reconcilePendingStockDelta(
            java.util.Map<Long, Long> oldProductQuantities,
            List<DetalleVenta> newDetails) {
        java.util.Map<Long, Long> newProductQuantities = newDetails.stream()
                .collect(java.util.stream.Collectors.toMap(
                        DetalleVenta::getProductoId,
                        DetalleVenta::getCantidad,
                        Long::sum));

        java.util.Map<Long, String> productDescriptions = new java.util.HashMap<>();
        newDetails.forEach(d -> productDescriptions.putIfAbsent(d.getProductoId(), d.getDescripcionSnapshot()));

        java.util.Set<Long> allProductIds = new java.util.TreeSet<>(newProductQuantities.keySet());
        if (oldProductQuantities != null) {
            allProductIds.addAll(oldProductQuantities.keySet());
        }

        List<String> stockAlerts = new ArrayList<>();
        Long cachedSystemFallbackLocationId = null;

        for (Long productoId : allProductIds) {
            Long oldQty = getQuantityOrDefault(oldProductQuantities, productoId);
            Long newQty = newProductQuantities.getOrDefault(productoId, 0L);
            Long delta = Long.valueOf(newQty - oldQty);

            if (delta > 0L) {
                addPositiveStockDeltaAlert(productoId, productDescriptions, delta, stockAlerts);
            } else if (delta < 0L) {
                cachedSystemFallbackLocationId = restoreNegativeStockDelta(productoId, delta, cachedSystemFallbackLocationId);
            }
        }
        return stockAlerts;
    }

    private Long getQuantityOrDefault(java.util.Map<Long, Long> quantities, Long productoId) {
        return quantities != null ? quantities.getOrDefault(productoId, 0L) : 0L;
    }

    private void addPositiveStockDeltaAlert(
            Long productoId,
            java.util.Map<Long, String> productDescriptions,
            Long delta,
            List<String> stockAlerts) {
        String alerta = deductStockFromInventory(
                productoId,
                productDescriptions.getOrDefault(productoId, "Producto " + productoId),
                delta);
        if (alerta != null) {
            stockAlerts.add(alerta);
        }
    }

    private Long restoreNegativeStockDelta(Long productoId, Long delta, Long cachedSystemFallbackLocationId) {
        List<StockLocation> locations = stockRepository.findByProductId(productoId);
        Long targetLocId;
        if (!locations.isEmpty()) {
            targetLocId = locations.getFirst().getUbicacionId();
        } else {
            if (cachedSystemFallbackLocationId == null) {
                cachedSystemFallbackLocationId = fetchFirstSystemLocationId();
            }
            targetLocId = cachedSystemFallbackLocationId;
        }
        stockRepository.addStock(productoId, targetLocId, Long.valueOf(Math.abs(delta)));
        return cachedSystemFallbackLocationId;
    }

    private Long fetchFirstSystemLocationId() {
        List<com.centralizesys.model.product.Location> allLocations = stockRepository.findAllLocations();
        if (allLocations.isEmpty()) {
            throw new BusinessRuleException(Constants.ERR_NO_STOCK_LOCATIONS);
        }
        return allLocations.getFirst().getId();
    }

    private java.util.Set<Long> resolvePaymentIdsToRemove(
            List<PagoVenta> activePagos, VentaRequest request, boolean useExplicitRemovals) {
        if (useExplicitRemovals) {
            java.util.Set<Long> requested = request.getRemovedPagoIds() != null
                    ? new java.util.HashSet<>(request.getRemovedPagoIds())
                    : java.util.Collections.emptySet();
            return activePagos.stream().map(PagoVenta::getId).filter(requested::contains).collect(java.util.stream.Collectors.toSet());
        }
        java.util.Set<Long> keepIds = request.getPagos() != null
                ? request.getPagos().stream().map(VentaRequest.PagoRequest::getId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet())
                : java.util.Collections.emptySet();
        return activePagos.stream().map(PagoVenta::getId).filter(pid -> !keepIds.contains(pid)).collect(java.util.stream.Collectors.toSet());
    }

    private java.util.Set<Long> resolveChequeIdsToRemove(
            List<AlertaCheque> activeCheques, VentaRequest request, boolean useExplicitRemovals) {
        if (useExplicitRemovals) {
            java.util.Set<Long> requested = request.getRemovedChequeIds() != null
                    ? new java.util.HashSet<>(request.getRemovedChequeIds())
                    : java.util.Collections.emptySet();
            return activeCheques.stream().map(AlertaCheque::getId).filter(requested::contains).collect(java.util.stream.Collectors.toSet());
        }
        java.util.Set<Long> keepIds = request.getCheques() != null
                ? request.getCheques().stream().map(AlertaChequeRequest::getId).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.toSet())
                : java.util.Collections.emptySet();
        return activeCheques.stream().map(AlertaCheque::getId).filter(cid -> !keepIds.contains(cid)).collect(java.util.stream.Collectors.toSet());
    }

    private void assertNoRemovedCashedCheques(List<PagoVenta> activePagos, java.util.Set<Long> pagoIdsToRemove) {
        for (PagoVenta p : activePagos) {
            if (pagoIdsToRemove.contains(p.getId())) {
                alertaChequeRepository.findByPagoVentaId(p.getId()).ifPresent(cheque -> {
                    throw new BusinessRuleException(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT);
                });
            }
        }
    }

    private double toSafeAmount(Double amount) {
        return amount != null ? amount : 0.0;
    }

    private Double computeResultingTotalAbonado(
            List<PagoVenta> activePagos,
            java.util.Set<Long> pagoIdsToRemove,
            List<AlertaCheque> activeCheques,
            java.util.Set<Long> chequeIdsToRemove,
            VentaRequest request) {
        double keptPagos = activePagos.stream()
                .filter(p -> !pagoIdsToRemove.contains(p.getId()))
                .mapToDouble(p -> toSafeAmount(p.getMonto())).sum();
        double newPagos = request.getPagos() != null
                ? request.getPagos().stream().filter(p -> p.getId() == null)
                        .mapToDouble(p -> toSafeAmount(p.getMonto())).sum()
                : 0.0;
        double keptCheques = activeCheques.stream()
                .filter(c -> !chequeIdsToRemove.contains(c.getId()))
                .mapToDouble(c -> toSafeAmount(c.getMonto())).sum();
        double newCheques = request.getCheques() != null
                ? request.getCheques().stream().filter(c -> c.getId() == null)
                        .mapToDouble(c -> toSafeAmount(c.getMonto())).sum()
                : 0.0;
        return Double.valueOf(Math.round((keptPagos + newPagos + keptCheques + newCheques) * 100.0) / 100.0);
    }

    private void applyPendingPaymentAndChequeChanges(PendingPaymentUpdate update) {
        annulRemovedPendingPayments(update.pendingSale(), update.diff().activePagos(), update.diff().pagoIdsToRemove());
        annulRemovedPendingCheques(update.diff().activeCheques(), update.diff().chequeIdsToRemove());
        persistNewPendingPagos(update);
        persistNewPendingCheques(update.pendingId(), update.request().getCheques());
    }

    private void annulRemovedPendingPayments(Venta pendingSale, List<PagoVenta> activePagos, java.util.Set<Long> pagoIdsToRemove) {
        for (PagoVenta p : activePagos) {
            if (!pagoIdsToRemove.contains(p.getId())) {
                continue;
            }
            assertPatternASameDayForEmpleado(p.getFechaPago());
            metodoPagoRepository.findById(p.getMetodoPagoId())
                    .filter(mp -> SALDO_ACRONIMO.equals(mp.getAcronimo()))
                    .ifPresent(mp -> refundSaldoIfRegisteredClient(pendingSale.getClienteId(), Math.abs(toSafeAmount(p.getMonto()))));
            ventaRepository.updatePagoAnulado(p.getId());
        }
    }

    private void annulRemovedPendingCheques(List<AlertaCheque> activeCheques, java.util.Set<Long> chequeIdsToRemove) {
        for (AlertaCheque c : activeCheques) {
            if (chequeIdsToRemove.contains(c.getId())) {
                alertaChequeRepository.updateEstadoAtomic(c.getId(), ANULADA, PENDIENTE);
            }
        }
    }

    private void persistNewPendingPagos(PendingPaymentUpdate update) {
        if (update.request().getPagos() == null) {
            return;
        }
        List<VentaRequest.PagoRequest> newPagos = update.request().getPagos().stream()
                .filter(p -> p.getId() == null)
                .toList();
        if (!newPagos.isEmpty()) {
            VentaRequest dummyReq = new VentaRequest();
            dummyReq.setClienteId(update.resolvedClienteId());
            dummyReq.setPagos(newPagos);
            processPagosPendientes(update.pendingId(), dummyReq, update.usuarioId());
        }
    }

    private void persistNewPendingCheques(Long pendingId, List<AlertaChequeRequest> cheques) {
        if (cheques == null) {
            return;
        }
        List<AlertaChequeRequest> newCheques = cheques.stream()
                .filter(c -> c.getId() == null)
                .toList();
        if (!newCheques.isEmpty()) {
            VentaRequest dummyReq = new VentaRequest();
            dummyReq.setCheques(newCheques);
            processChequesPendientes(pendingId, dummyReq);
        }
    }

    @Transactional
    public void anularPago(Long pendingId, Long pagoId, Long usuarioId) {
        boolean isLocked = ventaRepository.lockVentaForUpdate(pendingId, PENDIENTE);
        if (!isLocked) throw new BusinessRuleException("El pedido no se encuentra pendiente o fue modificado concurrentemente.");

        Venta pendingSale = ventaRepository.findById(pendingId).orElseThrow(() -> new ResourceNotFoundException(VENTA_PENDIENTE, pendingId));
        if (!PENDIENTE.equals(pendingSale.getEstado())) throw new BusinessRuleException("Solo se pueden anular pagos de pedidos en estado PENDIENTE.");

        Double monto = ventaRepository.getMontoPagoActivo(pagoId, pendingId);
        PagoVenta pago = ventaRepository.findPagosByVentaId(pendingId).stream()
                .filter(p -> p.getId().equals(pagoId) && !Boolean.TRUE.equals(p.getAnulado()))
                .findFirst()
                .orElseThrow(() -> new BusinessRuleException("El pago no existe, no pertenece a este pedido o ya está anulado."));

        alertaChequeRepository.findByPagoVentaId(pagoId).ifPresent(c -> {
            throw new BusinessRuleException(Constants.ERR_CANNOT_DELETE_CASHED_CHEQUE_PAYMENT);
        });

        assertPatternASameDayForEmpleado(pago.getFechaPago());

        // SALDO annulment safety: restore the client's credit balance if the payment
        // was made using the 'Saldo a Favor' method, to prevent permanent fund loss.
        metodoPagoRepository.findById(pago.getMetodoPagoId())
                .filter(mp -> SALDO_ACRONIMO.equals(mp.getAcronimo()))
                .ifPresent(mp -> {
                    // The venta must have a linked client to restore the saldo.
                    // If clienteId is null (legacy sale), we log and skip rather than crash.
                    if (pendingSale.getClienteId() != null) {
                        clienteRepository.addSaldo(pendingSale.getClienteId(), Math.abs(monto));
                    }
                });

        ventaRepository.updatePagoAnulado(pagoId);
        auditoriaService.registrarAccion(usuarioId, "ANULAR_PAGO_PENDIENTE", "Pago ID: " + pagoId + " del Pedido ID: " + pendingId + " por $" + monto + " anulado.");
    }

    @Transactional
    public void cancelarPendiente(Long id, Long authenticatedUserId) {
        // Preserves 2-arg caller signature (e.g., PendingCartCleanupTask:49 — currently short-circuited; TODO(EPIC): decide automated refund/credit policy before re-enabling)
        executeCancelarPendiente(id, null, authenticatedUserId);
    }

    @Transactional
    public void cancelarPendiente(Long id, String tipoReembolso, Long authenticatedUserId) {
        executeCancelarPendiente(id, tipoReembolso, authenticatedUserId);
    }

    private void executeCancelarPendiente(Long id, String tipoReembolso, Long authenticatedUserId) {
        boolean isLocked = ventaRepository.lockVentaForUpdate(id, PENDIENTE);
        if (!isLocked) throw new BusinessRuleException("El pedido no se encuentra pendiente o fue modificado concurrentemente.");

        Venta pendingSale = ventaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException(VENTA_PENDIENTE, id));
        if (!PENDIENTE.equals(pendingSale.getEstado())) throw new BusinessRuleException("Solo se pueden cancelar pedidos en estado PENDIENTE.");

        List<PagoVenta> pagosActivos = ventaRepository.findPagosActivosByVentaId(id);
        List<AlertaCheque> activeCheques = alertaChequeRepository.findByVentaId(id).stream()
                .filter(c -> !ANULADA.equals(c.getEstado())).toList();

        if ((!pagosActivos.isEmpty() || !activeCheques.isEmpty())
                && SecurityUtils.isCurrentUserEmpleado()) {
            throw new BusinessRuleException(Constants.ERR_SUPERVISOR_REQUIRED_PAID_CANCEL);
        }

        CancellationReversalRequest reversalReq = new CancellationReversalRequest(
                new CancellationTarget(id, pendingSale.getClienteId(), 0.0, Boolean.TRUE),
                new CancellationPayments(pagosActivos, Collections.emptyList()),
                tipoReembolso,
                authenticatedUserId);
        String resolvedTipo = resolveAndApplyCancellationReversal(reversalReq);

        alertaChequeRepository.cancelarChequesPendientesByVentaId(id);

        int rowsAffected = ventaRepository.updateEstadoWithAnulacionAtomic(
                id, CANCELADA_PENDIENTE, PENDIENTE, Constants.nowArt(), resolvedTipo);
        if (rowsAffected == 0) throw new BusinessRuleException("El pedido fue modificado concurrentemente.");

        restoreReservedStockForSale(id);
        // TODO(EPIC): Merge Defect 2.3 COBRADO cheque cleanup / REEMBOLSO_PEDIDO & migrate audit to recordAuditInCurrentTransaction
        auditoriaService.registrarAccion(authenticatedUserId, "CANCELAR_PENDIENTE",
                "Pedido ID " + id + " cancelado (" + resolvedTipo + ").");
    }

    @Transactional
    public VentaResponse finalizarVenta(Long id, Long authenticatedUserId) {
        Venta pendingSale = ventaRepository.findById(id).orElseThrow(() -> new ResourceNotFoundException(VENTA_PENDIENTE, id));
        if (!PENDIENTE.equals(pendingSale.getEstado())) throw new BusinessRuleException("Solo se pueden finalizar pedidos en estado PENDIENTE.");

        List<PagoVenta> pagosActivos = ventaRepository.findPagosActivosByVentaId(id);
        double totalPagosEfectivos = pagosActivos.stream().mapToDouble(PagoVenta::getMonto).sum();
        Double chequesPendientes = alertaChequeRepository.sumMontoPendienteByVentaId(id);
        double totalPagado = Math.round((totalPagosEfectivos + chequesPendientes) * 100.0) / 100.0;

        if (totalPagado <= PAYMENT_COMPLETE_EPSILON) {
            throw new BusinessRuleException("El pedido debe tener al menos una seña para ser finalizado.");
        }
        Double saldoGenerado = pendingSale.getSaldoGenerado();
        if (totalPagado > pendingSale.getTotalVenta() + saldoGenerado + PAYMENT_COMPLETE_EPSILON) {
            throw new BusinessRuleException("El monto total abonado supera el total de la venta más el saldo generado.");
        }

        if (saldoGenerado > 0 && pendingSale.getClienteId() != null) {
            clienteRepository.addSaldo(pendingSale.getClienteId(), saldoGenerado);
        }

        LocalDateTime nuevaFecha = Constants.nowArt();
        int rowsAffected = ventaRepository.updateFechaAndEstadoAtomic(id, nuevaFecha, ACTIVA, PENDIENTE);
        if (rowsAffected == 0) {
            throw new BusinessRuleException("El pedido ya fue finalizado o cancelado concurrentemente.");
        }

        double totalEstimado = pendingSale.getTotalVenta();
        double saldoPendiente = Math.round((totalEstimado - totalPagado) * 100.0) / 100.0;

        if (saldoPendiente > PAYMENT_COMPLETE_EPSILON) {
            if (pendingSale.getClienteId() == null) throw new BusinessRuleException("No se puede finalizar un pedido con saldo deudor (FIADO) sin un cliente seleccionado.");
            deudoresRepository.save(id, pendingSale.getClienteNombre(), pendingSale.getClienteId(), saldoPendiente);
        }

        auditoriaService.registrarAccion(authenticatedUserId, "FINALIZAR_PENDIENTE", String.format("Pedido %d finalizado. Pagado: $%.2f. Deuda: $%.2f.", id, totalPagado, saldoPendiente));
        String vendedorNombre = ventaRepository.findVendedorNombre(pendingSale.getUsuarioId());

        return new VentaResponse(
                id,
                nuevaFecha,
                pendingSale.getClienteNombre(),
                pendingSale.getClienteId(),
                vendedorNombre,
                pendingSale.getTotalVenta(),
                pendingSale.getDescuentoGlobal(),
                pendingSale.getRecargoGlobal(),
                pendingSale.getTipoVenta(),
                ventaRepository.findDetallesByVentaId(id),
                pagosActivos,
                Collections.emptyList(),
                ACTIVA,
                pendingSale.getCostoTotal(),
                pendingSale.getVersion()
        );
    }

    // --- HELPER CLASSES (Internal DTOs) ---
    @Data
    static class ProcessedSaleResult {
        private Double totalVenta;
        private List<DetalleVenta> detalles;
        private Double descuentoGlobal;
        private Double recargoGlobal;
    }

    @Data
    static class PersistedTransactionInfo {
        private Long ventaId;
        private List<PagoVenta> pagosPersistidos;
    }

    // --- READ OPERATIONS ---

    public List<VentaResponse> getVentasByClienteId(Long clienteId) {
        List<Venta> ventas = ventaRepository.findVentasByClienteId(clienteId);
        List<VentaResponse> responses = new java.util.ArrayList<>();
        for (Venta venta : ventas) {
            String vendedorNombre = ventaRepository.findVendedorNombre(venta.getUsuarioId());
            responses.add(new VentaResponse(
                    venta.getId(), venta.getFecha(), venta.getClienteNombre(),
                    venta.getClienteId(), vendedorNombre, venta.getTotalVenta(), venta.getDescuentoGlobal(),
                    venta.getRecargoGlobal(),
                    venta.getTipoVenta(), null, null, null, venta.getEstado(),
                    venta.getCostoTotal(),
                    venta.getVersion()
            ));
        }
        return responses;
    }

    // --- HELPER METHODS ---
    private void validateRequest(VentaRequest request) {
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessRuleException("La venta debe tener al menos un producto.");
        }
        if (request.getClienteNombre() != null) {
            request.setClienteNombre(request.getClienteNombre().trim());
        }

        // VULNERABILITY FIX: Strict boundary enforcement to prevent negative payment injections
        // that could fraudulently create 'Saldo a Favor' or bypass payment rules.
        validatePositivePagos(request.getPagos());
        validatePositiveCheques(request.getCheques());
        if (request.getSaldoGenerado() != null && request.getSaldoGenerado() < 0) {
            throw new BusinessRuleException("El saldo a favor generado no puede ser negativo.");
        }
    }

    private void validatePositivePagos(List<VentaRequest.PagoRequest> pagos) {
        if (pagos == null) {
            return;
        }
        for (VentaRequest.PagoRequest p : pagos) {
            if (p.getMonto() != null && p.getMonto() <= 0) {
                throw new BusinessRuleException("Un pago no puede tener monto negativo o cero.");
            }
        }
    }

    private void validatePositiveCheques(List<AlertaChequeRequest> cheques) {
        if (cheques == null) {
            return;
        }
        for (AlertaChequeRequest c : cheques) {
            if (c.getMonto() != null && c.getMonto() <= 0) {
                throw new BusinessRuleException("Un cheque no puede tener monto negativo o cero.");
            }
        }
    }

    private void resolveClientForSale(VentaRequest request, Long usuarioId) {
        if (request.getClienteId() != null && !Constants.CONSUMIDOR_FINAL_ID.equals(request.getClienteId())) {
            com.centralizesys.model.client.Cliente client = clienteRepository.findById(request.getClienteId())
                    .orElseThrow(() -> new BusinessRuleException("El cliente proporcionado no existe."));
            if (!Boolean.TRUE.equals(client.getActivo())) {
                throw new BusinessRuleException("El cliente seleccionado está inactivo o ha sido eliminado.");
            }
        } else if (request.getClienteId() == null && request.getClienteNombre() != null && !request.getClienteNombre().trim().isEmpty() && !request.getClienteNombre().equalsIgnoreCase(DEFAULT_CLIENT_NAME)) {
            String nombre = request.getClienteNombre().trim();
            java.util.Optional<com.centralizesys.model.client.ClienteResponse> optCliente = clienteRepository.findByNombre(nombre);
            if (optCliente.isPresent()) {
                request.setClienteId(optCliente.get().getId());
            } else {
                com.centralizesys.model.client.Cliente nuevoCliente = new com.centralizesys.model.client.Cliente();
                nuevoCliente.setNombre(com.centralizesys.util.StringUtil.safeTruncate(nombre, 255));
                nuevoCliente.setActivo(true);
                nuevoCliente.setSaldoAFavor(0.0);
                com.centralizesys.model.client.Cliente guardado = clienteRepository.save(nuevoCliente, usuarioId);
                request.setClienteId(guardado != null ? guardado.getId() : Constants.CONSUMIDOR_FINAL_ID);
            }
        }
    }

    ProcessedSaleResult processItems(List<VentaRequest.ItemRequest> itemsReq, TipoVenta tipoVenta) {
        return processItems(itemsReq, tipoVenta, java.util.Collections.emptyMap());
    }

    ProcessedSaleResult processItems(List<VentaRequest.ItemRequest> itemsReq, TipoVenta tipoVenta, java.util.Map<Long, Long> oldProductQuantities) {
        if (itemsReq == null || itemsReq.isEmpty()) {
            throw new BusinessRuleException("La venta debe tener al menos un producto.");
        }
        ProcessedSaleResult result = new ProcessedSaleResult();
        result.setDetalles(new ArrayList<>());

        java.util.Map<Long, Long> totalRequestedByProduct = sumRequestedQuantitiesByProduct(itemsReq);
        java.util.Map<Long, Product> productMap = loadAndValidateProducts(totalRequestedByProduct, oldProductQuantities);

        java.util.Map<String, java.util.Optional<Double>> wacCache = new java.util.HashMap<>();
        Double totalAcumulado = 0.0;

        for (VentaRequest.ItemRequest itemReq : itemsReq) {
            Product producto = productMap.get(itemReq.getProductoId());
            DetalleVenta detalle = createDetalleVenta(producto, itemReq, tipoVenta, wacCache);
            result.getDetalles().add(detalle);
            totalAcumulado += detalle.getSubtotal();
        }
        result.setTotalVenta(Math.round(totalAcumulado * 100.0) / 100.0);
        return result;
    }

    /**
     * Validates every ItemRequest and sums requested units per product (sub-items sharing a
     * productoId are added together). LinkedHashMap preserves the request ordering.
     */
    private java.util.Map<Long, Long> sumRequestedQuantitiesByProduct(List<VentaRequest.ItemRequest> itemsReq) {
        java.util.Map<Long, Long> totalRequestedByProduct = new java.util.LinkedHashMap<>();
        for (VentaRequest.ItemRequest itemReq : itemsReq) {
            if (itemReq.getProductoId() == null) {
                throw new BusinessRuleException("El identificador del producto es obligatorio.");
            }
            if (itemReq.getCantidad() == null || itemReq.getCantidad() <= 0) {
                throw new BusinessRuleException("La cantidad del producto debe ser mayor a cero.");
            }
            totalRequestedByProduct.merge(itemReq.getProductoId(), itemReq.getCantidad(), Long::sum);
        }
        return totalRequestedByProduct;
    }

    /**
     * Loads all products (including archived ones) in a single query and enforces the
     * archived-product limit: an archived product may be kept or reduced in a pending sale,
     * but its summed quantity must never exceed the previously reserved quantity.
     */
    private java.util.Map<Long, Product> loadAndValidateProducts(
            java.util.Map<Long, Long> totalRequestedByProduct,
            java.util.Map<Long, Long> oldProductQuantities) {
        List<Long> uniqueIds = new ArrayList<>(totalRequestedByProduct.keySet());
        java.util.Map<Long, Product> productMap = productRepository.findAllByIdIncludingInactive(uniqueIds).stream()
                .collect(java.util.stream.Collectors.toMap(Product::getId, java.util.function.Function.identity(), (a, b) -> a));

        for (Long pid : uniqueIds) {
            Product producto = productMap.get(pid);
            if (producto == null) {
                throw new ResourceNotFoundException("Producto", pid);
            }
            if (!producto.isActivo()) {
                assertArchivedProductWithinPreviousQuantity(producto, totalRequestedByProduct.get(pid),
                        oldProductQuantities != null ? oldProductQuantities.get(pid) : null);
            }
        }
        return productMap;
    }

    private void assertArchivedProductWithinPreviousQuantity(Product producto, Long totalNewQty, Long oldQty) {
        if (oldQty == null) {
            throw new BusinessRuleException("El producto '" + producto.getDescripcion() + "' está eliminado y no puede ser incluido.");
        }
        if (totalNewQty > oldQty) {
            throw new BusinessRuleException("El producto '" + producto.getDescripcion() + "' está eliminado. No puede incrementar su cantidad (máximo permitido: " + oldQty + ").");
        }
    }

    private String resolveFamilyDescripcion(Product producto) {
        return "1".equals(producto.getCodigo()) ? producto.getDescripcion() : null;
    }

    private DetalleVenta createDetalleVenta(
            Product producto,
            VentaRequest.ItemRequest itemReq,
            TipoVenta tipoVenta,
            java.util.Map<String, java.util.Optional<Double>> wacCache) {
        DetalleVenta detalle = new DetalleVenta();
        detalle.setProductoId(producto.getId());
        detalle.setCodigoSnapshot(producto.getCodigo());
        detalle.setDescripcionSnapshot(producto.getDescripcion());

        String familyDescripcion = resolveFamilyDescripcion(producto);
        String wacKey = producto.getCodigo() + "|"
                + (familyDescripcion != null ? familyDescripcion.trim().toLowerCase(java.util.Locale.ROOT) : "");
        java.util.Optional<Double> wacOptional = wacCache.computeIfAbsent(
                wacKey, k -> productRepository.findWAC(producto.getCodigo(), familyDescripcion));

        Double fallbackCosto = producto.getPrecioCosto();
        if (wacOptional.isEmpty() && fallbackCosto == null) {
            throw new BusinessRuleException(String.format("El producto '%s' no tiene costo configurado.", producto.getDescripcion()));
        }
        Double wac = wacOptional.orElse(fallbackCosto);

        detalle.setCostoSnapshot(Math.round(wac * 100.0) / 100.0);
        detalle.setCantidad(itemReq.getCantidad());

        Double precioBase;
        if (tipoVenta == TipoVenta.MAYORISTA) {
            precioBase = producto.getPrecioMayorista();
            // Honor Issue #15 fallback dynamically for legacy dirty database rows
            if (precioBase == null || precioBase == 0.0) {
                precioBase = producto.getPrecioMinorista();
            }
        } else {
            precioBase = producto.getPrecioMinorista();
        }

        // Global Fail-Fast (Protects against unboxing NPE in calculateFinalPrice)
        if (precioBase == null) {
            throw new BusinessRuleException(String.format("El producto '%s' no tiene un precio configurado.", producto.getDescripcion()));
        }

        detalle.setPrecioLista(precioBase);

        Double valorDescuento = itemReq.getValorDescuento();
        Double precioFinal = calculateFinalPrice(precioBase, valorDescuento, producto.getDescripcion());

        detalle.setDescuentoValor(valorDescuento);
        String rz = itemReq.getRazonDescuento();
        if (rz != null && rz.length() > 255) rz = rz.substring(0, 255);
        detalle.setRazonDescuento(rz);
        detalle.setPrecioUnitario(precioFinal);
        detalle.setSubtotal(itemReq.getCantidad() * precioFinal);

        return detalle;
    }

    private Double calculateFinalPrice(Double basePrice, Double value, String productName) {
        if (value < 0) throw new BusinessRuleException("El descuento no puede ser negativo para: " + productName);
        if (value > basePrice) throw new BusinessRuleException("El descuento no puede ser mayor al precio para: " + productName);
        return Math.round((basePrice - value) * 100.0) / 100.0;
    }

    private PersistedTransactionInfo saveTransactionData(VentaRequest request, ProcessedSaleResult processedData, Double saldoGenerado) {
        PersistedTransactionInfo info = new PersistedTransactionInfo();
        Long ventaId = persistVentaBase(request, processedData, saldoGenerado);
        info.setVentaId(ventaId);

        persistDetalles(ventaId, processedData.getDetalles());
        List<PagoVenta> pagosPersistidos = processPagosVenta(ventaId, request.getPagos(), request.getClienteId(), request.getUsuarioId());
        info.setPagosPersistidos(pagosPersistidos);

        return info;
    }

    private Long persistVentaBase(VentaRequest request, ProcessedSaleResult processedData, Double saldoGenerado) {
        Venta venta = new Venta();
        LocalDateTime now = Constants.nowArt();
        venta.setFecha(now);
        venta.setFechaCreacion(now);
        venta.setClienteNombre(request.getClienteNombre());
        venta.setClienteId(request.getClienteId());
        venta.setTotalVenta(processedData.getTotalVenta());
        venta.setDescuentoGlobal(processedData.getDescuentoGlobal());
        venta.setRecargoGlobal(processedData.getRecargoGlobal());
        venta.setSaldoGenerado(saldoGenerado);
        venta.setTipoVenta(request.getTipoVenta() != null ? request.getTipoVenta().name() : MINORISTA);
        venta.setUsuarioId(request.getUsuarioId());
        venta.setEstado(ACTIVA);
        return ventaRepository.saveVenta(venta);
    }

    private void persistDetalles(Long ventaId, List<DetalleVenta> detalles) {
        detalles.forEach(d -> {
            d.setVentaId(ventaId);
            d.setAnulado(false);
        });
        ventaRepository.saveDetalles(detalles);
    }

    private List<PagoVenta> processPagosVenta(Long ventaId, List<VentaRequest.PagoRequest> pagos, Long clienteId, Long usuarioId) {
        if (pagos == null || pagos.isEmpty()) {
            return Collections.emptyList();
        }
        MetodoPago saldoMethod = metodoPagoRepository.findByAcronimo(SALDO_ACRONIMO)
                .orElseThrow(() -> new BusinessRuleException(MSG_SALDO_NOT_CONFIGURED));
        Long saldoId = saldoMethod.getId();
        List<PagoVenta> pagosEntities = new ArrayList<>();
        for (VentaRequest.PagoRequest p : pagos) {
            MetodoPago metodo = metodoPagoRepository.findById(p.getMetodoPagoId())
                    .orElseThrow(() -> new BusinessRuleException(MSG_METODO_PAGO_NOT_FOUND));
            if (!metodo.isActivo()) throw new BusinessRuleException("El método de pago seleccionado se encuentra inactivo.");

            if (saldoId != null && saldoId.equals(p.getMetodoPagoId())) {
                if (clienteId == null) throw new BusinessRuleException("El pago con Saldo a Favor requiere un cliente seleccionado.");
                int rows = clienteRepository.deductSaldo(clienteId, p.getMonto());
                if (rows == 0) throw new BusinessRuleException("Saldo a favor insuficiente para el cliente.");
            }
            pagosEntities.add(new PagoVenta(null, ventaId, p.getMetodoPagoId(), p.getMonto(), null, false, usuarioId));
        }
        ventaRepository.savePagos(pagosEntities);
        return pagosEntities;
    }

    List<String> updateStockFromDetails(List<DetalleVenta> detalles) {
        List<String> alerts = new ArrayList<>();
        for (DetalleVenta detalle : detalles) {
            String alerta = deductStockFromInventory(detalle.getProductoId(), detalle.getDescripcionSnapshot(), detalle.getCantidad());
            if (alerta != null) alerts.add(alerta);
        }
        return alerts;
    }

    String deductStockFromInventory(Long productId, String productName, Long quantityNeeded) {
        List<StockLocation> locations = stockRepository.findByProductId(productId);
        Long remainingToDeduct = quantityNeeded;

        for (StockLocation loc : locations) {
            if (remainingToDeduct <= 0) break;
            Long available = loc.getCantidad();
            if (available > 0) {
                Long toTake = Math.min(available, remainingToDeduct);
                stockRepository.subtractStock(loc.getUbicacionId(), productId, toTake);
                remainingToDeduct -= toTake;
            }
        }

        if (remainingToDeduct > 0) {
            if (locations.isEmpty()) {
                List<com.centralizesys.model.product.Location> allLocations = stockRepository.findAllLocations();
                if (allLocations.isEmpty()) {
                    return "CRÍTICO: El producto '" + productName + "' se vendió pero el sistema no tiene NINGUNA ubicación de stock configurada.";
                }
                Long defaultLocId = allLocations.getFirst().getId();
                stockRepository.addStock(productId, defaultLocId, -remainingToDeduct);
                return "ATENCIÓN: El producto '" + productName + "' se vendió pero no tenía ubicación asignada. Stock negativo en principal.";
            } else {
                Long defaultLocId = locations.getFirst().getUbicacionId();
                stockRepository.subtractStock(defaultLocId, productId, remainingToDeduct);
                return "ATENCIÓN: Stock insuficiente para '" + productName + "'. El sistema registró stock negativo.";
            }
        }
        return null;
    }

    private void handleDebt(Long ventaId, String clienteNombre, Long clienteId, Double totalVenta, List<PagoVenta> pagosPersistidos, double chequesTotal) {
        Double totalPagadoEfectivo = pagosPersistidos.stream().mapToDouble(PagoVenta::getMonto).sum();
        Double deuda = totalVenta - (totalPagadoEfectivo + chequesTotal);
        if (deuda > PAYMENT_COMPLETE_EPSILON) {
            if (clienteId == null) throw new BusinessRuleException("No se puede registrar una venta con saldo deudor (FIADO) sin un cliente seleccionado de la base de datos.");
            if (clienteNombre == null || clienteNombre.isBlank()) throw new BusinessRuleException("Para dejar una deuda (Fiado), se requiere el nombre del cliente.");
            deudoresRepository.save(ventaId, clienteNombre, clienteId, Math.round(deuda * 100.0) / 100.0);
        }
    }

    @Transactional
    public void anularVentaHistorica(Long ventaId) {
        executeAnularVentaHistorica(ventaId, null, SecurityUtils.getAuthenticatedUserId());
    }

    @Transactional
    public void anularVentaHistorica(Long ventaId, String tipoReembolso, Long authenticatedUserId) {
        executeAnularVentaHistorica(ventaId, tipoReembolso, authenticatedUserId);
    }

    private void executeAnularVentaHistorica(Long ventaId, String tipoReembolso, Long authenticatedUserId) {
        // Check initial existence/state cleanly, then acquire FOR UPDATE lock before any read-for-write or mutation
        boolean isLocked = ventaRepository.lockVentaForUpdate(ventaId, ACTIVA);
        if (!isLocked) {
            Venta existing = ventaRepository.findById(ventaId).orElseThrow(() -> new ResourceNotFoundException(ENTITY_VENTA, ventaId));
            if (ANULADA.equals(existing.getEstado())) throw new BusinessRuleException("La venta ya se encuentra anulada.");
            throw new BusinessRuleException("Solo se pueden anular ventas con estado ACTIVA.");
        }

        Venta venta = ventaRepository.findById(ventaId).orElseThrow(() -> new ResourceNotFoundException(ENTITY_VENTA, ventaId));
        if (!ACTIVA.equals(venta.getEstado())) throw new BusinessRuleException("Solo se pueden anular ventas con estado ACTIVA.");
        assertPatternASameDayForEmpleado(venta.getFecha());

        List<PagoVenta> pagosActivos = ventaRepository.findPagosActivosByVentaId(ventaId);
        var deudaOpt = deudoresRepository.findByVentaId(ventaId);
        List<com.centralizesys.model.debt.PagoDeuda> debtPagosActivos = deudaOpt
                .map(d -> deudoresRepository.getPagosByDeudaId(d.getId()).stream()
                        .filter(pd -> !Boolean.TRUE.equals(pd.getAnulado())).toList())
                .orElse(Collections.emptyList());

        CancellationReversalRequest reversalReq = new CancellationReversalRequest(
                new CancellationTarget(ventaId, venta.getClienteId(), venta.getSaldoGenerado(), Boolean.FALSE),
                new CancellationPayments(pagosActivos, debtPagosActivos),
                tipoReembolso,
                authenticatedUserId);
        String resolvedTipo = resolveAndApplyCancellationReversal(reversalReq);

        int rowsAffected = ventaRepository.updateEstadoWithAnulacionAtomic(
                ventaId, ANULADA, ACTIVA, Constants.nowArt(), resolvedTipo);
        if (rowsAffected == 0) throw new BusinessRuleException("La venta está siendo anulada por otro proceso o ya no se encuentra activa.");

        restoreUnreturnedStockForActiveSale(ventaId);
        deudaOpt.ifPresent(deuda -> deudoresRepository.anularDeudaWithTimestamp(deuda.getId(), Constants.nowArt()));
        alertaChequeRepository.cancelarChequesPendientesByVentaId(ventaId);

        auditoriaService.registrarAccion(authenticatedUserId, "ANULAR_VENTA",
                "Se anuló la venta ID " + ventaId + " (" + resolvedTipo + ") y se retornó el stock.");
    }

    private boolean isNonLiquidMethod(String acronimo) {
        return acronimo != null && Constants.NON_LIQUID_ACRONYMS.contains(acronimo.toUpperCase(java.util.Locale.ROOT));
    }

    private String resolveAndApplyCancellationReversal(CancellationReversalRequest request) {
        java.util.Map<Long, String> acronimoByMethodId = new java.util.HashMap<>();
        Long clienteId = request.target().clienteId();

        double liquidPaid = reverseSalePaymentsAndSumLiquid(clienteId, request.payments().pagosVentaActivos(), acronimoByMethodId)
                + reverseDebtPaymentsAndSumLiquid(clienteId, request.payments().pagosDeudaActivos(), acronimoByMethodId);

        // Risk 3 Guard: Active sales with saldoGenerado > 0 already credited that surplus to client's wallet at closing.
        // Cap cash/credit refund to the non-wallet portion so client cannot keep saldoGenerado + receive 100% cash back.
        // TODO(EPIC): integrate EPIC drainAndReturnDebt & processChargebackDebt when wallet overpayment merges.
        double alreadyCreditedSaldo = (!Boolean.TRUE.equals(request.target().isPendingDeposit())
                && request.target().ventaSaldoGenerado() != null
                && request.target().ventaSaldoGenerado() > 0.0)
                ? request.target().ventaSaldoGenerado()
                : 0.0;
        Double netLiquidPaid = Double.valueOf(Math.max(0.0, Math.round((liquidPaid - alreadyCreditedSaldo) * 100.0) / 100.0));
        if (netLiquidPaid <= PAYMENT_COMPLETE_EPSILON) {
            return Constants.REEMBOLSO_SOLO_ANULACION;
        }
        return applyLiquidReversalOrRefund(request, netLiquidPaid);
    }

    private String resolveMetodoAcronimo(Long metodoPagoId, java.util.Map<Long, String> acronimoByMethodId) {
        return acronimoByMethodId.computeIfAbsent(metodoPagoId, id ->
                metodoPagoRepository.findById(id).map(MetodoPago::getAcronimo).orElse(""));
    }

    private void refundSaldoIfRegisteredClient(Long clienteId, Double monto) {
        if (clienteId != null && !clienteId.equals(Constants.CONSUMIDOR_FINAL_ID)) {
            clienteRepository.addSaldo(clienteId, monto);
        }
    }

    private Double reverseSalePaymentsAndSumLiquid(
            Long clienteId,
            List<PagoVenta> pagosVentaActivos,
            java.util.Map<Long, String> acronimoByMethodId) {
        double liquidPaid = 0.0;
        for (PagoVenta p : pagosVentaActivos) {
            String acronimo = resolveMetodoAcronimo(p.getMetodoPagoId(), acronimoByMethodId);
            if (SALDO_ACRONIMO.equalsIgnoreCase(acronimo)) {
                refundSaldoIfRegisteredClient(clienteId, Math.abs(p.getMonto()));
                ventaRepository.updatePagoAnulado(p.getId());
            } else if (!isNonLiquidMethod(acronimo)) {
                liquidPaid += p.getMonto();
            }
        }
        return Double.valueOf(liquidPaid);
    }

    private Double reverseDebtPaymentsAndSumLiquid(
            Long clienteId,
            List<com.centralizesys.model.debt.PagoDeuda> pagosDeudaActivos,
            java.util.Map<Long, String> acronimoByMethodId) {
        double liquidPaid = 0.0;
        for (com.centralizesys.model.debt.PagoDeuda pd : pagosDeudaActivos) {
            String acronimo = resolveMetodoAcronimo(pd.getMetodoPagoId(), acronimoByMethodId);
            if (SALDO_ACRONIMO.equalsIgnoreCase(acronimo)) {
                refundSaldoIfRegisteredClient(clienteId, Math.abs(pd.getMonto()));
                deudoresRepository.updatePagoAnulado(pd.getId());
            } else if (!isNonLiquidMethod(acronimo)) {
                liquidPaid += pd.getMonto();
            }
        }
        return Double.valueOf(liquidPaid);
    }

    private String applyLiquidReversalOrRefund(CancellationReversalRequest request, Double netLiquidPaid) {
        String tipoReembolso = request.tipoReembolso();
        if (!Constants.REEMBOLSO_EFECTIVO.equals(tipoReembolso) && !Constants.REEMBOLSO_SALDO.equals(tipoReembolso)) {
            throw new BusinessRuleException(Constants.ERR_REVERSAL_CHOICE_REQUIRED);
        }

        Long clienteId = request.target().clienteId();
        if (Constants.REEMBOLSO_SALDO.equals(tipoReembolso)) {
            if (clienteId == null || clienteId.equals(Constants.CONSUMIDOR_FINAL_ID)) {
                throw new BusinessRuleException(Constants.ERR_REVERSAL_SALDO_REQUIRES_CLIENT);
            }
            clienteRepository.addSaldo(clienteId, netLiquidPaid);
            return Constants.REEMBOLSO_SALDO;
        }

        MetodoPago efectivo = metodoPagoRepository.findByAcronimo(Constants.ACRONIMO_EFECTIVO)
                .orElseThrow(() -> new BusinessRuleException("Método de pago 'Efectivo' no encontrado en el sistema."));
        ventaRepository.saveNegativoPago(
                request.target().ventaId(),
                efectivo.getId(),
                netLiquidPaid,
                request.usuarioId(),
                request.target().isPendingDeposit());
        return Constants.REEMBOLSO_EFECTIVO;
    }

    private Double computeLiquidPaid(
            List<PagoVenta> pagosVenta,
            List<com.centralizesys.model.debt.PagoDeuda> pagosDeuda,
            java.util.Map<Long, String> acronimoCache) {
        double sum = 0.0;
        if (pagosVenta != null) {
            for (PagoVenta p : pagosVenta) {
                String acr = acronimoCache.computeIfAbsent(p.getMetodoPagoId(),
                        id -> metodoPagoRepository.findById(id).map(MetodoPago::getAcronimo).orElse(""));
                if (!isNonLiquidMethod(acr)) sum += p.getMonto();
            }
        }
        if (pagosDeuda != null) {
            for (com.centralizesys.model.debt.PagoDeuda pd : pagosDeuda) {
                String acr = acronimoCache.computeIfAbsent(pd.getMetodoPagoId(),
                        id -> metodoPagoRepository.findById(id).map(MetodoPago::getAcronimo).orElse(""));
                if (!isNonLiquidMethod(acr)) sum += pd.getMonto();
            }
        }
        return Double.valueOf(sum);
    }

    private void restoreReservedStockForSale(Long ventaId) {
        List<DetalleVenta> detalles = ventaRepository.findDetallesByVentaId(ventaId);
        if (detalles.isEmpty()) return;
        Long primaryLocId = fetchFirstSystemLocationId();
        for (DetalleVenta d : detalles) {
            stockRepository.addStock(d.getProductoId(), primaryLocId, d.getCantidad());
        }
    }

    private void restoreUnreturnedStockForActiveSale(Long ventaId) {
        List<DetalleVenta> detalles = ventaRepository.findDetallesByVentaId(ventaId);
        if (detalles.isEmpty()) return;
        Long primaryLocationId = fetchFirstSystemLocationId();
        for (DetalleVenta detalle : detalles) {
            Long yaDevuelta = devolucionesRepository.sumCantidadDevueltaByDetalleId(detalle.getId());
            long netToReturn = detalle.getCantidad() - (yaDevuelta != null ? yaDevuelta : 0L);
            if (netToReturn > 0) {
                stockRepository.addStock(detalle.getProductoId(), primaryLocationId, netToReturn);
            }
        }
    }

    // =========================================================================
    // PARTIAL RETURN (Devolución Parcial)
    // =========================================================================

    /**
     * Registers the partial (or full) return of one or more products from an ACTIVA sale.
     * <p>
     * Invariants enforced:
     * <ul>
     *   <li>The sale must be ACTIVA.</li>
     *   <li>Each returned line item must belong to this sale.</li>
     *   <li>The return quantity cannot exceed the net remaining quantity
     *       (original - already returned).</li>
     *   <li>If the sale has an active debt, the refund type is forced to SALDO.</li>
     *   <li>If all net quantities reach 0, the sale is fully annulled.</li>
     * </ul>
     * <p>
     * The original {@code detalles_venta} rows are NEVER mutated (immutable ledger).
     */
    @Transactional
    public void registrarDevolucionParcial(Long ventaId, DevolucionRequest request, Long usuarioId) {
        boolean isLocked = ventaRepository.lockVentaForReturn(ventaId);
        if (!isLocked) throw new BusinessRuleException("La venta está siendo procesada por otro usuario o ya no se encuentra activa.");

        Venta venta = validateSaleForReturn(ventaId, request);

        String tipoReembolso = request.getTipoReembolso() == null || request.getTipoReembolso().isBlank() ? Constants.REEMBOLSO_SALDO : request.getTipoReembolso();
        if (Constants.REEMBOLSO_EFECTIVO.equals(tipoReembolso)
                && SecurityUtils.isCurrentUserEmpleado()
                && (venta.getFecha() == null || venta.getFecha().toLocalDate().isBefore(Constants.todayArt()))) {
            throw new BusinessRuleException(Constants.ERR_SUPERVISOR_REQUIRED_PRIOR_CASH_REFUND);
        }
        java.util.Optional<com.centralizesys.model.debt.DeudaResponse> deudaOpt = validateDebtForRefund(ventaId, tipoReembolso);

        double totalReembolso = processReturnedItems(ventaId, request, tipoReembolso, usuarioId);

        applyRefund(ventaId, venta, deudaOpt, totalReembolso, tipoReembolso, usuarioId);

        auditoriaService.registrarAccion(usuarioId, "DEVOLUCION_PARCIAL", String.format("Devolución parcial en Venta ID %d. Reembolso: $%.2f vía %s.", ventaId, totalReembolso, tipoReembolso));
        checkAndUpdateFinalSaleStatus(ventaId, usuarioId);
    }

    private Venta validateSaleForReturn(Long ventaId, DevolucionRequest request) {
        Venta venta = ventaRepository.findById(ventaId).orElseThrow(() -> new ResourceNotFoundException(ENTITY_VENTA, ventaId));
        if (!ACTIVA.equals(venta.getEstado()) && !Constants.ESTADO_DEVUELTA_PARCIAL.equals(venta.getEstado())) {
            throw new BusinessRuleException("Solo se pueden registrar devoluciones en ventas con estado ACTIVA o DEVUELTA_PARCIAL.");
        }
        if (request.getItems() == null || request.getItems().isEmpty()) {
            throw new BusinessRuleException("La devolución debe incluir al menos un producto.");
        }
        return venta;
    }

    private java.util.Optional<com.centralizesys.model.debt.DeudaResponse> validateDebtForRefund(Long ventaId, String tipoReembolso) {
        java.util.Optional<com.centralizesys.model.debt.DeudaResponse> deudaOpt = deudoresRepository.findByVentaId(ventaId)
                .filter(d -> PENDIENTE.equals(d.getEstado()) || "PARCIAL".equals(d.getEstado()));
        if (deudaOpt.isPresent() && Constants.REEMBOLSO_EFECTIVO.equals(tipoReembolso)) {
            throw new BusinessRuleException("No se puede hacer una devolución en efectivo cuando la venta tiene una deuda activa. Use 'Saldo a Favor'.");
        }
        // TODO(EPIC): carry forward pending-cheque EFECTIVO guard into EPIC validateDebtForRefund (missing in EPIC L2416)
        boolean hasPendingCheque = alertaChequeRepository.findByVentaId(ventaId).stream()
                .anyMatch(c -> PENDIENTE.equals(c.getEstado()));
        if (hasPendingCheque && Constants.REEMBOLSO_EFECTIVO.equals(tipoReembolso)) {
            throw new BusinessRuleException("No se puede emitir una devolución en efectivo mientras la venta tenga cheques pendientes de cobro. Use 'Saldo a Favor' o cobre/anule el cheque primero.");
        }
        return deudaOpt;
    }

    private double processReturnedItems(Long ventaId, DevolucionRequest request, String tipoReembolso, Long usuarioId) {
        double totalReembolso = 0.0;
        List<com.centralizesys.model.product.Location> allLocations = stockRepository.findAllLocations();
        if (allLocations.isEmpty()) throw new BusinessRuleException("No hay ubicaciones configuradas para retornar el stock.");
        Long primaryLocationId = allLocations.getFirst().getId();

        Venta venta = ventaRepository.findById(ventaId).orElseThrow();
        Double descuentoGlobal = venta.getDescuentoGlobal();
        double subtotalVenta = venta.getTotalVenta() + descuentoGlobal;
        double discountProportion = (subtotalVenta > 0 && descuentoGlobal > 0) ? descuentoGlobal / subtotalVenta : 0.0;

        // ANTI-DEADLOCK GUARD: Sort items by ID before acquiring pessimistic row locks
        List<DevolucionRequest.DevolucionItemRequest> sortedItems = new java.util.ArrayList<>(request.getItems());
        sortedItems.sort(java.util.Comparator.comparing(DevolucionRequest.DevolucionItemRequest::getDetalleVentaId));

        for (DevolucionRequest.DevolucionItemRequest item : sortedItems) {
            totalReembolso += validateAndProcessSingleReturnedItem(ventaId, item, primaryLocationId, discountProportion, request, tipoReembolso, usuarioId);
        }
        return Math.round(totalReembolso * 100.0) / 100.0;
    }

    private double validateAndProcessSingleReturnedItem(Long ventaId, DevolucionRequest.DevolucionItemRequest item, Long primaryLocationId, double discountProportion, DevolucionRequest request, String tipoReembolso, Long usuarioId) {
        // VULNERABILITY FIX (Vector 8): Use pessimistic locking (FOR UPDATE) to prevent concurrent
        // threads from reading the same `yaDevuelta` amount simultaneously.
        DetalleVenta detalle = ventaRepository.findDetalleByIdForUpdate(item.getDetalleVentaId())
                .orElseThrow(() -> new ResourceNotFoundException("DetalleVenta", item.getDetalleVentaId()));

        if (!ventaId.equals(detalle.getVentaId())) throw new BusinessRuleException("El detalle ID " + item.getDetalleVentaId() + " no pertenece a la venta " + ventaId + ".");
        if (Boolean.TRUE.equals(detalle.getAnulado())) throw new BusinessRuleException("El detalle ID " + item.getDetalleVentaId() + " ya fue anulado.");
        if (item.getCantidadDevuelta() == null || item.getCantidadDevuelta() <= 0) throw new BusinessRuleException("La cantidad a devolver debe ser mayor a 0.");

        Long yaDevuelta = devolucionesRepository.sumCantidadDevueltaByDetalleId(detalle.getId());
        Long netRestante = detalle.getCantidad() - yaDevuelta;
        if (item.getCantidadDevuelta() > netRestante) {
            throw new BusinessRuleException(String.format("Solo quedan %d unidades devolvibles del producto '%s'.", netRestante, detalle.getDescripcionSnapshot()));
        }

        double montoItemBruto = Math.round((detalle.getPrecioUnitario() * item.getCantidadDevuelta()) * 100.0) / 100.0;
        double deductDiscount = Math.round((montoItemBruto * discountProportion) * 100.0) / 100.0;
        double montoItemNeto = Math.round((montoItemBruto - deductDiscount) * 100.0) / 100.0;

        String obs = request.getObservaciones();
        if (obs != null && obs.length() > 255) obs = obs.substring(0, 255);
        devolucionesRepository.save(ventaId, item.getDetalleVentaId(), item.getCantidadDevuelta(), montoItemNeto, tipoReembolso, obs, usuarioId);
        stockRepository.addStock(detalle.getProductoId(), primaryLocationId, item.getCantidadDevuelta());

        return montoItemNeto;
    }


    private void applyRefund(Long ventaId, Venta venta, java.util.Optional<com.centralizesys.model.debt.DeudaResponse> deudaOpt, double totalReembolso, String tipoReembolso, Long usuarioId) {
        double remainingReembolso = totalReembolso;

        if (deudaOpt.isPresent()) {
            com.centralizesys.model.debt.DeudaResponse deuda = deudaOpt.get();
            double appliedToDebt = Math.min(deuda.getMontoDeuda(), remainingReembolso);

            int rowsAffected = deudoresRepository.deductDeudaAtomic(deuda.getId(), appliedToDebt, deuda.getMontoOriginal());
            if (rowsAffected == 0) throw new BusinessRuleException("Error de concurrencia al actualizar la deuda. Posible intento de deducción excesivo.");

            // TODO(EPIC): integrate VULN-10 lockDeudaForReversal
            MetodoPago devolucionMethod = metodoPagoRepository.findByAcronimo(Constants.ACRONIMO_DEVOLUCION)
                    .orElseThrow(() -> new BusinessRuleException("Método interno 'DEVOLUCION' no configurado."));
            Long metodoId = devolucionMethod.getId();
            deudoresRepository.insertarPagoDeuda(deuda.getId(), metodoId, appliedToDebt, "Abonado automáticamente por devolución de productos", usuarioId);

            remainingReembolso = Math.round((remainingReembolso - appliedToDebt) * 100.0) / 100.0;
        }

        if (remainingReembolso > 0.0) {
            if (Constants.REEMBOLSO_SALDO.equals(tipoReembolso)) {
                if (venta.getClienteId() == null) throw new BusinessRuleException("No se puede reembolsar a Saldo a Favor porque la venta no tiene un cliente asociado.");
                clienteRepository.addSaldo(venta.getClienteId(), remainingReembolso);
            } else if (Constants.REEMBOLSO_EFECTIVO.equals(tipoReembolso)) {
                MetodoPago efectivo = metodoPagoRepository.findByAcronimo(Constants.ACRONIMO_EFECTIVO)
                        .orElseThrow(() -> new BusinessRuleException("Método de pago 'Efectivo' no encontrado en el sistema."));
                ventaRepository.saveNegativoPago(ventaId, efectivo.getId(), remainingReembolso, usuarioId);
            } else {
                throw new BusinessRuleException("Tipo de reembolso no válido: " + tipoReembolso);
            }
        }
    }

    private void checkAndUpdateFinalSaleStatus(Long ventaId, Long usuarioId) {
        List<DetalleVenta> existingDetalles = ventaRepository.findDetallesByVentaId(ventaId);
        boolean allReturned = true;
        for (DetalleVenta d : existingDetalles) {
            Long devueltaAcum = devolucionesRepository.sumCantidadDevueltaByDetalleId(d.getId());
            if (devueltaAcum == null) devueltaAcum = 0L;
            if (devueltaAcum < d.getCantidad()) {
                allReturned = false;
                break;
            }
        }

        if (allReturned) {
            int rows = ventaRepository.updateEstadoSafeReturn(ventaId, DEVUELTA_TOTAL);
            if (rows == 0) throw new BusinessRuleException("La venta fue modificada concurrentemente o ya no se encuentra activa.");
            alertaChequeRepository.cancelarChequesPendientesByVentaId(ventaId);
            auditoriaService.registrarAccion(usuarioId, "DEVOLUCION_TOTAL", "Venta " + ventaId + " marcada como " + DEVUELTA_TOTAL + " por devolución del 100%.");
        } else {
            int rows = ventaRepository.updateEstadoSafeReturn(ventaId, Constants.ESTADO_DEVUELTA_PARCIAL);
            if (rows == 0) throw new BusinessRuleException("La venta fue modificada concurrentemente o ya no se encuentra activa.");
            auditoriaService.registrarAccion(usuarioId, "DEVOLUCION_PARCIAL", "Devolución parcial registrada en venta " + ventaId);
        }
    }
}