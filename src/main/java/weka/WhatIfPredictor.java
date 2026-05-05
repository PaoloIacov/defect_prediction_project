package weka;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weka.classifiers.Classifier;
import weka.classifiers.trees.RandomForest;
import weka.core.Instance;
import weka.core.Instances;
import weka.filters.Filter;
import weka.filters.supervised.instance.SMOTE;
import weka.filters.unsupervised.attribute.Remove;

import java.io.FileWriter;
import java.io.IOException;

/**
 * Esegue la What-If Analysis (Milestone 3).
 *
 * <p>Risponde alla domanda: "Quanti bug avremmo potuto prevenire se avessimo
 * azzerato i code smell (NSmells = 0)?"</p>
 */
public class WhatIfPredictor {

    private static final Logger logger = LoggerFactory.getLogger(WhatIfPredictor.class);

    private WhatIfPredictor() {
    }

    public static void runWhatIfAnalysis(Instances datasetRaw, String csvOutputPath) throws Exception {
        logger.info("");
        logger.info("  ML     | ══════════════════════════════════════════════════════");
        logger.info("  ML     | ▶ AVVIO WHAT-IF ANALYSIS (MILESTONE 3)");

        // 1. Preprocessing di base (Dataset A)
        // Rimuoviamo la stringa "Release" come facciamo in CrossValidator
        Instances datasetA = removeAttribute(datasetRaw, "Release");

        // Assicuriamoci che l'attributo NSmells esista
        weka.core.Attribute nSmellsAttr = datasetA.attribute("NSmells");
        if (nSmellsAttr == null) {
            throw new Exception("Attributo 'NSmells' non trovato nel dataset!");
        }
        int smellIdx = nSmellsAttr.index();
        int classIdx = datasetA.classIndex();
        int yesIdx = datasetA.classAttribute().indexOfValue("Yes");

        // 2. Creazione Header vuoti
        Instances datasetBplus = new Instances(datasetA, 0);
        Instances datasetC = new Instances(datasetA, 0);

        // 3. Popolamento B+ (Smell > 0) e C (Smell == 0)
        for (int i = 0; i < datasetA.numInstances(); i++) {
            Instance inst = datasetA.instance(i);
            if (inst.value(smellIdx) > 0) {
                datasetBplus.add(inst);
            } else {
                datasetC.add(inst);
            }
        }

        // 4. Creazione B (copia di B+ con Smell forzati a 0)
        Instances datasetB = new Instances(datasetBplus);
        for (int i = 0; i < datasetB.numInstances(); i++) {
            datasetB.instance(i).setValue(smellIdx, 0.0);
        }

        logger.info("  ML     | Dimensioni Dataset: A={}, B+={}, C={}, B={}",
                datasetA.numInstances(), datasetBplus.numInstances(), datasetC.numInstances(), datasetB.numInstances());

        // 5. Training del BClassifier su A (RandomForest + SMOTE, no FS)
        logger.info("  ML     | Addestramento BClassifier (RandomForest + SMOTE) su Dataset A...");
        Instances trainSet = new Instances(datasetA);
        
        // Applichiamo SMOTE
        SMOTE smote = new SMOTE();
        smote.setInputFormat(trainSet);
        trainSet = Filter.useFilter(trainSet, smote);

        // Costruiamo RandomForest
        RandomForest rf = new RandomForest();
        rf.setNumIterations(100);
        rf.setSeed(42);
        rf.buildClassifier(trainSet);
        logger.info("  ML     | Addestramento completato.");

        // 6. Esecuzione Predizioni
        PredictionSummary sumA = predictDataset("A", datasetA, rf, yesIdx);
        PredictionSummary sumBplus = predictDataset("B+", datasetBplus, rf, yesIdx);
        PredictionSummary sumB = predictDataset("B", datasetB, rf, yesIdx);
        PredictionSummary sumC = predictDataset("C", datasetC, rf, yesIdx);

        // 7. Esportazione CSV
        exportToCsv(sumA, sumBplus, sumB, sumC, csvOutputPath);
        logger.info("  ML     | ✓ What-If Analysis esportata in: {}", csvOutputPath);
        logger.info("  ML     | ══════════════════════════════════════════════════════");
    }

    private static PredictionSummary predictDataset(String name, Instances data, Classifier model, int yesIdx) throws Exception {
        int actualBuggy = 0;
        int predictedBuggy = 0;

        for (int i = 0; i < data.numInstances(); i++) {
            Instance inst = data.instance(i);

            // Conto bug reali
            if (inst.classValue() == yesIdx) {
                actualBuggy++;
            }

            // Conto bug predetti dal modello
            double pred = model.classifyInstance(inst);
            if (pred == yesIdx) {
                predictedBuggy++;
            }
        }
        return new PredictionSummary(name, actualBuggy, predictedBuggy);
    }

    private static void exportToCsv(PredictionSummary a, PredictionSummary bp, PredictionSummary b, PredictionSummary c, String path) {
        try (FileWriter writer = new FileWriter(path)) {
            writer.write("Dataset,A,E\n"); // A = Actual, E = Expected/Predicted
            writer.write(a.name + "," + a.actualBuggy + "," + a.predictedBuggy + "\n");
            writer.write(bp.name + "," + bp.actualBuggy + "," + bp.predictedBuggy + "\n");
            // Per il dataset B (manipolato), i bug "Reali" non hanno senso logico perché è uno scenario finto
            writer.write(b.name + ",," + b.predictedBuggy + "\n");
            writer.write(c.name + "," + c.actualBuggy + "," + c.predictedBuggy + "\n");
            
            // Calcolo Outcomes aggiuntivi
            int preventedTotal = bp.actualBuggy - b.predictedBuggy;
            double preventedProportion = ((double) preventedTotal / a.actualBuggy) * 100.0;
            double preventedOutPreventable = ((double) preventedTotal / bp.actualBuggy) * 100.0;
            
            writer.write("\n");
            writer.write("--- OUTCOMES ---\n");
            writer.write("In total (Bug prevenuti)," + preventedTotal + "\n");
            writer.write(String.format("In proportion (su totale A),%.2f%%\n", preventedProportion));
            writer.write(String.format("Out of preventable ones (su totale B+),%.2f%%\n", preventedOutPreventable));
            
        } catch (IOException e) {
            logger.error("Errore durante esportazione WhatIf CSV", e);
        }
    }

    static Instances removeAttribute(Instances data, String attributeName) throws Exception {
        weka.core.Attribute attr = data.attribute(attributeName);
        if (attr == null) return data; // Se non esiste, non fare nulla

        Remove remove = new Remove();
        remove.setAttributeIndicesArray(new int[]{attr.index()});
        remove.setInputFormat(data);
        return Filter.useFilter(data, remove);
    }

    // POJO interno per risultati
    private static class PredictionSummary {
        String name;
        int actualBuggy;
        int predictedBuggy;

        PredictionSummary(String name, int actualBuggy, int predictedBuggy) {
            this.name = name;
            this.actualBuggy = actualBuggy;
            this.predictedBuggy = predictedBuggy;
        }
    }
}
