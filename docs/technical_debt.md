# Registro de Deuda Técnica y Mejoras Arquitectónicas (Post-Hotfix)

**Proyecto:** `CentralizeSys`
**Fecha de Apertura:** Octubre 2026
**Clasificación:** Backlog de Mantenimiento Arquitectónico y Limpieza Estructural

Este documento consolida y cataloga formalmente aquellos hallazgos y áreas de oportunidad detectados durante la auditoría técnica del plan de hotfix consolidado (`docs/execution_plan.md`), cuya resolución fue postergada de mutuo acuerdo para priorizar la estabilidad operativa y evitar riesgos de regresión en producción.

---

## 1. Unificación de Zona Horaria en Serialización Jackson (Backend) — Decisión D-6

* **Severidad:** Media (Riesgo de regresión en clientes si se aplica de forma apresurada)
* **Componente Afectado:** `backend/src/main/java/com/centralizesys/config/WebMvcConfig.java` / `application.properties`
* **Descripción:**
  Actualmente coexisten dos formatos de serialización de marcas temporales hacia el frontend:
  1. Entidades JPA con `LocalDateTime` mapeadas con hora naive de Buenos Aires (ej. `"2026-10-20 02:55:00"` en `/api/ventas`).
  2. Consultas JDBC nativas con `java.sql.Timestamp` mapeadas por Jackson por defecto con offset UTC (ej. `"2026-10-20T05:55:00.000+00:00"` en `/api/cobros-y-pedidos`).

  Aunque el frontend fue blindado en este hotfix mediante `formatDate()` y `toDateKeyArgentina()` para interpretar ambos formatos de forma determinista, el backend debe unificar su contrato.
* **Plan de Acción:**
  1. Configurar en `application.properties`:
     ```properties
     spring.jackson.time-zone=America/Argentina/Buenos_Aires
     ```
     o registrar un bean `Jackson2ObjectMapperBuilderCustomizer`.
  2. Realizar una auditoría completa de los DTOs de salida (`VentaResponse`, `ClienteDto`, `Deudores`, `Cheques`, `Auditoria`).
  3. Ejecutar pruebas de regresión en todos los filtros de tablas y reportes de la UI.

---

## 2. Estandarización de Respuesta REST en Modo Mantenimiento

* **Severidad:** Baja
* **Componente Afectado:** `backend/src/main/java/com/centralizesys/config/MaintenanceInterceptor.java`
* **Descripción:**
  Cuando `isMaintenanceMode` se encuentra activo, el interceptor devuelve HTTP 503 mediante `response.getWriter().write("Service Unavailable - Maintenance Mode")` con tipo de contenido `text/plain`.
  Esto rompe la homogeneidad del contrato REST que estandariza las respuestas de error en el formato JSON `ErrorResponse(status, message, timestamp)`.
* **Plan de Acción:**
  1. Configurar el interceptor para escribir una respuesta JSON estructurada con cabecera `Content-Type: application/json;charset=UTF-8`.
  2. Serializar la instancia de `GlobalExceptionHandler.ErrorResponse`.

---

## 3. Homogeneización de Utilidades de Fecha en `GastosVariosSection.jsx`

* **Severidad:** Baja
* **Componente Afectado:** `frontend/src/components/GastosVariosSection.jsx` (L10-29)
* **Descripción:**
  El componente define sus propios formateadores locales (`getLocalDatetimeLocal` y `formatDisplayDate`) repitiendo el literal `'America/Argentina/Buenos_Aires'` y utilizando `hour12: false` (el cual en algunas versiones de navegadores puede emitir "24:00" a medianoche en lugar de "00:00").
* **Plan de Acción:**
  1. Reemplazar las funciones ad-hoc por las utilidades canónicas y probadas de `frontend/src/utils/format.js`:
     - Utilizar `TIMEZONE_ARGENTINA`.
     - Utilizar `formatTimeArgentina` o `formatDate` configurados con `hourCycle: 'h23'`.

---

## 4. Tipado Estricto de Filas en Consultas JDBC (`queryForList`)

* **Severidad:** Media (Deuda técnica de Clean Architecture / SonarQube)
* **Componentes Afectados:**
  - `backend/src/main/java/com/centralizesys/service/UnifiedViewService.java`
  - `backend/src/main/java/com/centralizesys/service/BackupService.java`
  - `backend/src/main/java/com/centralizesys/service/ReportesService.java`
* **Descripción:**
  Persisten retornos en crudo de `Map<String, Object>` provenientes de `jdbcTemplate.queryForList(...)` hacia la lógica de negocio y las respuestas HTTP, violando la regla de arquitectura `GEMINI.md §4 (Strict typing, no magic values)`.
* **Plan de Acción:**
  1. Definir Java 21 Records inmutables específicos para las proyecciones SQL (análogo a `SystemAlertDTO` y `DashboardSummaryResponse`).
  2. Emplear `RowMapper` tipados o consultas jOOQ/JPA para garantizar verificación estática en tiempo de compilación.

---

## 5. Limpieza de `console.error` Heredados en el Frontend

* **Severidad:** Baja (Higiene de código)
* **Componentes Afectados:**
  - `frontend/src/services/api.js` (L24, L55)
  - Vistas y modales heredados (`SalesHistoryPage.jsx`, `InventarioPage.jsx`, etc.)
* **Descripción:**
  Persisten llamadas a `console.error` en código de cliente que deberían canalizarse a través de un servicio de telemetría o eliminarse conforme a `GEMINI.md §4`.
* **Plan de Acción:**
  1. Integrar una regla estricta de ESLint (`no-console: ["error", { allow: ["warn", "error"] }]` o descarte total en producción con Vite `drop_console`).

---

## 6. Código Muerto / Variables Sin Uso en `VentaPage.jsx` (Auditoría Hotfix V12)

* **Severidad:** Baja / Media (Higiene de código y confirmación funcional pendiente)
* **Componente Afectado:** `frontend/src/pages/VentaPage.jsx`
* **Descripción:**
  Durante la auditoría post-ejecución del Hotfix `V12` (`eslint .`), se identificaron declaraciones preexistentes sin uso o con dependencias incompletas dentro de `VentaPage.jsx` que quedaron fuera del alcance del hotfix:
  - `L206`: `'loading' is assigned a value but never used` (`no-unused-vars`)
  - `L303`: `React Hook useEffect has a missing dependency: 'location.pathname'` (`react-hooks/exhaustive-deps` warning)
  - `L737`: `'totalPaid' is assigned a value but never used` (`no-unused-vars`)
  - `L1027`: `'e' is defined but never used` (`no-unused-vars`)
  - `L1192`: `'handleSaldoAFavor' is assigned a value but never used` (`no-unused-vars`) — sugiere un refactor inconcluso o huérfano del flujo de saldo a favor; conforme a `GEMINI.md` (*Dead Code Audit*), requiere confirmación del dueño funcional antes de eliminarse.
* **Plan de Acción:**
  1. Confirmar con el dueño del producto si `handleSaldoAFavor` y `loading` corresponden a un flujo pendiente del EPIC o código obsoleto.
  2. Eliminar variables/handlers muertos y revisar la dependencia `location.pathname` en `L303`.
* **Estado:** **PENDIENTE (Post-Hotfix / EPIC).**

---

## 7. Deuda Preexistente de ESLint en Componentes Frontend No Modificados por Hotfix V12 (`LOW-02`)

* **Severidad:** Baja (Higiene de código / CI Lint Exit Code)
* **Componentes Afectados:**
  - `frontend/src/components/CheckoutChequeModal.jsx`: `L116` (`'isTotalValid'` `no-unused-vars`), `L35` (`exhaustive-deps` en `'cheques'`).
  - `frontend/src/components/MorningAlert.jsx`: `L1` (`'useState'` `no-unused-vars`).
  - `frontend/src/components/StockEntryModal.jsx`: `L27, L185, L207` (`showPayments`, `setShowPayments`, `handleAddPayment`, `removePayment` `no-unused-vars`).
  - `frontend/src/components/VariantConfirmationModal.jsx`: `L3:103` (`'onClose'` `no-unused-vars`).
  - `frontend/src/pages/BackupPage.jsx`: `L8` (`'backups'` `no-unused-vars`), `L35` (`exhaustive-deps` en `'fetchBackups'`).
  - `frontend/src/pages/ErrorBoundaryPage.jsx`: `L6` (`'navigate'` `no-unused-vars`).
  - `frontend/src/components/CobrarChequesModal.jsx` (`L45`) y `frontend/src/components/GastosVariosSection.jsx` (`L113`): warnings `react-hooks/exhaustive-deps` (`fetchInstallments`, `size`).
  - `frontend/src/utils/logger.js` (`L1`): directiva `/* eslint-disable no-console */` sin efecto (la regla `no-console` no está habilitada en `eslint.config.js`).
* **Descripción:**
  `npm --prefix frontend run lint` (`eslint .`) falla con exit code `1` por errores y warnings preexistentes en archivos no tocados por el Hotfix `V12`.
* **Plan de Acción:**
  1. Abordar todos los errores y warnings en un PR dedicado de limpieza (`chore/frontend-eslint-cleanup`) dentro del EPIC una vez resuelto el ítem `## 6` (`VentaPage.jsx`), dejando `eslint .` en `0 errors, 0 warnings`.
* **Estado:** **PENDIENTE (Post-Hotfix / EPIC).**

---

## 8. Inicialización en Frío de `schema.sql` / Ruta Dual Flyway y Validación Runtime de Zona Horaria en Contenedores

* **Severidad:** Media (Paridad Test/Dev vs. Producción y Consistencia Temporal)
* **Componentes Afectados:**
  - `backend/src/main/resources/schema.sql` vs. `backend/src/main/resources/db/migration/V1..V12`
  - `backend/src/main/resources/application.properties` (`spring.sql.init.mode=never`, `spring.flyway.*`, `validate-on-migrate=false`)
  - `backend/src/test/resources/application-test.properties` (`spring.sql.init.mode=always`, `spring.sql.init.separator=;;`)
  - `docker-compose-postgres-dev.yml` (`01-schema.sql`, `TZ`, `PGTZ`) y `docker-compose-prod.yml` (`TZ`, `PGTZ`)
  - `backend/src/main/java/com/centralizesys/CentralizeSysApplication.java` (`@PostConstruct` `TimeZone.setDefault`)
* **Descripción:**
  1. **Ruta Dual DDL (`schema.sql` vs. Flyway `V1..V12`):** Producción inicializa exclusivamente vía Flyway (`V1..V12`), mientras tests usan `schema.sql` (`separator=;;`) sobre `centralizesys_test` persistente y `docker-compose-postgres-dev.yml` monta `schema.sql` en `/docker-entrypoint-initdb.d/01-schema.sql` sin `flyway_schema_history`. Ya existe deriva (ej. semillas de `metodos_pago` en `V3__Update_Payment_Methods.sql` vs. `schema.sql`), y las ejecuciones repetidas sobre una base tibia enmascaran errores de arranque en frío.
  2. **Zona Horaria Runtime:** `TZ`/`PGTZ` (`America/Argentina/Buenos_Aires`) en Compose están verificados sólo por lectura. En Java, `TimeZone.setDefault(...)` corre en `@PostConstruct` (después de comenzar la inicialización del pool HikariCP), y los defaults anteriores a `V12` (`productos`, `clientes`, `auditoria`, `active_tokens`, `api_keys`) usan `DEFAULT CURRENT_TIMESTAMP` sobre columnas `TIMESTAMP WITHOUT TIME ZONE`.
* **Plan de Acción:**
  1. Unificar DDL bajo Flyway como única fuente de verdad (retirar montaje `01-schema.sql` en dev y el DDL de `schema.sql` en tests, ejecutando tests IT sobre contenedor PostgreSQL efímero con Testcontainers ya presente en `build.gradle.kts`, y auditar `data.sql`/IDs asumidos antes de habilitar `spring.flyway.validate-on-migrate=true`).
  2. Fijar `TimeZone.setDefault(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"))` al inicio de `CentralizeSysApplication.main(...)` antes de `SpringApplication.run(...)`, agregar `SET TIME ZONE 'America/Argentina/Buenos_Aires'` en la inicialización de conexiones JDBC, homologar los `DEFAULT CURRENT_TIMESTAMP` restantes a ART en una migración futura, y validar `SHOW TIMEZONE;` + `date` al arranque de los contenedores.
* **Estado:** **PENDIENTE (Post-Hotfix / EPIC).**

---

## 9. Verificación Automatizada de Backfill `es_cheque` en `V12` bajo Flyway (Opción 2 Reportes)

* **Severidad:** Baja / Media (Cobertura de migración Flyway sobre datos históricos)
* **Componentes Afectados:**
  - `backend/src/main/resources/db/migration/V12__Reportes_Precision_Timezones_And_Immutable_Ledger.sql` (`L155-171`)
  - `backend/src/test/resources/application-test.properties` (`spring.sql.init.mode=always` vía `schema.sql`)
  - `backend/src/test/java/com/centralizesys/repository/FlywayV12MigrationIntegrationTest.java` *(introducido en la rama EPIC)*
* **Descripción:**
  En `hotfix/reportes`, los tests de integración (`BaseIntegrationTest`) inicializan el esquema mediante `schema.sql` (`spring.sql.init.mode=always`), sin ejecutar el runner de Flyway ni una BD semilla previa a `V12`. Por lo tanto, los `UPDATE` históricos agregados a `V12` para la Opción 2 (`pagos_venta.es_cheque = TRUE` desde `alertas_cheques.pago_venta_id` y `pagos_deuda.es_cheque = TRUE` desde `alertas_cheques.pago_deuda_id` / `observaciones LIKE 'Cobro de cheque ID %'`) quedaron validados manualmente sobre la base Docker local `centralizesys` (`65` filas migradas en `pagos_venta`, `0` en `pagos_deuda`) y visualmente en `/reportes` (`TC-OPT2-01`), sin cobertura JUnit dedicada sobre Flyway real.
  Implementar un runner Flyway aislado por esquema dentro del hotfix duplicaría infraestructura que ya forma parte del trabajo de migraciones del EPIC (`FlywayV12MigrationIntegrationTest`) y de la unificación DDL del ítem `## 8`.
* **Plan de Acción:**
  1. Al unificar `V12` / `V13+` dentro del EPIC y habilitar el harness de Flyway real (`FlywayV12MigrationIntegrationTest`), sembrar filas pre-V12 con cheques cobrados (`VENTA` en `pagos_venta`, `DEUDA_FIADO` con `pago_deuda_id` y reversas previas con `observaciones LIKE 'Cobro de cheque ID %'`) y pagos directos en efectivo/seña.
  2. Ejecutar la migración real vía Flyway y afirmar en el IT que únicamente los pagos provenientes de cheques quedan con `es_cheque = TRUE`, preservando `es_cheque = FALSE` en cobros directos y cuotas de deuda no cheque.
* **Estado:** **PENDIENTE (Post-Hotfix / EPIC).**

---

## 10. Reset por Recarga Completa (`window.location.reload()`) en `VentaPage.handleNewSale()`

* **Severidad:** Baja (UX / Pérdida de toast de confirmación al crear pedido pendiente)
* **Componentes Afectados:** `frontend/src/pages/VentaPage.jsx` (`L837-840`, `L940-958`, `L1337-1363`), `frontend/src/services/receiptService.js` (`L47-59`), `backend/src/main/java/com/centralizesys/controller/VentaController.java` (`L53-58`)
* **Descripción:**
  Al guardar un pedido pendiente nuevo (`!editingPendingId`), `executeSaveAsPending` (`L837-839`) emite `toast.success("Pedido guardado como pendiente exitosamente.")` e invoca inmediatamente `handleNewSale()` (`L940-943`), que ejecuta `window.location.reload()`. La recarga completa del navegador destruye el árbol React y el contenedor de notificaciones antes de que el usuario pueda leer el toast, produciendo un destello blanco seguido de una pantalla `/ventas` vacía. *(El flujo de edición `PUT /ventas/{id}` en `L833-835` utiliza `navigate('/cobros-y-pedidos')` vía React Router, preservando el toast correctamente; Vitest/happy-dom no reproduce este corte al convertir `location.reload` en no-op.)*
* **Plan de Acción:**
  1. **Enfoque recomendado (homogeneizar con venta directa + impresión inmediata):** Capturar el ID devuelto por `POST /ventas/pendientes` (`ResponseEntity.status(CREATED).body(id)` en `VentaController.java:53-58`) y llamar `setLastSale({ id: res.data, ..., isPending: true })` igual que en ventas directas (`L773-784`).
     - `handlePrintReceipt()` (`L945-958`) ya delega en `printVentaOrDeudaReceipt()` (`receiptService.js:47-59`), el cual detecta `receipt.venta?.estado === 'PENDIENTE'` y emite automáticamente `generatePendingSaleReceipt(...)` (PDF de pedido/señas) en lugar de `generateReceipt(...)`.
     - En `.success-card` (`L1337-1363`), adaptar el título condicionalmente según `lastSale.isPending` (ej. `"¡Pedido Guardado!"` vs. `"¡Venta Exitosa!"`) para evitar confusión en usuarios mayores; evaluar con el cliente el trade-off de 1 clic extra (`✨ Nueva Venta`) frente a imprimir en el acto sin ir a `/cobros-y-pedidos`.
  2. **Reset sin recarga en `handleNewSale()`:** Reemplazar `window.location.reload()` dentro de `handleNewSale()` por un reset limpio en estado React (`clearCart()`, `setPayments([])`, `setClientName('')`, `setGlobalDiscount(0)`, `setGlobalSurcharge(0)`, filtros de búsqueda y limpieza de `localQtyValues`), seguido de una re-consulta silenciosa de catálogo y clientes para reflejar stock actualizado y clientes autocreados sin parpadeo blanco, cubriéndolo en `VentaPage` Vitest.
* **Estado:** **PENDIENTE (Post-Hotfix / EPIC).**

