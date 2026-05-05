package weka;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weka.attributeSelection.AttributeSelection;
import weka.attributeSelection.InfoGainAttributeEval;
import weka.attributeSelection.Ranker;
import weka.classifiers.AbstractClassifier;
import weka.classifiers.Classifier;
import weka.classifiers.Evaluation;
import weka.classifiers.bayes.NaiveBayes;
import weka.classifiers.lazy.IBk;
import weka.classifiers.trees.RandomForest;
import weka.core.Instances;
import weka.filters.Filter;
import weka.filters.unsupervised.attribute.Remove;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Motore di valutazione 10 times 10-fold Cross Validation per la Milestone 2.
 *
 * <p>Questa classe esegue il ciclo completo di addestramento e valutazione
 * dei tre classificatori richiesti (RandomForest, NaiveBayes, IBk) sul dataset
 * ARFF prodotto dalla Fase 8, seguendo la metodologia "10 times 10-fold"
 * specificata nelle linee guida del corso ISW2.</p>
 *
 * <p>Architettura (ispirata al pattern di GaiaMeola/Progetto_ISW2):</p>
 * <ol>
 *   <li>Rimozione dell'attributo "Release" (non predittivo)</li>
 *   <li>Per ogni classificatore:
 *     <ol>
 *       <li>10 ripetizioni con seed diversi (per stabilità statistica)</li>
 *       <li>Per ciascuna: 10 fold stratificati (trainCV / testCV)</li>
 *       <li>Per ciascun fold: training, valutazione, calcolo NPofB20</li>
 *     </ol>
 *   </li>
 *   <li>Media delle 100 iterazioni → un EvaluationResult per classificatore</li>
 * </ol>
 */
public class CrossValidator {

    private static final Logger logger = LoggerFactory.getLogger(CrossValidator.class);

    /** Seed base per la riproducibilità (lo stesso usato da GaiaMeola). */
    private static final int SEED = 42;

    /** Numero di ripetizioni (outer loop). */
    private static final int REPEATS = 10;

    /** Numero di fold per ogni ripetizione (inner loop). */
    private static final int FOLDS = 10;

    private CrossValidator() { }

    /**
     * Esegue la 10x10-fold CV su tutti e tre i classificatori.
     *
     * @param dataset Il dataset ARFF con l'attributo Release ancora presente
     * @param featureSelection Tipo di feature selection ("No" per la Fase 9)
     * @param balancing Tipo di balancing ("No" per la Fase 9)
     * @return Lista di EvaluationResult, uno per ogni classificatore
     * @throws Exception Se Weka incontra errori durante l'addestramento
     */
    public static List<EvaluationResult> evaluateAll(Instances dataset,
                                                      String featureSelection,
                                                      String balancing) throws Exception {
        // ─── 1. Pulizia: rimuoviamo Release ────────────────────────────
        Instances cleanData = removeAttribute(dataset, "Release");
        logger.info("  ML     | Dataset pulito: {} istanze, {} attributi (Release rimossa)",
                cleanData.numInstances(), cleanData.numAttributes());

        // ─── 2. Definizione dei classificatori ─────────────────────────
        // Usiamo una LinkedHashMap per mantenere l'ordine di inserimento
        Map<String, Classifier> classifiers = new LinkedHashMap<>();

        RandomForest rf = new RandomForest();
        rf.setNumIterations(100);
        rf.setSeed(SEED);
        classifiers.put("RandomForest", rf);

        classifiers.put("NaiveBayes", new NaiveBayes());

        classifiers.put("IBk", new IBk(3));

        // ─── 3. Esecuzione 10x10-fold per ogni classificatore ─────────
        List<EvaluationResult> results = new ArrayList<>();

        for (Map.Entry<String, Classifier> entry : classifiers.entrySet()) {
            String clsName = entry.getKey();
            Classifier cls = entry.getValue();

            logger.info("  ML     | ▶ Avvio valutazione: {} [FS={}, Bal={}] ({}x{}-fold CV)",
                    clsName, featureSelection, balancing, REPEATS, FOLDS);

            EvaluationResult result = evaluateSingleClassifier(
                    clsName, cls, cleanData, featureSelection, balancing);

            results.add(result);

            logger.info("  ML     | ✓ {} completato: {}", clsName, result);
        }

        return results;
    }

    /**
     * Esegue la 10x10-fold CV per un singolo classificatore.
     */
    private static EvaluationResult evaluateSingleClassifier(String clsName,
                                                              Classifier cls,
                                                              Instances data,
                                                              String featureSelection,
                                                              String balancing) throws Exception {
        int totalIterations = REPEATS * FOLDS;

        // Accumulatori per le medie
        double sumPrecision = 0;
        double sumRecall = 0;
        double sumAuc = 0;
        double sumKappa = 0;
        double sumNpofb20 = 0;
        // Accumulatori per metriche class-specific (solo Buggy=Yes)
        double sumPrecisionBuggy = 0;
        double sumRecallBuggy = 0;

        // ─── Outer loop: 10 ripetizioni ────────────────────────────────
        for (int rep = 0; rep < REPEATS; rep++) {
            // Mescolamento con seed diverso per ogni ripetizione
            Instances randomizedData = new Instances(data);
            randomizedData.randomize(new Random((long) SEED + rep));

            // Stratificazione: mantiene la stessa proporzione buggy/clean in ogni fold
            if (randomizedData.classAttribute().isNominal()) {
                randomizedData.stratify(FOLDS);
            }

            // ─── Inner loop: 10 fold ───────────────────────────────────
            for (int fold = 0; fold < FOLDS; fold++) {
                Instances trainSet = randomizedData.trainCV(FOLDS, fold);
                Instances testSet = randomizedData.testCV(FOLDS, fold);

                // ─── PREPROCESSING: Feature Selection (solo su trainSet) ───
                // La FS viene calcolata sul training set e poi applicata
                // identica al test set, per evitare data leakage.
                if (!"No".equals(featureSelection)) {
                    AttributeSelection selector = new AttributeSelection();
                    InfoGainAttributeEval eval = new InfoGainAttributeEval();
                    Ranker ranker = new Ranker();
                    // Soglia 0.01: tiene solo le feature con Information Gain > 1%
                    // Feature con IG ≤ 0.01 sono considerate "rumore" e vengono scartate
                    ranker.setThreshold(0.01);
                    selector.setEvaluator(eval);
                    selector.setSearch(ranker);
                    selector.SelectAttributes(trainSet);
                    trainSet = selector.reduceDimensionality(trainSet);
                    testSet = selector.reduceDimensionality(testSet);
                }

                // ─── PREPROCESSING: Balancing (solo su trainSet) ────────
                // Il balancing NON va mai applicato al testSet: il test
                // deve riflettere la distribuzione reale dei dati.
                if ("SMOTE".equals(balancing)) {
                    // SMOTE genera campioni sintetici della classe minoritaria
                    // interpolando tra le istanze reali più vicine (k=5 default).
                    // Questo porta la classe Buggy=Yes ad avere circa lo stesso
                    // numero di istanze della classe No.
                    try {
                        weka.filters.supervised.instance.SMOTE smote =
                                new weka.filters.supervised.instance.SMOTE();
                        smote.setInputFormat(trainSet);
                        trainSet = Filter.useFilter(trainSet, smote);
                    } catch (Exception e) {
                        // Se il fold ha troppo poche istanze della classe minoritaria
                        // (< 5, il minimo per SMOTE), saltiamo il balancing per questo fold
                        logger.debug("SMOTE non applicabile su questo fold: {}", e.getMessage());
                    }
                } else if ("UnderSampling".equals(balancing)) {
                    // SpreadSubsample riduce la classe maggioritaria per pareggiare
                    // la minoritaria. distributionSpread=1.0 significa rapporto 1:1
                    // tra le classi (es. se ci sono 100 Buggy, teniamo solo 100 Clean).
                    weka.filters.supervised.instance.SpreadSubsample under =
                            new weka.filters.supervised.instance.SpreadSubsample();
                    under.setDistributionSpread(1.0);
                    under.setInputFormat(trainSet);
                    trainSet = Filter.useFilter(trainSet, under);
                }

                // Crea una copia fresca del classificatore per questo fold
                Classifier clsCopy = AbstractClassifier.makeCopy(cls);
                clsCopy.buildClassifier(trainSet);

                // Valutazione standard di Weka
                Evaluation foldEval = new Evaluation(trainSet);
                foldEval.evaluateModel(clsCopy, testSet);

                // Calcolo NPofB20 (metrica custom)
                double npofb20 = computeNPofB20(clsCopy, testSet);

                // Indice della classe "Yes" per le metriche class-specific
                int yesIdx = testSet.classAttribute().indexOfValue("Yes");

                // Accumulo risultati weighted
                sumPrecision += foldEval.weightedPrecision();
                sumRecall += foldEval.weightedRecall();
                sumAuc += foldEval.weightedAreaUnderROC();
                sumKappa += foldEval.kappa();
                sumNpofb20 += npofb20;

                // Accumulo risultati class-specific (solo classe Buggy=Yes)
                // Gestione NaN: se nessuna istanza è predetta come "Yes",
                // Weka restituisce NaN per precision; in quel caso contiamo 0.
                double pBuggy = foldEval.precision(yesIdx);
                double rBuggy = foldEval.recall(yesIdx);
                sumPrecisionBuggy += Double.isNaN(pBuggy) ? 0.0 : pBuggy;
                sumRecallBuggy += Double.isNaN(rBuggy) ? 0.0 : rBuggy;
            }
        }

        // ─── Calcolo medie su 100 iterazioni ───────────────────────────
        EvaluationResult result = new EvaluationResult(clsName, featureSelection, balancing);
        result.setPrecision(sumPrecision / totalIterations);
        result.setRecall(sumRecall / totalIterations);
        result.setAuc(sumAuc / totalIterations);
        result.setKappa(sumKappa / totalIterations);
        result.setNpofb20(sumNpofb20 / totalIterations);
        result.setPrecisionBuggy(sumPrecisionBuggy / totalIterations);
        result.setRecallBuggy(sumRecallBuggy / totalIterations);

        return result;
    }

    /**
     * Calcola la metrica NPofB20 (Normalized Percentage of Bugs at top 20% LOC).
     *
     * <p>Questa è una metrica Effort-Aware (EAM) normalizzata.
     * Risponde alla domanda: "Se ispeziono il 20% delle righe di codice totali (LOC)
     * partendo dalle classi con densità di probabilità di bug più alta,
     * quanti dei bug reali trovo?"</p>
     *
     * <p>Algoritmo (dal paper di Falessi):</p>
     * <ol>
     *   <li>Per ogni istanza, otteniamo la probabilità predetta P("Buggy=Yes").</li>
     *   <li>Estraiamo la dimensione dell'istanza (attributo "LOC").</li>
     *   <li>Normalizziamo la probabilità: P / LOC (densità di probabilità).</li>
     *   <li>Ordiniamo le istanze per densità decrescente.</li>
     *   <li>Scorriamo la classifica accumulando i LOC ispezionati.</li>
     *   <li>Ci fermiamo quando LOC_accumulati >= 20% dei LOC_totali_del_test_set.</li>
     *   <li>Il risultato è: bugTrovati / bugTotali.</li>
     * </ol>
     *
     * @param trainedCls Classificatore già addestrato
     * @param test       Test set su cui calcolare la metrica
     * @return Il valore NPofB20 (0.0 se non ci sono bug nel test set)
     */
    public static double computeNPofB20(Classifier trainedCls, Instances test) throws Exception {
        int yesIndex = test.classAttribute().indexOfValue("Yes");
        weka.core.Attribute locAttr = test.attribute("LOC");
        if (locAttr == null) {
            throw new Exception("L'attributo 'LOC' non è stato trovato nel dataset. Necessario per NPofB20.");
        }

        // Struttura per salvare: [densità_prob, classe_reale, loc]
        List<double[]> scored = new ArrayList<>();
        double totalLocInTestSet = 0;
        int totalBuggy = 0;

        for (int i = 0; i < test.numInstances(); i++) {
            weka.core.Instance inst = test.instance(i);
            
            double[] distribution = trainedCls.distributionForInstance(inst);
            double predictedBuggyProb = distribution[yesIndex];
            
            double actualClass = inst.classValue();
            if (actualClass == yesIndex) {
                totalBuggy++;
            }

            // Estraiamo i LOC. Usiamo Math.max(1, loc) per evitare divisioni per zero.
            double loc = inst.value(locAttr);
            double safeLoc = Math.max(1.0, loc);
            totalLocInTestSet += loc;

            // Densità: P / LOC
            double density = predictedBuggyProb / safeLoc;
            
            scored.add(new double[]{density, actualClass, loc});
        }

        // Se non ci sono bug nel test set, restituiamo 0.0
        if (totalBuggy == 0) {
            return 0.0;
        }

        // Ordiniamo per DENSITÀ DECRESCENTE (P / LOC)
        scored.sort((a, b) -> Double.compare(b[0], a[0]));

        double thresholdLoc = totalLocInTestSet * 0.20;
        double accumulatedLoc = 0;
        int foundBuggy = 0;

        for (double[] item : scored) {
            double actualClass = item[1];
            double loc = item[2];

            // Aggiungiamo i LOC di questa classe allo sforzo totale
            accumulatedLoc += loc;

            // Se la classe ispezionata è buggy, l'abbiamo trovata!
            if (actualClass == yesIndex) {
                foundBuggy++;
            }

            // Se abbiamo raggiunto o superato il 20% dello sforzo totale, ci fermiamo
            if (accumulatedLoc >= thresholdLoc) {
                break;
            }
        }

        return (double) foundBuggy / totalBuggy;
    }

    // =========================================================================
    // Utility
    // =========================================================================

    /**
     * Rimuove un attributo dal dataset per nome.
     * Utilizzato per eliminare "Release" prima del training.
     */
    private static Instances removeAttribute(Instances data, String attributeName) throws Exception {
        int attrIndex = data.attribute(attributeName).index();

        Remove remove = new Remove();
        remove.setAttributeIndicesArray(new int[]{attrIndex});
        remove.setInputFormat(data);

        Instances filtered = Filter.useFilter(data, remove);

        // Dopo la rimozione, verifichiamo che il class index sia ancora corretto
        // (l'attributo "Buggy" deve rimanere come ultimo attributo / classe target)
        if (filtered.classIndex() < 0) {
            filtered.setClassIndex(filtered.numAttributes() - 1);
        }

        return filtered;
    }
}
