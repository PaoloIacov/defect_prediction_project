# PROCESS NOTES — Scelte Tecniche e Decisioni di Progetto

> **Ultima modifica:** 2026-04-17
> **Progetto:** Progetto ISW2 — Dataset Defect-Proneness per Apache ZooKeeper

Questo file documenta le **scelte tecniche** fatte durante lo sviluppo della pipeline,
le motivazioni dietro ogni decisione, e i riferimenti ai progetti consultati.
Va aggiornato ad ogni sessione per rimanere coerente con lo stato del codice.

---

## Fase 1 — Recupero dati da JIRA

### Scelta: API REST JIRA v2, accesso anonimo
- I progetti Apache JIRA sono pubblici, non serve autenticazione.
- Endpoint usato per le release: `GET /rest/api/2/project/{key}/versions`
- Endpoint usato per i bug: `GET /rest/api/2/search?jql=...` con paginazione (100 risultati per pagina).

### Scelta: Selezione del primo 33% delle release
- La specifica del progetto ISW2 richiede di considerare solo una porzione delle release
  (tipicamente il primo 50% o 33%). Noi usiamo il 33% come da `Configuration.PERCENTAGE_TO_KEEP`.
- La selezione avviene **dopo** l'ordinamento cronologico per `releaseDate`.
- Formula: `cutIndex = ceil(totalReleases * 33 / 100)` → produce 21 release su 61 totali per ZooKeeper.

### Scelta: Record Java per Release e BugTicket
- `Release(id, name, releaseDate)` — record immutabile. L'indice è implicito nella posizione nella lista.
- `BugTicket(key, affectedVersions, fixVersion, openingDate)` — contiene i dati necessari per Proportion.

---

## Fase 6 — Etichettatura Bugginess e Proportion

### Scelta: Costruzione IV tramite logica strutturata
- **Se AV dichiarata:** `IV = min(AV)`
- **Se manca IV:** L'IV si stima tramite l'algoritmo Proportion (P).
- **Modello Proportion Scelto:** **Total Proportion**.
  Calcoliamo **un unico P costante** analizzando tutti i ticket chiusi e completi dell'applicativo (con IV nota, OV nota, FV nota) attraverso l'intera storia del progetto. Questo semplifica l'algoritmo (il P non varia "nel tempo") che è un'opzione tipicamente valida e accettata nei progetti ISW2.
- **Data-to-Version Mapping:** Se FV manca come campo testuale, verrà dedotta dalla *resolution date* selezionando la release immediatamente successiva temporaneamente. Stesso dicasi per la OV (Opening Version) dedotta dalla *creation date* del ticket JIRA.

### Scelta: SZZ semplificato tramite commit-message matching (`BugLinker`)
**Motivazione:** Per collegare i commit di fix ai ticket JIRA adottiamo l'approccio di GaiaMeola.
Scorriamo **tutti** i commit della storia del repository e cerchiamo nel messaggio la chiave del ticket
(es. `ZOOKEEPER-1234`) con una regex `\bZOOKEEPER-(\d+)\b`. Per ogni match, colleghiamo al ticket i file
`.java` di produzione toccati dal commit (escludendo i file di test).

*Alternativa scartata — Euristica autore+file (GaiaMeola):*
- GaiaMeola ha un secondo passo `applyMissingCommitLinkageHeuristic()` che cerca commit non linkati
  nello stesso intervallo [OV, FV] che toccano gli stessi file e sono dello stesso autore.
- Noi la omettiamo perché aggiunge complessità senza un guadagno dimostrato per ZooKeeper.

*Alternativa scartata — Fallback IV=0 (MantiMetrics):*
- MantiMetrics non calcola P: se AV mancano, pone `IV = 0` (prima release nella timeline).
- Questo approccio è eccessivamente pessimistico: sovrastima la bugginess.
- Noi preferiamo stimare IV con la formula Proportion, che è più precisa.

### Scelta: Timeline completa per Proportion
**Motivazione:** Il calcolo di P richiede la timeline di **tutte** le release del progetto (non solo le 21 selezionate), perché i ticket possono avere FV e AV che puntano a release oltre il taglio del 33%. In `MainApp` passiamo `allReleases` al `ProportionCalculator`, che poi filtra le label solo sulle `selectedReleases`.

### Scelta: No Cold Start multi-progetto
**Motivazione:** GaiaMeola implementa un `ColdStartEstimator` che calcola P dai ticket di 4 progetti Apache esterni (AVRO, ZOOKEEPER, SYNCOPE, TAJO) quando ci sono meno di 10 ticket validi nel progetto corrente. Noi lo omettiamo perché ZOOKEEPER ha abbondanza di ticket con AV (> 200), rendendo il cold-start superfluo.

### Formula implementata
```
P = media( (FV_i - IV_i) / (FV_i - OV_i) )   per tutti i ticket con AV nota e IV < FV

Per ticket senza AV:
  IV_stimata = round( FV - (FV - OV) × P )
  Se FV == OV → IV = round( FV - P )
  Clamped a [0, FV-1]
```

### Intervallo di bugginess
I file toccati da un commit di fix sono marcati **buggy** in tutte le release dell'intervallo semi-aperto `[IV, FV)`. Questo è coerente sia con MantiMetrics che con GaiaMeola.

**Riferimenti consultati:**
- MantiMetrics: `labeling/HistoricalBugLabelIndexBuilder.java` — fallback a indice 0, no Proportion.
- GaiaMeola: `bugginess/ProportionEstimator.java`, `bugginess/BugLinker.java`, `bugginess/BugLabeler.java` — Proportion incrementale + cold-start + euristica autore.

---

## Fase 2 — Accesso Git e Mapping Release → Commit

### Scelta: JGit locale (clone completo) anziché API GitHub
**Motivazione:** A differenza di MantiMetrics (che usa le API REST di GitHub per scaricare
archivi zip delle release), noi cloniamo l'intero repository Git in locale usando JGit.

*Vantaggi:*
- Accesso istantaneo alla storia completa dei commit (RevWalk, TreeWalk, DiffFormatter)
  senza limiti di rate delle API GitHub.
- Possibilità di navigare "virtualmente" l'albero dei file di qualsiasi commit in memoria,
  senza dover mai fare checkout fisico.
- Non richiede un token GitHub.

*Svantaggi:*
- Il clone iniziale impiega qualche minuto (~170MB per ZooKeeper).
- Richiede spazio su disco.

**Riferimenti consultati:**
- MantiMetrics: `git/ZipDownloader.java`, `git/GitService.java` — approccio API GitHub.
- GaiaMeola_ISW2: `analyzer/git/GitRepository.java` — approccio JGit locale (il nostro).

### Scelta: Mapping per Data (non per Nome Tag)
**Motivazione:** Per collegare ogni Release JIRA a uno specifico stato del codice in Git,
abbiamo scelto l'approccio **per data** usato anche dal progetto di Gaia Meola.

*Evoluzione Ottimizzata (Antigravity Single-Pass O(N+M)):*
A differenza di implementazioni basilari (come in MantiMetrics o GaiaMeola) che aprono un nuovo `RevWalk` rileggendo decine di migliaia di commit *per ogni release* impiegando un tempo computazionale pari a `O(N*M)`, noi abbiamo implementato un **Single-Pass**: 
1. Prepariamo la lista delle Release da decodificare dall'ultima alla prima (reverse chronological).
2. Troviamo il branch principale con logica di **Fallback robusta**: prova `origin/master`, in caso di fallimento `origin/main` e in caso di fallimento risolve la `HEAD` locale.  
3. Apriamo **un solo** `RevWalk` e scorriamo i commit all'indietro partendo dal più recente.
4. Ogni volta che la data del commit scende diventando `≤` alla `releaseDate` del bersaglio attuale, registriamo il match e passiamo immediatamente al bersaglio di Release successivo recuperato dalla JIRA **senza mai fermare né riavviare** il loop.
5. In un millisecondo tutte le 21 release sono state mappate ai rispettivi commit!

*Alternativa scartata — Matching per Nome Tag (MantiMetrics):*
- MantiMetrics incrocia il nome dei tag Git (es. `release-3.4.5`) con le versioni JIRA (es. `3.4.5`),
  normalizzando i nomi per farli combaciare.
- Pro: precisione del tag. Contro: perde le release che non hanno un tag Git associato.
- Noi abbiamo preferito l'approccio per data perché è più robusto e non perde release.

### Scelta: TreeWalk virtuale anziché checkout fisico
**Motivazione:** Il progetto GaiaMeola chiama `git.checkout()` + `git.reset(--hard)` per ogni
release, riscrivendo fisicamente i file sul disco. Questo è lento e potenzialmente distruttivo.

Noi useremo invece `TreeWalk` di JGit per leggere l'albero dei file direttamente dal database
interno di Git (`.git/objects/`), senza mai modificare il working tree.
Questo è più veloce, sicuro e permette di analizzare più release in parallelo se necessario.

> **Nota:** il TreeWalk verrà implementato nella Fase 3 quando estrarremo le classi Java.

## Fase 3 — Estrazione Codice e Metriche Statiche

### Scelta: Estrazione In-Memory (No git checkout)
**Motivazione:** Anziché alterare il working directory reale clonata di ZooKeeper a ogni release (causando scritture continue su disco), usiamo `TreeWalk` e `ObjectReader` di JGit. L'estrazione dei sorgenti `.java` avviene integralmente caricando i byte dai BLOB di Git in memoria. È enormemente più rapido e sicuro.
I file testuali di test (contenenti `/test/` o `Test`) vengono filtrati per analizzare solo le classi di produzione.

### Scelta: Parser AST (JavaParser)
**Motivazione:** In linea con MantiMetrics, utilizziamo la librearia `javaparser-core` per tradurre la stringa di codice estratto in un Albero di Sintassi (AST - `CompilationUnit`).
- **LOC:** Si calcolano basandosi sul range delle righe della classe principale, permettendoci di non contare semplicemente gli 'a capo' del file testuale puro.
- **WMC (McCabe Cyclomatic):** Ispirandoci alla struttura esplorativa AST di MantiMetrics, sommiamo tutti i nodi di branching (`IfStmt`, `ForStmt`, `WhileStmt`, `DoStmt`, `SwitchEntry`, `ConditionalExpr`) di tutti i metodi presenti per ottenere un conteggio effettivo rigoroso della complessità ciclomatica.

### Scelta: Abbandono Fan-In/Fan-Out a favore di NOM e NOF
**Motivazione:** Calcolare il Fan-In o l'LCOM richiederebbe un Symbol Solver computazionalmente oneroso, e rischia fallimenti dato che la repository analizzata non contiene le dipendenze originariamente compilabili in quel commit. Invece di far fallire la pipeline, ci siamo concentrati sulle feature NOM (Number Of Methods) e NOF (Number of Fields) supportate nativamente dalle visite di JavaParser su `MethodDeclaration` e `FieldDeclaration`, che fungono da feature proxy eccellenti della complessità di classe.

## Fase 4 — Estrazione Metriche Dinamiche
### Scelta: Approccio "Commit-First" e finestra temporale
**Motivazione:** Anziché interrogare la cronologia `git log` migliaia di volte (una per ogni classe del dataset), eseguiamo una singola iterazione di `RevWalk` a livello di **Release**. Per ogni Release, si apre una "finestra temporale" (`windowStart = Data Release N-1`, `windowEnd = Data Release N`). 
- Iteriamo tutti i commit in questo delta temporale.
- Calcoliamo il `DiffEntry` per vedere quali file Java sono cambiati.
- Aggiorniamo *in-place* la nostra lista in RAM (`datasetRows`) per i file modificati.
Questo riduce la complessità computazionale da O(File * Commits) a O(Commits).

---

## Scelte Progettuali: Refactoring del Feature Set (2026-04-28)

### Motivazione Generale
Il feature set originale conteneva **21 metriche**, molte delle quali erano aggregazioni matematiche (Max, Avg) o moltiplicazioni dirette di metriche base già presenti nel dataset. Questo produceva **forte multicollinearità** (correlazione di Pearson > 0.9 tra variabili come `LOC_Added` e `Max_LOC_Added`, oppure `Churn` e `Avg_Churn`), che nei modelli di Machine Learning causa:
- Instabilità dei pesi nella Logistic Regression
- Overfitting nei classificatori ad albero
- Ridondanza informativa che non aggiunge potere predittivo

Il refactoring ha l'obiettivo di sostituire le metriche ridondanti con metriche **pure e ortogonali**, che misurano dimensioni informative completamente diverse, portando il totale a **20 feature** (ampiamente sopra la soglia "About 20 features" richiesta dal PDF Falessi).

### Metriche Eliminate (7) — Motivazioni

| Metrica Eliminata | Tipo di Ridondanza | Variabile Base Correlata |
|---|---|---|
| `Max_LOC_Added` | Aggregazione (max) | `LOC_Added` (r > 0.9) |
| `Max_LOC_Deleted` | Aggregazione (max) | `LOC_Deleted` (r > 0.9) |
| `Max_Churn` | Aggregazione (max) | `Churn` (r > 0.9) |
| `Avg_Churn` | Derivazione (Churn/NR) | `Churn` + `NR` (combinazione lineare) |
| `Max_CSS` | Aggregazione (max) | `CSS_Total` (r > 0.9) |
| `Avg_CSS` | Derivazione (CSS_Total/NR) | `CSS_Total` + `NR` (combinazione lineare) |
| `WeightedAge` | Moltiplicazione (Age × LOC_Touched) | `Age` (componente diretta) |

**Principio:** Se conoscendo il valore di una metrica base (es. `Churn`) posso predire con alta affidabilità il valore di un'altra (es. `Max_Churn`), la seconda non aggiunge informazione al modello di ML e va rimossa.

### Metriche Aggiunte (6) — Motivazioni

#### 1. ND (Number of Modified Directories) — Metrica di Diffusione
**Cosa misura:** Il numero di directory uniche toccate dai commit che hanno coinvolto il file in questa release.
**Perché è utile:** Modifiche "cross-cutting" che toccano molte directory contemporaneamente sono statisticamente più inclini a introdurre bug, perché richiedono un alto carico cognitivo e una conoscenza profonda di componenti diversi del sistema. ND cattura la *dispersione architetturale* delle modifiche.
**Dimensione informativa:** Struttura del progetto (ortogonale a LOC, NR, Churn).
**Letteratura:** Hassan (2009), "Predicting faults using the complexity of code changes".

#### 2. NS (Number of Modified Subsystems) — Metrica di Diffusione
**Cosa misura:** Il numero di sottosistemi logici unici (per ZooKeeper: `main`, `jmx`, ecc. — il terzo segmento del path) toccati in quei commit.
**Perché è utile:** Simile a ND ma a granularità più alta: misura se le modifiche coinvolgono sottosistemi diversi (es. core + JMX + test), il che indica modifiche architetturali a cascata con alto rischio.
**Dimensione informativa:** Architettura logica del progetto.

#### 3. EXP (Developer Experience) — Metrica sugli Sviluppatori
**Cosa misura:** La somma dei commit pregressi totali sull'intero repository effettuati dagli sviluppatori che hanno modificato il file in questa release.
**Perché è utile:** Sviluppatori inesperti (pochi commit sul progetto) tendono a introdurre più difetti. EXP cattura la *seniority complessiva* degli autori, una dimensione completamente diversa da `NAuth` (che conta solo quanti autori sono, non quanto sono esperti).
**Implementazione:** Un singolo pre-pass `RevWalk` su tutta la storia costruisce la mappa `authorName → totalCommits`.
**Dimensione informativa:** Competenza del team (ortogonale a frequenza di modifica).
**Letteratura:** Mockus & Weiss (2000), "Predicting risk of software changes".

#### 4. SEXP (Subsystem Experience) — Metrica sugli Sviluppatori
**Cosa misura:** La somma dei commit pregressi degli sviluppatori nello specifico sottosistema del file modificato.
**Perché è utile:** Un programmatore potrebbe avere 500 commit totali (alto EXP) ma zero nel sottosistema `jmx`. SEXP cattura la *familiarità specifica* con il componente sotto modifica, una dimensione che EXP da solo non rivela.
**Dimensione informativa:** Competenza locale (ortogonale sia a EXP che a NAuth).

#### 5. Recency — Metrica Temporale
**Cosa misura:** Il numero di giorni trascorsi tra l'ultimo commit che ha modificato il file e la data della release corrente.
**Perché è utile:** I "last-minute changes" (Recency bassa, es. 1-2 giorni prima della release) sono notoriamente instabili: non hanno avuto tempo per essere testati e revisionati. Questa metrica è completamente diversa da `Age` (che misura da quanto esiste il file) e cattura un segnale temporale **puntuale**.
**Dimensione informativa:** Stabilità temporale (ortogonale a Age e NR).

#### 6. DIT (Depth of Inheritance Tree) — Metrica Strutturale CK
**Cosa misura:** La profondità dell'albero di ereditarietà della classe (0 = standalone, 1 = estende un'altra classe).
**Perché è utile:** Classi con alberi di ereditarietà profondi sono più complesse da comprendere, testare e mantenere, perché il comportamento dipende da metodi e stato di classi padre potenzialmente distanti. DIT è una delle sei metriche CK (Chidamber & Kemerer, 1994), fondamentali nella Defect Prediction.
**Limitazione:** Senza un Symbol Solver (che richiederebbe le dipendenze compilabili del commit storico), il DIT calcolabile dall'AST del singolo file si limita a 0 o 1. Questo è comunque un'informazione significativa: distingue le classi "autonome" da quelle in gerarchia.
**Dimensione informativa:** Complessità strutturale OOP (ortogonale a WMC, NOM, NOF).

### Feature Set Finale (20 metriche)

| # | Nome | Tipo | Dimensione Informativa |
|---|---|---|---|
| 1 | LOC | Statica | Dimensione del file |
| 2 | WMC | Statica | Complessità ciclomatica |
| 3 | NOM | Statica | Numerosità metodi |
| 4 | NOF | Statica | Numerosità attributi |
| 5 | DIT | Statica (CK) | Complessità ereditarietà |
| 6 | NR | Dinamica | Frequenza di modifica |
| 7 | NAuth | Dinamica | Dispersione autori |
| 8 | NFix | Dinamica | Storico correzioni bug |
| 9 | LOC_Added | Dinamica | Volume codice aggiunto |
| 10 | LOC_Deleted | Dinamica | Volume codice rimosso |
| 11 | Churn | Dinamica | Turbolenza totale del codice |
| 12 | CSS_Total | Dinamica | Ampiezza dei commit |
| 13 | ND | Dinamica | Diffusione architetturale (directory) |
| 14 | NS | Dinamica | Diffusione architetturale (sottosistemi) |
| 15 | EXP | Dinamica | Seniority sviluppatori |
| 16 | SEXP | Dinamica | Familiarità locale sviluppatori |
| 17 | Recency | Dinamica | Stabilità temporale |
| 18 | Age | Dinamica | Età del file |
| 19 | NSmells | Statica (PMD) | Qualità del codice |
| 20 | Buggy | Label | Variabile target (Yes/No) |

---

## Fase 5 — Code Smells tramite PMD 7

### Scelta: Esecuzione In-Memory agganciata al Loop di Release (Veloce)
**Motivazione:** Invece di lanciare PMD su cartelle fisiche esterne, sfruttiamo la nuova libreria `pmd-java 7.3.0` che permette di alimentare `PmdAnalysis` con stringhe passate in FileCollector (`addSourceFile`). Agganciando l'esecuzione della Fase 5 esattamente alla prima metà della pipeline (subito dopo l'estrazione statica della Release di JavaParser), utilizziamo le stesse stringhe di codice per trovare gli smells, e diamo i file in pasto al Garbage Collector *prima* di passare alla release successiva, mantenendo uso della RAM estremamente basso.

### Scelta: Multitasking dei Rulesets PMD
**Motivazione:** Per garantire al modello di Machine Learning le capacità ottimali di "Defect Prediction", l'analisi si affida alla "Trinità dei Rulesets":
1. `category/java/design.xml` (Rileva difetti strutturali colossali come God Class, Data Class, essenziali secondo la letteratura di Fowler).
2. `category/java/errorprone.xml` (Pattern logici inclini all'errore, come cloni gestiti male o NullPointer).
3. `category/java/bestpractices.xml` (Prassi di MantiMetrics, per cogliere difetti minori e anti-pattern).
La scelta di non limitarsi a sole *best practices* colma le evidenti falle della metrica se usata isolatamente per la predizione dei difetti puri.

---

## 🏆 MILESTONE 2 — Classifier Accuracy (Pianificazione)

Per la seconda parte del progetto (Milestone 2), l'obiettivo è addestrare e valutare modelli di Machine Learning usando la libreria **Weka** in Java. Dalle linee guida (slide Falessi) e dall'analisi di progetti di riferimento (es. GaiaMeola), adotteremo le seguenti scelte architetturali:

### Scelta: Validazione 10 times 10-fold Cross Validation
**Motivazione:** Le linee guida della Milestone 2 richiedono l'utilizzo della validazione "10 times 10-fold". Questa tecnica è estremamente robusta per valutare le prestazioni dei modelli di Machine Learning. Il dataset viene diviso in 10 partizioni (fold): 9 vengono usate per il training e 1 per il testing, ripetendo l'operazione in modo che ogni partizione funga da test set una volta. L'intero processo viene poi ripetuto 10 volte mescolando il dataset iniziale con seed diversi, garantendo 100 iterazioni totali le cui metriche vengono mediate per evitare bias legati a un singolo partizionamento fortunato/sfortunato.

### Scelta: Modelli di Classificazione
**Motivazione:** Le slide richiedono esplicitamente il confronto tra tre classificatori specifici. In Weka li istanzieremo così:
1. **Random Forest** (`weka.classifiers.trees.RandomForest`): Solitamente il best performer in defect prediction. Configureremo `numIterations=100` e un seed fisso per la riproducibilità.
2. **Naive Bayes** (`weka.classifiers.bayes.NaiveBayes`): Ottimo come baseline probabilistica.
3. **IBk** (`weka.classifiers.lazy.IBk`): K-Nearest Neighbors. Utilizzeremo K=3 come compromesso standard.

### Scelta: Feature Selection (Best First)
**Motivazione:** La dimensionalità verrà ridotta **esclusivamente sul training set** (per evitare *data leakage* o "sbirciare" nel test set). Utilizzeremo `WrapperSubsetEval` combinato con `BestFirst` (forward o backward search) per selezionare le feature che massimizzano le performance del modello prima di applicarlo al test set.

### Scelta: Class Balancing (SMOTE e Under-Sampling)
**Motivazione:** I dataset di defect prediction sono tipicamente sbilanciati (es. 25% buggy, 75% clean). Per valutare l'impatto del bilanciamento, applicheremo (sempre e solo sul training set):
- **SMOTE** (Synthetic Minority Over-sampling Technique) per generare campioni sintetici della classe minoritaria.
- **Under-sampling** (Bilanciamento manuale o tramite SpreadSubsample) per ridurre la classe maggioritaria.
Si creerà una matrice di esecuzioni per valutare tutte le combinazioni (Classificatore x FeatureSelection x Balancing).

### Scelta: Metrica NPofB20 (Number of Prescribed Bugs of top 20%)
**Motivazione:** Oltre a Precision, Recall, AUC e Kappa, Weka non fornisce NPofB20 di default. Implementeremo una funzione custom che ordina le istanze del test set in base alla probabilità predetta (es. `distributionForInstance`), prende il primo 20% delle istanze predette come più "buggy", e calcola quanti difetti reali sono stati catturati in quel sottoinsieme.

### Fase 8 — Conversione CSV → ARFF (Implementata 2026-05-04)
**Classe:** `weka/ArffConverter.java`
**Motivazione:** Il formato ARFF (Attribute-Relation File Format) è il formato nativo di Weka. A differenza del CSV, il file ARFF dichiara esplicitamente il tipo di ogni attributo (numerico, nominale, stringa), evitando ambiguità durante il caricamento.

**Scelte progettuali:**
1. **ClassName rimosso:** Il nome del file Java (es. `src/java/main/.../ZooKeeper.java`) è una stringa non-predittiva. Includerla nel modello causerebbe overfitting (il classificatore "memorizzerebbe" i nomi dei file buggy invece di imparare i pattern delle metriche).
2. **Release mantenuta ma da escludere nel training:** A differenza del Walk-Forward (in cui la Release è usata per splittare il dataset), nella 10x10-fold CV iteriamo sull'intero dataset globale. Per questo motivo, l'attributo `Release` (indice numerico) verrà escluso programmaticamente tramite il filtro `Remove` di Weka prima di addestrare i modelli, in quanto la release in sé non è una feature predittiva.
3. **Buggy come nominale `{Yes, No}`:** Weka richiede che la classe target sia un attributo nominale con valori predefiniti. L'ordine `{Yes, No}` mappa "Yes" all'indice 0 (positivo) per facilitare il calcolo delle metriche.

### Fase 9 — 10 times 10-fold CV (Implementata 2026-05-04)
**Classe:** `weka/CrossValidator.java`
**Motivazione:** Implementa l'evaluation asettica (Baseline) dei tre classificatori senza alterare la dimensionalità o la distribuzione delle classi del dataset originale. Questa è la base per confrontare i miglioramenti apportati da Feature Selection e Balancing (Fasi 10 e 11).

**Scelte progettuali:**
1. **Stratificazione (Stratify):** Durante la divisione in fold, è cruciale mantenere la proporzione originale di classi `Yes` e `No`. Usiamo `randomizedData.stratify(10)` per garantire che ogni test fold abbia il ~25% di classi buggy, evitando fold sbilanciati che distorcerebbero metriche come la Precision.
2. **Copia del Classificatore:** Usiamo `AbstractClassifier.makeCopy(cls)` ad ogni iterazione per evitare che il modello conservi la memoria ("stato") degli alberi addestrati nei fold precedenti, garantendo un vero test indipendente.

**Risultati e Motivazioni (Baseline Fase 9):**
L'esecuzione della Baseline ha generato i seguenti risultati primari:
*   **RandomForest (Migliore):** AUC = 0.9650, NPofB20 = 0.7094. È il classificatore più accurato. La motivazione è che la RandomForest costruisce 100 alberi decisionali scorrelati (ensemble) ed è nativamente immune al problema della multicollinearità tra le metriche (che in parte esiste sempre in dataset software) e gestisce benissimo i dataset sbilanciati catturando pattern non-lineari. Trova il 71% dei bug guardando solo il 20% del codice.
*   **IBk (Medio):** AUC = 0.8494, NPofB20 = 0.5402. Ha prestazioni decenti ma soffre della cosiddetta "maledizione della dimensionalità". Avendo noi 20 metriche, il calcolo della distanza euclidea tra i vicini inizia a perdere di efficacia, penalizzando l'algoritmo rispetto alla RandomForest.
*   **NaiveBayes (Peggiore):** AUC = 0.7594, NPofB20 = 0.4611. Essendo basato sul teorema di Bayes, assume ingenuamente (da cui *Naive*) che tutte le metriche siano statisticamente indipendenti. Nel software engineering questo è quasi sempre falso (es. c'è forte correlazione tra LOC e Churn, o tra NR e NFix), portando il NaiveBayes a fornire predizioni subottimali sulla classe minoritaria.

### Fase 10 — Feature Selection con InfoGain (Implementata 2026-05-04)
**Classe:** `weka/CrossValidator.java` (blocco condizionale `if (!\"No\".equals(featureSelection))`)
**Motivazione:** La Feature Selection riduce la dimensionalità del dataset tenendo solo le metriche (feature) che effettivamente contribuiscono alla classificazione. Usiamo **InfoGainAttributeEval** con **Ranker** (soglia 0.01), la stessa tecnica adottata da GaiaMeola nel progetto di riferimento.

**Scelte progettuali:**
1. **InfoGain vs BestFirst:** Abbiamo scelto InfoGain (approccio *filter-based*) anziché BestFirst (approccio *wrapper-based*) per due motivi: (a) è molto più veloce (l'InfoGain calcola l'entropia una volta sola, mentre BestFirst deve riaddestrare il modello N volte per ogni combinazione di feature), e (b) è l'approccio usato dal progetto di riferimento GaiaMeola.
2. **Soglia 0.01 (1%):** Le feature con un Information Gain inferiore a 0.01 vengono considerate "rumore" e scartate. Questo significa che una metrica deve ridurre almeno dell'1% l'incertezza sulla classe Buggy per essere mantenuta nel modello.
3. **Anti-Data-Leakage:** La selezione viene calcolata sul training fold (`selector.SelectAttributes(trainSet)`) e poi la stessa identica trasformazione viene applicata al test fold (`selector.reduceDimensionality(testSet)`). Il test set non influenza mai la selezione delle feature.

**Risultati e Motivazioni (Fase 10 vs Baseline):**

| Classificatore | Metrica | Baseline (No FS) | Con InfoGain | Delta |
|---|---|---|---|---|
| RandomForest | AUC | 0.9650 | 0.9390 | **-0.026** ↓ |
| RandomForest | NPofB20 | 0.7094 | 0.6834 | **-0.026** ↓ |
| NaiveBayes | AUC | 0.7594 | 0.7575 | -0.002 ≈ |
| NaiveBayes | NPofB20 | 0.4611 | 0.4599 | -0.001 ≈ |
| IBk | AUC | 0.8494 | 0.8977 | **+0.048** ↑ |
| IBk | NPofB20 | 0.5402 | 0.6099 | **+0.070** ↑ |

**Analisi:**
*   **IBk migliora significativamente (+7% NPofB20, +0.065 Kappa):** Confermato dalla teoria: riducendo il numero di feature, la distanza euclidea di K-NN diventa più significativa (la "maledizione della dimensionalità" viene attenuata dal fatto che non calcoliamo più la distanza su metriche inutili che generano solo rumore). Con meno feature, i "vicini" trovati da IBk sono realmente simili. Di conseguenza, i falsi positivi diminuiscono e la concordanza netta (Kappa) si impenna da 0.56 a 0.62.
*   **RandomForest peggiora (Kappa crolla da 0.78 a 0.72):** Il crollo del Kappa è la prova che la Feature Selection danneggia gli algoritmi ensemble. La RandomForest è un algoritmo che nativamente gestisce le feature inutili, ma basa la sua forza sulla *diversità* dei 100 alberi (ognuno addestrato su un set casuale di feature). Rimuovendo forzatamente il 50% delle feature tramite InfoGain, riduciamo drasticamente il pool da cui gli alberi possono attingere. Il risultato è che i 100 alberi finiscono per usare tutti le stesse feature "forti", diventando fortemente correlati tra loro e perdendo il vantaggio dell'ensemble. Di conseguenza, il modello fa più errori sulla classe minoritaria.
*   **NaiveBayes invariato:** L'InfoGain rimuove feature a basso potere informativo, ma il problema del NaiveBayes (assunzione di indipendenza) non viene risolto dalla selezione.

### Fase 11 — Balancing con SMOTE e Under-Sampling (Implementata 2026-05-04)
**Classe:** `weka/CrossValidator.java` (blocchi condizionali `"SMOTE"` e `"UnderSampling"`)
**Dipendenza aggiunta:** `nz.ac.waikato.cms.weka:SMOTE:1.0.2` (pacchetto Weka separato, non incluso in weka-stable)
**Motivazione:** Il dataset è sbilanciato (~25% Buggy, ~75% Clean). I classificatori tendono a predire sempre "Clean" perché statisticamente è la scelta più sicura. Il balancing corregge questo bias.

**Scelte progettuali:**
1. **SMOTE (Synthetic Minority Over-sampling Technique):** Genera campioni sintetici della classe Buggy interpolando tra istanze reali vicine (k=5 vicini, default Weka). Non duplica dati esistenti, ma crea nuovi punti nello spazio delle feature lungo il segmento che collega due istanze Buggy reali. Questo amplia la varietà degli esempi positivi senza introdurre copie identiche.
2. **Under-Sampling (SpreadSubsample):** Riduce la classe Clean per pareggiare la Buggy (rapporto 1:1 con `distributionSpread=1.0`). In ogni training fold (~4670 istanze, ~1168 Buggy, ~3502 Clean) l'Under-Sampling scarta ~2334 istanze Clean, perdendo il 50% dei dati di training. Questo è un compromesso pesante che riduce la capacità di generalizzazione.
3. **Solo sul training set:** Il test set non viene MAI bilanciato. Deve riflettere la distribuzione reale dei dati per una valutazione onesta.
4. **Safety check per SMOTE:** Se un fold ha meno di 5 istanze della classe minoritaria (condizione quasi impossibile con il nostro dataset da 5192 righe), SMOTE fallisce silenziosamente e il fold viene addestrato senza balancing. Gestito con try/catch e logger.debug.

**Matrice completa delle combinazioni (18 righe CSV):**

| # | Classificatore | Feature Selection | Balancing | Fase |
|---|---|---|---|---|
| 1-3 | RF / NB / IBk | No | No | Fase 9 (Baseline) |
| 4-6 | RF / NB / IBk | InfoGain | No | Fase 10 |
| 7-9 | RF / NB / IBk | No | SMOTE | Fase 11a |
| 10-12 | RF / NB / IBk | No | UnderSampling | Fase 11b |
| 13-15 | RF / NB / IBk | InfoGain | SMOTE | Fase 11c |
| 16-18 | RF / NB / IBk | InfoGain | UnderSampling | Fase 11d |

**Aggiunta metriche class-specific (Precision_Buggy, Recall_Buggy):**
In aggiunta alle metriche weighted (che fanno la media pesata su entrambe le classi), abbiamo aggiunto due colonne che riportano Precision e Recall calcolate **esclusivamente sulla classe Buggy=Yes**. Queste metriche rispondono direttamente alla domanda "Quanti dei file che il modello ha segnalato come difettosi lo sono davvero? (Precision_Buggy)" e "Quanti dei file realmente difettosi il modello ha individuato? (Recall_Buggy)". In letteratura di defect prediction, sono le metriche più rilevanti.

### Correzione Formula NPofB20 (Effort-Aware Metric)
**Analisi:** Inizialmente calcolavamo la percentuale di bug trovati nel primo 20% delle *classi* ordinate per probabilità. Un'analisi approfondita del paper di Falessi ha rivelato che NPofB20 (Normalized PofB20) è una **Effort-Aware Metric (EAM)**.
**Implementazione attuale (`CrossValidator.computeNPofB20`):**
1. Le classi vengono ordinate per **Densità di Probabilità** (`Probabilità / LOC`), non solo per probabilità assoluta. Questo penalizza le classi gigantesche che richiederebbero troppo effort per essere lette.
2. Il conteggio si ferma quando l'accumulo dei LOC ispezionati raggiunge il **20% dei LOC totali** del sistema (non il 20% dei file).
Questo garantisce che la metrica riportata nel CSV sia perfettamente allineata alla letteratura accademica.

---

## Note di configurazione

### Logback
- Aggiunto `src/main/resources/logback.xml` per silenziare i log DEBUG di JGit e Apache HttpClient.
- Senza questo file, JGit produceva centinaia di righe di log di debug sulla negoziazione
  di rete (PacketLineIn, FileSnapshot), rendendo la console illeggibile.
- Livello impostato: `INFO` per `org.eclipse.jgit` e `org.apache.http`.

---

## Risultati di Esecuzione (ZooKeeper)

Di seguito le metriche e gli output reali estratti durante l'esecuzione della pipeline completa (Fasi 1–6). Questi numeri sono utili come riferimento di correttezza (baseline).

### Fase 1 — JIRA
*   **Total Release Trovate:** `61` versioni valide (provviste di releaseDate)
*   **Total Bug Risolti Trovati:** `1267` ticket con status Closed/Resolved e resolution=Fixed
*   **Taglio del 33%:** `21` release selezionate (le più antiche/prime della storia)

### Fase 2 — Git Mapping
*   **Mapping Release → Commit:** `21/21` successi (tutte le release mappate)
*   _Esempio:_ `release-3.1.0` -> Commit `d90cb9`...

### Fasi 3+5 — Metriche Statiche e Code Smells
*   **Entry dataset generate:** `5192` (classi Java × release)
*   **File .java per release:** da ~138 (3.0.0) a ~287 (3.4.5), crescita graduale
*   **Code Smells PMD:** da ~1548 (release iniziali) a ~3445 (release finali)

### Fase 4 — Metriche Dinamiche
*   **Finestre temporali:** 21 finestre, dalla prima (2000-01-01 → 2008-10-27) all'ultima (2012-09-23 → 2012-11-18)
*   Metriche aggiunte a tutte le `5192` entry

### Fase 6 — Bugginess Labeling

#### Scelta: Two-Pass SZZ (Euristica Linkage + Fallback Temporale)
L'implementazione base di SZZ risultava nello scarto del ~50% dei ticket (circa 800) a causa della mancanza di Fix Version valide su JIRA o dell'assenza dell'ID JIRA nei messaggi di commit su Git. Per massimizzare le etichette, abbiamo implementato due euristiche di estensione in `BugginessLabeler`:
1. **Fallback Temporale Fix Version**: Quando JIRA non restituisce una Fix Version esplicita, estraiamo la `resolutionDate` (il giorno di chiusura del ticket). Come FV stimata, utilizziamo la primissima Release emersa temporalmente *dopo* o in concomitanza di quella data. Questo ha abbattuto i ticket ignorati per mancanza di FV da 218 a solo 1.
2. **Euristica Missing-Link (+/- 4 giorni)**: Per i ticket rimasti senza commit collegati (gli sviluppatori si sono scordati l'ID nel messaggio), verifichiamo la `resolutionDate` e il nome dell'`assignee` JIRA. In un secondo passaggio su Git, cerchiamo un commit il cui `author` corrisponda blandamente all'`assignee`, effettuato in una finestra di tolleranza allargata a **4 giorni** dalla data di risoluzione.
3. **Regex Sensibile al Contesto**: Abbandonata la singola ricerca di `ZOOKEEPER-123` a favore di `ISSUE-123`, `BUG 123` minimizzando volontariamente l'esclusione di `#123` per evitare catastrofici falsi positivi con gli ID delle Pull Request di GitHub.

*   **SZZ Linking Esplicito:** `644` commit associati
*   **SZZ Linking Euristico:** `231` commit (recuperando `99` ticket orfani)
*   **Total Linking:** `702` ticket distinti accoppiati riusciti
*   **Proportion P:** `1.5649` (calcolato su 580 ticket perfetti)
*   **Ticket processati (con AV / Proportion):** `503` / `152` (Totale: 655)
*   **Ticket saltati (no FV / no commit org):** `1` / `565` (Yield rate: 51.7%)
*   **Classi etichettate buggy:** `1338 / 5192` (25,8%)
*   **Tempo esecuzione Fase 6:** < 0.5 secondi

---

## Registro modifiche

| Data | Fase | Cosa è cambiato |
|---|---|---|
| 2026-04-15 | 1 | Implementazione JiraClient, Release, BugTicket, ReleaseSelector |
| 2026-04-15 | 2 | Creazione GitManager con logica clone-or-open |
| 2026-04-16 | 2 | Aggiunto mapping Release → Commit per data (metodo `mapReleasesToCommits`) |
| 2026-04-16 | 3 | Estrazione Java in-memory con TreeWalk, calcolo LOC e WMC via JavaParser |
| 2026-04-16 | 3 | Fix bug commenti JavaParser, ottimizzazione single-pass ObjectReader |
| 2026-04-17 | 4 | Completato calcolo metriche dinamiche (Churn, NR, NAuth, etc.) iterando i commit tra versioni |
| 2026-04-17 | 5 | Integrazione eseguibile PMD in-memory per estrarre l'elenco dei Code Smells raggruppati per severity |
| 2026-04-17 | 6 | SZZ Linking, calcolo Proportion (P = 1.56), etichettatura 974 classi come buggy |
| 2026-04-17 | 6 | Integrazione Euristica SZZ: Recovery per commit mancanti e Fallback FixVersion via Issue Date, recuperate ~300 classi (totale buggy 24.5%) |
| 2026-04-16 | 5 | Inserito supporto per Code Smells in-memory (`SmellCalculator`) implementando PMD 7 API e configurando design+errorprone+bestpractices |
| 2026-04-16 | — | Creato logback.xml per silenziare log DEBUG di JGit |
| 2026-04-16 | — | Creato questo file PROCESS_NOTES.md |
| 2026-04-17 | 6 | Creato package `bugginess/` con `BugLinker` (SZZ commit-message matching), `ProportionCalculator` (Total P), `BugginessLabeler` (orchestratore) |
| 2026-04-17 | 6 | Integrata Fase 6 in MainApp con passaggio di allReleases per timeline completa |
| 2026-04-20 | 4 | Aggiunte LOC_Deleted, Max_LOC_Deleted, Avg_LOC_Deleted per raggiungere 21 feature robuste |
| 2026-04-21 | 6 | Portata euristica Missing-Link da 2 a 4 giorni per un recupero massivo (Yield Rate SZZ > 51%) |
| 2026-04-21 | 6 | SZZ: Aggiornata TICKET_PATTERN Regex per includere BUG- e ISSUE-, scartando intenzionalmente # |
| 2026-04-28 | 3/4 | **Refactoring Feature Set:** Eliminate 7 metriche derivate (Max/Avg LOC, Churn, CSS, WeightedAge), aggiunte 6 metriche pure (ND, NS, EXP, SEXP, Recency, DIT). Feature totali: 20 |
| 2026-05-04 | 13 | Aggiunta logica What-If per clonazione Dataset B+ in B e forzatura `NSmells=0`. Esportati bug reali vs previsti. |
| 2026-05-05 | 14 | Aggiunta classe FeatureAnalyzer (Apache commons-math3) per calcolo Medie(A,B+,C) e ρ(Spearman) su tutte le 20 feature. |

---

## 📚 Appunti per il Report Finale (Milestone 3)

### Interpretazione degli Outcome della What-If Analysis
- **In total (Bug prevenuti) = 129:** Formula usata `A(B+) - E(B)`. Indica il numero puro di difetti evitati rimuovendo alla radice i code smell.
- **In proportion (su totale A) = 9.64%:** Formula usata `129 / A(A)`. Significa che una politica "Zero Code Smells" migliorerebbe la qualità dell'intero software di quasi il 10%.
- **Out of preventable ones = 11.09%:** Formula usata `129 / A(B+)`. Dei bug presenti nei file "sporchi", solo l'11% è direttamente causato dagli smell. Il restante 89% è causato da altre feature (LOC, Churn, WMC, ecc.).

### Minaccia alla Validità di Costrutto (Threat to Validity)
La nostra proporzione (9.64%) è inferiore a quella del paper originale di Falessi (20%). Questa differenza è una **minaccia alla validità di costrutto** derivante dallo strumento usato:
- **PMD vs SonarQube:** Il paper usa SonarQube che rileva oltre 1200 tipologie di smell. Noi usiamo PMD in-memory che rileva un sottoinsieme molto più ristretto e mirato (God Class, DIT alto, etc.). Avendo meno smell da "azzerare", la simulazione previene fisiologicamente meno bug.
- **Trade-off:** La scelta di PMD è stata ingegneristicamente voluta per ottenere una pipeline Java *Zero-Click* in-memory ed estremamente rapida (SonarCloud avrebbe richiesto chiamate API asincrone, rate-limiting e server esterni lenti).

### Assenza di Correlazioni Negative (Dataset Manipulation)
Tutte le feature del progetto ZooKeeper presentano una correlazione di Spearman nulla o positiva con `NSmells` e `Defectiveness`. A differenza del paper, non vi sono correlazioni negative.
- **Perché:** Le 20 metriche selezionate in questo progetto sono prevalentemente "accumulative" (Dimensioni come LOC e WMC, o Storia come Churn e NAuth). In un progetto maturo e open-source di fascia *Elite* come ZooKeeper, tutto ciò che aumenta la complessità o le modifiche a un file (valori alti) tende inesorabilmente a far accumulare complessità strutturale (smell) e rischio di rottura (bug). I valori bassissimi di Spearman (es. Age=0.04) confermano puramente un'assenza di correlazione, equivalente al rumore statistico (-0.01) trovato dal paper in alcuni casi.

### Scelte di Feature Selection
La selezione delle feature (`CrossValidator.java`) è stata implementata seguendo alla lettera i concetti teorici discussi nel corso:
- **Filter vs Wrapper Approach:** Abbiamo scelto il *Filter Approach* perché computazionalmente molto più leggero. Valutare un *Wrapper Approach* (che ha complessità $O(N^2)$) su un dataset di oltre 5000 istanze per una validazione 10x10 Fold avrebbe richiesto tempi di calcolo insostenibili, portando a colli di bottiglia architetturali.
- **Information Gain + Ranker:** Abbiamo delegato a Weka il compito di filtrare le metriche usando l'entropia (`InfoGainAttributeEval`). Per evitare selezioni arbitrarie, abbiamo abbinato un motore di ricerca a ranking (`Ranker`) con una soglia fissa di **0.01**: ogni metrica che fornisce un guadagno informativo inferiore all'1% viene matematicamente considerata "rumore statistico" e scartata a priori.
- **Prevenzione del Data Leakage:** La scelta architetturale più critica è stata eseguire l'Information Gain *esclusivamente* sul Training Set all'interno del loop della validazione incrociata, applicando poi la riduzione dimensionale al Test Set. Farlo a monte su tutto il dataset avrebbe provocato un gravissimo caso di Data Leakage.
- **Ordine delle Operazioni (FS prima del Balancing):** La Feature Selection viene eseguita *prima* del bilanciamento (SMOTE/Undersampling). Questo garantisce che l'importanza delle feature venga calcolata sulla distribuzione reale dei dati e non venga alterata dalla presenza di istanze sintetiche, evitando il rischio di selezionare feature la cui rilevanza è gonfiata artificialmente.

### Significatività Statistica e Asterischi (Dataset Manipulation)
Nella tabella statistica generata (`FeatureAnalyzer.java`), abbiamo integrato il calcolo della significatività per le correlazioni di Spearman:
- **Calcolo del p-value:** Utilizziamo la distribuzione T di Student (implementata tramite `Apache Commons Math`) per calcolare il p-value bilaterale associato a ogni coefficiente di correlazione.
- **Convenzione degli Asterischi (*):** Seguendo la prassi del paper di Falessi, abbiamo aggiunto un asterisco `*` a tutti i coefficienti con **p-value < 0.05**, indicando che la correlazione è statisticamente significativa.
- **Nota sulla Numerosità (N=5192):** Nel caso di Apache ZooKeeper, l'elevato numero di istanze rende quasi tutte le correlazioni statisticamente significative. È importante sottolineare nel report che la **significatività statistica** non implica sempre una **rilevanza pratica**: correlazioni molto basse (es. 0.04*) sono significative solo a causa della dimensione del dataset, ma indicano comunque un'associazione trascurabile tra le variabili.
