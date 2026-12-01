# Pla d'Implementació: Detector i Auditoria de Publicacions Duplicades (`Researchoutputs`)

> **Per a execució:** Seguir el cicle TDD (test que falla -> codi mínim -> verd -> refactor) en totes les peces de lògica i controlador.

**Objectiu:** Implementar un sistema complet de detecció, auditoria, comparació A/B i exportació de publicacions duplicades sobre la col·lecció `Researchoutputs`.

**Arquitectura:** Motor en memòria `PublicationDuplicateEngine` amb índex invers de tokens i regles anti-falsos positius, persistència de decisions a `PublicationDuplicateDecisions`, API REST síncrona i asíncrona (`/api/pure/duplicates/*`) i interfície web dedicada (`publicacions-duplicades.html`).

**Tech Stack:** Java 17+, Spring Boot, Spring Data MongoDB, JUnit 5, Mockito, MockMvc, HTML5/JS/Tailwind CSS, SheetJS (`xlsx`).

**Spec:** [2026-11-18-publication-duplicates-design.md](file:///c:/Users/1000788/OneDrive%20-%20UAB/Documentos/GitHub/Spring-egreta/docs/superpowers/specs/2026-11-18-publication-duplicates-design.md)

---

## Global Constraints
- No modificar el comportament existent de `PublicacionCorrectionsService` ni `PublicationDeduplicationService`.
- Consultes sobre `Researchoutputs` sempre amb projecció de camps estrictament necessaris i cursor per lots (`batchSize(500)`).
- Interfície en català (`ca`), respectant `uab-theme.css`, `uab-brand.js`, `config.js` i `egreta-modal.js`.
- `strongExternalIds` **mai** ha d'incloure ISBN ni ISSN sols com a identificador de duplicat.

## Review Focus
- Publicacions amb DOI repartit entre `electronicVersions[].doi` i `identifiers[]` amb formats diferents (`https://doi.org/`, `doi:`, majúscules).
- Títols amb subtítol unit per `:` en una fitxa i separat a `subTitle.value` en una altra, o amb etiquetes HTML/RTF (`<sup>`, `\i`).
- Falsos positius típics: articles seriats (`Part I` vs `Part II`), fe d'errates (`Erratum to:`), i títols curts genèrics (`Editorial`, `Introduction`).
- Documents de `Researchoutputs` amb camps polimòrfics (`title.value` vs mapa d'idiomes `title.en_GB`, `publicationDate.year` vs `submissionYear`) o camps nuls/incomplets.
- Persistència i filtratge correcte de parells marcats com a `FALSE_POSITIVE` sense interferir en el re-càlcul ni en la construcció de clústeres.

---

### Tasca 1: Model de Persistència i Perfils
**Fitxers:**
- Crear: `src/main/java/com/example/demo/curation/model/PublicationDuplicateDecision.java`
- Crear: `src/main/java/com/example/demo/curation/repository/PublicationDuplicateDecisionRepository.java`
- Crear: `src/main/java/com/example/demo/curation/model/PublicationDuplicateProfile.java`

- [x] Crear `PublicationDuplicateDecision` amb `@Document(collection = "PublicationDuplicateDecisions")`, camps `id`, `leftUuid`, `rightUuid`, `status`, `masterUuid`, `observations`, `updatedAt` i `buildEdgeId(String uuid1, String uuid2)`.
- [x] Crear `PublicationDuplicateDecisionRepository extends MongoRepository<PublicationDuplicateDecision, String>`.
- [x] Crear el record `PublicationDuplicateProfile` amb tots els camps normalitzats i `completenessScore`.

### Tasca 2: Motor de Detecció (`PublicationDuplicateEngine`) amb TDD
**Fitxers:**
- Test: `src/test/java/com/example/demo/curation/service/PublicationDuplicateEngineTest.java`
- Crear: `src/main/java/com/example/demo/curation/service/PublicationDuplicateEngine.java`

- [x] **Step 1 (RED):** Escriure `PublicationDuplicateEngineTest` amb els casos de prova (DOI creuat, títol+subtítol partit i any ±1, difús HTML/RTF, rebuig `Part I`/`Part II`, rebuig `Erratum`, rebuig títols genèrics curts, classificació `LINKED_VERSION`, puntuació de fitxa mestra, construcció de clústeres, rebuig ISBN/ISSN i esquema polimòrfic).
- [x] **Step 2:** Executar `.\mvnw.cmd test -Dtest=PublicationDuplicateEngineTest` i verificar que falla per absència de la classe.
- [x] **Step 3 (GREEN):** Implementar `PublicationDuplicateEngine` (`buildProfile`, `findDuplicates`, índex invers de tokens, regles anti-falsos positius, càlcul de `completenessScore` i agrupació per clústeres).
- [x] **Step 4:** Executar `.\mvnw.cmd test -Dtest=PublicationDuplicateEngineTest` i verificar que tots els tests passen.

### Tasca 3: Controlador REST (`PublicationDuplicatesController`) amb TDD
**Fitxers:**
- Test: `src/test/java/com/example/demo/controller/PublicationDuplicatesControllerTest.java`
- Crear: `src/main/java/com/example/demo/controller/PublicationDuplicatesController.java`

- [x] **Step 1 (RED):** Escriure `PublicationDuplicatesControllerTest` amb `MockMvc` provant `/api/pure/duplicates/pairs`, `/api/pure/duplicates/decision` (`POST` i `DELETE`), `/api/pure/duplicates/compare` i `/api/pure/duplicates/job/start` + `/job/status`.
- [x] **Step 2:** Executar `.\mvnw.cmd test -Dtest=PublicationDuplicatesControllerTest` i verificar que falla.
- [x] **Step 3 (GREEN):** Implementar `PublicationDuplicatesController` amb projecció MongoDB, memòria cau TTL 5 min, gestor de jobs asíncrons, comparació detallada i persistència de decisions.
- [x] **Step 4:** Executar `.\mvnw.cmd test -Dtest=PublicationDuplicatesControllerTest` i verificar que passa.

### Tasca 4: Interfície Web (`publicacions-duplicades.html`)
**Fitxers:**
- Crear: `src/main/webapp/publicacions-duplicades.html`

- [x] Implementar capçalera, selector d'entorn Egreta, botons d'exportació Excel/JSON i KPIs superiors.
- [x] Implementar panell de filtres (rang d'anys / tot el catàleg, departament via `/persons/departamentos`, workflow, llindar de similitud, barra de progrés per a jobs asíncrons i filtres ràpids en client).
- [x] Implementar pestanya **Parelles detectades** (paginació, badges de categoria i motius, fitxa mestra 👑, enllaç modal a Egreta, botons ràpids de decisió) i pestanya **Grups / Clústeres**.
- [x] Implementar **Modal Comparador A ↔ B** amb ressaltat de diferències, selector de `masterUuid`, estat i observacions.
- [x] Implementar exportació Excel `.xlsx` amb 2 fulles (`Parelles_Duplicades` i `Clusters_Agrupats`) via SheetJS i exportació JSON.

### Tasca 5: Integració a Menús i Dashboard de Correccions
**Fitxers:**
- Modificar: `src/main/webapp/publicacions-correccions.html`
- Modificar: `src/main/webapp/index_assesora.html`
- Modificar: `src/main/webapp/index.html`

- [x] Afegir accés directe des de `publicacions-correccions.html` (targeta KPI de Duplicats i capçalera).
- [x] Afegir targetes d'accés directe a `index_assesora.html` i `index.html`.

### Tasca 6: Verificació Final
- [x] Executar `.\mvnw.cmd test "-Dtest=PublicationDuplicateEngineTest,PublicationDuplicatesControllerTest,PublicationDeduplicationServiceTest,SimilarityMatchingEngineTest"` i confirmar `BUILD SUCCESS` (33 tests, 0 failures, 0 errors).

### Tasca 7: Fusió de Publicacions (`POST /api/pure/duplicates/merge`) i `previousUuids`
- [x] Implementar `mergePublicationDocuments` a `PublicationDuplicateEngine` combinant metadades faltants i acumulant UUIDs absorbits a `previousUuids` (i `prettyUrlIdentifiers`).
- [x] Ampliar `EgretaApiService` (`DELETE /research-outputs/{uuid}` i camps addicionals al `PUT`) i implementar `POST /api/pure/duplicates/merge` a `PublicationDuplicatesController` amb salvaguarda `PUT` abans de `DELETE`.
- [x] Afegir acció **"Fusionar"**, casella de sincronització amb Egreta, fila `previousUuids` al comparador i secció 5 de metodologia a `publicacions-duplicades.html`.
