package config;

public class Configuration {

    // Configurazione JIRA
    public static final String PROJECT_NAME = "ZOOKEEPER";
    public static final String JIRA_URL = "https://issues.apache.org/jira";

    // Tweak per le versioni
    public static final int PERCENTAGE_TO_KEEP = 33;

    // Configurazione Git Locale
    public static final String REPO_LOCAL_PATH = "/Users/iacov/zookeeper";
    public static final String REPO_URL = "https://github.com/apache/zookeeper.git";

    // Configurazione di Output
    public static final String CSV_OUTPUT_PATH = "output/dataset.csv";
    public static final String ARFF_OUTPUT_PATH = "output/dataset.arff";
    public static final String EVALUATION_RESULTS_PATH = "output/evaluation_results.csv";

    private Configuration() {
        // Private constructor
    }
}
