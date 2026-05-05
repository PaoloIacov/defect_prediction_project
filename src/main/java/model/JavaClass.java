package model;

import jira.Release;

import java.util.HashSet;
import java.util.Set;

/**
 * Modello dati che rappresenta una classe Java fisica (*.java) in una specifica Release.
 *
 * Metriche statiche (Fase 3):  LOC, WMC, NOM, NOF, DIT.
 * Metriche dinamiche (Fase 4): NR, NAuth, NFix, LOC_Added, LOC_Deleted, Churn, CSS,
 *                               ND, NS, EXP, SEXP, Recency, Age.
 * Etichetta (Fase 6):          Buggy (boolean).
 */
public class JavaClass {

    private final Release release;
    /** Path relativo del file nel repository (es. "src/main/java/org/apache/zookeeper/ZooKeeper.java"). */
    private final String className;

    // ---- Metriche Statiche (Fase 3) ----------------------------------------
    /** Lines Of Code totali (dalla CompilationUnit di JavaParser). */
    private int loc;
    /** Complessità Ciclomatica totale (somma WMC di tutti i metodi). */
    private int wmc;
    /** Number Of Methods (nom): il totale dei metodi dichiarati nella classe. */
    private int nom;
    /** Number Of Fields (nof): il totale degli attributi dichiarati nella classe. */
    private int nof;
    /** Depth of Inheritance Tree (DIT): profondità dell'albero di ereditarietà. */
    private int dit;

    // ---- Metriche Dinamiche (Fase 4) ----------------------------------------

    /** Number of Revisions: quanti commit hanno toccato il file nella finestra inter-release. */
    private int nr;

    /** Numero di autori distinti che hanno modificato il file (rappresentati con HashSet per l'unicità). */
    private final Set<String> authors = new HashSet<>();

    /** Number of Bug-Fix commits: commit il cui messaggio contiene "fix", "bug", "patch", "issue". */
    private int nFix;

    /** LOC aggiunte cumulativamente (somma di AddedLines su tutti i commit della finestra). */
    private int locAdded;

    /** LOC rimosse cumulativamente. */
    private int locDeleted;

    /** Churn cumulativo = LOC Aggiunte + LOC Rimosse (valore assoluto per ogni commit). */
    private int churn;

    /**
     * Change Set Size: numero totale di file modificati nel MEDESIMO commit
     * (quanto era "esplosiva" la modifica). Somma cumulativa.
     */
    private int cssTotal;

    /**
     * ND (Number of Modified Directories): directory uniche toccate dai commit che
     * coinvolgono questo file nella finestra inter-release.
     */
    private final Set<String> modifiedDirectories = new HashSet<>();

    /**
     * NS (Number of Modified Subsystems): sottosistemi logici unici toccati dai
     * commit che coinvolgono questo file nella finestra inter-release.
     */
    private final Set<String> modifiedSubsystems = new HashSet<>();

    /**
     * EXP (Developer Experience): somma dei commit pregressi totali (sull'intero repository)
     * effettuati dagli sviluppatori che hanno modificato il file in questa release.
     */
    private int devExperience;

    /**
     * SEXP (Subsystem Experience): somma dei commit pregressi fatti dagli sviluppatori
     * nello specifico sottosistema/package del file.
     */
    private int subsystemExperience;

    /**
     * Recency: numero di giorni tra l'ultimo commit che ha modificato il file e la
     * data della release corrente. Valori bassi indicano "last-minute changes".
     * Inizializzato a MAX_VALUE per poi tenere sempre il minimo.
     */
    private long recencyDays = Long.MAX_VALUE;

    /**
     * Age: età del file in SETTIMANE dalla sua prima comparsa nel repository
     * fino alla data di fine della release corrente.
     */
    private long ageInWeeks;

    // ---- Labeling (Fase 6) --------------------------------------------------
    /** NSmells cumulativo calcolato tramite PMD (Fase 5). */
    private int nSmells;

    private boolean buggy;

    // =========================================================================
    // Costruttore
    // =========================================================================
    public JavaClass(Release release, String className) {
        this.release = release;
        this.className = className;
    }

    // =========================================================================
    // Getter / Setter — Dati Anagrafici
    // =========================================================================
    public Release getRelease() { return release; }
    public String getClassName() { return className; }

    // =========================================================================
    // Getter / Setter — Metriche Statiche
    // =========================================================================
    public int getLoc() { return loc; }
    public void setLoc(int loc) { this.loc = loc; }

    public int getWmc() { return wmc; }
    public void setWmc(int wmc) { this.wmc = wmc; }

    public int getNom() { return nom; }
    public void setNom(int nom) { this.nom = nom; }

    public int getNof() { return nof; }
    public void setNof(int nof) { this.nof = nof; }

    public int getDit() { return dit; }
    public void setDit(int dit) { this.dit = dit; }

    // =========================================================================
    // Getter / Adder — Metriche Dinamiche
    // =========================================================================
    public int getNr() { return nr; }
    public void incrementNr() { this.nr++; }

    public int getNAuth() { return authors.size(); }
    public void addAuthor(String author) { this.authors.add(author); }
    /** Restituisce il set degli autori distinti (usato per calcolo EXP/SEXP post-loop). */
    public Set<String> getAuthors() { return authors; }

    public int getNFix() { return nFix; }
    public void incrementNFix() { this.nFix++; }

    public int getLocAdded() { return locAdded; }
    public void addLocAdded(int lines) {
        this.locAdded += lines;
    }

    public int getLocDeleted() { return locDeleted; }
    public void addLocDeleted(int lines) {
        this.locDeleted += lines;
    }

    public int getChurn() { return churn; }
    public void addChurn(int deltaChurn) {
        this.churn += deltaChurn;
    }

    public int getCssTotal() { return cssTotal; }
    public void addCss(int commitFileCount) {
        this.cssTotal += commitFileCount;
    }

    // ---- ND (Number of Modified Directories) ----
    public int getNd() { return modifiedDirectories.size(); }
    public void addModifiedDirectory(String dir) { this.modifiedDirectories.add(dir); }

    // ---- NS (Number of Modified Subsystems) ----
    public int getNs() { return modifiedSubsystems.size(); }
    public void addModifiedSubsystem(String subsystem) { this.modifiedSubsystems.add(subsystem); }

    // ---- EXP (Developer Experience) ----
    public int getDevExperience() { return devExperience; }
    public void setDevExperience(int devExperience) { this.devExperience = devExperience; }

    // ---- SEXP (Subsystem Experience) ----
    public int getSubsystemExperience() { return subsystemExperience; }
    public void setSubsystemExperience(int subsystemExperience) { this.subsystemExperience = subsystemExperience; }

    // ---- Recency ----
    public long getRecencyDays() { return recencyDays == Long.MAX_VALUE ? -1 : recencyDays; }
    /** Aggiorna la recency mantenendo il valore minimo (= commit più vicino alla release). */
    public void updateRecency(long days) {
        if (days < this.recencyDays) {
            this.recencyDays = days;
        }
    }

    // ---- Age ----
    public long getAgeInWeeks() { return ageInWeeks; }
    public void setAgeInWeeks(long ageInWeeks) { this.ageInWeeks = ageInWeeks; }

    // =========================================================================
    // Getter / Setter — Phase 5 / Labeling
    // =========================================================================
    public int getNSmells() { return nSmells; }
    public void incrementNSmells() { this.nSmells++; }

    public boolean isBuggy() { return buggy; }
    public void setBuggy(boolean buggy) { this.buggy = buggy; }
}
