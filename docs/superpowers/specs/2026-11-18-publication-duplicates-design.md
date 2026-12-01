# Disseny: Detector i Auditoria de Publicacions Duplicades (`Researchoutputs`)

**Data:** 2026-11-18  
**Estat:** Aprovat  
**Idioma de la interfície:** Català (`ca`)

## 1. Objectiu i Abast
Construir una eina dedicada per detectar, auditar, comparar costat a costat i exportar publicacions duplicades a la col·lecció `Researchoutputs` d'EGRETA/Pure, que integri:
1. Un motor de detecció en memòria d'alt rendiment (`PublicationDuplicateEngine`) amb emparellament per identificadors canònics, concordança exacta de títol+autor, similitud difusa mitjançant índex invers de tokens i regles anti-falsos positius.
2. Persistència de les decisions de revisió humana a MongoDB (`PublicationDuplicateDecisions`), amb selecció de la **Fitxa Mestra (`masterUuid`)**, classificació i observacions.
3. Un controlador REST (`/api/pure/duplicates/*`) amb mode síncron (amb memòria cau) per a filtres acotats i mode asíncron amb barra de progrés (`/job/start`, `/job/status`) per a consultes àmplies o escaneig complet del catàleg.
4. Una interfície dedicada (`src/main/webapp/publicacions-duplicades.html`) amb KPIs, filtres, vista de parelles, vista de clústeres, modal comparador Fitxa A ↔ Fitxa B, obertura de l'editor d'Egreta (`egreta-modal.js`) i exportació a Excel (`.xlsx` amb 2 fulles) i JSON.

---

## 2. Arquitectura Backend

### 2.1 Persistència de Decisions (`PublicationDuplicateDecision`)
- **Col·lecció MongoDB:** `PublicationDuplicateDecisions`
- **Model:** `com.example.demo.curation.model.PublicationDuplicateDecision`
  - `id`: Clau canònica d'aresta `min(leftUuid, rightUuid) + "|" + max(leftUuid, rightUuid)`.
  - `leftUuid`, `rightUuid`: UUIDs de les dues publicacions comparades.
  - `status`: `PENDING` | `CONFIRMED_DUPLICATE` | `FALSE_POSITIVE` | `LINKED_VERSION` | `RESOLVED`.
  - `masterUuid`: UUID de la fitxa escollida per prevaldre (mestra).
  - `observations`: notes del revisor.
  - `updatedAt`: marca temporal de darrera modificació.
- **Repositori:** `com.example.demo.curation.repository.PublicationDuplicateDecisionRepository`.

### 2.2 Perfil de Publicació (`PublicationDuplicateProfile`)
Record en memòria (`com.example.demo.curation.model.PublicationDuplicateProfile`) extret de la projecció lleugera de `Researchoutputs`:
- `uuid`, `pureId`
- `title`, `subTitle`, `combinedTitle` (unificats amb `PublicacionDocumentUtils.splitTitleAndSubtitle`), `normalizedTitle` (sense HTML, RTF, accents ni puntuació), `titleTokens`
- `year` (`submissionYear` amb fallback a `publicationDate.year` o `publicationStatuses[0].publicationDate.year`)
- `typeUri`, `typeLabel`, `typeDiscriminator`
- `workflowStep` (`workflow.step`)
- `normalizedDois`: DOIs normalitzats tant de `electronicVersions[].doi` com de `identifiers[]`
- `strongExternalIds`: identificadors forts (`scopus:2-s2.0-...`, `wos:...`, `pmid:...`); **mai** ISBN ni ISSN sols
- `internalAuthorUuids`: `contributors.person.uuid`
- `normalizedAuthorLastNames`: cognoms normalitzats de `contributors.name.lastName`
- `authorsDisplay`: cadena llegible per a la UI
- `journalUuid`, `journalTitle`, `issn`, `volume`, `pages`
- `hasAbstract`, `hasOpenAccessOrFile`, `managingOrgUuid`
- `completenessScore` (0–100 pts)

### 2.3 Motor de Detecció (`PublicationDuplicateEngine`)
1. **Heurística de Fitxa Mestra (`completenessScore` 0–100 pts):**
   - `workflowStep`: `validated` (+35), `approved` (+20), `forApproval` (+10)
   - Té almenys un DOI normalitzat (+20)
   - Té almenys un ID extern fort (+10)
   - Té autors interns UAB vinculats amb `person.uuid` (+15)
   - Té revista vinculada (`journalUuid`) (+10)
   - Té `abstract` no buit (+5)
   - Té versió electrònica / fitxer / OA / DDD (+5)
   *(En cas d'empat, preval el `pureId` més baix/antic o l'UUID lexicogràficament menor).*

2. **Pipeline de Detecció en 4 Nivells (sempre exigint mateix tipus):**
   - **Filtre transversal de tipus (`isSameType`):** Només es consideren duplicades les publicacions del mateix tipus (`type.uri` i `typeDiscriminator` coincidents). Obres amb tipologies diferents no s'emparellen en cap nivell.
   - **Pas 1 — `EXACT_IDENTIFIER` (`score = 1.00`):** Mateix DOI canònic o mateix ID extern fort (Scopus EID, WoS UT, PMID) i mateix tipus.
   - **Pas 2 — `EXACT_TITLE_AUTHOR` (`score = 0.98`):** Mateix tipus, títol+subtítol normalitzat idèntic (excloent títols genèrics curts sense concordança estricta), solapament d'autors (o sense autors en una fitxa i mateixa revista/any), finestra temporal $\le 2$ anys i sense DOIs contradictoris.
   - **Pas 3 — `FUZZY_METADATA` / `LINKED_VERSION` via índex invers de tokens:**
     - Índex invers amb filtre de prefix sobre els tokens més rars del títol.
     - **Filtres Anti-Falsos Positius:**
       1. *Partes numerades / sèries:* Si els títols difereixen en marcadors de part/volum (`Part I` vs `Part II`, `1` vs `2`, `Vol. I` vs `Vol. II`), es descarta.
       2. *Errates i rèpliques:* Si una fitxa conté `erratum`, `corrigendum`, `retraction`, `reply to` o `comment on` i l'altra no, es descarta.
       3. *Títols curts o genèrics:* Menys de 3 tokens significatius i menys de 4 tokens totals, o termes com `editorial`, `introduction`, `preface`, `book review`, `in memoriam` exigeixen concordança de revista/ISSN + any + pàgines + autors.
       4. *DOIs explícitament diferents:* Si tots dos registres del mateix tipus tenen DOIs diferents, no es marca com a `FUZZY_METADATA`; només s'accepta si `titleSim >= 0.92` i `authorSim >= 0.50`, classificant-lo com a **`LINKED_VERSION`**.
   - **Pas 4 — Clústeres Connexos i Top-N:**
     - Filtra els parells marcats com a `FALSE_POSITIVE` (tret que `includeIgnored=true`).
     - Conserva els `maxPairs` amb major puntuació.
     - Agrupa els parells actius en components connexos (`clusters`), ordenant els membres per `completenessScore` descendent i proposant la fitxa mestra del grup.

### 2.4 API REST (`PublicationDuplicatesController` a `/api/pure/duplicates`)
- `GET /api/pure/duplicates/pairs`: Filtres `desde`, `hasta`, `allYears`, `deptUuid`, `workflowStep`, `typeUri`, `threshold` (defecte `0.82`), `maxPairs` (defecte `2500`), `includeIgnored` (defecte `false`), `env` (`prod` consulta la BD `kraken`; `test` consulta `kraken_test`).
- `GET /api/pure/duplicates/job/start` i `GET /api/pure/duplicates/job/status`: Execució asíncrona en segon pla amb progrés `0..100%` (respectant `env` -> `kraken` / `kraken_test`).
- `POST /api/pure/duplicates/decision`: Desa/actualitza la decisió (`status`, `masterUuid`, `observations`) d'un parell.
- `DELETE /api/pure/duplicates/decision?edgeId=...`: Elimina la decisió per retornar el parell a `PENDING`.
- `GET /api/pure/duplicates/compare?leftUuid=...&rightUuid=...&env=...`: Retorna tots els camps detallats de totes dues fitxes de `Researchoutputs` de `kraken` (`prod`) o `kraken_test` (`test`) (incloent `previousUuids`) per a la comparació costat a costat.
- `POST /api/pure/duplicates/merge`: Fusiona una o més publicacions secundàries (`sourceUuids`) dins la fitxa mestra (`masterUuid`), combinant metadades faltants, desant els UUIDs absorbits a `previousUuids` (i `prettyUrlIdentifiers`) del mestre, sincronitzant opcionalment amb Egreta (`PUT` mestre i, només si té èxit, `DELETE` secundàries), actualitzant/eliminant a la col·lecció `Researchoutputs` de `kraken` o `kraken_test` segons `env`, i registrant `RESOLVED` a `PublicationDuplicateDecisions`.

---

## 3. Arquitectura Frontend (`src/main/webapp/publicacions-duplicades.html`)
- Segueix `uab-theme.css`, `uab-brand.js`, `config.js`, `egreta-modal.js`, Tailwind CSS i SheetJS (`xlsx`).
- **Funcionalitats:**
  - KPIs superiors dinàmics per categoria i estat de revisió.
  - Filtres de servidor (rang d'anys / tot el catàleg, departament via `/persons/departamentos`, workflow, llindar de similitud) i execució síncrona o per job amb barra de progrés.
  - Filtres instantanis en client (cercador, categoria, estat de revisió, toggle falsos positius, re-filtrat de llindar a l'alça).
  - Pestanya **Parelles detectades** (Fitxa A vs Fitxa B amb badge de mestra suggerida, accés a l'editor Egreta, botons ràpids d'estat i botó *Comparar A ↔ B*).
  - Pestanya **Grups / Clústeres** per agrupar duplicats múltiples.
  - **Modal Comparador A ↔ B** amb ressaltat de diferències, selector de fitxa mestra, estat i observacions.
  - **Exportació Excel (`.xlsx`)** amb dues fulles (`Parelles_Duplicades` i `Clusters_Agrupats`) i **Exportació JSON**.
  - Enllaços des de `publicacions-correccions.html`, `index_assesora.html` i `index.html`.
