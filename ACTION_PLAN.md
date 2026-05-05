# ACTION PLAN — Progetto ISW2 Milestone 1: Dataset di Defect-Proneness

> **Ultima modifica:** 2026-04-28
> **Sessione corrente:** 8
> **Progetto Apache analizzato:** ZooKeeper

> [!IMPORTANT]
> Ad ogni sessione, aggiornare anche il file **PROCESS_NOTES.md** che documenta
> le scelte tecniche e le motivazioni dietro ogni decisione architetturale.
> Tenere i due file (ACTION_PLAN + PROCESS_NOTES) coerenti tra loro.

---

## 🎯 Obiettivo del Progetto

Costruire una pipeline Java che produca un **dataset CSV** di defect-proneness a livello di classe Java
per il progetto Apache ZooKeeper. Ogni riga del dataset rappresenta una classe Java in una determinata release
e contiene: metriche statiche (LOC, complessità ciclomatica, ecc.), metriche dinamiche (churn, NR, NFix, ecc.),
conteggio code smell (PMD), e una label **buggy / not buggy** calcolata con la logica Proportion + SZZ.

---

## 📂 Struttura del Progetto

```
Progetto_ISW2/
├── pom.xml                         # Maven, Java 17
├── ACTION_PLAN.md                  # ← QUESTO FILE (leggere a inizio sessione)
├── PROCESS_NOTES.md                # Scelte tecniche e decisioni (aggiornare sempre!)
├── output/
│   └── dataset.csv                 # Output finale (non ancora generato)
└── src/
    └── main/
        ├── java/
        │   ├── app/
        │   │   └── MainApp.java            # Orchestratore pipeline (7 fasi)
        │   ├── bugginess/                  # ★ NUOVO — Fase 6
        │   │   ├── BugLinker.java          # SZZ: collega commit → ticket via messaggio
        │   │   ├── BugginessLabeler.java   # Orchestratore: indice buggy + label
        │   │   └── ProportionCalculator.java # Calcolo P e stima IV
        │   ├── config/
        │   │   └── Configuration.java      # Costanti globali
        │   ├── git/
        │   │   ├── GitManager.java         # Clone/Open repository
        │   │   ├── ReleaseMapper.java      # Mapping Release→Commit O(N+M)
        │   │   ├── GitFileExtractor.java   # TreeWalk in-memory (Fase 3)
        │   │   └── GitMetricsEnricher.java  # Metriche dinamiche (Fase 4)
        │   ├── jira/
        │   │   ├── BugTicket.java          # Record: key, AV, FV, openingDate
        │   │   ├── JiraClient.java         # Facade REST JIRA
        │   │   ├── JiraException.java      # Eccezione custom
        │   │   └── Release.java            # Record: id, name, releaseDate
        │   ├── metrics/
        │   │   ├── StaticMetricCalculator.java # LOC, WMC, NOM, NOF (Fase 3)
        │   │   └── SmellCalculator.java    # PMD 7 in-memory (Fase 5)
        │   ├── model/
        │   │   └── JavaClass.java          # Modello dati per riga dataset
        │   └── release/
        │       └── ReleaseSelector.java    # Seleziona primo 33%
        └── resources/
            └── logback.xml                # Configurazione logging (JGit→INFO)
```

---

## 📚 Progetti di Riferimento

### MantiMetrics
- **Repo:** [MantiMetrics](https://github.com/StitchMl/MantiMetrics)
- **Clone locale:** `~/.gemini/antigravity/brain/677fa913-cac7-49ed-a77f-f4b4b8e85451/scratch/MantiMetrics/`
- **Uso:** Reference architetturale per pipeline, metriche, labeling, export CSV.

### GaiaMeola_ISW2
- **Repo:** [GaiaMeola/Progetto_ISW2](https://github.com/GaiaMeola/Progetto_ISW2)
- **Clone locale:** `~/.gemini/antigravity/brain/677fa913-cac7-49ed-a77f-f4b4b8e85451/scratch/GaiaMeola_ISW2/`
- **Uso:** Reference per approccio JGit locale, mapping Release→Commit per data, Proportion, SZZ.

### Differenze architetturali chiave tra MantiMetrics e Progetto_ISW2

| Aspetto | MantiMetrics | Progetto_ISW2 (nostro) |
|---|---|---|
| **Accesso Git** | API GitHub REST (scarica zip per release) | **JGit locale** (clone completo `.git`) |
| **Navigazione release** | Tag GitHub come anchor | Tag Git locali + date JIRA per mapping release→commit |
| **Token** | Richiede GitHub token | Non necessario (clone anonimo + JIRA anonimo) |
| **Granularità** | Classe + Metodo | Solo **Classe** |
| **Configurazione** | YAML multi-progetto | Classe Java `Configuration.java` singolo progetto |
| **Labeling** | AV-first → fallback "Total" (idx=0) | Da implementare: **Proportion** per AV mancanti |

### Classi MantiMetrics utili come riferimento per fase

| Fase | Classi MantiMetrics di riferimento |
|---|---|
| Fase 2 (Git) | `git/ZipDownloader`, `git/GitService`, `git/GitHubRepositoryClient` |
| Fase 3 (Metriche statiche) | `parser/CodeParser`, `metrics/MetricsCalculator`, `metrics/ComplexityCalculator`, `metrics/CohesionCalculator`, `metrics/HalsteadCalculator` |
| Fase 4 (Metriche dinamiche) | `git/ReleaseCommitData`, `git/GitHubCommitRangeClient`, `analysis/DatasetRowEnricher`, `history/RowHistoryStore` |
| Fase 5 (Smell PMD) | `pmd/PmdAnalyzer` |
| Fase 6 (Bugginess) | `labeling/HistoricalBugLabelIndexBuilder`, `labeling/ReleaseTimeline` |
| Fase 7 (CSV) | `csv/CSVWriter`, `model/DatasetRow`, `model/ClassData`, `model/DatasetCsvFormatter` |

---

## ✅ Progresso per Fase

### FASE 1 — Recupero Release e Bug da JIRA ✅ COMPLETATA
- [x] `JiraClient.fetchReleasesWithDate()` — recupera versioni rilasciate con data, ordinate cronologicamente
- [x] `JiraClient.fetchResolvedBugTickets()` — recupera bug Closed/Resolved con resolution=Fixed, paginati
- [x] `Release` record (id, name, releaseDate)
- [x] `BugTicket` record (key, affectedVersions, fixVersion, openingDate)
- [x] `ReleaseSelector.selectFirstHalf()` — mantiene il primo 33% delle release
- [x] Testato e funzionante: produce lista release e lista bug corrette

### FASE 2 — Clone/Apertura Repository Git + Mapping ✅ COMPLETATA
- [x] `GitManager.openOrCloneRepository()` — clona se non esiste, apre se esiste
- [x] Repository ZooKeeper clonata con successo in `/Users/iacov/zookeeper`
- [x] Creato `logback.xml` per silenziare log DEBUG di JGit
- [x] `GitManager.mapReleasesToCommits()` — mapping per data (approccio GaiaMeola): per ogni release trova l'ultimo commit con data < releaseDate
- [x] Integrato in MainApp: stampa riepilogo con nome release → hash commit abbreviato
- [x] Documentato in PROCESS_NOTES.md la scelta "per data" vs "per nome tag"

### FASE 3 — Metriche Statiche ✅ COMPLETATA
- [x] Creare classe `model/JavaClass.java` — modello che rappresenta una classe Java in una release
- [x] **Calcolo Metriche centralizzato:** Istanza `StaticMetricCalculator`
- [x] **LOC (Size)**: conteggio basato su class range JavaParser o string split
- [x] **WMC (Complessità Ciclomatica)**: logica ispirata a MantiMetrics per estrarre McCabe da if, loops ecc.
- [x] **NOM e NOF**: estrazioni rapide di JavaParser su Metodi e Attributi come features di rinforzo ML
- [x] Rilevamento in memory `GitFileExtractor` con TreeWalk (saltando dir `/test/`).

### FASE 4 — Metriche Dinamiche (dalla storia Git) ✅ COMPLETATA (Refactored 2026-04-28)
- [x] **Churn** (LOC aggiunte + rimosse), **LOC_Added**, **LOC_Deleted**. Algoritmo "Commit-First".
- [x] **NR** (Number of Revisions) e **NAuth** (Autori distinti).
- [x] **NFix**: rilevamento bug-fix tramite Regex (`fix|bug|patch|issue|defect|error`) nei commit.
- [x] **Change Set Size (CSS_Total)**: conteggio cumulativo dei file modificati assieme.
- [x] **ND** e **NS**: directory e sottosistemi unici toccati dai commit (diffusione architetturale).
- [x] **EXP** e **SEXP**: esperienza globale e locale degli sviluppatori (pre-pass su tutta la storia).
- [x] **Recency**: giorni dall'ultimo commit alla release (intercetta last-minute changes).
- [x] **Age**: età del file espressa in settimane dalla creazione.
- [x] ~~WeightedAge, Max/Avg LOC, Max/Avg Churn, Max/Avg CSS~~: **Rimosse** per multicollinearità (vedi PROCESS_NOTES.md).

### FASE 5 — Code Smell via PMD ✅ COMPLETATA
- [x] Configurare PMD 7.3.0 in memoria (`SmellCalculator.java`)
- [x] Eseguire analisi PMD parallelamente alla Fase 3
- [x] Regole implementate: `design.xml`, `errorprone.xml`, `bestpractices.xml`
- [x] Contare violazioni per file e aggregare su `JavaClass.nSmells`

### FASE 6 — Etichettatura Bugginess (Proportion + SZZ) ✅ COMPLETATA
- [x] **SZZ semplificato** (`BugLinker.java`): scorre tutti i commit Git, cerca ID ticket (ZOOKEEPER-xxx) nei messaggi, raccoglie i file .java toccati per ticket
- [x] **Proportion (Total P)** (`ProportionCalculator.java`): calcola P = media((FV-IV)/(FV-OV)) su ticket con AV nota. Stima IV per ticket senza AV con formula IV = FV - (FV-OV)*P
- [x] **Indice bugginess** (`BugginessLabeler.java`): orchestratore che costruisce `Map<releaseName, Set<path>>` e applica la label `buggy=true` sulle JavaClass del dataset nell'intervallo [IV, FV)

### FASE 7 — Esportazione CSV ✅ COMPLETATA (Refactored 2026-04-28)
- [x] Header CSV con 20 feature + Release + ClassName + Buggy = 23 colonne totali
- [x] File `output/dataset.csv` scritto con OpenCSV (separatore `;`)
- [x] Colonne: `Release, ClassName, LOC, WMC, NOM, NOF, DIT, NR, NAuth, NFix, LOC_Added, LOC_Deleted, Churn, CSS_Total, ND, NS, EXP, SEXP, Recency, Age, NSmells, Buggy`

---

## 🏆 MILESTONE 2 — Classifier Accuracy

> **Obiettivo:** Confrontare l'accuratezza di 3 classificatori (RandomForest, NaiveBayes, IBk) sul dataset prodotto nella Milestone 1, utilizzando la tecnica di validazione **10 times 10-fold Cross Validation**, con tecniche di **Feature Selection** e **Balancing**.
> **Metriche di valutazione:** Precision, Recall, AUC, Kappa, NPofB20.
> **Output finale:** un CSV con i risultati di tutte le combinazioni e un report con grafici comparativi.

### FASE 8 — Conversione dataset CSV → ARFF ✅ COMPLETATA (2026-05-04)
- [x] Aggiunta dipendenza Weka 3.8.6 nel `pom.xml`
- [x] Creato `weka/ArffConverter.java`: legge il CSV, converte in ARFF
- [x] Rimossa colonna `ClassName` (stringa non-predittiva)
- [x] Colonna `Release` mantenuta come indice numerico (verrà rimossa nel training)
- [x] Attributo `Buggy` dichiarato come nominale `{Yes, No}`
- [x] Tutte le metriche come attributi `numeric`
- [x] Integrato in `MainApp.java` (Fase 8 della pipeline)
- [x] Output: `output/dataset.arff` — 5192 istanze, 21 attributi

### FASE 9 — 10 times 10-fold Cross Validation ✅ COMPLETATA (2026-05-04)
> **Tecnica richiesta dal PDF Falessi:** La 10x10-fold CV è una tecnica robusta per valutare modelli ML:
> - Si divide il dataset in 10 fold uguali (addestrando su 9 e testando sull'ultimo).
> - Si ripete questo processo per 10 volte, mescolando ogni volta il dataset con un seed diverso (per un totale di 100 iterazioni di training/test).

- [x] Implementare la logica di split 10x10-fold nel codice Java (usando Weka API)
- [x] Rimuovere l'attributo `Release` (non è predittivo) prima di passare i dati al classificatore
- [x] Per ogni fold, valutare i 3 classificatori:
  - [x] **Random Forest** (100 trees, seed=42)
  - [x] **Naive Bayes** (default)
  - [x] **IBk** (K=3)
- [x] Raccogliere le metriche per ogni fold: Precision, Recall, AUC, Kappa, NPofB20

### FASE 10 — Feature Selection ✅ COMPLETATA (2026-05-04)
> **Tecnica richiesta:** Applicare la Feature Selection **solo sul training set** (mai sul test!).
> Poi applicare la stessa trasformazione al test set.

- [x] Implementata **InfoGainAttributeEval + Ranker** (threshold 0.01) nel `CrossValidator.java`
- [x] La FS viene calcolata sul training fold e poi applicata identica al test fold (no data leakage)
- [x] Registrati i risultati con e senza Feature Selection per confronto
- [x] Output: 6 righe nel CSV (3 Baseline + 3 con InfoGain)

### FASE 11 — Balancing ✅ COMPLETATA (2026-05-04)
> **Tecnica richiesta:** Bilanciare il training set per gestire lo sbilanciamento delle classi.
> Il balancing va applicato **solo al training set**, mai al test set.

- [x] Implementato **SMOTE** (Synthetic Minority Oversampling) usando il filtro Weka (dipendenza `SMOTE:1.0.2`)
- [x] Implementato **Under-Sampling** (SpreadSubsample con distributionSpread=1.0)
- [x] Matrice completa: 6 config × 3 classificatori = **18 righe** nel CSV (`output/evaluation_results.csv`)
- [x] Safety check: SMOTE gracefully degrada se il fold ha troppo poche istanze minoritarie

### FASE 12 — Esportazione Risultati ✅ COMPLETATA (2026-05-04)
- [x] Esportare un CSV riassuntivo con le performance medie delle 18 configurazioni (`evaluation_results.csv`)
- [ ] Generare file CSV dettagliati con i risultati di ogni singolo fold (per analisi statistica) (Opzionale)

### FASE 13 — What-If Analysis (Milestone 3) ✅ COMPLETATA (2026-05-04)
> **Obiettivo:** Valutare quanti bug si prevengono rimuovendo i code smell.
- [x] Creare Dataset `B+` (solo classi con Smell > 0)
- [x] Creare Dataset `C` (solo classi con Smell = 0)
- [x] Creare Dataset `B` (clone di `B+` con Smell forzati a 0)
- [x] Addestrare il miglior classificatore (RandomForest+SMOTE) sul Dataset `A` intero
- [x] Prevedere i bug su `A`, `B+`, `B` e `C` e stampare i risultati in `whatif_results.csv`

### FASE 14 — Dataset Manipulation Analysis ✅ COMPLETATA (2026-05-05)
> **Obiettivo:** Generare la tabella di analisi descrittiva (medie e correlazioni di Spearman) come nella slide del paper.
- [x] Aggiunta dipendenza `commons-math3` per correlazione di Spearman
- [x] Creato `weka/FeatureAnalyzer.java` — Calcola Mean(A, B+, C) e ρ(NSmells, Defectiveness) per ogni feature
- [x] Output: `output/dataset_manipulation_stats.csv`

### FASE 15 — Stesura Report Finale ❌ DA FARE
- [ ] Scrivere report rispondendo alle domande del PDF:
  - Quale classificatore è più accurato degli altri?
  - Quale classificatore è migliore per una determinata metrica (es. NPofB20)?
  - Risultati della What-If analysis (Milestone 3)

---

## 🔧 Configurazione attuale (`Configuration.java`)

```java
PROJECT_NAME     = "ZOOKEEPER"
JIRA_URL         = "https://issues.apache.org/jira"
PERCENTAGE_TO_KEEP = 33
REPO_LOCAL_PATH  = "/Users/iacov/zookeeper"
REPO_URL         = "https://github.com/apache/zookeeper.git"
CSV_OUTPUT_PATH  = "output/dataset.csv"
```

---

## 🔧 Dipendenze Maven (`pom.xml`)

| Libreria | Versione | Uso |
|---|---|---|
| JGit | 6.10.0 | Analisi locale repository Git |
| JavaParser | 3.26.2 | Parsing AST per metriche statiche |
| PMD Java | 7.3.0 | Rilevazione code smell |
| Jackson Databind | 2.17.2 | Parsing JSON risposte JIRA |
| Apache HttpClient | 4.5.14 | Chiamate REST a JIRA |
| OpenCSV | 5.7.1 | Scrittura dataset CSV |
| Logback / SLF4J | 1.5.16 / 2.0.12 | Logging |
| JUnit 5 | 5.10.0 | Test |

---

## ⚠️ Problemi noti / Note tecniche

1. **Log JGit troppo verboso**: il livello di default è DEBUG, produce migliaia di righe di output. Soluzione: creare `logback.xml` con `<logger name="org.eclipse.jgit" level="INFO"/>`.
2. **Path nella Configuration sono hardcoded per macOS**: `/Users/iacov/zookeeper` è specifico per questa macchina.
3. **Il record `Release` non ha un campo indice**: la posizione nella lista ordinata funge da indice. Se serve un campo esplicito, bisognerà trasformare `Release` da record a classe.
4. **MantiMetrics usa le GitHub API, noi JGit**: ogni volta che consultiamo MantiMetrics per riferimento, dobbiamo tradurre concetti come "scarica zip di una release" → "fai un TreeWalk virtuale sul commit di quella release".

---

## 📋 Prossimi passi (priorità)

1. ~~**Implementare TreeWalk per classi Java**~~ ✅
2. ~~**Creare `model/JavaClass.java` e prime metriche**~~ ✅
3. ~~**Fase 4 (Metriche Dinamiche)**~~ ✅
4. ~~**Fase 5 (Code Smell)**~~ ✅
5. ~~**Fase 6 (Bugginess Labeling)**~~ ✅
6. ~~**Fase 7 (Esportazione CSV)**~~ ✅: Scritto `output/dataset.csv` tramite `OpenCSV`.

---

## 📝 Diario delle sessioni

### Sessione 1 (2026-04-15) — Setup iniziale
- Discusso architettura del progetto e pipeline a 7 fasi
- Confermata la necessità di clonare la repo ZooKeeper in locale
- Spiegata la differenza tra l'approccio MantiMetrics (API GitHub) e il nostro (JGit locale)

### Sessione 2 (2026-04-15) — Fase 2 iniziale
- Creato `git/GitManager.java` con logica clone-or-open via JGit
- Integrato in `MainApp.java` alla Fase 2
- Repository ZooKeeper clonata con successo in `/Users/iacov/zookeeper`
- Analizzato l'output di log JGit (tutto normale, solo molto verboso)

### Sessione 3 (2026-04-16) — Creazione Action Plan
- Creato questo file ACTION_PLAN.md come contesto persistente
- Analisi completa della struttura MantiMetrics come reference
- Mappatura classi MantiMetrics → fasi del nostro progetto

### Sessione 4 (2026-04-16) — Completamento Fase 2
- Clonato GaiaMeola_ISW2 come secondo riferimento
- Analizzato approccio di GaiaMeola: mapping per data con `findLastCommitBefore()`
- Implementato `GitManager.mapReleasesToCommits()` con approccio per data
- Creato `logback.xml` per silenziare log DEBUG
- Creato `PROCESS_NOTES.md` per documentare le scelte tecniche
- Fase 2 completata ✅

### Sessione 5 (2026-04-17) — Completamento Fase 6 e Estensioni
- Analisi comparativa dell'implementazione Fase 6 in MantiMetrics vs GaiaMeola_ISW2
- Creato package `bugginess/` con 3 classi: `BugLinker`, `ProportionCalculator`, `BugginessLabeler`
- Integrato in `MainApp.java` con passaggio di `allReleases` (timeline completa per Proportion)
- Compilazione verificata con successo (17 classi, BUILD SUCCESS)
- Migliorato Output Log della Console con colori ANSI e layout GUI-like
- Inserimento dell'Euristica Missing-Link e del temporale FixVersion Fallback per estendere SZZ base (+ recupero 300 ticket orfani)
- Fase 6 completata e arricchita ✅

### Sessione 6 (2026-04-17) — Completamento Fase 7 Finale
- Implementata la classe `csv/DatasetExporter.java` usando le librerie `com.opencsv`
- Appese 5192 righe con label `Buggy` mappata a *Yes/No* (all'estrema destra in favore di Weka)
- Messa in esecuzione la FASE 7 nel core `MainApp`
- Pipeline Mileston 1 COMPLETATA 🏆

### Sessione 7 (2026-04-20) — Rifinitura Dataset e Weka Compliance
- Analisi conformità PDF Milestone 1 di Falessi (tutto compliant ☑️).
- Aggiunte `LOC_Deleted`, `Max_LOC_Deleted`, `Avg_LOC_Deleted` per sforare la soglia protettiva di 20 feature totali per file (raggiungendo 21 features).
- Calibrazione esportazione CSV in `DatasetExporter.java` per l'apertura pulita su Excel/Numbers italiano senza rompere Weka.
- Espansa euristica Missing-Link in `BugLinker` da 2 a 4 giorni (agganciati 99 ticket orfani).
- Espansa Regex SZZ (`ISSUE-`, `BUG `) per scovare commit espliciti celati, scartando matematicamente `#123` per evitare catastrofici falsi positivi dalle Pull Request di GitHub.
- Yield Rate SZZ salito vertiginosamente al > 51.7%. Classi Buggy bilanciate al ~25,8%.

### Sessione 8 (2026-04-28) — Refactoring Feature Set per Abbattimento Multicollinearità
- Analisi approfondita del PDF "Milestone 1 - Dataset Creation" e del concetto di Commit Metrics vs Class Metrics
- Identificata forte multicollinearità tra metriche aggregate (Max/Avg) e metriche base
- **Eliminate 7 metriche derivate:** Max_LOC_Added, Max_LOC_Deleted, Max_Churn, Avg_Churn, Max_CSS, Avg_CSS, WeightedAge
- **Aggiunte 6 metriche pure e ortogonali:** ND (directory), NS (sottosistemi), EXP (esperienza globale), SEXP (esperienza locale), Recency (giorni all'ultimo commit), DIT (profondità ereditarietà)
- Implementato pre-pass efficiente per EXP/SEXP con un singolo RevWalk su tutta la storia del repository
- Feature set finale: **20 metriche** che misurano 4 dimensioni ortogonali (dimensione/complessità, volume modifiche, persone/competenza, tempismo/architettura)
- Documentate motivazioni complete in PROCESS_NOTES.md con riferimenti alla letteratura
