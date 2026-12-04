# mcs-wallet-diagnostics 0.4.0 — Java 21 · PostgreSQL · AWS EKS

> **Para Infraestructura MTC (23/11/2026):** ir primero a [Amazon Cognito — instrucciones de aprovisionamiento](#amazon-cognito--instrucciones-de-aprovisionamiento-qa-y-prd-23112026). Contiene recursos AWS, variables **exactas**, Secrets del Deployment, flujo M2M y datos que Infraestructura debe entregar a Desarrollo.

**Estado verificado el 23/11/2026:** `mvn -B -ntp -f mcs-wallet-diagnostics/pom.xml clean verify` = **BUILD SUCCESS**, Java 21, 25 tests contabilizados (20 OK, 5 omitidos de integración PostgreSQL); JAR generado. La integración Cognito del Lote 1 + hotfix 1.1 **no está homologada contra AWS ni activada**. Persisten validaciones E2E/infraestructura y base de datos real.

## Arquitectura criptográfica (sin cambio respecto a 0.2.0)

- El móvil retiene eventos saneados en **cola local cifrada**. El envío a Discord fue retirado en el trabajo de INJI Wallet, pero esa integración NO está cubierta por este ZIP.
- Obtiene la llave pública en `GET /api/v1/diagnostics/keys`, cifra el lote como JWE compacto (RSA-OAEP-256 / A256GCM, `typ=mcs-diag+jwe`, `kid`), firma el JSON cifrado con su clave ECDSA P-256 y llama `POST /api/v1/diagnostics/batches` sobre TLS.
- Encabezados: `X-MCS-Device-ID`, `X-MCS-Key-ID`, `X-MCS-Timestamp`, `X-MCS-Nonce`, `X-MCS-Signature`.
- Spring valida firma de dispositivo activo, timestamp y nonce; descifra JWE en memoria y valida lista blanca de eventos sin DNI, QR, tokens ni trazas libres.
- Responde HTTP 202 **después del COMMIT**. Reintento = nuevo nonce y firma, mismos `eventId`. Persistencia at least once con deduplicación global.
- JWT administrativo con scopes `diagnostics.admin` y `diagnostics.read` se conserva. El aprovisionamiento desde Wallet Provider aún NO está integrado.
- Las API son HTTP síncronas. **No hay integración SQS/Kafka/RabbitMQ en este servidor.** La cola existente es local a la app móvil; no inventar un broker AWS.

Más detalles del protocolo: `docs/wallet-jwe-contract.md` (revisado para PostgreSQL) y `docs/wallet-key-exchange.mmd`.

## Modelo PostgreSQL y millones de eventos

Migración `src/main/resources/db/migration/V1__initial.sql`, historial Flyway `wallet_diagnostics.flyway_schema_history`. Crear esquema por DBA antes de Flyway. Roles separados DDL y DML en producción.

| Tabla | Función | Escalado |
|---|---|---|
| `mcs_diag_device` | Claves públicas y revocación | Índice PK `(device_id,key_id)`, sin particiones |
| `mcs_diag_nonce` | Antirreplay de peticiones | PK y purga cada 24h; sin particiones inicialmente |
| `mcs_diag_event_registry` | Dedupe global permanente `(device_id,event_id)` | **16 particiones HASH por `device_id`**; la PK incluye clave de partición |
| `mcs_diag_event` | Eventos masivos y metadatos JSONB | RANGE mensual por `received_at` UTC; PK `(device_id,event_id,received_at)` |
| `mcs_diag_admin_audit` | Auditoría de administración | Tabla ordinaria, con índice temporal |

`PostgresDiagnosticsRepository.insertEvent()` primero reserva id/hash global en el registro por `ON CONFLICT DO NOTHING`, compara hash en duplicados y solo entonces inserta la fila particionada. Toda recepción está bajo una sola transacción `@Transactional` de `IngestionService.accept()`, incluyendo el nonce. **No separar esas operaciones en distintas transacciones.**

El hash registry no se elimina al borrar la partición histórica salvo decisión explícita que preserve la política de idempotencia. Crear particiones futuras mensualmente mediante `sql/maintenance/ensure_partitions.sql`; ya se precrean desde mes -1 a +18 al instalar. No hay partición DEFAULT: si la administración omite crear particiones la escritura falla, por eso monitorizar ventana futura.

`GET /api/v1/admin/events` mantiene `page`/`size` y `GET /api/v1/admin/summary` usa ventana temporal indexable. El endpoint de eventos no obliga filtros de fecha; **se recomienda agregar cursor y rango de fecha** tras medir volumen y acordar evolución de contrato, antes de grandes consultas históricas.

## Configuración AWS EKS

- `src/main/resources/application.yml` lee `MCS_DB_URL`, `MCS_DB_USERNAME`, `MCS_DB_PASSWORD`. TLS a RDS privado con `sslmode=verify-full&sslrootcert=/run/trust/rds/rds-global-bundle.pem`.
- Firma/JWE: `MCS_ENCRYPTION_KEYS_DIRECTORY`, `MCS_ENCRYPTION_ACTIVE_KID`; claves privadas PKCS#8 montadas desde Secret, nunca en Git.
- JWT administrativo: `MCS_ADMIN_JWT_ISSUER_URI`, `MCS_ADMIN_JWT_JWK_SET_URI`, `MCS_ADMIN_JWT_AUDIENCE`.
- Pool Hikari por pod 1–8 por defecto; opciones `MCS_DB_POOL_MAX_SIZE`/`MIN_IDLE`. El servicio es stateless.
- Java 21, Docker multi-stage construye JAR estable `target/mcs-wallet-diagnostics.jar`. Logs stdout a CloudWatch; `MCS_LOG_FILE` mantiene rotación local opcional por pod, sin almacenar cuerpos de diagnóstico.
- Manifiestos EKS: `k8s/deployment.yaml`, `service.yaml`, `serviceaccount.yaml`, `poddisruptionbudget.yaml`. Gateway Istio es **plantilla NO aplicable** hasta revisar rutas y host. Secret `mcs-wallet-diagnostics-config`, Secret `mcs-wallet-diagnostics-jwe`, ConfigMap `aws-rds-ca-bundle`.
- Mimoto/Verify participan en Istio; Certify no tenía sidecar en observación. No cambiar mTLS global ni asumir identidad de servicio en la lógica Java sin adaptación.

## Verificación / entrega

```bash
java -version
mvn -B -ntp clean verify
docker build -t mcs-wallet-diagnostics:0.4.0 .
```

**Pendiente:** pruebas PostgreSQL omitidas, CI institucional, Flyway contra PostgreSQL 16+, reintentos simultáneos, timeouts, índices/particiones, RDS/IAM/TLS, JWE móvil real, pruebas de seguridad, logging AWS, despliegue e integración E2E.

## 0.4.0 — Aprovisionamiento automático Provider

API interna `PUT/DELETE /api/v1/internal/devices/{deviceId}/keys/{keyId}` con JWT de servicio (scope `diagnostics.device.sync` y cliente permitido en `MCS_PROVIDER_SYNC_CLIENT_ID`), registro idempotente y tombstones PostgreSQL V2 para revocación irreversible. **No exponer en el gateway**. Contrato en `../mcs-wallet-provider/docs/INTEGRACION_DIAGNOSTICS_0.4.0.md`.


---

## Configuración para Infraestructura — diferencial MTC (17/11/2026)

**RC127 — arranque privado QA (si se incluye).** RC125 acreditó la persistencia JWE y JWKS local, no AWS. Mantener configuración real por ambiente y verificar Flyway, claves persistentes, issuer y ruta de salud. No asumir que `MCS_COGNITO_ENABLED=false` permite omitir las referencias obligatorias de Secrets/manifest; revisar los `secretKeyRef` existentes y configuración efectiva. No añade variables ni migraciones. No es condición para aprobar la semántica del catálogo A/B/E.

**Alcance:** solo indicar acciones de configuración que cambian frente al despliegue anterior. **No pedir a Infraestructura que vuelva a configurar variables ya operativas y sin cambios.** Esta sección es documentación de fuentes del 17/11/2026, no una comparación certificada contra el commit efectivamente desplegado; completar esa comparación usando Git antes de poner la etiqueta definitiva «nueva» o «modificada» en los servicios existentes.

**Clasificación:** `EXISTENTE` = conocida del despliegue previo (sin acción salvo variación real); `NUEVA MTC` = incorporada funcionalmente en la implementación reciente, pendiente de contrastar con el último commit desplegado; `CAMBIO DE USO` = misma variable o configuración pero distinta forma de suministrarla; `NUEVA INSTALACIÓN` = toda variable del microservicio nuevo. No confundir parámetros de construcción Docker con variables de ejecución.

**Estado:** servicio nuevo; todas las variables siguientes son `NUEVA INSTALACIÓN` para Infraestructura. Requiere configuración inicial completa de JWE, autenticación de servicios y base de datos.

| Variable | Valor predeterminado en fuentes | Acción inicial / alcance |
|---|---|---|
| `MCS_ADMIN_JWT_AUDIENCE` | `sin valor predeterminado` | Audience autorizada |
| `MCS_ADMIN_JWT_ISSUER_URI` | `sin valor predeterminado` | Issuer del servicio de identidad |
| `MCS_ADMIN_JWT_JWK_SET_URI` | `sin valor predeterminado` | JWKS verificado del emisor |
| `MCS_COGNITO_ENABLED` | `false` | **Nuevo**: activar `true` solo tras pruebas y despliegue QA |
| `MCS_COGNITO_ISSUER_URI` | vacío | **Nuevo**: issuer Cognito real del mismo User Pool de Provider |
| `MCS_COGNITO_ADMIN_CLIENT_IDS` | vacío | **Nuevo**: lista `client_id` autorizados a administración, separados por coma |
| `MCS_COGNITO_PROVIDER_CLIENT_ID` | vacío | **Nuevo**: client ID M2M de Provider→Diagnostics; igual a `MCS_PROVIDER_SYNC_CLIENT_ID` |
| `MCS_CLOCK_SKEW_SECONDS` | `300` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_DB_PASSWORD` | `sin valor predeterminado` | Secret |
| `MCS_DB_POOL_MAX_SIZE` | `8` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_DB_POOL_MIN_IDLE` | `1` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_DB_URL` | `sin valor predeterminado` | Secret: JDBC RDS con TLS validado |
| `MCS_DB_USERNAME` | `sin valor predeterminado` | Secret/usuario técnico |
| `MCS_ENCRYPTION_ACTIVE_KID` | `sin valor predeterminado` | Kid cuya clave privada existe en directorio montado |
| `MCS_ENCRYPTION_KEYS_DIRECTORY` | `sin valor predeterminado` | Directorio de llaves privadas JWE montado, nunca Git |
| `MCS_HTTP_MAX_CONNECTIONS` | `500` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_HTTP_MAX_THREADS` | `80` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_HTTP_PORT` | `8080` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_JDBC_QUERY_TIMEOUT` | `5s` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_LOG_FILE` | `sin valor predeterminado` | Opcional. Si se usa, volumen escribible con rotación; si no, stdout |
| `MCS_LOG_LEVEL` | `INFO` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_LOG_MAX_FILE_SIZE` | `10MB` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_LOG_MAX_HISTORY` | `7` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_LOG_TOTAL_SIZE_CAP` | `96MB` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_MAX_BODY_BYTES` | `131072` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_MAX_DECRYPTED_BYTES` | `65536` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_MAX_EVENTS_PER_BATCH` | `50` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_MAX_EVENT_AGE_DAYS` | `8` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_NONCE_CLEANUP_INTERVAL_MS` | `ver código / establecer si se requiere` | Conservar predeterminado salvo dimensionamiento/validación del ambiente |
| `MCS_PROVIDER_SYNC_CLIENT_ID` | `sin valor predeterminado (si se activa sincronización)` | Client ID permitido para canal privado Provider→Diagnostics |
| `SPRING_FLYWAY_ENABLED` | `true` | Deshabilitar en pod cuando la migración corra por Job DBA |

**Dependencias de puesta en servicio:** esquema PostgreSQL, migraciones DBA autorizadas, certificados y permisos de red/Secrets, luego smoke test. `SPRING_FLYWAY_ENABLED=false` en el Deployment EKS previsto requiere ejecutar migraciones previamente; el predeterminado de la aplicación es `true`.

**Criterio de activación:** no activar controles nuevos con valores de ejemplo. Los secretos y certificados se proporcionan por los mecanismos institucionales, no mediante el repositorio. Los flags nuevos desactivados conservan el flujo anterior mientras se ejecutan pruebas E2E.

**Verificación histórica antes de la entrega:** ejecutar `git diff <commit-actualmente-desplegado> HEAD -- .` dentro de este repositorio, revisar cambios de `application.*`, Dockerfile, Helm, `*.env` y referencias de variables en el código. Marcar como `EXISTENTE` cualquier nombre que ya estuviera operativo y no haya cambiado su interpretación.

---

### Inventario para Infraestructura — 01/12/2026, revisión RC121.1

**No es una autorización de despliegue de RC121 en producción.** Este inventario deriva de las fuentes RC121, no de una inspección del EKS/DB de AWS. Comparar la imagen/commit y el esquema efectivamente desplegados con el candidato autorizado. Mantener los secretos y configuraciones existentes; no reinicializar bases ni ejecutar DDL de laboratorio. Aplicar únicamente migraciones pendientes de la versión aprobada, con respaldo, revisión DBA y aceptación previa en QA.

#### Base de datos Diagnostics

RC121 no modifica Diagnostics ni agrega columnas/tablas. Verificar historial `wallet_diagnostics.flyway_schema_history` y aplicar solamente las migraciones faltantes de la versión aprobada en [src/main/resources/db/migration](src/main/resources/db/migration): V1 `mcs_diag_device`, `mcs_diag_nonce`, `mcs_diag_event_registry`, `mcs_diag_event` (incluidas sus particiones), `mcs_diag_admin_audit`; V2 `mcs_diag_device_tombstone`. Si es instalación nueva, DBA prepara esquema y permisos, luego Flyway; si ya existe, no recrear. Con `SPRING_FLYWAY_ENABLED=false`, ejecutar Job de migración DBA antes de iniciar la app.

```sql
SELECT to_regclass('wallet_diagnostics.flyway_schema_history') AS flyway_history;
SELECT table_name,column_name,data_type,is_nullable FROM information_schema.columns
WHERE table_schema='wallet_diagnostics' ORDER BY table_name,ordinal_position;
-- Solo si existe el historial:
SELECT installed_rank,version,description,checksum,success
FROM wallet_diagnostics.flyway_schema_history ORDER BY installed_rank;
```

No hay variables RC121 nuevas. Mantener configuración aprobada. Los tres nombres legacy `MCS_ADMIN_JWT_*` siguen referenciados en `application.yml` y en `k8s/deployment.yaml`; revisar el manifiesto y el arranque real antes de omitirlos, aun si Cognito está deshabilitado (no crear valores ficticios). No confundir dependencia del manifiesto Secret con validación runtime de JWT.

## Amazon Cognito — instrucciones de aprovisionamiento QA y PRD (23/11/2026)

### 1. Alcance de Diagnostics

`mcs-wallet-diagnostics` valida JWT OAuth2 para API de administración y sincronización privada de claves desde Provider. **Cognito es opcional**: `MCS_COGNITO_ENABLED=false` de forma predeterminada. La ingestión del móvil sigue autenticándose con firma ECDSA, JWE, nonce y claves enroladas; **no** convertirla en login Cognito. El flujo de autenticación del ciudadano RENIEC/SSOIUGO permanece ajeno a este cliente técnico.

**Contrato Cognito propuesto:** User Pool por ambiente y Resource Server con identificador exacto `mtc-wallet-diagnostics`; scopes `diagnostics.device.sync`, `diagnostics.read`, `diagnostics.admin`. Los scopes del token son `mtc-wallet-diagnostics/<nombre>`. El App Client M2M exclusivo Provider→Diagnostics solo debe poder solicitar `mtc-wallet-diagnostics/diagnostics.device.sync`, mediante grant **exclusivo** `client_credentials`. No mezclar ese cliente con clientes de portal o administración.

Infraestructura puede reutilizar un User Pool ya aprobado para ambos microservicios, siempre que pertenezcan al **mismo ambiente** y su emisor y scope coincidan. Revisar los parámetros efectivos del User Pool y la configuración desplegada antes de crear o cambiar recursos.

### 2. Variables EXACTAS de mcs-wallet-diagnostics

| Variable | Estado antes de activar | Valor/acción al activar Cognito en QA | Fuente de Kubernetes |
|---|---|---|---|
| `MCS_COGNITO_ENABLED` | `false` | `true` solo después de pruebas QA | **`k8s/deployment.yaml` tiene actualmente el literal `"false"`**: Infra debe cambiar el manifiesto renderizado/pipeline para QA |
| `MCS_COGNITO_ISSUER_URI` | Vacío o no utilizado si flag `false` | Issuer **exacto** del User Pool Cognito de QA, igual a Provider | `mcs-wallet-diagnostics-config` clave `cognito-issuer-uri` (`optional: true` en plantilla) |
| `MCS_COGNITO_ADMIN_CLIENT_IDS` | Vacío | Lista de App Client IDs permitidos para administración, separados por comas | `mcs-wallet-diagnostics-config` clave `cognito-admin-client-ids` |
| `MCS_COGNITO_PROVIDER_CLIENT_ID` | Vacío | **ID del M2M dedicado Provider→Diagnostics** | `mcs-wallet-diagnostics-config` clave `provider-sync-client-id` |
| `MCS_PROVIDER_SYNC_CLIENT_ID` | Vacío | **Mismo ID exacto** que `MCS_COGNITO_PROVIDER_CLIENT_ID` y `WALLET_DIAG_SYNC_CLIENT_ID` de Provider | `mcs-wallet-diagnostics-config` clave `provider-sync-client-id` |
| `MCS_ADMIN_JWT_ISSUER_URI` | Valor legacy obligatorio | **Conservar valor válido legacy durante la transición**; no dejar placeholder sin resolver | Secret `mcs-wallet-diagnostics-config` clave `jwt-issuer-uri` |
| `MCS_ADMIN_JWT_JWK_SET_URI` | Valor legacy obligatorio | **Conservar valor válido legacy durante la transición**; no confundir con token URL | Secret `mcs-wallet-diagnostics-config` clave `jwt-jwk-set-uri` |
| `MCS_ADMIN_JWT_AUDIENCE` | Valor legacy obligatorio | **Conservar valor válido legacy durante la transición**, no inventar `aud` para el token M2M | Secret `mcs-wallet-diagnostics-config` clave `jwt-audience` |

El decoder Cognito, cuando el flag está activo, valida `iss`, firma del JWKS, vigencia, `token_use=access` y presencia de `client_id`; los controladores y reglas de Spring Security exigen `client_id` permitido y scopes para administración/sync. El **M2M Client Credentials no debe depender de un `aud` inventado**: el perfil de validación de Cognito del lote no exige `aud` para M2M; el perfil legacy sigue conservando la configuración anterior de audiencia. Esta decisión **debe verificarse** mediante tokens reales saneados y pruebas negativas antes de activar QA.

**No añadir client secrets M2M en Diagnostics.** Diagnostics no obtiene tokens; **valida** los tokens que Provider presenta. El secreto de Client Credentials solo reside en Provider/Secrets Manager. Las claves privadas JWE (`MCS_ENCRYPTION_KEYS_DIRECTORY`, `MCS_ENCRYPTION_ACTIVE_KID`) también son independientes de Cognito y **no** deben modificarse ni exponerse.

### 3. Manifiestos K8s, recursos AWS y controles de red

1. Revisar `k8s/deployment.yaml`: `MCS_COGNITO_ENABLED` está configurado explícitamente como `"false"`; **aprovisionar Cognito por sí solo no activa el servicio**. El cambio a `true` deberá venir de la plantilla/overlay QA aprobada. En PRD conservar `false` hasta homologación.
2. Materializar el Secret `mcs-wallet-diagnostics-config` con claves `cognito-issuer-uri`, `cognito-admin-client-ids`, `provider-sync-client-id` y conservar las claves ya requeridas de JWT legacy y PostgreSQL. En la plantilla las tres claves Cognito son **opcionales** para permitir instalación con el flag apagado.
3. Entregar el **issuer** real del User Pool y el dominio/token endpoint a Provider, no a la aplicación móvil. Formato habitual `https://cognito-idp.<REGION>.amazonaws.com/<POOL_ID>`; JWKS `issuer + /.well-known/jwks.json`. No confundir el dominio `/oauth2/token` con el issuer del User Pool. Informar si AWS proporciona un formato de issuer diferente.
4. Configurar Resource Server Cognito `mtc-wallet-diagnostics`, scopes `diagnostics.device.sync`, `diagnostics.read`, `diagnostics.admin` y asociarlos únicamente a App Clients autorizados. Separar M2M de login/gestión administrativa.
5. Restringir **red privada e Istio**: `PUT/DELETE /api/v1/internal/devices/{deviceId}/keys/{keyId}` no deben exponerse en gateway público, y el client ID M2M debe ser el único autorizado. Conservar firma ECDSA, JWE y controles antirreplay del canal móvil.
6. Asegurar egress DNS/TLS/JWKS del pod a Cognito, y logs de denegación sin exponer JWT, PII, client secrets ni payloads. Mantener DB/Flyway/JWE/RDS TLS como ya estén aprobados.

### 4. Valores a devolver a Desarrollo (sin secretos)

| Información | Requerimiento exacto por ambiente |
|---|---|
| User Pool | Cuenta AWS/alias, región, User Pool ID, issuer literal, OIDC discovery, JWKS y dominio/token endpoint |
| Resource Server | Identifier `mtc-wallet-diagnostics`, scopes efectivos con prefijo (nombre completo) |
| Client IDs | IDs y grant/scopes autorizados de clientes administrativos; **ID M2M** que Provider usará y Diagnostics validará |
| Secrets / deployment | ARN/nombre de secretos, referencia EKS a `mcs-wallet-diagnostics-config`, namespace, overlays/ConfigMaps e IAM aplicables |
| Seguridad/red | Confirmación de mTLS hacia Provider, endpoint privado Diagnostics y denegación pública de `/api/v1/internal/**`; rutas de egress a issuer y JWKS |
| Claims/issuer | JSON **saneado y ficticio** del layout de claims QA esperado (`iss`, `token_use`, `client_id`, `scope`, expiración), y versión/formato de issuer; **sin token firmado** |
| Identidad portal | Definición de MFA y federación, callback URLs, rol/entidad/claims, o constancia de que no está incluido en este lote |

El valor `MCS_COGNITO_PROVIDER_CLIENT_ID` y `MCS_PROVIDER_SYNC_CLIENT_ID` debe ser **idéntico** a `WALLET_DIAG_SYNC_CLIENT_ID` de Provider. Esa triple igualdad es condición de integración.

### 5. Secuencia QA de activación y pruebas negativas

1. Mantener `MCS_COGNITO_ENABLED=false`, compilar y verificar Diagnostics; conservar configuración actual y rollback.
2. Infraestructura configura el User Pool/Resource Server/App Clients y Secret `mcs-wallet-diagnostics-config`, redes y manifiesto QA. Desarrollo valida los valores entregados y habilita `MCS_COGNITO_ENABLED=true` en overlay QA.
3. Probar `401` para ID token, JWT expirado, otro issuer, firma inválida; `403` para client ID incorrecto o scope insuficiente; `2xx` únicamente con scope+cliente correctos.
4. Probar endpoints administrativos con `mtc-wallet-diagnostics/diagnostics.read` y `.../diagnostics.admin` más cliente autorizado. Probar endpoint privado con **scope M2M exacto** y **client ID dedicado**, y denegar un token de administración aunque tenga privilegios elevados si no es el M2M.
5. Tras aprobación, habilitar `WALLET_DIAG_SYNC_ENABLED=true` en **Provider** (no existe ese flag en Diagnostics) para probar provisionamiento/revocación, idempotencia, tombstones, reintentos y PostgreSQL real.
6. Para PRD, exigir User Pool/configuración y secretos independientes, pruebas E2E, métricas, rollback y aprobación institucional. No afirmar homologación por solo `BUILD SUCCESS`.

**Ajustes de código que pueden depender de Infraestructura:** formato real del issuer (el `CognitoJwtConfig` actual valida el patrón clásico `cognito-idp...`), claims efectivos de access token, decisiones de audiencia para usuarios, diseño de roles/entidad para portal y pruebas de seguridad con infraestructura QA. No cambiar estos contratos a ciegas sin los datos solicitados.

Documentación AWS: [User Pools y scopes](https://docs.aws.amazon.com/cognito/latest/developerguide/cognito-user-pools-define-resource-servers.html), [Endpoints OIDC](https://docs.aws.amazon.com/cognito/latest/developerguide/federation-endpoints.html), [Validación JWT](https://docs.aws.amazon.com/cognito/latest/developerguide/amazon-cognito-user-pools-using-tokens-verifying-a-jwt.html).

### Infraestructura — RC149: identidad de artefacto y publicación candidata

Versión declarada en las fuentes: **0.4.0**. Rama candidata propuesta `release/rc149`; no constituye autorización de despliegue. No se incrementa la versión en esta preparación; identificar cada artefacto por SHA de commit y digest, no reutilizar una etiqueta mutable. No existe AWS QA; los apartados históricos se interpretan exclusivamente como antecedentes de laboratorio. Para AWS Producción, `MTC_DEPLOYMENT_PROFILE=PRD` (obligatorio para los servicios Spring y el entrypoint de Gobernanza; no es variable de compilación de Wallet).

Propiedades efectivas obligatorias al arrancar en modo institucional (valor explícito `true`; usar el mapeo de entorno descrito en este README/application.yml): `mcs.diagnostics.cognito.enabled`.

Compilar desde el checkout limpio de este componente en CI autorizado. `APPROVED_COMMIT` debe contener el SHA completo del manifiesto aprobado (no se configura como identidad de runtime). La salida debe ser nueva; verificar la ruta efectiva del artefacto y mantener parámetros de firma y dependencias aprobados.

```bash
python3 tools/mtc_build.py --release RC149 \
  --expected-revision "$APPROVED_COMMIT" \
  --artifact "target/mcs-wallet-diagnostics.jar" -- mvn -B -DskipTests package
```

Verificar `MTC_BUILD_IDENTITY` cuando corresponda, estado COMMITTED, versión, revisión y digest. No publicar artefactos sin verificación; un PASS de identidad no equivale a salud de dependencias ni aceptación funcional. No crear nuevas etiquetas Git ni ejecutar estos comandos por el solo hecho de publicar una rama candidata.

Configurar `MCS_COGNITO_ENABLED=true` (propiedad efectiva `mcs.diagnostics.cognito.enabled=true`, valor por defecto false; obligatorio con perfil institucional RC149). No sustituir por variables JWT legacy para eludir la política de arranque. Conservar issuer, scopes, allowlists y secretos aprobados descritos arriba. Usar `Dockerfile.release` con `target/mcs-wallet-diagnostics.jar` ya verificado; no recompilar con el Dockerfile histórico. No hay nueva migración o tabla por RC148. Esta política de arranque exige verificar la configuración real antes de desplegar.

### Infraestructura — RC149: entrega de ejecutable fuera de Git

`release/rc149` contiene fuentes, no los JAR ejecutables de esta entrega. Versión `0.4.0`. Obtener el binario aprobado por canal institucional de artefactos o compilarlo desde checkout limpio de la revisión autorizada con JDK 21 y Maven, usando el wrapper de identidad. El JAR precompilado fuera de Git identifica el commit de fuentes `c61d0a5c09d6fd1ff1b2fa278a215dd192d0bda2`, ancestro de la revisión documental final; no es el SHA del commit documental. Los cambios posteriores a esa compilación son exclusivamente de documentación. No usar un JAR de otra revisión funcional. Verificar SHA-256 y tamaño en `docs/RC149_ARTIFACT.json`; el archivo no contiene el binario. Si se recompila el commit final, generar un nuevo manifiesto y verificar su identidad y hash (pueden diferir).

Ruta local requerida: `target/mcs-wallet-diagnostics.jar`. Contexto raíz, `docker build -f Dockerfile.release .`; usar Dockerfile.release.dockerignore. No descargar el JAR desde Git ni usar LFS. No incluir target completo. Para compilar en CI, definir `APPROVED_COMMIT` como SHA del checkout aprobado (no es una variable de runtime):

```bash
python3 tools/mtc_build.py --release RC149 --expected-revision "$APPROVED_COMMIT" --artifact "target/mcs-wallet-diagnostics.jar" -- mvn -B -DskipTests package
```

Mantener los prerrequisitos, perfiles, flags y controles de producción anteriores; esta corrección no autoriza despliegue ni habilitación mDL.
