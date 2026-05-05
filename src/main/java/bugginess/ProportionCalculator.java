package bugginess;

import jira.BugTicket;
import jira.Release;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.LocalDate;
import java.util.*;

/**
 * Calcola il fattore Proportion (P) e stima la Injected Version (IV)
 * per i ticket bug che non hanno Affected Versions dichiarate su JIRA.
 *
 * Modello scelto: Total Proportion (P costante calcolato su tutti i ticket
 * "completi" dell'intero storico del progetto).
 *
 * Formula:
 *   P = media( (FV_i - IV_i) / (FV_i - OV_i) )   per tutti i ticket con AV nota
 *
 * Stima IV per ticket senza AV:
 *   IV = FV - (FV - OV) × P
 *   (se FV == OV →  IV = FV - P)
 *
 * Dove:
 *   IV = Injected Version (indice nella timeline delle release)
 *   FV = Fix Version (indice)
 *   OV = Opening Version (indice della release ≤ openingDate del ticket)
 */
public class ProportionCalculator {

    private static final Logger logger = LoggerFactory.getLogger(ProportionCalculator.class);

    /** Mappa bidirezionale: nome release → indice, indice → nome release. */
    private final List<Release> orderedReleases;
    private final Map<String, Integer> releaseNameToIndex;

    /** Fattore P calcolato dal pool di ticket completi. */
    private double proportionP;

    public ProportionCalculator(List<Release> allReleases) {
        this.orderedReleases = List.copyOf(allReleases);
        this.releaseNameToIndex = new HashMap<>();
        for (int i = 0; i < allReleases.size(); i++) {
            releaseNameToIndex.put(allReleases.get(i).name(), i);
        }
    }

    /**
     * Calcola il fattore P analizzando tutti i ticket che hanno sia AV che FV definite.
     *
     * @param allBugs Lista completa di tutti i ticket bug risolti
     */
    public void computeProportion(List<BugTicket> allBugs) {
        double sum = 0.0;
        int count = 0;

        for (BugTicket ticket : allBugs) {
            if (!ticket.hasAffectedVersions()) continue;
            if (ticket.fixVersion() == null) continue;

            // IV = min(AV) → la prima affected version dichiarata
            int ivIndex = resolveInjectedVersionFromAV(ticket.affectedVersions());
            int fvIndex = getReleaseIndex(ticket.fixVersion());
            int ovIndex = findClosestReleaseBefore(ticket.openingDate());

            // Validazione: se uno degli indici è invalido, saltiamo il ticket
            if (ivIndex == -1 || fvIndex == -1 || ovIndex == -1) continue;
            // Coerenza: IV deve essere < FV
            if (ivIndex >= fvIndex) continue;

            // Calcolo del P per questo ticket
            double p;
            if (fvIndex == ovIndex) {
                p = (double) (fvIndex - ivIndex);
            } else {
                p = (double) (fvIndex - ivIndex) / (fvIndex - ovIndex);
            }

            sum += p;
            count++;
        }

        // P = media delle proporzioni. Default = 1.0 se nessun ticket valido.
        this.proportionP = (count == 0) ? 1.0 : sum / count;

        logger.info("ProportionCalculator: P = {} (calcolato su {} ticket con AV valide)",
                String.format("%.4f", proportionP), count);
    }

    /**
     * Restituisce l'indice della Injected Version per il ticket dato.
     *
     * Se il ticket ha AV dichiarate, restituisce min(AV).
     * Altrimenti, stima IV tramite Proportion.
     *
     * @return Indice della IV nella timeline (0-based), oppure -1 se non calcolabile.
     */
    public int getInjectedVersionIndex(BugTicket ticket) {
        // Caso 1: AV presenti → IV = min(AV)
        if (ticket.hasAffectedVersions()) {
            int iv = resolveInjectedVersionFromAV(ticket.affectedVersions());
            int fv = getReleaseIndex(ticket.fixVersion());
            // Coerenza check: IV deve essere < FV
            if (iv != -1 && fv != -1 && iv < fv) {
                return iv;
            }
            // Se AV non è coerente, cade nel fallback proportion
        }

        // Caso 2: AV assenti (o inconsistenti) → stima con Proportion
        return estimateIVWithProportion(ticket);
    }

    /**
     * Restituisce l'indice della Fix Version nella timeline.
     * Se la FV dichiarata non è trovata nella timeline, la deduce
     * dalla resolution date (la prima release successiva o coincidente).
     */
    public int getFixVersionIndex(BugTicket ticket) {
        if (ticket.fixVersion() != null) {
            int idx = getReleaseIndex(ticket.fixVersion());
            if (idx != -1) return idx;
        }
        // Fallback temporale: stima FV in base alla resolution date del ticket
        return estimateFVFromResolutionDate(ticket.resolutionDate());
    }

    public double getProportionP() {
        return proportionP;
    }

    // =========================================================================
    // Metodi interni
    // =========================================================================

    /**
     * Trova il min(AV) → l'indice più basso tra le affected versions dichiarate.
     */
    private int resolveInjectedVersionFromAV(List<String> affectedVersions) {
        int minIndex = Integer.MAX_VALUE;
        for (String av : affectedVersions) {
            int idx = getReleaseIndex(av);
            if (idx != -1 && idx < minIndex) {
                minIndex = idx;
            }
        }
        return (minIndex == Integer.MAX_VALUE) ? -1 : minIndex;
    }

    /**
     * Stima la IV usando il fattore P:
     *   IV = FV - (FV - OV) × P
     *   Se FV == OV → IV = FV - P
     *   Clamped a [0, FV-1].
     */
    private int estimateIVWithProportion(BugTicket ticket) {
        if (ticket.openingDate() == null) return -1;

        int fvIndex = getFixVersionIndex(ticket);
        int ovIndex = findClosestReleaseBefore(ticket.openingDate());

        if (fvIndex == -1 || ovIndex == -1) return -1;

        int ivIndex;
        if (fvIndex == ovIndex) {
            ivIndex = (int) Math.round(fvIndex - proportionP);
        } else {
            ivIndex = (int) Math.round(fvIndex - ((fvIndex - ovIndex) * proportionP));
        }

        // Clamp: non può essere negativo, e deve essere < FV
        ivIndex = Math.max(0, ivIndex);
        if (ivIndex >= fvIndex) {
            ivIndex = fvIndex - 1;
        }
        // Ulteriore protezione: non può essere negativo dopo il clamp
        return Math.max(0, ivIndex);
    }

    /**
     * Trova l'indice della release il cui releaseDate è ≤ alla data target
     * (la release più recente che non supera la data).
     * Usato per dedurre la OV dalla openingDate del ticket.
     */
    private int findClosestReleaseBefore(LocalDate targetDate) {
        if (targetDate == null) return -1;

        int bestIdx = -1;
        for (int i = 0; i < orderedReleases.size(); i++) {
            LocalDate relDate = orderedReleases.get(i).releaseDate();
            if (!relDate.isAfter(targetDate)) {
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /**
     * Stima l'indice della Fix Version cercando la primissima release 
     * rilasciata dopo o coincidente con la data di risoluzione del ticket.
     */
    private int estimateFVFromResolutionDate(LocalDate resolutionDate) {
        if (resolutionDate == null) return -1;

        for (int i = 0; i < orderedReleases.size(); i++) {
            LocalDate relDate = orderedReleases.get(i).releaseDate();
            // La prima release che NON viene prima della data di risoluzione
            if (!relDate.isBefore(resolutionDate)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Restituisce l'indice numerico della release dato il suo nome.
     * Ritorna -1 se il nome non esiste nella timeline.
     */
    private int getReleaseIndex(String releaseName) {
        if (releaseName == null) return -1;
        return releaseNameToIndex.getOrDefault(releaseName, -1);
    }

    /**
     * Restituisce il nome della release dato il suo indice.
     */
    public String getReleaseName(int index) {
        if (index < 0 || index >= orderedReleases.size()) return null;
        return orderedReleases.get(index).name();
    }

    /**
     * Restituisce l'oggetto Release dato il suo indice.
     */
    public Release getRelease(int index) {
        if (index < 0 || index >= orderedReleases.size()) return null;
        return orderedReleases.get(index);
    }
}
