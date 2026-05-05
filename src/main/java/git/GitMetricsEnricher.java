package git;

import model.JavaClass;
import jira.Release;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.diff.RawTextComparator;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.PersonIdent;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.util.io.DisabledOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Calcola le metriche dinamiche (Fase 4) per ogni JavaClass nella finestra temporale
 * compresa tra la Release N-1 e la Release N.
 *
 * Algoritmo "Commit-First" O(C * F_commit):
 *   Per ogni Commit nella finestra, tramite DiffFormatter calcoliamo tutti i file
 *   modificati, e per ciascuno arricchiamo l'oggetto JavaClass corrispondente.
 *   Un singolo RevWalk per finestra evita di rileggere lo storico Git una volta per file.
 *
 * Metriche calcolate:
 *   - NR, NAuth, NFix, LOC_Added, LOC_Deleted, Churn, CSS_Total (base)
 *   - ND, NS (diffusione architetturale)
 *   - EXP, SEXP (esperienza sviluppatori)
 *   - Recency (tempismo)
 *   - Age (età del file)
 */
public class GitMetricsEnricher {

    private static final Logger logger = LoggerFactory.getLogger(GitMetricsEnricher.class);

    /** Pattern per keyword nei messaggi di commit che indicano bug-fix. */
    private static final Pattern FIX_PATTERN =
            Pattern.compile("\\b(fix|bug|patch|issue|defect|error)\\b", Pattern.CASE_INSENSITIVE);

    private GitMetricsEnricher() { }

    /**
     * Punto di ingresso principale della Fase 4.
     * Per ogni release nella mappa, calcola l'intero set di metriche dinamiche
     * per tutte le JavaClass di quella release.
     *
     * @param repository       Il repository JGit aperto
     * @param releaseCommitMap Mappa Release → RevCommit prodotta dalla Fase 2
     * @param selectedReleases Lista ordinata delle release selezionate (per ricavare N-1)
     * @param datasetRows      Lista di JavaClass prodotta dalla Fase 3 (verrà arricchita in-place)
     */
    public static void enrichWithDynamicMetrics(
            Repository repository,
            Map<Release, RevCommit> releaseCommitMap,
            List<Release> selectedReleases,
            List<JavaClass> datasetRows
    ) throws IOException {

        // =====================================================================
        // Pre-pass: costruisce le mappe di esperienza degli sviluppatori
        // usando un singolo RevWalk su tutta la storia del repository.
        // =====================================================================
        Map<String, Integer> globalExpByAuthor = new HashMap<>();
        Map<String, Map<String, Integer>> subsystemExpByAuthor = new HashMap<>();
        buildExperienceMaps(repository, globalExpByAuthor, subsystemExpByAuthor);
        logger.info("  Pre-pass EXP/SEXP completato: {} autori distinti profilati.", globalExpByAuthor.size());

        // Indicizza le JavaClass per ricerca rapida: "ReleaseName::FilePath" → JavaClass
        Map<String, JavaClass> index = buildIndex(datasetRows);

        for (int i = 0; i < selectedReleases.size(); i++) {
            Release currentRelease = selectedReleases.get(i);
            RevCommit currentCommit = releaseCommitMap.get(currentRelease);
            if (currentCommit == null) continue;

            // Definizione della finestra temporale: dalla release precedente (o inizio storia) a questa
            LocalDate windowStart = (i == 0)
                    ? LocalDate.of(2000, 1, 1)                  // Prima release: tutta la storia
                    : selectedReleases.get(i - 1).releaseDate(); // Release N-1
            LocalDate windowEnd = currentRelease.releaseDate();

            logger.info("  Fase 4 | Release {} | finestra {} → {}", currentRelease.name(), windowStart, windowEnd);

            processWindow(repository, currentRelease, windowStart, windowEnd, index,
                    globalExpByAuthor, subsystemExpByAuthor);
        }

        logger.info("Fase 4 completata. Metriche dinamiche aggiunte a {} entry.", datasetRows.size());
    }

    // =========================================================================
    // Pre-pass Esperienza Sviluppatori
    // =========================================================================

    /**
     * Scorre l'intera storia del repository con un unico RevWalk e costruisce:
     * - globalExpByAuthor: authorName → numero totale di commit nel repository
     * - subsystemExpByAuthor: authorName → {subsystem → numero commit in quel sottosistema}
     */
    private static void buildExperienceMaps(
            Repository repository,
            Map<String, Integer> globalExp,
            Map<String, Map<String, Integer>> subsystemExp
    ) throws IOException {

        try (RevWalk revWalk = new RevWalk(repository);
             DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            diffFormatter.setRepository(repository);
            diffFormatter.setDiffComparator(RawTextComparator.DEFAULT);

            ObjectId head = resolveHead(repository);
            if (head == null) return;

            revWalk.markStart(revWalk.parseCommit(head));

            for (RevCommit commit : revWalk) {
                String authorName = commit.getAuthorIdent().getName();

                // EXP globale: conta ogni commit per questo autore
                globalExp.merge(authorName, 1, Integer::sum);

                // SEXP: per ogni file toccato, identifica il sottosistema e incrementa
                try {
                    List<DiffEntry> diffs = getDiffs(repository, commit, diffFormatter);
                    Set<String> subsystemsInCommit = new HashSet<>();
                    for (DiffEntry diff : diffs) {
                        String path = getNewPath(diff);
                        if (path != null) {
                            subsystemsInCommit.add(extractSubsystem(path));
                        }
                    }
                    for (String sub : subsystemsInCommit) {
                        subsystemExp
                                .computeIfAbsent(authorName, k -> new HashMap<>())
                                .merge(sub, 1, Integer::sum);
                    }
                } catch (Exception ignored) {
                    // Se un commit è problematico, saltiamo
                }
            }
        }
    }

    // =========================================================================
    // Logica interna
    // =========================================================================

    /**
     * Itera ogni commit nella finestra temporale [windowStart, windowEnd) e
     * arricchisce le JavaClass corrispondenti.
     */
    private static void processWindow(
            Repository repository,
            Release release,
            LocalDate windowStart,
            LocalDate windowEnd,
            Map<String, JavaClass> index,
            Map<String, Integer> globalExpByAuthor,
            Map<String, Map<String, Integer>> subsystemExpByAuthor
    ) throws IOException {

        try (RevWalk revWalk = new RevWalk(repository);
             DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            diffFormatter.setRepository(repository);
            diffFormatter.setDiffComparator(RawTextComparator.DEFAULT);
            diffFormatter.setDetectRenames(true);

            // Partiamo dalla HEAD del branch principale
            ObjectId head = resolveHead(repository);
            if (head == null) return;

            revWalk.markStart(revWalk.parseCommit(head));

            for (RevCommit commit : revWalk) {
                LocalDate commitDate = toLocalDate(commit.getAuthorIdent());

                // Ci fermiamo se siamo usciti dalla finestra (commit troppo recenti)
                if (commitDate.isAfter(windowEnd)) continue;
                // Usciamo dal loop se siamo andati prima dell'inizio della finestra
                if (commitDate.isBefore(windowStart) || commitDate.isEqual(windowStart)) break;

                // Calcola quanti file ha toccato questo commit (per CSS)
                List<DiffEntry> diffs = getDiffs(repository, commit, diffFormatter);
                int commitFileCount = diffs.size();
                boolean isBugFix = FIX_PATTERN.matcher(commit.getFullMessage()).find();
                String authorName = commit.getAuthorIdent().getName();

                // ND/NS: raccogli directory e sottosistemi toccati in questo commit
                Set<String> commitDirectories = new HashSet<>();
                Set<String> commitSubsystems = new HashSet<>();
                for (DiffEntry diff : diffs) {
                    String p = getNewPath(diff);
                    if (p != null) {
                        String dir = p.contains("/") ? p.substring(0, p.lastIndexOf('/')) : "";
                        commitDirectories.add(dir);
                        commitSubsystems.add(extractSubsystem(p));
                    }
                }

                for (DiffEntry diff : diffs) {
                    String path = getNewPath(diff);
                    if (path == null || !path.endsWith(".java") || path.contains("/test/")) continue;

                    String key = buildKey(release.name(), path);
                    JavaClass jc = index.get(key);
                    if (jc == null) continue; // File non era presente in questa release

                    // Calcolo delle LOC Aggiunte e Rimosse per questo diff (via EditList)
                    int added = 0;
                    int deleted = 0;
                    try {
                        for (Edit edit : diffFormatter.toFileHeader(diff).toEditList()) {
                            added   += edit.getEndB() - edit.getBeginB();
                            deleted += edit.getEndA() - edit.getBeginA();
                        }
                    } catch (Exception ignored) {
                        // Se il diff non è leggibile saltiamo questo commit/file
                    }

                    int commitChurn = added + deleted;

                    // Aggiornamento delle metriche base della JavaClass
                    jc.incrementNr();
                    jc.addAuthor(authorName);
                    if (isBugFix)     jc.incrementNFix();
                    jc.addLocAdded(added);
                    jc.addLocDeleted(deleted);
                    jc.addChurn(commitChurn);
                    jc.addCss(commitFileCount);

                    // ND: directory uniche toccate in questo commit
                    for (String dir : commitDirectories) {
                        jc.addModifiedDirectory(dir);
                    }

                    // NS: sottosistemi unici toccati in questo commit
                    for (String sub : commitSubsystems) {
                        jc.addModifiedSubsystem(sub);
                    }

                    // Recency: giorni tra questo commit e la data della release (teniamo il minimo)
                    long daysToRelease = ChronoUnit.DAYS.between(commitDate, windowEnd);
                    jc.updateRecency(daysToRelease);
                }
            }
        }

        // =====================================================================
        // Post-processing: EXP e SEXP per ogni JavaClass della release
        // Calcolati DOPO il loop dei commit, sommando l'esperienza di ogni autore
        // distinto UNA SOLA VOLTA (evita duplicazione per commit multipli dello
        // stesso autore).
        // =====================================================================
        for (Map.Entry<String, JavaClass> entry : index.entrySet()) {
            if (!entry.getKey().startsWith(release.name() + "::")) continue;
            JavaClass jc = entry.getValue();

            int totalExp = 0;
            int totalSexp = 0;
            String fileSubsystem = extractSubsystem(jc.getClassName());

            for (String author : jc.getAuthors()) {
                totalExp += globalExpByAuthor.getOrDefault(author, 0);

                Map<String, Integer> subsExpMap = subsystemExpByAuthor.getOrDefault(author, Map.of());
                totalSexp += subsExpMap.getOrDefault(fileSubsystem, 0);
            }

            jc.setDevExperience(totalExp);
            jc.setSubsystemExperience(totalSexp);
        }

        // Calcolo Age: per ogni JavaClass, cerchiamo la prima comparsa del file
        setAgeForRelease(repository, release, windowEnd, index);
    }

    /**
     * Per ogni JavaClass della release, calcola l'età del file in settimane
     * trovando il primo commit che lo ha introdotto usando un RevWalk ad-hoc.
     */
    private static void setAgeForRelease(
            Repository repository,
            Release release,
            LocalDate releaseDate,
            Map<String, JavaClass> index
    ) throws IOException {

        // Raccogliamo solo le classi della release corrente che non hanno ancora un age
        Set<JavaClass> releaseClasses = new HashSet<>();
        for (Map.Entry<String, JavaClass> entry : index.entrySet()) {
            if (entry.getKey().startsWith(release.name() + "::")) {
                releaseClasses.add(entry.getValue());
            }
        }

        // Per ogni classe, il "primo" commit che la tocca ci dà la data di nascita del file
        // Usiamo un RevWalk ordinato dal più vecchio al più recente (isola sul singolo file)
        try (RevWalk revWalk = new RevWalk(repository)) {
            revWalk.sort(org.eclipse.jgit.revwalk.RevSort.REVERSE); // Dal più vecchio

            ObjectId head = resolveHead(repository);
            if (head == null) return;

            revWalk.markStart(revWalk.parseCommit(head));

            // Mappa: path → prima data di comparsa (data creazione del file)
            Map<String, LocalDate> firstSeen = new HashMap<>();

            for (RevCommit commit : revWalk) {
                LocalDate commitDate = toLocalDate(commit.getAuthorIdent());
                if (commitDate.isAfter(releaseDate)) break;

                try (DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {
                    diffFormatter.setRepository(repository);
                    for (DiffEntry diff : getDiffs(repository, commit, diffFormatter)) {
                        if (diff.getChangeType() == DiffEntry.ChangeType.ADD) {
                            String path = diff.getNewPath();
                            // Registra SOLO la prima volta che compare (è già ordinato dal più vecchio)
                            firstSeen.putIfAbsent(path, commitDate);
                        }
                    }
                }
            }

            // Assegna l'età in settimane a ciascuna JavaClass
            for (JavaClass jc : releaseClasses) {
                LocalDate born = firstSeen.getOrDefault(jc.getClassName(), releaseDate);
                long weeks = ChronoUnit.WEEKS.between(born, releaseDate);
                jc.setAgeInWeeks(Math.max(0, weeks));
            }
        }
    }

    // =========================================================================
    // Utility interne
    // =========================================================================

    private static Map<String, JavaClass> buildIndex(List<JavaClass> rows) {
        Map<String, JavaClass> map = new HashMap<>();
        for (JavaClass jc : rows) {
            map.put(buildKey(jc.getRelease().name(), jc.getClassName()), jc);
        }
        return map;
    }

    private static String buildKey(String releaseName, String path) {
        return releaseName + "::" + path;
    }

    private static LocalDate toLocalDate(PersonIdent ident) {
        return Instant.ofEpochMilli(ident.getWhen().getTime())
                .atZone(ZoneId.systemDefault())
                .toLocalDate();
    }

    /**
     * Risolve la HEAD del repository con fallback robusta:
     * origin/master → origin/main → HEAD locale.
     */
    private static ObjectId resolveHead(Repository repository) throws IOException {
        ObjectId head = repository.resolve("refs/remotes/origin/master");
        if (head == null) head = repository.resolve("refs/remotes/origin/main");
        if (head == null) head = repository.resolve("HEAD");
        return head;
    }

    private static List<DiffEntry> getDiffs(Repository repository, RevCommit commit, DiffFormatter formatter) throws IOException {
        if (commit.getParentCount() == 0) {
            // Primo commit assoluto: confronto con empty tree
            ObjectId emptyTree = repository.resolve("4b825dc642cb6eb9a060e54bf8d69288fbee4904");
            return formatter.scan(emptyTree, commit.getTree());
        }
        return formatter.scan(commit.getParent(0).getTree(), commit.getTree());
    }

    private static String getNewPath(DiffEntry diff) {
        if (diff.getChangeType() == DiffEntry.ChangeType.DELETE) return null;
        return diff.getNewPath();
    }

    /**
     * Estrae il sottosistema logico dal path del file.
     * In Java, il sottosistema più rappresentativo è il package (la directory genitore).
     * Es: "src/java/main/org/apache/zookeeper/server/ZooKeeperServer.java"
     * -> "src/java/main/org/apache/zookeeper/server"
     */
    private static String extractSubsystem(String path) {
        int lastSlashIndex = path.lastIndexOf('/');
        if (lastSlashIndex > 0) {
            return path.substring(0, lastSlashIndex);
        }
        return "/"; // Root se non ci sono slash
    }
}
