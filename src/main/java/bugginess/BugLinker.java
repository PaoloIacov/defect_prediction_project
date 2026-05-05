package bugginess;

import config.Configuration;
import jira.BugTicket;
import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Collega i commit Git ai ticket JIRA.
 * 
 * Fase 1 (SZZ Base): Cerca stringhe come "ZOOKEEPER-1234" nei messaggi di
 * commit.
 * Fase 2 (Euristica): Per i ticket non collegati, cerca commit anonimi
 * effettuati dallo stesso utente (assignee) in una finestra temporale vicina
 * (+/- 2 giorni)
 * alla resolutionDate del ticket.
 */
public class BugLinker {

    private static final Logger logger = LoggerFactory.getLogger(BugLinker.class);
    private static final int HEURISTIC_WINDOW_DAYS = 4;

    // Regex molto più elastica: accetta ZOOKEEPER-123, ma anche ZOOKEEPER 123, ISSUE-123, BUG: 123
    private static final Pattern TICKET_PATTERN = Pattern.compile(
            "(?i)(?:" + Configuration.PROJECT_NAME + "[-_\\s:]+|\\b(?:ISSUE|BUG|FIX)[-_\\s:]+)(\\d+)\\b"
    );

    private BugLinker() {
    }

    public static Map<String, Set<String>> linkCommitsToTickets(
            Repository repository,
            List<BugTicket> allBugs) throws IOException {

        Map<String, Set<String>> touchedFilesByTicket = new HashMap<>();
        Set<String> knownTicketKeys = new HashSet<>();
        for (BugTicket bug : allBugs) {
            knownTicketKeys.add(bug.key());
        }

        int explicitCommits = 0;
        int heuristicCommits = 0;
        int heuristicLinkedTickets = 0;

        // Troviamo prima tutti i link espliciti e conserviamo la lista dei commit per
        // la Fase 2
        List<RevCommit> allCommits = new ArrayList<>();

        try (RevWalk revWalk = new RevWalk(repository);
                DiffFormatter diffFormatter = new DiffFormatter(DisabledOutputStream.INSTANCE)) {

            diffFormatter.setRepository(repository);
            diffFormatter.setDiffComparator(RawTextComparator.DEFAULT);
            diffFormatter.setDetectRenames(true);

            ObjectId head = resolveHead(repository);
            if (head == null) {
                logger.warn("Impossibile risolvere la HEAD del repository.");
                return touchedFilesByTicket;
            }

            revWalk.markStart(revWalk.parseCommit(head));

            // ==== FASE 1: Ricerca Esplicita nel Messaggio ====
            for (RevCommit commit : revWalk) {
                allCommits.add(commit);
                String message = commit.getFullMessage();
                if (message == null)
                    continue;

                Set<String> referencedKeys = extractTicketKeys(message, knownTicketKeys);
                if (referencedKeys.isEmpty())
                    continue;

                Set<String> javaFiles = extractTouchedJavaFiles(repository, commit, diffFormatter);
                if (javaFiles.isEmpty())
                    continue;

                explicitCommits++;
                for (String ticketKey : referencedKeys) {
                    touchedFilesByTicket.computeIfAbsent(ticketKey, k -> new LinkedHashSet<>())
                            .addAll(javaFiles);
                }
            }

            // ==== FASE 2: Euristica per i ticket orfani ====
            for (BugTicket ticket : allBugs) {
                // Se il ticket è già stato collegato esplicitamente, lo saltiamo
                if (touchedFilesByTicket.containsKey(ticket.key()))
                    continue;

                // Se manca data o assignee, non possiamo applicare l'euristica
                if (ticket.resolutionDate() == null || ticket.assignee() == null || ticket.assignee().isBlank())
                    continue;

                String assigneeNormalized = ticket.assignee().toLowerCase().trim();
                boolean linkedHeuristically = false;

                for (RevCommit commit : allCommits) {
                    PersonIdent ident = commit.getAuthorIdent();
                    if (ident == null || ident.getName() == null)
                        continue;

                    String authorNormalized = ident.getName().toLowerCase().trim();

                    // Match molto blando sull'autore per evitare falsi negativi da username vs
                    // fullname
                    boolean authorMatch = authorNormalized.contains(assigneeNormalized) ||
                            assigneeNormalized.contains(authorNormalized);

                    if (!authorMatch)
                        continue;

                    LocalDate commitDate = Instant.ofEpochMilli(ident.getWhen().getTime())
                            .atZone(ZoneId.systemDefault()).toLocalDate();

                    long daysDiff = Math.abs(ChronoUnit.DAYS.between(commitDate, ticket.resolutionDate()));

                    if (daysDiff <= HEURISTIC_WINDOW_DAYS) {
                        Set<String> javaFiles = extractTouchedJavaFiles(repository, commit, diffFormatter);
                        if (!javaFiles.isEmpty()) {
                            touchedFilesByTicket.computeIfAbsent(ticket.key(), k -> new LinkedHashSet<>())
                                    .addAll(javaFiles);
                            heuristicCommits++;
                            linkedHeuristically = true;
                        }
                    }
                }
                if (linkedHeuristically) {
                    heuristicLinkedTickets++;
                }
            }
        }

        logger.info("BugLinker: {} commit collegati esplicitamente, {} commit via euristica ({} ticket recuperati).",
                explicitCommits, heuristicCommits, heuristicLinkedTickets);

        return touchedFilesByTicket;
    }

    // =========================================================================
    // Metodi interni
    // =========================================================================

    private static Set<String> extractTicketKeys(String message, Set<String> knownKeys) {
        Set<String> found = new HashSet<>();
        Matcher matcher = TICKET_PATTERN.matcher(message);
        while (matcher.find()) {
            String candidate = Configuration.PROJECT_NAME + "-" + matcher.group(1);
            if (knownKeys.contains(candidate)) {
                found.add(candidate);
            }
        }
        return found;
    }

    private static Set<String> extractTouchedJavaFiles(
            Repository repository, RevCommit commit, DiffFormatter diffFormatter) throws IOException {
        Set<String> files = new LinkedHashSet<>();

        List<DiffEntry> diffs;
        if (commit.getParentCount() == 0) {
            ObjectId emptyTree = repository.resolve("4b825dc642cb6eb9a060e54bf8d69288fbee4904");
            diffs = diffFormatter.scan(emptyTree, commit.getTree());
        } else {
            diffs = diffFormatter.scan(commit.getParent(0).getTree(), commit.getTree());
        }

        for (DiffEntry diff : diffs) {
            String path = (diff.getChangeType() == DiffEntry.ChangeType.DELETE)
                    ? diff.getOldPath()
                    : diff.getNewPath();

            if (path != null && path.endsWith(".java") && !path.contains("/test/")) {
                files.add(path);
            }
        }
        return files;
    }

    private static ObjectId resolveHead(Repository repository) throws IOException {
        ObjectId head = repository.resolve("refs/remotes/origin/master");
        if (head == null)
            head = repository.resolve("refs/remotes/origin/main");
        if (head == null)
            head = repository.resolve("HEAD");
        return head;
    }
}
