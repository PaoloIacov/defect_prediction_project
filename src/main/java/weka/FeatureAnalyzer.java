package weka;

import org.apache.commons.math3.distribution.TDistribution;
import org.apache.commons.math3.stat.correlation.SpearmansCorrelation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weka.core.Attribute;
import weka.core.Instance;
import weka.core.Instances;

import java.io.FileWriter;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Analizza le feature del dataset calcolando medie per sottogruppo (A, B+, C)
 * e correlazioni di Spearman con NSmells e Defectiveness (Buggy).
 *
 * <p>Replica la tabella "Dataset Manipulation" del paper di Falessi.</p>
 */
public class FeatureAnalyzer {

    private static final Logger logger = LoggerFactory.getLogger(FeatureAnalyzer.class);

    private FeatureAnalyzer() {
    }

    /**
     * Esegue l'analisi completa delle feature e salva i risultati in CSV.
     *
     * @param datasetRaw Il dataset ARFF completo (con Release e Buggy).
     * @param csvOutputPath Percorso dove salvare il CSV di output.
     */
    public static void analyzeFeatures(Instances datasetRaw, String csvOutputPath) throws Exception {
        logger.info("");
        logger.info("  STATS  | ══════════════════════════════════════════════════════");
        logger.info("  STATS  | ▶ AVVIO ANALISI FEATURE (Dataset Manipulation)");

        // Rimuoviamo Release (stringa non utile per le statistiche)
        Instances data = WhatIfPredictor.removeAttribute(datasetRaw, "Release");

        // Indici chiave
        Attribute nSmellsAttr = data.attribute("NSmells");
        if (nSmellsAttr == null) {
            throw new Exception("Attributo 'NSmells' non trovato nel dataset!");
        }
        int smellIdx = nSmellsAttr.index();
        int classIdx = data.classIndex();
        int yesIdx = data.classAttribute().indexOfValue("Yes");

        // ─── Split in A, B+, C ──────────────────────────────────────────
        Instances datasetA = data;
        Instances datasetBplus = new Instances(data, 0);
        Instances datasetC = new Instances(data, 0);

        for (int i = 0; i < data.numInstances(); i++) {
            Instance inst = data.instance(i);
            if (inst.value(smellIdx) > 0) {
                datasetBplus.add(inst);
            } else {
                datasetC.add(inst);
            }
        }

        logger.info("  STATS  | Dataset: A={}, B+={}, C={}",
                datasetA.numInstances(), datasetBplus.numInstances(), datasetC.numInstances());

        // ─── Prepara array NSmells e Defectiveness per correlazione ─────
        double[] nSmellsArray = extractColumn(datasetA, smellIdx);
        double[] defectivenessArray = new double[datasetA.numInstances()];
        for (int i = 0; i < datasetA.numInstances(); i++) {
            defectivenessArray[i] = (datasetA.instance(i).classValue() == yesIdx) ? 1.0 : 0.0;
        }

        // ─── Calcola e scrivi CSV ───────────────────────────────────────
        SpearmansCorrelation spearman = new SpearmansCorrelation();

        // Raccogliamo le feature da analizzare (solo numeriche, escluso class e NSmells)
        List<Integer> featureIndices = new ArrayList<>();
        List<String> featureNames = new ArrayList<>();
        for (int i = 0; i < data.numAttributes(); i++) {
            if (i == classIdx) continue; // Escludi la colonna Buggy (è il target)
            if (data.attribute(i).isNumeric()) {
                featureIndices.add(i);
                featureNames.add(data.attribute(i).name());
            }
        }

        int n = datasetA.numInstances();

        try (FileWriter writer = new FileWriter(csvOutputPath)) {
            writer.write("Variable;Mean_A;Mean_Bplus;Mean_C;Corr_NSmells;Corr_Defectiveness\n");

            for (int f = 0; f < featureIndices.size(); f++) {
                int attrIdx = featureIndices.get(f);
                String name = featureNames.get(f);

                // Medie
                double meanA = computeMean(datasetA, attrIdx);
                double meanBplus = computeMean(datasetBplus, attrIdx);
                double meanC = computeMean(datasetC, attrIdx);

                // Correlazioni di Spearman + p-value
                double[] featureArray = extractColumn(datasetA, attrIdx);
                double corrSmells = safeSpearman(spearman, featureArray, nSmellsArray);
                double corrDefect = safeSpearman(spearman, featureArray, defectivenessArray);
                double pSmells = computePValue(corrSmells, n);
                double pDefect = computePValue(corrDefect, n);

                // Asterisco se p-value < 0.05 (statisticamente significativo)
                String starSmells = (pSmells < 0.05) ? "*" : "";
                String starDefect = (pDefect < 0.05) ? "*" : "";

                writer.write(String.format("%s;%.2f;%.2f;%.2f;%.2f%s;%.2f%s\n",
                        name, meanA, meanBplus, meanC,
                        corrSmells, starSmells, corrDefect, starDefect));

                logger.info("  STATS  | {}  Mean A={}, B+={}, C={} | ρ(NSmells)={}{}, ρ(Defect)={}{}",
                        name, String.format("%.1f", meanA), String.format("%.1f", meanBplus),
                        String.format("%.1f", meanC),
                        String.format("%.2f", corrSmells), starSmells,
                        String.format("%.2f", corrDefect), starDefect);
            }
        }

        logger.info("  STATS  | ✓ Feature analysis esportata in: {}", csvOutputPath);
        logger.info("  STATS  | ══════════════════════════════════════════════════════");
    }

    // ─── Utility ────────────────────────────────────────────────────────

    private static double computeMean(Instances data, int attrIdx) {
        double sum = 0;
        for (int i = 0; i < data.numInstances(); i++) {
            sum += data.instance(i).value(attrIdx);
        }
        return data.numInstances() == 0 ? 0 : sum / data.numInstances();
    }

    private static double[] extractColumn(Instances data, int attrIdx) {
        double[] col = new double[data.numInstances()];
        for (int i = 0; i < data.numInstances(); i++) {
            col[i] = data.instance(i).value(attrIdx);
        }
        return col;
    }

    /**
     * Calcola la correlazione di Spearman con protezione contro varianza zero.
     * Se tutti i valori di una colonna sono identici (es. NSmells = 0 in C),
     * la correlazione è matematicamente indefinita: restituiamo 0.0.
     */
    private static double safeSpearman(SpearmansCorrelation spearman, double[] x, double[] y) {
        try {
            double result = spearman.correlation(x, y);
            return Double.isNaN(result) ? 0.0 : result;
        } catch (Exception e) {
            return 0.0;
        }
    }

    /**
     * Calcola il p-value per una correlazione di Spearman usando la
     * T-Distribution di Student (come nel paper di Falessi e nel progetto GaiaMeola).
     *
     * Formula: t = rho * sqrt((n-2) / (1 - rho^2))
     * Il p-value è bilaterale (two-tailed).
     */
    private static double computePValue(double rho, int n) {
        if (n <= 2 || Math.abs(rho) >= 1.0) {
            return (Math.abs(rho) >= 1.0) ? 0.0 : 1.0;
        }
        double t = rho * Math.sqrt((n - 2.0) / (1.0 - rho * rho));
        TDistribution tDist = new TDistribution(n - 2);
        // Two-tailed p-value
        return 2.0 * (1.0 - tDist.cumulativeProbability(Math.abs(t)));
    }
}
