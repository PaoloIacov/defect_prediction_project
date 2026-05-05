package git;

import jira.Release;
import org.eclipse.jgit.lib.Ref;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevSort;
import org.eclipse.jgit.revwalk.RevWalk;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Associa le release lette da JIRA (tramite date) ai rispettivi commit su Git.
 * 
 * MIGLIORAMENTI rispetto all'implementazione "base" (es. progetto Gaia Meola):
 * 1. Single-Pass O(N+M): Invece di aprire un nuovo RevWalk e ri-attraversare la storia
 *    da zero per ogni release (O(N*M)), ordiniamo le release dalla più nuova alla più vecchia
 *    ed eseguiamo un solo attraversamento (RevWalk). Man mano che andiamo indietro nel tempo
 *    consumiamo le release. Questo è immensamente più scalabile.
 * 2. Risoluzione robusta del Branch Principale: Prova origin/master, poi origin/main, poi HEAD.
 * 3. Assenza di Checkout su Disco: Restituiamo solo l'oggetto RevCommit in memoria, senza 
 *    toccare fisicamente il file system con `git checkout`, evitando I/O pesanti.
 */
public class ReleaseMapper {

    private static final Logger logger = LoggerFactory.getLogger(ReleaseMapper.class);

    private ReleaseMapper() {
        // Classe utilitaria static
    }

    /**
     * Mappa le release in input ai rispettivi commit nella storia git.
     * Restituisce una mappa ordinata cronologicamente come l'input.
     *
     * @param repository il repository JGit già aperto
     * @param releases   la lista delle release cronologicamente ordinate dalla più vecchia alla più nuova
     * @return una Map dove l'ordine di inserimento rispecchia quello dell'input
     */
    public static Map<Release, RevCommit> mapReleasesToCommits(Repository repository, List<Release> releases) throws IOException {
        Map<Release, RevCommit> releaseCommitMap = new LinkedHashMap<>();
        if (releases == null || releases.isEmpty()) {
            return releaseCommitMap;
        }

        // Determina il branch di partenza
        Ref startRef = repository.findRef("refs/remotes/origin/master");
        if (startRef == null) {
            startRef = repository.findRef("refs/remotes/origin/main");
        }
        if (startRef == null) {
            startRef = repository.findRef("HEAD"); // Fallback locale
        }
        
        if (startRef == null) {
            throw new IOException("Impossibile trovare origin/master, origin/main o HEAD nel repository.");
        }

        logger.info("Avvio mapping Release-Commit. Ramo base: {}", startRef.getName());

        // Lavoriamo con una copia reverse (dalla più recente alla più vecchia)
        // per poter scorrere il RevWalk che procede all'indietro partendo da HEAD.
        List<Release> reverseReleases = new ArrayList<>(releases);
        Collections.reverse(reverseReleases);

        int currentReleaseIdx = 0;

        try (RevWalk walk = new RevWalk(repository)) {
            walk.markStart(walk.parseCommit(startRef.getObjectId()));
            walk.sort(RevSort.COMMIT_TIME_DESC); // Ordina esplicitamente dal più nuovo al più vecchio

            for (RevCommit commit : walk) {
                if (currentReleaseIdx >= reverseReleases.size()) {
                    break; // Abbiamo mappato tutte le release
                }

                Date commitDate = commit.getAuthorIdent().getWhen();
                // Analizziamo la target release attuale (la più recente tra quelle non ancora mappate)
                Release targetRelease = reverseReleases.get(currentReleaseIdx);
                Date targetReleaseDate = java.sql.Date.valueOf(targetRelease.releaseDate());

                // Il primo commit che incontriamo andando indietro nel tempo che ha data <= alla release date
                // è esattamente il commit di quella release.
                if (!commitDate.after(targetReleaseDate)) {
                    releaseCommitMap.put(targetRelease, commit);
                    
                    logger.debug("Trovato match: Release {} (Data JIRA: {}) → Commit {} (Data Git: {})", 
                            targetRelease.name(), targetRelease.releaseDate(), 
                            commit.getId().abbreviate(8).name(), formatCommitDate(commit));

                    currentReleaseIdx++;

                    // Potremmo avere più release nello stesso giorno o release ravvicinate,
                    // verifichiamo subito se questo stesso commit soddisfa anche la successiva.
                    while (currentReleaseIdx < reverseReleases.size()) {
                        Release nextTargetRelease = reverseReleases.get(currentReleaseIdx);
                        Date nextTargetDate = java.sql.Date.valueOf(nextTargetRelease.releaseDate());
                        
                        if (!commitDate.after(nextTargetDate)) {
                            releaseCommitMap.put(nextTargetRelease, commit);
                            currentReleaseIdx++;
                        } else {
                            break;
                        }
                    }
                }
            }
        }

        if (currentReleaseIdx < reverseReleases.size()) {
            logger.warn("Non è stato possibile trovare un commit per {} release vecchie presenti solo su JIRA.", 
                    (reverseReleases.size() - currentReleaseIdx));
        }

        // Ricostruiamo la mappa finale nell'ordine originale (cronologico crescente)
        Map<Release, RevCommit> finalSortedMap = new LinkedHashMap<>();
        for (Release release : releases) {
            if (releaseCommitMap.containsKey(release)) {
                finalSortedMap.put(release, releaseCommitMap.get(release));
            }
        }

        logger.info("Mapping completato: {}/{} release mappate.", finalSortedMap.size(), releases.size());
        return finalSortedMap;
    }

    private static String formatCommitDate(RevCommit commit) {
        return commit.getAuthorIdent().getWhen().toInstant()
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .toString();
    }
}
