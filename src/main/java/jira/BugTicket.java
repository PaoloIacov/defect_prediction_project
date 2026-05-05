package jira;

import java.time.LocalDate;
import java.util.List;

/**
 * Rappresenta un ticket Bug risolto recuperato da JIRA.
 *
 * @param key              Codice ticket (es. "ZOOKEEPER-1234")
 * @param affectedVersions Versioni in cui il bug era presente (campo "versions" in JIRA).
 *                         Lista vuota se non dichiarate → si userà il modello Proportion.
 * @param fixVersion       Prima versione in cui il bug è stato corretto (campo "fixVersions").
 *                         Può essere null se non dichiarata.
 * @param openingDate      Data di apertura del ticket (campo "created").
 *                         Usata come OV (Opening Version) nel modello Proportion.
 */
public record BugTicket(
        String key,
        List<String> affectedVersions,
        String fixVersion,
        LocalDate openingDate,
        LocalDate resolutionDate,
        String assignee
) {

    /** Comodità: vero se il ticket ha almeno una affected version dichiarata. */
    public boolean hasAffectedVersions() {
        return !affectedVersions.isEmpty();
    }

    @Override
    public String toString() {
        return key + " [AV=" + affectedVersions + ", FV=" + fixVersion + "]";
    }
}
