package jira;

import java.time.LocalDate;

/**
 * Rappresenta una versione rilasciata di un progetto JIRA.
 *
 * @param id          ID numerico interno JIRA (es. "12315624")
 * @param name        Nome leggibile della release (es. "3.4.5")
 * @param releaseDate Data di rilascio ufficiale
 */
public record Release(String id, String name, LocalDate releaseDate) {

    /**
     * Indice posizionale nella timeline globale (settato da ReleaseSelector
     * dopo l'ordinamento). Di default -1 finché non assegnato.
     */
    private static final int UNSET = -1;

    // Nota: i record Java non ammettono campi mutabili aggiuntivi.
    // L'indice viene gestito dalla classe ReleaseSelector che restituisce
    // una lista ordinata — la posizione nella lista è già l'indice.

    @Override
    public String toString() {
        return name + " (" + releaseDate + ")";
    }
}
