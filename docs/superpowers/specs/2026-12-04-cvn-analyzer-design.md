# Diseño: Analizador de CVN (FECYT) y detección de duplicados en Egreta

**Fecha:** 2026-12-04  
**Estado:** Borrador para revisión  
**Alcance:** Módulo integrado en Kraken (`Spring-egreta`)

---

## 1. Propósito y contexto

Herramienta interna de análisis previo a la carga en Pure/Egreta. Permite subir un Currículum Vítae Normalizado (CVN) del FECYT (`.pdf` con CVN-XML incrustado o `.xml` directo), extraer todos sus elementos curriculares, clasificarlos según la entidad destino en Pure (`ResearchOutput`, `Project`, `Activity`, `Prize`, `Award`, `StudentThesis`, o `ProfileOnly`) y detectar si podrían existir ya en Egreta.

Debe ejecutarse dentro de la red de la UAB (integrado en el backend Spring Boot de Kraken) para poder consultar las colecciones sincronizadas en MongoDB, la API REST de Pure (`egreta.uab.cat/ws/api/` y `egretat.uab.cat/ws/api/`) y, bajo demanda, el servidor local vLLM.

---

## 2. Arquitectura general

### 2.1 Ubicación en el proyecto
- **Backend Java**: nuevo paquete `com.example.demo.cvn` (siguiendo la convención de `com.example.demo.plannacional`), organizado en:
  - `controller/CvnController.java`
  - `extractor/CvnXmlExtractor.java`
  - `parser/CvnXmlParser.java`
  - `mapper/CvnPureMapper.java`
  - `duplicate/CvnDuplicateDetector.java`
  - `duplicate/CvnVllmVerifier.java`
  - `export/CvnExcelExporter.java`
  - `model/*` (DTOs y enums de dominio)
- **Frontend**: `src/main/webapp/cvn-analyzer.html` y `src/main/webapp/cvn-analyzer.js`, reutilizando `uab-theme.css` y `uab-brand.js`.

### 2.2 Flujo de datos
1. El usuario sube un fichero `.pdf` o `.xml` y selecciona entorno (`prod` / `test`) y si desea verificación en vivo contra Pure API (`livePureCheck`).
2. `CvnXmlExtractor` obtiene el CVN-XML crudo (desde adjuntos PDF, metadatos XMP o subida directa).
3. `CvnXmlParser` extrae el perfil del investigador y una lista normalizada de `CvnItem`.
4. `CvnPureMapper` asigna a cada `CvnItem` su `PureEntityType`, subtipo sugerido y justificación.
5. `CvnDuplicateDetector` resuelve al investigador en `Persons` (MongoDB) y busca candidatos duplicados en MongoDB y, cuando corresponde, en Pure REST API.
6. La interfaz muestra el análisis completo, permite filtrar/inspeccionar candidatos, lanzar verificación opcional con **vLLM** sobre ítems dudosos y exportar la selección a **JSON** o **Excel (.xlsx)**.

---

## 3. Extracción y parseo del CVN

### 3.1 `CvnXmlExtractor`
Acepta `byte[]` y nombre de fichero.
- Si es `.xml` (o empieza por `<?xml` / `<cvn` / `<CVN`), devuelve `ExtractionSource.DIRECT_XML`.
- Si es `.pdf`, abre el documento en memoria con Apache PDFBox (`Loader.loadPDF(bytes)`):
  1. **Adjuntos embebidos (`/EmbeddedFiles`)**: recorre `PDDocumentNameDictionary.getEmbeddedFiles()` y las anotaciones `PDAnnotationFileAttachment` de las páginas buscando entradas `.xml` o streams cuyo contenido sea XML de CVN (`EMBEDDED_FILE`).
  2. **Metadatos / XMP**: inspecciona `PDMetadata` del catálogo y streams personalizados asociados al catálogo por si el XML viene incrustado como metadato (`XMP_METADATA`).
- Si no encuentra XML válido, devuelve un resultado `NOT_FOUND` con información de diagnóstico (nombres de adjuntos encontrados, existencia de XMP) para que el controlador devuelva HTTP `422` y el usuario pueda depurar el formato o subir el `.xml` directamente.

### 3.2 `CvnXmlParser`
Parsea el XML mediante DOM/StAX estándar de Java (`DocumentBuilderFactory` con `disallow-doctype-decl=true` y entidades externas deshabilitadas para prevenir XXE).

Produce:
- `CvnProfile`: `fullName`, `firstName`, `lastName`, `orcid`, `currentAffiliation`, `currentRole`, `egretaPersonUuid` (rellenado en la fase de detección).
- `List<CvnItem>`: cada elemento contiene:
  - `itemId`: identificador estable dentro del análisis
  - `cvnSectionCode` y `cvnSectionName`: sección FECYT de origen (ej. `060.010.010.000` Publicaciones, `050.020.010.000` Proyectos I+D+i, etc.)
  - `title`: título del ítem
  - `authors`: lista de autores/participantes
  - `date` / `year`: fecha principal y año normalizado
  - `identifiers`: mapa con `doi`, `isbn`, `issn`, `handle`, `url`, `projectCode`
  - `organization` / `funder`: entidad de realización, organizadora o financiadora
  - `role`: rol o posición de firma
  - `amount`: cuantía si aplica (proyectos/ayudas)
  - `rawFields`: pares clave-valor originales para inspección en el desplegable de la UI

---

## 4. Mapeo a Pure y detección de duplicados

### 4.1 `CvnPureMapper`
Tabla de reglas declarativa que asigna `PureEntityType`, `suggestedSubtype`, `loadable` (`boolean`) y `mappingReason`:

| Bloque / Contenido CVN | `PureEntityType` | Subtipo sugerido / Notas |
|---|---|---|
| Artículos científicos, libros, capítulos, actas publicadas | `RESEARCH_OUTPUT` | `article`, `book`, `chapter`, `conference_contribution` según tipo de soporte |
| Proyectos I+D+i competitivos y contratos | `PROJECT` | Incluye referencia a posible `AWARD` asociado si hay financiación |
| Trabajos en congresos sin publicación, seminarios/docencia impartida, sociedades científicas, estancias | `ACTIVITY` | `conference`, `teaching`, `membership`, `visit` |
| Premios y distinciones | `PRIZE` | `prize` |
| Ayudas y becas obtenidas | `AWARD` | `grant_fellowship` (marcado como revisable por si corresponde a `PRIZE` o beca personal) |
| Dirección de tesis / TFMs | `STUDENT_THESIS` | `supervision` |
| Datos personales, formación académica reglada, idiomas, resumen libre | `PROFILE_ONLY` | `loadable = false`; se muestra en la vista como contexto/perfil |

### 4.2 `CvnDuplicateDetector`
1. **Resolución de persona**:
   - Busca en la colección `Persons` de MongoDB por `orcid` exacto (si el CVN lo incluye) o por nombre/apellidos normalizados (sin acentos, minúsculas).
2. **Búsqueda determinista en 2 capas**:
   - **Capa 1 — MongoDB** (colecciones ya sincronizadas en Kraken):
     - `RESEARCH_OUTPUT` → colección `Researchoutputs`: coincidencia exacta por `doi`, `isbn`/`issn` + título, o similitud de título normalizado + año.
     - `PROJECT` / `AWARD` → colecciones `Awards` y `Applications`: coincidencia por código/referencia del proyecto o similitud de título + fechas/financiador.
     - `ACTIVITY` → colección `Activities`: coincidencia por persona + título/evento + fecha.
     - `STUDENT_THESIS` → colección `StudentTheses`: coincidencia por título + año.
   - **Capa 2 — Pure REST API** (`https://egreta.uab.cat/ws/api/` para `prod` o `https://egretat.uab.cat/ws/api/` para `test`):
     - Se consulta automáticamente para entidades sin colección en MongoDB (p. ej. `prizes`, `projects`) cuando `livePureCheck=true` o cuando el usuario solicita verificación en vivo.
3. **Clasificación del estado de duplicado**:
   - `LIKELY_IN_EGRETA`: coincidencia exacta por identificador (`doi`, `projectCode`) o similitud de título `>= 0.90` con año coincidente.
   - `POSSIBLE_DUPLICATE`: similitud de título entre `0.70` y `0.89` o coincidencia parcial de evento/proyecto/año.
   - `NEW`: sin candidatos por encima del umbral.
   - `NOT_APPLICABLE`: para ítems `PROFILE_ONLY`.
   - Cada ítem guarda hasta 3 `DuplicateCandidate` (`uuid`, `title`, `pureType`, `year`, `matchScore`, `matchReasons`, `source`: `MONGODB` | `PURE_API`).

### 4.3 `CvnVllmVerifier` (bajo demanda)
Reutiliza la configuración de servidor vLLM existente en Kraken (`WebClient` hacia el endpoint local de vLLM).
- Solo se invoca cuando el usuario pulsa **"Verificar con vLLM"** en un ítem concreto.
- Envía un prompt acotado con los datos del `CvnItem` y los candidatos encontrados en Egreta, exigiendo respuesta JSON estructurada:
  - `verdict`: `SAME_ENTITY` | `DIFFERENT` | `UNCERTAIN`
  - `confidence`: `0.0` – `1.0`
  - `explanation`: explicación breve en español sobre por qué coinciden o difieren (ej. título traducido, mismo congreso en distinta forma).

---

## 5. API REST y UI

### 5.1 Endpoints (`CvnController`)
- `POST /api/cvn/analyze`
  - Parámetros: `file` (`MultipartFile`), `env` (`prod` | `test`, por defecto `prod`), `livePureCheck` (`boolean`, por defecto `false`).
  - Respuesta `200 OK`: `CvnAnalysisResponse` con `profile`, `extractionSource`, `summary` (conteos por `PureEntityType` y por `DuplicateStatus`), `warnings` (ej. si Pure API no respondió) y `items`.
  - Respuesta `422 Unprocessable Entity`: si el PDF no contiene CVN-XML, incluyendo lista de adjuntos/metadatos detectados.
- `POST /api/cvn/verify-duplicate`
  - Body JSON: `{ item: CvnItem, candidates: List<DuplicateCandidate> }`.
  - Respuesta `200 OK`: `VllmVerificationResult`. Si vLLM no está habilitado o falla, devuelve `UNCERTAIN` con `vllmUnavailable = true` (sin romper la UI).
- `POST /api/cvn/export`
  - Body JSON: `{ profile: CvnProfile, items: List<CvnAnalyzedItem> }`.
  - Respuesta `200 OK` (`application/vnd.openxmlformats-officedocument.spreadsheetml.sheet`): libro Excel generado con Apache POI con hoja de resumen y hoja de ítems seleccionados (sección CVN, tipo Pure, subtipo, título, año, identificadores, estado Egreta y UUID candidato).

### 5.2 Interfaz (`cvn-analyzer.html` + `cvn-analyzer.js`)
- **Zona de carga**: drag-and-drop para `.pdf` / `.xml`, selector de entorno (`prod` / `test`) y checkbox `Consultar también Pure API en vivo`.
- **Cabecera de investigador**: nombre, ORCID, badge indicando si el investigador existe en `Persons` (con su UUID) y fuente de extracción del XML.
- **Tarjetas KPI**: total de ítems, distribución por tipo Pure y conteo de `Nuevos` vs. `Posibles duplicados` vs. `Ya en Egreta`.
- **Filtros**: por `PureEntityType`, por `DuplicateStatus` y buscador de texto libre.
- **Tabla de resultados**:
  - Checkbox de selección por ítem (con "seleccionar todos los visibles / solo nuevos").
  - Columnas: Sección CVN, Tipo Pure (badge), Título / Metadatos clave, Año, Estado en Egreta (badge), Acciones.
  - Fila expandible con los `rawFields` del CVN, lista de candidatos de Egreta (`uuid`, `title`, `matchScore`, `matchReasons`, `source`) y botón **"Verificar con vLLM"** en ítems `POSSIBLE_DUPLICATE` / `LIKELY_IN_EGRETA`.
- **Barra de exportación**: **Exportar selección (Excel)** y **Exportar selección (JSON)**.

---

## 6. Manejo de errores y resiliencia

- **PDF sin XML incrustado**: error `422` informativo con diagnóstico; nunca lanza stacktraces crudos al cliente.
- **Timeouts o indisponibilidad de Pure API / vLLM**: degradación elegante con `warnings` en la respuesta y preservación del análisis determinista hecho contra MongoDB.
- **Seguridad XML**: parseo estrictamente protegido contra XXE y límite de tamaño de subida controlado por configuración de Spring.

---

## 7. Plan de pruebas

Tests unitarios en `src/test/java/com/example/demo/cvn/`:
1. `CvnXmlExtractorTest`: PDFs sintéticos creados en memoria con PDFBox probando extracción desde `/EmbeddedFiles`, desde `PDMetadata` XMP, XML directo y PDF sin XML (`NOT_FOUND`).
2. `CvnXmlParserTest`: parseo de un fixture CVN-XML representativo (perfil, publicaciones, congresos, proyectos, docencia, ayudas/premios) y rechazo de payloads XXE.
3. `CvnPureMapperTest`: validación de clasificación hacia cada `PureEntityType` y `PROFILE_ONLY`.
4. `CvnDuplicateDetectorTest`: matching por DOI, código de proyecto, similitud de título y umbrales (`NEW`, `POSSIBLE_DUPLICATE`, `LIKELY_IN_EGRETA`) con mocks de MongoDB / Pure API.
