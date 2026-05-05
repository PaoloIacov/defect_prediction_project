package metrics;

import model.JavaClass;
import jira.Release;
import net.sourceforge.pmd.PMDConfiguration;
import net.sourceforge.pmd.PmdAnalysis;
import net.sourceforge.pmd.lang.LanguageRegistry;
import net.sourceforge.pmd.lang.document.FileCollector;
import net.sourceforge.pmd.lang.document.FileId;
import net.sourceforge.pmd.reporting.Report;
import net.sourceforge.pmd.reporting.RuleViolation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Map;

/**
 * Gestisce l'individuazione dei Code Smells per il calcolo della features NSmells
 * caricando le stringhe del codice lette da Git direttamente nel motore PMD in-memory.
 */
public class SmellCalculator {

    private static final Logger logger = LoggerFactory.getLogger(SmellCalculator.class);

    private SmellCalculator() { }

    /**
     * Esegue l'analisi PMD sulle classi e salva in JavaClass il numero di NSmells trovati.
     * 
     * @param javaFiles Mappa <Path, SourceCode>
     * @param datasetRows Intero dataset processato finora
     * @param currentRelease La release in esame
     */
    public static void enrichWithSmells(Map<String, String> javaFiles, List<JavaClass> datasetRows, Release currentRelease) {
        if (javaFiles == null || javaFiles.isEmpty()) return;

        PMDConfiguration config = new PMDConfiguration();
        // Configuriamo una versione sicura compatibile con ZooKeeper
        config.setDefaultLanguageVersion(LanguageRegistry.PMD.getLanguageVersionById("java", "17"));
        config.prependAuxClasspath("target/classes");

        // Caricamento dei 3 rulesets ottimali per Defect Prediction e Best Practices
        config.addRuleSet("category/java/design.xml");
        config.addRuleSet("category/java/errorprone.xml");
        config.addRuleSet("category/java/bestpractices.xml");

        try (PmdAnalysis pmd = PmdAnalysis.create(config)) {
            FileCollector collector = pmd.files();
            
            for (Map.Entry<String, String> fileEntry : javaFiles.entrySet()) {
                // Inietta il file testuale puramente in memoria
                FileId fileId = FileId.fromPathLikeString(fileEntry.getKey());
                collector.addSourceFile(fileId, fileEntry.getValue());
            }

            // Avvio analisi PMD massiva
            Report report = pmd.performAnalysisAndCollectReport();

            // Mappa le violazioni agli oggetti JavaClass appartenenti alla release corrente
            for (RuleViolation violation : report.getViolations()) {
                String path = violation.getFileId().getOriginalPath();
                
                for (JavaClass jc : datasetRows) {
                    if (jc.getRelease().equals(currentRelease) && jc.getClassName().equals(path)) {
                        jc.incrementNSmells();
                        break;
                    }
                }
            }
            logger.info("  PMD Report Release {}: trovati {} code smells distribuiti nei file.", 
                        currentRelease.name(), report.getViolations().size());

            if (!report.getProcessingErrors().isEmpty()) {
                logger.debug("  Errori di parsing PMD minori scartati: {}", report.getProcessingErrors().size());
            }

        } catch (Exception e) {
            logger.error("Eccezione grave durante l'analisi PMD per " + currentRelease.name(), e);
        }
    }
}
