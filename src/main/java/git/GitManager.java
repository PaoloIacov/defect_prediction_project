package git;

import config.Configuration;
import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;

/**
 * Gestisce l'accesso al repository Git locale tramite JGit.
 *
 * Responsabilità:
 * 1. Clonare il repository se non esiste localmente, oppure aprirlo.
 * (Il mapping è stato delegato alla nuova classe ReleaseMapper focalizzata e ottimizzata).
 */
public class GitManager {

    private static final Logger logger = LoggerFactory.getLogger(GitManager.class);

    /**
     * Apre il repository locale se esiste, altrimenti lo clona dall'URL in Configuration.
     */
    public Repository openOrCloneRepository() throws GitAPIException, IOException {
        File repoDir = new File(Configuration.REPO_LOCAL_PATH);

        // Controllo se la repo esiste già ed è una cartella git valida
        if (repoDir.exists() && repoDir.isDirectory() && new File(repoDir, ".git").exists()) {
            logger.info("Repository locale trovato in {}. Apertura in corso...", Configuration.REPO_LOCAL_PATH);

            FileRepositoryBuilder builder = new FileRepositoryBuilder();
            return builder
                    .setGitDir(new File(repoDir, ".git"))
                    .readEnvironment()
                    .findGitDir()
                    .build();
        } else {
            logger.info("Repository locale non trovato. Avvio del clone da {} a {} ...",
                    Configuration.REPO_URL, Configuration.REPO_LOCAL_PATH);

            try (Git git = Git.cloneRepository()
                    .setURI(Configuration.REPO_URL)
                    .setDirectory(repoDir)
                    .setCloneAllBranches(true)
                    .call()) {

                logger.info("Clone del repository terminato con successo!");
                return git.getRepository();
            }
        }
    }
}
