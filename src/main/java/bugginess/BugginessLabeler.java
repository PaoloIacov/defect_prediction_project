package bugginess;

import jira.BugTicket;
import jira.Release;
import model.JavaClass;
import org.eclipse.jgit.lib.Repository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;

/**
 * Orchestratore della Fase 6: etichettatura bugginess.
 *
 * Combina i risultati di {@link BugLinker} (commit→ticket→file) e
 * {@link ProportionCalculator} (stima IV con Proportion) per produrre
 * un indice {@code Map<String, Set<String>>} (releaseName → set di path buggy)
 * e applicare la label {@code buggy = true} agli oggetti {@link JavaClass}
 * del dataset.
 *
 * Algoritmo SZZ semplificato:
 * 1. Per ogni ticket con Fix Version nota, determinare IV (da AV o da Proportion).
 * 2. I file toccati nei commit di fix sono buggy in tutte le release [IV, FV).
 * 3. Applicare la label sulle JavaClass del dataset.
 */
public class BugginessLabeler {

    private static final Logger logger = LoggerFactory.getLogger(BugginessLabeler.class);

    // Codici ANSI per colorare l'output del terminale
    private static final String ANSI_RESET  = "\u001B[0m";
    private static final String ANSI_BOLD   = "\u001B[1m";
    private static final String ANSI_GREEN  = "\u001B[32m";
    private static final String ANSI_YELLOW = "\u001B[33m";
    private static final String ANSI_CYAN   = "\u001B[36m";
    private static final String ANSI_RED    = "\u001B[31m";
    private static final String ANSI_DIM    = "\u001B[2m";

    private BugginessLabeler() { }

    /**
     * Punto di ingresso principale della Fase 6.
     *
     * @param repository        Il repository JGit aperto
     * @param allReleases       Tutte le release ordinate cronologicamente (non solo le selezionate)
     * @param selectedReleases  Le release del dataset (primo 33%)
     * @param allBugs           Tutti i ticket bug risolti da JIRA
     * @param datasetRows       Le JavaClass prodotte dalle fasi 3-5 (verranno etichettate in-place)
     */
    public static void labelBugginess(
            Repository repository,
            List<Release> allReleases,
            List<Release> selectedReleases,
            List<BugTicket> allBugs,
            List<JavaClass> datasetRows
    ) throws IOException {

        // === STEP 1: Linking commit → ticket (SZZ-like) ===
        logStep(1, "Linking commit → ticket JIRA (SZZ Base + Euristica)");

        // Collega commit ai ticket: mappa ticketKey → set di file toccati
        Map<String, Set<String>> touchedFilesByTicket = BugLinker.linkCommitsToTickets(repository, allBugs);

        // === STEP 2: Calcolo Proportion (P) ===
        logStep(2, "Calcolo del fattore Proportion (P)");

        ProportionCalculator proportion = new ProportionCalculator(allReleases);
        proportion.computeProportion(allBugs);

        // === STEP 3: Costruzione indice bugginess per release ===
        logStep(3, "Costruzione indice bugginess [IV, FV) per ogni ticket");

        // Set dei nomi delle release selezionate (per filtrare solo quelle nel dataset)
        Set<String> selectedReleaseNames = new LinkedHashSet<>();
        for (Release r : selectedReleases) {
            selectedReleaseNames.add(r.name());
        }

        // Indice: nomRelease → Set di path buggy
        int[] skipReasons = new int[4]; // [0]=noFV, [1]=noCommit, [2]=noIV, [3]=ivGeFv
        int[] processedCounts = new int[2]; // [0]=withAV, [1]=withProportion
        Map<String, Set<String>> buggyIndex = buildBuggyIndex(
                allBugs, touchedFilesByTicket, proportion, selectedReleaseNames,
                skipReasons, processedCounts
        );

        // === STEP 4: Applicazione label sulle JavaClass ===
        logStep(4, "Applicazione label buggy sulle JavaClass del dataset");

        int buggyCount = applyLabels(datasetRows, buggyIndex);
        int notBuggyCount = datasetRows.size() - buggyCount;

        // === RIEPILOGO FINALE ===
        printSummary(allBugs.size(), touchedFilesByTicket.size(), proportion.getProportionP(),
                processedCounts, skipReasons, buggyIndex.size(), buggyCount, notBuggyCount, datasetRows.size());
    }

    // =========================================================================
    // Metodi interni
    // =========================================================================

    /**
     * Per ogni ticket, determina IV e FV e marca come buggy i file toccati
     * in tutte le release nell'intervallo [IV, FV).
     *
     * @param skipReasons     Array [noFV, noCommit, noIV, ivGeFv] — riempito in-place
     * @param processedCounts Array [withAV, withProportion] — riempito in-place
     */
    private static Map<String, Set<String>> buildBuggyIndex(
            List<BugTicket> allBugs,
            Map<String, Set<String>> touchedFilesByTicket,
            ProportionCalculator proportion,
            Set<String> selectedReleaseNames,
            int[] skipReasons,
            int[] processedCounts
    ) {
        Map<String, Set<String>> buggyIndex = new HashMap<>();

        for (BugTicket ticket : allBugs) {
            // Skip 1: ticket senza FV riconosciuta nella timeline
            int fvIndex = proportion.getFixVersionIndex(ticket);
            if (fvIndex == -1) {
                skipReasons[0]++;
                continue;
            }

            // Skip 2: ticket senza commit di fix linkati
            Set<String> touchedFiles = touchedFilesByTicket.get(ticket.key());
            if (touchedFiles == null || touchedFiles.isEmpty()) {
                skipReasons[1]++;
                continue;
            }

            // Determina IV (da AV oppure da Proportion)
            int ivIndex = proportion.getInjectedVersionIndex(ticket);

            // Skip 3: IV non calcolabile
            if (ivIndex == -1) {
                skipReasons[2]++;
                continue;
            }

            // Skip 4: IV >= FV (incoerenza logica: il bug sarebbe stato iniettato dopo il fix)
            if (ivIndex >= fvIndex) {
                skipReasons[3]++;
                continue;
            }

            // Ticket processato con successo
            if (ticket.hasAffectedVersions()) {
                processedCounts[0]++;
            } else {
                processedCounts[1]++;
            }

            // Marca i file come buggy in ogni release nell'intervallo [IV, FV)
            for (int releaseIdx = ivIndex; releaseIdx < fvIndex; releaseIdx++) {
                String releaseName = proportion.getReleaseName(releaseIdx);
                if (releaseName == null) continue;

                // Filtra: consideriamo solo le release nel nostro dataset (selezionate)
                if (!selectedReleaseNames.contains(releaseName)) continue;

                buggyIndex.computeIfAbsent(releaseName, k -> new LinkedHashSet<>())
                        .addAll(touchedFiles);
            }
        }

        return buggyIndex;
    }

    /**
     * Applica la label buggy=true a tutte le JavaClass il cui (release, path)
     * compare nell'indice bugginess.
     *
     * @return Numero di classi etichettate come buggy
     */
    private static int applyLabels(List<JavaClass> datasetRows, Map<String, Set<String>> buggyIndex) {
        int buggyCount = 0;

        for (JavaClass jc : datasetRows) {
            String releaseName = jc.getRelease().name();
            Set<String> buggyPaths = buggyIndex.get(releaseName);

            if (buggyPaths != null && buggyPaths.contains(jc.getClassName())) {
                jc.setBuggy(true);
                buggyCount++;
            }
        }
        return buggyCount;
    }

    // =========================================================================
    // Logging formattato
    // =========================================================================

    private static void logStep(int stepNum, String description) {
        logger.info("{}  ▸ Step {}/4:{} {}", ANSI_CYAN, stepNum, ANSI_RESET, description);
    }

    private static void printSummary(
            int totalTickets, int linkedTickets, double proportionP,
            int[] processed, int[] skipReasons,
            int releasesWithBuggy, int buggyCount, int notBuggyCount, int totalClasses
    ) {
        int totalSkipped = skipReasons[0] + skipReasons[1] + skipReasons[2] + skipReasons[3];
        int totalProcessed = processed[0] + processed[1];
        double buggyPct = totalClasses == 0 ? 0 : (100.0 * buggyCount / totalClasses);

        logger.info("");
        logger.info("{}╔══════════════════════════════════════════════════════════╗{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║              RIEPILOGO FASE 6 — BUGGINESS               ║{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}╠══════════════════════════════════════════════════════════╣{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{} {}SZZ Linking{}                                              {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_CYAN, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Ticket totali JIRA:              {}{}{}                    {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_BOLD, totalTickets, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Ticket con commit collegati:     {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN, linkedTickets, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}╠══════════════════════════════════════════════════════════╣{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{} {}Proportion{}                                                {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_CYAN, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  P (Total Proportion):            {}{}{}                  {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_BOLD, String.format("%.4f", proportionP), ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}╠══════════════════════════════════════════════════════════╣{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{} {}Ticket processati{}                                         {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Con AV (IV = min AV):            {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN, processed[0], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Con Proportion (IV stimata):     {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN, processed[1], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Totale processati:               {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN + ANSI_BOLD, totalProcessed, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}╠══════════════════════════════════════════════════════════╣{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{} {}Ticket scartati ({} totali){}                               {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_YELLOW, totalSkipped, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  FV non trovata nella timeline:   {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_YELLOW, skipReasons[0], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Nessun commit di fix collegato:  {}{}{}                     {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_YELLOW, skipReasons[1], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  IV non calcolabile:              {}{}{}                       {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_YELLOW, skipReasons[2], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  IV ≥ FV (incoerenza):            {}{}{}                       {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_YELLOW, skipReasons[3], ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}╠══════════════════════════════════════════════════════════╣{}", ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{} {}Risultato Dataset{}                                         {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_CYAN, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Release con file buggy:          {}{}/21{}                   {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_BOLD, releasesWithBuggy, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Classi BUGGY:                    {}{}{} ({}{}%{})              {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_RED + ANSI_BOLD, buggyCount, ANSI_RESET, ANSI_DIM, String.format("%.1f", buggyPct), ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Classi NOT BUGGY:                {}{}{} ({}{}%{})              {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_GREEN + ANSI_BOLD, notBuggyCount, ANSI_RESET, ANSI_DIM, String.format("%.1f", 100.0 - buggyPct), ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}║{}  Totale classi dataset:           {}{}{}                    {}║{}", ANSI_BOLD, ANSI_RESET, ANSI_BOLD, totalClasses, ANSI_RESET, ANSI_BOLD, ANSI_RESET);
        logger.info("{}╚══════════════════════════════════════════════════════════╝{}", ANSI_BOLD, ANSI_RESET);
        logger.info("");
    }
}
