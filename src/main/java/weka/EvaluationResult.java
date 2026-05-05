package weka;

/**
 * Modello dati per i risultati di una singola iterazione di valutazione.
 *
 * <p>Ogni istanza rappresenta il risultato di UNA combinazione
 * (Classificatore × FeatureSelection × Balancing) mediata su tutte le 100
 * iterazioni della 10x10-fold Cross Validation.</p>
 *
 * <p>Le metriche vengono riportate in due varianti:</p>
 * <ul>
 *   <li><b>Weighted:</b> media pesata sulle due classi (Buggy e Clean).
 *       Utile per avere un quadro globale, ma dominata dalla classe maggioritaria.</li>
 *   <li><b>Class-Specific (Buggy):</b> calcolata solo sulla classe positiva (Buggy=Yes).
 *       È la metrica standard in letteratura di defect prediction.</li>
 * </ul>
 */
public class EvaluationResult {

    // ─── Identificazione della configurazione ──────────────────────────
    private final String classifier;
    private final String featureSelection;
    private final String balancing;

    // ─── Metriche Weighted (medie su 100 fold) ─────────────────────────
    private double precision;
    private double recall;
    private double auc;
    private double kappa;
    private double npofb20;

    // ─── Metriche Class-Specific: solo classe Buggy=Yes ────────────────
    private double precisionBuggy;
    private double recallBuggy;

    /**
     * Crea un risultato di valutazione per una specifica configurazione.
     *
     * @param classifier       Nome del classificatore (es. "RandomForest")
     * @param featureSelection Tipo di FS applicata (es. "No", "InfoGain")
     * @param balancing        Tipo di balancing applicato (es. "No", "SMOTE", "UnderSampling")
     */
    public EvaluationResult(String classifier, String featureSelection, String balancing) {
        this.classifier = classifier;
        this.featureSelection = featureSelection;
        this.balancing = balancing;
    }

    // ─── Getter ────────────────────────────────────────────────────────

    public String getClassifier() { return classifier; }
    public String getFeatureSelection() { return featureSelection; }
    public String getBalancing() { return balancing; }
    public double getPrecision() { return precision; }
    public double getRecall() { return recall; }
    public double getAuc() { return auc; }
    public double getKappa() { return kappa; }
    public double getNpofb20() { return npofb20; }
    public double getPrecisionBuggy() { return precisionBuggy; }
    public double getRecallBuggy() { return recallBuggy; }

    // ─── Setter ────────────────────────────────────────────────────────

    public void setPrecision(double precision) { this.precision = precision; }
    public void setRecall(double recall) { this.recall = recall; }
    public void setAuc(double auc) { this.auc = auc; }
    public void setKappa(double kappa) { this.kappa = kappa; }
    public void setNpofb20(double npofb20) { this.npofb20 = npofb20; }
    public void setPrecisionBuggy(double precisionBuggy) { this.precisionBuggy = precisionBuggy; }
    public void setRecallBuggy(double recallBuggy) { this.recallBuggy = recallBuggy; }

    @Override
    public String toString() {
        return String.format("[%s | FS=%s | Bal=%s] Prec=%.4f Rec=%.4f PrecBuggy=%.4f RecBuggy=%.4f AUC=%.4f Kappa=%.4f NPofB20=%.4f",
                classifier, featureSelection, balancing, precision, recall, precisionBuggy, recallBuggy, auc, kappa, npofb20);
    }
}
