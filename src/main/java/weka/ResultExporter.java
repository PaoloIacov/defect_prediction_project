package weka;

import com.opencsv.CSVWriterBuilder;
import com.opencsv.ICSVWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileWriter;
import java.io.IOException;
import java.util.List;

/**
 * Esporta i risultati della valutazione ML in formato CSV.
 *
 * <p>Il CSV prodotto contiene una riga per ogni combinazione testata
 * (Classificatore × FeatureSelection × Balancing) con le metriche medie
 * calcolate sulla 10x10-fold Cross Validation.</p>
 *
 * <p>Formato CSV:</p>
 * <pre>
 * Dataset;Classifier;FeatureSelection;Balancing;Precision;Recall;AUC;Kappa;NPofB20
 * </pre>
 */
public class ResultExporter {

    private static final Logger logger = LoggerFactory.getLogger(ResultExporter.class);

    private ResultExporter() { }

    /**
     * Esporta la lista di risultati in un file CSV.
     *
     * @param results    Lista di EvaluationResult da esportare
     * @param outputPath Path del file CSV di output (es. "output/evaluation_results.csv")
     * @param datasetName Nome del dataset (es. "ZOOKEEPER")
     */
    public static void exportToCsv(List<EvaluationResult> results,
                                    String outputPath,
                                    String datasetName) {
        String[] header = {
                "Dataset",
                "Classifier",
                "FeatureSelection",
                "Balancing",
                "Precision",
                "Recall",
                "Precision_Buggy",
                "Recall_Buggy",
                "AUC",
                "Kappa",
                "NPofB20"
        };

        logger.info("  Risultati | Esportazione {} risultati in: {}", results.size(), outputPath);

        try (ICSVWriter writer = new CSVWriterBuilder(new FileWriter(outputPath))
                .withSeparator(';')
                .build()) {

            writer.writeNext(header);

            for (EvaluationResult r : results) {
                String[] row = {
                        datasetName,
                        r.getClassifier(),
                        r.getFeatureSelection(),
                        r.getBalancing(),
                        String.format("%.4f", r.getPrecision()),
                        String.format("%.4f", r.getRecall()),
                        String.format("%.4f", r.getPrecisionBuggy()),
                        String.format("%.4f", r.getRecallBuggy()),
                        String.format("%.4f", r.getAuc()),
                        String.format("%.4f", r.getKappa()),
                        String.format("%.4f", r.getNpofb20())
                };
                writer.writeNext(row);
            }

            logger.info("  Risultati | ✓ CSV esportato con successo");

        } catch (IOException e) {
            logger.error("  Risultati | Errore durante l'esportazione CSV: {}", e.getMessage(), e);
        }
    }
}
