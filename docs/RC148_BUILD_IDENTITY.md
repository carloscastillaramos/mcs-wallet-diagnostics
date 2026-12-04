# RC148 — Identidad del artefacto y política institucional (candidato)

Desde la raíz de este repositorio, después de consolidación/commit autorizado y checkout limpio:




En AWS configurar explícitamente `MTC_DEPLOYMENT_PROFILE=QA` o `PRD`. El inicializador verifica la identidad y los flags antes de crear beans. El log PASS solo acredita la política de arranque, no disponibilidad de dependencias ni aceptación E2E. Flags requeridos (propiedades efectivas Spring, algunos mapeados desde variables de entorno por application.yml):

- `mcs.diagnostics.cognito.enabled` = true

Exclusivos LAB (ausentes o false):

Opcionales, reportados sin exigir activación:

No activar LAB en AWS; no habilita mDL/mDOC institucional ni Firebase. Los secretos, endpoints y certificados quedan bajo las validaciones existentes de cada servicio. Los perfiles QA/PRD deben conservar sus configuraciones reales.

## Contrato de build institucional

Sustituir el paso de compilación del pipeline por una única invocación desde la raíz del checkout limpio. No ejecutar el wrapper como paso separado ni proporcionar revisión vía variable de despliegue.

```bash
python3 tools/mtc_build.py --release RC148 \
  --expected-revision "$APPROVED_COMMIT" \
  --artifact "target/mcs-wallet-diagnostics.jar" -- mvn -B -DskipTests package
```

APPROVED_COMMIT debe proceder del manifiesto aprobado (SHA completo). Ajustar la ruta de artefacto al nombre real; debe ser una salida nueva dentro del checkout. No publicar si el wrapper falla. El wrapper incorpora identidad, ejecuta el build y verifica el artefacto. Los builds sin wrapper no constituyen entregas institucionales. Mantener configuración de firma, dependencias y parámetros aprobados; el APK requiere apksigner en PATH. La verificación de firma no identifica por sí sola al firmante institucional: cotejar certificado aprobado en CI. Para imágenes, registrar digest y extraer el JAR/árbol del contenedor para comprobar correspondencia. No usar tags como prueba.

El Dockerfile histórico recompila internamente. Para la entrega estampada utilizar Dockerfile.release con el JAR ya verificado; no usar el Dockerfile histórico para publicar RC148.
