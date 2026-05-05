package app;

import config.Configuration;
import jira.BugTicket;
import jira.JiraClient;
import jira.Release;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import release.ReleaseSelector;

import bugginess.BugginessLabeler;
import git.GitFileExtractor;
import git.GitMetricsEnricher;
import metrics.StaticMetricCalculator;
import model.JavaClass;

import org.eclipse.jgit.revwalk.RevCommit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class MainApp {

    private static final Logger logger = LoggerFactory.getLogger(MainApp.class);

    // Codici ANSI per colorare l'output del terminale
    private static final String RESET  = "\u001B[0m";
    private static final String BOLD   = "\u001B[1m";
    private static final String GREEN  = "\u001B[32m";
    private static final String CYAN   = "\u001B[36m";
    private static final String MAGENTA = "\u001B[35m";
    private static final String DIM    = "\u001B[2m";

    public static void main(String[] args) {
        logger.info("{}{}═══════════════════════════════════════════════════════════════{}", BOLD, MAGENTA, RESET);
        logger.info("{}{}   ISW2 Milestone 1 — Dataset Defect-Proneness: {}{}{}",
                BOLD, MAGENTA, Configuration.PROJECT_NAME, RESET, "");
        logger.info("{}{}═══════════════════════════════════════════════════════════════{}", BOLD, MAGENTA, RESET);
        logger.info("");

        JiraClient jiraClient = new JiraClient();

        try {
            // ═══════════════════════════════════════════════════════════════
            // FASE 1: Recupero Release e Bug da JIRA
            // ═══════════════════════════════════════════════════════════════
            logPhaseHeader(1, "Recupero Release e Bug Ticket da JIRA");

            List<Release> allReleases = jiraClient.fetchReleasesWithDate(Configuration.PROJECT_NAME);
            List<Release> selectedReleases = ReleaseSelector.selectFirstHalf(allReleases);
            List<BugTicket> allBugs = jiraClient.fetchResolvedBugTickets(Configuration.PROJECT_NAME);

            logger.info("  {}✓{} Release totali:       {}{}{}", GREEN, RESET, BOLD, allReleases.size(), RESET);
            logger.info("  {}✓{} Release selezionate:  {}{}{} ({}%)", GREEN, RESET, BOLD, selectedReleases.size(), RESET, Configuration.PERCENTAGE_TO_KEEP);
            logger.info("  {}✓{} Bug ticket risolti:   {}{}{}", GREEN, RESET, BOLD, allBugs.size(), RESET);
            logger.info("");

            // ═══════════════════════════════════════════════════════════════
            // FASE 2: Clone/Apertura Git + Mapping Release → Commit
            // ═══════════════════════════════════════════════════════════════
            logPhaseHeader(2, "Apertura Git e mapping Release → Commit");

            git.GitManager gitManager = new git.GitManager();
            try (org.eclipse.jgit.lib.Repository repository = gitManager.openOrCloneRepository()) {
                Map<Release, RevCommit> releaseCommitMap = git.ReleaseMapper.mapReleasesToCommits(repository, selectedReleases);

                for (Map.Entry<Release, RevCommit> entry : releaseCommitMap.entrySet()) {
                    logger.info("  {}•{} {} → {}{}{}",
                            DIM, RESET, entry.getKey().name(),
                            CYAN, entry.getValue().getId().abbreviate(8).name(), RESET);
                }
                logger.info("  {}✓{} Mappate {}{}/{}{} release", GREEN, RESET, BOLD, releaseCommitMap.size(), selectedReleases.size(), RESET);
                logger.info("");

                // ═══════════════════════════════════════════════════════════
                // FASI 3+5: Metriche Statiche + Code Smells (PMD)
                // ═══════════════════════════════════════════════════════════
                logPhaseHeader(3, "Metriche Statiche (JavaParser) + Code Smells (PMD)");

                List<JavaClass> datasetRows = new ArrayList<>();

                for (Map.Entry<Release, RevCommit> entry : releaseCommitMap.entrySet()) {
                    Release release = entry.getKey();
                    RevCommit commit = entry.getValue();

                    Map<String, String> javaFiles = GitFileExtractor.extractJavaFilesFromCommit(repository, commit);

                    for (Map.Entry<String, String> fileEntry : javaFiles.entrySet()) {
                        String path = fileEntry.getKey();
                        String content = fileEntry.getValue();

                        int[] metrics = StaticMetricCalculator.calculateStaticMetrics(content);

                        JavaClass javaClass = new JavaClass(release, path);
                        javaClass.setLoc(metrics[0]);
                        javaClass.setWmc(metrics[1]);
                        javaClass.setNom(metrics[2]);
                        javaClass.setNof(metrics[3]);
                        javaClass.setDit(metrics[4]);

                        datasetRows.add(javaClass);
                    }

                    metrics.SmellCalculator.enrichWithSmells(javaFiles, datasetRows, release);
                    logger.info("  {}•{} Release {}{}{}: {} file, PMD completato", DIM, RESET, BOLD, release.name(), RESET, javaFiles.size());
                }
                logger.info("  {}✓{} Generate {}{}{} entry (Classi × Release)", GREEN, RESET, BOLD, datasetRows.size(), RESET);
                logger.info("");

                // ═══════════════════════════════════════════════════════════
                // FASE 4: Metriche Dinamiche (storia Git)
                // ═══════════════════════════════════════════════════════════
                logPhaseHeader(4, "Metriche Dinamiche dalla storia dei Commit");

                GitMetricsEnricher.enrichWithDynamicMetrics(
                        repository, releaseCommitMap, selectedReleases, datasetRows);
                logger.info("");

                // ═══════════════════════════════════════════════════════════
                // FASE 6: Etichettatura Bugginess (Proportion + SZZ)
                // ═══════════════════════════════════════════════════════════
                logPhaseHeader(6, "Etichettatura Bugginess (Proportion + SZZ)");

                BugginessLabeler.labelBugginess(
                        repository, allReleases, selectedReleases, allBugs, datasetRows);

                // ═══════════════════════════════════════════════════════════
                // FASE 7: Esportazione in CSV
                // ═══════════════════════════════════════════════════════════
                logPhaseHeader(7, "Esportazione Dataset CSV");
                
                // Creazione cartella output se non esiste
                java.nio.file.Path outPath = java.nio.file.Paths.get(Configuration.CSV_OUTPUT_PATH);
                if (outPath.getParent() != null) {
                    java.nio.file.Files.createDirectories(outPath.getParent());
                }

                csv.DatasetExporter.exportToCSV(datasetRows, Configuration.CSV_OUTPUT_PATH);
                logger.info("");
            }

            // ═══════════════════════════════════════════════════════════
            //  MILESTONE 2 — Classifier Accuracy
            // ═══════════════════════════════════════════════════════════

            // ═══════════════════════════════════════════════════════════
            logPhaseHeader(8, "Conversione Dataset CSV → ARFF (Weka)");

            weka.core.Instances arffDataset = weka.ArffConverter.convertCsvToArff(
                    Configuration.CSV_OUTPUT_PATH, Configuration.ARFF_OUTPUT_PATH);
            logger.info("");

            // ═══════════════════════════════════════════════════════════
            logPhaseHeader(9, "Baseline — 10 times 10-fold CV (No FS, No Bal)");

            // Lista globale che accumula TUTTI i risultati delle varie combinazioni
            java.util.List<weka.EvaluationResult> allResults = new java.util.ArrayList<>();

            // Fase 9: FeatureSelection="No", Balancing="No" (Baseline)
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "No", "No"));
            logger.info("");

            // ═══════════════════════════════════════════════════════════
            logPhaseHeader(10, "Feature Selection — InfoGain + Ranker");

            // Fase 10: FeatureSelection="InfoGain", Balancing="No"
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "InfoGain", "No"));
            logger.info("");

            // ═══════════════════════════════════════════════════════════
            logPhaseHeader(11, "Balancing — SMOTE & Under-Sampling");

            // Fase 11a: FeatureSelection="No", Balancing="SMOTE"
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "No", "SMOTE"));
            logger.info("");

            // Fase 11b: FeatureSelection="No", Balancing="UnderSampling"
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "No", "UnderSampling"));
            logger.info("");

            // Fase 11c: FeatureSelection="InfoGain", Balancing="SMOTE"
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "InfoGain", "SMOTE"));
            logger.info("");

            // Fase 11d: FeatureSelection="InfoGain", Balancing="UnderSampling"
            allResults.addAll(weka.CrossValidator.evaluateAll(arffDataset, "InfoGain", "UnderSampling"));
            logger.info("");

            // ═══════════════════════════════════════════════════════════
            // Esportazione cumulativa di tutti i 18 risultati (6 config × 3 classificatori)
            weka.ResultExporter.exportToCsv(allResults, Configuration.EVALUATION_RESULTS_PATH, Configuration.PROJECT_NAME);
            logger.info("");

            // ═══════════════════════════════════════════════════════════
            logPhaseHeader(13, "What-If Analysis (Milestone 3)");
            weka.WhatIfPredictor.runWhatIfAnalysis(arffDataset, "output/whatif_results.csv");
            logger.info("");

            logger.info("{}{}═══════════════════════════════════════════════════════════════{}", BOLD, GREEN, RESET);
            logger.info("{}{}   ✓ Pipeline completata con successo!                        {}", BOLD, GREEN, RESET);
            logger.info("{}{}═══════════════════════════════════════════════════════════════{}", BOLD, GREEN, RESET);

        } catch (Exception e) {
            logger.error("Si è verificato un errore critico durante l'esecuzione.", e);
        } finally {
            jiraClient.close();
        }
    }

    private static void logPhaseHeader(int phaseNum, String title) {
        logger.info("{}{}┌─────────────────────────────────────────────────────────────┐{}", BOLD, CYAN, RESET);
        logger.info("{}{}│  FASE {}  │  {}{}{}{}",
                BOLD, CYAN, phaseNum, RESET + BOLD, title, RESET, "");
        logger.info("{}{}└─────────────────────────────────────────────────────────────┘{}", BOLD, CYAN, RESET);
    }
}
