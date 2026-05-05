package git;

import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.ObjectReader;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.PathFilter;
import org.eclipse.jgit.treewalk.filter.TreeFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Gestisce l'estrazione fisica dei file all'interno dell'Object Database di JGit.
 */
public class GitFileExtractor {
    private static final Logger logger = LoggerFactory.getLogger(GitFileExtractor.class);

    private GitFileExtractor() {
    }

    /**
     * Data un'istanza RevCommit, percorre il suo albero (filesystem) filtrando i file di produzione Java.
     * Restituisce una mappa: Chiave = Path del file, Valore = Contenuto stringa del codice sorgente.
     * Questo processo è completato INTERAMENTE IN MEMORIA usando l'ObjectReader,
     * senza mai modificare o estrarre file sul filesystem, migliorando enormemente le prestazioni.
     */
    public static Map<String, String> extractJavaFilesFromCommit(Repository repository, RevCommit commit) throws IOException {
        Map<String, String> javaFiles = new HashMap<>();

        try (TreeWalk treeWalk = new TreeWalk(repository);
             ObjectReader reader = repository.newObjectReader()) {

            treeWalk.addTree(commit.getTree());
            treeWalk.setRecursive(true); // Entra nelle cartelle in profondità

            while (treeWalk.next()) {
                String path = treeWalk.getPathString();

                // Regole di filtraggio:
                // - Deve essere un file Java (.java)
                // - NON deve essere codice di testing (solitamente /test/)
                if (path.endsWith(".java") && !path.contains("/test/")) {
                    
                    ObjectId objectId = treeWalk.getObjectId(0);
                    // Legge il BLOB di git decodificandolo come Stringa
                    byte[] bytes = reader.open(objectId).getBytes();
                    String content = new String(bytes, StandardCharsets.UTF_8);

                    javaFiles.put(path, content);
                }
            }
        }

        return javaFiles;
    }
}
