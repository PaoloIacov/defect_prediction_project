package release;

import config.Configuration;
import jira.Release;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;

/**
 * Gestisce l'ordinamento, l'indicizzazione e il taglio delle release.
 */
public class ReleaseSelector {

    private static final Logger logger = LoggerFactory.getLogger(ReleaseSelector.class);

    private ReleaseSelector() {
        // Classe di utilità statica
    }

    public static List<Release> selectFirstHalf(List<Release> allReleases) {
        if (allReleases == null || allReleases.isEmpty()) {
            return new ArrayList<>();
        }

        // Il taglio viene fatto in base a PERCENTAGE_TO_KEEP (es. 33%)
        int cutIndex = (int) Math.ceil((allReleases.size() * Configuration.PERCENTAGE_TO_KEEP) / 100.0);
        
        // Sanity check
        if (cutIndex <= 0) cutIndex = 1;
        if (cutIndex > allReleases.size()) cutIndex = allReleases.size();

        List<Release> selectedReleases = new ArrayList<>(allReleases.subList(0, cutIndex));

        logger.info("Ricavate {} release totali valide. Manteniamo le prime {} (pari al {}%).",
                allReleases.size(), selectedReleases.size(), Configuration.PERCENTAGE_TO_KEEP);

        return selectedReleases;
    }
}
