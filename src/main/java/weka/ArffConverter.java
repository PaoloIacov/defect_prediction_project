package weka;

import config.Configuration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weka.core.Attribute;
import weka.core.DenseInstance;
import weka.core.Instances;
import weka.core.converters.ArffSaver;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Converte il dataset CSV prodotto dalla Milestone 1 nel formato ARFF richiesto da Weka.
 *
 * <p>Operazioni chiave:</p>
 * <ul>
 *   <li>Mantiene "Release" come attributo numerico (indice intero della release,
 *       necessario per lo split Walk-Forward nella Fase 9).</li>
 *   <li>Rimuove "ClassName" (stringa non-predittiva, non utile al classificatore).</li>
 *   <li>Converte tutte le metriche in attributi numerici.</li>
 *   <li>Dichiara "Buggy" come attributo nominale {Yes, No} (classe target).</li>
 * </ul>
 */
public class ArffConverter {

    private static final Logger logger = LoggerFactory.getLogger(ArffConverter.class);

    /** Indice (0-based) della colonna "ClassName" nel CSV — seconda colonna. */
    private static final int CLASSNAME_COL_INDEX = 1;

    /** Indice (0-based) della colonna "Buggy" nel CSV — ultima colonna. */
    private static final int BUGGY_COL_INDEX = 21;

    private ArffConverter() { }

    /**
     * Legge il CSV dalla Milestone 1 e lo converte in un file ARFF salvato su disco.
     *
     * @param csvPath  Path del file CSV di input (es. "output/dataset.csv")
     * @param arffPath Path del file ARFF di output (es. "output/dataset.arff")
     * @return L'oggetto Instances di Weka (utilizzabile direttamente nelle fasi successive)
     * @throws IOException Se ci sono problemi di lettura/scrittura file
     */
    public static Instances convertCsvToArff(String csvPath, String arffPath) throws IOException {
        logger.info("  Fase 8 | Inizio conversione CSV → ARFF");
        logger.info("  Fase 8 | Input:  {}", csvPath);
        logger.info("  Fase 8 | Output: {}", arffPath);

        // ─── 1. Lettura del CSV ────────────────────────────────────────────
        List<String[]> rawRows = readCsv(csvPath);
        String[] csvHeader = rawRows.get(0);
        List<String[]> dataRows = rawRows.subList(1, rawRows.size());

        logger.info("  Fase 8 | Lette {} righe dati, {} colonne CSV", dataRows.size(), csvHeader.length);

        // ─── 2. Costruzione degli Attributi Weka ───────────────────────────
        //
        // Per ogni colonna del CSV, decidiamo il tipo Weka:
        //   - "ClassName" → SKIP (rimossa, stringa non predittiva)
        //   - "Buggy"     → Nominale {Yes, No}
        //   - "Release"   → Numerico (indice release per il Walk-Forward)
        //   - Tutto il resto → Numerico
        //
        ArrayList<Attribute> attributes = new ArrayList<>();
        List<Integer> csvToArffMapping = new ArrayList<>(); // indici CSV che manteniamo

        for (int i = 0; i < csvHeader.length; i++) {
            String colName = cleanQuotes(csvHeader[i]);

            if (i == CLASSNAME_COL_INDEX) {
                // Salta ClassName
                continue;
            }

            if (i == BUGGY_COL_INDEX) {
                // Attributo nominale per la classe target
                List<String> buggyValues = Arrays.asList("Yes", "No");
                attributes.add(new Attribute(colName, buggyValues));
            } else if ("Release".equalsIgnoreCase(colName)) {
                // Release la convertiamo da nome testuale a indice numerico
                // Questo è cruciale per il Walk-Forward: ci permette di filtrare
                // le istanze per release senza doverle cercare come stringhe.
                attributes.add(new Attribute(colName));
            } else {
                // Metrica numerica standard
                attributes.add(new Attribute(colName));
            }

            csvToArffMapping.add(i);
        }

        // ─── 3. Creazione dell'oggetto Instances ───────────────────────────
        Instances dataset = new Instances(Configuration.PROJECT_NAME + "_DefectPrediction",
                attributes, dataRows.size());

        // L'ultimo attributo (Buggy) è la classe target
        dataset.setClassIndex(dataset.numAttributes() - 1);

        // ─── 4. Mapping Release → Indice numerico ─────────────────────────
        // Costruiamo una mappa ordinata delle release uniche presenti nel CSV
        // per trasformare il nome testuale (es. "3.4.5") in un indice intero (es. 17).
        List<String> uniqueReleases = new ArrayList<>();
        for (String[] row : dataRows) {
            String relName = cleanQuotes(row[0]);
            if (!uniqueReleases.contains(relName)) {
                uniqueReleases.add(relName);
            }
        }
        logger.info("  Fase 8 | Release trovate nel CSV: {} ({})", uniqueReleases.size(),
                String.join(", ", uniqueReleases));

        // ─── 5. Popolamento delle istanze ──────────────────────────────────
        int skippedRows = 0;
        for (String[] row : dataRows) {
            try {
                double[] values = new double[attributes.size()];

                for (int arffIdx = 0; arffIdx < csvToArffMapping.size(); arffIdx++) {
                    int csvIdx = csvToArffMapping.get(arffIdx);
                    String cellValue = cleanQuotes(row[csvIdx]);

                    if (csvIdx == BUGGY_COL_INDEX) {
                        // Nominale: "Yes" → indice 0, "No" → indice 1
                        values[arffIdx] = attributes.get(arffIdx).indexOfValue(cellValue);
                    } else if ("Release".equalsIgnoreCase(cleanQuotes(csvHeader[csvIdx]))) {
                        // Release: convertiamo il nome nell'indice intero (1-based)
                        values[arffIdx] = uniqueReleases.indexOf(cellValue) + 1;
                    } else {
                        // Numerico standard
                        values[arffIdx] = Double.parseDouble(cellValue);
                    }
                }

                dataset.add(new DenseInstance(1.0, values));
            } catch (NumberFormatException e) {
                skippedRows++;
            }
        }

        if (skippedRows > 0) {
            logger.warn("  Fase 8 | {} righe saltate per errori di parsing", skippedRows);
        }

        // ─── 6. Salvataggio su disco in formato ARFF ───────────────────────
        ArffSaver saver = new ArffSaver();
        saver.setInstances(dataset);
        saver.setFile(new File(arffPath));
        saver.writeBatch();

        logger.info("  Fase 8 | ✓ Conversione completata: {} istanze, {} attributi",
                dataset.numInstances(), dataset.numAttributes());
        logger.info("  Fase 8 | ✓ File ARFF salvato in: {}", arffPath);

        return dataset;
    }

    // =========================================================================
    // Metodi Privati
    // =========================================================================

    /**
     * Legge un file CSV con separatore ';' e restituisce tutte le righe come array di stringhe.
     */
    private static List<String[]> readCsv(String path) throws IOException {
        List<String[]> rows = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = br.readLine()) != null) {
                // Il nostro CSV usa ';' come separatore (impostato da OpenCSV)
                String[] fields = line.split(";", -1);
                rows.add(fields);
            }
        }
        return rows;
    }

    /**
     * Rimuove le virgolette attorno ai valori CSV (es. "3.4.5" → 3.4.5).
     */
    private static String cleanQuotes(String value) {
        if (value == null) return "";
        return value.replace("\"", "").trim();
    }
}
