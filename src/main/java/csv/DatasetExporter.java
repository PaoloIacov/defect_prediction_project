package csv;

import com.opencsv.CSVWriter;
import com.opencsv.CSVWriterBuilder;
import com.opencsv.ICSVWriter;
import model.JavaClass;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.FileWriter;
import java.io.IOException;
import java.util.List;

/**
 * Esporta il dataset finale in formato CSV, idoneo per l'ingestione in Weka.
 * La colonna "Buggy" (variabile dipendente/classificatrice) è posizionata all'estrema destra.
 */
public class DatasetExporter {

    private static final Logger logger = LoggerFactory.getLogger(DatasetExporter.class);

    private DatasetExporter() { }

    /**
     * Scrive la lista di classi Java in un file .csv.
     *
     * @param dataset Lista di JavaClass (con metriche complete e label Buggy)
     * @param outputPath Path di destinazione (es. "output/dataset.csv")
     */
    public static void exportToCSV(List<JavaClass> dataset, String outputPath) {
        String[] header = {
                "Release",
                "ClassName",
                // Metriche Statiche
                "LOC", "WMC", "NOM", "NOF", "DIT",
                // Metriche Dinamiche — Base
                "NR", "NAuth", "NFix",
                "LOC_Added", "LOC_Deleted", "Churn", "CSS_Total",
                // Metriche Dinamiche — Diffusione Architetturale
                "ND", "NS",
                // Metriche Dinamiche — Esperienza Sviluppatori
                "EXP", "SEXP",
                // Metriche Dinamiche — Tempismo
                "Recency",
                // Metriche Dinamiche — Età
                "Age",
                // Metriche Code Smells
                "NSmells",
                // Label Weka (Sempre per ultima!)
                "Buggy"
        };

        logger.info("  Inizio esportazione dati CSV ({} righe)...", dataset.size());

        try (ICSVWriter writer = new CSVWriterBuilder(new FileWriter(outputPath))
                .withSeparator(';')
                .build()) {
            
            // Write Header
            writer.writeNext(header);

            // Write Data
            for (JavaClass jc : dataset) {
                String[] row = new String[]{
                        jc.getRelease().name(),
                        jc.getClassName(),
                        // Metriche Statiche
                        String.valueOf(jc.getLoc()),
                        String.valueOf(jc.getWmc()),
                        String.valueOf(jc.getNom()),
                        String.valueOf(jc.getNof()),
                        String.valueOf(jc.getDit()),
                        // Metriche Dinamiche — Base
                        String.valueOf(jc.getNr()),
                        String.valueOf(jc.getNAuth()),
                        String.valueOf(jc.getNFix()),
                        String.valueOf(jc.getLocAdded()),
                        String.valueOf(jc.getLocDeleted()),
                        String.valueOf(jc.getChurn()),
                        String.valueOf(jc.getCssTotal()),
                        // Metriche Dinamiche — Diffusione Architetturale
                        String.valueOf(jc.getNd()),
                        String.valueOf(jc.getNs()),
                        // Metriche Dinamiche — Esperienza Sviluppatori
                        String.valueOf(jc.getDevExperience()),
                        String.valueOf(jc.getSubsystemExperience()),
                        // Metriche Dinamiche — Tempismo
                        String.valueOf(jc.getRecencyDays()),
                        // Metriche Dinamiche — Età
                        String.valueOf(jc.getAgeInWeeks()),
                        // Code Smells
                        String.valueOf(jc.getNSmells()),
                        // Valore target formattato per algoritmi di pattern recognition ("Yes"/"No" è più standard per Weka di True/False)
                        jc.isBuggy() ? "Yes" : "No"
                };
                writer.writeNext(row);
            }

            logger.info("  {} Dataset esportato con successo in: {}", "\u001B[32m\u2713\u001B[0m", outputPath);

        } catch (IOException e) {
            logger.error("  Errore catastrofico durante la scrittura del file CSV: {}", e.getMessage(), e);
        }
    }
}
